//! `tf-core` 统一错误定义。

use thiserror::Error;

/// `tf-core` 核心错误枚举。
#[derive(Debug, Error)]
pub enum TfError {
    /// 网络通信错误。
    #[error("网络请求失败: {0}")]
    Network(String),

    /// HTTP 状态码异常。
    #[error("服务端返回错误状态 {status}: {message}")]
    HttpStatus { status: u16, message: String },

    /// 认证或配对失败（401）。
    #[error("认证失败: {0}")]
    Auth(String),

    /// 权限不足或受管理者保护（403 forbidden / list_locked）。
    #[error("{message}")]
    PermissionDenied { code: String, message: String },

    /// 局域网与公网指向不同实例（`server_id` 校验不通过）。
    #[error("服务器标识不匹配: 期望 {expected}, 实际 {actual}")]
    ServerMismatch { expected: String, actual: String },

    /// 本地数据库错误。
    #[error("数据库错误: {0}")]
    Database(#[from] rusqlite::Error),

    /// 序列化或反序列化错误。
    #[error("数据解析错误: {0}")]
    Serialization(#[from] serde_json::Error),

    /// 文件 IO 错误。
    #[error("文件读写错误: {0}")]
    Io(#[from] std::io::Error),

    /// 参数无效或状态非法。
    #[error("无效参数: {0}")]
    InvalidArgument(String),

    /// 资源不存在。
    #[error("未找到目标资源: {0}")]
    NotFound(String),

    /// 离线状态且无可用本地数据。
    #[error("当前处于离线状态: {0}")]
    Offline(String),

    /// 策略限制（如仅 Wi-Fi 下载无损被蜂窝网络拦截）。
    #[error("受策略限制: {0}")]
    PolicyRestricted(String),

    /// 内部并发锁或状态异常。
    #[error("内部状态错误: {0}")]
    Internal(String),
}

/// `tf-core` 统一结果类型。
pub type TfResult<T> = Result<T, TfError>;
