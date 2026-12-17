//! 桌面端音频解码层：基于 `symphonia` 支持 FLAC / WAV / MP3 / AAC / ALAC，
//! 并内置多风格合成测试音源（供免登录测试模式零依赖真实出声与频谱/EQ 验证）。

use std::f32::consts::TAU;
use std::fs::File;
use std::io::Cursor;
use std::path::Path;
use std::sync::Arc;

use serde::{Deserialize, Serialize};
use symphonia::core::audio::SampleBuffer;
use symphonia::core::codecs::{Decoder, DecoderOptions, CODEC_TYPE_NULL};
use symphonia::core::errors::Error as SymphoniaError;
use symphonia::core::formats::{FormatOptions, FormatReader, SeekMode, SeekTo};
use symphonia::core::io::{MediaSource, MediaSourceStream};
use symphonia::core::meta::MetadataOptions;
use symphonia::core::probe::Hint;
use symphonia::core::units::Time;

use crate::error::{AudioError, AudioResult};
use crate::range_source::{HttpRangeSource, ReadGeneration};

/// 音频流格式元信息。
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct AudioFormatInfo {
    pub sample_rate: u32,
    pub channels: u16,
    pub bit_depth: u16,
    pub duration_ms: u64,
    pub codec_name: String,
}

/// 统一的 32-bit float PCM 解码源接口。
pub trait PcmSource: Send {
    /// 获取音频格式元信息。
    fn format_info(&self) -> &AudioFormatInfo;

    fn is_seekable(&self) -> bool {
        true
    }

    /// 读取下一块交错 32-bit float PCM 帧（最多 `max_frames` 帧，每帧包含 `channels` 个采样点）。
    /// 返回 `Ok(0)` 表示播放至文件末尾（EOF）。
    fn read_frames(&mut self, out: &mut Vec<f32>, max_frames: usize) -> AudioResult<usize>;

    /// 精确跳转到指定毫秒位置。
    fn seek_ms(&mut self, position_ms: u64) -> AudioResult<u64>;

    /// 返回当前已解码位置（毫秒）。
    fn position_ms(&self) -> u64;
}

/// 基于 `symphonia` 的真实音频文件/内存流解码器（FLAC / WAV / MP3 / AAC / ALAC）。
pub struct SymphoniaDecoder {
    format: Box<dyn FormatReader>,
    decoder: Box<dyn Decoder>,
    track_id: u32,
    info: AudioFormatInfo,
    pending: Vec<f32>,
    pending_offset: usize,
    decoded_frames: u64,
}

impl SymphoniaDecoder {
    pub(crate) fn open_http(
        agent: ureq::Agent,
        url: String,
        bearer: Option<String>,
        cache: Option<&Path>,
    ) -> AudioResult<(Self, Arc<ReadGeneration>, bool)> {
        let generation = Arc::new(ReadGeneration::default());
        let source = HttpRangeSource::open(agent, url, bearer, cache, generation.clone())?;
        let seekable = source.is_seekable();
        let stream = MediaSourceStream::new(Box::new(source), Default::default());
        Ok((Self::from_mss(stream, Hint::new())?, generation, seekable))
    }

    /// 从本地文件路径打开解码器。
    pub fn open_file(path: impl AsRef<Path>) -> AudioResult<Self> {
        let path = path.as_ref();
        let file = File::open(path)?;
        let mut hint = Hint::new();
        if let Some(ext) = path.extension().and_then(|e| e.to_str()) {
            hint.with_extension(ext);
        }
        let mss = MediaSourceStream::new(Box::new(file), Default::default());
        Self::from_mss(mss, hint)
    }

    /// 从内存字节缓冲打开解码器（适合测试与内存缓存播放）。
    pub fn open_bytes(bytes: Vec<u8>, extension_hint: Option<&str>) -> AudioResult<Self> {
        let mut hint = Hint::new();
        if let Some(ext) = extension_hint {
            hint.with_extension(ext);
        }
        let cursor = Cursor::new(bytes);
        let mss = MediaSourceStream::new(Box::new(cursor), Default::default());
        Self::from_mss(mss, hint)
    }

