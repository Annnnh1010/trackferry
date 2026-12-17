//! Windows WASAPI 共享模式与独占模式（位完美）输出后端。
//!
//! 在 Windows 目标平台下通过 `windows` crate 直接调用：
//! - `IMMDeviceEnumerator` 枚举音频端点设备
//! - `IAudioClient::IsFormatSupported` 自动协商 44.1k–192k / 24–32bit 格式
//! - `AUDCLNT_SHAREMODE_SHARED` 与 `AUDCLNT_SHAREMODE_EXCLUSIVE`
//! - 事件驱动（`AUDCLNT_STREAMFLAGS_EVENTCALLBACK` + `WaitForSingleObject`）低抖动缓冲填充
//! - `IAudioRenderClient` 写入 PCM 数据并报告硬件延迟

use crate::error::{AudioError, AudioResult};
#[cfg(target_os = "windows")]
use crate::output::OutputShareMode;
use crate::output::{AudioBackend, AudioDeviceInfo, OutputStreamConfig};

/// WASAPI 独占模式常见支持的发烧级采样率阶梯。
pub const WASAPI_SUPPORTED_RATES: [u32; 6] = [44_100, 48_000, 88_200, 96_000, 176_400, 192_000];

/// Windows WASAPI 后端实现。
pub struct WasapiBackend {
    active: Option<OutputStreamConfig>,
    latency_ms: u64,
    #[cfg(target_os = "windows")]
    inner: Option<win_impl::WasapiStream>,
}

impl Default for WasapiBackend {
    fn default() -> Self {
        Self::new()
    }
}

impl WasapiBackend {
    pub fn new() -> Self {
        Self {
            active: None,
            latency_ms: 20,
            #[cfg(target_os = "windows")]
            inner: None,
        }
    }
}

impl AudioBackend for WasapiBackend {
    fn backend_name(&self) -> &'static str {
        "wasapi"
    }

    fn list_devices(&self) -> AudioResult<Vec<AudioDeviceInfo>> {
        #[cfg(target_os = "windows")]
        {
            win_impl::enumerate_render_devices()
        }
        #[cfg(not(target_os = "windows"))]
        {
            Ok(Vec::new())
        }
    }

    fn open(
        &mut self,
        device_id: Option<&str>,
        requested: OutputStreamConfig,
    ) -> AudioResult<OutputStreamConfig> {
        #[cfg(target_os = "windows")]
        {
            // W1：先释放旧流与独占锁，避免独占切歌/换设备时报 AUDCLNT_E_DEVICE_IN_USE
            let _ = self.close();
            let (stream, negotiated, latency_ms) = win_impl::open_stream(device_id, requested)?;
            self.inner = Some(stream);
            self.active = Some(negotiated);
            self.latency_ms = latency_ms;
            Ok(negotiated)
        }
        #[cfg(not(target_os = "windows"))]
        {
            let _ = (device_id, requested);
            Err(AudioError::OutputDevice(
                "WASAPI 输出后端仅在 Windows 平台可用".to_string(),
            ))
        }
    }

    fn write_interleaved_f32(&mut self, samples: &[f32]) -> AudioResult<usize> {
        #[cfg(target_os = "windows")]
        {
            let stream = self
                .inner
                .as_mut()
                .ok_or_else(|| AudioError::OutputDevice("WASAPI 流尚未打开".to_string()))?;
            stream.write_f32(samples)
        }
        #[cfg(not(target_os = "windows"))]
        {
            let _ = samples;
            Err(AudioError::OutputDevice(
                "WASAPI 输出后端仅在 Windows 平台可用".to_string(),
            ))
        }
    }

    fn output_latency_ms(&self) -> u64 {
        self.latency_ms
    }

    fn active_config(&self) -> Option<OutputStreamConfig> {
        self.active
    }

    fn flush(&mut self) -> AudioResult<()> {
        #[cfg(target_os = "windows")]
        if let Some(stream) = self.inner.as_mut() {
            stream.reset()?;
        }
        Ok(())
    }

    fn close(&mut self) -> AudioResult<()> {
        #[cfg(target_os = "windows")]
        {
            if let Some(mut stream) = self.inner.take() {
                stream.stop();
            }
        }
        self.active = None;
        Ok(())
    }
}

