-- Online songs get what their own platform lacks the same way library songs do: lyrics may come
-- from another platform (lyrics_from says which), and a cover found for a song by its title and
-- singer is kept here, by those names. An empty cover with a time is a miss, asked again later.
ALTER TABLE online_lyrics ADD COLUMN lyrics_from TEXT NOT NULL DEFAULT '';

CREATE TABLE song_covers (
    key      TEXT PRIMARY KEY,
    cover    TEXT NOT NULL,
    tried_ms INTEGER NOT NULL
);
CREATE INDEX song_covers_tried ON song_covers(tried_ms);
