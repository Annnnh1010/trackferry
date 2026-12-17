//! 与 Web `web/src/route.ts` 1:1 对齐的音源目录、上游来源归类与展示名规则。
//!
//! Android 与 Windows 统一复用此模块，消除两端各自硬编码平台名与 Subsonic 角标逻辑导致的漂移。

use std::collections::HashMap;

use serde::{Deserialize, Serialize};

/// 服务端 `GET /api/sources` 返回的单条音源描述。
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
pub struct SourceMeta {
    #[serde(default)]
    pub key: String,
    #[serde(default)]
    pub name: String,
    #[serde(default)]
    pub brand: String,
    #[serde(default)]
    pub badge: String,
    #[serde(default)]
    pub enabled: bool,
    #[serde(default)]
    pub custom: bool,
}

/// 跨端共享音源目录状态。
#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct SourceCatalog {
    pub labels: HashMap<String, String>,
    pub brands: HashMap<String, String>,
    pub badges: HashMap<String, String>,
    pub revision: u64,
}

impl SourceCatalog {
    pub fn new() -> Self {
        Self::default()
    }

    pub(crate) fn client_display_name(
        source: &str,
        origin: Option<&str>,
        label: Option<&str>,
    ) -> String {
        let origin = origin.unwrap_or_default().trim().to_ascii_lowercase();
        match origin.as_str() {
            "qishui" => return "汽水音乐".to_owned(),
            "qianqian" => return "千千音乐".to_owned(),
            _ => {}
        }
        if let Some(name) = Self::origin_label(&origin) {
            return name.to_owned();
        }
        let source = source.trim();
        let key = source.to_ascii_lowercase();
        let built_in = match key.as_str() {
            "library" => Some("曲库"),
            "xiaomi" => Some("小爱"),
            "feiniu" => Some("飞牛音乐"),
            "folder" => Some("音乐文件夹"),
            "navidrome" => Some("Navidrome"),
            "jellyfin" => Some("Jellyfin"),
            "emby" => Some("Emby"),
            "kuwo" | "kugou" | "migu" | "netease" => Self::origin_label(&key),
            _ => None,
        };
        built_in
            .or(label.filter(|name| !name.trim().is_empty()))
            .unwrap_or(if key.starts_with("subsonic-") {
                "我的服务器"
            } else {
                source
            })
            .to_owned()
    }

    /// 吸收服务端 `/api/sources` 下发的音源列表（支持动态 Subsonic 实例名、品牌与自定义角标）。
    pub fn learn_sources(&mut self, list: &[SourceMeta]) {
        self.labels.clear();
        self.brands.clear();
        self.badges.clear();
        for s in list {
            let k = s.key.trim().to_ascii_lowercase();
            if k.is_empty() {
                continue;
            }
            if !s.name.trim().is_empty() {
                self.labels.insert(k.clone(), s.name.trim().to_string());
            }
            if !s.brand.trim().is_empty() {
                self.brands
                    .insert(k.clone(), s.brand.trim().to_ascii_lowercase());
            }
            if !s.badge.trim().is_empty() {
                self.badges.insert(k, s.badge.trim().to_string());
            }
        }
        self.revision = self.revision.saturating_add(1);
    }

    /// 判断音源是否属于 Subsonic / 自建服务器。
    pub fn is_server(source: &str) -> bool {
        let norm = source.trim().to_ascii_lowercase();
        norm == "server" || norm.starts_with("subsonic-")
    }

    /// 从带冒号的在线键（如 `subsonic-1:abc`、`online:kuwo:123`）中提取音源 key。
    pub fn online_from(key: &str, fallback: Option<&str>) -> String {
        let stripped = key.trim().strip_prefix("online:").unwrap_or(key.trim());
        if let Some((prefix, _)) = stripped.split_once(':') {
            let p = prefix.trim().to_ascii_lowercase();
            if !p.is_empty() {
                return p;
            }
        }
        fallback.unwrap_or_default().trim().to_ascii_lowercase()
    }

