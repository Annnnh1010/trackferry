//! 免登录演示 / 测试模式数据源（同源架构实现 `MusicRepository`）。
//!
//! 严格对齐 §8.4：
//! - 10 首不同色调封面与音乐风格的虚构曲目（含无封面曲目、纯音乐无歌词曲目）
//! - 5 张不同主色调专辑、4 位虚构歌手、3 个带跨端进度记忆的歌单、收藏、3 个多平台榜单
//! - 逐行 + 逐字双语 LRC 歌词、多页网易云风格虚构热评
//! - 3 台模拟输出目标（本机 + 客厅小爱 Pro + 卧室电视）
//! - 可控边缘状态故障注入（慢网延迟、隐藏封面、内外网切换、弱网音质降档、离线缓存命中）

use std::collections::{HashMap, HashSet};
use std::sync::RwLock;
use std::thread;
use std::time::Duration;

use crate::error::{TfError, TfResult};
use crate::lyrics::parse_lrc;
use crate::models::{
    Album, Artist, AudioQuality, Chart, Comment, CommentPage, CoverPalette, LibrarySyncDelta,
    LyricDocument, NetworkRoute, OnlineSearchResult, OutputTarget, OutputTargetKind, PingInfo,
    Playlist, PlaylistProgress, SandboxFaultConfig, Track,
};
use crate::repository::MusicRepository;

/// 免登录测试模式仓储实现。
pub struct SandboxRepository {
    tracks: Vec<Track>,
    albums: Vec<Album>,
    artists: Vec<Artist>,
    playlists: RwLock<Vec<Playlist>>,
    favorites: RwLock<HashSet<String>>,
    charts: Vec<Chart>,
    lyrics: RwLock<HashMap<String, LyricDocument>>,
    comments: HashMap<String, Vec<Comment>>,
    outputs: Vec<OutputTarget>,
    faults: RwLock<SandboxFaultConfig>,
}

impl Default for SandboxRepository {
    fn default() -> Self {
        Self::new()
    }
}

