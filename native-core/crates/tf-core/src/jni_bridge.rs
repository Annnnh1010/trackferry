//! Android JNI 原生桥接层（对应 Kotlin `com.trackferry.nativeapp.core.TfCoreBridge`）。
//!
//! 仅在 `target_os = "android"` 时编译，直接将 Rust `tf-core` 的：
//! - 同源简繁转换与合唱歌手匹配（`names.rs` + `internal/names/t2s.txt`）
//! - bundled SQLite + FTS5 曲库镜像、多页增量落库、索引查询与离线拼音秒搜（`library.rs`）
//! - 音源展示规则（`sources.rs`）
//! 零拷贝/粗粒度 JSON 暴露给 Android 原生客户端。

use std::path::Path;
use std::sync::Mutex;

use jni::objects::{JClass, JString};
use jni::sys::{jboolean, jint, jlong, jstring, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;

use crate::library::LibraryStore;
use crate::library_mirror::LibraryMirror;
use crate::models::{LibrarySyncDelta, Playlist};
use crate::names::{artist_match, to_simplified};
use crate::sources::SourceCatalog;

struct JniLibraryHandle {
    store: Mutex<LibraryStore>,
}

fn read_jstring(env: &mut JNIEnv, input: JString) -> String {
    env.get_string(&input).map(|s| s.into()).unwrap_or_default()
}

fn into_jstring(env: &JNIEnv, value: &str) -> jstring {
    env.new_string(value)
        .map(|s| s.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

fn envelope_ok<T: serde::Serialize>(data: &T) -> String {
    serde_json::json!({ "ok": true, "data": data }).to_string()
}

fn envelope_err(msg: &str) -> String {
    serde_json::json!({ "ok": false, "error": msg }).to_string()
}

#[no_mangle]
pub extern "system" fn Java_com_trackferry_nativeapp_core_TfCoreBridge_nativeVerifyRelease(
    mut env: JNIEnv,
    _class: JClass,
    version: JString,
    platform: JString,
    sha256: JString,
    signature: JString,
) -> jboolean {
    let version = read_jstring(&mut env, version);
    let platform = read_jstring(&mut env, platform);
    let sha256 = read_jstring(&mut env, sha256);
    let signature = read_jstring(&mut env, signature);
    if crate::release::verify_release(&version, &platform, &sha256, &signature) {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}

#[no_mangle]
pub extern "system" fn Java_com_trackferry_nativeapp_core_TfCoreBridge_nativeSha256File(
    mut env: JNIEnv,
    _class: JClass,
    path: JString,
) -> jstring {
    let path = read_jstring(&mut env, path);
    let hash = crate::release::sha256_file(Path::new(&path)).unwrap_or_default();
    into_jstring(&env, &hash)
}

#[no_mangle]
pub extern "system" fn Java_com_trackferry_nativeapp_core_TfCoreBridge_nativeQueueRule(
    _env: JNIEnv,
    _class: JClass,
    action: jint,
    count: jint,
    current: jint,
    mode: jint,
    argument: jint,
    flags: jint,
    seed: jlong,
) -> jint {
    crate::queue::playback_rule(action, count, current, mode, argument, flags, seed as u64)
}

#[no_mangle]
pub extern "system" fn Java_com_trackferry_nativeapp_core_TfCoreBridge_nativeClientQueueOpen(
    _env: JNIEnv,
    _class: JClass,
) -> jlong {
    crate::ffi::tf_client_queue_open() as jlong
}

#[no_mangle]
pub unsafe extern "system" fn Java_com_trackferry_nativeapp_core_TfCoreBridge_nativeClientQueueClose(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) {
    crate::ffi::tf_client_queue_close(handle as *mut std::ffi::c_void);
}

#[no_mangle]
pub unsafe extern "system" fn Java_com_trackferry_nativeapp_core_TfCoreBridge_nativeClientQueueCall(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    command: JString,
) -> jstring {
    let Some(queue) = (handle as *mut Mutex<crate::queue::ClientQueue>).as_ref() else {
        return into_jstring(&env, &envelope_err("无效的播放队列"));
    };
    let result = match crate::queue::call_client_queue(queue, &read_jstring(&mut env, command)) {
        Ok(result) => envelope_ok(&result),
        Err(error) => envelope_err(&error.to_string()),
    };
    into_jstring(&env, &result)
}

#[no_mangle]
pub extern "system" fn Java_com_trackferry_nativeapp_core_TfCoreBridge_nativeLyricsParse(
    mut env: JNIEnv,
    _class: JClass,
    command: JString,
) -> jstring {
    let command = read_jstring(&mut env, command);
    let result = match serde_json::from_str(&command) {
        Ok(request) => envelope_ok(&crate::lyrics::parse_client_lyrics(request)),
        Err(error) => envelope_err(&error.to_string()),
    };
    into_jstring(&env, &result)
}

#[no_mangle]
pub extern "system" fn Java_com_trackferry_nativeapp_core_TfCoreBridge_nativeClientPolicy(
    mut env: JNIEnv,
    _class: JClass,
    command: JString,
) -> jstring {
    let result = match crate::client_policy::call(&read_jstring(&mut env, command)) {
        Ok(result) => envelope_ok(&result),
        Err(error) => envelope_err(&error.to_string()),
    };
    into_jstring(&env, &result)
}

#[no_mangle]
pub extern "system" fn Java_com_trackferry_nativeapp_core_TfCoreBridge_nativeMirrorOpen(
    mut env: JNIEnv,
    _class: JClass,
    path: JString,
) -> jlong {
    let path = read_jstring(&mut env, path);
    match LibraryMirror::open(Path::new(&path)) {
        Ok(mirror) => Box::into_raw(Box::new(mirror)) as jlong,
        Err(_) => 0,
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_com_trackferry_nativeapp_core_TfCoreBridge_nativeMirrorClose(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) {
    if handle != 0 {
        drop(Box::from_raw(handle as *mut LibraryMirror));
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_com_trackferry_nativeapp_core_TfCoreBridge_nativeMirrorCall(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    command: JString,
) -> jstring {
    let Some(mirror) = (handle as *const LibraryMirror).as_ref() else {
        return into_jstring(&env, &envelope_err("无效的 SQLite 曲库句柄"));
    };
    let raw = read_jstring(&mut env, command);
    match mirror.call(&raw) {
        Ok(data) => into_jstring(&env, &format!(r#"{{"ok":true,"data":{data}}}"#)),
        Err(error) => into_jstring(&env, &envelope_err(&error.to_string())),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_trackferry_nativeapp_core_TfCoreBridge_nativeCoreVersion(
    env: JNIEnv,
    _class: JClass,
) -> jstring {
    let ver = format!("tf-core {} (rust+sqlite+fts5)", env!("CARGO_PKG_VERSION"));
    into_jstring(&env, &ver)
}

#[no_mangle]
pub extern "system" fn Java_com_trackferry_nativeapp_core_TfCoreBridge_nativeNormalizeCacheKey(
    mut env: JNIEnv,
    _class: JClass,
    track_ref: JString,
    quality: JString,
) -> jstring {
    let r = read_jstring(&mut env, track_ref);
    let q = read_jstring(&mut env, quality);
    let clean: String = r
        .chars()
        .map(|c| {
            if c.is_ascii_alphanumeric() || c == '_' || c == '-' {
                c
            } else {
                '_'
            }
        })
        .collect();
    let key = format!("{}_{}", clean, q.trim());
    into_jstring(&env, &key)
}

#[no_mangle]
pub extern "system" fn Java_com_trackferry_nativeapp_core_TfCoreBridge_nativeToSimplified(
    mut env: JNIEnv,
    _class: JClass,
    text: JString,
) -> jstring {
    let raw = read_jstring(&mut env, text);
    let out = to_simplified(&raw);
    into_jstring(&env, &out)
}

#[no_mangle]
pub extern "system" fn Java_com_trackferry_nativeapp_core_TfCoreBridge_nativeArtistMatch(
    mut env: JNIEnv,
    _class: JClass,
    credit: JString,
    want: JString,
) -> jboolean {
    let c = read_jstring(&mut env, credit);
    let w = read_jstring(&mut env, want);
    if artist_match(&c, &w) {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}

#[no_mangle]
pub extern "system" fn Java_com_trackferry_nativeapp_core_TfCoreBridge_nativeOpenLibrary(
    mut env: JNIEnv,
    _class: JClass,
    db_path: JString,
) -> jlong {
    let path = read_jstring(&mut env, db_path);
    let store = if path.trim().is_empty() {
        LibraryStore::open_in_memory()
    } else {
        LibraryStore::open(&path)
    };
    match store {
        Ok(s) => Box::into_raw(Box::new(JniLibraryHandle {
            store: Mutex::new(s),
        })) as jlong,
        Err(_) => 0,
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_com_trackferry_nativeapp_core_TfCoreBridge_nativeCloseLibrary(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) {
    if handle != 0 {
        drop(Box::from_raw(handle as *mut JniLibraryHandle));
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_com_trackferry_nativeapp_core_TfCoreBridge_nativeApplySyncPageJson(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    delta_json: JString,
    is_first_page: jboolean,
) -> jstring {
    if handle == 0 {
        return into_jstring(&env, &envelope_err("无效的 SQLite 曲库句柄"));
    }
    let raw = read_jstring(&mut env, delta_json);
    let delta: LibrarySyncDelta = match serde_json::from_str(&raw) {
        Ok(d) => d,
        Err(e) => return into_jstring(&env, &envelope_err(&format!("同步包解析失败: {}", e))),
    };
    let h = &*(handle as *const JniLibraryHandle);
    let Ok(mut store) = h.store.lock() else {
        return into_jstring(&env, &envelope_err("曲库锁异常"));
    };
    if let Err(e) = store.apply_sync_page(&delta, is_first_page != JNI_FALSE) {
        return into_jstring(&env, &envelope_err(&e.to_string()));
    }
    match store.stats() {
        Ok(stats) => into_jstring(&env, &envelope_ok(&stats)),
        Err(e) => into_jstring(&env, &envelope_err(&e.to_string())),
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_com_trackferry_nativeapp_core_TfCoreBridge_nativeReplacePlaylistsJson(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    playlists_json: JString,
) -> jboolean {
    if handle == 0 {
        return JNI_FALSE;
    }
    let raw = read_jstring(&mut env, playlists_json);
    let list: Vec<Playlist> = match serde_json::from_str(&raw) {
        Ok(v) => v,
        Err(_) => return JNI_FALSE,
    };
    let h = &*(handle as *const JniLibraryHandle);
    let Ok(mut store) = h.store.lock() else {
        return JNI_FALSE;
    };
    if store.replace_playlists(&list).is_ok() {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_com_trackferry_nativeapp_core_TfCoreBridge_nativeGetLibraryStatsJson(
    env: JNIEnv,
    _class: JClass,
    handle: jlong,
) -> jstring {
    if handle == 0 {
        return into_jstring(&env, &envelope_err("无效的 SQLite 曲库句柄"));
    }
    let h = &*(handle as *const JniLibraryHandle);
    let Ok(store) = h.store.lock() else {
        return into_jstring(&env, &envelope_err("曲库锁异常"));
    };
    match store.stats() {
        Ok(stats) => into_jstring(&env, &envelope_ok(&stats)),
        Err(e) => into_jstring(&env, &envelope_err(&e.to_string())),
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_com_trackferry_nativeapp_core_TfCoreBridge_nativeListTracksPageJson(
    env: JNIEnv,
    _class: JClass,
    handle: jlong,
    offset: jint,
    limit: jint,
) -> jstring {
    if handle == 0 {
        return into_jstring(&env, &envelope_err("无效的 SQLite 曲库句柄"));
    }
    let h = &*(handle as *const JniLibraryHandle);
    let Ok(store) = h.store.lock() else {
        return into_jstring(&env, &envelope_err("曲库锁异常"));
    };
    match store.list_tracks_page(offset.max(0) as usize, limit.max(1) as usize) {
        Ok(tracks) => into_jstring(&env, &envelope_ok(&tracks)),
        Err(e) => into_jstring(&env, &envelope_err(&e.to_string())),
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_com_trackferry_nativeapp_core_TfCoreBridge_nativeTracksByAlbumJson(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    album_id: JString,
) -> jstring {
    if handle == 0 {
        return into_jstring(&env, &envelope_err("无效的 SQLite 曲库句柄"));
    }
    let aid = read_jstring(&mut env, album_id);
    let h = &*(handle as *const JniLibraryHandle);
    let Ok(store) = h.store.lock() else {
        return into_jstring(&env, &envelope_err("曲库锁异常"));
    };
    match store.tracks_by_album(&aid) {
        Ok(tracks) => into_jstring(&env, &envelope_ok(&tracks)),
        Err(e) => into_jstring(&env, &envelope_err(&e.to_string())),
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_com_trackferry_nativeapp_core_TfCoreBridge_nativeTracksByArtistJson(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    artist_name: JString,
) -> jstring {
    if handle == 0 {
        return into_jstring(&env, &envelope_err("无效的 SQLite 曲库句柄"));
    }
    let name = read_jstring(&mut env, artist_name);
    let h = &*(handle as *const JniLibraryHandle);
    let Ok(store) = h.store.lock() else {
        return into_jstring(&env, &envelope_err("曲库锁异常"));
    };
    match store.tracks_by_artist(&name) {
        Ok(tracks) => into_jstring(&env, &envelope_ok(&tracks)),
        Err(e) => into_jstring(&env, &envelope_err(&e.to_string())),
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_com_trackferry_nativeapp_core_TfCoreBridge_nativeSearchTracksJson(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    query: JString,
    limit: jint,
) -> jstring {
    if handle == 0 {
        return into_jstring(&env, &envelope_err("无效的 SQLite 曲库句柄"));
    }
    let q = read_jstring(&mut env, query);
    let h = &*(handle as *const JniLibraryHandle);
    let Ok(store) = h.store.lock() else {
        return into_jstring(&env, &envelope_err("曲库锁异常"));
    };
    match store.search_tracks(&q, limit.max(1) as usize) {
        Ok(hits) => {
            let tracks: Vec<_> = hits.into_iter().map(|hit| hit.track).collect();
            into_jstring(&env, &envelope_ok(&tracks))
        }
        Err(e) => into_jstring(&env, &envelope_err(&e.to_string())),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_trackferry_nativeapp_core_TfCoreBridge_nativeSourceDisplayName(
    mut env: JNIEnv,
    _class: JClass,
    catalog_json: JString,
    source: JString,
    origin: JString,
) -> jstring {
    let raw_cat = read_jstring(&mut env, catalog_json);
    let src = read_jstring(&mut env, source);
    let orig = read_jstring(&mut env, origin);
    let cat: SourceCatalog = serde_json::from_str(&raw_cat).unwrap_or_default();
    let label = cat.source_display_name(
        &src,
        if orig.trim().is_empty() {
            None
        } else {
            Some(&orig)
        },
    );
    into_jstring(&env, &label)
}
