//! 内外网双地址自动选路器（`RouteSelector`）。
//!
//! 家庭 NAS 场景下，局域网为明文 HTTP 直连、公网为单端口 HTTPS 反代。
//! 本模块负责 400ms 局域网短超时探活、`server_id` 防串服校验、Wi-Fi↔蜂窝切网重探与链路联动音质选择。

use std::time::Duration;

use serde::{Deserialize, Serialize};

use crate::error::{TfError, TfResult};
use crate::models::{AudioQuality, NetworkRoute, NetworkTransport, PingInfo, ServerProfile};

pub(crate) fn server_identity_matches(expected: &str, actual: &str) -> bool {
    !actual.trim().is_empty() && (expected.trim().is_empty() || expected == actual)
}

#[derive(Deserialize)]
#[serde(rename_all = "snake_case")]
enum ClientPlatform {
    Android,
    Windows,
    AndroidTv,
}

#[derive(Deserialize)]
pub(crate) struct ClientRouteRequest {
    platform: ClientPlatform,
    lan: bool,
    wan: bool,
    local_network: bool,
    #[serde(default)]
    force_wan: bool,
}

#[derive(Serialize)]
pub(crate) struct ClientRoutePlan {
    lan: bool,
    wan: bool,
    lan_uses_wan_timeout: bool,
}

pub(crate) fn client_route_plan(request: ClientRouteRequest) -> ClientRoutePlan {
    let only_lan = request.lan && !request.wan;
    let can_probe_lan = match request.platform {
        ClientPlatform::Windows => true,
        ClientPlatform::Android | ClientPlatform::AndroidTv => request.local_network || only_lan,
    };
    ClientRoutePlan {
        lan: request.lan && !request.force_wan && can_probe_lan,
        wan: request.wan,
        lan_uses_wan_timeout: only_lan && !matches!(request.platform, ClientPlatform::Windows),
    }
}

/// 探测回调函数抽象（便于真实 HTTP 客户端与单元测试注入）。
pub trait PingProber: Send + Sync {
    fn probe_ping(&self, base_url: &str, timeout: Duration) -> TfResult<PingInfo>;
}

/// 选路决策结果。
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct RouteDecision {
    pub route: NetworkRoute,
    pub active_base_url: Option<String>,
    pub quality: AudioQuality,
    pub ping: Option<PingInfo>,
}

/// 内外网双地址自动选路器。
#[derive(Debug, Clone)]
pub struct RouteSelector {
    profile: ServerProfile,
    transport: NetworkTransport,
    active_route: NetworkRoute,
    active_url: Option<String>,
    lan_probe_timeout: Duration,
    wan_probe_timeout: Duration,
}

impl RouteSelector {
    /// 创建选路器，默认局域网探活超时 400ms、公网探活超时 3000ms。
    pub fn new(profile: ServerProfile) -> Self {
        Self {
            profile,
            transport: NetworkTransport::Wifi,
            active_route: NetworkRoute::Offline,
            active_url: None,
            lan_probe_timeout: Duration::from_millis(400),
            wan_probe_timeout: Duration::from_millis(3000),
        }
    }

    /// 自定义探活超时（默认 LAN 400ms）。
    pub fn with_timeouts(mut self, lan_timeout: Duration, wan_timeout: Duration) -> Self {
        self.lan_probe_timeout = lan_timeout;
        self.wan_probe_timeout = wan_timeout;
        self
    }

    /// 获取关联服务器配置引用。
    pub fn profile(&self) -> &ServerProfile {
        &self.profile
    }

    /// 获取可变服务器配置引用（用于更新 Token、手动覆盖音质、mDNS 更新 LAN 地址等）。
    pub fn profile_mut(&mut self) -> &mut ServerProfile {
        &mut self.profile
    }

    /// 当前选中的网络链路。
    pub fn active_route(&self) -> NetworkRoute {
        self.active_route
    }

    /// 当前生效的基础 URL。
    pub fn active_base_url(&self) -> Option<&str> {
        self.active_url.as_deref()
    }

    /// 当前接入网络类型。
    pub fn transport(&self) -> NetworkTransport {
        self.transport
    }

    /// 按当前链路与用户手动覆盖规则计算生效音质档位。
    pub fn effective_quality(&self) -> AudioQuality {
        if let Some(override_q) = self.profile.manual_quality_override {
            return override_q;
        }
        match self.active_route {
            NetworkRoute::Lan => self.profile.lan_quality,
            NetworkRoute::Wan => self.profile.wan_quality,
            NetworkRoute::Offline => self.profile.lan_quality,
        }
    }

    /// 设置或清除用户手动音质覆盖。
    pub fn set_manual_quality_override(&mut self, quality: Option<AudioQuality>) {
        self.profile.manual_quality_override = quality;
    }

    /// 系统网络状态变化（Wi-Fi ↔ 蜂窝 / SSID 变化 / 断网）时触发自动重探。
    pub fn on_transport_changed<P: PingProber>(
        &mut self,
        transport: NetworkTransport,
        prober: &P,
    ) -> TfResult<RouteDecision> {
        self.transport = transport;
        self.probe_and_select(prober)
    }

