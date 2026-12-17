//! 全端唯一的音频缓存与离线下载池（SQLite 元数据索引 + 本地磁盘落盘）。
//!
//! 能力清单：
//! - 边听边存与整文件离线下载共享同一缓存池（杜绝移动端双份缓存）
//! - HTTP Range 断点续传与 ETag 变更校验
//! - 容量上限配置与 LRU 自动淘汰（严格保护显式下载/固定的专辑与歌单曲目）
//! - 仅 Wi-Fi 下载无损策略与离线下载队列状态机

use std::fs::{self, File, OpenOptions};
use std::io::{Read, Seek, SeekFrom, Write};
use std::path::{Path, PathBuf};
use std::time::{SystemTime, UNIX_EPOCH};

use rusqlite::{params, Connection, OptionalExtension};

use crate::error::{TfError, TfResult};
use crate::models::{AudioQuality, DownloadStatus, DownloadTask, NetworkTransport};

/// 缓存池策略配置。
#[derive(Debug, Clone)]
pub struct CacheConfig {
    /// 缓存目录根路径。
    pub root_dir: PathBuf,
    /// 最大缓存占用字节数（超过后按 LRU 淘汰非显式固定条目）。
    pub max_bytes: u64,
    /// 是否限制仅 Wi-Fi/有线网才允许下载原音无损。
    pub wifi_only_lossless: bool,
}

/// 缓存池单条元数据记录。
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct CacheEntry {
    pub cache_key: String,
    pub track_id: String,
    pub quality: AudioQuality,
    pub file_path: PathBuf,
    pub bytes_cached: u64,
    pub total_bytes: Option<u64>,
    pub etag: Option<String>,
    pub is_complete: bool,
    pub is_explicit_pin: bool,
    pub last_accessed_ms: u64,
}

/// Range 分片拉取回调接口（便于与 `TrackFerryClient` 和单元测试无缝衔接）。
pub trait RangeFetcher {
    fn fetch_range(
        &self,
        track_id: &str,
        quality: AudioQuality,
        start_byte: u64,
        end_byte: Option<u64>,
        if_range_etag: Option<&str>,
    ) -> TfResult<(Vec<u8>, Option<u64>, Option<String>)>;
}

/// 音频缓存与离线下载池。
pub struct AudioCachePool {
    config: CacheConfig,
    conn: Connection,
}

impl AudioCachePool {
    /// 打开或初始化音频缓存池。
    pub fn open(config: CacheConfig) -> TfResult<Self> {
        fs::create_dir_all(&config.root_dir)?;
        let db_path = config.root_dir.join("cache_index.sqlite3");
        let conn = Connection::open(db_path)?;
        let pool = Self { config, conn };
        pool.init_schema()?;
        Ok(pool)
    }

    fn init_schema(&self) -> TfResult<()> {
        self.conn.execute_batch(
            r#"
            PRAGMA journal_mode = WAL;
            CREATE TABLE IF NOT EXISTS cache_entries (
                cache_key TEXT PRIMARY KEY,
                track_id TEXT NOT NULL,
                quality TEXT NOT NULL,
                file_name TEXT NOT NULL,
                bytes_cached INTEGER NOT NULL,
                total_bytes INTEGER,
                etag TEXT,
                is_complete INTEGER NOT NULL,
                is_explicit_pin INTEGER NOT NULL,
                last_accessed_ms INTEGER NOT NULL
            );

            CREATE TABLE IF NOT EXISTS download_tasks (
                task_id TEXT PRIMARY KEY,
                track_id TEXT NOT NULL,
                quality TEXT NOT NULL,
                status TEXT NOT NULL,
                bytes_downloaded INTEGER NOT NULL,
                total_bytes INTEGER,
                etag TEXT,
                is_explicit_pin INTEGER NOT NULL,
                error_message TEXT,
                updated_at_ms INTEGER NOT NULL
            );
            "#,
        )?;
        Ok(())
    }

    /// 构造缓存主键（按曲目 ID 与音质档位隔离）。
    pub fn cache_key(track_id: &str, quality: AudioQuality) -> String {
        format!("{}__{}", track_id, quality.as_query_value())
    }

