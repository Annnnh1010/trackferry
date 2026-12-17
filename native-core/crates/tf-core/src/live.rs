//! SSE 事件流帧解析与断线重连状态机。
//!
//! 断线或网络切换后采用指数退避重连，并强制要求先拉取一次全量快照（`NeedsFullSnapshot`），
//! 再切回增量事件流（`StreamingIncremental`），避免播放与曲库状态丢帧。

use std::collections::HashMap;
use std::time::Duration;

use serde::{Deserialize, Serialize};
use serde_json::Value;

/// 服务端 `GET /api/live` 的单条播放/点歌实时流（1:1 对齐 `web/src/live.ts`）。
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
pub struct LiveFlow {
    pub id: i64,
    pub kind: String,
    pub device_id: String,
    pub device_name: String,
    pub said: String,
    pub by: String,
    pub done: bool,
    pub run_id: i64,
    pub outcome: String,
    /// `playing` | `paused` | `talking` | `resuming` | `""`
    pub phase: String,
    pub elapsed_ms: i64,
    pub at_ms: i64,
    pub volume: Option<i32>,
    pub ours: bool,
    pub track_id: i64,
    pub online_key: String,
    pub title: String,
    pub artist: String,
    pub album: String,
    pub cover: String,
    pub duration_ms: i64,
    pub source: String,
    pub origin: String,
}

impl LiveFlow {
    /// 从服务端 `/api/live` 的 `flow` JSON 对象解析。
    pub fn from_wire_value(v: &Value) -> Self {
        let route = v.get("route");
        let run = v.get("run");
        let song = run.and_then(|r| r.get("song"));
        let player = v.get("player");
        let route_title = route
            .and_then(|r| r.get("title"))
            .and_then(Value::as_str)
            .unwrap_or_default();
        let route_decision = route
            .and_then(|r| r.get("decision"))
            .and_then(Value::as_str)
            .unwrap_or_default();
        let use_route = route.is_some() && route_decision != "native" && !route_title.is_empty();

        let pick_str = |key: &str| -> String {
            let a = if use_route {
                route.and_then(|r| r.get(key)).and_then(Value::as_str)
            } else {
                None
            };
            let b = song.and_then(|s| s.get(key)).and_then(Value::as_str);
            a.filter(|s| !s.is_empty())
                .or(b)
                .unwrap_or_default()
                .to_string()
        };
        let duration_ms = if use_route {
            route
                .and_then(|r| r.get("duration_ms"))
                .and_then(Value::as_i64)
                .unwrap_or(0)
        } else {
            0
        };
        let duration_ms = if duration_ms > 0 {
            duration_ms
        } else {
            song.and_then(|s| s.get("duration_ms"))
                .and_then(Value::as_i64)
                .filter(|&d| d > 0)
                .or_else(|| {
                    player
                        .and_then(|p| p.get("duration"))
                        .and_then(Value::as_i64)
                        .filter(|&d| d > 0)
                })
                .unwrap_or(0)
        };
        let track_id = if use_route {
            route
                .and_then(|r| r.get("track_id"))
                .and_then(Value::as_i64)
                .filter(|&id| id > 0)
        } else {
            None
        }
        .or_else(|| song.and_then(|s| s.get("track_id")).and_then(Value::as_i64))
        .unwrap_or(0);

        Self {
            id: v.get("id").and_then(Value::as_i64).unwrap_or(0),
            kind: v
                .get("kind")
                .and_then(Value::as_str)
                .unwrap_or_default()
                .to_string(),
            device_id: v
                .get("device_id")
                .and_then(Value::as_str)
                .unwrap_or_default()
                .to_string(),
            device_name: v
                .get("device")
                .and_then(Value::as_str)
                .unwrap_or_default()
                .to_string(),
            said: v
                .get("said")
                .and_then(Value::as_str)
                .unwrap_or_default()
                .to_string(),
            by: v
                .get("by")
                .and_then(Value::as_str)
                .unwrap_or_default()
                .to_string(),
            done: v.get("done").and_then(Value::as_bool).unwrap_or(false),
            run_id: run
                .and_then(|r| r.get("id"))
                .and_then(Value::as_i64)
                .unwrap_or(0),
            outcome: run
                .and_then(|r| r.get("outcome"))
                .and_then(Value::as_str)
                .unwrap_or_default()
                .to_string(),
            phase: player
                .and_then(|p| p.get("phase"))
                .and_then(Value::as_str)
                .unwrap_or_default()
                .to_string(),
            elapsed_ms: player
                .and_then(|p| p.get("elapsed"))
                .and_then(Value::as_i64)
                .unwrap_or(0),
            at_ms: player
                .and_then(|p| p.get("at_ms"))
                .and_then(Value::as_i64)
                .unwrap_or(0),
            volume: player
                .and_then(|p| p.get("volume"))
                .and_then(Value::as_i64)
                .and_then(|n| if n >= 0 { Some(n as i32) } else { None }),
            ours: player
                .and_then(|p| p.get("ours"))
                .and_then(Value::as_bool)
                .unwrap_or(false),
            track_id,
            online_key: pick_str("online"),
            title: pick_str("title"),
            artist: pick_str("artist"),
            album: pick_str("album"),
            cover: pick_str("cover"),
            duration_ms,
            source: pick_str("source"),
            origin: pick_str("origin"),
        }
    }
}

