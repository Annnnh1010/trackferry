//! `tf-audio-desktop`：TrackFerry 桌面端发烧级音频引擎。
//!
//! 包含 Symphonia 解码器、免登录合成音源、32-bit float DSP 管线（10 段参量 EQ + 8 套预设 +
//! ReplayGain 软限幅 + 淡入淡出/无缝衔接 + 32 段出声对齐 FFT 频谱）、
//! Windows WASAPI 共享/独占输出、macOS CoreAudio 与无声卡测试后端、异步控制面及 C-ABI 导出层。

pub mod decoder;
pub use tf_dsp as dsp;
pub mod engine;
pub mod error;
pub mod ffi;
pub mod output;
mod pcm_buffer;
mod range_source;
