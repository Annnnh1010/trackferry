package store

import (
	"context"
	"database/sql"
	"errors"
)

// PlaylistProgress locates an episode by identity so an edited order can still resume it.
type PlaylistProgress struct {
	TrackID   int64  `json:"track_id,omitempty"`
	Online    string `json:"online,omitempty"`
	Position  int64  `json:"position_ms"`
	Finished  bool   `json:"finished,omitempty"`
	SessionMS int64  `json:"session_ms"`
	SampleMS  int64  `json:"sampled_ms"`
}

func (s *Store) PlaylistProgress(ctx context.Context, id string) (p PlaylistProgress, err error) {
	err = s.rd.QueryRowContext(ctx, `SELECT track_id, online, position_ms, finished, session_ms, sampled_ms FROM playlist_progress WHERE playlist = ?`, id).
		Scan(&p.TrackID, &p.Online, &p.Position, &p.Finished, &p.SessionMS, &p.SampleMS)
	if errors.Is(err, sql.ErrNoRows) {
		err = nil
	}
	return
}

func (s *Store) SavePlaylistProgress(ctx context.Context, id string, p PlaylistProgress) error {
	_, err := s.db.ExecContext(ctx, `INSERT INTO playlist_progress(playlist, track_id, online, position_ms, finished, session_ms, sampled_ms)
		VALUES (?, ?, ?, ?, ?, ?, ?) ON CONFLICT(playlist) DO UPDATE SET
		track_id = excluded.track_id, online = excluded.online, position_ms = excluded.position_ms,
		finished = excluded.finished, session_ms = excluded.session_ms, sampled_ms = excluded.sampled_ms
		WHERE excluded.session_ms > playlist_progress.session_ms OR
		      excluded.session_ms = playlist_progress.session_ms AND excluded.sampled_ms > playlist_progress.sampled_ms`,
		id, p.TrackID, p.Online, p.Position, p.Finished, p.SessionMS, p.SampleMS)
	return err
}

func (s *Store) ClearPlaylistProgress(ctx context.Context, id string) error {
	_, err := s.db.ExecContext(ctx, `DELETE FROM playlist_progress WHERE playlist = ?`, id)
	return err
}