    /// 执行自动选路：
    /// 1. 若无网络，直接置为 `Offline`；
    /// 2. 若处于 Wi-Fi/有线网且配置了 `lan_url`，先以 400ms 短超时探测 `/api/client/v1/ping` 并校验 `server_id`；
    /// 3. 局域网不可达或处于蜂窝网时，回落探测 `wan_url` 并同样校验 `server_id` 防止串服；
    /// 4. 若两边都不可达则置为 `Offline`。
    pub fn probe_and_select<P: PingProber>(&mut self, prober: &P) -> TfResult<RouteDecision> {
        if self.transport == NetworkTransport::None {
            self.active_route = NetworkRoute::Offline;
            self.active_url = None;
            return Ok(RouteDecision {
                route: NetworkRoute::Offline,
                active_base_url: None,
                quality: self.effective_quality(),
                ping: None,
            });
        }

        // 1. 局域网优先（仅在 Wi-Fi 或有线网下尝试）
        if self.transport.is_unmetered_local() {
            if let Some(lan_url) = self.profile.lan_url.clone() {
                match prober.probe_ping(&lan_url, self.lan_probe_timeout) {
                    Ok(info) => {
                        self.verify_or_bind_server_id(&info)?;
                        self.active_route = NetworkRoute::Lan;
                        self.active_url = Some(lan_url.clone());
                        return Ok(RouteDecision {
                            route: NetworkRoute::Lan,
                            active_base_url: Some(lan_url),
                            quality: self.effective_quality(),
                            ping: Some(info),
                        });
                    }
                    Err(TfError::ServerMismatch { expected, actual }) => {
                        return Err(TfError::ServerMismatch { expected, actual });
                    }
                    Err(_) => {
                        // 局域网超时或不可达，继续尝试公网
                    }
                }
            }
        }

        // 2. 公网反代兜底
        if let Some(wan_url) = self.profile.wan_url.clone() {
            match prober.probe_ping(&wan_url, self.wan_probe_timeout) {
                Ok(info) => {
                    self.verify_or_bind_server_id(&info)?;
                    self.active_route = NetworkRoute::Wan;
                    self.active_url = Some(wan_url.clone());
                    return Ok(RouteDecision {
                        route: NetworkRoute::Wan,
                        active_base_url: Some(wan_url),
                        quality: self.effective_quality(),
                        ping: Some(info),
                    });
                }
                Err(TfError::ServerMismatch { expected, actual }) => {
                    return Err(TfError::ServerMismatch { expected, actual });
                }
                Err(_) => {}
            }
        }

        self.active_route = NetworkRoute::Offline;
        self.active_url = None;
        Ok(RouteDecision {
            route: NetworkRoute::Offline,
            active_base_url: None,
            quality: self.effective_quality(),
            ping: None,
        })
    }

    fn verify_or_bind_server_id(&mut self, info: &PingInfo) -> TfResult<()> {
        if let Some(expected) = &self.profile.server_id {
            if !server_identity_matches(expected, &info.server_id) {
                return Err(TfError::ServerMismatch {
                    expected: expected.clone(),
                    actual: info.server_id.clone(),
                });
            }
        } else {
            self.profile.server_id = Some(info.server_id.clone());
        }
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    struct MockProber {
        lan_ok: bool,
        lan_server_id: &'static str,
        wan_ok: bool,
        wan_server_id: &'static str,
    }

    impl PingProber for MockProber {
        fn probe_ping(&self, base_url: &str, _timeout: Duration) -> TfResult<PingInfo> {
            if base_url.contains("192.168") {
                if self.lan_ok {
                    Ok(PingInfo {
                        server_id: self.lan_server_id.to_string(),
                        version: "2.4.0".to_string(),
                        client_proto: 1,
                        name: Some("Home LAN".to_string()),
                        multi_user: false,
                        capabilities: Default::default(),
                    })
                } else {
                    Err(TfError::Network("lan timeout".to_string()))
                }
            } else if self.wan_ok {
                Ok(PingInfo {
                    server_id: self.wan_server_id.to_string(),
                    version: "2.4.0".to_string(),
                    client_proto: 1,
                    name: Some("Home WAN".to_string()),
                    multi_user: false,
                    capabilities: Default::default(),
                })
            } else {
                Err(TfError::Network("wan timeout".to_string()))
            }
        }
    }

    #[test]
    fn selects_lan_on_wifi_and_switches_to_wan_on_cellular() {
        let mut profile = ServerProfile::new(
            "home",
            "家庭 NAS",
            Some("http://192.168.1.10:18561".to_string()),
            Some("https://music.example.com".to_string()),
            "dev-01",
        );
        profile.server_id = Some("srv-home".to_string());
        let mut selector = RouteSelector::new(profile);
        let prober = MockProber {
            lan_ok: true,
            lan_server_id: "srv-home",
            wan_ok: true,
            wan_server_id: "srv-home",
        };

        let d1 = selector
            .on_transport_changed(NetworkTransport::Wifi, &prober)
            .unwrap();
        assert_eq!(d1.route, NetworkRoute::Lan);
        assert_eq!(d1.quality, AudioQuality::Original);

        // 切蜂窝网后自动切公网与 192k
        let d2 = selector
            .on_transport_changed(NetworkTransport::Cellular, &prober)
            .unwrap();
        assert_eq!(d2.route, NetworkRoute::Wan);
        assert_eq!(d2.quality, AudioQuality::Kbps192);

        // 手动覆盖为 320k
        selector.set_manual_quality_override(Some(AudioQuality::Kbps320));
        assert_eq!(selector.effective_quality(), AudioQuality::Kbps320);
    }

    #[test]
    fn rejects_mismatched_server_id_to_prevent_cross_server() {
        let mut profile = ServerProfile::new(
            "home",
            "家庭 NAS",
            Some("http://192.168.1.10:18561".to_string()),
            Some("https://music.example.com".to_string()),
            "dev-01",
        );
        profile.server_id = Some("srv-home".to_string());
        let mut selector = RouteSelector::new(profile);
        let prober = MockProber {
            lan_ok: true,
            lan_server_id: "srv-other-neighbor",
            wan_ok: true,
            wan_server_id: "srv-home",
        };

        let err = selector.probe_and_select(&prober).unwrap_err();
        assert!(matches!(err, TfError::ServerMismatch { .. }));
    }
}