#[cfg(target_os = "windows")]
mod win_impl {
    use windows::core::{GUID, HSTRING, PWSTR};
    use windows::Win32::Foundation::{CloseHandle, HANDLE, S_OK, WAIT_OBJECT_0};
    use windows::Win32::Media::Audio::{
        eConsole, eRender, IAudioClient, IAudioRenderClient, IMMDevice, IMMDeviceEnumerator,
        MMDeviceEnumerator, AUDCLNT_BUFFERFLAGS_SILENT, AUDCLNT_E_BUFFER_SIZE_NOT_ALIGNED,
        AUDCLNT_SHAREMODE_EXCLUSIVE, AUDCLNT_SHAREMODE_SHARED, AUDCLNT_STREAMFLAGS_AUTOCONVERTPCM,
        AUDCLNT_STREAMFLAGS_EVENTCALLBACK, AUDCLNT_STREAMFLAGS_SRC_DEFAULT_QUALITY,
        DEVICE_STATE_ACTIVE, WAVEFORMATEX, WAVEFORMATEXTENSIBLE,
    };
    use windows::Win32::System::Com::{
        CoCreateInstance, CoInitializeEx, CoTaskMemFree, CLSCTX_ALL, COINIT_MULTITHREADED,
        STGM_READ,
    };
    use windows::Win32::System::Threading::{CreateEventW, WaitForSingleObject};
    use windows::Win32::UI::Shell::PropertiesSystem::PROPERTYKEY;

    use super::*;

    const WAVE_FORMAT_EXTENSIBLE_TAG: u16 = 0xFFFE;
    const KSDATAFORMAT_SUBTYPE_PCM_GUID: GUID =
        GUID::from_u128(0x00000001_0000_0010_8000_00aa00389b71);
    const KSDATAFORMAT_SUBTYPE_IEEE_FLOAT_GUID: GUID =
        GUID::from_u128(0x00000003_0000_0010_8000_00aa00389b71);

    // PKEY_Device_FriendlyName
    const PKEY_DEVICE_FRIENDLY_NAME: PROPERTYKEY = PROPERTYKEY {
        fmtid: GUID::from_u128(0xa45c254e_df1c_4efd_8020_67d146a850e0),
        pid: 14,
    };

    pub struct WasapiStream {
        client: IAudioClient,
        render: IAudioRenderClient,
        event_handle: HANDLE,
        buffer_frames: u32,
        channels: u16,
        is_float_output: bool,
        bits_per_sample: u16,
        started: bool,
    }

    unsafe impl Send for WasapiStream {}

    impl Drop for WasapiStream {
        fn drop(&mut self) {
            self.stop();
        }
    }

    impl WasapiStream {
        fn ensure_started(&mut self) -> AudioResult<()> {
            if self.started {
                return Ok(());
            }
            unsafe {
                // W2：事件驱动模式在 Start() 前先预填一块静音缓冲，防止部分独占驱动永不触发首帧事件
                if let Ok(padding) = self.client.GetCurrentPadding() {
                    let avail = self.buffer_frames.saturating_sub(padding);
                    if avail > 0 {
                        if let Ok(_ptr) = self.render.GetBuffer(avail) {
                            let _ = self
                                .render
                                .ReleaseBuffer(avail, AUDCLNT_BUFFERFLAGS_SILENT.0 as u32);
                        }
                    }
                }
                self.client
                    .Start()
                    .map_err(|e| AudioError::OutputDevice(format!("启动 WASAPI 流失败: {}", e)))?;
            }
            self.started = true;
            Ok(())
        }

        pub fn write_f32(&mut self, interleaved: &[f32]) -> AudioResult<usize> {
            self.ensure_started()?;
            let ch = self.channels.max(1) as usize;
            let total_frames = interleaved.len() / ch;
            let mut written = 0usize;
            let mut consecutive_timeouts = 0u32;

            while written < total_frames {
                let wait = unsafe { WaitForSingleObject(self.event_handle, 200) };
                if wait != WAIT_OBJECT_0 {
                    consecutive_timeouts += 1;
                    // W2：最多等待 2 秒（10 × 200ms），避免设备拔出/休眠导致音频线程永久死锁
                    if consecutive_timeouts >= 10 {
                        return Err(AudioError::OutputDevice(
                            "WASAPI 缓冲事件等待超时（输出设备可能已断开或被抢占）".to_string(),
                        ));
                    }
                    continue;
                }
                consecutive_timeouts = 0;

                let padding = unsafe {
                    self.client.GetCurrentPadding().map_err(|e| {
                        AudioError::OutputDevice(format!("GetCurrentPadding 失败: {}", e))
                    })?
                };
                let avail = self.buffer_frames.saturating_sub(padding) as usize;
                if avail == 0 {
                    continue;
                }
                let to_write = (total_frames - written).min(avail);
                let data_ptr = unsafe {
                    self.render
                        .GetBuffer(to_write as u32)
                        .map_err(|e| AudioError::OutputDevice(format!("GetBuffer 失败: {}", e)))?
                };

                let slice = &interleaved[written * ch..(written + to_write) * ch];
                unsafe {
                    if self.is_float_output {
                        let dst = std::slice::from_raw_parts_mut(data_ptr as *mut f32, slice.len());
                        dst.copy_from_slice(slice);
                    } else if self.bits_per_sample == 32 {
                        let dst = std::slice::from_raw_parts_mut(data_ptr as *mut i32, slice.len());
                        for (d, &s) in dst.iter_mut().zip(slice.iter()) {
                            // W3：使用 f64 避免 i32::MAX as f32 精度舍入溢出
                            *d = ((s.clamp(-1.0, 1.0) as f64) * 2_147_483_647.0) as i32;
                        }
                    } else {
                        let dst = std::slice::from_raw_parts_mut(data_ptr as *mut i16, slice.len());
                        for (d, &s) in dst.iter_mut().zip(slice.iter()) {
                            *d = ((s.clamp(-1.0, 1.0) as f64) * 32_767.0) as i16;
                        }
                    }
                    self.render.ReleaseBuffer(to_write as u32, 0).map_err(|e| {
                        AudioError::OutputDevice(format!("ReleaseBuffer 失败: {}", e))
                    })?;
                }
                written += to_write;
            }
            Ok(written)
        }

