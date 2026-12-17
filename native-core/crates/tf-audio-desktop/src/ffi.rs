//! `tf-audio-desktop` C-ABI 导出层（供 Windows WinUI 3 C# P/Invoke 与 macOS Swift 直接调用）。
//!
//! 控制面走粗粒度 C-ABI + JSON 响应；高频频谱（32 段）与播放时钟直接走零拷贝原子快照拉取。

use std::ffi::{CStr, CString};
use std::os::raw::c_char;
use std::path::Path;
use std::sync::Mutex;

use serde::Serialize;

use crate::decoder::SymphoniaDecoder;
use crate::dsp::EqPreset;
use crate::engine::DesktopAudioEngine;
use crate::pcm_buffer::BufferedPcm;
use crate::range_source::audio_http_agent;

/// 不透明桌面音频引擎句柄。
pub struct TfAudioHandle {
    engine: DesktopAudioEngine,
    http: ureq::Agent,
}

pub struct TfAudioPreparedSource(Mutex<Option<BufferedPcm>>);

#[derive(Serialize)]
struct AudioEnvelope<T: Serialize> {
    ok: bool,
    #[serde(skip_serializing_if = "Option::is_none")]
    data: Option<T>,
    #[serde(skip_serializing_if = "Option::is_none")]
    error: Option<String>,
}

/// 创建桌面端音频播放引擎（`use_null_backend = true` 时使用无声卡测试后端）。
#[no_mangle]
pub extern "C" fn tf_audio_create(use_null_backend: bool) -> *mut TfAudioHandle {
    Box::into_raw(Box::new(TfAudioHandle {
        engine: DesktopAudioEngine::start(use_null_backend),
        http: audio_http_agent(),
    }))
}

/// 销毁音频引擎并回收后台线程。
#[no_mangle]
pub unsafe extern "C" fn tf_audio_destroy(handle: *mut TfAudioHandle) {
    if !handle.is_null() {
        drop(Box::from_raw(handle));
    }
}

/// 释放由 `tf_audio_*` 返回的 UTF-8 字符串。
#[no_mangle]
pub unsafe extern "C" fn tf_audio_free_string(ptr: *mut c_char) {
    if !ptr.is_null() {
        drop(CString::from_raw(ptr));
    }
}

/// 播放本地音频文件。
#[no_mangle]
pub unsafe extern "C" fn tf_audio_play_file(
    handle: *mut TfAudioHandle,
    path: *const c_char,
    track_gain_db: f32,
    peak: f32,
) -> *mut c_char {
    let Some(h) = handle.as_ref() else {
        return err_json("无效的 TfAudioHandle 指针");
    };
    let Some(path_str) = cstr_to_option(path) else {
        return err_json("音频路径不能为空");
    };
    let gain_opt = if track_gain_db.is_finite() {
        Some(track_gain_db)
    } else {
        None
    };
    let peak_opt = if peak.is_finite() && peak > 0.0 {
        Some(peak)
    } else {
        None
    };
    match h.engine.play_file(path_str, gain_opt, None, peak_opt) {
        Ok(()) => ok_json(h.engine.snapshot()),
        Err(e) => err_json(&e.to_string()),
    }
}

/// 播放内置多风格合成测试音源（免登录测试模式）。
#[no_mangle]
pub unsafe extern "C" fn tf_audio_play_synth(
    handle: *mut TfAudioHandle,
    style: *const c_char,
    sample_rate: u32,
    duration_ms: u64,
) -> *mut c_char {
    let Some(h) = handle.as_ref() else {
        return err_json("无效的 TfAudioHandle 指针");
    };
    let style_str = cstr_to_option(style).unwrap_or_else(|| "ambient_teal".to_string());
    match h
        .engine
        .play_synth(style_str, sample_rate.max(8_000), duration_ms.max(100))
    {
        Ok(()) => ok_json(h.engine.snapshot()),
        Err(e) => err_json(&e.to_string()),
    }
}

