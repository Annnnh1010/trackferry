-- 带屏音箱自定义静态默认封面 audio_id，以及服务端音乐闹钟表。
ALTER TABLE devices ADD COLUMN cover_audio_id TEXT NOT NULL DEFAULT '';

CREATE TABLE alarms (
    id             INTEGER PRIMARY KEY AUTOINCREMENT,
    name           TEXT NOT NULL,
    enabled        INTEGER NOT NULL DEFAULT 1,
    device_id      TEXT NOT NULL,
    hour           INTEGER NOT NULL,
    minute         INTEGER NOT NULL,
    repeat_kind    TEXT NOT NULL DEFAULT 'weekdays', -- once | weekdays | cn_workday | cn_restday | cn_holiday
    weekdays_mask  INTEGER NOT NULL DEFAULT 0,       -- bit0=周日 .. bit6=周六
    source_kind    TEXT NOT NULL,                    -- track | online | list | favorites | chart
    source_ref     TEXT NOT NULL DEFAULT '{}',       -- JSON，存曲目/歌单/榜单/Subsonic 引用
    source_label   TEXT NOT NULL DEFAULT '',
    shuffle        INTEGER NOT NULL DEFAULT 0,
    end_mode       TEXT NOT NULL DEFAULT 'once',     -- once | repeat_count | duration
    end_value      INTEGER NOT NULL DEFAULT 1,
    volume         INTEGER NOT NULL DEFAULT 0,       -- 0 表示沿用当前音量，1-100 指定响铃音量
    restore_volume INTEGER NOT NULL DEFAULT 1,
    conflict_mode  TEXT NOT NULL DEFAULT 'interrupt',-- interrupt | skip
    fallback_tone  INTEGER NOT NULL DEFAULT 1,
    last_run_at    TEXT NOT NULL DEFAULT '',
    last_status    TEXT NOT NULL DEFAULT '',         -- '' | ok | skipped | failed | stopped
    last_error     TEXT NOT NULL DEFAULT '',
    created_at     TEXT NOT NULL,
    updated_at     TEXT NOT NULL
);

CREATE INDEX idx_alarms_enabled ON alarms(enabled, hour, minute);
