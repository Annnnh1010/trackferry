//! `tf-core` 粗粒度 C-ABI 导出层（供 Windows C# P/Invoke 与 Android JNI 复用）。
//!
//! 严格遵循 §3.2 边界约定：所有跨语言调用均为粗粒度命令 + JSON 状态快照，
//! 所有返回字符串均需通过 `tf_core_free_string` 释放。

use std::ffi::{CStr, CString};
use std::os::raw::c_char;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};

use serde::{Deserialize, Serialize};

use crate::cache::{AudioCachePool, CacheConfig};
use crate::client::TrackFerryClient;
use crate::library::LibraryStore;
use crate::library_mirror::LibraryMirror;
use crate::library_queue::LibraryQueue;
use crate::lyrics::locate_lyric_position;
use crate::models::{
    AudioQuality, NetworkRoute, NetworkTransport, OutputTarget, OutputTargetKind, PlaybackState,
    RepeatMode, SandboxFaultConfig, ServerProfile, TransportState,
};
use crate::queue::PlayQueue;
use crate::repository::MusicRepository;
use crate::sandbox::SandboxRepository;

/// 统一的 C-ABI JSON 响应包裹格式。
#[derive(Serialize)]
struct FfiEnvelope<T: Serialize> {
    ok: bool,
    #[serde(skip_serializing_if = "Option::is_none")]
    data: Option<T>,
    #[serde(skip_serializing_if = "Option::is_none")]
    error: Option<String>,
}

/// 跨端队列命令枚举。
#[derive(Debug, Deserialize)]
#[serde(tag = "action", rename_all = "snake_case")]
enum QueueCommand {
    SetQueue {
        track_ids: Vec<String>,
        start_index: Option<usize>,
        playlist_id: Option<String>,
    },
    PlayNext {
        track_id: String,
    },
    Enqueue {
        track_id: String,
    },
    AdvanceNext {
        user_triggered: bool,
    },
    StepPrevious,
    SetShuffle {
        enabled: bool,
    },
    SetRepeat {
        mode: RepeatMode,
    },
    MoveItem {
        from: usize,
        to: usize,
    },
    RemoveItem {
        index: usize,
    },
}

/// 不透明核心句柄，封装曲库镜像、缓存池、队列、免登录沙盒与真实客户端。
pub struct TfCoreHandle {
    sandbox: Arc<SandboxRepository>,
    remote: Mutex<Option<Arc<TrackFerryClient>>>,
    use_sandbox: Mutex<bool>,
    library: Mutex<LibraryStore>,
    cache: Mutex<AudioCachePool>,
    queue: Mutex<PlayQueue>,
    playback: Mutex<PlaybackState>,
}

impl TfCoreHandle {
    fn active_repo(&self) -> Arc<dyn MusicRepository> {
        let is_sb = *self.use_sandbox.lock().unwrap();
        if !is_sb {
            if let Some(client) = self.remote.lock().unwrap().as_ref() {
                return client.clone();
            }
        }
        self.sandbox.clone()
    }
}

/// 创建 `tf-core` 运行时实例（传入持久化数据目录，空指针或空串则落盘到系统临时目录）。
#[no_mangle]
pub extern "C" fn tf_core_create(data_dir: *const c_char) -> *mut TfCoreHandle {
    let dir = unsafe { cstr_to_option(data_dir) }
        .filter(|s| !s.trim().is_empty())
        .map(PathBuf::from)
        .unwrap_or_else(|| std::env::temp_dir().join("trackferry_core_data"));

    let _ = std::fs::create_dir_all(&dir);
    let library = LibraryStore::open(dir.join("library.sqlite3"))
        .or_else(|_| LibraryStore::open_in_memory())
        .expect("初始化本地曲库失败");
    let cache = AudioCachePool::open(CacheConfig {
        root_dir: dir.join("audio_cache"),
        max_bytes: 512 * 1024 * 1024,
        wifi_only_lossless: true,
    })
    .expect("初始化音频缓存池失败");

    let sandbox = Arc::new(SandboxRepository::new());
    let default_target = OutputTarget {
        id: "out-local".to_string(),
        name: "本机高解析输出".to_string(),
        kind: OutputTargetKind::Local,
        room: None,
        is_online: true,
        supports_handoff: true,
        volume_percent: 80,
    };

    let playback = PlaybackState {
        transport: TransportState::Stopped,
        current_track_id: None,
        position_ms: 0,
        duration_ms: 0,
        volume: 0.8,
        muted: false,
        active_target: default_target,
        active_route: NetworkRoute::Lan,
        active_quality: AudioQuality::Original,
        pending_seek_ms: None,
        updated_at_ms: 0,
    };

    Box::into_raw(Box::new(TfCoreHandle {
        sandbox,
        remote: Mutex::new(None),
        use_sandbox: Mutex::new(true),
        library: Mutex::new(library),
        cache: Mutex::new(cache),
        queue: Mutex::new(PlayQueue::new()),
        playback: Mutex::new(playback),
    }))
}

