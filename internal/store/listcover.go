package store

import (
	"context"
	"database/sql"
	"errors"
	"strings"
)

const listCoverPrefix = "list-cover:"

// ListCover returns the custom artwork for a collection, if it has one.
func (s *Store) ListCover(ctx context.Context, id string) ([]byte, error) {
	var picture []byte
	err := s.rd.QueryRowContext(ctx, `SELECT value FROM settings WHERE key = ?`, listCoverPrefix+id).Scan(&picture)
	if errors.Is(err, sql.ErrNoRows) {
		return nil, nil
	}
	return picture, err
}

// SetListCover keeps artwork alongside the library settings and their backups.
func (s *Store) SetListCover(ctx context.Context, id string, picture []byte) error {
	if len(picture) == 0 {
		_, err := s.db.ExecContext(ctx, `DELETE FROM settings WHERE key = ?`, listCoverPrefix+id)
		return err
	}
	_, err := s.db.ExecContext(ctx, `INSERT INTO settings(key, value) VALUES (?, ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value`, listCoverPrefix+id, picture)
	return err
}

// ListCoverIDs are the collections that have artwork of their own.
func (s *Store) ListCoverIDs(ctx context.Context) ([]string, error) {
	rows, err := s.rd.QueryContext(ctx, `SELECT key FROM settings WHERE key >= ? AND key < ?`, listCoverPrefix, listCoverPrefix[:len(listCoverPrefix)-1]+";")
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := []string{}
	for rows.Next() {
		var key string
		if err := rows.Scan(&key); err != nil {
			return nil, err
		}
		out = append(out, strings.TrimPrefix(key, listCoverPrefix))
	}
	return out, rows.Err()
}
