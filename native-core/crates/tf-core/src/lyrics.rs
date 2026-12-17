//! LRC 与逐字歌词解析器、双语翻译合并、偏移量读写与二分查找高亮定位。

use std::collections::BTreeMap;

use serde::{Deserialize, Serialize};

use crate::models::{LyricDocument, LyricLine, WordTiming};

/// 当前播放时刻对应的歌词高亮定位结果。
#[derive(Debug, Clone, PartialEq)]
pub struct LyricPosition {
    /// 当前高亮行下标。
    pub line_index: usize,
    /// 当前行内逐字高亮下标（仅逐字歌词存在）。
    pub word_index: Option<usize>,
    /// 当前高亮字或当前行的插值进度 `[0.0, 1.0]`。
    pub progress: f32,
}

/// 解析 LRC 文本（可选传入独立翻译 LRC 文本），支持：
/// - 标准 `[mm:ss.xx]` / `[mm:ss.xxx]` 行时间标签（含单行多时间标签展开）；
/// - 逐字 `<mm:ss.xx>` 时间标签（自动生成 `WordTiming` 区间）；
/// - `[offset:±ms]` 元标签；
/// - 同时间戳双语翻译自动合并（既支持同文件重复时间戳，也支持传入独立 `translation_lrc`）。
pub fn parse_lrc(
    track_id: impl Into<String>,
    raw_lrc: &str,
    translation_lrc: Option<&str>,
) -> LyricDocument {
    let mut offset_ms: i64 = 0;
    let mut raw_entries: Vec<(u64, String, Vec<WordTiming>)> = Vec::new();
    let mut is_word_timed = false;

    for raw_line in raw_lrc.lines() {
        let line = raw_line.trim();
        if line.is_empty() {
            continue;
        }
        if let Some(off) = parse_offset_tag(line) {
            offset_ms = off.clamp(-60_000, 60_000);
            continue;
        }

        let (timestamps, body) = extract_line_timestamps(line);
        if timestamps.is_empty() || body.is_empty() {
            continue;
        }

        let (clean_text, words) = parse_word_timings(body);
        if !words.is_empty() {
            is_word_timed = true;
        }
        for ts in timestamps {
            raw_entries.push((ts, clean_text.clone(), words.clone()));
        }
    }

    // 合并同一时间戳的多行（第二行视为双语翻译）
    let mut grouped: BTreeMap<u64, LyricLine> = BTreeMap::new();
    for (ts, text, words) in raw_entries {
        if let Some(existing) = grouped.get_mut(&ts) {
            if existing.translation.is_none() && !text.is_empty() && existing.text != text {
                existing.translation = Some(text);
            }
        } else {
            grouped.insert(
                ts,
                LyricLine {
                    start_ms: ts,
                    end_ms: None,
                    text,
                    translation: None,
                    words,
                },
            );
        }
    }

    // 若提供独立翻译 LRC，则按最接近时间戳合并
    if let Some(trans_raw) = translation_lrc {
        for raw_line in trans_raw.lines() {
            let line = raw_line.trim();
            let (timestamps, body) = extract_line_timestamps(line);
            let trans_text = body.trim();
            if trans_text.is_empty() {
                continue;
            }
            for ts in timestamps {
                if let Some(exact) = grouped.get_mut(&ts) {
                    exact.translation = Some(trans_text.to_string());
                } else if let Some((_, nearest)) = grouped
                    .iter_mut()
                    .min_by_key(|(k, _)| k.abs_diff(ts))
                    .filter(|(k, _)| k.abs_diff(ts) <= 150)
                {
                    nearest.translation = Some(trans_text.to_string());
                }
            }
        }
    }

    let mut lines: Vec<LyricLine> = grouped.into_values().collect();
    for index in 0..lines.len() {
        let end = lines.get(index + 1).map_or_else(
            || lines[index].start_ms.saturating_add(5000),
            |line| line.start_ms,
        );
        let line = &mut lines[index];
        line.end_ms = Some(end);
        for word_index in 0..line.words.len() {
            let start = line.words[word_index].start_ms;
            let word_end = line
                .words
                .get(word_index + 1)
                .map_or_else(|| end.max(start.saturating_add(250)), |word| word.start_ms);
            line.words[word_index].end_ms = word_end.max(start.saturating_add(80));
        }
    }

    let is_instrumental = lines.is_empty();
    LyricDocument {
        track_id: track_id.into(),
        offset_ms,
        is_word_timed,
        is_instrumental,
        lines,
    }
}