        pub fn reset(&mut self) -> AudioResult<()> {
            // W3：Pause / Stop 触发 flush 时仅 Stop + Reset，不重新 Start 避免硬件空转；下次写入自动恢复
            unsafe {
                let _ = self.client.Stop();
                let _ = self.client.Reset();
            }
            self.started = false;
            Ok(())
        }

        pub fn stop(&mut self) {
            unsafe {
                let _ = self.client.Stop();
                if !self.event_handle.is_invalid() {
                    let _ = CloseHandle(self.event_handle);
                    self.event_handle = HANDLE::default();
                }
            }
            self.started = false;
        }
    }

    pub fn enumerate_render_devices() -> AudioResult<Vec<AudioDeviceInfo>> {
        unsafe {
            let _ = CoInitializeEx(None, COINIT_MULTITHREADED);
            let enumerator: IMMDeviceEnumerator =
                CoCreateInstance(&MMDeviceEnumerator, None, CLSCTX_ALL).map_err(|e| {
                    AudioError::OutputDevice(format!("创建 IMMDeviceEnumerator 失败: {}", e))
                })?;

            let default_id = enumerator
                .GetDefaultAudioEndpoint(eRender, eConsole)
                .ok()
                .and_then(|d| d.GetId().ok())
                .map(|p| pwstr_to_string_and_free(p));

            let collection = enumerator
                .EnumAudioEndpoints(eRender, DEVICE_STATE_ACTIVE)
                .map_err(|e| AudioError::OutputDevice(format!("枚举输出设备失败: {}", e)))?;
            let count = collection
                .GetCount()
                .map_err(|e| AudioError::OutputDevice(e.to_string()))?;

            let mut out = Vec::with_capacity(count as usize);
            for i in 0..count {
                if let Ok(dev) = collection.Item(i) {
                    let id = dev
                        .GetId()
                        .map(|p| pwstr_to_string_and_free(p))
                        .unwrap_or_default();
                    let name = read_friendly_name(&dev).unwrap_or_else(|| id.clone());
                    let is_default = default_id.as_deref() == Some(id.as_str());
                    out.push(AudioDeviceInfo {
                        id,
                        name,
                        is_default,
                        supports_exclusive: true,
                        max_sample_rate: 192_000,
                    });
                }
            }
            Ok(out)
        }
    }

