//! 全端共享的 TrackFerry 领域模型。

use serde::{Deserialize, Deserializer, Serialize};

fn de_string_or_int<'de, D>(deserializer: D) -> Result<String, D::Error>
where
    D: Deserializer<'de>,
{
    let val = serde_json::Value::deserialize(deserializer)?;
    match val {
        serde_json::Value::String(s) => Ok(s),
        serde_json::Value::Number(n) => Ok(n.to_string()),
        serde_json::Value::Null => Ok(String::new()),
        other => Ok(other.to_string()),
    }
}

fn de_vec_string_or_int<'de, D>(deserializer: D) -> Result<Vec<String>, D::Error>
where
    D: Deserializer<'de>,
{
    let opt = Option::<Vec<serde_json::Value>>::deserialize(deserializer)?;
    Ok(opt
        .unwrap_or_default()
        .into_iter()
        .filter_map(|v| match v {
            serde_json::Value::String(s) => Some(s),
            serde_json::Value::Number(n) => Some(n.to_string()),
            _ => None,
        })
        .collect())
}

/// 客户端设备类型。
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum DeviceKind {
    Phone,
    Desktop,
    Tv,
}

impl DeviceKind {
    pub fn as_platform_str(self) -> &'static str {
        match self {
            Self::Phone => "phone",
            Self::Desktop => "desktop",
            Self::Tv => "tv",
        }
    }
}

impl Default for DeviceKind {
    fn default() -> Self {
        Self::Desktop
    }
}

/// 音质档位。
#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Hash, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum AudioQuality {
    /// 原音无损（局域网默认）。
    Original,
    /// 320 kbps 有损压缩。
    #[serde(rename = "320")]
    Kbps320,
    /// 192 kbps 有损压缩（公网/蜂窝默认）。
    #[serde(rename = "192")]
    Kbps192,
    /// 128 kbps 省流模式（弱网降档）。
    #[serde(rename = "128")]
    Kbps128,
}

impl AudioQuality {
    /// 转换为 `/api/client/v1/stream/{ref}?quality=...` 查询参数值。
    pub fn as_query_value(self) -> &'static str {
        match self {
            Self::Original => "original",
            Self::Kbps320 => "320",
            Self::Kbps192 => "192",
            Self::Kbps128 => "128",
        }
    }

    /// 是否为无损原音档位。
    pub fn is_lossless(self) -> bool {
        matches!(self, Self::Original)
    }

    /// 弱网降档一步。
    pub fn downgrade(self) -> Self {
        match self {
            Self::Original => Self::Kbps320,
            Self::Kbps320 => Self::Kbps192,
            Self::Kbps192 | Self::Kbps128 => Self::Kbps128,
        }
    }
}

/// 当前选路结果。
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum NetworkRoute {
    Lan,
    Wan,
    Offline,
}

/// 设备网络接入类型（由各端系统网络监听器通知 `tf-core`）。
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum NetworkTransport {
    Wifi,
    Ethernet,
    Cellular,
    None,
}

impl NetworkTransport {
    /// 是否属于不计流量的局域网友好链路（Wi-Fi 或有线网）。
    pub fn is_unmetered_local(self) -> bool {
        matches!(self, Self::Wifi | Self::Ethernet)
    }
}

/// 服务器连接配置（同时记录局域网直连地址与公网反代地址）。
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ServerProfile {
    /// 本地配置主键。
    pub id: String,
    /// 实例展示名称。
    pub name: String,
    /// 局域网明文 HTTP 地址（例如 `http://192.168.1.10:18561`），可由 mDNS 自动更新。
    pub lan_url: Option<String>,
    /// 公网反代 HTTPS 地址（例如 `https://music.example.com`）。
    pub wan_url: Option<String>,
    /// 服务端唯一标识，用于校验局域网与公网指向同一台 TrackFerry。
    pub server_id: Option<String>,
    /// 设备专属 Bearer Token。
    pub token: Option<String>,
    /// 本机设备 ID。
    pub device_id: String,
    /// 本机展示名。
    pub device_name: String,
    /// 本机设备类型。
    pub device_kind: DeviceKind,
    /// 局域网默认音质。
    pub lan_quality: AudioQuality,
    /// 公网/蜂窝默认音质。
    pub wan_quality: AudioQuality,
    /// 用户手动覆盖音质（若设置则忽略链路自动选档）。
    pub manual_quality_override: Option<AudioQuality>,
}