#[derive(Deserialize)]
pub(crate) struct LyricsRequest {
    #[serde(default)]
    id: String,
    lrc: String,
    translation: Option<String>,
    #[serde(default)]
    bake_offset: bool,
    #[serde(default)]
    user_offset: i64,
    #[serde(default)]
    instrumental: bool,
}

#[derive(Serialize)]
pub(crate) struct ClientLyrics {
    #[serde(flatten)]
    document: LyricDocument,
    plain_lines: Vec<String>,
}

pub(crate) fn parse_client_lyrics(request: LyricsRequest) -> ClientLyrics {
    let translation = request.translation.as_deref();
    let source = if request.instrumental {
        ""
    } else {
        &request.lrc
    };
    let mut document = parse_lrc(request.id, source, translation);
    let mut plain_lines = Vec::new();
    if document.lines.is_empty() {
        plain_lines.extend(
            source
                .lines()
                .map(str::trim)
                .filter(|line| !line.is_empty() && !is_metadata(line))
                .map(str::to_owned),
        );
        document.is_instrumental = plain_lines.is_empty();
    }
    if request.bake_offset {
        let embedded = document.offset_ms;
        let shifted = |value: u64| value.saturating_add_signed(embedded.saturating_neg());
        for line in &mut document.lines {
            line.start_ms = shifted(line.start_ms);
            line.end_ms = line.end_ms.map(shifted);
            for word in &mut line.words {
                word.start_ms = shifted(word.start_ms);
                word.end_ms = shifted(word.end_ms);
            }
        }
        document.offset_ms = 0;
    }
    document.offset_ms = document.offset_ms.saturating_add(request.user_offset);
    ClientLyrics {
        document,
        plain_lines,
    }
}

fn is_metadata(line: &str) -> bool {
    line.strip_prefix('[')
        .and_then(|value| value.strip_suffix(']'))
        .and_then(|value| value.split_once(':'))
        .is_some_and(|(name, _)| {
            !name.trim().is_empty() && name.trim().bytes().all(|byte| byte.is_ascii_alphabetic())
        })
}

/// 将 `LyricDocument` 写回标准 LRC 文本（包含最新 `[offset:xxx]`）。
pub fn serialize_lrc(doc: &LyricDocument) -> String {
    let mut out = String::new();
    if doc.offset_ms != 0 {
        out.push_str(&format!("[offset:{}]\n", doc.offset_ms));
    }
    for line in &doc.lines {
        out.push_str(&format!("[{}]", format_timestamp(line.start_ms)));
        if line.words.is_empty() {
            out.push_str(&line.text);
        } else {
            for w in &line.words {
                out.push_str(&format!("<{}>{}", format_timestamp(w.start_ms), w.text));
            }
        }
        out.push('\n');
        if let Some(trans) = &line.translation {
            out.push_str(&format!("[{}]{}\n", format_timestamp(line.start_ms), trans));
        }
    }
    out
}

/// 二分查找当前播放时刻对应的高亮行与逐字进度（自动应用 `doc.offset_ms`）。
pub fn locate_lyric_position(doc: &LyricDocument, position_ms: u64) -> Option<LyricPosition> {
    if doc.lines.is_empty() {
        return None;
    }

    // offset_ms > 0 表示歌词提前出现
    let effective_ms = (position_ms as i64 + doc.offset_ms).max(0) as u64;

    // 二分查找最后一个 start_ms <= effective_ms 的行
    let idx = doc.lines.partition_point(|l| l.start_ms <= effective_ms);
    if idx == 0 {
        return None;
    }
    let line_index = idx - 1;
    let line = &doc.lines[line_index];

    if !line.words.is_empty() {
        let w_idx = line.words.partition_point(|w| w.start_ms <= effective_ms);
        if w_idx == 0 {
            return Some(LyricPosition {
                line_index,
                word_index: Some(0),
                progress: 0.0,
            });
        }
        let word_index = w_idx - 1;
        let word = &line.words[word_index];
        let span = word.end_ms.saturating_sub(word.start_ms).max(1);
        let progress =
            (effective_ms.saturating_sub(word.start_ms) as f32 / span as f32).clamp(0.0, 1.0);
        return Some(LyricPosition {
            line_index,
            word_index: Some(word_index),
            progress,
        });
    }

    let line_end = line.end_ms.unwrap_or(line.start_ms + 3_000);
    let span = line_end.saturating_sub(line.start_ms).max(1);
    let progress =
        (effective_ms.saturating_sub(line.start_ms) as f32 / span as f32).clamp(0.0, 1.0);
    Some(LyricPosition {
        line_index,
        word_index: None,
        progress,
    })
}

fn parse_offset_tag(line: &str) -> Option<i64> {
    let (name, value) = line.strip_prefix('[')?.strip_suffix(']')?.split_once(':')?;
    name.trim().eq_ignore_ascii_case("offset").then_some(())?;
    value.trim().parse().ok()
}