impl SandboxRepository {
    /// 构建包含完整虚构曲库、歌词、热评、榜单、歌单进度与输出目标的沙盒数据源。
    pub fn new() -> Self {
        let artists = vec![
            Artist {
                id: "art-sumobai".to_string(),
                name: "苏墨白".to_string(),
                album_count: 2,
                track_count: 4,
                avatar_url: Some("sandbox://artist/sumobai.webp".to_string()),
                bio: Some("擅长深海氛围电子与夜色民谣的虚构独立音乐人。".to_string()),
                ..Default::default()
            },
            Artist {
                id: "art-shennianxia".to_string(),
                name: "沈念夏".to_string(),
                album_count: 1,
                track_count: 2,
                avatar_url: Some("sandbox://artist/shennianxia.webp".to_string()),
                bio: Some("温暖人声与木吉他编曲风格，用于验收人声清澈与暖宣纸主题。".to_string()),
                ..Default::default()
            },
            Artist {
                id: "art-guqinghe".to_string(),
                name: "顾清和".to_string(),
                album_count: 1,
                track_count: 2,
                avatar_url: Some("sandbox://artist/guqinghe.webp".to_string()),
                bio: Some("都市深夜爵士钢琴与后摇器乐创作者。".to_string()),
                ..Default::default()
            },
            Artist {
                id: "art-luzhixing".to_string(),
                name: "陆知行".to_string(),
                album_count: 1,
                track_count: 2,
                avatar_url: Some("sandbox://artist/luzhixing.webp".to_string()),
                bio: Some("流行摇滚与实验合成器制作人。".to_string()),
                ..Default::default()
            },
        ];

        let palette_teal = CoverPalette {
            primary: "#0E3B43".to_string(),
            secondary: "#1B5E6A".to_string(),
            accent: "#4ADEDE".to_string(),
            surface: "#081C20".to_string(),
        };
        let palette_amber = CoverPalette {
            primary: "#5A3825".to_string(),
            secondary: "#9B6239".to_string(),
            accent: "#F2B880".to_string(),
            surface: "#1E140E".to_string(),
        };
        let palette_mist = CoverPalette {
            primary: "#3D6B66".to_string(),
            secondary: "#7AA59F".to_string(),
            accent: "#D9F0EC".to_string(),
            surface: "#142422".to_string(),
        };
        let palette_ink = CoverPalette {
            primary: "#1C1F26".to_string(),
            secondary: "#3A4152".to_string(),
            accent: "#8EA4D2".to_string(),
            surface: "#0A0B0E".to_string(),
        };
        let palette_crimson = CoverPalette {
            primary: "#5B1E2D".to_string(),
            secondary: "#9A344B".to_string(),
            accent: "#FF8FA3".to_string(),
            surface: "#1D0B10".to_string(),
        };

        let albums = vec![
            Album {
                id: "alb-night-ferry".to_string(),
                title: "夜渡深青".to_string(),
                artist: "苏墨白".to_string(),
                artist_id: "art-sumobai".to_string(),
                year: Some(2025),
                track_count: 3,
                cover_url: Some("sandbox://cover/night-ferry.webp".to_string()),
                cover_palette: Some(palette_teal.clone()),
                ..Default::default()
            },
            Album {
                id: "alb-warm-paper".to_string(),
                title: "暖宣纸电台".to_string(),
                artist: "沈念夏".to_string(),
                artist_id: "art-shennianxia".to_string(),
                year: Some(2024),
                track_count: 2,
                cover_url: Some("sandbox://cover/warm-paper.webp".to_string()),
                cover_palette: Some(palette_amber.clone()),
                ..Default::default()
            },
            Album {
                id: "alb-morning-mist".to_string(),
                title: "晨雾青港湾".to_string(),
                artist: "顾清和".to_string(),
                artist_id: "art-guqinghe".to_string(),
                year: Some(2025),
                track_count: 2,
                cover_url: Some("sandbox://cover/morning-mist.webp".to_string()),
                cover_palette: Some(palette_mist.clone()),
                ..Default::default()
            },
            Album {
                id: "alb-neon-rain".to_string(),
                title: "霓虹雨巷".to_string(),
                artist: "陆知行".to_string(),
                artist_id: "art-luzhixing".to_string(),
                year: Some(2023),
                track_count: 2,
                cover_url: Some("sandbox://cover/neon-rain.webp".to_string()),
                cover_palette: Some(palette_crimson.clone()),
                ..Default::default()
            },
            Album {
                id: "alb-ink-mono".to_string(),
                title: "玄墨纯黑".to_string(),
                artist: "苏墨白".to_string(),
                artist_id: "art-sumobai".to_string(),
                year: Some(2026),
                track_count: 1,
                cover_url: None, // 专门用于验收无封面占位样式
                cover_palette: Some(palette_ink.clone()),
                ..Default::default()
            },
        ];

        let tracks = vec![
            Track {
                id: "trk-01".to_string(),
                title: "夜渡深青".to_string(),
                artist: "苏墨白".to_string(),
                artist_id: "art-sumobai".to_string(),
                album: "夜渡深青".to_string(),
                album_id: "alb-night-ferry".to_string(),
                duration_ms: 242_000,
                track_number: 1,
                disc_number: 1,
                year: Some(2025),
                codec: "FLAC".to_string(),
                bitrate_kbps: 1054,
                sample_rate: 96000,
                bit_depth: 24,
                channels: 2,
                cover_url: Some("sandbox://cover/night-ferry.webp".to_string()),
                cover_palette: Some(palette_teal.clone()),
                replay_gain_track_db: Some(-6.4),
                replay_gain_album_db: Some(-6.1),
                replay_gain_peak: Some(0.96),
                is_instrumental: false,
                is_favorite: true,
                style_tag: Some("ambient_teal".to_string()),
                ..Default::default()
            },
            Track {
                id: "trk-02".to_string(),
                title: "夜曲".to_string(),
                artist: "周杰伦".to_string(),
                artist_id: "art-sumobai".to_string(),
                album: "夜渡深青".to_string(),
                album_id: "alb-night-ferry".to_string(),
                duration_ms: 226_000,
                track_number: 2,
                disc_number: 1,
                year: Some(2025),
                codec: "FLAC".to_string(),
                bitrate_kbps: 942,
                sample_rate: 44100,
                bit_depth: 16,
                channels: 2,
                cover_url: Some("sandbox://cover/night-ferry.webp".to_string()),
                cover_palette: Some(palette_teal.clone()),
                replay_gain_track_db: Some(-7.0),
                replay_gain_album_db: Some(-6.1),
                replay_gain_peak: Some(0.98),
                is_instrumental: false,
                is_favorite: true,
                style_tag: Some("piano_ballad".to_string()),
                ..Default::default()
            },
            Track {
                id: "trk-03".to_string(),
                title: "灯塔与潮汐".to_string(),
                artist: "苏墨白".to_string(),
                artist_id: "art-sumobai".to_string(),
                album: "夜渡深青".to_string(),
                album_id: "alb-night-ferry".to_string(),
                duration_ms: 268_000,
                track_number: 3,
                disc_number: 1,
                year: Some(2025),
                codec: "ALAC".to_string(),
                bitrate_kbps: 1480,
                sample_rate: 96000,
                bit_depth: 24,
                channels: 2,
                cover_url: Some("sandbox://cover/night-ferry.webp".to_string()),
                cover_palette: Some(palette_teal),
                replay_gain_track_db: Some(-5.8),
                replay_gain_album_db: Some(-6.1),
                replay_gain_peak: Some(0.93),
                is_instrumental: false,
                is_favorite: false,
                style_tag: Some("deep_bass".to_string()),
                ..Default::default()
            },
            Track {
                id: "trk-04".to_string(),
                title: "暖宣纸上的午后".to_string(),
                artist: "沈念夏".to_string(),
                artist_id: "art-shennianxia".to_string(),
                album: "暖宣纸电台".to_string(),
                album_id: "alb-warm-paper".to_string(),
                duration_ms: 204_000,
                track_number: 1,
                disc_number: 1,
                year: Some(2024),
                codec: "FLAC".to_string(),
                bitrate_kbps: 860,
                sample_rate: 48000,
                bit_depth: 24,
                channels: 2,
                cover_url: Some("sandbox://cover/warm-paper.webp".to_string()),
                cover_palette: Some(palette_amber.clone()),
                replay_gain_track_db: Some(-4.5),
                replay_gain_album_db: Some(-4.8),
                replay_gain_peak: Some(0.89),
                is_instrumental: false,
                is_favorite: true,
                style_tag: Some("acoustic_vocal".to_string()),
                ..Default::default()
            },
            Track {
                id: "trk-05".to_string(),
                title: "晴天茶馆".to_string(),
                artist: "沈念夏".to_string(),
                artist_id: "art-shennianxia".to_string(),
                album: "暖宣纸电台".to_string(),
                album_id: "alb-warm-paper".to_string(),
                duration_ms: 215_000,
                track_number: 2,
                disc_number: 1,
                year: Some(2024),
                codec: "FLAC".to_string(),
                bitrate_kbps: 890,
                sample_rate: 48000,
                bit_depth: 24,
                channels: 2,
                cover_url: Some("sandbox://cover/warm-paper.webp".to_string()),
                cover_palette: Some(palette_amber),
                replay_gain_track_db: Some(-5.2),
                replay_gain_album_db: Some(-4.8),
                replay_gain_peak: Some(0.91),
                is_instrumental: false,
                is_favorite: false,
                style_tag: Some("folk_guitar".to_string()),
                ..Default::default()
            },
            Track {
                id: "trk-06".to_string(),
                title: "星河漫步 (纯音乐)".to_string(),
                artist: "顾清和".to_string(),
                artist_id: "art-guqinghe".to_string(),
                album: "晨雾青港湾".to_string(),
                album_id: "alb-morning-mist".to_string(),
                duration_ms: 295_000,
                track_number: 1,
                disc_number: 1,
                year: Some(2025),
                codec: "FLAC".to_string(),
                bitrate_kbps: 1620,
                sample_rate: 192000,
                bit_depth: 24,
                channels: 2,
                cover_url: Some("sandbox://cover/morning-mist.webp".to_string()),
                cover_palette: Some(palette_mist.clone()),
                replay_gain_track_db: Some(-2.1),
                replay_gain_album_db: Some(-2.5),
                replay_gain_peak: Some(0.82),
                is_instrumental: true, // 纯音乐无歌词验收用例
                is_favorite: true,
                style_tag: Some("jazz_piano".to_string()),
                ..Default::default()
            },
            Track {
                id: "trk-07".to_string(),
                title: "晨雾微风".to_string(),
                artist: "顾清和".to_string(),
                artist_id: "art-guqinghe".to_string(),
                album: "晨雾青港湾".to_string(),
                album_id: "alb-morning-mist".to_string(),
                duration_ms: 232_000,
                track_number: 2,
                disc_number: 1,
                year: Some(2025),
                codec: "FLAC".to_string(),
                bitrate_kbps: 910,
                sample_rate: 44100,
                bit_depth: 16,
                channels: 2,
                cover_url: Some("sandbox://cover/morning-mist.webp".to_string()),
                cover_palette: Some(palette_mist),
                replay_gain_track_db: Some(-3.4),
                replay_gain_album_db: Some(-2.5),
                replay_gain_peak: Some(0.86),
                is_instrumental: false,
                is_favorite: false,
                style_tag: Some("classical_strings".to_string()),
                ..Default::default()
            },
            Track {
                id: "trk-08".to_string(),
                title: "霓虹雨巷".to_string(),
                artist: "陆知行".to_string(),
                artist_id: "art-luzhixing".to_string(),
                album: "霓虹雨巷".to_string(),
                album_id: "alb-neon-rain".to_string(),
                duration_ms: 248_000,
                track_number: 1,
                disc_number: 1,
                year: Some(2023),
                codec: "MP3".to_string(),
                bitrate_kbps: 320,
                sample_rate: 44100,
                bit_depth: 16,
                channels: 2,
                cover_url: Some("sandbox://cover/neon-rain.webp".to_string()),
                cover_palette: Some(palette_crimson.clone()),
                replay_gain_track_db: Some(-8.2),
                replay_gain_album_db: Some(-8.0),
                replay_gain_peak: Some(0.99),
                is_instrumental: false,
                is_favorite: false,
                style_tag: Some("rock_synth".to_string()),
                ..Default::default()
            },
            Track {
                id: "trk-09".to_string(),
                title: "城市铁道晚安".to_string(),
                artist: "陆知行".to_string(),
                artist_id: "art-luzhixing".to_string(),
                album: "霓虹雨巷".to_string(),
                album_id: "alb-neon-rain".to_string(),
                duration_ms: 198_000,
                track_number: 2,
                disc_number: 1,
                year: Some(2023),
                codec: "AAC".to_string(),
                bitrate_kbps: 256,
                sample_rate: 48000,
                bit_depth: 16,
                channels: 2,
                cover_url: Some("sandbox://cover/neon-rain.webp".to_string()),
                cover_palette: Some(palette_crimson),
                replay_gain_track_db: Some(-7.5),
                replay_gain_album_db: Some(-8.0),
                replay_gain_peak: Some(0.97),
                is_instrumental: false,
                is_favorite: false,
                style_tag: Some("pop_groove".to_string()),
                ..Default::default()
            },
            Track {
                id: "trk-10".to_string(),
                title: "无封面玄墨试音".to_string(),
                artist: "苏墨白".to_string(),
                artist_id: "art-sumobai".to_string(),
                album: "玄墨纯黑".to_string(),
                album_id: "alb-ink-mono".to_string(),
                duration_ms: 185_000,
                track_number: 1,
                disc_number: 1,
                year: Some(2026),
                codec: "WAV".to_string(),
                bitrate_kbps: 1411,
                sample_rate: 44100,
                bit_depth: 16,
                channels: 2,
                cover_url: None, // 显式无封面验收用例
                cover_palette: Some(palette_ink),
                replay_gain_track_db: Some(-4.0),
                replay_gain_album_db: Some(-4.0),
                replay_gain_peak: Some(0.90),
                is_instrumental: false,
                is_favorite: false,
                style_tag: Some("late_night".to_string()),
                ..Default::default()
            },
        ];

        let playlists = vec![
            Playlist {
                id: "pl-midnight".to_string(),
                name: "深夜渡口精选".to_string(),
                description: Some(
                    "适合夜渡深青主题与深夜柔音 EQ 的精选歌单，含跨端进度记忆。".to_string(),
                ),
                cover_url: Some("sandbox://cover/night-ferry.webp".to_string()),
                track_ids: vec![
                    "trk-01".to_string(),
                    "trk-02".to_string(),
                    "trk-03".to_string(),
                    "trk-06".to_string(),
                ],
                progress: Some(PlaylistProgress {
                    playlist_id: "pl-midnight".to_string(),
                    track_id: "trk-02".to_string(),
                    position_ms: 74_500,
                    session_ms: None,
                    finished: false,
                    updated_at_ms: 1_736_000_000_000,
                }),
                updated_at_ms: 1_736_000_000_000,
                ..Default::default()
            },
            Playlist {
                id: "pl-focus".to_string(),
                name: "书房无损专注".to_string(),
                description: Some(
                    "24bit 高解析度器乐与轻柔人声，适合桌面独占模式试听。".to_string(),
                ),
                cover_url: Some("sandbox://cover/morning-mist.webp".to_string()),
                track_ids: vec![
                    "trk-06".to_string(),
                    "trk-07".to_string(),
                    "trk-04".to_string(),
                ],
                progress: Some(PlaylistProgress {
                    playlist_id: "pl-focus".to_string(),
                    track_id: "trk-06".to_string(),
                    position_ms: 120_000,
                    session_ms: None,
                    finished: false,
                    updated_at_ms: 1_736_000_120_000,
                }),
                updated_at_ms: 1_736_000_120_000,
                ..Default::default()
            },
            Playlist {
                id: "pl-commute".to_string(),
                name: "城市通勤电台".to_string(),
                description: Some("用于验证蜂窝弱网自动降档与边听边存缓存命中。".to_string()),
                cover_url: Some("sandbox://cover/neon-rain.webp".to_string()),
                track_ids: vec![
                    "trk-08".to_string(),
                    "trk-09".to_string(),
                    "trk-05".to_string(),
                    "trk-10".to_string(),
                ],
                progress: Some(PlaylistProgress {
                    playlist_id: "pl-commute".to_string(),
                    track_id: "trk-08".to_string(),
                    position_ms: 31_200,
                    session_ms: None,
                    finished: false,
                    updated_at_ms: 1_736_000_240_000,
                }),
                updated_at_ms: 1_736_000_240_000,
                ..Default::default()
            },
        ];

        let favorites: HashSet<String> = tracks
            .iter()
            .filter(|t| t.is_favorite)
            .map(|t| t.id.clone())
            .collect();

        let charts = vec![
            Chart {
                id: "chart-cloud-hot".to_string(),
                platform: "云村榜单".to_string(),
                name: "热歌风向榜".to_string(),
                subtitle: "每日更新 · 演示虚构榜单".to_string(),
                updated_label: "今日 08:00 更新".to_string(),
                tracks: vec![
                    tracks[0].clone(),
                    tracks[1].clone(),
                    tracks[3].clone(),
                    tracks[7].clone(),
                ],
            },
            Chart {
                id: "chart-hires".to_string(),
                platform: "无损殿堂".to_string(),
                name: "Hi-Res 试音榜".to_string(),
                subtitle: "96kHz/192kHz 高解析度推荐".to_string(),
                updated_label: "本周更新".to_string(),
                tracks: vec![tracks[5].clone(), tracks[0].clone(), tracks[2].clone()],
            },
            Chart {
                id: "chart-indie".to_string(),
                platform: "独立电台".to_string(),
                name: "深夜治愈新声".to_string(),
                subtitle: "独立民谣与氛围器乐".to_string(),
                updated_label: "昨日更新".to_string(),
                tracks: vec![tracks[4].clone(), tracks[6].clone(), tracks[8].clone()],
            },
        ];

        let mut lyrics_map = HashMap::new();
        lyrics_map.insert(
            "trk-01".to_string(),
            parse_lrc(
                "trk-01",
                r#"
[00:02.00]<00:02.00>夜<00:02.60>色<00:03.20>漫过<00:04.10>深青<00:05.00>渡口
[00:02.00]Night drifts across the deep teal ferry
[00:08.50]<00:08.50>灯<00:09.10>塔<00:09.70>在<00:10.30>远岸<00:11.20>轻轻<00:12.00>闪烁
[00:08.50]The lighthouse softly flickers on the far shore
[00:16.00]<00:16.00>把<00:16.50>未<00:17.00>说完<00:17.80>的心事<00:18.90>折进<00:19.80>海风
[00:16.00]Folding unspoken thoughts into the sea breeze
"#,
                None,
            ),
        );
        lyrics_map.insert(
            "trk-02".to_string(),
            parse_lrc(
                "trk-02",
                r#"
[00:01.50]<00:01.50>一<00:02.00>群<00:02.50>嗜睡<00:03.20>的<00:03.70>星光<00:04.50>落下
[00:01.50]A cluster of sleepy starlight falls gently
[00:07.80]<00:07.80>我<00:08.30>在<00:08.90>琴键<00:09.80>上<00:10.40>写下<00:11.20>一首<00:12.00>夜曲
[00:07.80]I write a nocturne across the piano keys
"#,
                None,
            ),
        );
        lyrics_map.insert(
            "trk-06".to_string(),
            LyricDocument {
                track_id: "trk-06".to_string(),
                offset_ms: 0,
                is_word_timed: false,
                is_instrumental: true,
                lines: Vec::new(),
            },
        );

        let mut comments = HashMap::new();
        comments.insert(
            "trk-01".to_string(),
            vec![
                Comment {
                    id: "cmt-1".to_string(),
                    author: "夜渡听风人".to_string(),
                    avatar_color: "#2C7A7B".to_string(),
                    content: "切到夜渡深青主题配上 24bit 独占模式，前奏海浪一出来整个人都静下来了。".to_string(),
                    liked_count: 1842,
                    created_at: "2025-11-18".to_string(),
                    is_hot: true,
                },
                Comment {
                    id: "cmt-2".to_string(),
                    author: "窗边有猫".to_string(),
                    avatar_color: "#4A5568".to_string(),
                    content: "下班坐末班地铁回家，蜂窝网自动切 192k 也没断流，回到家连上 Wi-Fi 下一首立刻变回无损。".to_string(),
                    liked_count: 936,
                    created_at: "2025-12-03".to_string(),
                    is_hot: true,
                },
                Comment {
                    id: "cmt-3".to_string(),
                    author: "木鱼与星河".to_string(),
                    avatar_color: "#805AD5".to_string(),
                    content: "逐字歌词和水面着色器同步起伏的感觉太治愈了。".to_string(),
                    liked_count: 421,
                    created_at: "2026-01-12".to_string(),
                    is_hot: false,
                },
                Comment {
                    id: "cmt-4".to_string(),
                    author: "黑胶收藏家".to_string(),
                    avatar_color: "#C05621".to_string(),
                    content: "第二段副歌低频下潜很克制，建议配合原声或深夜柔音预设听。".to_string(),
                    liked_count: 215,
                    created_at: "2026-02-05".to_string(),
                    is_hot: false,
                },
            ],
        );

        let outputs = vec![
            OutputTarget {
                id: "out-local".to_string(),
                name: "本机高解析输出".to_string(),
                kind: OutputTargetKind::Local,
                room: None,
                is_online: true,
                supports_handoff: true,
                volume_percent: 78,
            },
            OutputTarget {
                id: "out-xiaoai-living".to_string(),
                name: "客厅小爱 Pro (模拟)".to_string(),
                kind: OutputTargetKind::Speaker,
                room: Some("客厅".to_string()),
                is_online: true,
                supports_handoff: true,
                volume_percent: 45,
            },
            OutputTarget {
                id: "out-tv-bedroom".to_string(),
                name: "卧室电视 (模拟)".to_string(),
                kind: OutputTargetKind::Tv,
                room: Some("卧室".to_string()),
                is_online: true,
                supports_handoff: true,
                volume_percent: 32,
            },
        ];

        Self {
            tracks,
            albums,
            artists,
            playlists: RwLock::new(playlists),
            favorites: RwLock::new(favorites),
            charts,
            lyrics: RwLock::new(lyrics_map),
            comments,
            outputs,
            faults: RwLock::new(SandboxFaultConfig::default()),
        }
    }

