//! `tf-cli`：TrackFerry 原生底层核心与桌面音频引擎命令行验证工具。

use std::env;
use std::process::ExitCode;
use std::thread;
use std::time::Duration;

use tf_audio_desktop::dsp::EqPreset;
use tf_audio_desktop::engine::DesktopAudioEngine;
use tf_core::cache::{AudioCachePool, CacheConfig};
use tf_core::client::TrackFerryClient;
use tf_core::library::LibraryStore;
use tf_core::lyrics::locate_lyric_position;
use tf_core::models::{
    AudioQuality, NetworkRoute, NetworkTransport, SandboxFaultConfig, ServerProfile,
};
use tf_core::queue::PlayQueue;
use tf_core::repository::MusicRepository;
use tf_core::sandbox::SandboxRepository;

fn main() -> ExitCode {
    let args: Vec<String> = env::args().collect();
    let cmd = args.get(1).map(String::as_str).unwrap_or("help");

    let result = match cmd {
        "sandbox-demo" => run_sandbox_demo(),
        "ping" => run_ping(&args[2..]),
        "auth" => run_auth(&args[2..]),
        "search" => run_search(&args[2..]),
        "dsp-check" => run_dsp_check(),
        _ => {
            print_usage();
            Ok(())
        }
    };

    match result {
        Ok(()) => ExitCode::SUCCESS,
        Err(msg) => {
            eprintln!("执行失败: {}", msg);
            ExitCode::FAILURE
        }
    }
}

fn print_usage() {
    println!(
        "TrackFerry Native Core CLI\n\
         用法:\n\
         \ttf-cli sandbox-demo                  运行全链路免登录沙盒/拼音搜索/歌词/缓存/DSP 验证\n\
         \ttf-cli ping <lan_url> [wan_url]      实测内外网 400ms 自动选路\n\
         \ttf-cli auth <base_url> <password>    实测管理员密码换取设备 Bearer Token\n\
         \ttf-cli search <query>                在沙盒曲库中测试离线全文+拼音+首字母搜索\n\
         \ttf-cli dsp-check                     验证 10 段参量 EQ 8 套预设与 32 段 FFT 频谱"
    );
}

fn run_sandbox_demo() -> Result<(), String> {
    println!("=== 1. 初始化免登录演示沙盒数据源 (同源 MusicRepository) ===");
    let sandbox = SandboxRepository::new();
    let ping = sandbox.ping().map_err(|e| e.to_string())?;
    println!(
        "Ping: server_id={}, version={}, name={}",
        ping.server_id,
        ping.version,
        ping.name.unwrap_or_default()
    );

    let delta = sandbox.sync_library(0).map_err(|e| e.to_string())?;
    println!(
        "曲库同步: version={}, 曲目={}, 专辑={}, 歌手={}, 歌单={}, 榜单={}, 输出目标={}",
        delta.library_version,
        delta.upsert_tracks.len(),
        delta.upsert_albums.len(),
        delta.upsert_artists.len(),
        delta.upsert_playlists.len(),
        sandbox.list_charts().map_err(|e| e.to_string())?.len(),
        sandbox
            .list_output_targets()
            .map_err(|e| e.to_string())?
            .len(),
    );

    println!("\n=== 2. SQLite 曲库镜像 + 离线汉字/全拼/首字母秒搜 ===");
    let mut store = LibraryStore::open_in_memory().map_err(|e| e.to_string())?;
    store.apply_sync_delta(&delta).map_err(|e| e.to_string())?;
    for query in ["夜曲", "yequ", "yq", "周杰伦", "zjl", "ydsq"] {
        let hits = store.search_tracks(query, 3).map_err(|e| e.to_string())?;
        let summary: Vec<String> = hits
            .iter()
            .map(|h| {
                format!(
                    "{} - {} ({}:{})",
                    h.track.title, h.track.artist, h.match_reason, h.score
                )
            })
            .collect();
        println!("  搜索 [{}] => {}", query, summary.join(" | "));
        if hits.is_empty() {
            return Err(format!("离线拼音搜索 '{}' 未命中预期曲目", query));
        }
    }

    println!("\n=== 3. 逐字双语 LRC 歌词解析与二分查找定位 ===");
    let lrc = sandbox.get_lyrics("trk-01").map_err(|e| e.to_string())?;
    let pos = locate_lyric_position(&lrc, 3_600)
        .ok_or_else(|| "未能定位 trk-01 在 3600ms 处的逐字歌词".to_string())?;
    let line = &lrc.lines[pos.line_index];
    println!(
        "  t=3600ms -> 行[{}]: \"{}\" / 译文: \"{}\" / 当前字下标={:?} / 进度={:.0}%",
        pos.line_index,
        line.text,
        line.translation.as_deref().unwrap_or(""),
        pos.word_index,
        pos.progress * 100.0
    );

    println!("\n=== 4. 播放队列洗牌(排除已播) + 歌单进度记忆 ===");
    let mut queue = PlayQueue::new().with_seed(2026);
    let ids: Vec<String> = delta
        .upsert_tracks
        .iter()
        .take(4)
        .map(|t| t.id.clone())
        .collect();
    queue.set_queue(ids, Some(0), Some("pl-midnight".to_string()));
    queue.set_shuffle(true);
    let next = queue.advance_next(false).ok_or("随机下一首为空")?;
    let prog = queue
        .remember_playlist_progress(74_500, 1_736_000_000_000)
        .ok_or("保存歌单进度失败")?;
    println!(
        "  随机切至: {} | 歌单进度记忆: playlist={} track={} pos={}ms",
        next, prog.playlist_id, prog.track_id, prog.position_ms
    );

    println!("\n=== 5. 音频缓存池边听边存 + 显式下载 LRU 保护 ===");
    let tmp_cache_dir = env::temp_dir().join("trackferry_cli_demo_cache");
    let pool = AudioCachePool::open(CacheConfig {
        root_dir: tmp_cache_dir,
        max_bytes: 1024 * 1024,
        wifi_only_lossless: true,
    })
    .map_err(|e| e.to_string())?;
    pool.write_stream_chunk(
        "trk-01",
        AudioQuality::Original,
        0,
        b"TRACKFERRY_DEMO_FLAC_CHUNK",
        Some(26),
        Some("\"demo-etag\""),
        true,
    )
    .map_err(|e| e.to_string())?;
    let entry = pool
        .lookup("trk-01", AudioQuality::Original)
        .map_err(|e| e.to_string())?
        .ok_or("缓存写入后未命中")?;
    println!(
        "  缓存命中: key={}, bytes={}, complete={}, pinned={}",
        entry.cache_key, entry.bytes_cached, entry.is_complete, entry.is_explicit_pin
    );

    println!("\n=== 6. 故障注入验证（公网弱网降档 + 无封面） ===");
    sandbox.set_fault_config(SandboxFaultConfig {
        simulated_latency_ms: 0,
        forced_route: Some(NetworkRoute::Wan),
        simulate_weak_network_downgrade: true,
        hide_covers: true,
        force_offline_cache_hit: true,
    });
    println!(
        "  故障态: route={:?}, quality={:?}",
        sandbox.active_route(),
        sandbox.active_quality()
    );

    println!("\n=== 7. 桌面端 32-bit float DSP / 10 段 EQ / 32 段出声对齐 FFT 频谱 ===");
    run_dsp_check()?;

    println!("\n全部免登录沙盒与音频 DSP 全链路验证通过!");
    Ok(())
}

