//! 桌面端异步音频播放引擎控制面。
//!
//! 职责：
//! - 独立音频工作线程执行 解码 -> 10 段参量 EQ -> ReplayGain 软限幅 -> 淡入淡出/Gapless -> 输出后端 -> 出声对齐 32 段 FFT 频谱
//! - 控制指令通过无阻塞通道发送（Play/Pause/Seek/PreloadNext/SetVolume/SetEq/SetExclusive）
//! - 高频播放时钟与 32 段频谱通过原子快照暴露，供 WinUI 3 / macOS UI 按 60/120fps 直接拉取

use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, AtomicU32, AtomicU64, Ordering};
use std::sync::{mpsc, Arc, Mutex};
use std::thread::{self, JoinHandle};
use std::time::Duration;

use serde::{Deserialize, Serialize};

use crate::decoder::{PcmSource, SymphoniaDecoder, SynthAudioSource};
use crate::dsp::{
    DspSettings, EqPreset, FadeProcessor, ReplayGainLimiter, ReplayGainMode, SmoothEq,
    SpectrumAnalyzer32, SpectrumSnapshot, EQ_BAND_COUNT,
};
use crate::error::{AudioError, AudioResult};
use crate::output::coreaudio::CoreAudioBackend;
use crate::output::null_backend::NullAudioBackend;
use crate::output::wasapi::WasapiBackend;
use crate::output::{AudioBackend, AudioDeviceInfo, OutputShareMode, OutputStreamConfig};

/// 引擎状态快照（粗粒度 JSON 导出）。
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct EngineSnapshot {
    pub backend: String,
    pub is_playing: bool,
    pub position_ms: u64,
    pub duration_ms: u64,
    pub sample_rate: u32,
    pub bit_depth: u16,
    pub share_mode: OutputShareMode,
    pub volume: f32,
    pub eq_preset: EqPreset,
    pub eq_gains_db: [f32; EQ_BAND_COUNT],
    pub stereo_width: f32,
    pub output_latency_ms: u64,
    pub gapless_preloaded: bool,
    pub last_error: Option<String>,
}

/// 内部播放控制指令。
enum DecoderInput {
    File(PathBuf),
    Prepared(Box<dyn PcmSource>),
}

impl DecoderInput {
    fn open(self) -> AudioResult<Box<dyn PcmSource>> {
        match self {
            Self::File(path) => Ok(Box::new(SymphoniaDecoder::open_file(path)?)),
            Self::Prepared(decoder) => Ok(decoder),
        }
    }
}

enum EngineCommand {
    PlaySource {
        source: DecoderInput,
        track_gain_db: Option<f32>,
        album_gain_db: Option<f32>,
        peak: Option<f32>,
        reply: Option<mpsc::SyncSender<AudioResult<()>>>,
    },
    PlaySynth {
        style: String,
        sample_rate: u32,
        duration_ms: u64,
        reply: Option<mpsc::SyncSender<AudioResult<()>>>,
    },
    PreloadNextSource {
        source: DecoderInput,
    },
    PreloadNextSynth {
        style: String,
        sample_rate: u32,
        duration_ms: u64,
    },
    Pause {
        reply: Option<mpsc::SyncSender<AudioResult<()>>>,
    },
    Resume {
        reply: Option<mpsc::SyncSender<AudioResult<()>>>,
    },
    Stop,
    Seek(u64),
    SetVolume(f32),
    SetEqPreset(EqPreset),
    SetEqGains([f32; EQ_BAND_COUNT]),
    SetDsp(DspSettings),
    SetCrossfadeMs(u32),
    SetOutputDevice {
        device_id: Option<String>,
        exclusive: bool,
        reply: Option<mpsc::SyncSender<AudioResult<()>>>,
    },
    SetReplayGainMode(ReplayGainMode),
    SetExclusive(bool),
    Shutdown,
}

/// 无锁共享原子时钟与状态区。
struct SharedAtomics {
    is_playing: AtomicBool,
    position_ms: AtomicU64,
    duration_ms: AtomicU64,
    sample_rate: AtomicU32,
    bit_depth: AtomicU32,
    output_latency_ms: AtomicU64,
    volume_bits: AtomicU32,
    exclusive: AtomicBool,
    gapless_preloaded: AtomicBool,
    seek_generation: AtomicU64,
    seekable: AtomicBool,
    frame_sequence: AtomicU64,
    crossfade_ms: AtomicU32,
    spectrum: Arc<SpectrumSnapshot>,
    eq_preset: Mutex<EqPreset>,
    eq_gains: Mutex<[f32; EQ_BAND_COUNT]>,
    stereo_width_bits: AtomicU32,
    last_error: Mutex<Option<String>>,
    backend_name: &'static str,
}

