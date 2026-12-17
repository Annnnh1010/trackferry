-- Favourites and playlists kept here, for whoever keeps them here rather than in 飞牛音乐.
-- A song is named by a ref, not by tracks.id: "lib:<tracks.path>" for a song of the library,
-- "on:<source>:<id>" for an online one, "" for one known only by name. Title and artist are
-- kept with it, so a song that moved or left the library can be found again by name.
CREATE TABLE lists (
    id         INTEGER PRIMARY KEY AUTOINCREMENT,
    kind       TEXT NOT NULL,           -- favorites | playlist
    name       TEXT NOT NULL,
    created_ms INTEGER NOT NULL,
    updated_ms INTEGER NOT NULL
);

CREATE TABLE list_items (
    list_id     INTEGER NOT NULL REFERENCES lists(id) ON DELETE CASCADE,
    pos         INTEGER NOT NULL,
    ref         TEXT NOT NULL,
    title       TEXT NOT NULL,
    artist      TEXT NOT NULL,
    album       TEXT NOT NULL DEFAULT '',
    duration_ms INTEGER NOT NULL DEFAULT 0,
    song        TEXT NOT NULL DEFAULT '', -- an online song: what identifies it (online.Saved, JSON)
    added_ms    INTEGER NOT NULL,
    PRIMARY KEY (list_id, pos)
);
CREATE INDEX list_items_ref ON list_items(list_id, ref);