/// 预加载下一首合成音源（无缝切歌）。
#[no_mangle]
pub unsafe extern "C" fn tf_audio_preload_next_synth(
    handle: *mut TfAudioHandle,
    style: *const c_char,
    sample_rate: u32,
    duration_ms: u64,
) -> *mut c_char {
    let Some(h) = handle.as_ref() else {
        return err_json("无效的 TfAudioHandle 指针");
    };
    let style_str = cstr_to_option(style).unwrap_or_else(|| "jazz_piano".to_string());
    match h
        .engine
        .preload_next_synth(style_str, sample_rate.max(8_000), duration_ms.max(100))
    {
        Ok(()) => ok_json(serde_json::json!({ "preloaded": true })),
        Err(e) => err_json(&e.to_string()),
    }
}

#[no_mangle]
pub unsafe extern "C" fn tf_audio_pause(handle: *mut TfAudioHandle) -> *mut c_char {
    let Some(h) = handle.as_ref() else {
        return err_json("无效的 TfAudioHandle 指针");
    };
    match h.engine.pause() {
        Ok(()) => ok_json(h.engine.snapshot()),
        Err(e) => err_json(&e.to_string()),
    }
}

#[no_mangle]
pub unsafe extern "C" fn tf_audio_resume(handle: *mut TfAudioHandle) -> *mut c_char {
    let Some(h) = handle.as_ref() else {
        return err_json("无效的 TfAudioHandle 指针");
    };
    match h.engine.resume() {
        Ok(()) => ok_json(h.engine.snapshot()),
        Err(e) => err_json(&e.to_string()),
    }
}

#[no_mangle]
pub unsafe extern "C" fn tf_audio_stop(handle: *mut TfAudioHandle) -> *mut c_char {
    let Some(h) = handle.as_ref() else {
        return err_json("无效的 TfAudioHandle 指针");
    };
    match h.engine.stop() {
        Ok(()) => ok_json(h.engine.snapshot()),
        Err(e) => err_json(&e.to_string()),
    }
}

#[no_mangle]
pub unsafe extern "C" fn tf_audio_seek_ms(
    handle: *mut TfAudioHandle,
    position_ms: u64,
) -> *mut c_char {
    let Some(h) = handle.as_ref() else {
        return err_json("无效的 TfAudioHandle 指针");
    };
    match h.engine.seek_ms(position_ms) {
        Ok(()) => ok_json(serde_json::json!({ "seek_ms": position_ms })),
        Err(e) => err_json(&e.to_string()),
    }
}

#[no_mangle]
pub unsafe extern "C" fn tf_audio_set_volume(
    handle: *mut TfAudioHandle,
    volume: f32,
) -> *mut c_char {
    let Some(h) = handle.as_ref() else {
        return err_json("无效的 TfAudioHandle 指针");
    };
    match h.engine.set_volume(volume) {
        Ok(()) => ok_json(serde_json::json!({ "volume": volume })),
        Err(e) => err_json(&e.to_string()),
    }
}

/// 切换 8 套全端一致的 EQ 预设（`flat`/`bass_boost`/`vocal_clear`/`pop`/`classical`/`jazz`/`rock`/`late_night`）。
#[no_mangle]
pub unsafe extern "C" fn tf_audio_set_eq_preset(
    handle: *mut TfAudioHandle,
    preset_name: *const c_char,
) -> *mut c_char {
    let Some(h) = handle.as_ref() else {
        return err_json("无效的 TfAudioHandle 指针");
    };
    let name = cstr_to_option(preset_name).unwrap_or_else(|| "flat".to_string());
    let preset = match name.to_ascii_lowercase().as_str() {
        "bass" | "bass_boost" => EqPreset::Bass,
        "vocal" | "vocal_clear" => EqPreset::Vocal,
        "pop" => EqPreset::Pop,
        "rock" => EqPreset::Rock,
        "classical" => EqPreset::Classical,
        "electronic" => EqPreset::Electronic,
        "stereo" => EqPreset::Stereo,
        _ => EqPreset::Flat,
    };
    match h.engine.set_eq_preset(preset) {
        Ok(()) => ok_json(serde_json::json!({
            "preset": preset,
            "gains_db": preset.gains_db(),
        })),
        Err(e) => err_json(&e.to_string()),
    }
}

