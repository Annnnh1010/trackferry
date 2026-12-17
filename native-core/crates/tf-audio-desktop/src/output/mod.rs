//! 桌面端音频输出后端统一抽象（Windows WASAPI / macOS CoreAudio / 无声卡测试后端）。

pub mod coreaudio;
pub mod null_backend;
pub mod wasapi;

use serde::{Deserialize, Serialize};

use crate::error::AudioResult;

/// 输出共享 / 独占模式。
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum OutputShareMode {
    /// 共享模式（经过系统混音器，日常默认）。
    Shared,
    /// 独占模式（位完美直通，自动切换 DAC 硬件采样率 44.1k–192k / 24–32bit）。
    Exclusive,
}

/// 枚举到的系统音频输出设备。
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct AudioDeviceInfo {
    pub id: String,
    pub name: String,
    pub is_default: bool,
    pub supports_exclusive: bool,
    pub max_sample_rate: u32,
}

/// 打开输出流时的目标音频规格。
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub struct OutputStreamConfig {
    pub sample_rate: u32,
    pub channels: u16,
    pub bit_depth: u16,
    pub share_mode: OutputShareMode,
}

/// 统一的桌面音频输出后端接口。
pub trait AudioBackend: Send {
    /// 后端标识名称（如 `wasapi` / `coreaudio` / `null`）。
    fn backend_name(&self) -> &'static str;

    /// 枚举当前可用输出设备。
    fn list_devices(&self) -> AudioResult<Vec<AudioDeviceInfo>>;

    /// 打开指定设备并协商采样率、位深与共享/独占模式（返回最终协商生效的配置）。
    fn open(
        &mut self,
        device_id: Option<&str>,
        requested: OutputStreamConfig,
    ) -> AudioResult<OutputStreamConfig>;

    /// 写入一块立体声交错 32-bit float PCM 帧，返回实际消费的帧数。
    fn write_interleaved_f32(&mut self, samples: &[f32]) -> AudioResult<usize>;

    /// 返回当前输出链路端到端硬件延迟（毫秒），用于频谱与播放时钟的出声时刻对齐。
    fn output_latency_ms(&self) -> u64;

    /// 当前生效的流配置。
    fn active_config(&self) -> Option<OutputStreamConfig>;

    /// 暂停或清空硬件缓冲（防爆音）。
    fn flush(&mut self) -> AudioResult<()>;

    /// 关闭输出流并释放独占锁。
    fn close(&mut self) -> AudioResult<()>;
}