    /// 更新边缘故障注入配置。
    pub fn set_fault_config(&self, config: SandboxFaultConfig) {
        if let Ok(mut guard) = self.faults.write() {
            *guard = config;
        }
    }

    /// 获取当前边缘故障注入配置。
    pub fn fault_config(&self) -> SandboxFaultConfig {
        self.faults.read().map(|g| g.clone()).unwrap_or_default()
    }

    fn apply_simulated_latency(&self) {
        let delay = self.fault_config().simulated_latency_ms;
        if delay > 0 {
            thread::sleep(Duration::from_millis(delay.min(5_000)));
        }
    }

    fn apply_track_faults(&self, mut track: Track) -> Track {
        let faults = self.fault_config();
        if faults.hide_covers {
            track.cover_url = None;
        }
        if let Ok(favs) = self.favorites.read() {
            track.is_favorite = favs.contains(&track.id);
        }
        track
    }
}

impl MusicRepository for SandboxRepository {
    fn ping(&self) -> TfResult<PingInfo> {
        self.apply_simulated_latency();
        Ok(PingInfo {
            server_id: "sandbox-trackferry-demo".to_string(),
            version: "2.4.0-sandbox".to_string(),
            client_proto: 1,
            name: Some("TrackFerry 免登录演示曲库".to_string()),
            multi_user: false,
            capabilities: Default::default(),
        })
    }

