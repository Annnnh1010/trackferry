//! 播放队列模型：顺序、洗牌随机（排除已播历史）、单曲循环、插播下一首、重排、移除与歌单进度持久化记忆。

use std::collections::{HashMap, HashSet};
use std::sync::Mutex;

use serde::{Deserialize, Serialize};

use crate::error::{TfError, TfResult};
use crate::models::{PlaylistProgress, QueueState, RepeatMode};

pub(crate) fn playback_rule(
    action: i32,
    count: i32,
    current: i32,
    mode: i32,
    argument: i32,
    flags: i32,
    seed: u64,
) -> i32 {
    match action {
        0 => next_index(count, current, mode, flags, seed),
        1 => {
            if count <= 0 {
                -1
            } else if current > 0 {
                current - 1
            } else {
                count - 1
            }
        }
        2 => current.saturating_add(1).clamp(0, count.max(0)),
        3 => moved_index(current, argument, flags),
        4 => removed_index(current, argument, count),
        5 => match (mode, flags & 1 != 0) {
            (0, _) => 3,
            (3, true) | (1, false) => 2,
            (2, true) | (3, false) => 1,
            _ => 0,
        },
        6 if count > 0 => argument.clamp(0, count - 1),
        7 if (0..count).contains(&argument) => argument,
        _ => -1,
    }
}

#[derive(Deserialize)]
#[serde(tag = "op", rename_all = "snake_case")]
pub(crate) enum ClientQueueCommand {
    Reset {
        ids: Vec<String>,
        index: i32,
        seed: i64,
    },
    Select {
        index: i32,
    },
    Insert {
        id: String,
        next: bool,
        unique: bool,
    },
    Move {
        from: i32,
        to: i32,
    },
    Remove {
        index: i32,
        keep_one: bool,
    },
    PlayOrAppend {
        id: String,
    },
    RefreshId {
        index: i32,
        id: String,
    },
    AppendUnique {
        additions: Vec<String>,
    },
    Navigate {
        previous: bool,
        mode: i32,
        flags: i32,
    },
    /// 随机就是把列表真打乱：打开时当前这首排第一、其余随机；关掉时回到打乱前的顺序。
    Arrange {
        shuffle: bool,
    },
}

#[derive(Serialize)]
pub(crate) struct ClientQueueChange {
    current: i32,
    position: i32,
    #[serde(skip_serializing_if = "Vec::is_empty")]
    appended: Vec<usize>,
    /// 列表被重排时给出：新的第 k 首是原来的第 order[k] 首。
    #[serde(skip_serializing_if = "Vec::is_empty")]
    order: Vec<usize>,
}

pub(crate) struct ClientQueue {
    ids: Vec<String>,
    /// 每首歌在打乱前的先后，关掉随机时按它排回去。
    ranks: Vec<f64>,
    shuffled: bool,
    current: i32,
    seed: u64,
}

impl Default for ClientQueue {
    fn default() -> Self {
        Self {
            ids: Vec::new(),
            ranks: Vec::new(),
            shuffled: false,
            current: -1,
            seed: 0,
        }
    }
}

impl ClientQueue {
    fn next_rank(&self) -> f64 {
        self.ranks.iter().copied().fold(-1.0, f64::max) + 1.0
    }

    /// 紧跟在第 at 首之后的先后：在它和打乱前的下一首之间。
    fn rank_after(&self, at: usize) -> f64 {
        let on = self.ranks[at];
        let after = self
            .ranks
            .iter()
            .copied()
            .filter(|rank| *rank > on)
            .fold(on + 1.0, f64::min);
        (on + after) / 2.0
    }

    fn random(&mut self) -> u64 {
        self.seed = self.seed.wrapping_add(0x9e37_79b9_7f4a_7c15);
        let mut x = self.seed;
        x = (x ^ (x >> 30)).wrapping_mul(0xbf58_476d_1ce4_e5b9);
        x = (x ^ (x >> 27)).wrapping_mul(0x94d0_49bb_1331_11eb);
        x ^ (x >> 31)
    }

