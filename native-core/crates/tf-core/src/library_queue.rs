use std::path::Path;

use rusqlite::{params, Connection, OpenFlags, OptionalExtension, Transaction};
use serde::{Deserialize, Serialize};
use serde_json::value::{to_raw_value, RawValue};

use crate::error::{TfError, TfResult};

pub(crate) struct LibraryQueue {
    conn: Connection,
    count: i32,
    /// 随机时整张队列真打乱过；rank 记着打乱前的先后，关掉随机按它排回去。
    shuffled: bool,
}

#[derive(Serialize)]
struct Page {
    count: i32,
    offset: i32,
    rows: Vec<Option<Box<RawValue>>>,
}

#[derive(Serialize)]
struct Selection {
    index: i32,
    page: Page,
}

#[derive(Deserialize)]
#[serde(tag = "op", rename_all = "snake_case")]
enum Command {
    Page {
        offset: i32,
        limit: i32,
    },
    Select {
        index: i32,
        page_size: i32,
        step: i32,
        wrap: bool,
        shuffle_seed: Option<u64>,
    },
    Insert {
        index: i32,
        track: serde_json::Value,
    },
    Move {
        from: i32,
        to: i32,
    },
    Remove {
        index: i32,
    },
    Save {
        path: String,
    },
    /// 随机打开：index 这首排第一，其余随机；关掉：回到打乱前的顺序。回 index 这首的新位置。
    Arrange {
        index: i32,
        shuffle: bool,
    },
}

impl LibraryQueue {
    pub(crate) fn open(path: &Path) -> TfResult<Self> {
        Self::open_with_order(path, None)
    }

    pub(crate) fn open_with_order(path: &Path, order: Option<&Path>) -> TfResult<Self> {
        let conn = Connection::open_with_flags(path, OpenFlags::SQLITE_OPEN_READ_ONLY)?;
        conn.execute_batch(
            "PRAGMA temp_store=FILE;
             CREATE TEMP TABLE queue(position INTEGER PRIMARY KEY, track_id TEXT, extra TEXT, rank REAL);
             CREATE TEMP TABLE arrange(old INTEGER PRIMARY KEY, new INTEGER);",
        )?;
        if let Some(order) = order {
            if !order.is_file() {
                return Err(TfError::InvalidArgument("没有已保存的播放队列".to_owned()));
            }
            conn.execute(
                "ATTACH DATABASE ?1 AS saved",
                [order.to_string_lossy().as_ref()],
            )?;
            conn.execute_batch(
                "INSERT INTO temp.queue(position, track_id, extra)
                 SELECT position, track_id, extra FROM saved.queue ORDER BY position;
                 DETACH DATABASE saved;
                 UPDATE queue SET rank = position;",
            )?;
        } else {
            conn.execute_batch(
                "INSERT INTO queue(position, track_id, rank)
                 SELECT row_number() OVER (ORDER BY added_ms DESC, id DESC) - 1, id,
                        row_number() OVER (ORDER BY added_ms DESC, id DESC) - 1
                 FROM tracks ORDER BY added_ms DESC, id DESC;",
            )?;
        }
        let count = conn.query_row("SELECT count(*) FROM queue", [], |row| row.get(0))?;
        Ok(Self {
            conn,
            count,
            shuffled: false,
        })
    }