    fn active_route(&self) -> NetworkRoute {
        self.fault_config()
            .forced_route
            .unwrap_or(NetworkRoute::Lan)
    }

    fn active_quality(&self) -> AudioQuality {
        let faults = self.fault_config();
        let base = match self.active_route() {
            NetworkRoute::Lan => AudioQuality::Original,
            NetworkRoute::Wan => AudioQuality::Kbps192,
            NetworkRoute::Offline => AudioQuality::Original,
        };
        if faults.simulate_weak_network_downgrade {
            base.downgrade()
        } else {
            base
        }
    }

    fn sync_library(&self, since_version: u64) -> TfResult<LibrarySyncDelta> {
        self.apply_simulated_latency();
        if since_version >= 1 {
            return Ok(LibrarySyncDelta {
                library_version: 1,
                full_reset: false,
                has_more: false,
                next_cursor: 0,
                upsert_tracks: vec![],
                delete_track_ids: vec![],
                upsert_albums: vec![],
                delete_album_ids: vec![],
                upsert_artists: vec![],
                delete_artist_ids: vec![],
                upsert_playlists: vec![],
                delete_playlist_ids: vec![],
                ..Default::default()
            });
        }
        Ok(LibrarySyncDelta {
            library_version: 1,
            full_reset: true,
            has_more: false,
            next_cursor: 0,
            upsert_tracks: self.list_tracks()?,
            delete_track_ids: vec![],
            upsert_albums: self.list_albums()?,
            delete_album_ids: vec![],
            upsert_artists: self.list_artists()?,
            delete_artist_ids: vec![],
            upsert_playlists: self.list_playlists()?,
            delete_playlist_ids: vec![],
            ..Default::default()
        })
    }