    /// 查询缓存元数据并刷新 LRU 访问时间。
    pub fn lookup(&self, track_id: &str, quality: AudioQuality) -> TfResult<Option<CacheEntry>> {
        let key = Self::cache_key(track_id, quality);
        let row = self
            .conn
            .query_row(
                r#"
                SELECT cache_key, track_id, quality, file_name, bytes_cached, total_bytes,
                       etag, is_complete, is_explicit_pin, last_accessed_ms
                FROM cache_entries WHERE cache_key = ?1
                "#,
                params![key],
                |r| {
                    let q_str: String = r.get(2)?;
                    let file_name: String = r.get(3)?;
                    Ok(CacheEntry {
                        cache_key: r.get(0)?,
                        track_id: r.get(1)?,
                        quality: parse_quality(&q_str),
                        file_path: self.config.root_dir.join(file_name),
                        bytes_cached: r.get::<_, i64>(4)? as u64,
                        total_bytes: r.get::<_, Option<i64>>(5)?.map(|v| v as u64),
                        etag: r.get(6)?,
                        is_complete: r.get::<_, i64>(7)? != 0,
                        is_explicit_pin: r.get::<_, i64>(8)? != 0,
                        last_accessed_ms: r.get::<_, i64>(9)? as u64,
                    })
                },
            )
            .optional()?;

        if let Some(ref entry) = row {
            let now = now_ms();
            self.conn.execute(
                "UPDATE cache_entries SET last_accessed_ms = ?1 WHERE cache_key = ?2",
                params![now as i64, entry.cache_key],
            )?;
        }
        Ok(row)
    }

    /// 边听边存：向本地缓存文件指定偏移写入音频分片。
    pub fn write_stream_chunk(
        &self,
        track_id: &str,
        quality: AudioQuality,
        offset: u64,
        data: &[u8],
        total_bytes: Option<u64>,
        etag: Option<&str>,
        is_explicit_pin: bool,
    ) -> TfResult<CacheEntry> {
        let key = Self::cache_key(track_id, quality);
        let file_name = format!("{}.bin", sanitize_filename(&key));
        let path = self.config.root_dir.join(&file_name);

        // 检查 ETag 是否发生变更，变更则重置旧分片
        if let Some(existing) = self.lookup(track_id, quality)? {
            if let (Some(old_tag), Some(new_tag)) = (existing.etag.as_deref(), etag) {
                if old_tag != new_tag {
                    let _ = fs::remove_file(&path);
                }
            }
        }

        let mut file = OpenOptions::new()
            .create(true)
            .read(true)
            .write(true)
            .open(&path)?;
        file.seek(SeekFrom::Start(offset))?;
        file.write_all(data)?;
        file.flush()?;

        let file_len = file.metadata()?.len();
        let is_complete = total_bytes.map(|t| file_len >= t && t > 0).unwrap_or(false);
        let now = now_ms();

        self.conn.execute(
            r#"
            INSERT INTO cache_entries (
                cache_key, track_id, quality, file_name, bytes_cached, total_bytes,
                etag, is_complete, is_explicit_pin, last_accessed_ms
            ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10)
            ON CONFLICT(cache_key) DO UPDATE SET
                bytes_cached = excluded.bytes_cached,
                total_bytes = COALESCE(excluded.total_bytes, cache_entries.total_bytes),
                etag = COALESCE(excluded.etag, cache_entries.etag),
                is_complete = excluded.is_complete,
                is_explicit_pin = MAX(cache_entries.is_explicit_pin, excluded.is_explicit_pin),
                last_accessed_ms = excluded.last_accessed_ms
            "#,
            params![
                key,
                track_id,
                quality.as_query_value(),
                file_name,
                file_len as i64,
                total_bytes.map(|v| v as i64),
                etag,
                if is_complete { 1 } else { 0 },
                if is_explicit_pin { 1 } else { 0 },
                now as i64,
            ],
        )?;

        let entry = self
            .lookup(track_id, quality)?
            .ok_or_else(|| TfError::Internal("缓存写入后元数据缺失".to_string()))?;
        self.evict_lru_if_needed()?;
        Ok(entry)
    }

    /// 读取本地缓存中指定区间字节（供播放器 DataSource 直接零重复缓存读取）。
    pub fn read_cached_range(
        &self,
        track_id: &str,
        quality: AudioQuality,
        offset: u64,
        len: usize,
    ) -> TfResult<Option<Vec<u8>>> {
        let Some(entry) = self.lookup(track_id, quality)? else {
            return Ok(None);
        };
        if !entry.file_path.exists() || offset >= entry.bytes_cached {
            return Ok(None);
        }
        let mut f = File::open(&entry.file_path)?;
        f.seek(SeekFrom::Start(offset))?;
        let to_read = len.min((entry.bytes_cached - offset) as usize);
        let mut buf = vec![0u8; to_read];
        f.read_exact(&mut buf)?;
        Ok(Some(buf))
    }