impl ServerProfile {
    /// 创建一个最小可用的服务器配置。
    pub fn new(
        id: impl Into<String>,
        name: impl Into<String>,
        lan_url: Option<String>,
        wan_url: Option<String>,
        device_id: impl Into<String>,
    ) -> Self {
        Self {
            id: id.into(),
            name: name.into(),
            lan_url,
            wan_url,
            server_id: None,
            token: None,
            device_id: device_id.into(),
            device_name: "TrackFerry Client".to_string(),
            device_kind: DeviceKind::Desktop,
            lan_quality: AudioQuality::Original,
            wan_quality: AudioQuality::Kbps192,
            manual_quality_override: None,
        }
    }
}

/// `/api/client/v1/ping` 中的服务端能力位。
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct PingCapabilities {
    #[serde(default)]
    pub users: bool,
    #[serde(default)]
    pub library_sync: bool,
    #[serde(default)]
    pub handoff: bool,
}

/// `/api/client/v1/ping` 返回信息。
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct PingInfo {
    pub server_id: String,
    pub version: String,
    #[serde(alias = "protocol_version", default)]
    pub client_proto: u32,
    #[serde(default)]
    pub name: Option<String>,
    #[serde(default)]
    pub multi_user: bool,
    #[serde(default)]
    pub capabilities: PingCapabilities,
}

/// 账号角色（管理员 / 家庭成员）。
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum UserRole {
    Admin,
    Member,
}

impl Default for UserRole {
    fn default() -> Self {
        Self::Admin
    }
}

/// 登录用户摘要（来自 `/api/client/v1/me` 或 `/api/session`）。
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct User {
    #[serde(default)]
    pub id: i64,
    #[serde(default)]
    pub username: String,
    #[serde(default)]
    pub name: String,
    #[serde(default)]
    pub role: UserRole,
}

/// 闹钟音箱管理权限：管理员为 `"*"`，成员为被授权的音箱 ID 列表。
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum AlarmDeviceAccess {
    All,
    Devices(Vec<String>),
}

impl Default for AlarmDeviceAccess {
    fn default() -> Self {
        Self::All
    }
}

impl AlarmDeviceAccess {
    pub fn can_manage_any(&self) -> bool {
        match self {
            Self::All => true,
            Self::Devices(list) => !list.is_empty(),
        }
    }

    pub fn can_manage(&self, device_id: &str) -> bool {
        match self {
            Self::All => true,
            Self::Devices(list) => list.iter().any(|d| d == device_id),
        }
    }
}

impl Serialize for AlarmDeviceAccess {
    fn serialize<S>(&self, serializer: S) -> Result<S::Ok, S::Error>
    where
        S: serde::Serializer,
    {
        match self {
            Self::All => serializer.serialize_str("*"),
            Self::Devices(list) => list.serialize(serializer),
        }
    }
}

impl<'de> Deserialize<'de> for AlarmDeviceAccess {
    fn deserialize<D>(deserializer: D) -> Result<Self, D::Error>
    where
        D: Deserializer<'de>,
    {
        let val = serde_json::Value::deserialize(deserializer)?;
        match val {
            serde_json::Value::String(s) if s == "*" => Ok(Self::All),
            serde_json::Value::Array(arr) => Ok(Self::Devices(
                arr.into_iter()
                    .filter_map(|v| v.as_str().map(ToString::to_string))
                    .collect(),
            )),
            _ => Ok(Self::Devices(Vec::new())),
        }
    }
}

/// 当前用户的权限能力摘要。
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Can {
    #[serde(default = "default_true")]
    pub settings: bool,
    #[serde(default)]
    pub alarm_devices: AlarmDeviceAccess,
    #[serde(default)]
    pub manage_lists: String,
}

pub(crate) fn alarm_access(all: bool, devices: &[String], device: Option<&str>) -> bool {
    all || match device {
        Some(id) => devices.iter().any(|allowed| allowed == id),
        None => !devices.is_empty(),
    }
}

