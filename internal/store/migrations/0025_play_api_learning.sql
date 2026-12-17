-- 音箱推流接口自动学习结果（"" 按型号默认 | "music" player_play_music | "url" player_play_url）
ALTER TABLE devices ADD COLUMN play_api_learned TEXT NOT NULL DEFAULT '';
ALTER TABLE devices ADD COLUMN play_api_streak INTEGER NOT NULL DEFAULT 0;
