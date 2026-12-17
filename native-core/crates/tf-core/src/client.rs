//! TrackFerry `/api/client/v1` HTTP 客户端实现。
//!
//! 支持：
//! - 400ms LAN / WAN 自动选路与 `server_id` 校验
//! - 6 位码配对、二维码配对、管理员密码换设备 Token、设备注销
//! - 曲库增量同步、歌词、热评、榜单、在线聚合搜索与标准 HTTP Range 音频流拉取

use std::io::Read;
use std::sync::RwLock;
use std::time::Duration;

use serde::{Deserialize, Serialize};

use crate::error::{TfError, TfResult};
use crate::library::LibraryStore;
use crate::library_mirror::LibrarySync;
use crate::models::{
    Album, Artist, AudioQuality, Chart, CommentPage, DeviceKind, HereListResponse, LibraryStats,
    LibrarySyncDelta, LyricDocument, MeInfo, NetworkRoute, NetworkTransport, OnlineSearchResult,
    OnlineShelfPage, OutputTarget, PingInfo, Playlist, PlaylistProgress, PlaylistsEnvelope,
    ServerProfile, SongTech, SongVersion, SpeakerControlState, SpeakerQueuePage, Track,
};
use crate::repository::MusicRepository;
use crate::routing::{PingProber, RouteDecision, RouteSelector};
use crate::sources::SourceMeta;

/// 配对响应结构（6 位码配对或二维码配对）。
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct PairResponse {
    pub id: Option<String>,
    pub status: String,
    #[serde(alias = "code")]
    pub pair_code: Option<String>,
    pub token: Option<String>,
    pub server_id: Option<String>,
}