    /// 将曲目加入离线下载队列（支持显式固定保护，不受 LRU 淘汰）。
    pub fn enqueue_download(
        &self,
        track_id: &str,
        quality: AudioQuality,
        is_explicit_pin: bool,
        transport: NetworkTransport,
    ) -> TfResult<DownloadTask> {
        if self.config.wifi_only_lossless
            && quality.is_lossless()
            && !transport.is_unmetered_local()
        {
            return Err(TfError::PolicyRestricted(
                "已开启仅 Wi-Fi 下载无损，当前蜂窝网络不允许下载原音".to_string(),
            ));
        }

        let task_id = format!("dl-{}", Self::cache_key(track_id, quality));
        let now = now_ms();
        let existing_bytes = self
            .lookup(track_id, quality)?
            .map(|e| e.bytes_cached)
            .unwrap_or(0);

        let task = DownloadTask {
            task_id: task_id.clone(),
            track_id: track_id.to_string(),
            quality,
            status: DownloadStatus::Pending,
            bytes_downloaded: existing_bytes,
            total_bytes: None,
            etag: None,
            is_explicit_pin,
            error_message: None,
            updated_at_ms: now,
        };

        self.conn.execute(
            r#"
            INSERT INTO download_tasks (
                task_id, track_id, quality, status, bytes_downloaded, total_bytes,
                etag, is_explicit_pin, error_message, updated_at_ms
            ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10)
            ON CONFLICT(task_id) DO UPDATE SET
                status = excluded.status,
                is_explicit_pin = MAX(download_tasks.is_explicit_pin, excluded.is_explicit_pin),
                error_message = NULL,
                updated_at_ms = excluded.updated_at_ms
            "#,
            params![
                task.task_id,
                task.track_id,
                task.quality.as_query_value(),
                status_to_str(task.status),
                task.bytes_downloaded as i64,
                task.total_bytes.map(|v| v as i64),
                task.etag,
                if task.is_explicit_pin { 1 } else { 0 },
                task.error_message,
                task.updated_at_ms as i64,
            ],
        )?;
        Ok(task)
    }

    /// 使用 HTTP Range 断点续传执行单次下载任务（自动从已有字节续传并校验 ETag）。
    pub fn execute_download_with_resume<F: RangeFetcher>(
        &self,
        track_id: &str,
        quality: AudioQuality,
        transport: NetworkTransport,
        chunk_size: u64,
        fetcher: &F,
    ) -> TfResult<DownloadTask> {
        if self.config.wifi_only_lossless
            && quality.is_lossless()
            && !transport.is_unmetered_local()
        {
            return Err(TfError::PolicyRestricted(
                "仅 Wi-Fi 下载无损策略拦截了本次下载".to_string(),
            ));
        }

        let task_id = format!("dl-{}", Self::cache_key(track_id, quality));
        let mut offset = self
            .lookup(track_id, quality)?
            .map(|e| e.bytes_cached)
            .unwrap_or(0);
        let mut known_etag = self.lookup(track_id, quality)?.and_then(|e| e.etag);
        let mut total_bytes = self.lookup(track_id, quality)?.and_then(|e| e.total_bytes);

        loop {
            let end_byte = Some(offset + chunk_size.max(1) - 1);
            let (chunk, server_total, server_etag) =
                fetcher.fetch_range(track_id, quality, offset, end_byte, known_etag.as_deref())?;

            // 若 ETag 发生变更则从 0 重新下载
            if let (Some(old), Some(new_tag)) = (known_etag.as_deref(), server_etag.as_deref()) {
                if old != new_tag {
                    offset = 0;
                    known_etag = Some(new_tag.to_string());
                    continue;
                }
            }
            if known_etag.is_none() {
                known_etag = server_etag.clone();
            }
            if let Some(t) = server_total {
                total_bytes = Some(t);
            }

            if chunk.is_empty() {
                break;
            }

            let entry = self.write_stream_chunk(
                track_id,
                quality,
                offset,
                &chunk,
                total_bytes,
                known_etag.as_deref(),
                true,
            )?;
            offset = entry.bytes_cached;

            if entry.is_complete || total_bytes.map(|t| offset >= t).unwrap_or(true) {
                break;
            }
        }

        let now = now_ms();
        let task = DownloadTask {
            task_id: task_id.clone(),
            track_id: track_id.to_string(),
            quality,
            status: DownloadStatus::Completed,
            bytes_downloaded: offset,
            total_bytes,
            etag: known_etag,
            is_explicit_pin: true,
            error_message: None,
            updated_at_ms: now,
        };
        self.conn.execute(
            r#"
            INSERT INTO download_tasks (
                task_id, track_id, quality, status, bytes_downloaded, total_bytes,
                etag, is_explicit_pin, error_message, updated_at_ms
            ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, 1, NULL, ?8)
            ON CONFLICT(task_id) DO UPDATE SET
                status = excluded.status,
                bytes_downloaded = excluded.bytes_downloaded,
                total_bytes = excluded.total_bytes,
                etag = excluded.etag,
                updated_at_ms = excluded.updated_at_ms
            "#,
            params![
                task.task_id,
                task.track_id,
                task.quality.as_query_value(),
                status_to_str(task.status),
                task.bytes_downloaded as i64,
                task.total_bytes.map(|v| v as i64),
                task.etag,
                task.updated_at_ms as i64,
            ],
        )?;
        Ok(task)
    }