    fn from_mss(mss: MediaSourceStream, hint: Hint) -> AudioResult<Self> {
        let probed = symphonia::default::get_probe()
            .format(
                &hint,
                mss,
                &FormatOptions::default(),
                &MetadataOptions::default(),
            )
            .map_err(|e| AudioError::Decode(format!("音频格式探测失败: {}", e)))?;

        let format = probed.format;
        let track = format
            .tracks()
            .iter()
            .find(|t| t.codec_params.codec != CODEC_TYPE_NULL)
            .ok_or_else(|| AudioError::UnsupportedFormat("未找到有效音频轨".to_string()))?;

        let track_id = track.id;
        let params = track.codec_params.clone();
        let sample_rate = params.sample_rate.unwrap_or(44_100);
        let channels = params.channels.map(|c| c.count() as u16).unwrap_or(2);
        let bit_depth = params.bits_per_sample.unwrap_or(16) as u16;
        let duration_ms = match (params.n_frames, params.sample_rate) {
            (Some(frames), Some(sr)) if sr > 0 => (frames * 1000) / sr as u64,
            _ => 0,
        };
        let codec_name = format!("{:?}", params.codec);

        let decoder = symphonia::default::get_codecs()
            .make(&params, &DecoderOptions::default())
            .map_err(|e| AudioError::Decode(format!("解码器初始化失败: {}", e)))?;

        Ok(Self {
            format,
            decoder,
            track_id,
            info: AudioFormatInfo {
                sample_rate,
                channels,
                bit_depth,
                duration_ms,
                codec_name,
            },
            pending: Vec::new(),
            pending_offset: 0,
            decoded_frames: 0,
        })
    }

    fn decode_next_packet(&mut self) -> AudioResult<bool> {
        loop {
            let packet = match self.format.next_packet() {
                Ok(p) => p,
                Err(SymphoniaError::IoError(ref e))
                    if e.kind() == std::io::ErrorKind::UnexpectedEof =>
                {
                    return Ok(false);
                }
                Err(SymphoniaError::ResetRequired) => {
                    self.decoder.reset();
                    continue;
                }
                Err(e) => return Err(AudioError::Decode(e.to_string())),
            };

            if packet.track_id() != self.track_id {
                continue;
            }

            let decoded = match self.decoder.decode(&packet) {
                Ok(buf) => buf,
                Err(SymphoniaError::DecodeError(_)) => continue,
                Err(e) => return Err(AudioError::Decode(e.to_string())),
            };

            let spec = *decoded.spec();
            let mut sample_buf = SampleBuffer::<f32>::new(decoded.capacity() as u64, spec);
            sample_buf.copy_interleaved_ref(decoded);
            self.pending.clear();
            self.pending.extend_from_slice(sample_buf.samples());
            self.pending_offset = 0;
            return Ok(true);
        }
    }
}

impl PcmSource for SymphoniaDecoder {
    fn format_info(&self) -> &AudioFormatInfo {
        &self.info
    }

    fn read_frames(&mut self, out: &mut Vec<f32>, max_frames: usize) -> AudioResult<usize> {
        out.clear();
        let ch = self.info.channels.max(1) as usize;
        let target_samples = max_frames * ch;

        while out.len() < target_samples {
            if self.pending_offset < self.pending.len() {
                let avail = self.pending.len() - self.pending_offset;
                let need = target_samples - out.len();
                let take = avail.min(need);
                out.extend_from_slice(
                    &self.pending[self.pending_offset..self.pending_offset + take],
                );
                self.pending_offset += take;
            } else if !self.decode_next_packet()? {
                break;
            }
        }

        let frames = out.len() / ch;
        self.decoded_frames += frames as u64;
        Ok(frames)
    }

