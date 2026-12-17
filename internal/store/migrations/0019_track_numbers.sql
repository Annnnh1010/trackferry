-- Where a song stands on its album, as the music server numbers it: 0 when not said.
ALTER TABLE tracks ADD COLUMN track_no INTEGER NOT NULL DEFAULT 0;
ALTER TABLE tracks ADD COLUMN disc_no INTEGER NOT NULL DEFAULT 0;
