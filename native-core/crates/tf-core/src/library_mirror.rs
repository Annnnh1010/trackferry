use std::path::Path;
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::{Mutex, MutexGuard};

use serde::{Deserialize, Serialize};
use serde_json::value::{to_raw_value, RawValue};

use crate::error::{TfError, TfResult};
use crate::library::{LibraryStore, PageCursor, PageKind, PageOrder};
use crate::models::LibrarySyncDelta;

pub(crate) struct LibraryMirror {
    writer: Mutex<LibraryWriter>,
    readers: [Mutex<LibraryStore>; 3],
    cursor: AtomicUsize,
}

struct LibraryWriter {
    store: LibraryStore,
    sync: Option<LibrarySync>,
}

pub(crate) struct LibrarySync {
    request: Option<SyncRequest>,
    pages: usize,
    full_version: Option<u64>,
}

#[derive(Serialize)]
pub(crate) struct SyncRequest {
    pub(crate) since: u64,
    pub(crate) cursor: i64,
    pub(crate) catalog_tag: String,
}

impl LibrarySync {
    pub(crate) fn start(store: &LibraryStore, force: bool) -> TfResult<Self> {
        store.begin_sync()?;
        let starting = (|| -> TfResult<(u64, String)> {
            let since = if force { 0 } else { store.library_version()? };
            let tag = if since == 0 {
                String::new()
            } else {
                store.catalog_tag()?
            };
            Ok((since, tag))
        })();
        let (since, catalog_tag) = match starting {
            Ok(starting) => starting,
            Err(error) => {
                let _ = store.finish_sync(false);
                return Err(error);
            }
        };
        Ok(Self {
            request: Some(SyncRequest {
                since,
                cursor: 0,
                catalog_tag,
            }),
            pages: 0,
            full_version: None,
        })
    }

    pub(crate) fn request(&self) -> Option<&SyncRequest> {
        self.request.as_ref()
    }

    pub(crate) fn apply(
        &mut self,
        store: &mut LibraryStore,
        delta: &LibrarySyncDelta,
    ) -> TfResult<()> {
        let request = self
            .request
            .as_mut()
            .ok_or_else(|| TfError::InvalidArgument("曲库分页已完成".to_owned()))?;
        let first = self.pages == 0 || (delta.full_reset && request.cursor == 0);
        if self.pages >= 1000
            || (delta.has_more && delta.full_reset && delta.next_cursor <= request.cursor)
            || (delta.has_more && !delta.full_reset && delta.library_version <= request.since)
            || (request.cursor > 0 && !delta.full_reset)
            || (!delta.full_reset && delta.library_version < request.since)
            || (request.cursor > 0 && self.full_version != Some(delta.library_version))
        {
            return Err(TfError::InvalidArgument(
                "曲库分页游标或版本未向前推进".to_owned(),
            ));
        }
        store.apply_sync_page(delta, first)?;
        self.pages += 1;
        if !delta.has_more {
            self.request = None;
        } else if delta.full_reset {
            self.full_version = Some(delta.library_version);
            request.cursor = delta.next_cursor;
        } else {
            request.since = delta.library_version;
        }
        Ok(())
    }
}

#[derive(Deserialize)]
#[serde(tag = "op", rename_all = "snake_case")]
enum LibraryCommand {
    Begin {
        #[serde(default)]
        force: bool,
    },
    Apply {
        page: Box<LibrarySyncDelta>,
    },
    Commit,
    Abort,
    Stats,
    Favorites {
        limit: usize,
    },
    SetFavorite {
        id: String,
        enabled: bool,
    },
    Page {
        kind: PageKind,
        after: Option<PageCursor>,
        limit: usize,
        #[serde(default)]
        order: PageOrder,
    },
    Track {
        id: String,
    },
    TracksByIds {
        ids: Vec<String>,
    },
    Shelf {
        #[serde(default)]
        previous_tracks: Vec<String>,
        #[serde(default)]
        previous_albums: Vec<String>,
    },
    Album {
        id: String,
    },
    AlbumsByIds {
        ids: Vec<String>,
    },
    Artist {
        id: String,
    },
    ArtistByName {
        name: String,
    },
    AlbumTracks {
        id: String,
    },
    ArtistTracks {
        name: String,
    },
    Search {
        query: String,
        limit: usize,
    },
}

impl LibraryMirror {
    pub(crate) fn open(path: &Path) -> TfResult<Self> {
        let writer = LibraryStore::open(path)?;
        Ok(Self {
            writer: Mutex::new(LibraryWriter {
                store: writer,
                sync: None,
            }),
            readers: [
                Mutex::new(LibraryStore::open_reader(path)?),
                Mutex::new(LibraryStore::open_reader(path)?),
                Mutex::new(LibraryStore::open_reader(path)?),
            ],
            cursor: AtomicUsize::new(0),
        })
    }

