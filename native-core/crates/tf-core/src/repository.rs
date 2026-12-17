//! 统一音乐业务仓储抽象（同源架构）。
//!
//! 真实远程服务端客户端与免登录沙盒测试数据源均实现同一 `MusicRepository` trait，
//! 确保 UI、队列、搜索、缓存与播放控制层完全不感知真假服务端。

use crate::error::TfResult;
use crate::models::{
    Album, Artist, AudioQuality, Chart, CommentPage, LibrarySyncDelta, LyricDocument, NetworkRoute,
    OnlineSearchResult, OutputTarget, PingInfo, Playlist, PlaylistProgress, Track,
};

/// 音乐数据仓储核心接口。
pub trait MusicRepository: Send + Sync {
    /// 服务端探活。
    fn ping(&self) -> TfResult<PingInfo>;

    /// 当前生效的链路状态。
    fn active_route(&self) -> NetworkRoute;

    /// 当前生效的音质档位。
    fn active_quality(&self) -> AudioQuality;

    /// 拉取曲库增量同步数据包（`since_version == 0` 时拉取全量）。
    fn sync_library(&self, since_version: u64) -> TfResult<LibrarySyncDelta>;

    /// 获取全部曲目摘要。
    fn list_tracks(&self) -> TfResult<Vec<Track>>;

    /// 获取全部专辑。
    fn list_albums(&self) -> TfResult<Vec<Album>>;

    /// 获取全部歌手。
    fn list_artists(&self) -> TfResult<Vec<Artist>>;

    /// 获取全部歌单。
    fn list_playlists(&self) -> TfResult<Vec<Playlist>>;

    /// 获取收藏曲目 ID 列表。
    fn list_favorites(&self) -> TfResult<Vec<String>>;

    /// 切换收藏状态并返回最新是否收藏。
    fn toggle_favorite(&self, track_id: &str) -> TfResult<bool>;

    /// 获取多平台榜单列表。
    fn list_charts(&self) -> TfResult<Vec<Chart>>;

    /// 在线聚合搜索。
    fn search_online(&self, query: &str, page: u32) -> TfResult<OnlineSearchResult>;

    /// 获取曲目歌词（含逐字时间片与偏移量）。
    fn get_lyrics(&self, track_id: &str) -> TfResult<LyricDocument>;

    /// 更新歌词偏移量（毫秒），与网页和电视共用同一偏移值。
    fn set_lyric_offset(&self, track_id: &str, offset_ms: i64) -> TfResult<i64>;

    /// 分页获取曲目热评。
    fn get_comments(&self, track_id: &str, page: u32, page_size: u32) -> TfResult<CommentPage>;

    /// 获取可用输出目标（本机 / 小爱音箱 / 电视）。
    fn list_output_targets(&self) -> TfResult<Vec<OutputTarget>>;

    /// 保存歌单跨端播放进度。
    fn save_playlist_progress(&self, progress: PlaylistProgress) -> TfResult<()>;
}