/// 桌面端异步音频引擎句柄。
pub struct DesktopAudioEngine {
    tx: mpsc::Sender<EngineCommand>,
    shared: Arc<SharedAtomics>,
    worker: Option<JoinHandle<()>>,
}

impl DesktopAudioEngine {
    /// 启动桌面端播放引擎。
    /// - `force_null_backend == true` 时强制使用无声卡测试后端（适用于 CI / 命令行验证）；
    /// - 否则在 Windows 自动选择 WASAPI、macOS 自动选择 CoreAudio、其余平台选择 Null 后端。
    pub fn start(force_null_backend: bool) -> Self {
        let backend: Box<dyn AudioBackend> = if force_null_backend {
            Box::new(NullAudioBackend::new(12))
        } else {
            #[cfg(target_os = "windows")]
            {
                Box::new(WasapiBackend::new())
            }
            #[cfg(target_os = "macos")]
            {
                Box::new(CoreAudioBackend::new())
            }
            #[cfg(not(any(target_os = "windows", target_os = "macos")))]
            {
                Box::new(NullAudioBackend::new(12))
            }
        };

        let backend_name = backend.backend_name();
        let spectrum = Arc::new(SpectrumSnapshot::new());
        let shared = Arc::new(SharedAtomics {
            is_playing: AtomicBool::new(false),
            position_ms: AtomicU64::new(0),
            duration_ms: AtomicU64::new(0),
            sample_rate: AtomicU32::new(48_000),
            bit_depth: AtomicU32::new(24),
            output_latency_ms: AtomicU64::new(backend.output_latency_ms()),
            volume_bits: AtomicU32::new(0.85f32.to_bits()),
            exclusive: AtomicBool::new(false),
            gapless_preloaded: AtomicBool::new(false),
            seek_generation: AtomicU64::new(0),
            seekable: AtomicBool::new(true),
            frame_sequence: AtomicU64::new(0),
            crossfade_ms: AtomicU32::new(0),
            spectrum: spectrum.clone(),
            eq_preset: Mutex::new(EqPreset::Flat),
            eq_gains: Mutex::new([0.0; EQ_BAND_COUNT]),
            stereo_width_bits: AtomicU32::new(1.0f32.to_bits()),
            last_error: Mutex::new(None),
            backend_name,
        });

        let (tx, rx) = mpsc::channel::<EngineCommand>();
        let worker_shared = shared.clone();
        let worker = thread::Builder::new()
            .name("tf-audio-engine".to_string())
            .spawn(move || run_audio_worker(backend, rx, worker_shared, spectrum))
            .expect("启动音频工作线程失败");

        Self {
            tx,
            shared,
            worker: Some(worker),
        }
    }

    /// 枚举当前平台可用输出设备。
    pub fn list_devices(&self) -> AudioResult<Vec<AudioDeviceInfo>> {
        if self.shared.backend_name == "null" {
            NullAudioBackend::default().list_devices()
        } else if self.shared.backend_name == "wasapi" {
            WasapiBackend::new().list_devices()
        } else {
            CoreAudioBackend::new().list_devices()
        }
    }

    /// 播放本地音频文件（FLAC / WAV / MP3 / AAC / ALAC）。
    pub fn play_file(
        &self,
        path: impl Into<PathBuf>,
        track_gain_db: Option<f32>,
        album_gain_db: Option<f32>,
        peak: Option<f32>,
    ) -> AudioResult<()> {
        self.send(EngineCommand::PlaySource {
            source: DecoderInput::File(path.into()),
            track_gain_db,
            album_gain_db,
            peak,
            reply: None,
        })
    }

    /// 同步等待音频工作线程完成解码器探测与输出设备打开，确保 C-ABI 能拿到真实失败码。
    pub fn play_file_sync(
        &self,
        path: impl Into<PathBuf>,
        track_gain_db: Option<f32>,
        album_gain_db: Option<f32>,
        peak: Option<f32>,
    ) -> AudioResult<()> {
        self.play_source_sync(
            DecoderInput::File(path.into()),
            track_gain_db,
            album_gain_db,
            peak,
        )
    }