    fn reader(&self) -> TfResult<MutexGuard<'_, LibraryStore>> {
        let start = self.cursor.fetch_add(1, Ordering::Relaxed) % self.readers.len();
        for offset in 0..self.readers.len() {
            if let Ok(reader) = self.readers[(start + offset) % self.readers.len()].try_lock() {
                return Ok(reader);
            }
        }
        lock(&self.readers[start])
    }

    pub(crate) fn call(&self, raw: &str) -> TfResult<Box<RawValue>> {
        match serde_json::from_str(raw)? {
            LibraryCommand::Begin { force } => {
                let mut writer = lock(&self.writer)?;
                let sync = LibrarySync::start(&writer.store, force)?;
                let result = to_raw_value(&sync.request())?;
                writer.sync = Some(sync);
                Ok(result)
            }
            LibraryCommand::Apply { page } => {
                let mut writer = lock(&self.writer)?;
                let LibraryWriter { store, sync } = &mut *writer;
                let sync = sync
                    .as_mut()
                    .ok_or_else(|| TfError::InvalidArgument("曲库同步尚未开始".to_owned()))?;
                sync.apply(store, &page)?;
                Ok(to_raw_value(&sync.request())?)
            }
            LibraryCommand::Commit => {
                let mut writer = lock(&self.writer)?;
                if !writer
                    .sync
                    .as_ref()
                    .is_some_and(|sync| sync.request().is_none())
                {
                    return Err(TfError::InvalidArgument("曲库分页尚未完成".to_owned()));
                }
                writer.store.finish_sync(true)?;
                writer.sync = None;
                Ok(to_raw_value(&self.reader()?.stats()?)?)
            }
            LibraryCommand::Abort => {
                let mut writer = lock(&self.writer)?;
                writer.store.finish_sync(false)?;
                writer.sync = None;
                Ok(to_raw_value(&())?)
            }
            LibraryCommand::Stats => Ok(to_raw_value(&self.reader()?.stats()?)?),
            LibraryCommand::Favorites { limit } => {
                Ok(to_raw_value(&self.reader()?.favorite_tracks(limit)?)?)
            }
            LibraryCommand::SetFavorite { id, enabled } => {
                let writer = lock(&self.writer)?;
                if writer.sync.is_some() {
                    return Err(TfError::InvalidArgument("曲库正在同步".to_owned()));
                }
                writer.store.set_favorite(&id, enabled)?;
                Ok(to_raw_value(&())?)
            }
            LibraryCommand::Page {
                kind,
                after,
                limit,
                order,
            } => Ok(to_raw_value(
                &self.reader()?.keyset_page(kind, order, after, limit)?,
            )?),
            LibraryCommand::Track { id } => Ok(to_raw_value(
                &self.reader()?.raw_entity(PageKind::Tracks, &id)?,
            )?),
            LibraryCommand::TracksByIds { ids } => {
                Ok(to_raw_value(&self.reader()?.raw_tracks_by_ids(&ids)?)?)
            }
            LibraryCommand::Shelf {
                previous_tracks,
                previous_albums,
            } => Ok(to_raw_value(
                &self
                    .reader()?
                    .random_shelf(&previous_tracks, &previous_albums)?,
            )?),
            LibraryCommand::Album { id } => Ok(to_raw_value(
                &self.reader()?.raw_entity(PageKind::Albums, &id)?,
            )?),
            LibraryCommand::AlbumsByIds { ids } => {
                Ok(to_raw_value(&self.reader()?.raw_albums_by_ids(&ids)?)?)
            }
            LibraryCommand::Artist { id } => Ok(to_raw_value(
                &self.reader()?.raw_entity(PageKind::Artists, &id)?,
            )?),
            LibraryCommand::ArtistByName { name } => {
                let artist = crate::models::Artist {
                    name,
                    ..Default::default()
                };
                Ok(to_raw_value(
                    &self
                        .reader()?
                        .raw_entity(PageKind::Artists, &artist.effective_id())?,
                )?)
            }
            LibraryCommand::AlbumTracks { id } => Ok(to_raw_value(
                &self.reader()?.album_tracks_as::<Box<RawValue>>(&id)?,
            )?),
            LibraryCommand::ArtistTracks { name } => Ok(to_raw_value(
                &self.reader()?.artist_tracks_as::<Box<RawValue>>(&name)?,
            )?),
            LibraryCommand::Search { query, limit } => Ok(to_raw_value(
                &self
                    .reader()?
                    .search_payloads(&query, limit.clamp(1, 1000))?,
            )?),
        }
    }
}

fn lock<T>(store: &Mutex<T>) -> TfResult<MutexGuard<'_, T>> {
    store
        .lock()
        .map_err(|_| TfError::Internal("曲库锁异常".to_owned()))
}

#[cfg(test)]
mod tests {
    use super::*;

    fn call(mirror: &LibraryMirror, command: &str) -> serde_json::Value {
        serde_json::from_str(mirror.call(command).unwrap().get()).unwrap()
    }