    fn seek_ms(&mut self, position_ms: u64) -> AudioResult<u64> {
        let secs = position_ms / 1000;
        let frac = (position_ms % 1000) as f64 / 1000.0;
        let seeked = self
            .format
            .seek(
                SeekMode::Accurate,
                SeekTo::Time {
                    time: Time::new(secs, frac),
                    track_id: Some(self.track_id),
                },
            )
            .map_err(|e| AudioError::Decode(format!("Seek 失败: {}", e)))?;

        self.decoder.reset();
        self.pending.clear();
        self.pending_offset = 0;
        self.decoded_frames = seeked.actual_ts;
        let actual_ms = if self.info.sample_rate > 0 {
            (seeked.actual_ts * 1000) / self.info.sample_rate as u64
        } else {
            position_ms
        };
        Ok(actual_ms)
    }

    fn position_ms(&self) -> u64 {
        if self.info.sample_rate == 0 {
            return 0;
        }
        (self.decoded_frames * 1000) / self.info.sample_rate as u64
    }
}

/// 免登录测试模式多风格合成测试音源（零外部文件依赖，真实可播、含低/中/高频富谐波以驱动 32 段频谱和 10 段 EQ）。
pub struct SynthAudioSource {
    info: AudioFormatInfo,
    style: String,
    total_frames: u64,
    cursor_frame: u64,
}

impl SynthAudioSource {
    /// 创建一个指定风格、采样率与时长的立体声合成乐音源。
    pub fn new(style: impl Into<String>, sample_rate: u32, duration_ms: u64) -> Self {
        let style = style.into();
        let total_frames = (sample_rate as u64 * duration_ms) / 1000;
        Self {
            info: AudioFormatInfo {
                sample_rate,
                channels: 2,
                bit_depth: 32,
                duration_ms,
                codec_name: format!("SYNTH({})", style),
            },
            style,
            total_frames,
            cursor_frame: 0,
        }
    }

    fn chord_freqs(&self, chord_step: usize) -> (f32, [f32; 3], f32) {
        // (低音根音, 三和弦频率, 高频泛音频率)
        match self.style.as_str() {
            "deep_bass" | "rock_synth" => {
                let roots = [55.0, 65.41, 73.42, 49.0];
                let r = roots[chord_step % roots.len()];
                (r, [r * 2.0, r * 3.0, r * 4.0], r * 16.0)
            }
            "jazz_piano" | "classical_strings" => {
                let chords = [
                    (130.81, [261.63, 329.63, 392.00], 3135.96),
                    (146.83, [293.66, 349.23, 440.00], 3520.00),
                    (196.00, [246.94, 329.63, 392.00], 3951.07),
                    (164.81, [261.63, 329.63, 493.88], 4186.01),
                ];
                chords[chord_step % chords.len()]
            }
            _ => {
                // ambient_teal / piano_ballad / acoustic_vocal 默认温暖和声进行
                let chords = [
                    (110.0, [220.0, 261.63, 329.63], 2637.02),
                    (87.31, [174.61, 220.00, 261.63], 2093.00),
                    (130.81, [261.63, 329.63, 392.00], 3135.96),
                    (98.00, [196.00, 246.94, 293.66], 2349.32),
                ];
                chords[chord_step % chords.len()]
            }
        }
    }
}

impl PcmSource for SynthAudioSource {
    fn format_info(&self) -> &AudioFormatInfo {
        &self.info
    }

    fn read_frames(&mut self, out: &mut Vec<f32>, max_frames: usize) -> AudioResult<usize> {
        out.clear();
        if self.cursor_frame >= self.total_frames {
            return Ok(0);
        }
        let remain = (self.total_frames - self.cursor_frame) as usize;
        let frames = max_frames.min(remain);
        out.reserve(frames * 2);

        let sr = self.info.sample_rate as f32;
        for i in 0..frames {
            let n = self.cursor_frame + i as u64;
            let t = n as f32 / sr;
            let chord_step = (t / 2.0) as usize;
            let (bass_f, triad, shimmer_f) = self.chord_freqs(chord_step);

            // 呼吸感包络，避免生硬方波
            let beat_env = 0.65 + 0.35 * (TAU * 0.5 * t).sin();
            let bass = 0.24 * (TAU * bass_f * t).sin();
            let pad = 0.14 * (TAU * triad[0] * t).sin()
                + 0.11 * (TAU * triad[1] * t).sin()
                + 0.09 * (TAU * triad[2] * t).sin();
            let shimmer = 0.05 * (TAU * shimmer_f * t).sin() * (0.5 + 0.5 * (TAU * 1.5 * t).sin());

            let left = (bass + pad * beat_env + shimmer).clamp(-0.95, 0.95);
            let right = (bass + pad * (1.2 - 0.2 * beat_env) + shimmer * 0.9).clamp(-0.95, 0.95);
            out.push(left);
            out.push(right);
        }

        self.cursor_frame += frames as u64;
        Ok(frames)
    }

