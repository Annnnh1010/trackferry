-- Read-only copies of lists kept elsewhere (kind = 'mirror'): a 网易云 playlist, followed by
-- its link or from the linked account. They are pulled, never pushed back.
ALTER TABLE lists ADD COLUMN source TEXT NOT NULL DEFAULT '';     -- netease
ALTER TABLE lists ADD COLUMN ext_id TEXT NOT NULL DEFAULT '';     -- its ID there
ALTER TABLE lists ADD COLUMN tag TEXT NOT NULL DEFAULT '';        -- liked: the account's 我喜欢的音乐
ALTER TABLE lists ADD COLUMN cover TEXT NOT NULL DEFAULT '';      -- NetCover ID of its picture
ALTER TABLE lists ADD COLUMN synced_ms INTEGER NOT NULL DEFAULT 0; -- the last pull that worked
ALTER TABLE lists ADD COLUMN sync_error TEXT NOT NULL DEFAULT ''; -- why the last pull did not
CREATE UNIQUE INDEX lists_ext ON lists(source, ext_id) WHERE kind = 'mirror';