/// 切换共享/独占模式。
#[no_mangle]
pub unsafe extern "C" fn tf_audio_set_exclusive(
    handle: *mut TfAudioHandle,
    exclusive: bool,
) -> *mut c_char {
    let Some(h) = handle.as_ref() else {
        return err_json("无效的 TfAudioHandle 指针");
    };
    match h.engine.set_exclusive(exclusive) {
        Ok(()) => ok_json(serde_json::json!({ "exclusive": exclusive })),
        Err(e) => err_json(&e.to_string()),
    }
}

/// 高频无锁拉取 32 段出声对齐 FFT 频谱与峰值（调用方提供长度为 32 的 float 缓冲区）。
#[no_mangle]
pub unsafe extern "C" fn tf_audio_read_spectrum(
    handle: *mut TfAudioHandle,
    out_bars_32: *mut f32,
    out_peaks_32: *mut f32,
) -> bool {
    let Some(h) = handle.as_ref() else {
        return false;
    };
    let (bars, peaks) = h.engine.read_spectrum();
    if !out_bars_32.is_null() {
        std::ptr::copy_nonoverlapping(bars.as_ptr(), out_bars_32, 32);
    }
    if !out_peaks_32.is_null() {
        std::ptr::copy_nonoverlapping(peaks.as_ptr(), out_peaks_32, 32);
    }
    true
}

/// 高频无锁拉取播放时钟。
#[no_mangle]
pub unsafe extern "C" fn tf_audio_read_clock(
    handle: *mut TfAudioHandle,
    out_position_ms: *mut u64,
    out_duration_ms: *mut u64,
    out_playing: *mut bool,
) -> bool {
    let Some(h) = handle.as_ref() else {
        return false;
    };
    let (pos, dur, playing) = h.engine.read_clock();
    if !out_position_ms.is_null() {
        *out_position_ms = pos;
    }
    if !out_duration_ms.is_null() {
        *out_duration_ms = dur;
    }
    if !out_playing.is_null() {
        *out_playing = playing;
    }
    true
}

/// 导出引擎完整状态快照 JSON。
#[no_mangle]
pub unsafe extern "C" fn tf_audio_snapshot_json(handle: *mut TfAudioHandle) -> *mut c_char {
    let Some(h) = handle.as_ref() else {
        return err_json("无效的 TfAudioHandle 指针");
    };
    ok_json(h.engine.snapshot())
}

unsafe fn cstr_to_option(ptr: *const c_char) -> Option<String> {
    if ptr.is_null() {
        return None;
    }
    CStr::from_ptr(ptr).to_str().ok().map(ToString::to_string)
}

fn ok_json<T: Serialize>(data: T) -> *mut c_char {
    let env = AudioEnvelope {
        ok: true,
        data: Some(data),
        error: None,
    };
    let raw = serde_json::to_string(&env).unwrap_or_else(|_| "{\"ok\":false}".to_string());
    CString::new(raw).unwrap().into_raw()
}

fn err_json(msg: &str) -> *mut c_char {
    let env: AudioEnvelope<serde_json::Value> = AudioEnvelope {
        ok: false,
        data: None,
        error: Some(msg.to_string()),
    };
    let raw = serde_json::to_string(&env).unwrap_or_else(|_| "{\"ok\":false}".to_string());
    CString::new(raw).unwrap().into_raw()
}

// ============================================================================
// C# WinUI 3 `TfAudioNative` 严格字节对齐 C-ABI 导出层（与 NativeHandles.cs 一一对应）
// ============================================================================

#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum TfNativeStatusC {
    Ok = 0,
    InvalidArgument = 1,
    NotInitialized = 2,
    AudioDeviceError = 6,
    ExclusiveModeDenied = 7,
    UnsupportedFormat = 8,
    InternalError = 99,
}

