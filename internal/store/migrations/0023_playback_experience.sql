ALTER TABLE users ADD COLUMN experience_policy TEXT NOT NULL DEFAULT 'switchable'
    CHECK (experience_policy IN ('switchable', 'local_only')
           AND (role <> 'admin' OR experience_policy = 'switchable'));
ALTER TABLE sessions ADD COLUMN experience_mode TEXT NOT NULL DEFAULT 'home_control'
    CHECK (experience_mode IN ('home_control', 'local_player'));
ALTER TABLE client_devices ADD COLUMN experience_mode TEXT NOT NULL DEFAULT 'home_control'
    CHECK (experience_mode IN ('home_control', 'local_player'));