/// 销毁 `tf-core` 实例并释放资源。
#[no_mangle]
pub unsafe extern "C" fn tf_core_destroy(handle: *mut TfCoreHandle) {
    if !handle.is_null() {
        drop(Box::from_raw(handle));
    }
}

/// 释放由 `tf_core_*` 返回的 UTF-8 C 字符串。
#[no_mangle]
pub unsafe extern "C" fn tf_core_free_string(ptr: *mut c_char) {
    if !ptr.is_null() {
        drop(CString::from_raw(ptr));
    }
}

#[no_mangle]
pub unsafe extern "C" fn tf_verify_release(
    version: *const c_char,
    platform: *const c_char,
    sha256: *const c_char,
    signature: *const c_char,
) -> i32 {
    let (Some(version), Some(platform), Some(sha256), Some(signature)) = (
        cstr_to_option(version),
        cstr_to_option(platform),
        cstr_to_option(sha256),
        cstr_to_option(signature),
    ) else {
        return 0;
    };
    i32::from(crate::release::verify_release(
        &version, &platform, &sha256, &signature,
    ))
}

#[no_mangle]
pub unsafe extern "C" fn tf_sha256_file(path: *const c_char) -> *mut c_char {
    let Some(path) = cstr_to_option(path) else {
        return err_json("缺少安装包路径");
    };
    match crate::release::sha256_file(Path::new(&path)) {
        Ok(hash) => ok_json(hash),
        Err(error) => err_json(&error.to_string()),
    }
}

#[no_mangle]
pub extern "C" fn tf_queue_rule(
    action: i32,
    count: i32,
    current: i32,
    mode: i32,
    argument: i32,
    flags: i32,
    seed: u64,
) -> i32 {
    crate::queue::playback_rule(action, count, current, mode, argument, flags, seed)
}

#[no_mangle]
pub extern "C" fn tf_client_queue_open() -> *mut std::ffi::c_void {
    Box::into_raw(Box::new(Mutex::new(crate::queue::ClientQueue::default()))).cast()
}

#[no_mangle]
pub unsafe extern "C" fn tf_client_queue_close(handle: *mut std::ffi::c_void) {
    if !handle.is_null() {
        drop(Box::from_raw(
            handle.cast::<Mutex<crate::queue::ClientQueue>>(),
        ));
    }
}

#[no_mangle]
pub unsafe extern "C" fn tf_client_queue_call(
    handle: *mut std::ffi::c_void,
    command: *const c_char,
) -> *mut c_char {
    let Some(queue) = handle.cast::<Mutex<crate::queue::ClientQueue>>().as_ref() else {
        return err_json("无效的播放队列");
    };
    let Some(command) = cstr_to_option(command) else {
        return err_json("缺少队列操作");
    };
    match crate::queue::call_client_queue(queue, &command) {
        Ok(result) => ok_json(result),
        Err(error) => err_json(&error.to_string()),
    }
}

