package store

import (
	"context"
	"crypto/rand"
	"database/sql"
	"encoding/hex"
	"errors"
	"strings"
	"time"
)

// ErrStereoConflict 表示音箱已被其他立体声组合占用，或主副音箱相同。
var ErrStereoConflict = errors.New("音箱已在其他立体声组合中")

// StereoPair 表示一组已配对的立体声小爱音箱组合。
// 只有 Verified 为 true 且 PlayAPI 非空时，才会实际接管语音归并与锁定推流路线。
type StereoPair struct {
	ID           string    `json:"id"`
	Name         string    `json:"name"`
	LeadDeviceID string    `json:"lead_device_id"`
	PeerDeviceID string    `json:"peer_device_id"`
	PlayAPI      string    `json:"play_api"` // "" | url | music_type | music
	Verified     bool      `json:"verified"`
	CreatedAt    time.Time `json:"created_at"`
	UpdatedAt    time.Time `json:"updated_at"`
}

// Active 返回组合是否已通过用户实测确认并启用。
func (p StereoPair) Active() bool {
	return p.Verified && p.PlayAPI != "" && p.LeadDeviceID != "" && p.PeerDeviceID != "" && p.LeadDeviceID != p.PeerDeviceID
}

// StereoPairs 列出全部立体声组合（按创建时间正序）。
func (s *Store) StereoPairs(ctx context.Context) ([]StereoPair, error) {
	rows, err := s.rd.QueryContext(ctx, `SELECT id, name, lead_device_id, peer_device_id, play_api, verified, created_at, updated_at
		FROM stereo_pairs ORDER BY created_at, id`)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := []StereoPair{}
	for rows.Next() {
		p, err := scanStereoPair(rows)
		if err != nil {
			return nil, err
		}
		out = append(out, p)
	}
	return out, rows.Err()
}

// StereoPairByID 按 ID 查询单个立体声组合。
func (s *Store) StereoPairByID(ctx context.Context, id string) (StereoPair, error) {
	row := s.rd.QueryRowContext(ctx, `SELECT id, name, lead_device_id, peer_device_id, play_api, verified, created_at, updated_at
		FROM stereo_pairs WHERE id = ?`, id)
	p, err := scanStereoPair(row)
	if errors.Is(err, sql.ErrNoRows) {
		return StereoPair{}, ErrNotFound
	}
	return p, err
}

// StereoPairForDevice 查询某台音箱所属的立体声组合（无论作为主箱还是副箱）。
func (s *Store) StereoPairForDevice(ctx context.Context, deviceID string) (StereoPair, bool, error) {
	if deviceID == "" {
		return StereoPair{}, false, nil
	}
	row := s.rd.QueryRowContext(ctx, `SELECT id, name, lead_device_id, peer_device_id, play_api, verified, created_at, updated_at
		FROM stereo_pairs WHERE lead_device_id = ? OR peer_device_id = ? LIMIT 1`, deviceID, deviceID)
	p, err := scanStereoPair(row)
	if errors.Is(err, sql.ErrNoRows) {
		return StereoPair{}, false, nil
	}
	if err != nil {
		return StereoPair{}, false, err
	}
	return p, true, nil
}