    pub(crate) fn call(&mut self, raw: &str) -> TfResult<Box<RawValue>> {
        match serde_json::from_str(raw)? {
            Command::Save { path } => {
                self.save(Path::new(&path))?;
                Ok(to_raw_value(&self.count)?)
            }
            Command::Page { offset, limit } => Ok(to_raw_value(&self.page(offset, limit)?)?),
            Command::Arrange { index, shuffle } => {
                Ok(to_raw_value(&self.arrange(index, shuffle)?)?)
            }
            Command::Select {
                index,
                page_size,
                step,
                wrap,
                shuffle_seed,
            } => {
                let snapshot = self.conn.unchecked_transaction()?;
                let result = self.select(index, page_size, step, wrap, shuffle_seed)?;
                snapshot.commit()?;
                Ok(to_raw_value(&result)?)
            }
            Command::Insert { index, track } => {
                if !(0..=self.count).contains(&index) {
                    return Err(out_of_bounds());
                }
                let tx = self.conn.transaction()?;
                // 打乱前的先后：紧跟在前一首之后
                let rank: f64 = tx.query_row(
                    "SELECT CASE WHEN ?1 = 0 THEN COALESCE(min(rank), 1) - 1
                            ELSE (SELECT (p.rank + COALESCE((SELECT min(rank) FROM queue WHERE rank > p.rank), p.rank + 1)) / 2
                                  FROM queue p WHERE p.position = ?1 - 1) END FROM queue",
                    [index],
                    |row| row.get(0),
                )?;
                shift(&tx, index, self.count - 1, 1)?;
                tx.execute(
                    "INSERT INTO queue(position, extra, rank) VALUES (?1, ?2, ?3)",
                    params![index, track.to_string(), rank],
                )?;
                tx.commit()?;
                self.count += 1;
                Ok(to_raw_value(&self.count)?)
            }
            Command::Move { from, to } => {
                self.validate(from)?;
                self.validate(to)?;
                if from != to {
                    let tx = self.conn.transaction()?;
                    tx.execute(
                        "UPDATE queue SET position = ?1 WHERE position = ?2",
                        params![self.count, from],
                    )?;
                    if from < to {
                        shift(&tx, from + 1, to, -1)?;
                    } else {
                        shift(&tx, to, from - 1, 1)?;
                    }
                    tx.execute(
                        "UPDATE queue SET position = ?1 WHERE position = ?2",
                        params![to, self.count],
                    )?;
                    if !self.shuffled {
                        // 按顺序时拖动就是改顺序；随机时只改这一轮，关掉随机仍回原顺序
                        tx.execute("UPDATE queue SET rank = position", [])?;
                    }
                    tx.commit()?;
                }
                Ok(to_raw_value(&self.count)?)
            }
            Command::Remove { index } => {
                self.validate(index)?;
                let tx = self.conn.transaction()?;
                tx.execute("DELETE FROM queue WHERE position = ?1", [index])?;
                shift(&tx, index + 1, self.count - 1, -1)?;
                tx.commit()?;
                self.count -= 1;
                Ok(to_raw_value(&self.count)?)
            }
        }
    }

    fn save(&self, path: &Path) -> TfResult<()> {
        let mut saved = Connection::open(path)?;
        let tx = saved.transaction()?;
        tx.execute(
            "CREATE TABLE queue(position INTEGER PRIMARY KEY, track_id TEXT, extra TEXT)",
            [],
        )?;
        {
            let mut source = self.conn.prepare_cached(
                "SELECT position, track_id, extra FROM temp.queue ORDER BY position",
            )?;
            let mut rows = source.query([])?;
            let mut insert =
                tx.prepare("INSERT INTO queue(position, track_id, extra) VALUES (?1, ?2, ?3)")?;
            while let Some(row) = rows.next()? {
                insert.execute(params![
                    row.get::<_, i32>(0)?,
                    row.get::<_, Option<String>>(1)?,
                    row.get::<_, Option<String>>(2)?,
                ])?;
            }
        }
        tx.commit()?;
        Ok(())
    }

    fn arrange(&mut self, index: i32, shuffle: bool) -> TfResult<i32> {
        let tx = self.conn.transaction()?;
        tx.execute("DELETE FROM arrange", [])?;
        tx.execute(
            if shuffle {
                "INSERT INTO arrange(old, new)
                 SELECT position, row_number() OVER (ORDER BY position <> ?1, random()) - 1 FROM queue"
            } else {
                "INSERT INTO arrange(old, new)
                 SELECT position, row_number() OVER (ORDER BY rank, position) - 1 FROM queue WHERE ?1 IS NOT NULL"
            },
            [index],
        )?;
        tx.execute_batch(
            "UPDATE queue SET position = -1 - (SELECT new FROM arrange WHERE old = queue.position);
             UPDATE queue SET position = -1 - position;",
        )?;
        let at = tx
            .query_row("SELECT new FROM arrange WHERE old = ?1", [index], |row| {
                row.get(0)
            })
            .optional()?
            .unwrap_or(0);
        tx.commit()?;
        self.shuffled = shuffle;
        Ok(at)
    }