impl Default for Can {
    fn default() -> Self {
        Self {
            settings: true,
            alarm_devices: AlarmDeviceAccess::All,
            manage_lists: "all".to_string(),
        }
    }
}

/// `GET /api/client/v1/me` 返回结构。
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct MeInfo {
    pub user: User,
    pub can: Can,
    #[serde(default)]
    pub server_id: Option<String>,
    #[serde(default)]
    pub experience: Option<PlaybackExperience>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct PlaybackExperience {
    pub policy: String,
    pub mode: String,
    pub can_change_mode: bool,
}

/// 歌单管理者简要信息。
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ListManager {
    pub id: i64,
    #[serde(default)]
    pub name: String,
}

/// 闹钟权限与创建人信息（对应 `/api/alarms` 扩展字段）。
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct AlarmPermissionInfo {
    #[serde(default = "default_true")]
    pub can_edit: bool,
    #[serde(default)]
    pub created_by: i64,
    #[serde(default)]
    pub created_by_name: String,
}

fn default_true() -> bool {
    true
}

/// 封面取色调色板（用于水面着色器与详情页氛围背景）。
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct CoverPalette {
    pub primary: String,
    pub secondary: String,
    pub accent: String,
    pub surface: String,
}

/// 曲目实体（同时兼容 Go `/api/client/v1/library/sync`、`/api/here`、`/api/library/online` 与沙盒结构）。
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize, Default)]
pub struct Track {
    #[serde(deserialize_with = "de_string_or_int", default)]
    pub id: String,
    #[serde(alias = "name", default)]
    pub title: String,
    #[serde(default)]
    pub artist: String,
    #[serde(deserialize_with = "de_string_or_int", default)]
    pub artist_id: String,
    #[serde(default)]
    pub album: String,
    #[serde(deserialize_with = "de_string_or_int", default)]
    pub album_id: String,
    #[serde(alias = "duration", default)]
    pub duration_ms: u64,
    #[serde(alias = "track_no", default)]
    pub track_number: u32,
    #[serde(alias = "disc_no", default)]
    pub disc_number: u32,
    #[serde(default)]
    pub year: Option<u32>,
    #[serde(alias = "format", default)]
    pub codec: String,
    #[serde(alias = "bitrate", alias = "kbps", default)]
    pub bitrate_kbps: u32,
    #[serde(default)]
    pub sample_rate: u32,
    #[serde(alias = "bits", default)]
    pub bit_depth: u16,
    #[serde(default)]
    pub channels: u16,
    #[serde(alias = "cover", default)]
    pub cover_url: Option<String>,
    #[serde(default)]
    pub cover_palette: Option<CoverPalette>,
    #[serde(default)]
    pub replay_gain_track_db: Option<f32>,
    #[serde(default)]
    pub replay_gain_album_db: Option<f32>,
    #[serde(default)]
    pub replay_gain_peak: Option<f32>,
    #[serde(default)]
    pub is_instrumental: bool,
    #[serde(alias = "favorite", default)]
    pub is_favorite: bool,
    /// 可选流派或演示合成乐音风格标签。
    #[serde(default)]
    pub style_tag: Option<String>,
    /// 在线候选曲目主键（例如 `subsonic-1:xxx`、`kuwo:123`）；带冒号在线键优先级高于数字 `id`。
    #[serde(alias = "key", default)]
    pub online: Option<String>,
    /// 曲目来源（`library` / `kuwo` / `kugou` / `migu` / `netease` / `subsonic-*`）。
    #[serde(alias = "source_key", alias = "platform", default)]
    pub source: String,
    /// Subsonic 上游平台标识（如 `kw`、`tx`、`wy`、`qq`）。
    #[serde(default)]
    pub origin: String,
    /// 会员受限不可播标记。
    #[serde(default)]
    pub restricted: bool,
    /// 失效/不可播原因（非空即置灰禁点）。
    #[serde(default)]
    pub dead: String,
    /// 音质或版本说明（如 `FLAC 无损`）。
    #[serde(default)]
    pub note: String,
    /// 入库时间戳（毫秒）。
    #[serde(default)]
    pub added_ms: i64,
    /// 音频文件字节数。
    #[serde(default)]
    pub size: u64,
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub media_version: String,
}

