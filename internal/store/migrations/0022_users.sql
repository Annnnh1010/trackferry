-- 多用户账号：id=1 为管理员，升级时从旧 admin 表搬迁。
CREATE TABLE users (
    id            INTEGER PRIMARY KEY AUTOINCREMENT,
    username      TEXT NOT NULL UNIQUE COLLATE NOCASE,
    display_name  TEXT NOT NULL,
    role          TEXT NOT NULL CHECK (role IN ('admin', 'member')),
    password_hash BLOB NOT NULL,
    salt          BLOB NOT NULL,
    iterations    INTEGER NOT NULL,
    disabled      INTEGER NOT NULL DEFAULT 0,
    created_at    TEXT NOT NULL,
    updated_at    TEXT NOT NULL
);
CREATE UNIQUE INDEX users_one_admin ON users(role) WHERE role = 'admin';

-- 将已有管理员凭据原样搬进 users(id=1)；旧 admin 表保留一个版本便于回滚。
INSERT INTO users(id, username, display_name, role, password_hash, salt, iterations, disabled, created_at, updated_at)
SELECT 1, 'admin', '管理员', 'admin', password_hash, salt, iterations, 0, created_at, updated_at
FROM admin WHERE id = 1;

-- 网页会话和原生端设备挂到人上；名字字段（sessions.name、client_devices.name）保持设备名语义不变。
-- 不声明 REFERENCES：SQLite 不允许给已有数据的表加「带外键且默认值非空」的列，旧库升级会失败。
-- 删人时由 DeleteUser 在同一事务里删掉这两张表里的行。
ALTER TABLE sessions        ADD COLUMN user_id INTEGER NOT NULL DEFAULT 1;
ALTER TABLE client_devices  ADD COLUMN user_id INTEGER NOT NULL DEFAULT 1;
ALTER TABLE client_pairings ADD COLUMN user_id INTEGER NOT NULL DEFAULT 0;

CREATE INDEX idx_sessions_user ON sessions(user_id);
CREATE INDEX idx_client_devices_user ON client_devices(user_id, revoked_at);

-- 歌单管理者：list_id 为歌单对外字符串 ID（本地为数字，服务器为「来源~ID」）。
CREATE TABLE list_managers (
    list_id TEXT NOT NULL,
    user_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    PRIMARY KEY (list_id, user_id)
);

-- 闹钟授权：某人可以管理某台音箱上的闹钟。
CREATE TABLE alarm_grants (
    user_id   INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    device_id TEXT NOT NULL,
    PRIMARY KEY (user_id, device_id)
);

-- 闹钟记录创建人，仅用于显示，不参与权限判断。
ALTER TABLE alarms ADD COLUMN created_by INTEGER NOT NULL DEFAULT 1;