    fn validate(&self, index: i32) -> TfResult<()> {
        if (0..self.count).contains(&index) {
            Ok(())
        } else {
            Err(out_of_bounds())
        }
    }

    fn select(
        &self,
        index: i32,
        page_size: i32,
        step: i32,
        wrap: bool,
        shuffle_seed: Option<u64>,
    ) -> TfResult<Option<Selection>> {
        if !(0..self.count).contains(&index) {
            return Ok(None);
        }
        let found = if let Some(seed) = shuffle_seed {
            let mut candidate = index;
            let mut found = None;
            for _ in 0..self.count {
                if self.find_available(candidate, 0)?.is_some() {
                    found = Some(candidate);
                    break;
                }
                candidate = crate::queue::playback_rule(0, self.count, candidate, 1, 0, 0, seed);
            }
            found
        } else {
            let first = self.find_available(index, step)?;
            if first.is_none() && wrap && step != 0 {
                self.find_available(if step < 0 { self.count - 1 } else { 0 }, step)?
            } else {
                first
            }
        };
        let page_size = page_size.clamp(1, 300);
        found
            .map(|index| -> TfResult<_> {
                Ok(Selection {
                    index,
                    page: self.page(index / page_size * page_size, page_size)?,
                })
            })
            .transpose()
    }

    fn find_available(&self, index: i32, step: i32) -> TfResult<Option<i32>> {
        let sql = match step {
            ..=-1 => {
                "SELECT q.position FROM queue q LEFT JOIN tracks t ON t.id = q.track_id
                      WHERE q.position <= ?1 AND (t.id IS NOT NULL OR q.extra IS NOT NULL)
                      ORDER BY q.position DESC LIMIT 1"
            }
            0 => {
                "SELECT q.position FROM queue q LEFT JOIN tracks t ON t.id = q.track_id
                  WHERE q.position = ?1 AND (t.id IS NOT NULL OR q.extra IS NOT NULL)"
            }
            _ => {
                "SELECT q.position FROM queue q LEFT JOIN tracks t ON t.id = q.track_id
                  WHERE q.position >= ?1 AND (t.id IS NOT NULL OR q.extra IS NOT NULL)
                  ORDER BY q.position LIMIT 1"
            }
        };
        Ok(self
            .conn
            .prepare_cached(sql)?
            .query_row([index], |row| row.get(0))
            .optional()?)
    }

    fn page(&self, offset: i32, limit: i32) -> TfResult<Page> {
        let offset = offset.clamp(0, self.count);
        let mut stmt = self.conn.prepare_cached(
            "SELECT COALESCE(q.extra, t.payload_json)
             FROM queue q LEFT JOIN tracks t ON t.id = q.track_id
             WHERE q.position >= ?1 ORDER BY q.position LIMIT ?2",
        )?;
        let results = stmt.query_map(params![offset, limit.clamp(1, 300)], |row| {
            row.get::<_, Option<String>>(0)
        })?;
        let mut rows = Vec::new();
        for item in results {
            rows.push(item?.map(RawValue::from_string).transpose()?);
        }
        Ok(Page {
            count: self.count,
            offset,
            rows,
        })
    }
}

fn shift(tx: &Transaction<'_>, from: i32, to: i32, by: i32) -> TfResult<()> {
    if from > to {
        return Ok(());
    }
    tx.execute(
        "UPDATE queue SET position = -1 - position WHERE position BETWEEN ?1 AND ?2",
        params![from, to],
    )?;
    tx.execute(
        "UPDATE queue SET position = -1 - position + ?1 WHERE position < 0",
        [by],
    )?;
    Ok(())
}