/// 单台音箱监听心跳状态（`listening` | `off` | `sleep` | `unlinked` | `error`）。
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
pub struct LivePulse {
    #[serde(default)]
    pub device_id: String,
    #[serde(default)]
    pub name: String,
    #[serde(default)]
    pub state: String,
}

/// 实时音箱快照（1:1 对齐 `web/src/live.ts:Live`）。
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
pub struct LiveSnapshot {
    pub connected: bool,
    pub flows: Vec<LiveFlow>,
    pub pulses: HashMap<String, LivePulse>,
    pub clock_skew_ms: i64,
}

impl LiveSnapshot {
    /// 消费单条 `/api/live` SSE 事件（`hello` / `flow` / `pulse`）。
    pub fn apply_event(&mut self, event_name: &str, payload: &str, local_now_ms: i64) -> bool {
        let Ok(root) = serde_json::from_str::<Value>(payload) else {
            return false;
        };
        match event_name {
            "hello" => {
                let mut flows = Vec::new();
                if let Some(arr) = root.get("flows").and_then(Value::as_array) {
                    for item in arr {
                        flows.push(LiveFlow::from_wire_value(item));
                    }
                }
                let mut pulses = HashMap::new();
                if let Some(obj) = root.get("pulses").and_then(Value::as_object) {
                    for (k, val) in obj {
                        let dev_id = val
                            .get("device_id")
                            .and_then(Value::as_str)
                            .filter(|s| !s.is_empty())
                            .unwrap_or(k.as_str())
                            .to_string();
                        pulses.insert(
                            k.clone(),
                            LivePulse {
                                device_id: dev_id,
                                name: val
                                    .get("name")
                                    .and_then(Value::as_str)
                                    .unwrap_or_default()
                                    .to_string(),
                                state: val
                                    .get("state")
                                    .and_then(Value::as_str)
                                    .unwrap_or_default()
                                    .to_string(),
                            },
                        );
                    }
                }
                let server_now = root.get("now_ms").and_then(Value::as_i64).unwrap_or(0);
                self.connected = true;
                self.flows = flows;
                self.pulses = pulses;
                self.clock_skew_ms = if server_now > 0 {
                    server_now - local_now_ms
                } else {
                    0
                };
                true
            }
            "flow" => {
                let f = LiveFlow::from_wire_value(&root);
                self.flows.retain(|x| x.id != f.id);
                self.flows.push(f);
                self.flows.sort_by_key(|x| x.id);
                let total = self.flows.len();
                let keep_from = total.saturating_sub(12);
                let mut idx = 0usize;
                self.flows.retain(|item| {
                    let keep = idx >= keep_from || !item.done;
                    idx += 1;
                    keep
                });
                self.connected = true;
                true
            }
            "pulse" => {
                let Some(dev_id) = root
                    .get("device_id")
                    .and_then(Value::as_str)
                    .filter(|s| !s.is_empty())
                else {
                    return false;
                };
                self.pulses.insert(
                    dev_id.to_string(),
                    LivePulse {
                        device_id: dev_id.to_string(),
                        name: root
                            .get("name")
                            .and_then(Value::as_str)
                            .unwrap_or_default()
                            .to_string(),
                        state: root
                            .get("state")
                            .and_then(Value::as_str)
                            .unwrap_or_default()
                            .to_string(),
                    },
                );
                self.connected = true;
                true
            }
            _ => false,
        }
    }