    fn list_tracks(&self) -> TfResult<Vec<Track>> {
        self.apply_simulated_latency();
        Ok(self
            .tracks
            .iter()
            .cloned()
            .map(|t| self.apply_track_faults(t))
            .collect())
    }

    fn list_albums(&self) -> TfResult<Vec<Album>> {
        self.apply_simulated_latency();
        let hide = self.fault_config().hide_covers;
        Ok(self
            .albums
            .iter()
            .cloned()
            .map(|mut a| {
                if hide {
                    a.cover_url = None;
                }
                a
            })
            .collect())
    }

    fn list_artists(&self) -> TfResult<Vec<Artist>> {
        self.apply_simulated_latency();
        Ok(self.artists.clone())
    }

    fn list_playlists(&self) -> TfResult<Vec<Playlist>> {
        self.apply_simulated_latency();
        let guard = self
            .playlists
            .read()
            .map_err(|_| TfError::Internal("沙盒歌单读锁异常".to_string()))?;
        Ok(guard.clone())
    }

    fn list_favorites(&self) -> TfResult<Vec<String>> {
        let guard = self
            .favorites
            .read()
            .map_err(|_| TfError::Internal("沙盒收藏读锁异常".to_string()))?;
        Ok(guard.iter().cloned().collect())
    }