    /// 归一化上游音乐来源标识（`kw` -> `kuwo`, `qqmusic` -> `qq`, `wy` -> `netease` 等）。
    pub fn resolve_origin(raw: Option<&str>) -> Option<&'static str> {
        let s = raw?.trim().to_ascii_lowercase();
        if s.is_empty() {
            return None;
        }
        match s.as_str() {
            "kuwo" | "kw" | "酷我" | "酷我音乐" => Some("kuwo"),
            "kugou" | "kg" | "酷狗" | "酷狗音乐" => Some("kugou"),
            "migu" | "mg" | "咪咕" | "咪咕音乐" => Some("migu"),
            "netease" | "wy" | "ncm" | "cloudmusic" | "网易" | "网易云" | "网易云音乐" => {
                Some("netease")
            }
            "qq" | "tx" | "qqmusic" | "qq音乐" | "qq 音乐" => Some("qq"),
            "qishui" | "qs" | "汽水" | "汽水音乐" => Some("qishui"),
            "bili" | "bilibili" | "哔哩哔哩" | "b站" => Some("bili"),
            "ytm" | "youtube" | "youtubemusic" | "youtube music" => Some("ytm"),
            "deezer" => Some("deezer"),
            "qianqian" | "千千" | "千千音乐" => Some("qianqian"),
            "apple" | "applemusic" | "apple music" => Some("apple"),
            "xiami" | "虾米" | "虾米音乐" => Some("xiami"),
            _ => None,
        }
    }

    /// 标准上游来源中文展示名。
    pub fn origin_label(origin: &str) -> Option<&'static str> {
        match origin {
            "kuwo" => Some("酷我"),
            "kugou" => Some("酷狗"),
            "migu" => Some("咪咕"),
            "netease" => Some("网易云"),
            "qq" => Some("QQ 音乐"),
            "qishui" => Some("汽水"),
            "bili" => Some("哔哩哔哩"),
            "ytm" => Some("YouTube Music"),
            "deezer" => Some("Deezer"),
            "qianqian" => Some("千千"),
            "apple" => Some("Apple Music"),
            "xiami" => Some("虾米"),
            _ => None,
        }
    }

    /// 音源站点名（对齐 `web/src/route.ts:stopLabel`）。
    pub fn stop_label(&self, source: &str) -> String {
        let key = source.trim().to_ascii_lowercase();
        if let Some(custom) = self.labels.get(&key) {
            return custom.clone();
        }
        if let Some(lbl) = Self::origin_label(&key) {
            return lbl.to_string();
        }
        match key.as_str() {
            "library" => "曲库".to_string(),
            "feiniu" => "飞牛音乐".to_string(),
            "folder" => "本地目录".to_string(),
            "server" => "曲库服务器".to_string(),
            "xiaomi" | "xiaoai" => "小爱".to_string(),
            "navidrome" => "Navidrome".to_string(),
            "jellyfin" => "Jellyfin".to_string(),
            "emby" => "Emby".to_string(),
            "subsonic" => "Subsonic".to_string(),
            _ if key.starts_with("subsonic-") => "Subsonic".to_string(),
            _ => source.trim().to_string(),
        }
    }

    pub fn brand_of(&self, source: &str) -> Option<&str> {
        self.brands
            .get(&source.trim().to_ascii_lowercase())
            .map(String::as_str)
    }

    pub fn badge_of(&self, source: &str) -> Option<&str> {
        self.badges
            .get(&source.trim().to_ascii_lowercase())
            .map(String::as_str)
    }

    /// 列表/胶囊上展示的音源名：Subsonic 且带已知上游来源时优先显示上游平台名（如「QQ 音乐」）。
    pub fn source_display_name(&self, source: &str, origin: Option<&str>) -> String {
        if Self::is_server(source) {
            if let Some(up) = Self::resolve_origin(origin) {
                if let Some(lbl) = Self::origin_label(up) {
                    return lbl.to_string();
                }
            }
        }
        self.stop_label(source)
    }

    /// 悬停或辅助说明文本（如 `经 SS 提供 · 酷我`）。
    pub fn source_tooltip(&self, source: &str, origin: Option<&str>) -> String {
        let stop = self.stop_label(source);
        if Self::is_server(source) {
            if let Some(up) = Self::resolve_origin(origin) {
                if let Some(lbl) = Self::origin_label(up) {
                    return format!("来源：{}（经 {} 提供）", lbl, stop);
                }
            }
        }
        format!("来源：{}", stop)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn resolves_subsonic_upstream_and_custom_labels() {
        let mut cat = SourceCatalog::new();
        cat.learn_sources(&[SourceMeta {
            key: "subsonic-1".into(),
            name: "SS".into(),
            brand: "subsonic".into(),
            badge: "data:image/png;base64,AAA".into(),
            enabled: true,
            custom: true,
        }]);

        assert!(SourceCatalog::is_server("subsonic-1"));
        assert_eq!(cat.stop_label("subsonic-1"), "SS");
        assert_eq!(cat.source_display_name("subsonic-1", Some("kw")), "酷我");
        assert_eq!(cat.source_display_name("subsonic-1", Some("tx")), "QQ 音乐");
        assert_eq!(cat.source_display_name("subsonic-1", None), "SS");
        assert_eq!(
            cat.source_tooltip("subsonic-1", Some("kw")),
            "来源：酷我（经 SS 提供）"
        );
        assert_eq!(
            SourceCatalog::online_from("online:subsonic-1:track99", None),
            "subsonic-1"
        );
    }
}