impl Track {
    /// 规范化后的唯一曲目主键：带冒号在线键优先于数字 `id`，彻底防止在线曲目误判为本地 `track_id`。
    pub fn canonical_id(&self) -> String {
        if let Some(ref raw) = self.online {
            let trimmed = raw.trim();
            if trimmed.contains(':') {
                return trimmed.to_string();
            }
        }
        self.id.clone()
    }
}

/// 专辑实体。
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
pub struct Album {
    #[serde(deserialize_with = "de_string_or_int", default)]
    pub id: String,
    #[serde(alias = "name", default)]
    pub title: String,
    #[serde(default)]
    pub artist: String,
    #[serde(deserialize_with = "de_string_or_int", default)]
    pub artist_id: String,
    #[serde(default)]
    pub year: Option<u32>,
    #[serde(alias = "tracks", alias = "count", alias = "songs", default)]
    pub track_count: u32,
    #[serde(alias = "cover", default)]
    pub cover_url: Option<String>,
    #[serde(default)]
    pub cover_palette: Option<CoverPalette>,
    #[serde(default)]
    pub added_ms: i64,
    #[serde(alias = "source_key", default)]
    pub source: String,
    #[serde(default)]
    pub origin: String,
}

/// 歌手实体。
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
pub struct Artist {
    #[serde(deserialize_with = "de_string_or_int", default)]
    pub id: String,
    #[serde(default)]
    pub name: String,
    #[serde(alias = "albums", default)]
    pub album_count: u32,
    #[serde(alias = "tracks", alias = "count", alias = "songs", default)]
    pub track_count: u32,
    #[serde(alias = "cover", default)]
    pub avatar_url: Option<String>,
    #[serde(default)]
    pub bio: Option<String>,
    #[serde(alias = "source_key", default)]
    pub source: String,
    #[serde(default)]
    pub origin: String,
}

impl Artist {
    /// 当服务端未下发 `id` 时（例如 `/api/client/v1/library/sync` 的 `artists` 仅含 `name`），
    /// 基于同源规范化歌手名派生稳定主键，避免 SQLite 空主键撞车。
    pub fn effective_id(&self) -> String {
        if !self.id.trim().is_empty() {
            return self.id.clone();
        }
        let n = crate::names::norm(&self.name);
        if !n.is_empty() {
            format!("name:{}", n)
        } else {
            format!("name:{}", self.name.trim())
        }
    }
}

/// 歌单跨端播放进度记忆。
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct PlaylistProgress {
    #[serde(default)]
    pub playlist_id: String,
    #[serde(deserialize_with = "de_string_or_int", default)]
    pub track_id: String,
    #[serde(default)]
    pub position_ms: u64,
    #[serde(default)]
    pub session_ms: Option<u64>,
    #[serde(default)]
    pub finished: bool,
    #[serde(default)]
    pub updated_at_ms: u64,
}

/// 歌单实体（同时兼容 `/api/client/v1/library/sync` 与 `/api/library/playlists?source=all`）。
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Playlist {
    #[serde(alias = "guid", deserialize_with = "de_string_or_int", default)]
    pub id: String,
    #[serde(default)]
    pub name: String,
    #[serde(default)]
    pub description: Option<String>,
    #[serde(alias = "cover", alias = "coverId", default)]
    pub cover_url: Option<String>,
    #[serde(deserialize_with = "de_vec_string_or_int", default)]
    pub track_ids: Vec<String>,
    #[serde(default)]
    pub progress: Option<PlaylistProgress>,
    #[serde(default)]
    pub updated_at_ms: u64,
    #[serde(alias = "trackCount", alias = "count", default)]
    pub track_count: u32,
    #[serde(default)]
    pub local: bool,
    #[serde(default)]
    pub from: String,
    #[serde(default)]
    pub source: String,
    #[serde(default)]
    pub read_only: bool,
    #[serde(default = "default_true")]
    pub can_manage: bool,
    #[serde(default)]
    pub managers: Vec<ListManager>,
}