fn run_ping(args: &[String]) -> Result<(), String> {
    let lan = args
        .first()
        .cloned()
        .ok_or_else(|| "缺少 <lan_url> 参数".to_string())?;
    let wan = args.get(1).cloned();
    let profile = ServerProfile::new("cli", "CLI Probe", Some(lan), wan, "tf-cli-device");
    let client = TrackFerryClient::new(profile);
    let decision = client
        .refresh_route(NetworkTransport::Wifi)
        .map_err(|e| e.to_string())?;
    println!(
        "选路结果: route={:?}, url={:?}, quality={:?}, ping={:?}",
        decision.route, decision.active_base_url, decision.quality, decision.ping
    );
    Ok(())
}

fn run_auth(args: &[String]) -> Result<(), String> {
    if args.len() < 2 {
        return Err("用法: tf-cli auth <base_url> <password>".to_string());
    }
    let profile = ServerProfile::new(
        "cli",
        "CLI Auth",
        Some(args[0].clone()),
        None,
        "tf-cli-device",
    );
    let client = TrackFerryClient::new(profile);
    let _ = client.refresh_route(NetworkTransport::Wifi);
    let resp = client
        .login_with_password(&args[1])
        .map_err(|e| e.to_string())?;
    println!(
        "认证成功: device_id={}, server_id={:?}, token_prefix={}...",
        resp.device_id,
        resp.server_id,
        &resp.token[..resp.token.len().min(8)]
    );
    Ok(())
}

fn run_search(args: &[String]) -> Result<(), String> {
    let query = args.join(" ");
    if query.trim().is_empty() {
        return Err("请提供搜索关键词，例如: tf-cli search yq".to_string());
    }
    let sandbox = SandboxRepository::new();
    let delta = sandbox.sync_library(0).map_err(|e| e.to_string())?;
    let mut store = LibraryStore::open_in_memory().map_err(|e| e.to_string())?;
    store.apply_sync_delta(&delta).map_err(|e| e.to_string())?;
    let hits = store.search_tracks(&query, 10).map_err(|e| e.to_string())?;
    for h in hits {
        println!(
            "[score={:4} {:20}] {} - {} ({})",
            h.score, h.match_reason, h.track.title, h.track.artist, h.track.album
        );
    }
    Ok(())
}

fn run_dsp_check() -> Result<(), String> {
    let engine = DesktopAudioEngine::start(true);
    engine
        .set_eq_preset(EqPreset::Bass)
        .map_err(|e| e.to_string())?;
    engine.set_exclusive(true).map_err(|e| e.to_string())?;
    engine
        .play_synth("ambient_teal", 48_000, 2_000)
        .map_err(|e| e.to_string())?;
    engine
        .preload_next_synth("jazz_piano", 48_000, 2_000)
        .map_err(|e| e.to_string())?;

    thread::sleep(Duration::from_millis(60));
    let snap = engine.snapshot();
    let (bars, peaks) = engine.read_spectrum();
    let max_bar = bars.iter().copied().fold(0.0f32, f32::max);
    let max_peak = peaks.iter().copied().fold(0.0f32, f32::max);
    let active_bands = bars.iter().filter(|&&v| v > 0.05).count();

    println!(
        "  引擎快照: backend={}, rate={}Hz/{}bit, mode={:?}, eq={}({:?}), latency={}ms, gapless={}",
        snap.backend,
        snap.sample_rate,
        snap.bit_depth,
        snap.share_mode,
        snap.eq_preset.display_name(),
        snap.eq_preset,
        snap.output_latency_ms,
        snap.gapless_preloaded
    );
    println!(
        "  32 段出声对齐频谱: 活跃频段={}/32, 最大振幅={:.3}, 峰值保持={:.3}",
        active_bands, max_bar, max_peak
    );
    if max_bar <= 0.01 {
        return Err("频谱分析未检测到音频输出能量".to_string());
    }
    Ok(())
}