    pub fn open_stream(
        device_id: Option<&str>,
        requested: OutputStreamConfig,
    ) -> AudioResult<(WasapiStream, OutputStreamConfig, u64)> {
        unsafe {
            let _ = CoInitializeEx(None, COINIT_MULTITHREADED);
            let enumerator: IMMDeviceEnumerator =
                CoCreateInstance(&MMDeviceEnumerator, None, CLSCTX_ALL).map_err(|e| {
                    AudioError::OutputDevice(format!("创建 IMMDeviceEnumerator 失败: {}", e))
                })?;

            let device: IMMDevice = match device_id {
                Some(id) if !id.is_empty() && !id.eq_ignore_ascii_case("default") => enumerator
                    .GetDevice(&HSTRING::from(id))
                    .map_err(|e| AudioError::OutputDevice(format!("打开指定设备失败: {}", e)))?,
                _ => enumerator
                    .GetDefaultAudioEndpoint(eRender, eConsole)
                    .map_err(|e| {
                        AudioError::OutputDevice(format!("获取默认输出设备失败: {}", e))
                    })?,
            };

            let mut client: IAudioClient = device
                .Activate(CLSCTX_ALL, None)
                .map_err(|e| AudioError::OutputDevice(format!("激活 IAudioClient 失败: {}", e)))?;

            let share_mode = match requested.share_mode {
                OutputShareMode::Shared => AUDCLNT_SHAREMODE_SHARED,
                OutputShareMode::Exclusive => AUDCLNT_SHAREMODE_EXCLUSIVE,
            };

            // 自动协商 32-bit float -> 32-bit PCM(24bit有效) -> 16-bit PCM
            let (wf, is_float, bits_per_sample) = negotiate_format(&client, share_mode, requested)?;
            let mut default_period: i64 = 0;
            let mut min_period: i64 = 0;
            client
                .GetDevicePeriod(Some(&mut default_period), Some(&mut min_period))
                .map_err(|e| AudioError::OutputDevice(format!("获取设备周期失败: {}", e)))?;

            let mut buffer_duration = if requested.share_mode == OutputShareMode::Exclusive {
                min_period.max(100_000) // 10ms 独占低延迟
            } else {
                default_period.max(200_000) // 20ms 共享缓冲
            };

            let flags = if requested.share_mode == OutputShareMode::Exclusive {
                AUDCLNT_STREAMFLAGS_EVENTCALLBACK
            } else {
                AUDCLNT_STREAMFLAGS_EVENTCALLBACK
                    | AUDCLNT_STREAMFLAGS_AUTOCONVERTPCM
                    | AUDCLNT_STREAMFLAGS_SRC_DEFAULT_QUALITY
            };

            let init_res = client.Initialize(
                share_mode,
                flags,
                buffer_duration,
                if requested.share_mode == OutputShareMode::Exclusive {
                    buffer_duration
                } else {
                    0
                },
                &wf.Format,
                None,
            );

            // W2：事件驱动独占模式遇到 AUDCLNT_E_BUFFER_SIZE_NOT_ALIGNED 时按硬件对齐帧数重算并重建 IAudioClient
            if let Err(err) = init_res {
                if requested.share_mode == OutputShareMode::Exclusive
                    && err.code() == AUDCLNT_E_BUFFER_SIZE_NOT_ALIGNED
                {
                    let aligned_frames = client.GetBufferSize().map_err(|e| {
                        AudioError::OutputDevice(format!("对齐重试 GetBufferSize 失败: {}", e))
                    })?;
                    buffer_duration = ((10_000_000.0 * aligned_frames as f64
                        / wf.Format.nSamplesPerSec.max(1) as f64)
                        + 0.5) as i64;
                    client = device.Activate(CLSCTX_ALL, None).map_err(|e| {
                        AudioError::OutputDevice(format!(
                            "对齐重试重新激活 IAudioClient 失败: {}",
                            e
                        ))
                    })?;
                    client
                        .Initialize(
                            share_mode,
                            flags,
                            buffer_duration,
                            buffer_duration,
                            &wf.Format,
                            None,
                        )
                        .map_err(|e| {
                            AudioError::OutputDevice(format!("独占对齐重试 Initialize 失败: {}", e))
                        })?;
                } else {
                    return Err(AudioError::OutputDevice(format!(
                        "IAudioClient::Initialize 失败: {}",
                        err
                    )));
                }
            }

            let event_handle = CreateEventW(None, false, false, None)
                .map_err(|e| AudioError::OutputDevice(format!("CreateEventW 失败: {}", e)))?;

            let setup_result: AudioResult<(u32, IAudioRenderClient, u64)> = (|| {
                client
                    .SetEventHandle(event_handle)
                    .map_err(|e| AudioError::OutputDevice(format!("SetEventHandle 失败: {}", e)))?;
                let buffer_frames = client
                    .GetBufferSize()
                    .map_err(|e| AudioError::OutputDevice(format!("GetBufferSize 失败: {}", e)))?;
                let render: IAudioRenderClient = client.GetService().map_err(|e| {
                    AudioError::OutputDevice(format!("获取 IAudioRenderClient 失败: {}", e))
                })?;
                // W2：Start() 前预填首帧静音缓冲，避免事件驱动模式不触发首帧回调
                if let Ok(_buf_ptr) = render.GetBuffer(buffer_frames) {
                    let _ =
                        render.ReleaseBuffer(buffer_frames, AUDCLNT_BUFFERFLAGS_SILENT.0 as u32);
                }
                let latency_100ns = client.GetStreamLatency().unwrap_or(buffer_duration);
                let latency_ms = (latency_100ns.max(0) / 10_000) as u64;
                client
                    .Start()
                    .map_err(|e| AudioError::OutputDevice(format!("启动 WASAPI 流失败: {}", e)))?;
                Ok((buffer_frames, render, latency_ms))
            })();

            let (buffer_frames, render, latency_ms) = match setup_result {
                Ok(v) => v,
                Err(e) => {
                    // W1：初始化失败路径清理内核事件句柄防止泄漏
                    if !event_handle.is_invalid() {
                        let _ = CloseHandle(event_handle);
                    }
                    return Err(e);
                }
            };

            let negotiated = OutputStreamConfig {
                sample_rate: wf.Format.nSamplesPerSec,
                channels: wf.Format.nChannels,
                bit_depth: bits_per_sample,
                share_mode: requested.share_mode,
            };

            Ok((
                WasapiStream {
                    client,
                    render,
                    event_handle,
                    buffer_frames,
                    channels: negotiated.channels,
                    is_float_output: is_float,
                    bits_per_sample,
                    started: true,
                },
                negotiated,
                latency_ms,
            ))
        }
    }