#[no_mangle]
pub unsafe extern "C" fn tf_lyrics_parse(command: *const c_char) -> *mut c_char {
    let Some(command) = cstr_to_option(command) else {
        return err_json("缺少歌词内容");
    };
    match serde_json::from_str(&command) {
        Ok(request) => ok_json(crate::lyrics::parse_client_lyrics(request)),
        Err(error) => err_json(&error.to_string()),
    }
}

#[no_mangle]
pub unsafe extern "C" fn tf_client_policy(command: *const c_char) -> *mut c_char {
    let Some(command) = cstr_to_option(command) else {
        return err_json("缺少规则输入");
    };
    match crate::client_policy::call(&command) {
        Ok(result) => ok_json(result),
        Err(error) => err_json(&error.to_string()),
    }
}

#[no_mangle]
pub unsafe extern "C" fn tf_library_queue_open(path: *const c_char) -> *mut std::ffi::c_void {
    let Some(path) = cstr_to_option(path) else {
        return std::ptr::null_mut();
    };
    match LibraryQueue::open(Path::new(&path)) {
        Ok(queue) => Box::into_raw(Box::new(Mutex::new(queue))).cast(),
        Err(_) => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub unsafe extern "C" fn tf_library_queue_restore(
    path: *const c_char,
    saved: *const c_char,
) -> *mut std::ffi::c_void {
    let (Some(path), Some(saved)) = (cstr_to_option(path), cstr_to_option(saved)) else {
        return std::ptr::null_mut();
    };
    match LibraryQueue::open_with_order(Path::new(&path), Some(Path::new(&saved))) {
        Ok(queue) => Box::into_raw(Box::new(Mutex::new(queue))).cast(),
        Err(_) => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub unsafe extern "C" fn tf_library_queue_close(handle: *mut std::ffi::c_void) {
    if !handle.is_null() {
        drop(Box::from_raw(handle.cast::<Mutex<LibraryQueue>>()));
    }
}

#[no_mangle]
pub unsafe extern "C" fn tf_library_queue_call(
    handle: *mut std::ffi::c_void,
    command: *const c_char,
) -> *mut c_char {
    let Some(queue) = handle.cast::<Mutex<LibraryQueue>>().as_ref() else {
        return err_json("无效的曲库队列");
    };
    let Some(command) = cstr_to_option(command) else {
        return err_json("缺少队列操作");
    };
    let Ok(mut queue) = queue.lock() else {
        return err_json("队列锁异常");
    };
    match queue.call(&command) {
        Ok(result) => ok_json(result),
        Err(error) => err_json(&error.to_string()),
    }
}

#[no_mangle]
pub unsafe extern "C" fn tf_library_open(path: *const c_char) -> *mut std::ffi::c_void {
    let Some(path) = cstr_to_option(path) else {
        return std::ptr::null_mut();
    };
    match LibraryMirror::open(Path::new(&path)) {
        Ok(mirror) => Box::into_raw(Box::new(mirror)).cast(),
        Err(_) => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub unsafe extern "C" fn tf_library_close(handle: *mut std::ffi::c_void) {
    if !handle.is_null() {
        drop(Box::from_raw(handle.cast::<LibraryMirror>()));
    }
}

#[no_mangle]
pub unsafe extern "C" fn tf_library_call(
    handle: *mut std::ffi::c_void,
    command: *const c_char,
) -> *mut c_char {
    let Some(mirror) = handle.cast::<LibraryMirror>().as_ref() else {
        return err_json("无效的 SQLite 曲库句柄");
    };
    let Some(command) = cstr_to_option(command) else {
        return err_json("缺少 SQLite 曲库命令");
    };
    match mirror.call(&command) {
        Ok(data) => ok_json(data),
        Err(error) => err_json(&error.to_string()),
    }
}

/// 一键进入免登录演示 / 测试模式，并将完整虚构曲库同步进本地 SQLite 镜像。
#[no_mangle]
pub unsafe extern "C" fn tf_core_enter_sandbox(handle: *mut TfCoreHandle) -> *mut c_char {
    let Some(core) = handle.as_ref() else {
        return err_json("无效的 TfCoreHandle 指针");
    };
    *core.use_sandbox.lock().unwrap() = true;
    match core.sandbox.sync_library(0) {
        Ok(delta) => {
            if let Err(e) = core.library.lock().unwrap().apply_sync_delta(&delta) {
                return err_json(&e.to_string());
            }
            let track_ids: Vec<String> = delta.upsert_tracks.iter().map(|t| t.id.clone()).collect();
            core.queue.lock().unwrap().set_queue(
                track_ids,
                Some(0),
                Some("pl-midnight".to_string()),
            );
            ok_json(serde_json::json!({
                "mode": "sandbox",
                "tracks": delta.upsert_tracks.len(),
                "albums": delta.upsert_albums.len(),
                "playlists": delta.upsert_playlists.len(),
            }))
        }
        Err(e) => err_json(&e.to_string()),
    }
}

/// 配置免登录测试模式的边缘故障注入参数（传入 `SandboxFaultConfig` JSON）。
#[no_mangle]
pub unsafe extern "C" fn tf_core_configure_sandbox_faults(
    handle: *mut TfCoreHandle,
    fault_json: *const c_char,
) -> *mut c_char {
    let Some(core) = handle.as_ref() else {
        return err_json("无效的 TfCoreHandle 指针");
    };
    let Some(raw) = cstr_to_option(fault_json) else {
        return err_json("fault_json 不能为空");
    };
    match serde_json::from_str::<SandboxFaultConfig>(&raw) {
        Ok(cfg) => {
            core.sandbox.set_fault_config(cfg.clone());
            ok_json(cfg)
        }
        Err(e) => err_json(&format!("故障配置 JSON 解析失败: {}", e)),
    }
}

/// 配置真实服务器档案并切出免登录沙盒。
#[no_mangle]
pub unsafe extern "C" fn tf_core_configure_server(
    handle: *mut TfCoreHandle,
    profile_json: *const c_char,
) -> *mut c_char {
    let Some(core) = handle.as_ref() else {
        return err_json("无效的 TfCoreHandle 指针");
    };
    let Some(raw) = cstr_to_option(profile_json) else {
        return err_json("profile_json 不能为空");
    };
    match serde_json::from_str::<ServerProfile>(&raw) {
        Ok(profile) => {
            let client = Arc::new(TrackFerryClient::new(profile.clone()));
            *core.remote.lock().unwrap() = Some(client);
            *core.use_sandbox.lock().unwrap() = false;
            ok_json(profile)
        }
        Err(e) => err_json(&format!("服务器配置 JSON 解析失败: {}", e)),
    }
}

/// 通知网络接入类型变化（`wifi` / `ethernet` / `cellular` / `none`）并触发自动选路。
#[no_mangle]
pub unsafe extern "C" fn tf_core_refresh_route(
    handle: *mut TfCoreHandle,
    transport: *const c_char,
) -> *mut c_char {
    let Some(core) = handle.as_ref() else {
        return err_json("无效的 TfCoreHandle 指针");
    };
    let transport_str = cstr_to_option(transport).unwrap_or_else(|| "wifi".to_string());
    let net_transport = match transport_str.to_ascii_lowercase().as_str() {
        "ethernet" => NetworkTransport::Ethernet,
        "cellular" => NetworkTransport::Cellular,
        "none" | "offline" => NetworkTransport::None,
        _ => NetworkTransport::Wifi,
    };

    if *core.use_sandbox.lock().unwrap() {
        let route = match net_transport {
            NetworkTransport::None => NetworkRoute::Offline,
            NetworkTransport::Cellular => NetworkRoute::Wan,
            _ => core.sandbox.active_route(),
        };
        let quality = core.sandbox.active_quality();
        let mut pb = core.playback.lock().unwrap();
        pb.active_route = route;
        pb.active_quality = quality;
        return ok_json(serde_json::json!({
            "route": route,
            "quality": quality,
            "mode": "sandbox"
        }));
    }

    let remote_opt = core.remote.lock().unwrap().clone();
    let Some(client) = remote_opt else {
        return err_json("尚未配置远程服务器");
    };
    match client.refresh_route(net_transport) {
        Ok(decision) => {
            let mut pb = core.playback.lock().unwrap();
            pb.active_route = decision.route;
            pb.active_quality = decision.quality;
            ok_json(serde_json::json!({
                "route": decision.route,
                "active_base_url": decision.active_base_url,
                "quality": decision.quality,
                "ping": decision.ping,
            }))
        }
        Err(e) => err_json(&e.to_string()),
    }
}

/// 离线全文 + 汉字拼音 + 首字母秒搜本地曲库。
#[no_mangle]
pub unsafe extern "C" fn tf_core_search_library(
    handle: *mut TfCoreHandle,
    query: *const c_char,
    limit: u32,
) -> *mut c_char {
    let Some(core) = handle.as_ref() else {
        return err_json("无效的 TfCoreHandle 指针");
    };
    let q = cstr_to_option(query).unwrap_or_default();
    let lib = core.library.lock().unwrap();
    match lib.search_tracks(&q, limit.max(1) as usize) {
        Ok(hits) => {
            let payload: Vec<_> = hits
                .into_iter()
                .map(|h| {
                    serde_json::json!({
                        "score": h.score,
                        "match_reason": h.match_reason,
                        "track": h.track,
                    })
                })
                .collect();
            ok_json(payload)
        }
        Err(e) => err_json(&e.to_string()),
    }
}

/// 执行队列操作命令并返回最新队列快照。
#[no_mangle]
pub unsafe extern "C" fn tf_core_queue_command(
    handle: *mut TfCoreHandle,
    cmd_json: *const c_char,
) -> *mut c_char {
    let Some(core) = handle.as_ref() else {
        return err_json("无效的 TfCoreHandle 指针");
    };
    let Some(raw) = cstr_to_option(cmd_json) else {
        return err_json("cmd_json 不能为空");
    };
    let cmd: QueueCommand = match serde_json::from_str(&raw) {
        Ok(c) => c,
        Err(e) => return err_json(&format!("队列命令解析失败: {}", e)),
    };

    let mut q = core.queue.lock().unwrap();
    match cmd {
        QueueCommand::SetQueue {
            track_ids,
            start_index,
            playlist_id,
        } => q.set_queue(track_ids, start_index, playlist_id),
        QueueCommand::PlayNext { track_id } => q.play_next(track_id),
        QueueCommand::Enqueue { track_id } => q.enqueue(track_id),
        QueueCommand::AdvanceNext { user_triggered } => {
            let _ = q.advance_next(user_triggered);
        }
        QueueCommand::StepPrevious => {
            let _ = q.step_previous();
        }
        QueueCommand::SetShuffle { enabled } => q.set_shuffle(enabled),
        QueueCommand::SetRepeat { mode } => q.set_repeat(mode),
        QueueCommand::MoveItem { from, to } => {
            if let Err(e) = q.move_item(from, to) {
                return err_json(&e.to_string());
            }
        }
        QueueCommand::RemoveItem { index } => {
            if let Err(e) = q.remove_item(index) {
                return err_json(&e.to_string());
            }
        }
    }
    ok_json(q.snapshot())
}

/// 获取指定曲目的歌词文档（含逐字时间片与偏移量）。
#[no_mangle]
pub unsafe extern "C" fn tf_core_get_lyrics(
    handle: *mut TfCoreHandle,
    track_id: *const c_char,
) -> *mut c_char {
    let Some(core) = handle.as_ref() else {
        return err_json("无效的 TfCoreHandle 指针");
    };
    let Some(tid) = cstr_to_option(track_id) else {
        return err_json("track_id 不能为空");
    };
    let repo = core.active_repo();
    match repo.get_lyrics(&tid) {
        Ok(doc) => ok_json(doc),
        Err(e) => err_json(&e.to_string()),
    }
}

/// 按播放毫秒位置二分查找当前高亮行与逐字进度。
#[no_mangle]
pub unsafe extern "C" fn tf_core_locate_lyric(
    handle: *mut TfCoreHandle,
    track_id: *const c_char,
    position_ms: u64,
) -> *mut c_char {
    let Some(core) = handle.as_ref() else {
        return err_json("无效的 TfCoreHandle 指针");
    };
    let Some(tid) = cstr_to_option(track_id) else {
        return err_json("track_id 不能为空");
    };
    let repo = core.active_repo();
    match repo.get_lyrics(&tid) {
        Ok(doc) => {
            let pos = locate_lyric_position(&doc, position_ms).map(|p| {
                serde_json::json!({
                    "line_index": p.line_index,
                    "word_index": p.word_index,
                    "progress": p.progress,
                })
            });
            ok_json(pos)
        }
        Err(e) => err_json(&e.to_string()),
    }
}

/// 查询指定曲目在缓存池中的命中状态与总缓存占用。
#[no_mangle]
pub unsafe extern "C" fn tf_core_cache_status(
    handle: *mut TfCoreHandle,
    track_id: *const c_char,
    quality: *const c_char,
) -> *mut c_char {
    let Some(core) = handle.as_ref() else {
        return err_json("无效的 TfCoreHandle 指针");
    };
    let Some(tid) = cstr_to_option(track_id) else {
        return err_json("track_id 不能为空");
    };
    let q_str = cstr_to_option(quality).unwrap_or_else(|| "original".to_string());
    let q = match q_str.as_str() {
        "320" => AudioQuality::Kbps320,
        "192" => AudioQuality::Kbps192,
        "128" => AudioQuality::Kbps128,
        _ => AudioQuality::Original,
    };

    let cache = core.cache.lock().unwrap();
    let total_bytes = cache.total_cached_bytes().unwrap_or(0);
    match cache.lookup(&tid, q) {
        Ok(Some(entry)) => ok_json(serde_json::json!({
            "hit": true,
            "is_complete": entry.is_complete,
            "is_explicit_pin": entry.is_explicit_pin,
            "bytes_cached": entry.bytes_cached,
            "total_bytes": entry.total_bytes,
            "total_pool_bytes": total_bytes,
        })),
        Ok(None) => ok_json(serde_json::json!({
            "hit": false,
            "total_pool_bytes": total_bytes,
        })),
        Err(e) => err_json(&e.to_string()),
    }
}

/// 全量/增量分页同步曲库与全来源歌单并落盘 SQLite（供 Windows / 桌面端调用）。
#[no_mangle]
pub unsafe extern "C" fn tf_core_sync_library_all(handle: *mut TfCoreHandle) -> *mut c_char {
    let Some(core) = handle.as_ref() else {
        return err_json("无效的 TfCoreHandle 指针");
    };
    if *core.use_sandbox.lock().unwrap() {
        let Ok(delta) = core.sandbox.sync_library(0) else {
            return err_json("沙盒同步失败");
        };
        let mut lib = core.library.lock().unwrap();
        if let Err(e) = lib.apply_sync_delta(&delta) {
            return err_json(&e.to_string());
        }
        return match lib.stats() {
            Ok(stats) => ok_json(stats),
            Err(e) => err_json(&e.to_string()),
        };
    }
    let client = core.remote.lock().unwrap().clone();
    let Some(client) = client else {
        return err_json("尚未配置远程服务器");
    };
    let mut lib = core.library.lock().unwrap();
    match client.sync_library_all(&mut lib) {
        Ok(stats) => ok_json(stats),
        Err(e) => err_json(&e.to_string()),
    }
}

/// 按专辑 ID 索引查询曲目（毫秒级）。
#[no_mangle]
pub unsafe extern "C" fn tf_core_tracks_by_album(
    handle: *mut TfCoreHandle,
    album_id: *const c_char,
) -> *mut c_char {
    let Some(core) = handle.as_ref() else {
        return err_json("无效的 TfCoreHandle 指针");
    };
    let Some(aid) = cstr_to_option(album_id) else {
        return err_json("album_id 不能为空");
    };
    let lib = core.library.lock().unwrap();
    match lib.tracks_by_album(&aid) {
        Ok(tracks) => ok_json(tracks),
        Err(e) => err_json(&e.to_string()),
    }
}

/// 按歌手名精确查询曲目（支持同源简繁折叠与合唱拆词）。
#[no_mangle]
pub unsafe extern "C" fn tf_core_tracks_by_artist(
    handle: *mut TfCoreHandle,
    artist_name: *const c_char,
) -> *mut c_char {
    let Some(core) = handle.as_ref() else {
        return err_json("无效的 TfCoreHandle 指针");
    };
    let Some(name) = cstr_to_option(artist_name) else {
        return err_json("artist_name 不能为空");
    };
    let lib = core.library.lock().unwrap();
    match lib.tracks_by_artist(&name) {
        Ok(tracks) => ok_json(tracks),
        Err(e) => err_json(&e.to_string()),
    }
}

/// 导出单一状态源完整 JSON 快照（供 UI 订阅刷新）。
#[no_mangle]
pub unsafe extern "C" fn tf_core_state_snapshot(handle: *mut TfCoreHandle) -> *mut c_char {
    let Some(core) = handle.as_ref() else {
        return err_json("无效的 TfCoreHandle 指针");
    };
    let is_sandbox = *core.use_sandbox.lock().unwrap();
    let pb = core.playback.lock().unwrap().clone();
    let queue = core.queue.lock().unwrap().snapshot();
    let lib_version = core.library.lock().unwrap().library_version().unwrap_or(0);
    let cache_bytes = core.cache.lock().unwrap().total_cached_bytes().unwrap_or(0);
    ok_json(serde_json::json!({
        "sandbox_mode": is_sandbox,
        "library_version": lib_version,
        "cache_total_bytes": cache_bytes,
        "playback": pb,
        "queue": queue,
    }))
}

unsafe fn cstr_to_option(ptr: *const c_char) -> Option<String> {
    if ptr.is_null() {
        return None;
    }
    CStr::from_ptr(ptr).to_str().ok().map(ToString::to_string)
}

fn ok_json<T: Serialize>(data: T) -> *mut c_char {
    let env = FfiEnvelope {
        ok: true,
        data: Some(data),
        error: None,
    };
    let raw = serde_json::to_string(&env).unwrap_or_else(|_| "{\"ok\":false}".to_string());
    CString::new(raw).unwrap().into_raw()
}

fn err_json(msg: &str) -> *mut c_char {
    let env: FfiEnvelope<serde_json::Value> = FfiEnvelope {
        ok: false,
        data: None,
        error: Some(msg.to_string()),
    };
    let raw = serde_json::to_string(&env).unwrap_or_else(|_| "{\"ok\":false}".to_string());
    CString::new(raw).unwrap().into_raw()
}

#[cfg(test)]
mod tests {
    use super::*;
    use tempfile::tempdir;

    #[test]
    fn c_abi_sandbox_search_queue_and_snapshot_roundtrip() {
        let dir = tempdir().unwrap();
        let dir_c = CString::new(dir.path().to_str().unwrap()).unwrap();
        let handle = tf_core_create(dir_c.as_ptr());
        assert!(!handle.is_null());

        unsafe {
            let enter_ptr = tf_core_enter_sandbox(handle);
            let enter_str = CStr::from_ptr(enter_ptr).to_str().unwrap().to_string();
            tf_core_free_string(enter_ptr);
            assert!(enter_str.contains("\"ok\":true"));

            let q_c = CString::new("yq").unwrap();
            let search_ptr = tf_core_search_library(handle, q_c.as_ptr(), 5);
            let search_str = CStr::from_ptr(search_ptr).to_str().unwrap().to_string();
            tf_core_free_string(search_ptr);
            assert!(search_str.contains("夜曲"));

            let snap_ptr = tf_core_state_snapshot(handle);
            let snap_str = CStr::from_ptr(snap_ptr).to_str().unwrap().to_string();
            tf_core_free_string(snap_ptr);
            assert!(snap_str.contains("\"sandbox_mode\":true"));

            tf_core_destroy(handle);
        }
    }
}