    fn toggle_favorite(&self, track_id: &str) -> TfResult<bool> {
        let mut guard = self
            .favorites
            .write()
            .map_err(|_| TfError::Internal("沙盒收藏写锁异常".to_string()))?;
        if guard.contains(track_id) {
            guard.remove(track_id);
            Ok(false)
        } else {
            guard.insert(track_id.to_string());
            Ok(true)
        }
    }

    fn list_charts(&self) -> TfResult<Vec<Chart>> {
        self.apply_simulated_latency();
        Ok(self.charts.clone())
    }

    fn search_online(&self, query: &str, page: u32) -> TfResult<OnlineSearchResult> {
        self.apply_simulated_latency();
        let q = query.trim().to_lowercase();
        let matched: Vec<Track> = self
            .tracks
            .iter()
            .filter(|t| {
                q.is_empty()
                    || t.title.to_lowercase().contains(&q)
                    || t.artist.to_lowercase().contains(&q)
                    || t.album.to_lowercase().contains(&q)
            })
            .cloned()
            .map(|t| self.apply_track_faults(t))
            .collect();
        Ok(OnlineSearchResult {
            query: query.to_string(),
            page: page.max(1),
            source_summary: vec![
                "云村演示源".to_string(),
                "Hi-Res 试音源".to_string(),
                "独立电台源".to_string(),
            ],
            tracks: matched,
        })
    }

