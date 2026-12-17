CREATE TABLE playlist_progress (
    playlist TEXT PRIMARY KEY,
    track_id INTEGER NOT NULL,
    online TEXT NOT NULL,
    position_ms INTEGER NOT NULL,
    finished INTEGER NOT NULL,
    session_ms INTEGER NOT NULL,
    sampled_ms INTEGER NOT NULL
);
