//! 跨平台无声卡测试输出后端（供 CI、命令行验证与自动化回归测试完整跑通解码→DSP→频谱→时钟推算）。

use crate::error::{AudioError, AudioResult};
use crate::output::{AudioBackend, AudioDeviceInfo, OutputShareMode, OutputStreamConfig};

/// 无声卡测试输出后端。
pub struct NullAudioBackend {
    active: Option<OutputStreamConfig>,
    simulated_latency_ms: u64,
    frames_written: u64,
    last_peak: f32,
}

impl Default for NullAudioBackend {
    fn default() -> Self {
        Self::new(12)
    }
}

impl NullAudioBackend {
    pub fn new(simulated_latency_ms: u64) -> Self {
        Self {
            active: None,
            simulated_latency_ms,
            frames_written: 0,
            last_peak: 0.0,
        }
    }

    pub fn frames_written(&self) -> u64 {
        self.frames_written
    }

    pub fn last_peak(&self) -> f32 {
        self.last_peak
    }
}

impl AudioBackend for NullAudioBackend {
    fn backend_name(&self) -> &'static str {
        "null"
    }

    fn list_devices(&self) -> AudioResult<Vec<AudioDeviceInfo>> {
        Ok(vec![
            AudioDeviceInfo {
                id: "null-default".to_string(),
                name: "虚拟无声卡监听输出 (CI / 测试)".to_string(),
                is_default: true,
                supports_exclusive: true,
                max_sample_rate: 192_000,
            },
            AudioDeviceInfo {
                id: "null-dac-exclusive".to_string(),
                name: "模拟发烧 USB DAC (独占 192kHz/32bit)".to_string(),
                is_default: false,
                supports_exclusive: true,
                max_sample_rate: 192_000,
            },
        ])
    }

    fn open(
        &mut self,
        _device_id: Option<&str>,
        requested: OutputStreamConfig,
    ) -> AudioResult<OutputStreamConfig> {
        self.active = Some(requested);
        self.frames_written = 0;
        self.simulated_latency_ms = match requested.share_mode {
            OutputShareMode::Exclusive => 8,
            OutputShareMode::Shared => 20,
        };
        Ok(requested)
    }

    fn write_interleaved_f32(&mut self, samples: &[f32]) -> AudioResult<usize> {
        let cfg = self
            .active
            .ok_or_else(|| AudioError::OutputDevice("Null 后端尚未打开".to_string()))?;
        let frames = samples.len() / cfg.channels.max(1) as usize;
        self.frames_written += frames as u64;
        self.last_peak = samples.iter().fold(0.0f32, |acc, &s| acc.max(s.abs()));
        Ok(frames)
    }

    fn output_latency_ms(&self) -> u64 {
        self.simulated_latency_ms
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