    /// 按 order 重排，返回 order 方便调用方照着排自己的列表。
    fn arrange(&mut self, shuffle: bool) -> Vec<usize> {
        let count = self.ids.len();
        if count == 0 {
            self.shuffled = shuffle;
            return Vec::new();
        }
        let on = usize::try_from(self.current).ok().filter(|at| *at < count);
        let order: Vec<usize> = if shuffle {
            let mut rest: Vec<usize> = (0..count).filter(|at| Some(*at) != on).collect();
            for k in (1..rest.len()).rev() {
                let j = (self.random() % (k as u64 + 1)) as usize;
                rest.swap(k, j);
            }
            on.into_iter().chain(rest).collect()
        } else {
            let mut order: Vec<usize> = (0..count).collect();
            order.sort_by(|a, b| self.ranks[*a].total_cmp(&self.ranks[*b]));
            order
        };
        self.ids = order.iter().map(|at| self.ids[*at].clone()).collect();
        self.ranks = order.iter().map(|at| self.ranks[*at]).collect();
        if let Some(on) = on {
            self.current = order.iter().position(|at| *at == on).unwrap_or(0) as i32;
        }
        self.shuffled = shuffle;
        order
    }
}

impl ClientQueue {
    pub(crate) fn apply(&mut self, command: ClientQueueCommand) -> ClientQueueChange {
        use ClientQueueCommand::*;
        let count = self.ids.len() as i32;
        let valid = |index| (0..count).contains(&index);
        let mut position = -1;
        let mut appended = Vec::new();
        let mut order = Vec::new();
        match command {
            Reset { ids, index, seed } => {
                self.ranks = (0..ids.len()).map(|rank| rank as f64).collect();
                self.shuffled = false;
                self.ids = ids;
                self.seed = seed as u64;
                self.current = if index < 0 || self.ids.is_empty() {
                    -1
                } else {
                    index.min(self.ids.len() as i32 - 1)
                };
                position = self.current;
            }
            Select { index } if valid(index) => {
                self.current = index;
                position = index;
            }
            Insert { id, next, unique } if !unique || !self.ids.contains(&id) => {
                position = if next {
                    (self.current + 1).clamp(0, count)
                } else {
                    count
                };
                let rank = if count == 0 {
                    0.0
                } else if position == 0 {
                    self.ranks.iter().copied().fold(f64::MAX, f64::min) - 1.0
                } else if position == count {
                    self.next_rank()
                } else {
                    self.rank_after(position as usize - 1)
                };
                self.ids.insert(position as usize, id);
                self.ranks.insert(position as usize, rank);
                if unique && count == 0 {
                    self.current = 0;
                }
            }
            Move { from, to } if valid(from) && valid(to) && from != to => {
                let id = self.ids.remove(from as usize);
                self.ids.insert(to as usize, id);
                let rank = self.ranks.remove(from as usize);
                self.ranks.insert(to as usize, rank);
                if !self.shuffled {
                    // 按顺序时拖动就是改顺序；随机时只改这一轮，关掉随机仍回原顺序
                    self.ranks = (0..self.ids.len()).map(|rank| rank as f64).collect();
                }
                self.current = moved_index(self.current, from, to);
                position = to;
            }
            Remove { index, keep_one } if valid(index) && (!keep_one || count > 1) => {
                self.ids.remove(index as usize);
                self.ranks.remove(index as usize);
                self.current = removed_index(self.current, index, count);
                position = index;
            }
            PlayOrAppend { id } => {
                position = self
                    .ids
                    .iter()
                    .position(|queued| queued == &id)
                    .map_or(count, |index| index as i32);
                if position == count {
                    self.ranks.push(self.next_rank());
                    self.ids.push(id);
                }
                self.current = position;
            }
            RefreshId { index, id } if valid(index) => {
                self.ids[index as usize] = id;
                position = index;
            }
            AppendUnique { additions } => {
                let mut seen: HashSet<&str> = self.ids.iter().map(String::as_str).collect();
                appended.extend(
                    additions
                        .iter()
                        .enumerate()
                        .filter_map(|(index, id)| seen.insert(id).then_some(index)),
                );
                let first = self.next_rank();
                self.ranks
                    .extend((0..appended.len()).map(|k| first + k as f64));
                self.ids
                    .extend(appended.iter().map(|index| additions[*index].clone()));
            }
            Navigate {
                previous: false,
                mode: 1,
                ..
            } if count > 0 => {
                // 随机：列表已经打乱，往下按列表放；放到底再打乱一遍，当前这首排第一，接着放第二首
                let at = self.current.clamp(0, count - 1);
                position = if self.current < 0 {
                    0
                } else if at + 1 < count {
                    at + 1
                } else if count > 2 {
                    order = self.arrange(true);
                    1
                } else {
                    0
                };
            }
            Arrange { shuffle } => {
                order = self.arrange(shuffle);
                position = self.current;
            }
            Navigate {
                previous,
                mode,
                flags,
            } => {
                position = playback_rule(
                    i32::from(previous),
                    count,
                    self.current,
                    mode,
                    0,
                    flags,
                    self.seed,
                );
            }
            _ => {}
        }
        ClientQueueChange {
            current: self.current,
            position,
            appended,
            order,
        }
    }
}