    unsafe fn negotiate_format(
        client: &IAudioClient,
        share_mode: windows::Win32::Media::Audio::AUDCLNT_SHAREMODE,
        req: OutputStreamConfig,
    ) -> AudioResult<(WAVEFORMATEXTENSIBLE, bool, u16)> {
        // W3：共享模式由 AUDCLNT_STREAMFLAGS_AUTOCONVERTPCM 负责系统重采样，可直接按源采样率传入 32-bit float；
        // 独占模式严禁静默降采样率（会导致变速变调），只尝试源采样率，不支持则返回错误由上层回落共享模式。
        if share_mode == AUDCLNT_SHAREMODE_SHARED {
            let wf = build_extensible_format(req.sample_rate, req.channels.max(2), 32, 32, true);
            return Ok((wf, true, 32));
        }

        let candidates = [
            (req.sample_rate, 32u16, 32u16, true),
            (req.sample_rate, 32u16, 24u16, false),
            (req.sample_rate, 16u16, 16u16, false),
        ];

        for (sr, container_bits, valid_bits, is_float) in candidates {
            let wf = build_extensible_format(
                sr,
                req.channels.max(2),
                container_bits,
                valid_bits,
                is_float,
            );
            let hr = client.IsFormatSupported(share_mode, &wf.Format, None);
            // W2：严格判断 S_OK，避免把 S_FALSE 误判为支持
            if hr == S_OK {
                return Ok((wf, is_float, container_bits));
            }
        }
        Err(AudioError::UnsupportedFormat(format!(
            "WASAPI 独占设备不支持请求采样率 {}Hz / {}bit",
            req.sample_rate, req.bit_depth
        )))
    }

    fn build_extensible_format(
        sample_rate: u32,
        channels: u16,
        container_bits: u16,
        valid_bits: u16,
        is_float: bool,
    ) -> WAVEFORMATEXTENSIBLE {
        let block_align = channels * (container_bits / 8);
        WAVEFORMATEXTENSIBLE {
            Format: WAVEFORMATEX {
                wFormatTag: WAVE_FORMAT_EXTENSIBLE_TAG,
                nChannels: channels,
                nSamplesPerSec: sample_rate,
                nAvgBytesPerSec: sample_rate * block_align as u32,
                nBlockAlign: block_align,
                wBitsPerSample: container_bits,
                cbSize: 22,
            },
            Samples: windows::Win32::Media::Audio::WAVEFORMATEXTENSIBLE_0 {
                wValidBitsPerSample: valid_bits,
            },
            dwChannelMask: 0x3, // Stereo FL | FR
            SubFormat: if is_float {
                KSDATAFORMAT_SUBTYPE_IEEE_FLOAT_GUID
            } else {
                KSDATAFORMAT_SUBTYPE_PCM_GUID
            },
        }
    }

    unsafe fn pwstr_to_string_and_free(ptr: PWSTR) -> String {
        let s = ptr.to_string().unwrap_or_default();
        CoTaskMemFree(Some(ptr.0 as _));
        s
    }

    unsafe fn read_friendly_name(dev: &IMMDevice) -> Option<String> {
        let store = dev.OpenPropertyStore(STGM_READ).ok()?;
        let val = store.GetValue(&PKEY_DEVICE_FRIENDLY_NAME).ok()?;
        let text = val.to_string();
        if text.is_empty() {
            None
        } else {
            Some(text)
        }
    }
}