// SaveStereoPair 新建或更新一个立体声组合，确保同一台音箱最多属于一个组合。
func (s *Store) SaveStereoPair(ctx context.Context, p StereoPair, now time.Time) (StereoPair, error) {
	p.Name = strings.TrimSpace(p.Name)
	p.LeadDeviceID = strings.TrimSpace(p.LeadDeviceID)
	p.PeerDeviceID = strings.TrimSpace(p.PeerDeviceID)
	p.PlayAPI = strings.TrimSpace(p.PlayAPI)
	if p.LeadDeviceID == "" || p.PeerDeviceID == "" || p.LeadDeviceID == p.PeerDeviceID {
		return StereoPair{}, ErrStereoConflict
	}
	if p.Name == "" {
		p.Name = "立体声组合"
	}
	if !p.Verified {
		p.Verified = false
	}
	if p.Verified && p.PlayAPI == "" {
		p.Verified = false
	}

	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return StereoPair{}, err
	}
	defer tx.Rollback()

	// 检查两台音箱是否已被其他组合占用（交叉位置也要查，避免 A-B 与 B-C 冲突）。
	var conflict int
	err = tx.QueryRowContext(ctx, `SELECT COUNT(*) FROM stereo_pairs
		WHERE id <> ? AND (lead_device_id IN (?, ?) OR peer_device_id IN (?, ?))`,
		p.ID, p.LeadDeviceID, p.PeerDeviceID, p.LeadDeviceID, p.PeerDeviceID).Scan(&conflict)
	if err != nil {
		return StereoPair{}, err
	}
	if conflict > 0 {
		return StereoPair{}, ErrStereoConflict
	}

	if now.IsZero() {
		now = time.Now()
	}
	nowStr := ts(now)
	ver := 0
	if p.Verified {
		ver = 1
	}

	if p.ID == "" {
		p.ID = newStereoID()
		p.CreatedAt = now.UTC()
		p.UpdatedAt = now.UTC()
		_, err = tx.ExecContext(ctx, `INSERT INTO stereo_pairs(id, name, lead_device_id, peer_device_id, play_api, verified, created_at, updated_at)
			VALUES (?, ?, ?, ?, ?, ?, ?, ?)`,
			p.ID, p.Name, p.LeadDeviceID, p.PeerDeviceID, p.PlayAPI, ver, nowStr, nowStr)
		if err != nil {
			return StereoPair{}, err
		}
	} else {
		var createdRaw string
		err = tx.QueryRowContext(ctx, `SELECT created_at FROM stereo_pairs WHERE id = ?`, p.ID).Scan(&createdRaw)
		if errors.Is(err, sql.ErrNoRows) {
			return StereoPair{}, ErrNotFound
		}
		if err != nil {
			return StereoPair{}, err
		}
		p.CreatedAt, _ = time.Parse(time.RFC3339Nano, createdRaw)
		p.UpdatedAt = now.UTC()
		_, err = tx.ExecContext(ctx, `UPDATE stereo_pairs
			SET name = ?, lead_device_id = ?, peer_device_id = ?, play_api = ?, verified = ?, updated_at = ?
			WHERE id = ?`,
			p.Name, p.LeadDeviceID, p.PeerDeviceID, p.PlayAPI, ver, nowStr, p.ID)
		if err != nil {
			return StereoPair{}, err
		}
	}
	if err := tx.Commit(); err != nil {
		return StereoPair{}, err
	}
	return p, nil
}

// DeleteStereoPair 解散一个立体声组合，两台音箱立刻恢复独立运行。
func (s *Store) DeleteStereoPair(ctx context.Context, id string) error {
	res, err := s.db.ExecContext(ctx, `DELETE FROM stereo_pairs WHERE id = ?`, id)
	if err != nil {
		return err
	}
	n, _ := res.RowsAffected()
	if n == 0 {
		return ErrNotFound
	}
	return nil
}

func scanStereoPair(row interface{ Scan(...any) error }) (StereoPair, error) {
	var p StereoPair
	var ver int
	var created, updated string
	if err := row.Scan(&p.ID, &p.Name, &p.LeadDeviceID, &p.PeerDeviceID, &p.PlayAPI, &ver, &created, &updated); err != nil {
		return StereoPair{}, err
	}
	p.Verified = ver != 0
	p.CreatedAt, _ = time.Parse(time.RFC3339Nano, created)
	p.UpdatedAt, _ = time.Parse(time.RFC3339Nano, updated)
	return p, nil
}

func newStereoID() string {
	var b [8]byte
	_, _ = rand.Read(b[:])
	return "st_" + hex.EncodeToString(b[:])
}
