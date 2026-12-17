//! Go 服务端 -> Rust `tf-core` 自动化 Golden JSON 契约测试。
//!
//! 本测试直接读取由 `internal/api/wire_contract_test.go` 真实 Go 结构体生成的
//! `testdata/go_wire_golden.json`，校验全套强类型模型、SQLite 镜像落库与同源简繁匹配零字段漂移。

use serde_json::Value;
use tf_core::library::LibraryStore;
use tf_core::live::LiveSnapshot;
use tf_core::models::{
    HereListResponse, LibrarySyncDelta, OnlineShelfPage, PlaylistsEnvelope, SongTech,
    SpeakerControlState, SpeakerQueuePage, Track,
};
use tf_core::sources::{SourceCatalog, SourceMeta};

const GOLDEN_JSON: &str = include_str!("../testdata/go_wire_golden.json");

#[test]
fn deserializes_all_go_wire_golden_contracts_losslessly() {
    let root: Value = serde_json::from_str(GOLDEN_JSON).expect("Golden JSON 必须是合法 JSON");
    let me: tf_core::models::MeInfo = serde_json::from_value(root["client_me"].clone()).unwrap();
    assert_eq!(me.server_id.as_deref(), Some("test-server"));
    let experience = me.experience.unwrap();
    assert_eq!(experience.policy, "local_only");
    assert_eq!(experience.mode, "local_player");
    assert!(!experience.can_change_mode);
    assert!(!me.can.alarm_devices.can_manage_any());

    // 1. /api/client/v1/library/sync -> LibrarySyncDelta -> LibraryStore
    let sync: LibrarySyncDelta =
        serde_json::from_value(root["library_sync"].clone()).expect("library_sync 反序列化失败");
    assert_eq!(sync.library_version, 128);
    assert!(sync.full_reset);
    assert_eq!(sync.catalog_tag, "cat-v128-abc");
    assert_eq!(sync.upsert_tracks.len(), 1);
    let tr = &sync.upsert_tracks[0];
    assert_eq!(tr.id, "4201");
    assert_eq!(tr.bit_depth, 24, "Go bits 字段必须正确映射到 bit_depth");
    assert_eq!(tr.sample_rate, 96000);
    assert!(tr.is_favorite, "Go favorite 字段必须正确映射到 is_favorite");
    assert_eq!(tr.added_ms, 1730000000000);
    assert_eq!(tr.track_number, 3);
    assert_eq!(tr.disc_number, 1);

    let mut store = LibraryStore::open_in_memory().unwrap();
    store.apply_sync_page(&sync, true).unwrap();
    let stats = store.stats().unwrap();
    assert_eq!(stats.track_count, 1);
    assert_eq!(stats.album_count, 1);
    assert_eq!(stats.artist_count, 1);
    assert_eq!(stats.playlist_count, 1);
    assert_eq!(stats.catalog_tag, "cat-v128-abc");
    // 按专辑索引与按繁简/合唱歌手查询
    assert_eq!(store.tracks_by_album("alb-harbor").unwrap().len(), 1);
    assert_eq!(store.tracks_by_artist("陈奕迅").unwrap().len(), 1);
    assert_eq!(store.tracks_by_artist("温岚").unwrap().len(), 1);
    assert_eq!(store.search_tracks("陈奕迅", 10).unwrap().len(), 1);

    // 2. 在线候选曲目：带冒号 key 必须优先作为 canonical_id，保留 source/origin/note
    let cand: Track = serde_json::from_value(root["online_candidate"].clone())
        .expect("online_candidate 解析失败");
    assert_eq!(cand.canonical_id(), "subsonic-1:song-88");
    assert_eq!(cand.source, "subsonic-1");
    assert_eq!(cand.origin, "tx");
    assert_eq!(cand.note, "FLAC 无损");
    assert!(!cand.restricted);

    // 音源目录展示名与 Subsonic 上游映射
    let mut cat = SourceCatalog::new();
    cat.learn_sources(&[SourceMeta {
        key: "subsonic-1".into(),
        name: "SS".into(),
        brand: "subsonic".into(),
        ..Default::default()
    }]);
    assert_eq!(
        cat.source_display_name(&cand.source, Some(&cand.origin)),
        "QQ 音乐"
    );

    // 3. /api/tech -> SongTech
    let tech: SongTech =
        serde_json::from_value(root["song_tech"].clone()).expect("song_tech 解析失败");
    assert!(tech.known);
    assert_eq!(tech.bits, 24);
    assert_eq!(tech.tier, "hires");
    assert_eq!(tech.upstream, "kw");

    // 4. /api/here?source=random -> HereListResponse
    let here: HereListResponse =
        serde_json::from_value(root["here_list"].clone()).expect("here_list 解析失败");
    assert_eq!(here.list, "接着随机放");
    assert_eq!(here.songs.len(), 1);

    // 5. /api/library/playlists?source=all -> PlaylistsEnvelope
    let pls: PlaylistsEnvelope = serde_json::from_value(root["playlists_envelope"].clone())
        .expect("playlists_envelope 解析失败");
    assert_eq!(pls.playlists.len(), 1);
    assert_eq!(pls.playlists[0].id, "feiniu~pl-10");
    assert_eq!(pls.playlists[0].track_count, 12);
    assert_eq!(pls.playlists[0].from, "飞牛音乐");
    assert!(!pls.playlists[0].local);
    assert_eq!(pls.sources.len(), 2);

    // 6. /api/library/online/artists -> OnlineShelfPage
    let shelf: OnlineShelfPage = serde_json::from_value(root["online_shelf_page"].clone())
        .expect("online_shelf_page 解析失败");
    assert_eq!(shelf.total, 178);
    assert!(shelf.more);
    assert_eq!(shelf.items[0].albums, 43);
    assert_eq!(shelf.items[0].songs, 0);
    assert_eq!(shelf.items[0].origin, "tx");

    // 7. /api/devices/{id}/control & /queue
    let ctl: SpeakerControlState =
        serde_json::from_value(root["speaker_control"].clone()).expect("speaker_control 解析失败");
    assert_eq!(ctl.volume, Some(52));
    assert_eq!(ctl.count, 501);
    assert_eq!(ctl.mode, "shuffle");

    let q: SpeakerQueuePage =
        serde_json::from_value(root["speaker_queue"].clone()).expect("speaker_queue 解析失败");
    assert_eq!(q.total, 501);
    assert_eq!(q.left, 441);
    assert_eq!(q.wishes.len(), 1);
    assert_eq!(q.songs.len(), 1);
    assert!(q.songs[0].automatic);

    // 8. /api/live hello -> LiveSnapshot
    let mut live = LiveSnapshot::default();
    let hello_str = root["live_hello"].to_string();
    assert!(live.apply_event("hello", &hello_str, 1730000100000));
    let deck = live.on_deck("sp-mock-1").expect("应解析出 on_deck");
    assert_eq!(deck.title, "测试晴空");
    assert_eq!(deck.volume, Some(52));
    assert_eq!(live.estimated_position_ms(deck, 1730000100000), 123000);
}