    pub fn on_speaker(&self, device_id: &str) -> Option<&LiveFlow> {
        self.flows
            .iter()
            .rev()
            .find(|f| f.device_id == device_id && !f.done && !f.phase.is_empty())
    }

    pub fn on_deck(&self, device_id: &str) -> Option<&LiveFlow> {
        self.flows.iter().rev().find(|f| {
            f.device_id == device_id
                && !f.done
                && !f.title.is_empty()
                && (!f.phase.is_empty()
                    || (f.kind != "try" && f.kind != "test" && f.outcome == "running"))
        })
    }

    pub fn estimated_position_ms(&self, flow: &LiveFlow, local_now_ms: i64) -> i64 {
        let base = flow.elapsed_ms.max(0);
        let extra = if flow.phase == "playing" && flow.at_ms > 0 {
            (local_now_ms + self.clock_skew_ms - flow.at_ms).max(0)
        } else {
            0
        };
        let raw = base + extra;
        if flow.duration_ms > 0 {
            raw.clamp(0, flow.duration_ms)
        } else {
            raw
        }
    }
}

/// 解析后的单条 SSE 事件。
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct SseEvent {
    pub id: Option<String>,
    pub event: String,
    pub data: String,
}

/// 增量式 SSE 字节流解析器（兼容 `\n` 与 `\r\n`）。
#[derive(Debug, Default)]
pub struct SseParser {
    current_id: Option<String>,
    current_event: Option<String>,
    data_lines: Vec<String>,
}

impl SseParser {
    pub fn new() -> Self {
        Self::default()
    }

    /// 喂入一行文本；若遇到空行且有待提交数据，则产出一个完整 `SseEvent`。
    pub fn feed_line(&mut self, raw_line: &str) -> Option<SseEvent> {
        let line = raw_line.trim_end_matches(&['\r', '\n'][..]);
        if line.is_empty() {
            if self.data_lines.is_empty() && self.current_event.is_none() {
                return None;
            }
            let event = SseEvent {
                id: self.current_id.clone(),
                event: self
                    .current_event
                    .take()
                    .unwrap_or_else(|| "message".to_string()),
                data: self.data_lines.join("\n"),
            };
            self.data_lines.clear();
            return Some(event);
        }

        if line.starts_with(':') {
            // 心跳注释行忽略
            return None;
        }

        let (field, value) = match line.split_once(':') {
            Some((f, v)) => (f, v.strip_prefix(' ').unwrap_or(v)),
            None => (line, ""),
        };

        match field {
            "id" => self.current_id = Some(value.to_string()),
            "event" => self.current_event = Some(value.to_string()),
            "data" => self.data_lines.push(value.to_string()),
            _ => {}
        }
        None
    }
}

/// SSE 重连状态机阶段。
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum LivePhase {
    Disconnected,
    /// 等待退避后重连。
    BackoffWait,
    /// 已连上或网络恢复，必须先补拉全量快照再消费增量事件。
    NeedsFullSnapshot,
    /// 正常接收增量事件。
    StreamingIncremental,
}