#[repr(C)]
#[derive(Debug, Clone, Copy)]
pub struct TfAudioClockSnapshotC {
    pub position_seconds: f64,
    pub duration_seconds: f64,
    pub buffered_seconds: f64,
    pub output_latency_seconds: f64,
    pub sample_rate_hz: u32,
    pub bit_depth: u32,
    pub is_playing: u8,
    pub is_exclusive_active: u8,
    pub reserved0: u8,
    pub reserved1: u8,
    pub seek_generation: u64,
}

#[repr(C)]
#[derive(Debug, Clone, Copy)]
pub struct TfSpectrumSnapshotC {
    pub frame_sequence: u64,
    pub presented_time_seconds: f64,
    pub bands: [f32; 32],
    pub peak_left: f32,
    pub peak_right: f32,
}

#[repr(C)]
#[derive(Debug, Clone, Copy)]
pub struct TfDeviceDescriptorC {
    pub device_id: [u16; 128],
    pub friendly_name: [u16; 128],
    pub is_default: u8,
    pub supports_exclusive: u8,
    pub reserved: u16,
    pub max_sample_rate_hz: u32,
    pub max_bit_depth: u32,
}

fn write_utf16_fixed<const N: usize>(src: &str, dst: &mut [u16; N]) {
    dst.fill(0);
    for (slot, code_unit) in dst
        .iter_mut()
        .take(N.saturating_sub(1))
        .zip(src.encode_utf16())
    {
        *slot = code_unit;
    }
}

#[no_mangle]
pub extern "C" fn tf_audio_desktop_create() -> *mut TfAudioHandle {
    tf_audio_create(false)
}

#[no_mangle]
pub unsafe extern "C" fn tf_audio_desktop_destroy(handle: *mut TfAudioHandle) {
    tf_audio_destroy(handle);
}

fn map_audio_error(err: &crate::error::AudioError, exclusive_requested: bool) -> TfNativeStatusC {
    match err {
        crate::error::AudioError::UnsupportedFormat(_) => {
            if exclusive_requested {
                TfNativeStatusC::ExclusiveModeDenied
            } else {
                TfNativeStatusC::UnsupportedFormat
            }
        }
        crate::error::AudioError::Decode(_) | crate::error::AudioError::Io(_) => {
            TfNativeStatusC::UnsupportedFormat
        }
        crate::error::AudioError::OutputDevice(_) => {
            if exclusive_requested {
                TfNativeStatusC::ExclusiveModeDenied
            } else {
                TfNativeStatusC::AudioDeviceError
            }
        }
        crate::error::AudioError::InvalidArgument(_) => TfNativeStatusC::InvalidArgument,
        crate::error::AudioError::Internal(_) => TfNativeStatusC::InternalError,
        crate::error::AudioError::Buffering => TfNativeStatusC::InternalError,
    }
}

#[no_mangle]
pub unsafe extern "C" fn tf_audio_desktop_load_uri(
    handle: *mut TfAudioHandle,
    uri_or_path_utf8: *const c_char,
    replay_gain_db: f64,
    gapless_preload: u8,
) -> TfNativeStatusC {
    let Some(h) = handle.as_ref() else {
        return TfNativeStatusC::NotInitialized;
    };
    let Some(uri) = cstr_to_option(uri_or_path_utf8) else {
        return TfNativeStatusC::InvalidArgument;
    };
    if uri.starts_with("http://")
        || uri.starts_with("https://")
        || uri.starts_with("sandbox://")
        || uri.starts_with("sandbox-cache://")
        || uri.starts_with("sandbox-stream://")
    {
        // HTTP 流与沙盒虚拟 URI 不可直接作为本地文件路径打开
        return TfNativeStatusC::UnsupportedFormat;
    }
    let res = if gapless_preload != 0 {
        h.engine.preload_next_file(uri)
    } else {
        let rg = if replay_gain_db.is_finite() {
            Some(replay_gain_db as f32)
        } else {
            None
        };
        h.engine.play_file_sync(uri, rg, None, None)
    };
    match res {
        Ok(()) => TfNativeStatusC::Ok,
        Err(ref e) => map_audio_error(e, false),
    }
}