impl Default for Playlist {
    fn default() -> Self {
        Self {
            id: String::new(),
            name: String::new(),
            description: None,
            cover_url: None,
            track_ids: Vec::new(),
            progress: None,
            updated_at_ms: 0,
            track_count: 0,
            local: false,
            from: String::new(),
            source: String::new(),
            read_only: false,
            can_manage: true,
            managers: Vec::new(),
        }
    }
}

/// 逐字歌词时间片。
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct WordTiming {
    pub start_ms: u64,
    pub end_ms: u64,
    pub text: String,
}

/// 单行歌词（支持逐字时间片与双语翻译）。
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct LyricLine {
    #[serde(alias = "at", alias = "time_ms", default)]
    pub start_ms: u64,
    #[serde(default)]
    pub end_ms: Option<u64>,
    #[serde(default)]
    pub text: String,
    #[serde(alias = "trans", default)]
    pub translation: Option<String>,
    #[serde(default)]
    pub words: Vec<WordTiming>,
}

/// 完整歌词文档。
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct LyricDocument {
    #[serde(deserialize_with = "de_string_or_int", default)]
    pub track_id: String,
    #[serde(default)]
    pub offset_ms: i64,
    #[serde(default)]
    pub is_word_timed: bool,
    #[serde(default)]
    pub is_instrumental: bool,
    #[serde(default)]
    pub lines: Vec<LyricLine>,
}

/// 曲目评论（兼容 Go `/api/client/v1/comments` 的 user/text/likes/at 与沙盒结构）。
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Comment {
    #[serde(deserialize_with = "de_string_or_int", default)]
    pub id: String,
    #[serde(alias = "user", default)]
    pub author: String,
    #[serde(default)]
    pub avatar_color: String,
    #[serde(alias = "text", default)]
    pub content: String,
    #[serde(alias = "likes", default)]
    pub liked_count: u64,
    #[serde(alias = "at", deserialize_with = "de_string_or_int", default)]
    pub created_at: String,
    #[serde(default)]
    pub is_hot: bool,
}

/// 分页评论结果。
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct CommentPage {
    #[serde(default)]
    pub track_id: String,
    #[serde(default)]
    pub page: u32,
    #[serde(default)]
    pub page_size: u32,
    #[serde(default)]
    pub total: u32,
    #[serde(default)]
    pub has_more: bool,
    #[serde(default)]
    pub items: Vec<Comment>,
}

/// 多平台榜单实体。
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct Chart {
    #[serde(alias = "key", default)]
    pub id: String,
    #[serde(default)]
    pub platform: String,
    #[serde(default)]
    pub name: String,
    #[serde(default)]
    pub subtitle: String,
    #[serde(default)]
    pub updated_label: String,
    #[serde(default)]
    pub tracks: Vec<Track>,
}

/// 播放输出目标类型。
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum OutputTargetKind {
    Local,
    Speaker,
    Tv,
    Cast,
}

/// 播放输出目标（本机 / 小爱音箱 / 电视）。
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct OutputTarget {
    pub id: String,
    pub name: String,
    pub kind: OutputTargetKind,
    pub room: Option<String>,
    pub is_online: bool,
    pub supports_handoff: bool,
    pub volume_percent: u8,
}

/// 播放状态枚举。
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum TransportState {
    Stopped,
    Loading,
    Playing,
    Paused,
    Error,
}

/// 单一播放状态源快照（§4 乐观更新 + 校正模型）。
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct PlaybackState {
    pub transport: TransportState,
    pub current_track_id: Option<String>,
    pub position_ms: u64,
    pub duration_ms: u64,
    pub volume: f32,
    pub muted: bool,
    pub active_target: OutputTarget,
    pub active_route: NetworkRoute,
    pub active_quality: AudioQuality,
    /// 拖动进度条时记录待确认的 Seek 目标（超过 300ms 未确认回退底层位置）。
    pub pending_seek_ms: Option<u64>,
    pub updated_at_ms: u64,
}

/// 队列循环与随机模式。
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum RepeatMode {
    Off,
    All,
    One,
}

/// 队列状态快照。
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct QueueState {
    pub items: Vec<String>,
    pub current_index: Option<usize>,
    pub shuffle: bool,
    pub repeat: RepeatMode,
    pub played_history: Vec<String>,
    pub active_playlist_id: Option<String>,
}