/// 指数退避 + 全量补拉状态机。
#[derive(Debug, Clone)]
pub struct LiveReconnectMachine {
    phase: LivePhase,
    attempt: u32,
    base_backoff_ms: u64,
    max_backoff_ms: u64,
    last_event_id: Option<String>,
}

impl Default for LiveReconnectMachine {
    fn default() -> Self {
        Self::new(500, 15_000)
    }
}

impl LiveReconnectMachine {
    /// 创建状态机（默认初始退避 500ms，上限 15s）。
    pub fn new(base_backoff_ms: u64, max_backoff_ms: u64) -> Self {
        Self {
            phase: LivePhase::Disconnected,
            attempt: 0,
            base_backoff_ms: base_backoff_ms.max(50),
            max_backoff_ms: max_backoff_ms.max(base_backoff_ms),
            last_event_id: None,
        }
    }

    pub fn phase(&self) -> LivePhase {
        self.phase
    }

    pub fn last_event_id(&self) -> Option<&str> {
        self.last_event_id.as_deref()
    }

    /// 首次连接或退避到期建立连接后进入「必拉全量快照」阶段。
    pub fn on_connected(&mut self) {
        self.attempt = 0;
        self.phase = LivePhase::NeedsFullSnapshot;
    }

    /// 全量快照补拉完成，切回增量事件消费阶段。
    pub fn on_full_snapshot_applied(&mut self) {
        self.phase = LivePhase::StreamingIncremental;
    }

    /// 收到增量事件时记录 `last_event_id`。
    pub fn on_event_received(&mut self, event: &SseEvent) {
        if let Some(id) = &event.id {
            self.last_event_id = Some(id.clone());
        }
    }

    /// 断线或读取出错，返回下一次指数退避等待时长。
    pub fn on_disconnected(&mut self) -> Duration {
        self.phase = LivePhase::BackoffWait;
        let exp = self.attempt.min(10);
        let delay = self
            .base_backoff_ms
            .saturating_mul(1u64 << exp)
            .min(self.max_backoff_ms);
        self.attempt = self.attempt.saturating_add(1);
        Duration::from_millis(delay)
    }

    /// Wi-Fi↔蜂窝切网或路由切换时立即重置退避，并在重连后强制先拉全量快照。
    pub fn on_route_switched(&mut self) {
        self.attempt = 0;
        self.phase = LivePhase::NeedsFullSnapshot;
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_sse_frames_and_enforces_snapshot_after_reconnect() {
        let mut parser = SseParser::new();
        assert!(parser.feed_line(": keepalive\n").is_none());
        assert!(parser.feed_line("id: 42\n").is_none());
        assert!(parser.feed_line("event: playback\n").is_none());
        assert!(parser
            .feed_line("data: {\"state\":\"playing\"}\n")
            .is_none());
        let evt = parser.feed_line("\n").unwrap();
        assert_eq!(evt.id.as_deref(), Some("42"));
        assert_eq!(evt.event, "playback");
        assert_eq!(evt.data, "{\"state\":\"playing\"}");

        let mut fsm = LiveReconnectMachine::new(500, 4000);
        fsm.on_connected();
        assert_eq!(fsm.phase(), LivePhase::NeedsFullSnapshot);
        fsm.on_full_snapshot_applied();
        assert_eq!(fsm.phase(), LivePhase::StreamingIncremental);
        fsm.on_event_received(&evt);
        assert_eq!(fsm.last_event_id(), Some("42"));

        assert_eq!(fsm.on_disconnected(), Duration::from_millis(500));
        assert_eq!(fsm.on_disconnected(), Duration::from_millis(1000));
        assert_eq!(fsm.on_disconnected(), Duration::from_millis(2000));
        assert_eq!(fsm.on_disconnected(), Duration::from_millis(4000));
        assert_eq!(fsm.on_disconnected(), Duration::from_millis(4000));

        fsm.on_connected();
        assert_eq!(fsm.phase(), LivePhase::NeedsFullSnapshot);
    }
}
