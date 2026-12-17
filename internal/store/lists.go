package store

import (
	"context"
	"database/sql"
	"errors"
	"strings"
	"time"
)

// Kinds of list.
const (
	ListFavorites = "favorites"
	ListPlaylist  = "playlist"
	ListMirror    = "mirror" // a read-only copy of a list kept elsewhere
)

// MaxListItems bounds one list.
const MaxListItems = 2000

// ListRow is a list kept here.
type ListRow struct {
	ID        int64  `json:"id"`
	Kind      string `json:"kind"`
	Name      string `json:"name"`
	Count     int    `json:"count"`
	CreatedMS int64  `json:"created_ms"`
	UpdatedMS int64  `json:"updated_ms"`
	// A mirror's.
	Source    string `json:"source,omitempty"`
	ExtID     string `json:"ext_id,omitempty"`
	Tag       string `json:"tag,omitempty"`
	Cover     string `json:"cover,omitempty"`
	SyncedMS  int64  `json:"synced_ms,omitempty"`
	SyncError string `json:"sync_error,omitempty"`
}

// ListItem is one song of a list.
type ListItem struct {
	Pos        int    `json:"pos"`
	Ref        string `json:"ref"`
	Title      string `json:"title"`
	Artist     string `json:"artist"`
	Album      string `json:"album,omitempty"`
	DurationMS int64  `json:"duration_ms,omitempty"`
	Song       string `json:"-"` // an online song: what identifies it, as JSON
	AddedMS    int64  `json:"added_ms"`
}

// ErrNoList is a list that is not here (any more).
var ErrNoList = errors.New("没有这个列表了")

// ErrListFull is a list at MaxListItems.
var ErrListFull = errors.New("一个列表最多放 2000 首")

const listCols = `l.id, l.kind, l.name, l.created_ms, l.updated_ms, (SELECT COUNT(*) FROM list_items i WHERE i.list_id = l.id),
	l.source, l.ext_id, l.tag, l.cover, l.synced_ms, l.sync_error`

func scanList(sc interface{ Scan(...any) error }) (ListRow, error) {
	var l ListRow
	err := sc.Scan(&l.ID, &l.Kind, &l.Name, &l.CreatedMS, &l.UpdatedMS, &l.Count, &l.Source, &l.ExtID, &l.Tag, &l.Cover, &l.SyncedMS, &l.SyncError)
	return l, err
}

// Lists are the playlists kept here, the oldest first. The favourites are not among them.
func (s *Store) Lists(ctx context.Context) ([]ListRow, error) { return s.listsOf(ctx, ListPlaylist) }

// Mirrors are the copies of lists kept elsewhere, the oldest first.
func (s *Store) Mirrors(ctx context.Context) ([]ListRow, error) { return s.listsOf(ctx, ListMirror) }

func (s *Store) listsOf(ctx context.Context, kind string) ([]ListRow, error) {
	rows, err := s.rd.QueryContext(ctx, `SELECT `+listCols+` FROM lists l WHERE l.kind = ? ORDER BY l.id`, kind)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := []ListRow{}
	for rows.Next() {
		l, err := scanList(rows)
		if err != nil {
			return nil, err
		}
		out = append(out, l)
	}
	return out, rows.Err()
}

// List reads one list.
func (s *Store) List(ctx context.Context, id int64) (ListRow, error) {
	l, err := scanList(s.rd.QueryRowContext(ctx, `SELECT `+listCols+` FROM lists l WHERE l.id = ?`, id))
	if errors.Is(err, sql.ErrNoRows) {
		return l, ErrNoList
	}
	return l, err
}

// Favorites is the list of favourites, made the first time it is asked for.
func (s *Store) Favorites(ctx context.Context) (ListRow, error) {
	l, err := scanList(s.db.QueryRowContext(ctx, `SELECT `+listCols+` FROM lists l WHERE l.kind = ? ORDER BY l.id LIMIT 1`, ListFavorites))
	if !errors.Is(err, sql.ErrNoRows) {
		return l, err
	}
	return s.newList(ctx, ListFavorites, "我的收藏")
}

// CreateList makes an empty playlist.
func (s *Store) CreateList(ctx context.Context, name string) (ListRow, error) {
	return s.newList(ctx, ListPlaylist, name)
}

func (s *Store) newList(ctx context.Context, kind, name string) (ListRow, error) {
	now := time.Now().UnixMilli()
	res, err := s.db.ExecContext(ctx, `INSERT INTO lists(kind, name, created_ms, updated_ms) VALUES (?, ?, ?, ?)`, kind, name, now, now)
	if err != nil {
		return ListRow{}, err
	}
	id, err := res.LastInsertId()
	return ListRow{ID: id, Kind: kind, Name: name, CreatedMS: now, UpdatedMS: now}, err
}