/// 离线下载任务状态。
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum DownloadStatus {
    Pending,
    Downloading,
    Paused,
    Completed,
    Failed,
}

/// 离线下载任务。
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct DownloadTask {
    pub task_id: String,
    pub track_id: String,
    pub quality: AudioQuality,
    pub status: DownloadStatus,
    pub bytes_downloaded: u64,
    pub total_bytes: Option<u64>,
    pub etag: Option<String>,
    pub is_explicit_pin: bool,
    pub error_message: Option<String>,
    pub updated_at_ms: u64,
}

/// 曲库增量同步数据包。
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize, Default)]
pub struct LibrarySyncDelta {
    #[serde(alias = "version", default)]
    pub library_version: u64,
    #[serde(default)]
    pub latest_version: u64,
    #[serde(alias = "full_sync", default)]
    pub full_reset: bool,
    #[serde(default)]
    pub has_more: bool,
    #[serde(default)]
    pub next_cursor: i64,
    #[serde(default)]
    pub catalog_tag: String,
    #[serde(alias = "tracks", default)]
    pub upsert_tracks: Vec<Track>,
    #[serde(
        alias = "deleted_track_ids",
        deserialize_with = "de_vec_string_or_int",
        default
    )]
    pub delete_track_ids: Vec<String>,
    #[serde(alias = "albums", default)]
    pub upsert_albums: Vec<Album>,
    #[serde(default)]
    pub delete_album_ids: Vec<String>,
    #[serde(alias = "artists", default)]
    pub upsert_artists: Vec<Artist>,
    #[serde(default)]
    pub delete_artist_ids: Vec<String>,
    #[serde(alias = "playlists", default)]
    pub upsert_playlists: Vec<Playlist>,
    #[serde(alias = "deleted_playlist_ids", default)]
    pub delete_playlist_ids: Vec<String>,
}

/// 音频真实规格（1:1 对齐 `GET /api/tech`）。
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
pub struct SongTech {
    #[serde(default)]
    pub known: bool,
    #[serde(default)]
    pub format: String,
    #[serde(default)]
    pub kbps: u32,
    #[serde(default)]
    pub sample_rate: u32,
    #[serde(default)]
    pub bits: u16,
    #[serde(default)]
    pub tier: String,
    #[serde(default)]
    pub label: String,
    #[serde(default)]
    pub from: String,
    #[serde(default)]
    pub source: String,
    #[serde(default)]
    pub upstream: String,
    #[serde(default)]
    pub origin: String,
    #[serde(default)]
    pub origin_name: String,
    #[serde(default)]
    pub brand: String,
}

/// 跨平台可用版本条目（1:1 对齐 `GET /api/versions`）。
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
pub struct SongVersion {
    #[serde(default)]
    pub source: String,
    #[serde(default)]
    pub track_id: i64,
    #[serde(default)]
    pub online: String,
    #[serde(default)]
    pub origin: String,
    #[serde(default)]
    pub title: String,
    #[serde(default)]
    pub artist: String,
    #[serde(default)]
    pub album: String,
    #[serde(default)]
    pub duration_ms: u64,
    #[serde(default)]
    pub error: String,
    #[serde(default)]
    pub tech: SongTech,
}

/// 服务端下发的本机播放/续接列表（1:1 对齐 `GET /api/here?source=...`）。
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize, Default)]
pub struct HereListResponse {
    #[serde(default)]
    pub list: String,
    #[serde(default)]
    pub playlist_id: Option<String>,
    #[serde(default)]
    pub songs: Vec<Track>,
}

/// 音箱实时控制状态（1:1 对齐 `GET /api/devices/{id}/control`）。
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
pub struct SpeakerControlState {
    #[serde(default)]
    pub volume: Option<i32>,
    #[serde(default)]
    pub mode: String,
    #[serde(default)]
    pub count: u32,
    #[serde(default)]
    pub list: String,
    #[serde(default)]
    pub aside: bool,
}

