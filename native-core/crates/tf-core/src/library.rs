//! 基于 `rusqlite`（bundled SQLite + FTS5）的本地曲库镜像与离线拼音秒搜引擎。

use std::collections::HashSet;
use std::path::Path;

use rusqlite::{params, Connection, OpenFlags, OptionalExtension};
use serde::{Deserialize, Serialize};
use serde_json::value::RawValue;

use crate::error::TfResult;
use crate::models::{
    Album, Artist, LibraryStats, LibrarySyncDelta, Playlist, PlaylistProgress, Track,
};
use crate::names::{artist_match, to_simplified};
use crate::pinyin::{char_to_pinyin, to_pinyin_full, to_pinyin_initials};

/// 搜索命中结果（含相关性分值与命中来源）。
#[derive(Debug, Clone, PartialEq)]
pub struct SearchHit {
    pub track: Track,
    pub score: i32,
    pub match_reason: String,
}

/// 本地 SQLite 曲库镜像。
pub struct LibraryStore {
    conn: Connection,
}

#[derive(Clone, Copy, Deserialize)]
#[serde(rename_all = "snake_case")]
pub(crate) enum PageKind {
    Tracks,
    Albums,
    Artists,
}

#[derive(Serialize)]
pub(crate) struct LibraryShelf {
    tracks: Vec<Box<RawValue>>,
    albums: Vec<Box<RawValue>>,
}

fn read_raw_payloads(
    rows: impl Iterator<Item = rusqlite::Result<String>>,
) -> TfResult<Vec<Box<RawValue>>> {
    rows.map(|row| Ok(RawValue::from_string(row?)?)).collect()
}

#[derive(Clone, Copy, Default, Deserialize)]
#[serde(rename_all = "snake_case")]
pub(crate) enum PageOrder {
    #[default]
    Default,
    Name,
    Count,
}

#[derive(Deserialize, Serialize)]
pub(crate) struct PageCursor {
    id: String,
    added: i64,
    name: String,
    version: u64,
    catalog_tag: String,
}

#[derive(Serialize)]
pub(crate) struct LibraryPage {
    rows: Vec<Box<RawValue>>,
    next: Option<PageCursor>,
    reset: bool,
}

impl LibraryStore {
    /// 打开磁盘路径上的曲库 SQLite 文件并初始化表结构。
    pub fn open(path: impl AsRef<Path>) -> TfResult<Self> {
        let conn = Connection::open(path)?;
        let store = Self { conn };
        store.init_schema()?;
        Ok(store)
    }

    pub(crate) fn open_reader(path: &Path) -> TfResult<Self> {
        let conn = Connection::open_with_flags(path, OpenFlags::SQLITE_OPEN_READ_ONLY)?;
        Ok(Self { conn })
    }

    /// 打开内存曲库（适用于单元测试与免登录临时沙盒）。
    pub fn open_in_memory() -> TfResult<Self> {
        let conn = Connection::open_in_memory()?;
        let store = Self { conn };
        store.init_schema()?;
        Ok(store)
    }

    fn init_schema(&self) -> TfResult<()> {
        self.conn.execute_batch(
            r#"
            PRAGMA journal_mode = WAL;
            PRAGMA foreign_keys = ON;

            CREATE TABLE IF NOT EXISTS meta (
                key TEXT PRIMARY KEY,
                value TEXT NOT NULL
            );

            CREATE TABLE IF NOT EXISTS tracks (
                id TEXT PRIMARY KEY,
                title TEXT NOT NULL,
                artist TEXT NOT NULL,
                artist_id TEXT NOT NULL,
                album TEXT NOT NULL,
                album_id TEXT NOT NULL,
                disc_number INTEGER NOT NULL DEFAULT 0,
                track_number INTEGER NOT NULL DEFAULT 0,
                added_ms INTEGER NOT NULL DEFAULT 0,
                title_lower TEXT NOT NULL,
                artist_lower TEXT NOT NULL,
                album_lower TEXT NOT NULL,
                title_py TEXT NOT NULL,
                title_init TEXT NOT NULL,
                artist_py TEXT NOT NULL,
                artist_init TEXT NOT NULL,
                album_py TEXT NOT NULL,
                album_init TEXT NOT NULL,
                payload_json TEXT NOT NULL
            );

            CREATE TABLE IF NOT EXISTS albums (
                id TEXT PRIMARY KEY,
                title TEXT NOT NULL,
                artist TEXT NOT NULL,
                added_ms INTEGER NOT NULL DEFAULT 0,
                payload_json TEXT NOT NULL
            );

            CREATE TABLE IF NOT EXISTS artists (
                id TEXT PRIMARY KEY,
                name TEXT NOT NULL,
                payload_json TEXT NOT NULL
            );

            CREATE TABLE IF NOT EXISTS playlists (
                id TEXT PRIMARY KEY,
                name TEXT NOT NULL,
                payload_json TEXT NOT NULL
            );

            CREATE INDEX IF NOT EXISTS idx_tracks_album_id ON tracks(album_id);
            CREATE INDEX IF NOT EXISTS idx_tracks_title_py ON tracks(title_py);
            CREATE INDEX IF NOT EXISTS idx_tracks_title_init ON tracks(title_init);
            CREATE INDEX IF NOT EXISTS idx_tracks_artist_py ON tracks(artist_py);
            CREATE INDEX IF NOT EXISTS idx_tracks_artist_init ON tracks(artist_init);
            "#,
        )?;
        // 兼容老版本库文件热升级：若旧表缺列则补齐，忽略已存在列报错
        let _ = self.conn.execute(
            "ALTER TABLE tracks ADD COLUMN disc_number INTEGER NOT NULL DEFAULT 0",
            [],
        );
        let _ = self.conn.execute(
            "ALTER TABLE tracks ADD COLUMN track_number INTEGER NOT NULL DEFAULT 0",
            [],
        );
        let _ = self.conn.execute(
            "ALTER TABLE tracks ADD COLUMN added_ms INTEGER NOT NULL DEFAULT 0",
            [],
        );
        let _ = self.conn.execute(
            "ALTER TABLE albums ADD COLUMN added_ms INTEGER NOT NULL DEFAULT 0",
            [],
        );
        self.conn.execute_batch(
            "CREATE INDEX IF NOT EXISTS idx_tracks_page ON tracks(added_ms DESC, album, disc_number, track_number, title, id);
             CREATE INDEX IF NOT EXISTS idx_tracks_album_order ON tracks(album_id, disc_number, track_number, title, id);
             CREATE INDEX IF NOT EXISTS idx_tracks_album_name ON tracks(album COLLATE NOCASE, disc_number, track_number, title, id);
             CREATE INDEX IF NOT EXISTS idx_albums_page ON albums(added_ms DESC, title, id);
             CREATE INDEX IF NOT EXISTS idx_artists_page ON artists(name, id);
             CREATE INDEX IF NOT EXISTS idx_tracks_cursor ON tracks(added_ms DESC, id DESC);
             CREATE INDEX IF NOT EXISTS idx_albums_cursor ON albums(added_ms DESC, id DESC);
             CREATE INDEX IF NOT EXISTS idx_albums_name ON albums(title, id);
             CREATE INDEX IF NOT EXISTS idx_albums_count ON albums(CAST(json_extract(payload_json, '$.track_count') AS INTEGER) DESC, id DESC);
             CREATE INDEX IF NOT EXISTS idx_artists_count ON artists(CAST(json_extract(payload_json, '$.track_count') AS INTEGER) DESC, id DESC);
             CREATE INDEX IF NOT EXISTS idx_tracks_favorite ON tracks(added_ms DESC, id DESC)
               WHERE json_extract(payload_json, '$.is_favorite') = 1;",
        )?;
        self.init_trigram_index()?;
        self.init_short_index()
    }

