//! `tf-audio-desktop` 统一错误定义。

use thiserror::Error;

/// 桌面音频引擎错误枚举。
#[derive(Debug, Error)]
pub enum AudioError {
    #[error("等待音频缓冲")]
    Buffering,

    /// 文件或流 IO 错误。
    #[error("音频 IO 错误: {0}")]
    Io(#[from] std::io::Error),

    /// 解码器探测或解码失败。
    #[error("音频解码失败: {0}")]
    Decode(String),

    /// 不支持的音频格式或采样率。
    #[error("不支持的音频格式: {0}")]
    UnsupportedFormat(String),

    /// 输出设备打开或独占模式协商失败。
    #[error("音频输出设备错误: {0}")]
    OutputDevice(String),

    /// 参数无效。
    #[error("无效参数: {0}")]
    InvalidArgument(String),

    /// 内部状态异常。
    #[error("引擎内部状态异常: {0}")]
    Internal(String),
}

/// 桌面音频引擎统一结果类型。
pub type AudioResult<T> = Result<T, AudioError>;
