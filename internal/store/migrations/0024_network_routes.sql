-- 客户端在外地址同步状态（完成页与“连接”卡片据此判断已就绪 / 在家打开一次）
ALTER TABLE client_devices ADD COLUMN synced_away_url TEXT NOT NULL DEFAULT '';
ALTER TABLE client_devices ADD COLUMN synced_away_at TEXT NOT NULL DEFAULT '';

-- 音箱线路偏好（固定线路与自动学习到的线路）
ALTER TABLE devices ADD COLUMN route_pin TEXT NOT NULL DEFAULT '';
ALTER TABLE devices ADD COLUMN route_learned TEXT NOT NULL DEFAULT '';
ALTER TABLE devices ADD COLUMN route_streak INTEGER NOT NULL DEFAULT 0;