    fn init_short_index(&self) -> TfResult<()> {
        let exists: bool = self.conn.query_row(
            "SELECT EXISTS(SELECT 1 FROM sqlite_master WHERE name = 'track_short_terms')",
            [],
            |row| row.get(0),
        )?;
        if exists {
            return Ok(());
        }
        let tx = self.conn.unchecked_transaction()?;
        tx.execute_batch(
            "CREATE TABLE IF NOT EXISTS track_short_terms(
                gram TEXT NOT NULL, track_id TEXT NOT NULL REFERENCES tracks(id) ON DELETE CASCADE,
                PRIMARY KEY (gram, track_id)
             ) WITHOUT ROWID;
             CREATE INDEX IF NOT EXISTS idx_track_short_terms_track ON track_short_terms(track_id);",
        )?;
        {
            let mut query =
                tx.prepare("SELECT id, title_lower, artist_lower, album_lower FROM tracks")?;
            let mut rows = query.query([])?;
            while let Some(row) = rows.next()? {
                let id: String = row.get(0)?;
                let values: [String; 3] = [row.get(1)?, row.get(2)?, row.get(3)?];
                index_short_terms(&tx, &id, values.iter().map(String::as_str))?;
            }
        }
        tx.commit()?;
        Ok(())
    }

    fn init_trigram_index(&self) -> TfResult<()> {
        let exists: bool = self.conn.query_row(
            "SELECT EXISTS(SELECT 1 FROM sqlite_master WHERE name = 'tracks_trigram')",
            [],
            |row| row.get(0),
        )?;
        if exists {
            return Ok(());
        }
        let tx = self.conn.unchecked_transaction()?;
        tx.execute_batch(
            r#"
            CREATE VIRTUAL TABLE IF NOT EXISTS tracks_trigram USING fts5(
                title_lower, artist_lower, album_lower, title_init, artist_init, album_init,
                title_py, artist_py, album_py,
                content='tracks', content_rowid='rowid', tokenize='trigram case_sensitive 1'
            );
            CREATE TRIGGER IF NOT EXISTS tracks_trigram_insert AFTER INSERT ON tracks BEGIN
                INSERT INTO tracks_trigram (
                    rowid, title_lower, artist_lower, album_lower, title_init, artist_init, album_init,
                    title_py, artist_py, album_py
                ) VALUES (
                    new.rowid, new.title_lower, new.artist_lower, new.album_lower, new.title_init,
                    new.artist_init, new.album_init, new.title_py, new.artist_py, new.album_py
                );
            END;
            CREATE TRIGGER IF NOT EXISTS tracks_trigram_delete AFTER DELETE ON tracks BEGIN
                INSERT INTO tracks_trigram (
                    tracks_trigram, rowid, title_lower, artist_lower, album_lower, title_init,
                    artist_init, album_init, title_py, artist_py, album_py
                ) VALUES (
                    'delete', old.rowid, old.title_lower, old.artist_lower, old.album_lower,
                    old.title_init, old.artist_init, old.album_init, old.title_py, old.artist_py, old.album_py
                );
            END;
            CREATE TRIGGER IF NOT EXISTS tracks_trigram_update AFTER UPDATE ON tracks
            WHEN (old.title_lower, old.artist_lower, old.album_lower, old.title_init, old.artist_init,
                  old.album_init, old.title_py, old.artist_py, old.album_py)
              IS NOT (new.title_lower, new.artist_lower, new.album_lower, new.title_init, new.artist_init,
                      new.album_init, new.title_py, new.artist_py, new.album_py)
            BEGIN
                INSERT INTO tracks_trigram (
                    tracks_trigram, rowid, title_lower, artist_lower, album_lower, title_init,
                    artist_init, album_init, title_py, artist_py, album_py
                ) VALUES (
                    'delete', old.rowid, old.title_lower, old.artist_lower, old.album_lower,
                    old.title_init, old.artist_init, old.album_init, old.title_py, old.artist_py, old.album_py
                );
                INSERT INTO tracks_trigram (
                    rowid, title_lower, artist_lower, album_lower, title_init, artist_init, album_init,
                    title_py, artist_py, album_py
                ) VALUES (
                    new.rowid, new.title_lower, new.artist_lower, new.album_lower, new.title_init,
                    new.artist_init, new.album_init, new.title_py, new.artist_py, new.album_py
                );
            END;
            INSERT INTO tracks_trigram (tracks_trigram) VALUES ('rebuild');
            DROP TABLE IF EXISTS tracks_fts;
            "#,
        )?;
        tx.commit()?;
        Ok(())
    }

    pub(crate) fn begin_sync(&self) -> TfResult<()> {
        self.conn.execute_batch("BEGIN IMMEDIATE")?;
        Ok(())
    }

    pub(crate) fn finish_sync(&self, commit: bool) -> TfResult<()> {
        if !self.conn.is_autocommit() {
            self.conn
                .execute_batch(if commit { "COMMIT" } else { "ROLLBACK" })?;
        }
        Ok(())
    }

    /// 读取当前本地同步版本号。
    pub fn library_version(&self) -> TfResult<u64> {
        let val: Option<String> = self
            .conn
            .query_row(
                "SELECT value FROM meta WHERE key = 'library_version'",
                [],
                |row| row.get(0),
            )
            .optional()?;
        Ok(val.and_then(|s| s.parse::<u64>().ok()).unwrap_or(0))
    }

    /// 读取当前已落库的目录标签（`catalog_tag`）。
    pub fn catalog_tag(&self) -> TfResult<String> {
        let val: Option<String> = self
            .conn
            .query_row(
                "SELECT value FROM meta WHERE key = 'catalog_tag'",
                [],
                |row| row.get(0),
            )
            .optional()?;
        Ok(val.unwrap_or_default())
    }

    /// 返回本地 SQLite 曲库统计摘要。
    pub fn stats(&self) -> TfResult<LibraryStats> {
        let track_count: u64 = self
            .conn
            .query_row("SELECT COUNT(*) FROM tracks", [], |r| r.get::<_, i64>(0))?
            .max(0) as u64;
        let album_count: u64 = self
            .conn
            .query_row("SELECT COUNT(*) FROM albums", [], |r| r.get::<_, i64>(0))?
            .max(0) as u64;
        let artist_count: u64 = self
            .conn
            .query_row("SELECT COUNT(*) FROM artists", [], |r| r.get::<_, i64>(0))?
            .max(0) as u64;
        let playlist_count: u64 = self
            .conn
            .query_row("SELECT COUNT(*) FROM playlists", [], |r| r.get::<_, i64>(0))?
            .max(0) as u64;
        Ok(LibraryStats {
            version: self.library_version()?,
            catalog_tag: self.catalog_tag()?,
            track_count,
            album_count,
            artist_count,
            playlist_count,
        })
    }

    /// 原子应用服务端增量（或全量重置）同步包（默认视为首页）。
    pub fn apply_sync_delta(&mut self, delta: &LibrarySyncDelta) -> TfResult<()> {
        self.apply_sync_page(delta, true)
    }

    /// 支持多页全量同步的落库方法：
    /// - 仅在 `delta.full_reset && is_first_page` 时清空曲目及其索引；
    /// - 在全量首页或收到变化后的 `catalog_tag` 时刷新专辑和歌手目录；
    /// - 歌手无 `id` 时自动使用 `Artist::effective_id()` 防止空主键撞车；
    /// - 仅在 `!delta.has_more`（全部分页完成）或增量同步时推进 `library_version`。
    pub fn apply_sync_page(
        &mut self,
        delta: &LibrarySyncDelta,
        is_first_page: bool,
    ) -> TfResult<()> {
        let prev_tag = self.catalog_tag()?;
        let tx = self.conn.savepoint()?;

        if delta.full_reset && is_first_page {
            tx.execute_batch("DELETE FROM tracks; DELETE FROM playlists;")?;
        }

        if (delta.full_reset && is_first_page)
            || (!delta.catalog_tag.is_empty() && delta.catalog_tag != prev_tag)
        {
            tx.execute_batch("DELETE FROM albums; DELETE FROM artists;")?;
        }

        // 删除曲目
        for id in &delta.delete_track_ids {
            tx.prepare_cached("DELETE FROM tracks WHERE id = ?1")?
                .execute(params![id])?;
        }

        // 更新或插入曲目并刷新 FTS5、简繁折叠与拼音索引
        for track in &delta.upsert_tracks {
            let cid = track.canonical_id();
            let payload = serde_json::to_string(track)?;
            let title_s = to_simplified(&track.title);
            let artist_s = to_simplified(&track.artist);
            let album_s = to_simplified(&track.album);
            let title_lower = title_s.to_lowercase();
            let artist_lower = artist_s.to_lowercase();
            let album_lower = album_s.to_lowercase();
            let title_py = to_pinyin_full(&title_s);
            let title_init = to_pinyin_initials(&title_s);
            let artist_py = to_pinyin_full(&artist_s);
            let artist_init = to_pinyin_initials(&artist_s);
            let album_py = to_pinyin_full(&album_s);
            let album_init = to_pinyin_initials(&album_s);

            let changed = tx.prepare_cached(
                r#"
                INSERT INTO tracks (
                    id, title, artist, artist_id, album, album_id,
                    disc_number, track_number, added_ms,
                    title_lower, artist_lower, album_lower,
                    title_py, title_init, artist_py, artist_init, album_py, album_init,
                    payload_json
                ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13, ?14, ?15, ?16, ?17, ?18, ?19)
                ON CONFLICT(id) DO UPDATE SET
                    title = excluded.title,
                    artist = excluded.artist,
                    artist_id = excluded.artist_id,
                    album = excluded.album,
                    album_id = excluded.album_id,
                    disc_number = excluded.disc_number,
                    track_number = excluded.track_number,
                    added_ms = excluded.added_ms,
                    title_lower = excluded.title_lower,
                    artist_lower = excluded.artist_lower,
                    album_lower = excluded.album_lower,
                    title_py = excluded.title_py,
                    title_init = excluded.title_init,
                    artist_py = excluded.artist_py,
                    artist_init = excluded.artist_init,
                    album_py = excluded.album_py,
                    album_init = excluded.album_init,
                    payload_json = excluded.payload_json
                WHERE tracks.payload_json != excluded.payload_json
                "#,
            )?
            .execute(params![
                    cid,
                    track.title,
                    track.artist,
                    track.artist_id,
                    track.album,
                    track.album_id,
                    track.disc_number as i64,
                    track.track_number as i64,
                    track.added_ms,
                    title_lower,
                    artist_lower,
                    album_lower,
                    title_py,
                    title_init,
                    artist_py,
                    artist_init,
                    album_py,
                    album_init,
                    payload,
                ])?;
            if changed > 0 {
                tx.prepare_cached("DELETE FROM track_short_terms WHERE track_id = ?1")?
                    .execute(params![cid])?;
                index_short_terms(
                    &tx,
                    &cid,
                    [&title_lower[..], &artist_lower[..], &album_lower[..]],
                )?;
            }
        }

        // 专辑
        for id in &delta.delete_album_ids {
            tx.execute("DELETE FROM albums WHERE id = ?1", params![id])?;
        }
        for album in &delta.upsert_albums {
            let payload = serde_json::to_string(album)?;
            tx.execute(
                "INSERT INTO albums (id, title, artist, added_ms, payload_json) VALUES (?1, ?2, ?3, ?4, ?5)
                 ON CONFLICT(id) DO UPDATE SET title=excluded.title, artist=excluded.artist, added_ms=excluded.added_ms, payload_json=excluded.payload_json",
                params![album.id, album.title, album.artist, album.added_ms, payload],
            )?;
        }

        // 歌手（使用 effective_id() 防止服务端不返回 id 导致全部撞主键 ""）
        for id in &delta.delete_artist_ids {
            tx.execute("DELETE FROM artists WHERE id = ?1", params![id])?;
        }
        for artist in &delta.upsert_artists {
            let aid = artist.effective_id();
            let mut stored = artist.clone();
            if stored.id.trim().is_empty() {
                stored.id = aid.clone();
            }
            let payload = serde_json::to_string(&stored)?;
            tx.execute(
                "INSERT INTO artists (id, name, payload_json) VALUES (?1, ?2, ?3)
                 ON CONFLICT(id) DO UPDATE SET name=excluded.name, payload_json=excluded.payload_json",
                params![aid, stored.name, payload],
            )?;
        }

        // 歌单
        for id in &delta.delete_playlist_ids {
            tx.execute("DELETE FROM playlists WHERE id = ?1", params![id])?;
        }
        for playlist in &delta.upsert_playlists {
            let payload = serde_json::to_string(playlist)?;
            tx.execute(
                "INSERT INTO playlists (id, name, payload_json) VALUES (?1, ?2, ?3)
                 ON CONFLICT(id) DO UPDATE SET name=excluded.name, payload_json=excluded.payload_json",
                params![playlist.id, playlist.name, payload],
            )?;
        }

        if !delta.catalog_tag.is_empty() {
            tx.execute(
                "INSERT INTO meta (key, value) VALUES ('catalog_tag', ?1)
                 ON CONFLICT(key) DO UPDATE SET value = excluded.value",
                params![delta.catalog_tag],
            )?;
        }

        // 仅在全量同步全部收完或增量同步完成时推进版本号，避免中途中断后误以为已同步完成
        if !delta.has_more || !delta.full_reset {
            tx.execute(
                "INSERT INTO meta (key, value) VALUES ('library_version', ?1)
                 ON CONFLICT(key) DO UPDATE SET value = excluded.value",
                params![delta.library_version.to_string()],
            )?;
        }

        tx.commit()?;
        Ok(())
    }

    /// 用服务端 `/api/library/playlists?source=all` 的权威歌单列表整体刷新本地缓存。
    pub fn replace_playlists(&mut self, playlists: &[Playlist]) -> TfResult<()> {
        let tx = self.conn.transaction()?;
        tx.execute("DELETE FROM playlists", [])?;
        for pl in playlists {
            let payload = serde_json::to_string(pl)?;
            tx.execute(
                "INSERT INTO playlists (id, name, payload_json) VALUES (?1, ?2, ?3)
                 ON CONFLICT(id) DO UPDATE SET name=excluded.name, payload_json=excluded.payload_json",
                params![pl.id, pl.name, payload],
            )?;
        }
        tx.commit()?;
        Ok(())
    }

    /// 分页读取曲目（供大曲库 3 万+ 首零卡顿懒加载）。
    pub fn list_tracks_page(&self, offset: usize, limit: usize) -> TfResult<Vec<Track>> {
        self.payload_page(
            "SELECT payload_json FROM tracks ORDER BY added_ms DESC, album, disc_number, track_number, title, id LIMIT ?1 OFFSET ?2",
            offset,
            limit,
        )
    }

    pub fn list_albums_page(&self, offset: usize, limit: usize) -> TfResult<Vec<Album>> {
        self.payload_page(
            "SELECT payload_json FROM albums ORDER BY added_ms DESC, title, id LIMIT ?1 OFFSET ?2",
            offset,
            limit,
        )
    }

    pub fn list_artists_page(&self, offset: usize, limit: usize) -> TfResult<Vec<Artist>> {
        self.payload_page(
            "SELECT payload_json FROM artists ORDER BY name, id LIMIT ?1 OFFSET ?2",
            offset,
            limit,
        )
    }

    pub(crate) fn keyset_page(
        &self,
        kind: PageKind,
        order: PageOrder,
        after: Option<PageCursor>,
        limit: usize,
    ) -> TfResult<LibraryPage> {
        let tx = self.conn.unchecked_transaction()?;
        let version = self.library_version()?;
        let tag = self.catalog_tag()?;
        if after
            .as_ref()
            .is_some_and(|key| key.version != version || key.catalog_tag != tag)
        {
            return Ok(LibraryPage {
                rows: Vec::new(),
                next: None,
                reset: true,
            });
        }
        let size = limit.clamp(1, 1000);
        let (table, key, named) = match (kind, order) {
            (PageKind::Tracks, _) => ("tracks", "added_ms", false),
            (PageKind::Albums, PageOrder::Name) => ("albums", "title", true),
            (PageKind::Albums, PageOrder::Count) => (
                "albums",
                "CAST(json_extract(payload_json, '$.track_count') AS INTEGER)",
                false,
            ),
            (PageKind::Albums, PageOrder::Default) => ("albums", "added_ms", false),
            (PageKind::Artists, PageOrder::Count) => (
                "artists",
                "CAST(json_extract(payload_json, '$.track_count') AS INTEGER)",
                false,
            ),
            (PageKind::Artists, _) => ("artists", "name", true),
        };
        let direction = if named { "ASC" } else { "DESC" };
        let relation = if named { ">" } else { "<" };
        let (added, name) = if named { ("0", key) } else { (key, "''") };
        let seek = if after.is_some() {
            format!("WHERE ({key}, id) {relation} (?2, ?3)")
        } else {
            String::new()
        };
        let sql = format!(
            "SELECT id, {added}, {name}, payload_json FROM {table} {seek}
                           ORDER BY {key} {direction}, id {direction} LIMIT ?1"
        );
        let (rows, next) = {
            let mut stmt = tx.prepare_cached(&sql)?;
            let count = (size + 1) as i64;
            let mut results = match (named, after.as_ref()) {
                (_, None) => stmt.query(params![count])?,
                (true, Some(key)) => stmt.query(params![count, key.name, key.id])?,
                (_, Some(key)) => stmt.query(params![count, key.added, key.id])?,
            };
            let mut rows = Vec::new();
            let mut last = None;
            let mut more = false;
            while let Some(row) = results.next()? {
                if rows.len() == size {
                    more = true;
                    break;
                }
                last = Some((
                    row.get(0)?,
                    row.get::<_, Option<i64>>(1)?.unwrap_or(0),
                    row.get(2)?,
                ));
                rows.push(RawValue::from_string(row.get(3)?)?);
            }
            let next = if more {
                last.map(|(id, added, name)| PageCursor {
                    id,
                    added,
                    name,
                    version,
                    catalog_tag: tag,
                })
            } else {
                None
            };
            (rows, next)
        };
        tx.commit()?;
        Ok(LibraryPage {
            rows,
            next,
            reset: false,
        })
    }

    fn payload_page<T: serde::de::DeserializeOwned>(
        &self,
        sql: &str,
        offset: usize,
        limit: usize,
    ) -> TfResult<Vec<T>> {
        let mut stmt = self.conn.prepare_cached(sql)?;
        let rows = stmt.query_map(
            params![
                limit.clamp(1, 1000) as i64,
                offset.min(i64::MAX as usize) as i64
            ],
            |row| row.get::<_, String>(0),
        )?;
        let mut items = Vec::new();
        for row in rows {
            items.push(serde_json::from_str(&row?)?);
        }
        Ok(items)
    }

    /// 按专辑 ID 索引查询全部曲目（按碟号/曲号排序，毫秒级）。
    pub fn tracks_by_album(&self, album_id: &str) -> TfResult<Vec<Track>> {
        self.album_tracks_as(album_id)
    }

    pub(crate) fn album_tracks_as<T: serde::de::DeserializeOwned>(
        &self,
        album_id: &str,
    ) -> TfResult<Vec<T>> {
        for sql in [
            "SELECT payload_json FROM tracks WHERE album_id = ?1 ORDER BY disc_number, track_number, title, id",
            "SELECT payload_json FROM tracks WHERE album = ?1 COLLATE NOCASE ORDER BY disc_number, track_number, title, id",
        ] {
            let mut stmt = self.conn.prepare_cached(sql)?;
            let rows = stmt.query_map(params![album_id], |row| row.get::<_, String>(0))?;
            let mut tracks = Vec::new();
            for item in rows {
                tracks.push(serde_json::from_str(&item?)?);
            }
            if !tracks.is_empty() {
                return Ok(tracks);
            }
        }
        Ok(Vec::new())
    }

    /// 按歌手名精确匹配曲目（使用同源简繁折叠 + 合唱拆词，支持 `陳奕迅`/`周杰伦/温岚`）。
    pub fn tracks_by_artist(&self, artist_name: &str) -> TfResult<Vec<Track>> {
        self.artist_tracks_as(artist_name)
    }

    pub(crate) fn artist_tracks_as<T: serde::de::DeserializeOwned>(
        &self,
        artist_name: &str,
    ) -> TfResult<Vec<T>> {
        let want_s = to_simplified(artist_name).to_lowercase();
        let like_pat = format!("%{}%", want_s.trim());
        let mut stmt = self.conn.prepare(
            "SELECT artist, payload_json FROM tracks WHERE artist_lower LIKE ?1 ORDER BY album, disc_number, track_number, title",
        )?;
        let rows = stmt.query_map(params![like_pat], |row| {
            Ok((row.get::<_, String>(0)?, row.get::<_, String>(1)?))
        })?;
        let mut tracks = Vec::new();
        for item in rows {
            let (artist_col, payload) = item?;
            if artist_match(&artist_col, artist_name) {
                tracks.push(serde_json::from_str(&payload)?);
            }
        }
        Ok(tracks)
    }

    /// 获取全部本地镜像曲目。
    pub fn list_tracks(&self) -> TfResult<Vec<Track>> {
        let mut stmt = self
            .conn
            .prepare(
                "SELECT payload_json FROM tracks ORDER BY album, disc_number, track_number, title",
            )
            .or_else(|_| {
                self.conn
                    .prepare("SELECT payload_json FROM tracks ORDER BY album, title")
            })?;
        let rows = stmt.query_map([], |row| row.get::<_, String>(0))?;
        let mut tracks = Vec::new();
        for item in rows {
            tracks.push(serde_json::from_str(&item?)?);
        }
        Ok(tracks)
    }

    /// 按 ID 获取单首曲目。
    pub fn get_track(&self, track_id: &str) -> TfResult<Option<Track>> {
        self.payload_by_id("SELECT payload_json FROM tracks WHERE id = ?1", track_id)
    }

    pub fn get_album(&self, album_id: &str) -> TfResult<Option<Album>> {
        self.payload_by_id("SELECT payload_json FROM albums WHERE id = ?1", album_id)
    }

    pub fn get_artist(&self, artist_id: &str) -> TfResult<Option<Artist>> {
        self.payload_by_id("SELECT payload_json FROM artists WHERE id = ?1", artist_id)
    }

    pub(crate) fn raw_entity(&self, kind: PageKind, id: &str) -> TfResult<Option<Box<RawValue>>> {
        self.payload_by_id(
            match kind {
                PageKind::Tracks => "SELECT payload_json FROM tracks WHERE id = ?1",
                PageKind::Albums => "SELECT payload_json FROM albums WHERE id = ?1",
                PageKind::Artists => "SELECT payload_json FROM artists WHERE id = ?1",
            },
            id,
        )
    }

    pub(crate) fn raw_tracks_by_ids(&self, ids: &[String]) -> TfResult<Vec<Box<RawValue>>> {
        let mut stmt = self.conn.prepare_cached(
            "SELECT tracks.payload_json
             FROM json_each(?1) AS requested JOIN tracks ON tracks.id = requested.value
             ORDER BY requested.key",
        )?;
        let rows = stmt.query_map([serde_json::to_string(ids)?], |row| row.get(0))?;
        read_raw_payloads(rows)
    }

    pub(crate) fn random_shelf(
        &self,
        previous_tracks: &[String],
        previous_albums: &[String],
    ) -> TfResult<LibraryShelf> {
        let snapshot = self.conn.unchecked_transaction()?;
        let tracks = self.draw_payloads("tracks", 12, previous_tracks)?;
        let albums = self.draw_payloads("albums", 24, previous_albums)?;
        snapshot.commit()?;
        Ok(LibraryShelf { tracks, albums })
    }

    fn draw_payloads(
        &self,
        table: &str,
        limit: usize,
        previous: &[String],
    ) -> TfResult<Vec<Box<RawValue>>> {
        let sql = format!(
            "WITH drawn AS MATERIALIZED (
                 SELECT rowid AS slot, id IN (SELECT value FROM json_each(?1)) AS seen,
                        random() AS draw
                 FROM {table}
                 ORDER BY seen, draw LIMIT ?2
             )
             SELECT item.payload_json FROM drawn JOIN {table} AS item ON item.rowid = drawn.slot
             ORDER BY drawn.seen, drawn.draw"
        );
        let previous = &previous[..previous.len().min(limit)];
        let mut stmt = self.conn.prepare_cached(&sql)?;
        let rows = stmt.query_map(params![serde_json::to_string(previous)?, limit], |row| {
            row.get(0)
        })?;
        read_raw_payloads(rows)
    }

    pub(crate) fn raw_albums_by_ids(&self, ids: &[String]) -> TfResult<Vec<Box<RawValue>>> {
        let transaction = self.conn.unchecked_transaction()?;
        let mut found = Vec::new();
        let mut seen = HashSet::new();
        for id in ids {
            if seen.insert(id) {
                if let Some(album) = self.raw_entity(PageKind::Albums, id)? {
                    found.push(album);
                }
            }
        }
        transaction.commit()?;
        Ok(found)
    }

    pub(crate) fn favorite_tracks(&self, limit: usize) -> TfResult<Vec<Box<RawValue>>> {
        let mut stmt = self.conn.prepare_cached(
            "SELECT payload_json FROM tracks WHERE json_extract(payload_json, '$.is_favorite') = 1
             ORDER BY added_ms DESC, id DESC LIMIT ?1",
        )?;
        let sql_limit = if limit == 0 {
            -1
        } else {
            limit.min(i64::MAX as usize) as i64
        };
        let rows = stmt.query_map([sql_limit], |row| row.get(0))?;
        read_raw_payloads(rows)
    }

    pub(crate) fn set_favorite(&self, id: &str, enabled: bool) -> TfResult<()> {
        self.conn.execute(
            "UPDATE tracks SET payload_json = json_set(payload_json, '$.is_favorite', json(?2)) WHERE id = ?1",
            params![id, if enabled { "true" } else { "false" }],
        )?;
        Ok(())
    }

    fn payload_by_id<T: serde::de::DeserializeOwned>(
        &self,
        sql: &str,
        id: &str,
    ) -> TfResult<Option<T>> {
        let mut stmt = self.conn.prepare_cached(sql)?;
        let payload: Option<String> = stmt.query_row(params![id], |row| row.get(0)).optional()?;
        match payload {
            Some(raw) => Ok(Some(serde_json::from_str(&raw)?)),
            None => Ok(None),
        }
    }

    /// 获取全部专辑。
    pub fn list_albums(&self) -> TfResult<Vec<Album>> {
        let mut stmt = self
            .conn
            .prepare("SELECT payload_json FROM albums ORDER BY title")?;
        let rows = stmt.query_map([], |row| row.get::<_, String>(0))?;
        let mut albums = Vec::new();
        for item in rows {
            albums.push(serde_json::from_str(&item?)?);
        }
        Ok(albums)
    }

    /// 获取全部歌手。
    pub fn list_artists(&self) -> TfResult<Vec<Artist>> {
        let mut stmt = self
            .conn
            .prepare("SELECT payload_json FROM artists ORDER BY name")?;
        let rows = stmt.query_map([], |row| row.get::<_, String>(0))?;
        let mut artists = Vec::new();
        for item in rows {
            artists.push(serde_json::from_str(&item?)?);
        }
        Ok(artists)
    }

    /// 获取全部歌单。
    pub fn list_playlists(&self) -> TfResult<Vec<Playlist>> {
        let mut stmt = self
            .conn
            .prepare("SELECT payload_json FROM playlists ORDER BY name")?;
        let rows = stmt.query_map([], |row| row.get::<_, String>(0))?;
        let mut playlists = Vec::new();
        for item in rows {
            playlists.push(serde_json::from_str(&item?)?);
        }
        Ok(playlists)
    }

    /// 更新本地镜像中的歌单播放进度记忆。
    pub fn update_playlist_progress(&self, progress: &PlaylistProgress) -> TfResult<()> {
        let existing: Option<String> = self
            .conn
            .query_row(
                "SELECT payload_json FROM playlists WHERE id = ?1",
                params![progress.playlist_id],
                |row| row.get(0),
            )
            .optional()?;
        if let Some(raw) = existing {
            let mut playlist: Playlist = serde_json::from_str(&raw)?;
            playlist.progress = Some(progress.clone());
            playlist.updated_at_ms = progress.updated_at_ms;
            let updated = serde_json::to_string(&playlist)?;
            self.conn.execute(
                "UPDATE playlists SET payload_json = ?1 WHERE id = ?2",
                params![updated, progress.playlist_id],
            )?;
        }
        Ok(())
    }

    /// 离线全文 + 汉字拼音 + 首字母秒搜，并按相关性排序。
    ///
    /// 支持示例：`"夜曲"`、`"yequ"`、`"yq"`、`"周杰伦"`、`"zjl"`、`"夜渡"`、`"ydsq"`。
    pub fn search_tracks(&self, query: &str, limit: usize) -> TfResult<Vec<SearchHit>> {
        let matches = self.rank_track_ids(query, limit)?;
        let mut results = Vec::with_capacity(matches.len());
        for (id, score, reason) in matches {
            if let Some(track) = self.get_track(&id)? {
                results.push(SearchHit {
                    track,
                    score,
                    match_reason: reason.to_owned(),
                });
            }
        }
        Ok(results)
    }

    pub(crate) fn search_payloads(
        &self,
        query: &str,
        limit: usize,
    ) -> TfResult<Vec<Box<RawValue>>> {
        let matches = self.rank_track_ids(query, limit)?;
        let mut results = Vec::with_capacity(matches.len());
        for (id, _, _) in matches {
            if let Some(raw) = self.raw_entity(PageKind::Tracks, &id)? {
                results.push(raw);
            }
        }
        Ok(results)
    }

    fn rank_track_ids(
        &self,
        query: &str,
        limit: usize,
    ) -> TfResult<Vec<(String, i32, &'static str)>> {
        let trimmed = query.trim();
        if trimmed.is_empty() {
            return Ok(Vec::new());
        }

        let q_simplified = to_simplified(trimmed);
        let q_lower = q_simplified.to_lowercase();
        let q_compact: String = q_lower.chars().filter(|c| !c.is_whitespace()).collect();
        let q_py = if q_compact
            .chars()
            .any(|ch| is_han(ch) && char_to_pinyin(ch).is_none())
        {
            String::new()
        } else {
            to_pinyin_full(&q_simplified)
        };
        let indexed_text = q_compact.chars().take(3).count() == 3 && !q_compact.contains('\0');
        let indexed_pinyin = q_py.chars().take(3).count() == 3 && !q_py.contains('\0');
        let (sql, needle, pinyin) = if !indexed_text && q_compact.chars().all(is_han) {
            (
                "SELECT title_lower, artist_lower, album_lower, title_py, title_init,
                        artist_py, artist_init, album_py, album_init, title, id
                 FROM tracks
                 WHERE id IN (SELECT track_id FROM track_short_terms WHERE gram = ?1)
                    OR rowid IN (SELECT rowid FROM tracks_trigram WHERE ?2 IS NOT NULL AND tracks_trigram MATCH ?2)",
                q_compact.clone(),
                indexed_pinyin
                    .then(|| format!("{{title_py artist_py album_py}} : {}", fts_phrase(&q_py))),
            )
        } else if indexed_text && (q_py.is_empty() || indexed_pinyin) {
            let mut expression = format!(
                "{{title_lower artist_lower album_lower title_init artist_init album_init}} : {}",
                fts_phrase(&q_compact)
            );
            if indexed_pinyin {
                expression.push_str(" OR {title_py artist_py album_py} : ");
                expression.push_str(&fts_phrase(&q_py));
            }
            (
                "SELECT title_lower, artist_lower, album_lower, title_py, title_init,
                        artist_py, artist_init, album_py, album_init, title, id
                 FROM tracks
                 WHERE rowid IN (SELECT rowid FROM tracks_trigram WHERE tracks_trigram MATCH ?1)
                   AND ?2 IS NULL",
                expression,
                None,
            )
        } else {
            (
                r"SELECT title_lower, artist_lower, album_lower, title_py, title_init,
                         artist_py, artist_init, album_py, album_init, title, id
                  FROM tracks
                  WHERE title_lower LIKE ?1 ESCAPE '\' OR artist_lower LIKE ?1 ESCAPE '\'
                     OR album_lower LIKE ?1 ESCAPE '\' OR title_init LIKE ?1 ESCAPE '\'
                     OR artist_init LIKE ?1 ESCAPE '\' OR album_init LIKE ?1 ESCAPE '\'
                     OR title_py LIKE ?2 ESCAPE '\' OR artist_py LIKE ?2 ESCAPE '\'
                     OR album_py LIKE ?2 ESCAPE '\'",
                like_contains(&q_compact),
                (!q_py.is_empty()).then(|| like_contains(&q_py)),
            )
        };
        let mut stmt = self.conn.prepare_cached(sql)?;
        let mut rows = stmt.query(params![needle, pinyin])?;

        let mut hits = Vec::new();
        while let Some(row) = rows.next()? {
            let field = |index| -> TfResult<&str> {
                row.get_ref(index)?.as_str().map_err(|error| {
                    rusqlite::Error::FromSqlConversionFailure(
                        index,
                        rusqlite::types::Type::Text,
                        Box::new(error),
                    )
                    .into()
                })
            };
            let (score, reason) = score_candidate(
                &q_compact,
                &q_py,
                field(0)?,
                field(1)?,
                field(2)?,
                field(3)?,
                field(4)?,
                field(5)?,
                field(6)?,
                field(7)?,
                field(8)?,
            );

            if score > 0 {
                hits.push((score, field(9)?.to_owned(), field(10)?.to_owned(), reason));
            }
        }

        let compare = |a: &(i32, String, String, &'static str),
                       b: &(i32, String, String, &'static str)| {
            b.0.cmp(&a.0)
                .then_with(|| a.1.cmp(&b.1))
                .then_with(|| a.2.cmp(&b.2))
        };
        let limit = limit.max(1);
        if hits.len() > limit {
            hits.select_nth_unstable_by(limit, compare);
            hits.truncate(limit);
        }
        hits.sort_unstable_by(compare);
        Ok(hits
            .into_iter()
            .map(|(score, _, id, reason)| (id, score, reason))
            .collect())
    }
}