/// 密码认证响应结构（兼容顶层 device_id 与 Go 返回的嵌套 device.id）。
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct AuthTokenResponse {
    pub token: String,
    #[serde(default)]
    pub device_id: String,
    #[serde(default)]
    pub device: Option<AuthDeviceSummary>,
    pub server_id: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct AuthDeviceSummary {
    #[serde(default)]
    pub id: String,
    #[serde(default)]
    pub name: String,
}

/// HTTP Range 下载分片响应。
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct RangeChunkResponse {
    pub bytes: Vec<u8>,
    pub total_bytes: Option<u64>,
    pub etag: Option<String>,
    pub status: u16,
}

/// 基于 `ureq` 的真实 `PingProber` 实现。
#[derive(Debug, Default, Clone)]
pub struct HttpPingProber;

impl PingProber for HttpPingProber {
    fn probe_ping(&self, base_url: &str, timeout: Duration) -> TfResult<PingInfo> {
        let url = format!("{}/api/client/v1/ping", base_url.trim_end_matches('/'));
        let agent = ureq::AgentBuilder::new()
            .timeout_connect(timeout)
            .timeout_read(timeout)
            .timeout_write(timeout)
            .build();
        let resp = agent
            .get(&url)
            .call()
            .map_err(|e| TfError::Network(e.to_string()))?;
        let info: PingInfo = resp
            .into_json()
            .map_err(|e| TfError::Network(format!("ping JSON 解析失败: {}", e)))?;
        Ok(info)
    }
}

/// 真实 TrackFerry 客户端（实现 `MusicRepository`）。
pub struct TrackFerryClient {
    selector: RwLock<RouteSelector>,
    prober: HttpPingProber,
    /// 整个客户端共用一个 Agent：ureq 的连接池挂在 Agent 上，复用它才能保持 Keep-Alive，
    /// 分页同步和分片取流不必每次都重做 TCP/TLS 握手。
    agent: ureq::Agent,
}

impl TrackFerryClient {
    /// 创建客户端实例。
    pub fn new(profile: ServerProfile) -> Self {
        Self {
            selector: RwLock::new(RouteSelector::new(profile)),
            prober: HttpPingProber,
            agent: {
                let timeout = Duration::from_secs(10);
                ureq::AgentBuilder::new()
                    .timeout_connect(timeout)
                    .timeout_read(timeout)
                    .timeout_write(timeout)
                    .build()
            },
        }
    }

    /// 触发内外网自动选路。
    pub fn refresh_route(&self, transport: NetworkTransport) -> TfResult<RouteDecision> {
        let mut sel = self
            .selector
            .write()
            .map_err(|_| TfError::Internal("选路器写锁异常".to_string()))?;
        sel.on_transport_changed(transport, &self.prober)
    }

    /// 导出当前配置快照。
    pub fn profile_snapshot(&self) -> TfResult<ServerProfile> {
        let sel = self
            .selector
            .read()
            .map_err(|_| TfError::Internal("选路器读锁异常".to_string()))?;
        Ok(sel.profile().clone())
    }

    /// 发起 6 位码配对请求（`POST /api/client/v1/pair`）。
    pub fn start_six_digit_pair(&self) -> TfResult<PairResponse> {
        let (_device_id, device_name, device_kind) = self.device_identity()?;
        let body = serde_json::json!({
            "device_name": device_name,
            "platform": device_kind.as_platform_str(),
            "app_version": env!("CARGO_PKG_VERSION"),
        });
        let resp: PairResponse = self.post_json("/api/client/v1/pair", &body, false)?;
        self.apply_pair_token(&resp)?;
        Ok(resp)
    }

    /// 轮询 6 位码配对状态（`GET /api/client/v1/pair/{id}`），管理员批准后自动保存设备令牌。
    pub fn poll_six_digit_pair(&self, pair_id: &str) -> TfResult<PairResponse> {
        let resp: PairResponse =
            self.get_json(&format!("/api/client/v1/pair/{}", url_encode(pair_id)))?;
        self.apply_pair_token(&resp)?;
        Ok(resp)
    }

    /// 扫码二维码配对（`POST /api/client/v1/pair/qr`）。
    pub fn redeem_qr_pair(&self, qr_ticket: &str) -> TfResult<PairResponse> {
        let (device_id, device_name, device_kind) = self.device_identity()?;
        let body = serde_json::json!({
            "qr_token": qr_ticket,
            "device_id": device_id,
            "device_name": device_name,
            "platform": device_kind.as_platform_str(),
        });
        let resp: PairResponse = self.post_json("/api/client/v1/pair/qr", &body, false)?;
        self.apply_pair_token(&resp)?;
        Ok(resp)
    }

    /// 使用管理员密码换取设备专属 Bearer Token（单用户兼容入口）。
    pub fn login_with_password(&self, admin_password: &str) -> TfResult<AuthTokenResponse> {
        self.login_with_credentials(None, admin_password)
    }

    /// 使用用户名和密码换取设备专属 Bearer Token（单用户时可传 `None`）。
    pub fn login_with_credentials(
        &self,
        username: Option<&str>,
        password: &str,
    ) -> TfResult<AuthTokenResponse> {
        let (device_id, device_name, device_kind) = self.device_identity()?;
        let mut body = serde_json::json!({
            "password": password,
            "device_id": device_id,
            "device_name": device_name,
            "platform": device_kind.as_platform_str(),
        });
        if let Some(u) = username.map(str::trim).filter(|s| !s.is_empty()) {
            if let Some(obj) = body.as_object_mut() {
                obj.insert(
                    "username".to_string(),
                    serde_json::Value::String(u.to_string()),
                );
            }
        }
        let mut resp: AuthTokenResponse = self.post_json("/api/client/v1/auth", &body, false)?;
        if resp.device_id.is_empty() {
            if let Some(dev) = &resp.device {
                resp.device_id = dev.id.clone();
            }
        }
        let mut sel = self
            .selector
            .write()
            .map_err(|_| TfError::Internal("选路器写锁异常".to_string()))?;
        sel.profile_mut().token = Some(resp.token.clone());
        if let Some(sid) = &resp.server_id {
            sel.profile_mut().server_id = Some(sid.clone());
        }
        Ok(resp)
    }

    /// 获取当前设备所属用户与权限能力（`GET /api/client/v1/me`）。
    pub fn me(&self) -> TfResult<MeInfo> {
        self.get_json("/api/client/v1/me")
    }

    /// 注销当前设备并清空本地 Token（`POST /api/client/v1/logout`）。
    pub fn logout(&self) -> TfResult<()> {
        let body = serde_json::json!({});
        let _: serde_json::Value = self.post_json("/api/client/v1/logout", &body, true)?;
        let mut sel = self
            .selector
            .write()
            .map_err(|_| TfError::Internal("选路器写锁异常".to_string()))?;
        sel.profile_mut().token = None;
        Ok(())
    }

    /// 拉取音频流或离线下载分片（支持标准 HTTP `Range` 与 `ETag`）。
    pub fn fetch_audio_range(
        &self,
        track_id: &str,
        quality: AudioQuality,
        for_download: bool,
        start_byte: u64,
        end_byte: Option<u64>,
        if_range_etag: Option<&str>,
    ) -> TfResult<RangeChunkResponse> {
        let kind = if for_download { "download" } else { "stream" };
        let normalized_ref = if track_id.parse::<i64>().is_ok() || track_id.starts_with("online:") {
            track_id.to_string()
        } else {
            format!("online:{}", track_id)
        };
        let path = format!(
            "/api/client/v1/{}/{}?quality={}",
            kind,
            url_encode(&normalized_ref),
            quality.as_query_value()
        );
        let (url, token) = self.resolve_endpoint(&path)?;
        let agent = self.build_agent();
        let mut req = agent.get(&url);
        if let Some(tok) = token {
            req = req.set("Authorization", &format!("Bearer {}", tok));
        }
        let range_val = match end_byte {
            Some(end) => format!("bytes={}-{}", start_byte, end),
            None => format!("bytes={}-", start_byte),
        };
        req = req.set("Range", &range_val);
        if let Some(etag) = if_range_etag {
            req = req.set("If-Range", etag);
        }

        let resp = map_ureq_result(req.call())?;
        let status = resp.status();
        let etag = resp.header("ETag").map(ToString::to_string);
        let total_bytes =
            parse_total_from_content_range(resp.header("Content-Range")).or_else(|| {
                resp.header("Content-Length")
                    .and_then(|v| v.parse::<u64>().ok())
            });
        let mut bytes = Vec::new();
        resp.into_reader()
            .read_to_end(&mut bytes)
            .map_err(TfError::Io)?;
        Ok(RangeChunkResponse {
            bytes,
            total_bytes,
            etag,
            status,
        })
    }

    fn apply_pair_token(&self, resp: &PairResponse) -> TfResult<()> {
        if let Some(tok) = &resp.token {
            let mut sel = self
                .selector
                .write()
                .map_err(|_| TfError::Internal("选路器写锁异常".to_string()))?;
            sel.profile_mut().token = Some(tok.clone());
            if let Some(sid) = &resp.server_id {
                sel.profile_mut().server_id = Some(sid.clone());
            }
        }
        Ok(())
    }

    fn device_identity(&self) -> TfResult<(String, String, DeviceKind)> {
        let sel = self
            .selector
            .read()
            .map_err(|_| TfError::Internal("选路器读锁异常".to_string()))?;
        let p = sel.profile();
        Ok((p.device_id.clone(), p.device_name.clone(), p.device_kind))
    }

    fn resolve_endpoint(&self, path: &str) -> TfResult<(String, Option<String>)> {
        let sel = self
            .selector
            .read()
            .map_err(|_| TfError::Internal("选路器读锁异常".to_string()))?;
        let base = sel
            .active_base_url()
            .or(sel.profile().lan_url.as_deref())
            .or(sel.profile().wan_url.as_deref())
            .ok_or_else(|| TfError::Offline("尚未配置或探测到可用服务器地址".to_string()))?;
        let url = format!("{}{}", base.trim_end_matches('/'), path);
        Ok((url, sel.profile().token.clone()))
    }

    fn build_agent(&self) -> ureq::Agent {
        // Agent 内部是共享连接池的句柄，克隆开销很小
        self.agent.clone()
    }

    fn get_json<T: for<'de> Deserialize<'de>>(&self, path: &str) -> TfResult<T> {
        let (url, token) = self.resolve_endpoint(path)?;
        let agent = self.build_agent();
        let mut req = agent.get(&url).set("X-Requested-With", "trackferry");
        if path == "/api/client/v1/me" {
            req = req.set("X-TrackFerry-Experience", "1");
        }
        if let Some(tok) = token {
            req = req.set("Authorization", &format!("Bearer {}", tok));
        }
        let resp = map_ureq_result(req.call())?;
        resp.into_json()
            .map_err(|e| TfError::Network(format!("响应 JSON 解析失败: {}", e)))
    }

    fn post_json<B: Serialize, T: for<'de> Deserialize<'de>>(
        &self,
        path: &str,
        body: &B,
        require_auth: bool,
    ) -> TfResult<T> {
        let (url, token) = self.resolve_endpoint(path)?;
        if require_auth && token.is_none() {
            return Err(TfError::Auth("当前设备尚未完成认证".to_string()));
        }
        let agent = self.build_agent();
        let mut req = agent.post(&url).set("X-Requested-With", "trackferry");
        if let Some(tok) = token {
            req = req.set("Authorization", &format!("Bearer {}", tok));
        }
        let resp = map_ureq_result(req.send_json(body))?;
        resp.into_json()
            .map_err(|e| TfError::Network(format!("响应 JSON 解析失败: {}", e)))
    }

    fn put_json<B: Serialize, T: for<'de> Deserialize<'de>>(
        &self,
        path: &str,
        body: &B,
        require_auth: bool,
    ) -> TfResult<T> {
        let (url, token) = self.resolve_endpoint(path)?;
        if require_auth && token.is_none() {
            return Err(TfError::Auth("当前设备尚未完成认证".to_string()));
        }
        let agent = self.build_agent();
        let mut req = agent.put(&url).set("X-Requested-With", "trackferry");
        if let Some(tok) = token {
            req = req.set("Authorization", &format!("Bearer {}", tok));
        }
        let resp = map_ureq_result(req.send_json(body))?;
        if resp.status() == 204 {
            return Ok(serde_json::from_value(serde_json::Value::Null)?);
        }
        resp.into_json()
            .map_err(|e| TfError::Network(format!("响应 JSON 解析失败: {}", e)))
    }

    fn delete_json<B: Serialize, T: for<'de> Deserialize<'de>>(
        &self,
        path: &str,
        body: &B,
        require_auth: bool,
    ) -> TfResult<T> {
        let (url, token) = self.resolve_endpoint(path)?;
        if require_auth && token.is_none() {
            return Err(TfError::Auth("当前设备尚未完成认证".to_string()));
        }
        let agent = self.build_agent();
        let mut req = agent.delete(&url).set("X-Requested-With", "trackferry");
        if let Some(tok) = token {
            req = req.set("Authorization", &format!("Bearer {}", tok));
        }
        let resp = map_ureq_result(req.send_json(body))?;
        resp.into_json()
            .map_err(|e| TfError::Network(format!("响应 JSON 解析失败: {}", e)))
    }

    /// 将服务端曲库完整同步（全量分页 / 增量版本推进 + `catalog_tag` + 权威歌单）落入本地 SQLite。
    pub fn sync_library_all(&self, store: &mut LibraryStore) -> TfResult<LibraryStats> {
        let mut sync = LibrarySync::start(store, false)?;
        let result = (|| -> TfResult<()> {
            while let Some(request) = sync.request() {
                let mut path = format!(
                    "/api/client/v1/library/sync?since={}&limit=500",
                    request.since
                );
                if request.cursor > 0 {
                    path.push_str(&format!("&cursor={}", request.cursor));
                }
                if !request.catalog_tag.is_empty() {
                    path.push_str(&format!("&catalog={}", url_encode(&request.catalog_tag)));
                }
                let delta: LibrarySyncDelta = self.get_json(&path)?;
                sync.apply(store, &delta)?;
            }
            store.finish_sync(true)
        })();
        if let Err(error) = result {
            let _ = store.finish_sync(false);
            return Err(error);
        }

        // 同步刷新全来源歌单（本地 + 飞牛 + 曲库服务器），解决只看 /library/sync 漏歌单的问题
        if let Ok(env) = self.fetch_playlists_all("all") {
            let _ = store.replace_playlists(&env.playlists);
        }

        store.stats()
    }

    /// 拉取服务端音源目录（`GET /api/sources`）。
    pub fn fetch_sources(&self) -> TfResult<Vec<SourceMeta>> {
        let raw: serde_json::Value = self.get_json("/api/sources")?;
        let arr = raw.get("sources").cloned().unwrap_or_else(|| raw.clone());
        serde_json::from_value(arr)
            .map_err(|e| TfError::Network(format!("音源列表解析失败: {}", e)))
    }

    /// 拉取曲目真实音质规格（`GET /api/tech`）。
    pub fn fetch_song_tech(
        &self,
        track_id: Option<i64>,
        online_key: Option<&str>,
    ) -> TfResult<SongTech> {
        let path = if let Some(tid) = track_id.filter(|&v| v > 0) {
            format!("/api/tech?track={}", tid)
        } else if let Some(key) = online_key.filter(|s| !s.trim().is_empty()) {
            let clean = key.trim().strip_prefix("online:").unwrap_or(key.trim());
            format!("/api/tech?online={}", url_encode(clean))
        } else {
            return Err(TfError::Internal("缺少 track_id 或 online_key".into()));
        };
        self.get_json(&path)
    }

    /// 拉取跨平台可用版本（`GET /api/versions`）。
    pub fn fetch_song_versions(
        &self,
        title: &str,
        artist: &str,
        fresh: bool,
    ) -> TfResult<Vec<SongVersion>> {
        #[derive(Deserialize)]
        struct VersionsEnv {
            #[serde(alias = "items", default)]
            versions: Vec<SongVersion>,
        }
        let path = format!(
            "/api/versions?title={}&artist={}{}",
            url_encode(title),
            url_encode(artist),
            if fresh { "&fresh=1" } else { "" }
        );
        let env: VersionsEnv = self.get_json(&path)?;
        Ok(env.versions)
    }

    /// 向服务端请求本机播放/续接列表（`GET /api/here?source=...`）。
    pub fn fetch_here_list(
        &self,
        source: &str,
        id: Option<&str>,
        name: Option<&str>,
    ) -> TfResult<HereListResponse> {
        let mut path = format!("/api/here?source={}", url_encode(source));
        if let Some(v) = id.filter(|s| !s.is_empty()) {
            path.push_str(&format!("&id={}", url_encode(v)));
        }
        if let Some(v) = name.filter(|s| !s.is_empty()) {
            path.push_str(&format!("&name={}", url_encode(v)));
        }
        self.get_json(&path)
    }

    /// 拉取全来源歌单（`GET /api/library/playlists?source=...`）。
    pub fn fetch_playlists_all(&self, source: &str) -> TfResult<PlaylistsEnvelope> {
        let path = if source.trim().is_empty() {
            "/api/library/playlists".to_string()
        } else {
            format!("/api/library/playlists?source={}", url_encode(source))
        };
        self.get_json(&path)
    }

    /// 拉取音箱实时控制状态（`GET /api/devices/{id}/control`）。
    pub fn fetch_speaker_control(&self, device_id: &str) -> TfResult<SpeakerControlState> {
        self.get_json(&format!("/api/devices/{}/control", url_encode(device_id)))
    }

    /// 拉取音箱服务端队列（`GET /api/devices/{id}/queue?from=...`）。
    pub fn fetch_speaker_queue(&self, device_id: &str, from: u32) -> TfResult<SpeakerQueuePage> {
        self.get_json(&format!(
            "/api/devices/{}/queue?from={}",
            url_encode(device_id),
            from
        ))
    }

    /// 搜索在线歌手或专辑分页（`GET /api/library/online/{kind}s?q=...&page=...`）。
    pub fn search_online_shelves(
        &self,
        kind: &str,
        query: &str,
        page: u32,
    ) -> TfResult<OnlineShelfPage> {
        let plural = match kind {
            "artist" | "artists" => "artists",
            _ => "albums",
        };
        self.get_json(&format!(
            "/api/library/online/{}?q={}&page={}",
            plural,
            url_encode(query),
            page.max(1)
        ))
    }

    /// 按歌名、歌手与可选在线键查询评论（支持 `hot` / `new` 分页）。
    pub fn get_comments_for_song(
        &self,
        title: &str,
        artist: &str,
        online_key: Option<&str>,
        tab: &str,
        offset: u32,
    ) -> TfResult<CommentPage> {
        let mut path = format!(
            "/api/client/v1/comments?title={}&artist={}&tab={}&offset={}",
            url_encode(title),
            url_encode(artist),
            url_encode(if tab.is_empty() { "hot" } else { tab }),
            offset
        );
        if let Some(ok) = online_key.filter(|s| !s.trim().is_empty()) {
            let clean = ok.trim().strip_prefix("online:").unwrap_or(ok.trim());
            path.push_str(&format!("&online={}", url_encode(clean)));
        }
        let raw: serde_json::Value = self.get_json(&path)?;
        let mut parsed: CommentPage = serde_json::from_value(raw.clone())
            .map_err(|e| TfError::Network(format!("评论解析失败: {}", e)))?;
        if !parsed.has_more {
            if let Some(next_off) = raw.get("next").and_then(|v| v.as_u64()) {
                parsed.has_more = next_off > offset as u64;
            }
        }
        Ok(parsed)
    }

    /// 显式设置收藏状态（收藏用 POST，取消收藏用 DELETE）。
    pub fn set_favorite(&self, track_id: &str, on: bool) -> TfResult<bool> {
        #[derive(Deserialize)]
        struct FavResp {
            #[serde(alias = "is_favorite")]
            favorite: bool,
            targets: Option<Vec<crate::client_policy::WriteTarget>>,
        }
        let body = if let Ok(num_id) = track_id.parse::<i64>() {
            serde_json::json!({ "track_id": num_id })
        } else {
            serde_json::json!({ "online": track_id })
        };
        let resp: FavResp = if on {
            self.post_json("/api/client/v1/favorites", &body, true)?
        } else {
            self.delete_json("/api/client/v1/favorites", &body, true)?
        };
        if let Some(targets) = resp.targets {
            let outcome = crate::client_policy::write_outcome(targets, None);
            if let Some(message) = outcome["error"].as_str().filter(|text| !text.is_empty()) {
                return Err(TfError::Network(message.into()));
            }
        }
        Ok(resp.favorite)
    }
}

impl MusicRepository for TrackFerryClient {
    fn ping(&self) -> TfResult<PingInfo> {
        self.get_json("/api/client/v1/ping")
    }

    fn active_route(&self) -> NetworkRoute {
        self.selector
            .read()
            .map(|s| s.active_route())
            .unwrap_or(NetworkRoute::Offline)
    }

    fn active_quality(&self) -> AudioQuality {
        self.selector
            .read()
            .map(|s| s.effective_quality())
            .unwrap_or(AudioQuality::Kbps192)
    }

    fn sync_library(&self, since_version: u64) -> TfResult<LibrarySyncDelta> {
        self.get_json(&format!(
            "/api/client/v1/library/sync?since={}",
            since_version
        ))
    }

    fn list_tracks(&self) -> TfResult<Vec<Track>> {
        // 按 has_more + next_cursor 循环分页拉全，不截断前 200 首
        let mut all = Vec::new();
        let mut cursor: i64 = 0;
        loop {
            let path = if cursor > 0 {
                format!(
                    "/api/client/v1/library/sync?since=0&cursor={}&limit=500",
                    cursor
                )
            } else {
                "/api/client/v1/library/sync?since=0&limit=500".to_string()
            };
            let page: LibrarySyncDelta = self.get_json(&path)?;
            all.extend(page.upsert_tracks);
            if !page.has_more {
                break;
            }
            if page.next_cursor <= cursor {
                return Err(TfError::Network("曲库同步游标没有前进".into()));
            }
            cursor = page.next_cursor;
        }
        Ok(all)
    }

    fn list_albums(&self) -> TfResult<Vec<Album>> {
        Ok(self.sync_library(0)?.upsert_albums)
    }

    fn list_artists(&self) -> TfResult<Vec<Artist>> {
        Ok(self.sync_library(0)?.upsert_artists)
    }

    fn list_playlists(&self) -> TfResult<Vec<Playlist>> {
        let raw: serde_json::Value = self.get_json("/api/client/v1/playlists")?;
        if raw.is_array() {
            return serde_json::from_value(raw)
                .map_err(|e| TfError::Network(format!("歌单列表解析失败: {}", e)));
        }
        let arr = raw
            .get("playlists")
            .or_else(|| raw.get("items"))
            .cloned()
            .unwrap_or_else(|| serde_json::Value::Array(Vec::new()));
        serde_json::from_value(arr)
            .map_err(|e| TfError::Network(format!("歌单信封解析失败: {}", e)))
    }

    fn list_favorites(&self) -> TfResult<Vec<String>> {
        let mut out = Vec::new();
        let mut offset = 0u64;
        loop {
            let raw: serde_json::Value =
                self.get_json(&format!("/api/client/v1/favorites?from={offset}&limit=200"))?;
            let items = raw["entries"]
                .as_array()
                .or_else(|| raw["tracks"].as_array())
                .or_else(|| raw["ids"].as_array())
                .or_else(|| raw.as_array())
                .ok_or_else(|| TfError::Network("服务器未返回收藏列表".into()))?;
            for item in items {
                let id = item
                    .pointer("/track/id")
                    .or_else(|| item.get("key"))
                    .or_else(|| item.get("online"))
                    .or_else(|| item.get("id"))
                    .unwrap_or(item);
                if let Some(text) = id.as_str().filter(|text| !text.is_empty()) {
                    out.push(text.to_owned());
                } else if let Some(number) = id.as_i64().filter(|number| *number > 0) {
                    out.push(number.to_string());
                }
            }
            offset += items.len() as u64;
            if offset >= raw["total"].as_u64().unwrap_or(offset) {
                return Ok(out);
            }
            if items.is_empty() {
                return Err(TfError::Network("收藏分页提前结束".into()));
            }
        }
    }

    fn toggle_favorite(&self, track_id: &str) -> TfResult<bool> {
        let currently_fav = self.list_favorites()?.iter().any(|id| id == track_id);
        self.set_favorite(track_id, !currently_fav)
    }

    fn list_charts(&self) -> TfResult<Vec<Chart>> {
        let raw: serde_json::Value = self.get_json("/api/client/v1/charts")?;
        if raw.is_array() {
            return serde_json::from_value(raw)
                .map_err(|e| TfError::Network(format!("榜单列表解析失败: {}", e)));
        }
        let mut out = Vec::new();
        if let Some(platforms) = raw.get("platforms").and_then(|v| v.as_array()) {
            for p in platforms {
                let p_key = p.get("key").and_then(|v| v.as_str()).unwrap_or_default();
                let p_name = p.get("name").and_then(|v| v.as_str()).unwrap_or(p_key);
                if let Some(charts) = p.get("charts").and_then(|v| v.as_array()) {
                    for c in charts {
                        let key = c
                            .get("key")
                            .or_else(|| c.get("id"))
                            .and_then(|v| v.as_str())
                            .unwrap_or_default();
                        let name = c.get("name").and_then(|v| v.as_str()).unwrap_or(key);
                        out.push(Chart {
                            id: format!("chart:{}:{}", p_key, key),
                            platform: p_name.to_string(),
                            name: name.to_string(),
                            subtitle: c
                                .get("subtitle")
                                .and_then(|v| v.as_str())
                                .unwrap_or_default()
                                .to_string(),
                            updated_label: c
                                .get("updated")
                                .and_then(|v| v.as_str())
                                .unwrap_or_default()
                                .to_string(),
                            tracks: Vec::new(),
                        });
                    }
                }
            }
        }
        Ok(out)
    }

    fn search_online(&self, query: &str, page: u32) -> TfResult<OnlineSearchResult> {
        let raw: serde_json::Value = self.get_json(&format!(
            "/api/client/v1/search?q={}&scope=online&page={}",
            url_encode(query),
            page
        ))?;
        let mut tracks: Vec<Track> = raw
            .get("online")
            .or_else(|| raw.get("tracks"))
            .cloned()
            .and_then(|v| serde_json::from_value(v).ok())
            .unwrap_or_default();
        if tracks.is_empty() {
            if let Ok(parsed) = serde_json::from_value::<OnlineSearchResult>(raw.clone()) {
                tracks = parsed.tracks;
            }
        }
        Ok(OnlineSearchResult {
            query: query.to_string(),
            page,
            source_summary: raw
                .get("source_summary")
                .and_then(|v| serde_json::from_value(v.clone()).ok())
                .unwrap_or_default(),
            tracks,
        })
    }

    fn get_lyrics(&self, track_id: &str) -> TfResult<LyricDocument> {
        let path = if track_id.parse::<i64>().is_ok() {
            format!("/api/client/v1/tracks/{}/lyrics", track_id)
        } else {
            format!("/api/client/v1/lyrics?online={}", url_encode(track_id))
        };
        let raw: serde_json::Value = self.get_json(&path)?;

        // Go 服务端返回 {"lyrics":"[00:01.00]...","offset_ms":0,"from":"..."}
        if let Some(lrc_text) = raw.get("lyrics").and_then(|v| v.as_str()) {
            let trans = raw.get("translation").and_then(|v| v.as_str());
            let mut doc = crate::lyrics::parse_lrc(track_id, lrc_text, trans);
            if let Some(off) = raw.get("offset_ms").and_then(|v| v.as_i64()) {
                doc.offset_ms = off;
            }
            return Ok(doc);
        }

        let mut doc: LyricDocument = serde_json::from_value(raw)
            .map_err(|e| TfError::Network(format!("歌词解析失败: {}", e)))?;
        if doc.track_id.is_empty() {
            doc.track_id = track_id.to_string();
        }
        Ok(doc)
    }

    fn set_lyric_offset(&self, track_id: &str, offset_ms: i64) -> TfResult<i64> {
        #[derive(Deserialize)]
        struct OffsetResp {
            offset_ms: i64,
        }
        let resp: OffsetResp = self.put_json(
            &format!("/api/client/v1/tracks/{}/lyrics/offset", track_id),
            &serde_json::json!({ "offset_ms": offset_ms }),
            true,
        )?;
        Ok(resp.offset_ms)
    }

    fn get_comments(&self, track_id: &str, page: u32, page_size: u32) -> TfResult<CommentPage> {
        let offset = page.saturating_sub(1).saturating_mul(page_size);
        let path = if let Some((title, artist)) = track_id.split_once('|') {
            format!(
                "/api/client/v1/comments?title={}&artist={}&tab=hot&offset={}",
                url_encode(title),
                url_encode(artist),
                offset
            )
        } else {
            format!(
                "/api/client/v1/comments?title={}&artist=&tab=hot&offset={}",
                url_encode(track_id),
                offset
            )
        };
        let raw: serde_json::Value = self.get_json(&path)?;
        let mut parsed: CommentPage = serde_json::from_value(raw.clone())
            .map_err(|e| TfError::Network(format!("评论解析失败: {}", e)))?;
        if parsed.track_id.is_empty() {
            parsed.track_id = track_id.to_string();
        }
        if !parsed.has_more {
            if let Some(next_off) = raw.get("next").and_then(|v| v.as_u64()) {
                parsed.has_more = next_off > offset as u64;
            }
        }
        Ok(parsed)
    }

    fn list_output_targets(&self) -> TfResult<Vec<OutputTarget>> {
        use crate::models::OutputTargetKind;
        #[derive(Deserialize)]
        struct WireOutputItem {
            id: String,
            #[serde(default)]
            name: String,
            #[serde(rename = "type", default)]
            target_type: String,
            #[serde(default)]
            kind: Option<String>,
            #[serde(alias = "is_online", default)]
            online: bool,
            #[serde(alias = "volume_percent", default)]
            volume: u8,
            #[serde(default)]
            room: Option<String>,
        }
        #[derive(Deserialize)]
        struct OutputsEnvelope {
            #[serde(default)]
            speakers: Vec<WireOutputItem>,
            #[serde(default)]
            tvs: Vec<WireOutputItem>,
        }
        let env: OutputsEnvelope = self.get_json("/api/client/v1/outputs")?;
        let mut all = Vec::with_capacity(env.speakers.len() + env.tvs.len());
        for item in env.speakers.into_iter().chain(env.tvs.into_iter()) {
            let kind = if item
                .kind
                .as_deref()
                .map(|k| k.eq_ignore_ascii_case("dlna") || k.eq_ignore_ascii_case("chromecast"))
                .unwrap_or(false)
            {
                OutputTargetKind::Cast
            } else if item.target_type.eq_ignore_ascii_case("tv")
                || item
                    .kind
                    .as_deref()
                    .map(|k| k.eq_ignore_ascii_case("tv"))
                    .unwrap_or(false)
            {
                OutputTargetKind::Tv
            } else if item.target_type.eq_ignore_ascii_case("local") {
                OutputTargetKind::Local
            } else {
                OutputTargetKind::Speaker
            };
            all.push(OutputTarget {
                id: item.id,
                name: item.name,
                kind,
                room: item.room,
                is_online: item.online,
                supports_handoff: true,
                volume_percent: item.volume,
            });
        }
        Ok(all)
    }

    fn save_playlist_progress(&self, progress: PlaylistProgress) -> TfResult<()> {
        let payload = crate::client_policy::playlist_progress(
            &progress.track_id,
            progress.position_ms,
            progress.session_ms.unwrap_or(progress.updated_at_ms),
            progress.updated_at_ms,
            progress.finished,
        )?;
        let _: serde_json::Value = self.put_json(
            &format!(
                "/api/client/v1/playlists/{}/progress",
                url_encode(&progress.playlist_id)
            ),
            &payload,
            true,
        )?;
        Ok(())
    }
}

fn map_ureq_result(res: Result<ureq::Response, ureq::Error>) -> TfResult<ureq::Response> {
    match res {
        Ok(r) => Ok(r),
        Err(ureq::Error::Status(status, resp)) => {
            let msg = resp.into_string().unwrap_or_default();
            if status == 401 {
                Err(TfError::Auth(format!("HTTP {}: {}", status, msg)))
            } else if status == 403 {
                let (code, human) = parse_permission_error(&msg);
                Err(TfError::PermissionDenied {
                    code,
                    message: human,
                })
            } else {
                Err(TfError::HttpStatus {
                    status,
                    message: msg,
                })
            }
        }
        Err(ureq::Error::Transport(t)) => Err(TfError::Network(t.to_string())),
    }
}

fn parse_permission_error(raw: &str) -> (String, String) {
    if let Ok(v) = serde_json::from_str::<serde_json::Value>(raw) {
        let code = v
            .get("error")
            .and_then(|x| x.as_str())
            .unwrap_or("forbidden")
            .to_string();
        let message = v
            .get("message")
            .and_then(|x| x.as_str())
            .filter(|s| !s.trim().is_empty())
            .unwrap_or("没有权限执行此操作")
            .to_string();
        return (code, message);
    }
    let fallback = if raw.trim().is_empty() {
        "没有权限执行此操作".to_string()
    } else {
        raw.trim().to_string()
    };
    ("forbidden".to_string(), fallback)
}

fn parse_total_from_content_range(header: Option<&str>) -> Option<u64> {
    let h = header?;
    let (_, total_str) = h.split_once('/')?;
    total_str.trim().parse::<u64>().ok()
}

fn url_encode(input: &str) -> String {
    let mut out = String::with_capacity(input.len() * 2);
    for b in input.as_bytes() {
        match b {
            b'A'..=b'Z' | b'a'..=b'z' | b'0'..=b'9' | b'-' | b'_' | b'.' | b'~' => {
                out.push(*b as char);
            }
            _ => {
                out.push_str(&format!("%{:02X}", b));
            }
        }
    }
    out
}

#[cfg(test)]
mod tests {
    use std::io::{BufRead, BufReader, Write};
    use std::net::TcpListener;
    use std::thread;

    use super::*;

    fn spawn_mock_server() -> (String, thread::JoinHandle<()>) {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let addr = listener.local_addr().unwrap();
        let handle = thread::spawn(move || {
            for stream in listener.incoming().take(5) {
                let mut stream = stream.unwrap();
                let mut reader = BufReader::new(stream.try_clone().unwrap());
                let mut req_line = String::new();
                reader.read_line(&mut req_line).unwrap();
                let mut content_len = 0usize;
                loop {
                    let mut line = String::new();
                    reader.read_line(&mut line).unwrap();
                    if line == "\r\n" || line.is_empty() {
                        break;
                    }
                    if let Some((k, v)) = line.split_once(':') {
                        if k.eq_ignore_ascii_case("content-length") {
                            content_len = v.trim().parse().unwrap_or(0);
                        }
                    }
                }
                if content_len > 0 {
                    let mut body = vec![0u8; content_len];
                    let _ = reader.read_exact(&mut body);
                }

                let (status, extra_headers, body) = if req_line
                    .starts_with("GET /api/client/v1/ping")
                {
                    (
                        "200 OK",
                        "Content-Type: application/json\r\n",
                        r#"{"server_id":"mock-srv-1","version":"2.4.0","protocol_version":1,"name":"MockNAS"}"#.as_bytes().to_vec(),
                    )
                } else if req_line.starts_with("POST /api/client/v1/auth") {
                    (
                        "200 OK",
                        "Content-Type: application/json\r\n",
                        r#"{"token":"tok-abc-123","device_id":"dev-1","server_id":"mock-srv-1"}"#
                            .as_bytes()
                            .to_vec(),
                    )
                } else if req_line.starts_with("POST /api/client/v1/pair/qr") {
                    (
                        "200 OK",
                        "Content-Type: application/json\r\n",
                        r#"{"status":"paired","pair_code":"482910","token":"tok-qr-999","server_id":"mock-srv-1"}"#.as_bytes().to_vec(),
                    )
                } else if req_line.starts_with("GET /api/client/v1/download/online%3Atrk-1")
                    || req_line.starts_with("GET /api/client/v1/download/trk-1")
                {
                    (
                        "206 Partial Content",
                        "Content-Type: application/octet-stream\r\nETag: \"v1-audio\"\r\nContent-Range: bytes 0-3/8\r\n",
                        b"FLAC".to_vec(),
                    )
                } else if req_line.starts_with("POST /api/client/v1/logout") {
                    (
                        "200 OK",
                        "Content-Type: application/json\r\n",
                        r#"{"ok":true}"#.as_bytes().to_vec(),
                    )
                } else {
                    (
                        "404 Not Found",
                        "Content-Type: text/plain\r\n",
                        b"not found".to_vec(),
                    )
                };

                let header = format!(
                    "HTTP/1.1 {}\r\n{}Content-Length: {}\r\nConnection: close\r\n\r\n",
                    status,
                    extra_headers,
                    body.len()
                );
                stream.write_all(header.as_bytes()).unwrap();
                stream.write_all(&body).unwrap();
            }
        });
        (format!("http://{}", addr), handle)
    }

    #[test]
    fn client_route_auth_range_and_logout_against_local_mock() {
        let (base_url, handle) = spawn_mock_server();
        let profile = ServerProfile::new("local", "本地假服务", Some(base_url), None, "dev-1");
        let client = TrackFerryClient::new(profile);

        let decision = client.refresh_route(NetworkTransport::Wifi).unwrap();
        assert_eq!(decision.route, NetworkRoute::Lan);
        assert_eq!(decision.quality, AudioQuality::Original);

        let auth = client.login_with_password("demo-pass").unwrap();
        assert_eq!(auth.token, "tok-abc-123");

        let pair = client.redeem_qr_pair("ticket-xyz").unwrap();
        assert_eq!(pair.token.as_deref(), Some("tok-qr-999"));

        let chunk = client
            .fetch_audio_range("trk-1", AudioQuality::Original, true, 0, Some(3), None)
            .unwrap();
        assert_eq!(chunk.status, 206);
        assert_eq!(chunk.bytes, b"FLAC");
        assert_eq!(chunk.total_bytes, Some(8));
        assert_eq!(chunk.etag.as_deref(), Some("\"v1-audio\""));

        client.logout().unwrap();
        assert!(client.profile_snapshot().unwrap().token.is_none());

        handle.join().unwrap();
    }

    #[test]
    fn client_deserializes_go_wire_envelopes_and_paginates_library() {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let addr = listener.local_addr().unwrap();
        let handle = thread::spawn(move || {
            for stream in listener.incoming().take(11) {
                let mut stream = stream.unwrap();
                let mut reader = BufReader::new(stream.try_clone().unwrap());
                let mut req_line = String::new();
                reader.read_line(&mut req_line).unwrap();
                let mut content_len = 0usize;
                loop {
                    let mut line = String::new();
                    reader.read_line(&mut line).unwrap();
                    if line == "\r\n" || line.is_empty() {
                        break;
                    }
                    if let Some((k, v)) = line.split_once(':') {
                        if k.eq_ignore_ascii_case("content-length") {
                            content_len = v.trim().parse().unwrap_or(0);
                        }
                    }
                }
                let mut req_body = vec![0u8; content_len];
                if content_len > 0 {
                    let _ = reader.read_exact(&mut req_body);
                }
                let body_str = String::from_utf8_lossy(&req_body);

                let resp_body = if req_line.starts_with("POST /api/client/v1/auth") {
                    assert!(body_str.contains("\"platform\":\"desktop\""));
                    r#"{"token":"tok-go-1","device":{"id":"dev-go-9","name":"WinPC"},"server_id":"srv-go"}"#
                } else if req_line.starts_with("POST /api/client/v1/pair/qr") {
                    assert!(body_str.contains("\"qr_token\":\"qr-123\""));
                    r#"{"status":"approved","token":"tok-qr-2","server_id":"srv-go"}"#
                } else if req_line.contains("/api/client/v1/library/sync?since=0&limit=500") {
                    r#"{"version":5,"full_sync":true,"has_more":true,"next_cursor":101,"tracks":[{"id":101,"title":"夜渡潮声","artist":"林渡舟","album":"潮汐手记","duration":248000,"format":"FLAC"}],"deleted_track_ids":[9],"albums":[{"id":"alb-1","name":"潮汐手记","artist":"林渡舟","tracks":1}],"artists":[{"id":"art-1","name":"林渡舟","albums":1,"tracks":1}],"playlists":[]}"#
                } else if req_line
                    .contains("/api/client/v1/library/sync?since=0&cursor=101&limit=500")
                {
                    r#"{"version":5,"full_sync":true,"has_more":false,"next_cursor":0,"tracks":[{"id":102,"title":"琥珀色胶片","artist":"苏晚晴","album":"旧城慢递","duration":214000,"format":"FLAC"}],"deleted_track_ids":[],"albums":[],"artists":[],"playlists":[]}"#
                } else if req_line.starts_with("GET /api/client/v1/playlists") {
                    r#"{"playlists":[{"guid":"pl-1","name":"深夜编码"}]}"#
                } else if req_line.starts_with("GET /api/client/v1/favorites?from=0&") {
                    r#"{"total":4,"tracks":[{"id":101}],"entries":[{"track":{"id":101}},{"key":"demo:3"},{"state":"missing"}]}"#
                } else if req_line.starts_with("GET /api/client/v1/favorites?from=3&") {
                    r#"{"total":4,"tracks":[{"id":102}]}"#
                } else if req_line.starts_with("GET /api/client/v1/outputs") {
                    r#"{"speakers":[{"id":"sp-1","type":"speaker","kind":"L09A","name":"客厅音箱","online":true,"volume":45}],"tvs":[{"id":"tv-1","type":"tv","kind":"dlna","name":"客厅电视","online":true,"volume":60}]}"#
                } else if req_line.starts_with("GET /api/client/v1/comments") {
                    r#"{"items":[{"id":9001,"user":"松间明月","text":"很好听","likes":142,"at":1700000000}],"total":20,"next":10}"#
                } else if req_line.starts_with("GET /api/client/v1/tracks/101/lyrics") {
                    r#"{"lyrics":"[00:01.00]潮水推着木船靠近渡口\n[00:05.50]灯塔在雾里眨了一下眼","offset_ms":150,"from":"embedded"}"#
                } else if req_line.starts_with("GET /api/client/v1/stream/online%3Anetease%3A9988")
                {
                    r#"OK"#
                } else {
                    "{}"
                };

                let header = format!(
                    "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
                    resp_body.len()
                );
                stream.write_all(header.as_bytes()).unwrap();
                stream.write_all(resp_body.as_bytes()).unwrap();
            }
        });

        let mut profile = ServerProfile::new(
            "go",
            "GoMock",
            Some(format!("http://{}", addr)),
            None,
            "dev-local",
        );
        profile.device_kind = DeviceKind::Desktop;
        let client = TrackFerryClient::new(profile);

        let auth = client.login_with_password("secret").unwrap();
        assert_eq!(auth.device_id, "dev-go-9");
        let qr = client.redeem_qr_pair("qr-123").unwrap();
        assert_eq!(qr.token.as_deref(), Some("tok-qr-2"));

        let tracks = client.list_tracks().unwrap();
        assert_eq!(tracks.len(), 2);
        assert_eq!(tracks[0].id, "101");
        assert_eq!(tracks[1].id, "102");

        let playlists = client.list_playlists().unwrap();
        assert_eq!(playlists[0].id, "pl-1");
        let favs = client.list_favorites().unwrap();
        assert_eq!(favs, ["101", "demo:3", "102"]);

        let outputs = client.list_output_targets().unwrap();
        assert_eq!(outputs.len(), 2);
        assert_eq!(outputs[0].volume_percent, 45);
        assert_eq!(outputs[1].kind, crate::models::OutputTargetKind::Cast);

        let comments = client.get_comments("夜渡潮声|林渡舟", 1, 10).unwrap();
        assert_eq!(comments.items.len(), 1);
        assert_eq!(comments.items[0].author, "松间明月");
        assert!(comments.has_more);

        let lyric_doc = client.get_lyrics("101").unwrap();
        assert_eq!(lyric_doc.lines.len(), 2);
        assert_eq!(lyric_doc.lines[0].text, "潮水推着木船靠近渡口");
        assert_eq!(lyric_doc.offset_ms, 150);

        let online_chunk = client
            .fetch_audio_range(
                "netease:9988",
                AudioQuality::Original,
                false,
                0,
                Some(1),
                None,
            )
            .unwrap();
        assert_eq!(online_chunk.bytes, b"OK");

        handle.join().unwrap();
    }
}

#[cfg(test)]
mod multi_user_tests {
    use super::*;
    use crate::models::{AlarmDeviceAccess, MeInfo, PingInfo, Playlist, UserRole};

    #[test]
    fn parses_ping_multi_user_and_capabilities() {
        let raw = r#"{
            "server_id": "srv-1",
            "version": "1.21.0",
            "protocol_version": 1,
            "multi_user": true,
            "capabilities": { "users": true, "library_sync": true, "handoff": true }
        }"#;
        let ping: PingInfo = serde_json::from_str(raw).unwrap();
        assert!(ping.multi_user);
        assert!(ping.capabilities.users);
        assert!(ping.capabilities.library_sync);
    }

    #[test]
    fn parses_me_info_for_admin_and_member() {
        let admin_raw = r#"{
            "user": { "id": 1, "username": "admin", "name": "管理员", "role": "admin" },
            "can": { "settings": true, "alarm_devices": "*", "manage_lists": "all" }
        }"#;
        let admin: MeInfo = serde_json::from_str(admin_raw).unwrap();
        assert_eq!(admin.user.role, UserRole::Admin);
        assert!(admin.can.settings);
        assert_eq!(admin.can.alarm_devices, AlarmDeviceAccess::All);
        assert!(admin.can.alarm_devices.can_manage("any-dev"));

        let member_raw = r#"{
            "user": { "id": 2, "username": "mama", "name": "妈妈", "role": "member" },
            "can": { "settings": false, "alarm_devices": ["d2"], "manage_lists": "some" }
        }"#;
        let member: MeInfo = serde_json::from_str(member_raw).unwrap();
        assert_eq!(member.user.role, UserRole::Member);
        assert!(!member.can.settings);
        assert!(member.can.alarm_devices.can_manage("d2"));
        assert!(!member.can.alarm_devices.can_manage("d1"));
    }

    #[test]
    fn parses_playlist_managers_and_403_permission_error() {
        let raw = r#"{
            "guid": "12",
            "name": "跑步歌单",
            "trackCount": 5,
            "can_manage": false,
            "managers": [{"id": 2, "name": "妈妈"}]
        }"#;
        let pl: Playlist = serde_json::from_str(raw).unwrap();
        assert!(!pl.can_manage);
        assert_eq!(pl.managers.len(), 1);
        assert_eq!(pl.managers[0].name, "妈妈");

        let (code, msg) = parse_permission_error(
            r#"{"error":"list_locked","message":"这个歌单由妈妈管理，你不能删里面的歌"}"#,
        );
        assert_eq!(code, "list_locked");
        assert!(msg.contains("妈妈"));
    }
}