    /// 列出全部下载任务。
    pub fn list_download_tasks(&self) -> TfResult<Vec<DownloadTask>> {
        let mut stmt = self.conn.prepare(
            "SELECT task_id, track_id, quality, status, bytes_downloaded, total_bytes, etag, is_explicit_pin, error_message, updated_at_ms FROM download_tasks ORDER BY updated_at_ms DESC",
        )?;
        let rows = stmt.query_map([], |r| {
            let q: String = r.get(2)?;
            let st: String = r.get(3)?;
            Ok(DownloadTask {
                task_id: r.get(0)?,
                track_id: r.get(1)?,
                quality: parse_quality(&q),
                status: str_to_status(&st),
                bytes_downloaded: r.get::<_, i64>(4)? as u64,
                total_bytes: r.get::<_, Option<i64>>(5)?.map(|v| v as u64),
                etag: r.get(6)?,
                is_explicit_pin: r.get::<_, i64>(7)? != 0,
                error_message: r.get(8)?,
                updated_at_ms: r.get::<_, i64>(9)? as u64,
            })
        })?;
        let mut out = Vec::new();
        for item in rows {
            out.push(item?);
        }
        Ok(out)
    }

    /// 返回当前缓存总字节数。
    pub fn total_cached_bytes(&self) -> TfResult<u64> {
        let total: i64 = self.conn.query_row(
            "SELECT COALESCE(SUM(bytes_cached), 0) FROM cache_entries",
            [],
            |r| r.get(0),
        )?;
        Ok(total.max(0) as u64)
    }

    /// 当总占用超过 `max_bytes` 时，按 LRU 顺序淘汰未显式固定（`is_explicit_pin = 0`）的条目。
    pub fn evict_lru_if_needed(&self) -> TfResult<usize> {
        let mut total = self.total_cached_bytes()?;
        if total <= self.config.max_bytes {
            return Ok(0);
        }

        let mut stmt = self.conn.prepare(
            "SELECT cache_key, file_name, bytes_cached FROM cache_entries WHERE is_explicit_pin = 0 ORDER BY last_accessed_ms ASC",
        )?;
        let candidates: Vec<(String, String, u64)> = stmt
            .query_map([], |r| {
                Ok((
                    r.get::<_, String>(0)?,
                    r.get::<_, String>(1)?,
                    r.get::<_, i64>(2)? as u64,
                ))
            })?
            .collect::<Result<Vec<_>, _>>()?;

        let mut evicted = 0usize;
        for (key, file_name, size) in candidates {
            if total <= self.config.max_bytes {
                break;
            }
            let _ = fs::remove_file(self.config.root_dir.join(file_name));
            self.conn.execute(
                "DELETE FROM cache_entries WHERE cache_key = ?1",
                params![key],
            )?;
            total = total.saturating_sub(size);
            evicted += 1;
        }
        Ok(evicted)
    }

    /// 返回缓存池根目录路径。
    pub fn root_dir(&self) -> &Path {
        &self.config.root_dir
    }
}

fn now_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as u64)
        .unwrap_or(0)
}

fn sanitize_filename(s: &str) -> String {
    s.chars()
        .map(|c| {
            if c.is_ascii_alphanumeric() || c == '-' || c == '_' {
                c
            } else {
                '_'
            }
        })
        .collect()
}

