-- 立体声组合：将米家已配对立体声的两台小爱音箱绑定为主推音箱 + 配对音箱，
-- 仅在用户通过专项测试实测满意并确认（verified = 1）后正式接管语音归并与锁定推流路线。
CREATE TABLE stereo_pairs (
    id             TEXT PRIMARY KEY,
    name           TEXT NOT NULL,
    lead_device_id TEXT NOT NULL UNIQUE,
    peer_device_id TEXT NOT NULL UNIQUE,
    play_api       TEXT NOT NULL DEFAULT '',
    verified       INTEGER NOT NULL DEFAULT 0,
    created_at     TEXT NOT NULL,
    updated_at     TEXT NOT NULL,
    CHECK (lead_device_id <> peer_device_id)
);