fn fts_phrase(value: &str) -> String {
    format!("\"{}\"", value.replace('"', "\"\""))
}

fn is_han(ch: char) -> bool {
    matches!(ch as u32, 0x3400..=0x4dbf | 0x4e00..=0x9fff | 0xf900..=0xfaff | 0x20000..=0x323af)
}

fn index_short_terms<'a>(
    conn: &Connection,
    id: &str,
    fields: impl IntoIterator<Item = &'a str>,
) -> TfResult<()> {
    let mut terms = HashSet::new();
    for field in fields {
        let mut prior = None;
        for ch in field.chars() {
            if is_han(ch) {
                terms.insert(ch.to_string());
                if let Some(previous) = prior {
                    let mut term = String::new();
                    term.push(previous);
                    term.push(ch);
                    terms.insert(term);
                }
                prior = Some(ch);
            } else {
                prior = None;
            }
        }
    }
    let mut insert = conn.prepare_cached(
        "INSERT OR IGNORE INTO track_short_terms (gram, track_id) VALUES (?1, ?2)",
    )?;
    for term in terms {
        insert.execute(params![term, id])?;
    }
    Ok(())
}

fn like_contains(value: &str) -> String {
    let mut pattern = String::from("%");
    for ch in value.chars() {
        if matches!(ch, '%' | '_' | '\\') {
            pattern.push('\\');
        }
        pattern.push(ch);
    }
    pattern.push('%');
    pattern
}