    fn seek_ms(&mut self, position_ms: u64) -> AudioResult<u64> {
        let target_frame =
            ((position_ms * self.info.sample_rate as u64) / 1000).min(self.total_frames);
        self.cursor_frame = target_frame;
        Ok(self.position_ms())
    }

    fn position_ms(&self) -> u64 {
        (self.cursor_frame * 1000) / self.info.sample_rate.max(1) as u64
    }
}

/// 生成标准 16-bit PCM WAV 字节流（供测试与本地临时试音文件验证 Symphonia 真实解码链路）。
pub fn encode_test_wav_bytes(sample_rate: u32, duration_ms: u64, freq_hz: f32) -> Vec<u8> {
    let channels: u16 = 2;
    let bits_per_sample: u16 = 16;
    let num_frames = ((sample_rate as u64 * duration_ms) / 1000) as usize;
    let data_bytes = (num_frames * channels as usize * (bits_per_sample / 8) as usize) as u32;
    let mut buf = Vec::with_capacity(44 + data_bytes as usize);

    buf.extend_from_slice(b"RIFF");
    buf.extend_from_slice(&(36 + data_bytes).to_le_bytes());
    buf.extend_from_slice(b"WAVE");
    buf.extend_from_slice(b"fmt ");
    buf.extend_from_slice(&16u32.to_le_bytes());
    buf.extend_from_slice(&1u16.to_le_bytes()); // PCM
    buf.extend_from_slice(&channels.to_le_bytes());
    buf.extend_from_slice(&sample_rate.to_le_bytes());
    let byte_rate = sample_rate * channels as u32 * (bits_per_sample / 8) as u32;
    buf.extend_from_slice(&byte_rate.to_le_bytes());
    let block_align = channels * (bits_per_sample / 8);
    buf.extend_from_slice(&block_align.to_le_bytes());
    buf.extend_from_slice(&bits_per_sample.to_le_bytes());
    buf.extend_from_slice(b"data");
    buf.extend_from_slice(&data_bytes.to_le_bytes());

    for n in 0..num_frames {
        let t = n as f32 / sample_rate as f32;
        let sample = (0.5 * (TAU * freq_hz * t).sin() * i16::MAX as f32) as i16;
        buf.extend_from_slice(&sample.to_le_bytes());
        buf.extend_from_slice(&sample.to_le_bytes());
    }
    buf
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn symphonia_decodes_and_seeks_real_wav() {
        let wav = encode_test_wav_bytes(48_000, 1_000, 440.0);
        let mut dec = SymphoniaDecoder::open_bytes(wav, Some("wav")).unwrap();
        assert_eq!(dec.format_info().sample_rate, 48_000);
        assert_eq!(dec.format_info().channels, 2);
        assert_eq!(dec.format_info().duration_ms, 1_000);

        let mut buf = Vec::new();
        let frames = dec.read_frames(&mut buf, 1024).unwrap();
        assert_eq!(frames, 1024);
        assert_eq!(buf.len(), 2048);

        let seeked = dec.seek_ms(500).unwrap();
        assert!((seeked as i64 - 500).abs() < 30);
    }

    #[test]
    fn synth_source_produces_non_silent_audio_and_seeks() {
        let mut src = SynthAudioSource::new("ambient_teal", 48_000, 5_000);
        let mut buf = Vec::new();
        let frames = src.read_frames(&mut buf, 512).unwrap();
        assert_eq!(frames, 512);
        let energy: f32 = buf.iter().map(|s| s * s).sum();
        assert!(energy > 1.0);

        assert_eq!(src.seek_ms(2_500).unwrap(), 2_500);
    }
}