fn out_of_bounds() -> TfError {
    TfError::InvalidArgument("播放队列位置越界".to_owned())
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::library::LibraryStore;
    use crate::models::{LibrarySyncDelta, Track};
    use serde_json::Value;

    #[test]
    fn queue_hydrates_only_requested_positions_and_preserves_edits() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("queue.sqlite3");
        let mut library = LibraryStore::open(&path).unwrap();
        let tracks = (0..100)
            .map(|ordinal| Track {
                id: format!("{ordinal:03}"),
                added_ms: ordinal,
                ..Default::default()
            })
            .collect();
        library
            .apply_sync_delta(&LibrarySyncDelta {
                upsert_tracks: tracks,
                ..Default::default()
            })
            .unwrap();
        let mut queue = LibraryQueue::open(&path).unwrap();
        let mut request = |input: &str| -> Value {
            serde_json::from_str(queue.call(input).unwrap().get()).unwrap()
        };
        let first = request(r#"{"op":"page","offset":0,"limit":2}"#);
        assert_eq!(first["count"], 100);
        assert_eq!(first["rows"].as_array().unwrap().len(), 2);
        assert_eq!(first["rows"][0]["id"], "099");
        request(r#"{"op":"move","from":0,"to":3}"#);
        request(r#"{"op":"insert","index":1,"track":{"id":"request"}}"#);
        request(r#"{"op":"remove","index":0}"#);
        let edited = request(r#"{"op":"page","offset":0,"limit":5}"#);
        assert_eq!(edited["rows"][0]["id"], "request");
        assert_eq!(edited["rows"][3]["id"], "099");
        let last = request(r#"{"op":"page","offset":99,"limit":1}"#);
        assert_eq!(last["rows"][0]["id"], "000");
        library
            .apply_sync_delta(&LibrarySyncDelta {
                delete_track_ids: vec!["000".to_owned()],
                ..Default::default()
            })
            .unwrap();
        let selected =
            request(r#"{"op":"select","index":99,"page_size":48,"step":-1,"wrap":true}"#);
        assert_eq!(selected["index"], 98);
        assert_eq!(selected["page"]["offset"], 96);
        let saved = dir.path().join("pending-order.sqlite3");
        request(&serde_json::json!({"op":"save","path":saved}).to_string());
        drop(queue);
        let mut reopened = LibraryQueue::open_with_order(&path, Some(&saved)).unwrap();
        let restored = reopened
            .call(r#"{"op":"page","offset":0,"limit":5}"#)
            .unwrap();
        assert_eq!(
            serde_json::from_str::<Value>(restored.get()).unwrap(),
            edited
        );
    }

    #[test]
    fn queue_shuffles_for_real_and_restores_the_order() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("queue.sqlite3");
        let mut library = LibraryStore::open(&path).unwrap();
        let tracks = (0..50)
            .map(|ordinal| Track {
                id: format!("{ordinal:03}"),
                added_ms: ordinal,
                ..Default::default()
            })
            .collect();
        library
            .apply_sync_delta(&LibrarySyncDelta {
                upsert_tracks: tracks,
                ..Default::default()
            })
            .unwrap();
        let mut queue = LibraryQueue::open(&path).unwrap();
        let mut request = |input: &str| -> Value {
            serde_json::from_str(queue.call(input).unwrap().get()).unwrap()
        };
        let ids = |page: &Value| -> Vec<String> {
            page["rows"]
                .as_array()
                .unwrap()
                .iter()
                .map(|row| row["id"].as_str().unwrap().to_owned())
                .collect()
        };
        let before = ids(&request(r#"{"op":"page","offset":0,"limit":300}"#));
        assert_eq!(request(r#"{"op":"arrange","index":7,"shuffle":true}"#), 0);
        let shuffled = ids(&request(r#"{"op":"page","offset":0,"limit":300}"#));
        assert_eq!(shuffled[0], before[7]);
        assert_ne!(shuffled, before);
        let mut sorted = shuffled.clone();
        sorted.sort();
        let mut want = before.clone();
        want.sort();
        assert_eq!(sorted, want);
        request(r#"{"op":"insert","index":1,"track":{"id":"next"}}"#);
        assert_eq!(request(r#"{"op":"arrange","index":0,"shuffle":false}"#), 7);
        let restored = ids(&request(r#"{"op":"page","offset":0,"limit":300}"#));
        let mut want = before.clone();
        want.insert(8, "next".to_owned());
        assert_eq!(restored, want);
    }
}