    pub(crate) fn load_prepared(
        &self,
        decoder: Box<dyn PcmSource>,
        track_gain_db: Option<f32>,
        preload: bool,
    ) -> AudioResult<()> {
        let source = DecoderInput::Prepared(decoder);
        if preload {
            self.send(EngineCommand::PreloadNextSource { source })
        } else {
            self.play_source_sync(source, track_gain_db, None, None)
        }
    }

    fn play_source_sync(
        &self,
        source: DecoderInput,
        track_gain_db: Option<f32>,
        album_gain_db: Option<f32>,
        peak: Option<f32>,
    ) -> AudioResult<()> {
        let (rtx, rrx) = mpsc::sync_channel(1);
        self.send(EngineCommand::PlaySource {
            source,
            track_gain_db,
            album_gain_db,
            peak,
            reply: Some(rtx),
        })?;
        rrx.recv_timeout(Duration::from_secs(5))
            .map_err(|_| AudioError::Internal("等待音频文件打开超时".to_string()))?
    }

    /// 播放内置多风格合成测试音源（免登录测试模式零依赖真实出声）。
    pub fn play_synth(
        &self,
        style: impl Into<String>,
        sample_rate: u32,
        duration_ms: u64,
    ) -> AudioResult<()> {
        self.send(EngineCommand::PlaySynth {
            style: style.into(),
            sample_rate,
            duration_ms,
            reply: None,
        })
    }

    /// 同步打开内置合成测试音源（供桌面免登录演示模式真实出声与频谱渲染）。
    pub fn play_synth_sync(
        &self,
        style: impl Into<String>,
        sample_rate: u32,
        duration_ms: u64,
    ) -> AudioResult<()> {
        let (rtx, rrx) = mpsc::sync_channel(1);
        self.send(EngineCommand::PlaySynth {
            style: style.into(),
            sample_rate,
            duration_ms,
            reply: Some(rtx),
        })?;
        rrx.recv_timeout(Duration::from_secs(5))
            .map_err(|_| AudioError::Internal("等待合成音源打开超时".to_string()))?
    }

    /// 预加载下一首本地音频文件（无缝切歌 Gapless）。
    pub fn preload_next_file(&self, path: impl Into<PathBuf>) -> AudioResult<()> {
        self.send(EngineCommand::PreloadNextSource {
            source: DecoderInput::File(path.into()),
        })
    }

    /// 预加载下一首合成音源（用于免登录测试模式验证 Gapless 无缝衔接）。
    pub fn preload_next_synth(
        &self,
        style: impl Into<String>,
        sample_rate: u32,
        duration_ms: u64,
    ) -> AudioResult<()> {
        self.send(EngineCommand::PreloadNextSynth {
            style: style.into(),
            sample_rate,
            duration_ms,
        })
    }

    pub fn pause(&self) -> AudioResult<()> {
        self.send(EngineCommand::Pause { reply: None })
    }

    pub fn pause_sync(&self) -> AudioResult<()> {
        let (rtx, rrx) = mpsc::sync_channel(1);
        self.send(EngineCommand::Pause { reply: Some(rtx) })?;
        rrx.recv_timeout(Duration::from_secs(2))
            .map_err(|_| AudioError::Internal("等待音频暂停超时".to_string()))?
    }

    pub fn resume(&self) -> AudioResult<()> {
        self.send(EngineCommand::Resume { reply: None })
    }

    pub fn resume_sync(&self) -> AudioResult<()> {
        let (rtx, rrx) = mpsc::sync_channel(1);
        self.send(EngineCommand::Resume { reply: Some(rtx) })?;
        rrx.recv_timeout(Duration::from_secs(2))
            .map_err(|_| AudioError::Internal("等待音频恢复超时".to_string()))?
    }

    pub fn stop(&self) -> AudioResult<()> {
        self.send(EngineCommand::Stop)
    }

    pub fn seek_ms(&self, position_ms: u64) -> AudioResult<()> {
        self.seek_ms_with_generation(position_ms).map(|_| ())
    }