#[allow(clippy::too_many_arguments)]
fn score_candidate(
    q: &str,
    q_py: &str,
    title_l: &str,
    artist_l: &str,
    album_l: &str,
    title_py: &str,
    title_init: &str,
    artist_py: &str,
    artist_init: &str,
    album_py: &str,
    album_init: &str,
) -> (i32, &'static str) {
    if title_l == q {
        return (1000, "title_exact");
    }
    if title_l.starts_with(q) {
        return (920, "title_prefix");
    }
    if !q_py.is_empty() && title_py == q_py {
        return (880, "title_pinyin_exact");
    }
    if title_init == q {
        return (860, "title_initials_exact");
    }
    if artist_l == q {
        return (840, "artist_exact");
    }
    if !q_py.is_empty() && artist_py == q_py {
        return (820, "artist_pinyin_exact");
    }
    if artist_init == q {
        return (800, "artist_initials_exact");
    }
    if title_l.contains(q) {
        return (760, "title_contains");
    }
    if !q_py.is_empty() && title_py.starts_with(q_py) {
        return (720, "title_pinyin_prefix");
    }
    if title_init.starts_with(q) {
        return (700, "title_initials_prefix");
    }
    if artist_l.contains(q)
        || (!q_py.is_empty() && artist_py.contains(q_py))
        || artist_init.contains(q)
    {
        return (640, "artist_match");
    }
    if album_l.contains(q)
        || (!q_py.is_empty() && album_py.contains(q_py))
        || album_init.contains(q)
    {
        return (540, "album_match");
    }
    if (!q_py.is_empty() && title_py.contains(q_py)) || title_init.contains(q) {
        return (500, "title_pinyin_contains");
    }
    (0, "none")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn short_han_and_trigram_indices_follow_updates_and_deletes() {
        let mut store = LibraryStore::open_in_memory().unwrap();
        let mut delta = LibrarySyncDelta {
            upsert_tracks: vec![
                sample_track("10", "晴天", "虚构歌手", "示例专辑"),
                sample_track("20", "稻香之夜", "虚构歌手", "示例专辑"),
                sample_track("30", "龘山", "虚构歌手", "示例专辑"),
            ],
            ..Default::default()
        };
        store.apply_sync_delta(&delta).unwrap();
        for (query, id) in [
            ("晴", "10"),
            ("晴天", "10"),
            ("稻香", "20"),
            ("香之夜", "20"),
            ("龘", "30"),
        ] {
            assert_eq!(store.search_tracks(query, 10).unwrap()[0].track.id, id);
        }
        delta.upsert_tracks = vec![sample_track("10", "落雨", "虚构歌手", "示例专辑")];
        delta.delete_track_ids = vec!["20".to_owned()];
        store.apply_sync_delta(&delta).unwrap();
        assert!(store.search_tracks("晴天", 10).unwrap().is_empty());
        assert!(store.search_tracks("香之夜", 10).unwrap().is_empty());
        assert_eq!(store.search_tracks("落雨", 10).unwrap()[0].track.id, "10");
    }

    #[test]
    fn partial_transliteration_does_not_match_unrelated_titles() {
        let mut store = LibraryStore::open_in_memory().unwrap();
        let track = sample_track("10", "晴龘麤", "甲", "");
        let unrelated = sample_track("20", "晴天", "乙", "");
        store
            .apply_sync_delta(&LibrarySyncDelta {
                upsert_tracks: vec![track, unrelated],
                ..Default::default()
            })
            .unwrap();
        let matches = store.search_tracks("晴龘麤", 20).unwrap();
        assert_eq!(
            matches
                .iter()
                .map(|hit| hit.track.id.as_str())
                .collect::<Vec<_>>(),
            ["10"]
        );
        assert_eq!(
            store.search_tracks("qingtian", 20).unwrap()[0].track.id,
            "20"
        );
    }

    fn sample_track(id: &str, title: &str, artist: &str, album: &str) -> Track {
        Track {
            id: id.to_string(),
            title: title.to_string(),
            artist: artist.to_string(),
            artist_id: format!("art-{}", artist),
            album: album.to_string(),
            album_id: format!("alb-{}", album),
            duration_ms: 218_000,
            track_number: 1,
            disc_number: 1,
            year: Some(2005),
            codec: "FLAC".to_string(),
            bitrate_kbps: 980,
            sample_rate: 44100,
            bit_depth: 16,
            channels: 2,
            cover_url: None,
            cover_palette: None,
            replay_gain_track_db: Some(-6.2),
            replay_gain_album_db: Some(-6.0),
            replay_gain_peak: Some(0.95),
            is_instrumental: false,
            is_favorite: false,
            style_tag: None,
            ..Default::default()
        }
    }

    #[test]
    fn incremental_sync_and_offline_pinyin_search() {
        let mut store = LibraryStore::open_in_memory().unwrap();
        let delta1 = LibrarySyncDelta {
            library_version: 10,
            latest_version: 10,
            full_reset: true,
            has_more: false,
            next_cursor: 0,
            catalog_tag: "cat-v1".to_string(),
            upsert_tracks: vec![
                sample_track("t1", "夜曲", "周杰伦", "十一月的萧邦"),
                sample_track("t2", "晴天", "周杰伦", "叶惠美"),
                sample_track("t3", "夜渡深青", "苏墨白", "海风电台"),
            ],
            delete_track_ids: vec![],
            upsert_albums: vec![],
            delete_album_ids: vec![],
            upsert_artists: vec![],
            delete_artist_ids: vec![],
            upsert_playlists: vec![],
            delete_playlist_ids: vec![],
        };
        store.apply_sync_delta(&delta1).unwrap();
        assert_eq!(store.library_version().unwrap(), 10);

        // 汉字精确搜索
        let hits = store.search_tracks("夜曲", 10).unwrap();
        assert_eq!(hits[0].track.id, "t1");
        assert_eq!(hits[0].match_reason, "title_exact");

        // 全拼搜索
        let hits_py = store.search_tracks("yequ", 10).unwrap();
        assert_eq!(hits_py[0].track.id, "t1");

        // 首字母搜索
        let hits_init = store.search_tracks("yq", 10).unwrap();
        assert_eq!(hits_init[0].track.id, "t1");

        // 歌手首字母搜索
        let hits_zjl = store.search_tracks("zjl", 10).unwrap();
        assert_eq!(hits_zjl.len(), 2);

        // 增量删除与版本号推进
        let delta2 = LibrarySyncDelta {
            library_version: 11,
            latest_version: 11,
            full_reset: false,
            has_more: false,
            next_cursor: 0,
            catalog_tag: String::new(),
            upsert_tracks: vec![],
            delete_track_ids: vec!["t2".to_string()],
            upsert_albums: vec![],
            delete_album_ids: vec![],
            upsert_artists: vec![],
            delete_artist_ids: vec![],
            upsert_playlists: vec![],
            delete_playlist_ids: vec![],
        };
        store.apply_sync_delta(&delta2).unwrap();
        assert_eq!(store.library_version().unwrap(), 11);
        assert_eq!(store.search_tracks("zjl", 10).unwrap().len(), 1);
    }

    #[test]
    fn multipage_sync_preserves_catalog_and_matches_traditional_artists() {
        let mut store = LibraryStore::open_in_memory().unwrap();
        let page1 = LibrarySyncDelta {
            library_version: 20,
            full_reset: true,
            has_more: true,
            next_cursor: 100,
            catalog_tag: "tag-20".to_string(),
            upsert_tracks: vec![sample_track("1", "富士山下", "陳奕迅", "What's Going On")],
            upsert_artists: vec![
                Artist {
                    name: "陈奕迅".into(),
                    track_count: 1,
                    album_count: 1,
                    ..Default::default()
                },
                Artist {
                    name: "周杰伦".into(),
                    track_count: 1,
                    album_count: 1,
                    ..Default::default()
                },
            ],
            upsert_albums: vec![Album {
                id: "alb-1".into(),
                title: "What's Going On".into(),
                artist: "陳奕迅".into(),
                track_count: 1,
                added_ms: 1000,
                ..Default::default()
            }],
            ..Default::default()
        };
        store.apply_sync_page(&page1, true).unwrap();
        // 分页未完前版本号不推进
        assert_eq!(store.library_version().unwrap(), 0);
        // 两位无 id 的歌手不会撞空主键
        assert_eq!(store.list_artists().unwrap().len(), 2);

        let page2 = LibrarySyncDelta {
            library_version: 20,
            full_reset: true,
            has_more: false,
            next_cursor: 0,
            catalog_tag: String::new(),
            upsert_tracks: vec![sample_track("2", "屋顶", "周杰倫 / 溫嵐", "叶惠美")],
            ..Default::default()
        };
        store.apply_sync_page(&page2, false).unwrap();
        assert_eq!(store.library_version().unwrap(), 20);
        assert_eq!(store.stats().unwrap().track_count, 2);
        assert_eq!(store.stats().unwrap().artist_count, 2);
        assert_eq!(store.stats().unwrap().album_count, 1);

        // 繁简互搜与合唱歌手匹配
        assert_eq!(store.tracks_by_artist("陈奕迅").unwrap().len(), 1);
        assert_eq!(store.tracks_by_artist("温岚").unwrap().len(), 1);
        assert_eq!(store.search_tracks("陈奕迅", 10).unwrap().len(), 1);
        assert_eq!(store.search_tracks("屋頂", 10).unwrap().len(), 1);
    }
}
