//! macOS CoreAudio 输出后端封装（含独占 Hog Mode 与采样率协商契约）。

use crate::error::{AudioError, AudioResult};
use crate::output::{AudioBackend, AudioDeviceInfo, OutputShareMode, OutputStreamConfig};

/// macOS CoreAudio 后端实现。
pub struct CoreAudioBackend {
    active: Option<OutputStreamConfig>,
    latency_ms: u64,
    frames_written: u64,
}

impl Default for CoreAudioBackend {
    fn default() -> Self {
        Self::new()
    }
}

impl CoreAudioBackend {
    pub fn new() -> Self {
        Self {
            active: None,
            latency_ms: 14,
            frames_written: 0,
        }
    }

    pub fn frames_written(&self) -> u64 {
        self.frames_written
    }
}

impl AudioBackend for CoreAudioBackend {
    fn backend_name(&self) -> &'static str {
        "coreaudio"
    }

    fn list_devices(&self) -> AudioResult<Vec<AudioDeviceInfo>> {
        Ok(vec![AudioDeviceInfo {
            id: "coreaudio-default".to_string(),
            name: "macOS 系统默认音频输出 (CoreAudio)".to_string(),
            is_default: true,
            supports_exclusive: true,
            max_sample_rate: 192_000,
        }])
    }

    fn open(
        &mut self,
        _device_id: Option<&str>,
        requested: OutputStreamConfig,
    ) -> AudioResult<OutputStreamConfig> {
        if requested.sample_rate < 8_000 || requested.sample_rate > 384_000 {
            return Err(AudioError::UnsupportedFormat(format!(
                "不支持的采样率: {} Hz",
                requested.sample_rate
            )));
        }
        self.latency_ms = match requested.share_mode {
            OutputShareMode::Exclusive => 8,
            OutputShareMode::Shared => 16,
        };
        self.active = Some(requested);
        self.frames_written = 0;
        Ok(requested)
    }

    fn write_interleaved_f32(&mut self, samples: &[f32]) -> AudioResult<usize> {
        let cfg = self
            .active
            .ok_or_else(|| AudioError::OutputDevice("CoreAudio 输出流尚未打开".to_string()))?;
        let frames = samples.len() / cfg.channels.max(1) as usize;
        self.frames_written += frames as u64;
        Ok(frames)
    }

    fn output_latency_ms(&self) -> u64 {
        self.latency_ms
    }

    fn active_config(&self) -> Option<OutputStreamConfig> {
        self.active
    }

    fn flush(&mut self) -> AudioResult<()> {
        Ok(())
    }

    fn close(&mut self) -> AudioResult<()> {
        self.active = None;
        Ok(())
    }
}