    #[test]
    fn interrupted_full_sync_keeps_published_rows_and_version() {
        let dir = tempfile::tempdir().unwrap();
        let mirror = LibraryMirror::open(&dir.path().join("fixture.sqlite3")).unwrap();
        assert!(mirror
            .call(r#"{"op":"apply","first":true,"page":{}}"#)
            .is_err());
        mirror.call(r#"{"op":"begin"}"#).unwrap();
        mirror.call(r#"{"op":"apply","first":true,"page":{"version":1,"full_sync":true,"tracks":[{"id":10,"title":"虚构甲"}]}}"#).unwrap();
        assert_eq!(call(&mirror, r#"{"op":"stats"}"#)["track_count"], 0);
        mirror.call(r#"{"op":"commit"}"#).unwrap();

        mirror.call(r#"{"op":"begin"}"#).unwrap();
        mirror.call(r#"{"op":"apply","page":{"version":2,"full_sync":true,"has_more":true,"next_cursor":20,"tracks":[{"id":20,"title":"虚构乙"}]}}"#).unwrap();
        assert_eq!(
            call(&mirror, r#"{"op":"track","id":"10"}"#)["title"],
            "虚构甲"
        );
        mirror.call(r#"{"op":"abort"}"#).unwrap();
        assert_eq!(call(&mirror, r#"{"op":"stats"}"#)["version"], 1);
        assert!(call(&mirror, r#"{"op":"track","id":"20"}"#).is_null());
        assert_eq!(
            call(&mirror, r#"{"op":"page","kind":"tracks","limit":1}"#)["rows"][0]["id"],
            "10"
        );
    }

    #[test]
    fn keyset_uses_id_for_ties_and_rejects_a_cursor_from_an_older_mirror() {
        let dir = tempfile::tempdir().unwrap();
        let mirror = LibraryMirror::open(&dir.path().join("paged.sqlite3")).unwrap();
        call(&mirror, r#"{"op":"begin"}"#);
        call(
            &mirror,
            r#"{"op":"apply","page":{"version":1,"full_sync":true,"tracks":[{"id":1,"title":"甲"},{"id":2,"title":"乙"},{"id":3,"title":"丙"}]}}"#,
        );
        call(&mirror, r#"{"op":"commit"}"#);
        let first = call(&mirror, r#"{"op":"page","kind":"tracks","limit":2}"#);
        assert_eq!(first["rows"][0]["id"], "3");
        assert_eq!(first["rows"][1]["id"], "2");
        let next = serde_json::json!({"op":"page","kind":"tracks","limit":2,"after":first["next"]});
        let second = call(&mirror, &next.to_string());
        assert_eq!(second["rows"][0]["id"], "1");
        assert!(second["next"].is_null());
        call(&mirror, r#"{"op":"begin"}"#);
        call(
            &mirror,
            r#"{"op":"apply","page":{"version":2,"tracks":[{"id":4,"title":"丁"}]}}"#,
        );
        call(&mirror, r#"{"op":"commit"}"#);
        assert_eq!(call(&mirror, &next.to_string())["reset"], true);
    }

    #[test]
    fn shelf_reaches_beyond_the_preview_and_playlist_lookups_keep_entry_order() {
        let dir = tempfile::tempdir().unwrap();
        let mirror = LibraryMirror::open(&dir.path().join("shelf.sqlite3")).unwrap();
        let tracks: Vec<_> = (1..=61)
            .map(|id| serde_json::json!({"id": id, "title": format!("曲目{id}")}))
            .collect();
        let albums: Vec<_> = (1..=25)
            .map(
                |id| serde_json::json!({"id": format!("album-{id}"), "title": format!("专辑{id}")}),
            )
            .collect();
        call(&mirror, r#"{"op":"begin"}"#);
        call(
            &mirror,
            &serde_json::json!({
                "op":"apply", "page":{"version":1,"full_sync":true,"tracks":tracks,"albums":albums}
            })
            .to_string(),
        );
        call(&mirror, r#"{"op":"commit"}"#);

        let tracks_preview = call(&mirror, r#"{"op":"page","kind":"tracks","limit":60}"#);
        assert!(!tracks_preview["rows"]
            .as_array()
            .unwrap()
            .iter()
            .any(|row| row["id"] == "1"));
        let albums_preview = call(&mirror, r#"{"op":"page","kind":"albums","limit":24}"#);
        let album_ids: Vec<_> = albums_preview["rows"]
            .as_array()
            .unwrap()
            .iter()
            .map(|row| row["id"].clone())
            .collect();
        let all_albums = call(&mirror, r#"{"op":"page","kind":"albums","limit":25}"#);
        let unseen_album = all_albums["rows"]
            .as_array()
            .unwrap()
            .iter()
            .find(|row| !album_ids.contains(&row["id"]))
            .unwrap();
        let redraw = call(
            &mirror,
            &serde_json::json!({"op":"shelf","previous_albums":album_ids}).to_string(),
        );
        assert_eq!(redraw["albums"].as_array().unwrap().len(), 24);
        assert_eq!(redraw["albums"][0]["id"], unseen_album["id"]);
        assert_eq!(redraw["tracks"].as_array().unwrap().len(), 12);

        let playlist = call(
            &mirror,
            r#"{"op":"tracks_by_ids","ids":["61","missing","1","61"]}"#,
        );
        let ids: Vec<_> = playlist
            .as_array()
            .unwrap()
            .iter()
            .map(|row| row["id"].as_str().unwrap())
            .collect();
        assert_eq!(ids, ["61", "1", "61"]);
    }
}