    fn get_lyrics(&self, track_id: &str) -> TfResult<LyricDocument> {
        self.apply_simulated_latency();
        let guard = self
            .lyrics
            .read()
            .map_err(|_| TfError::Internal("沙盒歌词读锁异常".to_string()))?;
        if let Some(doc) = guard.get(track_id) {
            return Ok(doc.clone());
        }
        // 未专门配置的非纯音乐返回默认双行演示歌词
        Ok(parse_lrc(
            track_id,
            "[00:02.00]这是一首免登录演示模式曲目\n[00:02.00]This is an offline sandbox demo track\n[00:08.00]支持逐字高亮、偏移调节与全端一致体验\n",
            None,
        ))
    }

    fn set_lyric_offset(&self, track_id: &str, offset_ms: i64) -> TfResult<i64> {
        let mut guard = self
            .lyrics
            .write()
            .map_err(|_| TfError::Internal("沙盒歌词写锁异常".to_string()))?;
        let entry = guard
            .entry(track_id.to_string())
            .or_insert_with(|| LyricDocument {
                track_id: track_id.to_string(),
                offset_ms: 0,
                is_word_timed: false,
                is_instrumental: false,
                lines: Vec::new(),
            });
        entry.offset_ms = offset_ms;
        Ok(offset_ms)
    }