// RenameList names a playlist anew.
func (s *Store) RenameList(ctx context.Context, id int64, name string) error {
	res, err := s.db.ExecContext(ctx, `UPDATE lists SET name = ?, updated_ms = ? WHERE id = ? AND kind = ?`, name, time.Now().UnixMilli(), id, ListPlaylist)
	return gone(res, err)
}

// DeleteList removes a playlist and its songs. The favourites stay.
func (s *Store) DeleteList(ctx context.Context, id int64) error {
	res, err := s.db.ExecContext(ctx, `DELETE FROM lists WHERE id = ? AND kind = ?`, id, ListPlaylist)
	return gone(res, err)
}

// MirrorOf is the mirror of a list kept elsewhere, ErrNoList when there is none.
func (s *Store) MirrorOf(ctx context.Context, source, ext string) (ListRow, error) {
	l, err := scanList(s.rd.QueryRowContext(ctx, `SELECT `+listCols+` FROM lists l WHERE l.kind = ? AND l.source = ? AND l.ext_id = ?`, ListMirror, source, ext))
	if errors.Is(err, sql.ErrNoRows) {
		return l, ErrNoList
	}
	return l, err
}

// CreateMirror makes an empty mirror; one there is already for the same list is returned instead.
func (s *Store) CreateMirror(ctx context.Context, source, ext, tag, name, cover string) (ListRow, error) {
	if l, err := s.MirrorOf(ctx, source, ext); !errors.Is(err, ErrNoList) {
		return l, err
	}
	now := time.Now().UnixMilli()
	res, err := s.db.ExecContext(ctx, `INSERT INTO lists(kind, name, created_ms, updated_ms, source, ext_id, tag, cover) VALUES (?, ?, ?, ?, ?, ?, ?, ?)`,
		ListMirror, name, now, now, source, ext, tag, cover)
	if err != nil {
		return ListRow{}, err
	}
	id, err := res.LastInsertId()
	return ListRow{ID: id, Kind: ListMirror, Name: name, CreatedMS: now, UpdatedMS: now, Source: source, ExtID: ext, Tag: tag, Cover: cover}, err
}

// SetMirror replaces what a mirror holds with what the list holds now, and notes the pull. Past
// MaxListItems the rest is left out.
func (s *Store) SetMirror(ctx context.Context, id int64, name, cover string, items []ListItem) error {
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return err
	}
	defer tx.Rollback()
	now := time.Now().UnixMilli()
	res, err := tx.ExecContext(ctx, `UPDATE lists SET name = ?, cover = ?, synced_ms = ?, sync_error = '', updated_ms = ? WHERE id = ? AND kind = ?`, name, cover, now, now, id, ListMirror)
	if err := gone(res, err); err != nil {
		return err
	}
	if _, err := tx.ExecContext(ctx, `DELETE FROM list_items WHERE list_id = ?`, id); err != nil {
		return err
	}
	for i, it := range items[:min(len(items), MaxListItems)] {
		if _, err := tx.ExecContext(ctx, `INSERT INTO list_items(list_id, pos, ref, title, artist, album, duration_ms, song, added_ms) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)`,
			id, i, it.Ref, it.Title, it.Artist, it.Album, it.DurationMS, it.Song, now); err != nil {
			return err
		}
	}
	return tx.Commit()
}

// MirrorFailed notes why a pull did not work; what the mirror holds stays.
func (s *Store) MirrorFailed(ctx context.Context, id int64, why string) error {
	res, err := s.db.ExecContext(ctx, `UPDATE lists SET sync_error = ? WHERE id = ? AND kind = ?`, why, id, ListMirror)
	return gone(res, err)
}

// DeleteMirror stops following a list kept elsewhere; it stays as it is there.
func (s *Store) DeleteMirror(ctx context.Context, id int64) error {
	res, err := s.db.ExecContext(ctx, `DELETE FROM lists WHERE id = ? AND kind = ?`, id, ListMirror)
	return gone(res, err)
}

func gone(res sql.Result, err error) error {
	if err != nil {
		return err
	}
	if n, _ := res.RowsAffected(); n == 0 {
		return ErrNoList
	}
	return nil
}

// ListItems are the songs of a list in order.
func (s *Store) ListItems(ctx context.Context, id int64) ([]ListItem, error) {
	rows, err := s.rd.QueryContext(ctx, `SELECT pos, ref, title, artist, album, duration_ms, song, added_ms FROM list_items WHERE list_id = ? ORDER BY pos`, id)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := []ListItem{}
	for rows.Next() {
		var it ListItem
		if err := rows.Scan(&it.Pos, &it.Ref, &it.Title, &it.Artist, &it.Album, &it.DurationMS, &it.Song, &it.AddedMS); err != nil {
			return nil, err
		}
		out = append(out, it)
	}
	return out, rows.Err()
}

