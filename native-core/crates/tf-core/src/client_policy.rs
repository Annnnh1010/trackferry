use serde::Deserialize;
use serde_json::{json, Value};

use crate::error::{TfError, TfResult};
use crate::models::AudioQuality;
use crate::routing::{client_route_plan, server_identity_matches, ClientRouteRequest};
use crate::sources::SourceCatalog;

#[derive(Deserialize)]
#[serde(tag = "op", rename_all = "snake_case")]
enum Request {
    Contract,
    Experience {
        confirmed: bool,
        known: bool,
        present: bool,
        #[serde(default)]
        value: Value,
    },
    PlaylistProgress {
        id: String,
        position_ms: u64,
        session_ms: u64,
        sampled_ms: u64,
        finished: bool,
    },
    WriteOutcome {
        targets: Vec<WriteTarget>,
        expected: Option<Vec<String>>,
    },
    QueueInsert {
        tv: bool,
        next: bool,
        id: String,
        title: String,
        artist: String,
    },
    Identity {
        expected: String,
        actual: String,
    },
    Route(ClientRouteRequest),
    Alarm {
        all: bool,
        devices: Vec<String>,
        device: Option<String>,
    },
    Playlist {
        can_manage: Option<bool>,
    },
    Quality {
        weak: bool,
        requested: Option<AudioQuality>,
        manual: Option<AudioQuality>,
        route: QualityRoute,
        lan: AudioQuality,
        wan: AudioQuality,
    },
    Source {
        source: String,
        origin: Option<String>,
        label: Option<String>,
    },
    Origin {
        origin: String,
    },
    LibraryRetry {
        failed_attempts: usize,
    },
}

#[derive(Deserialize)]
pub(crate) struct WriteTarget {
    id: String,
    status: String,
    #[serde(default)]
    message: String,
}

pub(crate) fn write_outcome(targets: Vec<WriteTarget>, expected: Option<Vec<String>>) -> Value {
    let mut applied = 0;
    let mut unchanged = 0;
    let mut queued = 0;
    let mut errors = Vec::new();
    let mut seen = std::collections::HashSet::new();
    for item in targets {
        if item.id.trim().is_empty()
            || !seen.insert(item.id.clone())
            || expected.as_ref().is_some_and(|ids| !ids.contains(&item.id))
        {
            errors.push("写入目标与请求不符".to_string());
            continue;
        }
        match item.status.as_str() {
            "changed" => applied += 1,
            "unchanged" => unchanged += 1,
            "queued" => queued += 1,
            _ => errors.push(if item.message.trim().is_empty() {
                "目标未确认写入".to_string()
            } else {
                item.message
            }),
        }
    }
    if seen.is_empty() || expected.is_some_and(|ids| ids.iter().any(|id| !seen.contains(id))) {
        errors.push("未收到完整写入结果".to_string());
    }
    json!({"changed":applied, "unchanged":unchanged, "queued":queued, "error":errors.join("、")})
}

pub(crate) fn playlist_progress(
    id: &str,
    position: u64,
    session: u64,
    sampled: u64,
    finished: bool,
) -> TfResult<Value> {
    if session == 0 || sampled < session || position > 604_800_000 {
        return Err(TfError::InvalidArgument("歌单播放时间无效".into()));
    }
    let mut result = json!({"position_ms":position,"session_ms":session,"sampled_ms":sampled,"finished":finished});
    if let Some(number) = id.parse::<i64>().ok().filter(|number| *number > 0) {
        result["track_id"] = json!(number);
    } else {
        let key = id.strip_prefix("online:").unwrap_or(id);
        if !key.contains(':')
            || key.len() > 512
            || key.starts_with("missing:")
            || key.starts_with("remote:")
        {
            return Err(TfError::InvalidArgument("歌单曲目标识无效".into()));
        }
        result["online"] = json!(key);
    }
    Ok(result)
}

#[derive(Deserialize)]
#[serde(rename_all = "snake_case")]
enum QualityRoute {
    Lan,
    Wan,
    Sandbox,
    Offline,
}