    pub fn seek_ms_with_generation(&self, position_ms: u64) -> AudioResult<u64> {
        if !self.shared.seekable.load(Ordering::Relaxed) {
            return Err(AudioError::UnsupportedFormat("音源暂不支持拖动".to_owned()));
        }
        let gen = self.shared.seek_generation.fetch_add(1, Ordering::Relaxed) + 1;
        self.send(EngineCommand::Seek(position_ms))?;
        Ok(gen)
    }

    pub fn set_volume(&self, volume: f32) -> AudioResult<()> {
        self.send(EngineCommand::SetVolume(volume.clamp(0.0, 1.5)))
    }

    pub fn set_eq_preset(&self, preset: EqPreset) -> AudioResult<()> {
        self.send(EngineCommand::SetEqPreset(preset))
    }

    pub fn set_eq_gains(&self, gains_db: [f32; EQ_BAND_COUNT]) -> AudioResult<()> {
        self.send(EngineCommand::SetEqGains(gains_db))
    }

    /// 一次下发整套音效设置（10 段、前级、防削波、低音、声场、平衡）。
    pub fn set_dsp(&self, settings: DspSettings) -> AudioResult<()> {
        self.send(EngineCommand::SetDsp(settings))
    }

    pub fn set_crossfade_ms(&self, crossfade_ms: u32) -> AudioResult<()> {
        self.shared
            .crossfade_ms
            .store(crossfade_ms.min(12_000), Ordering::Relaxed);
        self.send(EngineCommand::SetCrossfadeMs(crossfade_ms.min(12_000)))
    }

    pub fn set_output_device(&self, device_id: Option<String>, exclusive: bool) -> AudioResult<()> {
        self.send(EngineCommand::SetOutputDevice {
            device_id,
            exclusive,
            reply: None,
        })
    }

    pub fn set_output_device_sync(
        &self,
        device_id: Option<String>,
        exclusive: bool,
    ) -> AudioResult<()> {
        let (rtx, rrx) = mpsc::sync_channel(1);
        self.send(EngineCommand::SetOutputDevice {
            device_id,
            exclusive,
            reply: Some(rtx),
        })?;
        rrx.recv_timeout(Duration::from_secs(5))
            .map_err(|_| AudioError::Internal("等待切换音频输出设备超时".to_string()))?
    }

    pub fn read_seek_generation(&self) -> u64 {
        self.shared.seek_generation.load(Ordering::Relaxed)
    }

    pub fn read_frame_sequence(&self) -> u64 {
        self.shared.frame_sequence.load(Ordering::Relaxed)
    }

    pub fn set_replay_gain_mode(&self, mode: ReplayGainMode) -> AudioResult<()> {
        self.send(EngineCommand::SetReplayGainMode(mode))
    }

    pub fn set_exclusive(&self, exclusive: bool) -> AudioResult<()> {
        self.send(EngineCommand::SetExclusive(exclusive))
    }

    /// 零锁读取 32 段出声对齐 FFT 频谱与峰值保持数组。
    pub fn read_spectrum(&self) -> ([f32; 32], [f32; 32]) {
        self.shared.spectrum.load()
    }

    /// 零锁读取播放时钟 `(position_ms, duration_ms, is_playing)`。
    pub fn read_clock(&self) -> (u64, u64, bool) {
        (
            self.shared.position_ms.load(Ordering::Relaxed),
            self.shared.duration_ms.load(Ordering::Relaxed),
            self.shared.is_playing.load(Ordering::Relaxed),
        )
    }

    /// 导出引擎完整状态快照。
    pub fn snapshot(&self) -> EngineSnapshot {
        EngineSnapshot {
            backend: self.shared.backend_name.to_string(),
            is_playing: self.shared.is_playing.load(Ordering::Relaxed),
            position_ms: self.shared.position_ms.load(Ordering::Relaxed),
            duration_ms: self.shared.duration_ms.load(Ordering::Relaxed),
            sample_rate: self.shared.sample_rate.load(Ordering::Relaxed),
            bit_depth: self.shared.bit_depth.load(Ordering::Relaxed) as u16,
            share_mode: if self.shared.exclusive.load(Ordering::Relaxed) {
                OutputShareMode::Exclusive
            } else {
                OutputShareMode::Shared
            },
            volume: f32::from_bits(self.shared.volume_bits.load(Ordering::Relaxed)),
            eq_preset: *self.shared.eq_preset.lock().unwrap(),
            eq_gains_db: *self.shared.eq_gains.lock().unwrap(),
            stereo_width: f32::from_bits(self.shared.stereo_width_bits.load(Ordering::Relaxed)),
            output_latency_ms: self.shared.output_latency_ms.load(Ordering::Relaxed),
            gapless_preloaded: self.shared.gapless_preloaded.load(Ordering::Relaxed),
            last_error: self.shared.last_error.lock().unwrap().clone(),
        }
    }