#[no_mangle]
pub unsafe extern "C" fn tf_audio_desktop_prepare_http(
    handle: *mut TfAudioHandle,
    url_utf8: *const c_char,
    bearer_utf8: *const c_char,
    cache_path_utf8: *const c_char,
) -> *mut TfAudioPreparedSource {
    let Some(handle) = handle.as_ref() else {
        return std::ptr::null_mut();
    };
    let Some(url) = cstr_to_option(url_utf8) else {
        return std::ptr::null_mut();
    };
    if !url.starts_with("https://") && !url.starts_with("http://") {
        return std::ptr::null_mut();
    }
    let bearer = cstr_to_option(bearer_utf8);
    let cache = cstr_to_option(cache_path_utf8);
    match SymphoniaDecoder::open_http(
        handle.http.clone(),
        url,
        bearer,
        cache.as_deref().map(Path::new),
    ) {
        Ok((decoder, generation, seekable)) => {
            match BufferedPcm::start(Box::new(decoder), seekable, generation) {
                Ok(buffered) => {
                    Box::into_raw(Box::new(TfAudioPreparedSource(Mutex::new(Some(buffered)))))
                }
                Err(_) => std::ptr::null_mut(),
            }
        }
        Err(_) => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub unsafe extern "C" fn tf_audio_desktop_destroy_prepared(source: *mut TfAudioPreparedSource) {
    if !source.is_null() {
        drop(Box::from_raw(source));
    }
}

#[no_mangle]
pub unsafe extern "C" fn tf_audio_desktop_load_prepared(
    handle: *mut TfAudioHandle,
    source: *mut TfAudioPreparedSource,
    replay_gain_db: f64,
    gapless_preload: u8,
) -> TfNativeStatusC {
    let Some(handle) = handle.as_ref() else {
        return TfNativeStatusC::NotInitialized;
    };
    let Some(decoder) = source
        .as_ref()
        .and_then(|source| source.0.lock().ok()?.take())
    else {
        return TfNativeStatusC::InvalidArgument;
    };
    let gain = replay_gain_db.is_finite().then_some(replay_gain_db as f32);
    match handle
        .engine
        .load_prepared(Box::new(decoder), gain, gapless_preload != 0)
    {
        Ok(()) => TfNativeStatusC::Ok,
        Err(ref error) => map_audio_error(error, false),
    }
}

#[no_mangle]
pub unsafe extern "C" fn tf_audio_desktop_play_synth(
    handle: *mut TfAudioHandle,
    style_utf8: *const c_char,
    sample_rate: u32,
    duration_ms: u64,
    gapless_preload: u8,
) -> TfNativeStatusC {
    let Some(h) = handle.as_ref() else {
        return TfNativeStatusC::NotInitialized;
    };
    let style = cstr_to_option(style_utf8).unwrap_or_else(|| "ambient_teal".to_string());
    let sr = sample_rate.clamp(8_000, 192_000);
    let dur = duration_ms.max(1_000);
    let res = if gapless_preload != 0 {
        h.engine.preload_next_synth(style, sr, dur)
    } else {
        h.engine.play_synth_sync(style, sr, dur)
    };
    match res {
        Ok(()) => TfNativeStatusC::Ok,
        Err(ref e) => map_audio_error(e, false),
    }
}

#[no_mangle]
pub unsafe extern "C" fn tf_audio_desktop_play(handle: *mut TfAudioHandle) -> TfNativeStatusC {
    let Some(h) = handle.as_ref() else {
        return TfNativeStatusC::NotInitialized;
    };
    match h.engine.resume_sync() {
        Ok(()) => TfNativeStatusC::Ok,
        Err(ref e) => map_audio_error(e, false),
    }
}

#[no_mangle]
pub unsafe extern "C" fn tf_audio_desktop_pause(handle: *mut TfAudioHandle) -> TfNativeStatusC {
    let Some(h) = handle.as_ref() else {
        return TfNativeStatusC::NotInitialized;
    };
    match h.engine.pause_sync() {
        Ok(()) => TfNativeStatusC::Ok,
        Err(ref e) => map_audio_error(e, false),
    }
}

#[no_mangle]
pub unsafe extern "C" fn tf_audio_desktop_stop(handle: *mut TfAudioHandle) -> TfNativeStatusC {
    let Some(h) = handle.as_ref() else {
        return TfNativeStatusC::NotInitialized;
    };
    if h.engine.stop().is_ok() {
        TfNativeStatusC::Ok
    } else {
        TfNativeStatusC::InternalError
    }
}

#[no_mangle]
pub unsafe extern "C" fn tf_audio_desktop_seek(
    handle: *mut TfAudioHandle,
    position_seconds: f64,
    out_seek_generation: *mut u64,
) -> TfNativeStatusC {
    let Some(h) = handle.as_ref() else {
        return TfNativeStatusC::NotInitialized;
    };
    let pos_ms = (position_seconds.max(0.0) * 1000.0) as u64;
    match h.engine.seek_ms_with_generation(pos_ms) {
        Ok(gen) => {
            if !out_seek_generation.is_null() {
                *out_seek_generation = gen;
            }
            TfNativeStatusC::Ok
        }
        Err(_) => TfNativeStatusC::InternalError,
    }
}

#[no_mangle]
pub unsafe extern "C" fn tf_audio_desktop_set_volume(
    handle: *mut TfAudioHandle,
    linear_volume: f32,
) -> TfNativeStatusC {
    let Some(h) = handle.as_ref() else {
        return TfNativeStatusC::NotInitialized;
    };
    if h.engine.set_volume(linear_volume).is_ok() {
        TfNativeStatusC::Ok
    } else {
        TfNativeStatusC::InternalError
    }
}

#[no_mangle]
pub unsafe extern "C" fn tf_audio_desktop_set_output_device(
    handle: *mut TfAudioHandle,
    device_id_utf8: *const c_char,
    exclusive_mode: u8,
    _auto_sample_rate_switch: u8,
) -> TfNativeStatusC {
    let Some(h) = handle.as_ref() else {
        return TfNativeStatusC::NotInitialized;
    };
    let dev = cstr_to_option(device_id_utf8)
        .filter(|s| !s.trim().is_empty() && !s.trim().eq_ignore_ascii_case("default"));
    let excl = exclusive_mode != 0;
    match h.engine.set_output_device_sync(dev, excl) {
        Ok(()) => TfNativeStatusC::Ok,
        Err(ref e) => map_audio_error(e, excl),
    }
}

#[no_mangle]
pub unsafe extern "C" fn tf_audio_desktop_enumerate_devices(
    handle: *mut TfAudioHandle,
    buffer: *mut TfDeviceDescriptorC,
    capacity: u32,
    out_count: *mut u32,
) -> TfNativeStatusC {
    let Some(h) = handle.as_ref() else {
        return TfNativeStatusC::NotInitialized;
    };
    let Ok(devices) = h.engine.list_devices() else {
        return TfNativeStatusC::AudioDeviceError;
    };
    let n = devices.len().min(capacity as usize);
    if !buffer.is_null() {
        for (i, dev) in devices.iter().take(n).enumerate() {
            let slot = &mut *buffer.add(i);
            write_utf16_fixed(&dev.id, &mut slot.device_id);
            write_utf16_fixed(&dev.name, &mut slot.friendly_name);
            slot.is_default = if dev.is_default { 1 } else { 0 };
            slot.supports_exclusive = if dev.supports_exclusive { 1 } else { 0 };
            slot.reserved = 0;
            slot.max_sample_rate_hz = dev.max_sample_rate;
            slot.max_bit_depth = if dev.supports_exclusive { 32 } else { 24 };
        }
    }
    if !out_count.is_null() {
        *out_count = n as u32;
    }
    TfNativeStatusC::Ok
}

/// 整套音效设置的 C 结构（与 C# `TfDspSettingsNative` 字段顺序、对齐一致）。
#[repr(C)]
#[derive(Clone, Copy)]
pub struct TfDspSettingsC {
    pub enabled: u8,
    pub auto_preamp: u8,
    pub _reserved: [u8; 2],
    pub gains_db: [f32; crate::dsp::EQ_BAND_COUNT],
    pub preamp_db: f32,
    pub bass_boost: f32,
    pub stereo_width: f32,
    pub balance: f32,
}

#[no_mangle]
pub unsafe extern "C" fn tf_audio_desktop_set_dsp(
    handle: *mut TfAudioHandle,
    settings: *const TfDspSettingsC,
) -> TfNativeStatusC {
    let Some(h) = handle.as_ref() else {
        return TfNativeStatusC::NotInitialized;
    };
    let Some(c) = settings.as_ref() else {
        return TfNativeStatusC::InvalidArgument;
    };
    let settings = crate::dsp::DspSettings {
        enabled: c.enabled != 0,
        gains_db: c.gains_db,
        preamp_db: c.preamp_db,
        auto_preamp: c.auto_preamp != 0,
        bass_boost: c.bass_boost,
        stereo_width: c.stereo_width,
        balance: c.balance,
    };
    if h.engine.set_dsp(settings).is_ok() {
        TfNativeStatusC::Ok
    } else {
        TfNativeStatusC::InternalError
    }
}

#[no_mangle]
pub unsafe extern "C" fn tf_audio_desktop_set_crossfade_ms(
    handle: *mut TfAudioHandle,
    crossfade_ms: u32,
) -> TfNativeStatusC {
    let Some(h) = handle.as_ref() else {
        return TfNativeStatusC::NotInitialized;
    };
    if h.engine.set_crossfade_ms(crossfade_ms).is_ok() {
        TfNativeStatusC::Ok
    } else {
        TfNativeStatusC::InternalError
    }
}

#[no_mangle]
pub unsafe extern "C" fn tf_audio_desktop_read_clock_snapshot(
    handle: *mut TfAudioHandle,
    out_snapshot: *mut TfAudioClockSnapshotC,
) -> TfNativeStatusC {
    let Some(h) = handle.as_ref() else {
        return TfNativeStatusC::NotInitialized;
    };
    if out_snapshot.is_null() {
        return TfNativeStatusC::InvalidArgument;
    }
    let snap = h.engine.snapshot();
    *out_snapshot = TfAudioClockSnapshotC {
        position_seconds: snap.position_ms as f64 / 1000.0,
        duration_seconds: snap.duration_ms as f64 / 1000.0,
        buffered_seconds: snap.duration_ms as f64 / 1000.0,
        output_latency_seconds: snap.output_latency_ms as f64 / 1000.0,
        sample_rate_hz: snap.sample_rate,
        bit_depth: snap.bit_depth as u32,
        is_playing: if snap.is_playing { 1 } else { 0 },
        is_exclusive_active: if matches!(snap.share_mode, crate::output::OutputShareMode::Exclusive)
        {
            1
        } else {
            0
        },
        reserved0: 0,
        reserved1: 0,
        seek_generation: h.engine.read_seek_generation(),
    };
    TfNativeStatusC::Ok
}

#[no_mangle]
pub unsafe extern "C" fn tf_audio_desktop_read_spectrum_snapshot(
    handle: *mut TfAudioHandle,
    out_snapshot: *mut TfSpectrumSnapshotC,
) -> TfNativeStatusC {
    let Some(h) = handle.as_ref() else {
        return TfNativeStatusC::NotInitialized;
    };
    if out_snapshot.is_null() {
        return TfNativeStatusC::InvalidArgument;
    }
    let (bars, peaks) = h.engine.read_spectrum();
    let (pos_ms, _, _) = h.engine.read_clock();
    let peak_left = peaks[..16].iter().copied().fold(0.0f32, f32::max);
    let peak_right = peaks[16..].iter().copied().fold(0.0f32, f32::max);
    *out_snapshot = TfSpectrumSnapshotC {
        frame_sequence: h.engine.read_frame_sequence(),
        presented_time_seconds: pos_ms as f64 / 1000.0,
        bands: bars,
        peak_left,
        peak_right,
    };
    TfNativeStatusC::Ok
}
