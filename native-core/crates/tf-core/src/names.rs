//! 与 Go 服务端 `internal/names/names.go` 同源的简繁映射、歌手名拆分与匹配引擎。
//!
//! 直接在编译期嵌入 `internal/names/t2s.txt`，保证 Go 服务端、Android 与 Windows
//! 三端在简繁归一化、合唱歌手拆词和曲名括号剥离上 100% 一致，永不漂移。

use std::collections::HashMap;
use std::sync::OnceLock;

const T2S_RAW: &str = include_str!("../../../../internal/names/t2s.txt");

fn t2s_map() -> &'static HashMap<char, char> {
    static MAP: OnceLock<HashMap<char, char>> = OnceLock::new();
    MAP.get_or_init(|| {
        let mut lines = T2S_RAW.split_whitespace();
        let from_str = lines.next().unwrap_or_default();
        let to_str = lines.next().unwrap_or_default();
        let from: Vec<char> = from_str.chars().collect();
        let to: Vec<char> = to_str.chars().collect();
        let mut m = HashMap::with_capacity(from.len());
        for (f, t) in from.into_iter().zip(to.into_iter()) {
            m.insert(f, t);
        }
        m
    })
}

/// 将全角 ASCII 折叠为半角。
fn fold_fullwidth(c: char) -> char {
    match c {
        '\u{3000}' => ' ',
        '\u{FF01}'..='\u{FF5E}' => char::from_u32((c as u32) - 0xFEE0).unwrap_or(c),
        other => other,
    }
}

/// 将字符串中的所有繁体汉字按同源 `t2s.txt` 转为简体（保留其余字符）。
pub fn to_simplified(input: &str) -> String {
    let map = t2s_map();
    let mut out = String::with_capacity(input.len());
    for ch in input.chars() {
        let narrow = fold_fullwidth(ch);
        out.push(*map.get(&narrow).unwrap_or(&narrow));
    }
    out
}

/// 与 Go `names.Norm` 一致：全角转半角、小写、繁转简、仅保留字母与数字。
pub fn norm(input: &str) -> String {
    let map = t2s_map();
    let mut out = String::with_capacity(input.len());
    for raw in input.chars() {
        let c = fold_fullwidth(raw);
        if !c.is_alphanumeric() {
            continue;
        }
        for lc in c.to_lowercase() {
            out.push(*map.get(&lc).unwrap_or(&lc));
        }
    }
    out
}

fn closing_bracket(open: char) -> Option<char> {
    match open {
        '(' => Some(')'),
        '（' => Some('）'),
        '[' => Some(']'),
        '【' => Some('】'),
        '《' => Some('》'),
        '「' => Some('」'),
        _ => None,
    }
}

/// 与 Go `names.SplitTitle` 一致：分离主标题与括号/破折号后的附加说明。
pub fn split_title(input: &str) -> (String, String) {
    let mut plain = String::new();
    let mut extra = String::new();
    let mut close: Option<char> = None;

    for r in input.chars() {
        if let Some(c) = close {
            if r == c {
                close = None;
                extra.push(' ');
            } else {
                extra.push(r);
            }
        } else if let Some(c) = closing_bracket(r) {
            if !plain.trim().is_empty() {
                close = Some(c);
            } else {
                plain.push(r);
            }
        } else {
            plain.push(r);
        }
    }

    let mut plain = plain.trim().to_string();
    let mut extra = extra.trim().to_string();
    if let Some((a, b)) = plain.split_once(" - ") {
        if !a.trim().is_empty() {
            let next_plain = a.trim().to_string();
            let next_extra = format!("{} {}", b, extra).trim().to_string();
            plain = next_plain;
            extra = next_extra;
        }
    }
    (plain, extra)
}

fn split_feat(s: &str) -> Vec<&str> {
    let lower = s.to_lowercase();
    for sep in [" feat.", " feat ", " ft.", " ft ", " vs. ", " vs "] {
        if let Some(byte_idx) = lower.find(sep) {
            if byte_idx > 0 && s.is_char_boundary(byte_idx) {
                let tail_start = byte_idx + sep.len();
                if s.is_char_boundary(tail_start) {
                    return vec![&s[..byte_idx], &s[tail_start..]];
                }
            }
        }
    }
    vec![s]
}

/// 与 Go `names.ArtistCredits` 一致：按分隔符与 feat/ft/vs 拆分演唱者署名。
pub fn artist_credits(credit: &str) -> Vec<String> {
    let mut out = Vec::new();
    for part in credit.split(|c: char| "/&、,，;；|+×".contains(c)) {
        for piece in split_feat(part) {
            let trimmed = piece.trim();
            if !trimmed.is_empty() {
                out.push(trimmed.to_string());
            }
        }
    }
    out
}

/// 与 Go `names.Artists` 一致：返回所有归一化后的歌手名（含括号主名与别名）。
pub fn artists(credit: &str) -> Vec<String> {
    let mut out = Vec::new();
    for p in artist_credits(credit) {
        let n = norm(&p);
        if !n.is_empty() {
            out.push(n);
        }
        let (plain, extra) = split_title(&p);
        if !extra.is_empty() {
            for x in [plain, extra] {
                let n = norm(&x);
                if !n.is_empty() {
                    out.push(n);
                }
            }
        }
    }
    out
}

/// 与 Go `names.ArtistMatch` 一致：判断演唱者署名是否包含目标歌手（自动处理简繁与合唱）。
pub fn artist_match(credit: &str, want: &str) -> bool {
    let w = norm(want);
    if w.is_empty() {
        return false;
    }
    if norm(credit) == w {
        return true;
    }
    artists(credit).into_iter().any(|a| a == w)
}

/// 判断两段歌手署名是否共享至少一位歌手。
pub fn same_artist(a: &str, b: &str) -> bool {
    let na = norm(a);
    let nb = norm(b);
    if !na.is_empty() && na == nb {
        return true;
    }
    let left = artists(a);
    let right = artists(b);
    left.iter().any(|x| right.iter().any(|y| x == y))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn folds_traditional_to_simplified_using_server_table() {
        assert_eq!(to_simplified("陳奕迅"), "陈奕迅");
        assert_eq!(to_simplified("周杰倫"), "周杰伦");
        assert_eq!(to_simplified("葉惠美"), "叶惠美");
        assert_eq!(norm("周杰倫 (Jay Chou)"), "周杰伦jaychou");
    }

    #[test]
    fn matches_traditional_and_collaborating_artists() {
        assert!(artist_match("陳奕迅", "陈奕迅"));
        assert!(artist_match("周杰伦 / 温岚 / 吴宗宪", "周杰倫"));
        assert!(artist_match("周杰伦 feat. 杨瑞代", "杨瑞代"));
        assert!(artist_match("陈奕迅 (Eason Chan)", "Eason Chan"));
        assert!(!artist_match("周杰伦", "林俊杰"));
        assert!(same_artist("周杰倫/溫嵐", "周杰伦"));
    }

    #[test]
    fn splits_title_and_extra_version_tags() {
        let (p, e) = split_title("海阔天空 (Live)");
        assert_eq!(p, "海阔天空");
        assert_eq!(e, "Live");
        let (p2, e2) = split_title("晴天 - 演唱会版");
        assert_eq!(p2, "晴天");
        assert_eq!(e2, "演唱会版");
    }
}