// same reports items naming one song: the same ref, or, for songs known only by name, the
// same title and artist.
func same(a, b ListItem) bool {
	if a.Ref != "" || b.Ref != "" {
		return a.Ref == b.Ref
	}
	return strings.EqualFold(strings.TrimSpace(a.Title), strings.TrimSpace(b.Title)) &&
		strings.EqualFold(strings.TrimSpace(a.Artist), strings.TrimSpace(b.Artist))
}

// AddListItems puts songs at the end of a list. Songs it holds already are skipped; added is
// how many went in. A list that would grow past MaxListItems takes what fits and says so.
func (s *Store) AddListItems(ctx context.Context, id int64, items []ListItem) (added int, err error) {
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return 0, err
	}
	defer tx.Rollback()
	var kind string
	if err := tx.QueryRowContext(ctx, `SELECT kind FROM lists WHERE id = ?`, id).Scan(&kind); errors.Is(err, sql.ErrNoRows) {
		return 0, ErrNoList
	} else if err != nil {
		return 0, err
	}
	var have []ListItem
	rows, err := tx.QueryContext(ctx, `SELECT ref, title, artist FROM list_items WHERE list_id = ?`, id)
	if err != nil {
		return 0, err
	}
	for rows.Next() {
		var it ListItem
		if err := rows.Scan(&it.Ref, &it.Title, &it.Artist); err != nil {
			rows.Close()
			return 0, err
		}
		have = append(have, it)
	}
	rows.Close()
	if err := rows.Err(); err != nil {
		return 0, err
	}
	next := len(have)
	now := time.Now().UnixMilli()
	full := false
next:
	for _, it := range items {
		for _, h := range have {
			if same(h, it) {
				continue next
			}
		}
		if next >= MaxListItems {
			full = true
			break
		}
		if _, err := tx.ExecContext(ctx, `INSERT INTO list_items(list_id, pos, ref, title, artist, album, duration_ms, song, added_ms) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)`,
			id, next, it.Ref, it.Title, it.Artist, it.Album, it.DurationMS, it.Song, now); err != nil {
			return 0, err
		}
		have = append(have, it)
		next++
		added++
	}
	if added > 0 {
		if _, err := tx.ExecContext(ctx, `UPDATE lists SET updated_ms = ? WHERE id = ?`, now, id); err != nil {
			return 0, err
		}
	}
	if err := tx.Commit(); err != nil {
		return 0, err
	}
	if full {
		return added, ErrListFull
	}
	return added, nil
}

// RemoveListItem takes a song out of a list; false when it was not there.
func (s *Store) RemoveListItem(ctx context.Context, id int64, it ListItem) (bool, error) {
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return false, err
	}
	defer tx.Rollback()
	rows, err := tx.QueryContext(ctx, `SELECT pos, ref, title, artist FROM list_items WHERE list_id = ? ORDER BY pos`, id)
	if err != nil {
		return false, err
	}
	at := -1
	for rows.Next() {
		var h ListItem
		if err := rows.Scan(&h.Pos, &h.Ref, &h.Title, &h.Artist); err != nil {
			rows.Close()
			return false, err
		}
		if at < 0 && same(h, it) {
			at = h.Pos
		}
	}
	rows.Close()
	if err := rows.Err(); err != nil || at < 0 {
		return false, err
	}
	if _, err := tx.ExecContext(ctx, `DELETE FROM list_items WHERE list_id = ? AND pos = ?`, id, at); err != nil {
		return false, err
	}
	// Two steps, so no position is held twice on the way.
	if _, err := tx.ExecContext(ctx, `UPDATE list_items SET pos = -pos WHERE list_id = ? AND pos > ?`, id, at); err != nil {
		return false, err
	}
	if _, err := tx.ExecContext(ctx, `UPDATE list_items SET pos = -pos - 1 WHERE list_id = ? AND pos < 0`, id); err != nil {
		return false, err
	}
	if _, err := tx.ExecContext(ctx, `UPDATE lists SET updated_ms = ? WHERE id = ?`, time.Now().UnixMilli(), id); err != nil {
		return false, err
	}
	return true, tx.Commit()
}

// FavoriteTracks are the songs of the library marked as favourites in the database, whatever
// source they belong to.
func (s *Store) FavoriteTracks(ctx context.Context) ([]TrackRow, error) {
	rows, err := s.rd.QueryContext(ctx, `SELECT path, title, artist, album, duration_ms, guid FROM tracks WHERE favorite = 1 ORDER BY id`)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var out []TrackRow
	for rows.Next() {
		var t TrackRow
		if err := rows.Scan(&t.Path, &t.Title, &t.Artist, &t.Album, &t.DurationMS, &t.GUID); err != nil {
			return nil, err
		}
		out = append(out, t)
	}
	return out, rows.Err()
}