    fn send(&self, cmd: EngineCommand) -> AudioResult<()> {
        self.tx
            .send(cmd)
            .map_err(|_| AudioError::Internal("音频引擎工作线程已退出".to_string()))
    }
}

impl Drop for DesktopAudioEngine {
    fn drop(&mut self) {
        let _ = self.tx.send(EngineCommand::Shutdown);
        if let Some(handle) = self.worker.take() {
            let _ = handle.join();
        }
    }
}

fn run_audio_worker(
    mut backend: Box<dyn AudioBackend>,
    rx: mpsc::Receiver<EngineCommand>,
    shared: Arc<SharedAtomics>,
    spectrum_snap: Arc<SpectrumSnapshot>,
) {
    let mut current_source: Option<Box<dyn PcmSource>> = None;
    let mut next_source: Option<Box<dyn PcmSource>> = None;
    let mut is_playing = false;
    let mut share_mode = OutputShareMode::Shared;
    let mut volume = 0.85f32;
    let mut selected_device_id: Option<String> = None;
    let mut eq = SmoothEq::new(48_000);
    let mut rg = ReplayGainLimiter::default();
    let mut fade = FadeProcessor::default();
    let mut spectrum = SpectrumAnalyzer32::new(48_000, spectrum_snap);
    let mut pcm_buf = Vec::with_capacity(2048);
    let mut playout_clock_ms: u64 = 0;

    let open_output_for_source = |backend: &mut Box<dyn AudioBackend>,
                                  device_id: Option<&str>,
                                  src: &dyn PcmSource,
                                  mode: OutputShareMode,
                                  eq: &mut SmoothEq,
                                  spectrum: &mut SpectrumAnalyzer32,
                                  shared: &SharedAtomics|
     -> AudioResult<()> {
        let info = src.format_info();
        let negotiated = backend.open(
            device_id,
            OutputStreamConfig {
                sample_rate: info.sample_rate,
                channels: info.channels,
                bit_depth: info.bit_depth.max(16),
                share_mode: mode,
            },
        )?;
        eq.set_sample_rate(negotiated.sample_rate);
        spectrum.set_sample_rate(negotiated.sample_rate);
        shared
            .sample_rate
            .store(negotiated.sample_rate, Ordering::Relaxed);
        shared
            .bit_depth
            .store(negotiated.bit_depth as u32, Ordering::Relaxed);
        shared
            .duration_ms
            .store(info.duration_ms, Ordering::Relaxed);
        shared.seekable.store(src.is_seekable(), Ordering::Relaxed);
        shared
            .output_latency_ms
            .store(backend.output_latency_ms(), Ordering::Relaxed);
        Ok(())
    };

    loop {
        // 消费全部挂起控制命令
        loop {
            let cmd = if is_playing {
                match rx.try_recv() {
                    Ok(c) => Some(c),
                    Err(mpsc::TryRecvError::Empty) => None,
                    Err(mpsc::TryRecvError::Disconnected) => Some(EngineCommand::Shutdown),
                }
            } else {
                match rx.recv_timeout(Duration::from_millis(20)) {
                    Ok(c) => Some(c),
                    Err(mpsc::RecvTimeoutError::Timeout) => None,
                    Err(mpsc::RecvTimeoutError::Disconnected) => Some(EngineCommand::Shutdown),
                }
            };

            let Some(cmd) = cmd else {
                break;
            };

            match cmd {
                EngineCommand::Shutdown => {
                    let _ = backend.close();
                    shared.is_playing.store(false, Ordering::Relaxed);
                    return;
                }
                EngineCommand::PlaySource {
                    source,
                    track_gain_db,
                    album_gain_db,
                    peak,
                    reply,
                } => {
                    let res = match source.open() {
                        Ok(dec) => {
                            rg.configure_for_track(track_gain_db, album_gain_db, peak);
                            match open_output_for_source(
                                &mut backend,
                                selected_device_id.as_deref(),
                                dec.as_ref(),
                                share_mode,
                                &mut eq,
                                &mut spectrum,
                                &shared,
                            ) {
                                Ok(()) => {
                                    *shared.last_error.lock().unwrap() = None;
                                    fade.start_ramp(0.0, 1.0, 20, dec.format_info().sample_rate);
                                    current_source = Some(dec);
                                    is_playing = true;
                                    shared.position_ms.store(0, Ordering::Relaxed);
                                    shared.is_playing.store(true, Ordering::Relaxed);
                                    Ok(())
                                }
                                Err(e) => {
                                    *shared.last_error.lock().unwrap() = Some(e.to_string());
                                    is_playing = false;
                                    current_source = None;
                                    shared.is_playing.store(false, Ordering::Relaxed);
                                    Err(e)
                                }
                            }
                        }
                        Err(e) => {
                            *shared.last_error.lock().unwrap() = Some(e.to_string());
                            is_playing = false;
                            current_source = None;
                            shared.is_playing.store(false, Ordering::Relaxed);
                            Err(e)
                        }
                    };
                    if let Some(tx) = reply {
                        let _ = tx.send(res);
                    }
                }
                EngineCommand::PlaySynth {
                    style,
                    sample_rate,
                    duration_ms,
                    reply,
                } => {
                    let src = SynthAudioSource::new(style, sample_rate, duration_ms);
                    rg.configure_for_track(Some(-2.0), None, Some(0.95));
                    let res = match open_output_for_source(
                        &mut backend,
                        selected_device_id.as_deref(),
                        &src,
                        share_mode,
                        &mut eq,
                        &mut spectrum,
                        &shared,
                    ) {
                        Ok(()) => {
                            *shared.last_error.lock().unwrap() = None;
                            fade.start_ramp(0.0, 1.0, 20, sample_rate);
                            current_source = Some(Box::new(src));
                            is_playing = true;
                            shared.position_ms.store(0, Ordering::Relaxed);
                            shared.is_playing.store(true, Ordering::Relaxed);
                            Ok(())
                        }
                        Err(e) => {
                            *shared.last_error.lock().unwrap() = Some(e.to_string());
                            is_playing = false;
                            current_source = None;
                            shared.is_playing.store(false, Ordering::Relaxed);
                            Err(e)
                        }
                    };
                    if let Some(tx) = reply {
                        let _ = tx.send(res);
                    }
                }
                EngineCommand::PreloadNextSource { source } => {
                    if let Ok(dec) = source.open() {
                        next_source = Some(dec);
                        shared.gapless_preloaded.store(true, Ordering::Relaxed);
                    }
                }
                EngineCommand::PreloadNextSynth {
                    style,
                    sample_rate,
                    duration_ms,
                } => {
                    next_source = Some(Box::new(SynthAudioSource::new(
                        style,
                        sample_rate,
                        duration_ms,
                    )));
                    shared.gapless_preloaded.store(true, Ordering::Relaxed);
                }
                EngineCommand::Pause { reply } => {
                    is_playing = false;
                    shared.is_playing.store(false, Ordering::Relaxed);
                    let _ = backend.flush();
                    if let Some(tx) = reply {
                        let _ = tx.send(Ok(()));
                    }
                }
                EngineCommand::Resume { reply } => {
                    let res = if current_source.is_some() {
                        if !is_playing {
                            let sr = shared.sample_rate.load(Ordering::Relaxed);
                            fade.start_ramp(0.0, 1.0, 20, sr);
                            is_playing = true;
                            shared.is_playing.store(true, Ordering::Relaxed);
                        }
                        Ok(())
                    } else {
                        Err(AudioError::Internal("尚未加载可播放的音频源".to_string()))
                    };
                    if let Some(tx) = reply {
                        let _ = tx.send(res);
                    }
                }
                EngineCommand::Stop => {
                    is_playing = false;
                    current_source = None;
                    shared.is_playing.store(false, Ordering::Relaxed);
                    shared.position_ms.store(0, Ordering::Relaxed);
                    shared.seekable.store(true, Ordering::Relaxed);
                    let _ = backend.flush();
                }
                EngineCommand::Seek(target_ms) => {
                    if let Some(src) = current_source.as_mut() {
                        if let Ok(actual) = src.seek_ms(target_ms) {
                            shared.position_ms.store(actual, Ordering::Relaxed);
                            let _ = backend.flush();
                            let sr = src.format_info().sample_rate;
                            fade.start_ramp(0.0, 1.0, 15, sr);
                        }
                    }
                }
                EngineCommand::SetVolume(v) => {
                    volume = v;
                    shared.volume_bits.store(v.to_bits(), Ordering::Relaxed);
                }
                EngineCommand::SetEqPreset(preset) => {
                    eq.set_preset(preset);
                    *shared.eq_preset.lock().unwrap() = preset;
                    *shared.eq_gains.lock().unwrap() = eq.gains_db();
                    shared
                        .stereo_width_bits
                        .store(eq.stereo_width().to_bits(), Ordering::Relaxed);
                }
                EngineCommand::SetEqGains(gains) => {
                    eq.set_gains_db(gains);
                    *shared.eq_gains.lock().unwrap() = eq.gains_db();
                }
                EngineCommand::SetDsp(settings) => {
                    eq.set_settings(settings);
                    *shared.eq_gains.lock().unwrap() = eq.gains_db();
                    shared
                        .stereo_width_bits
                        .store(eq.stereo_width().to_bits(), Ordering::Relaxed);
                }
                EngineCommand::SetCrossfadeMs(ms) => {
                    shared.crossfade_ms.store(ms, Ordering::Relaxed);
                }
                EngineCommand::SetOutputDevice {
                    device_id,
                    exclusive,
                    reply,
                } => {
                    let prev_device = selected_device_id.clone();
                    let prev_mode = share_mode;
                    selected_device_id = device_id;
                    share_mode = if exclusive {
                        OutputShareMode::Exclusive
                    } else {
                        OutputShareMode::Shared
                    };
                    shared.exclusive.store(exclusive, Ordering::Relaxed);
                    let res = if let Some(src) = current_source.as_deref() {
                        match open_output_for_source(
                            &mut backend,
                            selected_device_id.as_deref(),
                            src,
                            share_mode,
                            &mut eq,
                            &mut spectrum,
                            &shared,
                        ) {
                            Ok(()) => {
                                *shared.last_error.lock().unwrap() = None;
                                Ok(())
                            }
                            Err(e) => {
                                *shared.last_error.lock().unwrap() = Some(e.to_string());
                                // 切换独占或指定设备失败时，恢复原配置避免播放中断
                                selected_device_id = prev_device;
                                share_mode = prev_mode;
                                shared.exclusive.store(
                                    prev_mode == OutputShareMode::Exclusive,
                                    Ordering::Relaxed,
                                );
                                let _ = open_output_for_source(
                                    &mut backend,
                                    selected_device_id.as_deref(),
                                    src,
                                    share_mode,
                                    &mut eq,
                                    &mut spectrum,
                                    &shared,
                                );
                                Err(e)
                            }
                        }
                    } else {
                        Ok(())
                    };
                    if let Some(tx) = reply {
                        let _ = tx.send(res);
                    }
                }
                EngineCommand::SetReplayGainMode(mode) => {
                    rg.mode = mode;
                }
                EngineCommand::SetExclusive(excl) => {
                    share_mode = if excl {
                        OutputShareMode::Exclusive
                    } else {
                        OutputShareMode::Shared
                    };
                    shared.exclusive.store(excl, Ordering::Relaxed);
                    if let Some(src) = current_source.as_deref() {
                        let _ = open_output_for_source(
                            &mut backend,
                            selected_device_id.as_deref(),
                            src,
                            share_mode,
                            &mut eq,
                            &mut spectrum,
                            &shared,
                        );
                    }
                }
            }
        }

        if !is_playing {
            continue;
        }

        let Some(src) = current_source.as_mut() else {
            is_playing = false;
            shared.is_playing.store(false, Ordering::Relaxed);
            continue;
        };

        // 读取 1024 帧（~21ms @ 48kHz）送入 32-bit float DSP 管线
        match src.read_frames(&mut pcm_buf, 1024) {
            Ok(0) => {
                // 到达曲目末尾：若有预加载的下一首，执行 Gapless 无缝衔接！
                if let Some(upcoming) = next_source.take() {
                    shared.gapless_preloaded.store(false, Ordering::Relaxed);
                    let need_reopen = backend
                        .active_config()
                        .map(|c| c.sample_rate != upcoming.format_info().sample_rate)
                        .unwrap_or(true);
                    if need_reopen {
                        let _ = open_output_for_source(
                            &mut backend,
                            selected_device_id.as_deref(),
                            upcoming.as_ref(),
                            share_mode,
                            &mut eq,
                            &mut spectrum,
                            &shared,
                        );
                    } else {
                        shared
                            .duration_ms
                            .store(upcoming.format_info().duration_ms, Ordering::Relaxed);
                        shared
                            .seekable
                            .store(upcoming.is_seekable(), Ordering::Relaxed);
                    }
                    shared.position_ms.store(0, Ordering::Relaxed);
                    current_source = Some(upcoming);
                } else {
                    is_playing = false;
                    shared.is_playing.store(false, Ordering::Relaxed);
                }
            }
            Ok(frames) => {
                eq.process_stereo_interleaved(&mut pcm_buf);
                rg.process_with_volume(&mut pcm_buf, volume);
                fade.process_stereo(&mut pcm_buf);

                let sr = src.format_info().sample_rate.max(8_000);
                let chunk_ms = (frames as u64 * 1000) / sr as u64;
                let latency_ms = backend.output_latency_ms();
                spectrum.push_stereo_pcm(&pcm_buf, playout_clock_ms, latency_ms);
                playout_clock_ms = playout_clock_ms.saturating_add(chunk_ms.max(1));
                spectrum.flush_due_frames(playout_clock_ms);
                shared.frame_sequence.fetch_add(1, Ordering::Relaxed);

                if let Err(e) = backend.write_interleaved_f32(&pcm_buf) {
                    *shared.last_error.lock().unwrap() = Some(e.to_string());
                    is_playing = false;
                    shared.is_playing.store(false, Ordering::Relaxed);
                    continue;
                }

                // 按输出延迟推算真实出声时刻
                let pos = src.position_ms().saturating_sub(latency_ms);
                shared.position_ms.store(pos, Ordering::Relaxed);
                // 无声卡测试后端按轻微节流推进，避免空转吃满单核同时保证测试高速完成
                if shared.backend_name == "null" {
                    thread::sleep(Duration::from_millis(2));
                }
            }
            Err(AudioError::Buffering) => {
                thread::sleep(Duration::from_millis(2));
            }
            Err(e) => {
                *shared.last_error.lock().unwrap() = Some(e.to_string());
                is_playing = false;
                shared.is_playing.store(false, Ordering::Relaxed);
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn engine_plays_synth_updates_spectrum_seeks_and_transitions_gapless() {
        let engine = DesktopAudioEngine::start(true);
        engine.set_eq_preset(EqPreset::Bass).unwrap();
        engine.set_exclusive(true).unwrap();
        engine.play_synth("ambient_teal", 48_000, 120).unwrap();
        engine
            .preload_next_synth("jazz_piano", 48_000, 300)
            .unwrap();

        // 等待后台线程解码并跑完第一首无缝切入第二首
        thread::sleep(Duration::from_millis(80));
        let snap = engine.snapshot();
        assert_eq!(snap.share_mode, OutputShareMode::Exclusive);
        assert_eq!(snap.eq_preset, EqPreset::Bass);

        let (bars, peaks) = engine.read_spectrum();
        let total_energy: f32 = bars.iter().sum();
        assert!(total_energy > 0.1, "频谱快照应产出非零能量");
        assert!(peaks.iter().zip(bars.iter()).all(|(p, b)| *p >= *b - 1e-4));

        engine.seek_ms(100).unwrap();
        thread::sleep(Duration::from_millis(20));
        engine.pause().unwrap();
        thread::sleep(Duration::from_millis(20));
        let (_, _, playing) = engine.read_clock();
        assert!(!playing);
    }

    #[test]
    fn play_file_sync_reports_error_for_missing_path_and_play_synth_sync_succeeds() {
        let engine = DesktopAudioEngine::start(true);
        let err = engine.play_file_sync("sandbox-cache://not-a-real-file", None, None, None);
        assert!(err.is_err(), "不存在的路径必须同步返回错误而非静默吞错");

        engine
            .play_synth_sync("ambient_teal", 48_000, 1_500)
            .unwrap();
        let (_, dur, playing) = engine.read_clock();
        assert!(playing);
        assert_eq!(dur, 1_500);

        engine.pause_sync().unwrap();
        let (_, _, playing_after_pause) = engine.read_clock();
        assert!(!playing_after_pause);
    }
}