/// 音箱服务端队列单行（1:1 对齐 `GET /api/devices/{id}/queue`）。
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
pub struct SpeakerQueueRow {
    #[serde(default)]
    pub id: i64,
    #[serde(default)]
    pub at: i32,
    #[serde(default)]
    pub wish: i64,
    #[serde(default)]
    pub title: String,
    #[serde(default)]
    pub artist: String,
    #[serde(default)]
    pub cover: String,
    #[serde(default)]
    pub duration_ms: u64,
    #[serde(default)]
    pub source: String,
    #[serde(default)]
    pub origin: String,
    #[serde(default)]
    pub online: String,
    #[serde(default)]
    pub automatic: bool,
}

/// 音箱服务端队列分页响应（1:1 对齐 `GET /api/devices/{id}/queue`）。
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
pub struct SpeakerQueuePage {
    #[serde(default)]
    pub list: String,
    #[serde(default)]
    pub mode: String,
    #[serde(default)]
    pub total: u32,
    #[serde(default)]
    pub left: u32,
    #[serde(default)]
    pub aside: bool,
    #[serde(default)]
    pub wishes: Vec<SpeakerQueueRow>,
    #[serde(default)]
    pub songs: Vec<SpeakerQueueRow>,
}

/// 在线歌手/专辑货架单条（1:1 对齐 `GET /api/library/online/artists` & `albums`）。
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
pub struct OnlineShelfItem {
    #[serde(default)]
    pub kind: String,
    #[serde(default)]
    pub source: String,
    #[serde(default)]
    pub origin: String,
    #[serde(deserialize_with = "de_string_or_int", default)]
    pub id: String,
    #[serde(alias = "title", default)]
    pub name: String,
    #[serde(default)]
    pub artist: String,
    #[serde(default)]
    pub cover: String,
    #[serde(alias = "tracks", default)]
    pub songs: u32,
    #[serde(default)]
    pub albums: u32,
    #[serde(default)]
    pub released_ms: i64,
}

/// 在线歌手/专辑分页响应。
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
pub struct OnlineShelfPage {
    #[serde(default)]
    pub page: u32,
    #[serde(default)]
    pub total: u32,
    #[serde(default)]
    pub more: bool,
    #[serde(default)]
    pub items: Vec<OnlineShelfItem>,
}

/// 歌单来源描述（1:1 对齐 `GET /api/library/playlists?source=all`）。
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
pub struct PlaylistSourceInfo {
    #[serde(default)]
    pub id: String,
    #[serde(default)]
    pub name: String,
    #[serde(default)]
    pub can_create: bool,
}

/// 全部歌单响应信封（1:1 对齐 `GET /api/library/playlists?source=all`）。
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
pub struct PlaylistsEnvelope {
    #[serde(default)]
    pub playlists: Vec<Playlist>,
    #[serde(default)]
    pub sources: Vec<PlaylistSourceInfo>,
    #[serde(default)]
    pub unavailable: Vec<PlaylistSourceInfo>,
}

/// 批量加入歌单结果条目（1:1 对齐 `POST /api/lists/playlist-writes`）。
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
pub struct PlaylistWriteTarget {
    #[serde(default)]
    pub id: String,
    #[serde(default)]
    pub name: String,
    #[serde(default)]
    pub status: String,
    #[serde(default)]
    pub error: String,
}

/// 本地 SQLite 曲库统计信息。
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
pub struct LibraryStats {
    pub version: u64,
    pub catalog_tag: String,
    pub track_count: u64,
    pub album_count: u64,
    pub artist_count: u64,
    pub playlist_count: u64,
}

/// 在线聚合搜索结果。
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct OnlineSearchResult {
    #[serde(default)]
    pub query: String,
    #[serde(default)]
    pub page: u32,
    #[serde(default)]
    pub source_summary: Vec<String>,
    #[serde(alias = "online", default)]
    pub tracks: Vec<Track>,
}

/// 免登录测试模式边缘故障注入配置（§8.4）。
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
pub struct SandboxFaultConfig {
    /// 模拟慢网延迟（毫秒）。
    pub simulated_latency_ms: u64,
    /// 强制模拟内外网链路状态。
    pub forced_route: Option<NetworkRoute>,
    /// 模拟弱网自动降档音质。
    pub simulate_weak_network_downgrade: bool,
    /// 强制隐藏封面以验收缺省封面占位态。
    pub hide_covers: bool,
    /// 强制返回离线缓存命中标记。
    pub force_offline_cache_hit: bool,
}