    fn get_comments(&self, track_id: &str, page: u32, page_size: u32) -> TfResult<CommentPage> {
        self.apply_simulated_latency();
        let all = self
            .comments
            .get(track_id)
            .or_else(|| self.comments.get("trk-01"))
            .cloned()
            .unwrap_or_default();
        let page = page.max(1);
        let page_size = page_size.max(1);
        let start = ((page - 1) * page_size) as usize;
        let items: Vec<Comment> = all
            .iter()
            .skip(start)
            .take(page_size as usize)
            .cloned()
            .collect();
        let total = all.len() as u32;
        let has_more = (start + items.len()) < all.len();
        Ok(CommentPage {
            track_id: track_id.to_string(),
            page,
            page_size,
            total,
            has_more,
            items,
        })
    }

    fn list_output_targets(&self) -> TfResult<Vec<OutputTarget>> {
        Ok(self.outputs.clone())
    }

    fn save_playlist_progress(&self, progress: PlaylistProgress) -> TfResult<()> {
        let mut guard = self
            .playlists
            .write()
            .map_err(|_| TfError::Internal("沙盒歌单写锁异常".to_string()))?;
        if let Some(pl) = guard.iter_mut().find(|p| p.id == progress.playlist_id) {
            pl.progress = Some(progress.clone());
            pl.updated_at_ms = progress.updated_at_ms;
        }
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn sandbox_provides_full_dataset_and_fault_injection() {
        let repo = SandboxRepository::new();
        assert!(repo.list_tracks().unwrap().len() >= 10);
        assert_eq!(repo.list_playlists().unwrap().len(), 3);
        assert_eq!(repo.list_output_targets().unwrap().len(), 3);
        assert_eq!(repo.list_charts().unwrap().len(), 3);

        // 纯音乐曲目无歌词
        let inst_lrc = repo.get_lyrics("trk-06").unwrap();
        assert!(inst_lrc.is_instrumental);
        assert!(inst_lrc.lines.is_empty());

        // 分页热评
        let p1 = repo.get_comments("trk-01", 1, 2).unwrap();
        assert_eq!(p1.items.len(), 2);
        assert!(p1.has_more);
        let p2 = repo.get_comments("trk-01", 2, 2).unwrap();
        assert_eq!(p2.items.len(), 2);
        assert!(!p2.has_more);

        // 故障注入：模拟公网 + 弱网降档 + 隐藏封面
        repo.set_fault_config(SandboxFaultConfig {
            simulated_latency_ms: 0,
            forced_route: Some(NetworkRoute::Wan),
            simulate_weak_network_downgrade: true,
            hide_covers: true,
            force_offline_cache_hit: true,
        });
        assert_eq!(repo.active_route(), NetworkRoute::Wan);
        assert_eq!(repo.active_quality(), AudioQuality::Kbps128);
        assert!(repo
            .list_tracks()
            .unwrap()
            .iter()
            .all(|t| t.cover_url.is_none()));
    }
}