pub(crate) fn call_client_queue(
    queue: &Mutex<ClientQueue>,
    command: &str,
) -> TfResult<ClientQueueChange> {
    let command = serde_json::from_str(command)?;
    let mut queue = queue
        .lock()
        .map_err(|_| TfError::InvalidArgument("队列锁异常".to_owned()))?;
    Ok(queue.apply(command))
}

#[cfg(test)]
#[test]
fn client_queue_preserves_the_selected_occurrence_when_duplicates_move() {
    let queue = Mutex::new(ClientQueue::default());
    let apply = |command| call_client_queue(&queue, command).unwrap();
    apply(r#"{"op":"reset","ids":["same","other","same"],"index":2,"seed":-1}"#);
    assert_eq!(apply(r#"{"op":"move","from":2,"to":0}"#).current, 0);
    assert_eq!(
        apply(r#"{"op":"remove","index":1,"keep_one":false}"#).current,
        0
    );
    assert_eq!(
        apply(r#"{"op":"append_unique","additions":["same","new","new"]}"#).appended,
        [1]
    );
    assert_eq!(
        apply(r#"{"op":"navigate","previous":true,"mode":0,"flags":0}"#).position,
        2
    );
    assert_eq!(apply(r#"{"op":"play_or_append","id":"same"}"#).current, 0);
}

#[cfg(test)]
#[test]
fn client_queue_shuffles_for_real_and_restores_the_order() {
    let queue = Mutex::new(ClientQueue::default());
    let apply = |command: &str| call_client_queue(&queue, command).unwrap();
    let ids = |queue: &Mutex<ClientQueue>| queue.lock().unwrap().ids.clone();
    let list: Vec<String> = (0..20).map(|n| format!("t{n:02}")).collect();
    apply(&serde_json::json!({"op":"reset","ids":list,"index":5,"seed":7}).to_string());
    let shuffled = apply(r#"{"op":"arrange","shuffle":true}"#);
    assert_eq!(shuffled.current, 0);
    assert_eq!(shuffled.order[0], 5);
    assert_eq!(ids(&queue)[0], "t05");
    assert_ne!(ids(&queue), list);
    let mut sorted = ids(&queue);
    sorted.sort();
    assert_eq!(sorted, list);
    // 随机时插一首「下一首播放」，关掉随机后它排在当前这首之后
    apply(r#"{"op":"insert","id":"new","next":true,"unique":false}"#);
    assert_eq!(
        apply(r#"{"op":"navigate","previous":false,"mode":1,"flags":0}"#).position,
        1
    );
    let restored = apply(r#"{"op":"arrange","shuffle":false}"#);
    assert_eq!(restored.current, 5);
    let mut want = list.clone();
    want.insert(6, "new".to_owned());
    assert_eq!(ids(&queue), want);
    // 随机放到最后一首，再往下会重新打乱，当前这首排第一，接着放第二首
    apply(r#"{"op":"arrange","shuffle":true}"#);
    apply(r#"{"op":"select","index":20}"#);
    let last = ids(&queue)[20].clone();
    let round = apply(r#"{"op":"navigate","previous":false,"mode":1,"flags":0}"#);
    assert_eq!(round.position, 1);
    assert_eq!(round.order.len(), 21);
    assert_eq!(ids(&queue)[0], last);
}

fn next_index(count: i32, current: i32, mode: i32, flags: i32, _seed: u64) -> i32 {
    if count <= 0 {
        return -1;
    }
    if current < 0 {
        return 0;
    }
    let index = current.min(count - 1);
    let manual = flags & 1 != 0;
    if mode == 2 && (!manual || flags & 4 != 0) {
        return index;
    }
    if index + 1 < count {
        return index + 1;
    }
    // 随机（1）的列表已经真打乱过，往下按列表放，和列表循环一样；到底由队列重新打乱
    if mode == 3 || mode == 1 || (manual && (mode == 2 || flags & 2 != 0)) {
        return 0;
    }
    -1
}

pub(crate) fn moved_index(current: i32, from: i32, to: i32) -> i32 {
    if current == from {
        to
    } else if from < current && current <= to {
        current - 1
    } else if to <= current && current < from {
        current + 1
    } else {
        current
    }
}

pub(crate) fn removed_index(current: i32, removed: i32, count_before: i32) -> i32 {
    if count_before <= 1 {
        -1
    } else if removed < current {
        current - 1
    } else {
        current.min(count_before - 2)
    }
}

/// 播放队列管理器。
#[derive(Debug, Clone)]
pub struct PlayQueue {
    items: Vec<String>,
    current_index: Option<usize>,
    shuffle: bool,
    repeat: RepeatMode,
    played_history: Vec<String>,
    active_playlist_id: Option<String>,
    playlist_session_ms: Option<u64>,
    playlist_progress: HashMap<String, PlaylistProgress>,
    rng_state: u64,
}

impl Default for PlayQueue {
    fn default() -> Self {
        Self::new()
    }
}

impl PlayQueue {
    /// 创建一个空播放队列。
    pub fn new() -> Self {
        Self {
            items: Vec::new(),
            current_index: None,
            shuffle: false,
            repeat: RepeatMode::Off,
            played_history: Vec::new(),
            active_playlist_id: None,
            playlist_session_ms: None,
            playlist_progress: HashMap::new(),
            rng_state: 0x9E37_79B9_7F4A_7C15,
        }
    }

    /// 供测试注入确定性随机种子。
    pub fn with_seed(mut self, seed: u64) -> Self {
        self.rng_state = seed.max(1);
        self
    }

    /// 替换整个队列并定位到指定下标（可选绑定歌单 ID，自动恢复历史记忆时可传 start_index）。
    pub fn set_queue(
        &mut self,
        track_ids: Vec<String>,
        start_index: Option<usize>,
        playlist_id: Option<String>,
    ) {
        self.items = track_ids;
        self.played_history.clear();
        self.active_playlist_id = playlist_id;
        self.playlist_session_ms = None;
        self.current_index = if self.items.is_empty() {
            None
        } else {
            let idx = start_index.unwrap_or(0).min(self.items.len() - 1);
            self.record_played(&self.items[idx].clone());
            Some(idx)
        };
    }

    /// 设置随机模式。
    pub fn set_shuffle(&mut self, enabled: bool) {
        self.shuffle = enabled;
    }

    /// 设置循环模式。
    pub fn set_repeat(&mut self, mode: RepeatMode) {
        self.repeat = mode;
    }

    /// 获取当前正在播放的曲目 ID。
    pub fn current_track_id(&self) -> Option<&str> {
        self.current_index
            .and_then(|idx| self.items.get(idx))
            .map(String::as_str)
    }

    /// 插播下一首（紧跟当前曲目之后插入）。
    pub fn play_next(&mut self, track_id: impl Into<String>) {
        let track_id = track_id.into();
        if self.items.is_empty() {
            self.items.push(track_id.clone());
            self.current_index = Some(0);
            self.record_played(&track_id);
            return;
        }
        let insert_at = self
            .current_index
            .map(|i| i + 1)
            .unwrap_or(0)
            .min(self.items.len());
        self.items.insert(insert_at, track_id);
    }

    /// 追加到队列末尾。
    pub fn enqueue(&mut self, track_id: impl Into<String>) {
        let track_id = track_id.into();
        self.items.push(track_id.clone());
        if self.current_index.is_none() {
            self.current_index = Some(0);
            self.record_played(&track_id);
        }
    }

    /// 重排队列项，并保持 `current_index` 始终指向当前播放的曲目。
    pub fn move_item(&mut self, from: usize, to: usize) -> TfResult<()> {
        if from >= self.items.len() || to >= self.items.len() {
            return Err(TfError::InvalidArgument("队列重排索引越界".to_string()));
        }
        if from == to {
            return Ok(());
        }
        let item = self.items.remove(from);
        self.items.insert(to, item);

        if let Some(cur) = self.current_index {
            self.current_index = Some(moved_index(cur as i32, from as i32, to as i32) as usize);
        }
        Ok(())
    }

    /// 从队列移除指定位置曲目。
    pub fn remove_item(&mut self, index: usize) -> TfResult<String> {
        if index >= self.items.len() {
            return Err(TfError::InvalidArgument("队列移除索引越界".to_string()));
        }
        let removed = self.items.remove(index);
        if self.items.is_empty() {
            self.current_index = None;
        } else if let Some(cur) = self.current_index {
            self.current_index =
                Some(
                    removed_index(cur as i32, index as i32, (self.items.len() + 1) as i32) as usize,
                );
        }
        Ok(removed)
    }

    /// 前进到下一首（随机模式严格排除 `played_history` 中已播曲目，一轮播完后在列表循环模式下自动重置）。
    pub fn advance_next(&mut self, user_triggered: bool) -> Option<String> {
        if self.items.is_empty() {
            return None;
        }
        let cur = self.current_index.unwrap_or(0);

        if self.repeat == RepeatMode::One && !user_triggered {
            return self.items.get(cur).cloned();
        }

        if self.shuffle {
            let played: HashSet<&str> = self.played_history.iter().map(String::as_str).collect();
            let mut candidates: Vec<usize> = self
                .items
                .iter()
                .enumerate()
                .filter(|(idx, id)| *idx != cur && !played.contains(id.as_str()))
                .map(|(idx, _)| idx)
                .collect();

            if candidates.is_empty() {
                if self.repeat == RepeatMode::All || user_triggered {
                    self.played_history.clear();
                    candidates = (0..self.items.len()).filter(|i| *i != cur).collect();
                    if candidates.is_empty() {
                        candidates.push(cur);
                    }
                } else {
                    return None;
                }
            }

            let pick = (self.next_rand() as usize) % candidates.len();
            let next_idx = candidates[pick];
            self.current_index = Some(next_idx);
            let next_id = self.items[next_idx].clone();
            self.record_played(&next_id);
            return Some(next_id);
        }

        let next_idx = if cur + 1 < self.items.len() {
            cur + 1
        } else if self.repeat == RepeatMode::All {
            0
        } else {
            return None;
        };

        self.current_index = Some(next_idx);
        let next_id = self.items[next_idx].clone();
        self.record_played(&next_id);
        Some(next_id)
    }

    /// 返回上一首。
    pub fn step_previous(&mut self) -> Option<String> {
        if self.items.is_empty() {
            return None;
        }
        if self.played_history.len() >= 2 {
            self.played_history.pop();
            if let Some(prev_id) = self.played_history.last().cloned() {
                if let Some(idx) = self.items.iter().position(|id| id == &prev_id) {
                    self.current_index = Some(idx);
                    return Some(prev_id);
                }
            }
        }
        let cur = self.current_index.unwrap_or(0);
        let prev_idx = if cur > 0 {
            cur - 1
        } else if self.repeat == RepeatMode::All {
            self.items.len() - 1
        } else {
            0
        };
        self.current_index = Some(prev_idx);
        self.items.get(prev_idx).cloned()
    }

    /// 记录当前歌单播放进度（用于跨端歌单进度记忆）。
    pub fn remember_playlist_progress(
        &mut self,
        position_ms: u64,
        now_ms: u64,
    ) -> Option<PlaylistProgress> {
        let playlist_id = self.active_playlist_id.clone()?;
        let track_id = self.current_track_id()?.to_string();
        let progress = PlaylistProgress {
            playlist_id: playlist_id.clone(),
            track_id,
            position_ms,
            session_ms: Some(*self.playlist_session_ms.get_or_insert(now_ms)),
            finished: false,
            updated_at_ms: now_ms,
        };
        self.playlist_progress.insert(playlist_id, progress.clone());
        Some(progress)
    }

    /// 查询指定歌单的上次播放进度。
    pub fn get_playlist_progress(&self, playlist_id: &str) -> Option<&PlaylistProgress> {
        self.playlist_progress.get(playlist_id)
    }

    /// 导出可序列化的队列状态快照。
    pub fn snapshot(&self) -> QueueState {
        QueueState {
            items: self.items.clone(),
            current_index: self.current_index,
            shuffle: self.shuffle,
            repeat: self.repeat,
            played_history: self.played_history.clone(),
            active_playlist_id: self.active_playlist_id.clone(),
        }
    }

    fn record_played(&mut self, track_id: &str) {
        if self.played_history.last().map(String::as_str) != Some(track_id) {
            self.played_history.push(track_id.to_string());
        }
    }

    fn next_rand(&mut self) -> u64 {
        // xorshift64*
        let mut x = self.rng_state;
        x ^= x >> 12;
        x ^= x << 25;
        x ^= x >> 27;
        self.rng_state = x;
        x.wrapping_mul(0x2545_F491_4F6C_DD1D)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn native_queue_rules_visit_every_position_once_before_repeating() {
        for count in [1, 2, 3, 17, 48, 97, 256] {
            let mut visited = HashSet::new();
            let mut current = count / 2;
            let start = current;
            for _ in 0..count {
                assert!(
                    visited.insert(current),
                    "repeated position at count {count}"
                );
                current = playback_rule(0, count, current, 1, 0, 0, 2358);
            }
            assert_eq!(current, start);
        }
        assert_eq!(playback_rule(0, 8, 7, 0, 0, 0, 1), -1);
        assert_eq!(playback_rule(0, 8, 7, 0, 0, 3, 1), 0);
        assert_eq!(playback_rule(0, 8, 4, 2, 0, 0, 1), 4);
        assert_eq!(playback_rule(0, 8, 4, 2, 0, 1, 1), 5);
        assert_eq!(playback_rule(1, 8, 0, 0, 0, 0, 1), 7);
    }

    #[test]
    fn shuffle_excludes_played_history_until_round_complete() {
        let mut q = PlayQueue::new().with_seed(42);
        q.set_queue(
            vec!["a".into(), "b".into(), "c".into(), "d".into()],
            Some(0),
            Some("pl-1".into()),
        );
        q.set_shuffle(true);
        q.set_repeat(RepeatMode::Off);

        let mut seen = HashSet::new();
        seen.insert(q.current_track_id().unwrap().to_string());

        for _ in 0..3 {
            let next = q.advance_next(false).unwrap();
            assert!(seen.insert(next), "一轮随机内不应重复播放已播曲目");
        }
        assert_eq!(seen.len(), 4);
        // 列表不循环时，一轮播完返回 None
        assert!(q.advance_next(false).is_none());
    }

    #[test]
    fn play_next_move_remove_and_playlist_progress() {
        let mut q = PlayQueue::new();
        q.set_queue(
            vec!["t1".into(), "t2".into(), "t3".into()],
            Some(0),
            Some("pl-night".into()),
        );
        q.play_next("t-urgent");
        assert_eq!(q.snapshot().items, vec!["t1", "t-urgent", "t2", "t3"]);

        q.move_item(3, 1).unwrap();
        assert_eq!(q.snapshot().items, vec!["t1", "t3", "t-urgent", "t2"]);
        assert_eq!(q.current_track_id(), Some("t1"));

        let prog = q
            .remember_playlist_progress(64_500, 1_700_000_000_000)
            .unwrap();
        assert_eq!(prog.track_id, "t1");
        assert_eq!(prog.position_ms, 64_500);
        assert_eq!(
            q.get_playlist_progress("pl-night").unwrap().position_ms,
            64_500
        );

        q.remove_item(1).unwrap();
        assert_eq!(q.snapshot().items, vec!["t1", "t-urgent", "t2"]);
    }
}