fn extract_line_timestamps(mut line: &str) -> (Vec<u64>, &str) {
    let mut timestamps = Vec::new();
    while line.starts_with('[') {
        if let Some(close) = line.find(']') {
            let tag = &line[1..close];
            if let Some(ms) = parse_timestamp_str(tag) {
                timestamps.push(ms);
                line = &line[close + 1..];
                continue;
            }
        }
        break;
    }
    (timestamps, line.trim())
}

fn parse_word_timings(body: &str) -> (String, Vec<WordTiming>) {
    if !body.contains('<') {
        return (body.to_string(), Vec::new());
    }

    let mut words: Vec<WordTiming> = Vec::new();
    let mut plain = String::new();
    let mut rest = body;

    while let Some(open) = rest.find('<') {
        if open > 0 {
            let prefix = &rest[..open];
            plain.push_str(prefix);
        }
        let after_open = &rest[open + 1..];
        let Some(close) = after_open.find('>') else {
            plain.push_str(&rest[open..]);
            break;
        };
        let tag = &after_open[..close];
        let after_tag = &after_open[close + 1..];
        let next_open = after_tag.find('<').unwrap_or(after_tag.len());
        let segment = &after_tag[..next_open];

        if let Some(ms) = parse_timestamp_str(tag) {
            if let Some(prev) = words.last_mut() {
                prev.end_ms = ms.max(prev.start_ms);
            }
            if !segment.is_empty() {
                plain.push_str(segment);
                words.push(WordTiming {
                    start_ms: ms,
                    end_ms: ms,
                    text: segment.to_string(),
                });
            }
        } else {
            plain.push('<');
            plain.push_str(tag);
            plain.push('>');
            plain.push_str(segment);
        }
        rest = &after_tag[next_open..];
    }

    (plain, words)
}

fn parse_timestamp_str(s: &str) -> Option<u64> {
    let (min_str, sec_part) = s.trim().split_once(':')?;
    let minutes: u64 = min_str.parse().ok()?;
    let (sec_str, frac_str) = match sec_part.split_once(['.', ':']) {
        Some((a, b)) => (a, b),
        None => (sec_part, "0"),
    };
    let seconds: u64 = sec_str.parse().ok()?;
    if seconds >= 60 || min_str.len() > 4 || sec_str.len() > 2 || frac_str.len() > 3 {
        return None;
    }
    if !frac_str.bytes().all(|byte| byte.is_ascii_digit()) {
        return None;
    }
    let frac_ms: u64 = match frac_str.len() {
        0 => 0,
        1 => frac_str.parse::<u64>().ok()? * 100,
        2 => frac_str.parse::<u64>().ok()? * 10,
        _ => frac_str[..3].parse::<u64>().ok()?,
    };
    minutes
        .checked_mul(60_000)?
        .checked_add(seconds.checked_mul(1_000)?)?
        .checked_add(frac_ms)
}

fn format_timestamp(ms: u64) -> String {
    let minutes = ms / 60_000;
    let seconds = (ms % 60_000) / 1_000;
    let centis = (ms % 1_000) / 10;
    format!("{:02}:{:02}.{:02}", minutes, seconds, centis)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_word_timed_bilingual_lrc_and_locates_with_offset() {
        let raw = r#"
[offset:200]
[00:01.00]<00:01.00>夜<00:01.50>渡<00:02.00>深<00:02.50>青
[00:01.00]Night Ferry Across Deep Teal
[00:04.00]<00:04.00>海<00:04.60>风<00:05.20>吹过
"#;
        let doc = parse_lrc("trk-1", raw, None);
        assert_eq!(doc.offset_ms, 200);
        assert!(doc.is_word_timed);
        assert_eq!(doc.lines.len(), 2);
        assert_eq!(doc.lines[0].text, "夜渡深青");
        assert_eq!(
            doc.lines[0].translation.as_deref(),
            Some("Night Ferry Across Deep Teal")
        );
        assert_eq!(doc.lines[0].words.len(), 4);

        // position_ms = 1400 + offset 200 = 1600ms -> 落在第二个字 "渡" [1500..2000]
        let pos = locate_lyric_position(&doc, 1_400).unwrap();
        assert_eq!(pos.line_index, 0);
        assert_eq!(pos.word_index, Some(1));
        assert!((pos.progress - 0.2).abs() < 0.05);

        let dumped = serialize_lrc(&doc);
        assert!(dumped.contains("[offset:200]"));
        assert!(dumped.contains("<00:01.50>渡"));
    }
}