pub(crate) fn call(command: &str) -> TfResult<Value> {
    let response = match serde_json::from_str(command)? {
        Request::Contract => json!(4),
        Request::Experience {
            confirmed,
            known,
            present,
            value,
        } => {
            let state = (
                value["policy"].as_str(),
                value["mode"].as_str(),
                value["can_change_mode"].as_bool(),
            );
            let (mode, change) = match (confirmed, present, state) {
                (true, false, _) if !known && value.is_null() => ("legacy", false),
                (true, true, (Some("local_only"), _, _)) => ("local_player", false),
                (
                    true,
                    true,
                    (
                        Some("switchable"),
                        Some(mode @ ("local_player" | "home_control")),
                        Some(true),
                    ),
                ) => (mode, true),
                _ => ("unconfirmed", false),
            };
            json!({"mode":mode, "can_change_mode":change})
        }
        Request::PlaylistProgress {
            id,
            position_ms,
            session_ms,
            sampled_ms,
            finished,
        } => playlist_progress(&id, position_ms, session_ms, sampled_ms, finished)?,
        Request::WriteOutcome { targets, expected } => write_outcome(targets, expected),
        Request::QueueInsert {
            tv,
            next,
            id,
            title,
            artist,
        } => {
            let numeric = id.parse::<i64>().ok().filter(|value| *value > 0);
            let online = id.strip_prefix("online:").unwrap_or(&id);
            let mode = if next { "next" } else { "last" };
            if numeric.is_none()
                && (!online.contains(':')
                    || online.starts_with("missing:")
                    || online.starts_with("remote:"))
            {
                json!({"error":"这首歌没有可用的播放标识"})
            } else if tv {
                let item = match numeric {
                    Some(number) => json!({"id":number}),
                    None => json!({"online":online,"title":title,"artist":artist}),
                };
                json!({"action":"insert","items":[item],"queue_mode":mode,"wait_for_confirmation":true})
            } else if let Some(number) = numeric {
                json!({"source":"track","track_id":number,(mode):true})
            } else if next {
                json!({"source":"online","id":online,"title":title,"artist":artist,"next":true})
            } else {
                json!({"error":"音箱仅支持把曲库歌曲放到队尾"})
            }
        }
        Request::Identity { expected, actual } => {
            json!(server_identity_matches(&expected, &actual))
        }
        Request::Route(request) => serde_json::to_value(client_route_plan(request))?,
        Request::Alarm {
            all,
            devices,
            device,
        } => json!(crate::models::alarm_access(
            all,
            &devices,
            device.as_deref()
        )),
        Request::Playlist { can_manage } => json!(can_manage.unwrap_or(true)),
        Request::Quality {
            weak,
            requested,
            manual,
            route,
            lan,
            wan,
        } => json!(if weak {
            AudioQuality::Kbps128
        } else {
            requested.or(manual).unwrap_or(match route {
                QualityRoute::Lan => lan,
                QualityRoute::Wan => wan,
                QualityRoute::Sandbox => AudioQuality::Original,
                QualityRoute::Offline => AudioQuality::Kbps192,
            })
        }),
        Request::Source {
            source,
            origin,
            label,
        } => json!(SourceCatalog::client_display_name(
            &source,
            origin.as_deref(),
            label.as_deref()
        )),
        Request::Origin { origin } => {
            json!(SourceCatalog::origin_label(&origin.trim().to_ascii_lowercase()).is_some())
        }
        Request::LibraryRetry { failed_attempts } => json!(match failed_attempts {
            1 => 250,
            2 => 500,
            _ => -1,
        }),
    };
    Ok(response)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn shared_policy_vectors_match() {
        let vectors: Vec<Value> =
            serde_json::from_str(include_str!("../../../testdata/policy_cases.json")).unwrap();
        for vector in vectors {
            let result = call(&vector["request"].to_string());
            if vector["error"] == true {
                assert!(result.is_err(), "{}", vector["name"]);
            } else {
                assert_eq!(result.unwrap(), vector["expected"], "{}", vector["name"]);
            }
        }
    }
}
