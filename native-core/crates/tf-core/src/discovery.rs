//! `_trackferry._tcp` mDNS 广播记录解析与服务器配置合并。
//!
//! 实际的 mDNS 收发由各端系统 API 完成，发现到的主机、端口与 TXT 键值交由本模块规范化解析。

use std::collections::HashMap;

use crate::error::{TfError, TfResult};
use crate::models::{DeviceKind, ServerProfile};

/// 解析后的 TrackFerry 局域网广播服务条目。
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct DiscoveredServer {
    pub server_id: String,
    pub name: String,
    pub host: String,
    pub port: u16,
    pub client_proto: u32,
    pub version: Option<String>,
    pub lan_url: String,
}

/// 解析 `_trackferry._tcp` mDNS TXT 记录。
///
/// 支持 `key=value` 列表形式（如 `server_id=tf-home-01`, `name=客厅NAS`, `port=18561`, `client_proto=1`）。
pub fn parse_mdns_txt_records(
    host: &str,
    service_port: u16,
    txt_entries: &[String],
) -> TfResult<DiscoveredServer> {
    let trimmed_host = host.trim().trim_end_matches('.');
    if trimmed_host.is_empty() {
        return Err(TfError::InvalidArgument(
            "mDNS 主机地址不能为空".to_string(),
        ));
    }

    let mut kv: HashMap<String, String> = HashMap::new();
    for entry in txt_entries {
        if let Some((k, v)) = entry.split_once('=') {
            kv.insert(k.trim().to_ascii_lowercase(), v.trim().to_string());
        }
    }

    let server_id = kv
        .get("server_id")
        .filter(|s| !s.is_empty())
        .cloned()
        .ok_or_else(|| TfError::InvalidArgument("mDNS TXT 缺少 server_id".to_string()))?;

    let port = kv
        .get("port")
        .and_then(|p| p.parse::<u16>().ok())
        .filter(|p| *p > 0)
        .unwrap_or(if service_port > 0 {
            service_port
        } else {
            18561
        });

    let name = kv
        .get("name")
        .filter(|s| !s.is_empty())
        .cloned()
        .unwrap_or_else(|| format!("TrackFerry ({})", trimmed_host));

    let client_proto = kv
        .get("client_proto")
        .and_then(|v| v.parse::<u32>().ok())
        .unwrap_or(1);

    let version = kv.get("version").filter(|s| !s.is_empty()).cloned();

    // IPv6 地址需要方括号包裹。
    let formatted_host = if trimmed_host.contains(':') && !trimmed_host.starts_with('[') {
        format!("[{}]", trimmed_host)
    } else {
        trimmed_host.to_string()
    };

    let lan_url = format!("http://{}:{}", formatted_host, port);

    Ok(DiscoveredServer {
        server_id,
        name,
        host: trimmed_host.to_string(),
        port,
        client_proto,
        version,
        lan_url,
    })
}

/// 将 mDNS 发现的服务器合并到已有配置列表中：
/// - 若存在相同 `server_id`，自动更新其 `lan_url` 与实例名（保留已有 `wan_url` 和 `token`）；
/// - 否则作为新服务器配置追加（未配对状态）。
pub fn merge_discovered_server(
    profiles: &mut Vec<ServerProfile>,
    discovered: &DiscoveredServer,
    default_device_id: &str,
    default_device_kind: DeviceKind,
) -> usize {
    if let Some((idx, existing)) = profiles
        .iter_mut()
        .enumerate()
        .find(|(_, p)| p.server_id.as_deref() == Some(discovered.server_id.as_str()))
    {
        existing.lan_url = Some(discovered.lan_url.clone());
        existing.name = discovered.name.clone();
        return idx;
    }

    let mut profile = ServerProfile::new(
        format!("srv-{}", discovered.server_id),
        discovered.name.clone(),
        Some(discovered.lan_url.clone()),
        None,
        default_device_id,
    );
    profile.server_id = Some(discovered.server_id.clone());
    profile.device_kind = default_device_kind;
    profiles.push(profile);
    profiles.len() - 1
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parse_and_merge_mdns_records() {
        let txts = vec![
            "server_id=nas-home-99".to_string(),
            "name=书房 TrackFerry".to_string(),
            "port=18561".to_string(),
            "client_proto=1".to_string(),
            "version=2.4.0".to_string(),
        ];
        let discovered = parse_mdns_txt_records("192.168.1.88", 18561, &txts).unwrap();
        assert_eq!(discovered.server_id, "nas-home-99");
        assert_eq!(discovered.lan_url, "http://192.168.1.88:18561");
        assert_eq!(discovered.client_proto, 1);

        let mut existing = ServerProfile::new(
            "p1",
            "旧名称",
            Some("http://192.168.1.10:18561".to_string()),
            Some("https://music.example.com".to_string()),
            "dev-1",
        );
        existing.server_id = Some("nas-home-99".to_string());
        existing.token = Some("tok-secret".to_string());

        let mut profiles = vec![existing];
        let idx = merge_discovered_server(&mut profiles, &discovered, "dev-1", DeviceKind::Phone);
        assert_eq!(idx, 0);
        assert_eq!(profiles.len(), 1);
        assert_eq!(
            profiles[0].lan_url.as_deref(),
            Some("http://192.168.1.88:18561")
        );
        // 公网地址与设备凭据必须完整保留
        assert_eq!(
            profiles[0].wan_url.as_deref(),
            Some("https://music.example.com")
        );
        assert_eq!(profiles[0].token.as_deref(), Some("tok-secret"));
    }

    #[test]
    fn parse_ipv6_host_brackets() {
        let txts = vec!["server_id=v6-nas".to_string(), "port=18561".to_string()];
        let d = parse_mdns_txt_records("fe80::1", 0, &txts).unwrap();
        assert_eq!(d.lan_url, "http://[fe80::1]:18561");
    }
}