fn parse_quality(s: &str) -> AudioQuality {
    match s {
        "original" => AudioQuality::Original,
        "320" => AudioQuality::Kbps320,
        "128" => AudioQuality::Kbps128,
        _ => AudioQuality::Kbps192,
    }
}

fn status_to_str(status: DownloadStatus) -> &'static str {
    match status {
        DownloadStatus::Pending => "pending",
        DownloadStatus::Downloading => "downloading",
        DownloadStatus::Paused => "paused",
        DownloadStatus::Completed => "completed",
        DownloadStatus::Failed => "failed",
    }
}

fn str_to_status(s: &str) -> DownloadStatus {
    match s {
        "downloading" => DownloadStatus::Downloading,
        "paused" => DownloadStatus::Paused,
        "completed" => DownloadStatus::Completed,
        "failed" => DownloadStatus::Failed,
        _ => DownloadStatus::Pending,
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use tempfile::tempdir;

    struct MemoryRangeFetcher {
        payload: Vec<u8>,
        etag: String,
    }

    impl RangeFetcher for MemoryRangeFetcher {
        fn fetch_range(
            &self,
            _track_id: &str,
            _quality: AudioQuality,
            start_byte: u64,
            end_byte: Option<u64>,
            _if_range_etag: Option<&str>,
        ) -> TfResult<(Vec<u8>, Option<u64>, Option<String>)> {
            let start = start_byte as usize;
            if start >= self.payload.len() {
                return Ok((
                    Vec::new(),
                    Some(self.payload.len() as u64),
                    Some(self.etag.clone()),
                ));
            }
            let end = end_byte
                .map(|e| (e as usize + 1).min(self.payload.len()))
                .unwrap_or(self.payload.len());
            Ok((
                self.payload[start..end].to_vec(),
                Some(self.payload.len() as u64),
                Some(self.etag.clone()),
            ))
        }
    }

    #[test]
    fn lru_evicts_unpinned_and_protects_explicit_downloads() {
        let dir = tempdir().unwrap();
        let pool = AudioCachePool::open(CacheConfig {
            root_dir: dir.path().to_path_buf(),
            max_bytes: 100,
            wifi_only_lossless: true,
        })
        .unwrap();

        // 显式下载固定条目（60 字节）
        pool.write_stream_chunk(
            "pinned-1",
            AudioQuality::Original,
            0,
            &[1u8; 60],
            Some(60),
            Some("e1"),
            true,
        )
        .unwrap();
        // 普通边听边存条目（50 字节 -> 触发总计 110 > 100，淘汰普通条目，保留固定条目）
        pool.write_stream_chunk(
            "temp-1",
            AudioQuality::Kbps192,
            0,
            &[2u8; 50],
            Some(50),
            Some("e2"),
            false,
        )
        .unwrap();

        assert!(pool
            .lookup("pinned-1", AudioQuality::Original)
            .unwrap()
            .is_some());
        assert!(pool
            .lookup("temp-1", AudioQuality::Kbps192)
            .unwrap()
            .is_none());
    }

    #[test]
    fn resume_download_and_enforce_wifi_only_lossless() {
        let dir = tempdir().unwrap();
        let pool = AudioCachePool::open(CacheConfig {
            root_dir: dir.path().to_path_buf(),
            max_bytes: 1024 * 1024,
            wifi_only_lossless: true,
        })
        .unwrap();

        // 蜂窝网禁止下载无损
        let err = pool
            .enqueue_download(
                "t1",
                AudioQuality::Original,
                true,
                NetworkTransport::Cellular,
            )
            .unwrap_err();
        assert!(matches!(err, TfError::PolicyRestricted(_)));

        // 先写入前 4 字节模拟中断后的续传
        let data = b"0123456789ABCDEF".to_vec();
        pool.write_stream_chunk(
            "t1",
            AudioQuality::Original,
            0,
            &data[..4],
            Some(16),
            Some("etag-1"),
            true,
        )
        .unwrap();

        let fetcher = MemoryRangeFetcher {
            payload: data.clone(),
            etag: "etag-1".to_string(),
        };
        let task = pool
            .execute_download_with_resume(
                "t1",
                AudioQuality::Original,
                NetworkTransport::Wifi,
                4,
                &fetcher,
            )
            .unwrap();
        assert_eq!(task.status, DownloadStatus::Completed);
        assert_eq!(task.bytes_downloaded, 16);

        let read_back = pool
            .read_cached_range("t1", AudioQuality::Original, 0, 16)
            .unwrap()
            .unwrap();
        assert_eq!(read_back, data);
    }
}
