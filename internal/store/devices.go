package store

import (
	"context"
	"database/sql"
	"errors"
	"time"
)

// Device modes.
const (
	ModeOff      = "off"
	ModeObserve  = "observe"
	ModeTakeover = "takeover"
)

// 音箱取歌线路偏好。
const (
	RouteAuto = ""
	RouteHome = "home"
	RouteAway = "away"
)

// 音箱推流接口偏好（自动学习，不暴露手动配置）。
const (
	PlayAPIAuto  = ""
	PlayAPIMusic = "music"
	PlayAPIURL   = "url"
)

const deviceCols = `device_id, name, alias, model, hardware, miot_did, presence, mode, first_seen_at, last_seen_at, in_account, hush, mp3, cover_audio_id, route_pin, route_learned, route_streak, play_api_learned, play_api_streak`

// Device is a speaker known to TrackFerry.
type Device struct {
	DeviceID       string    `json:"device_id"`
	Name           string    `json:"name"`
	Alias          string    `json:"alias"`
	Model          string    `json:"model"`
	Hardware       string    `json:"hardware"`
	MiotDID        string    `json:"miot_did"`
	Presence       string    `json:"presence"`
	Mode           string    `json:"mode"`
	Hush           string    `json:"hush"`                       // "" (up to the model) | normal | strong | wait
	MP3            bool      `json:"mp3"`                        // lossless songs reach it as MP3: switched on
	MP3Off         bool      `json:"-"`                          // switched off; with neither, the model decides (xiaomi.WantsMP3)
	CoverAudioID   string    `json:"cover_audio_id"`             // 带屏音箱自定义静态默认封面 audio_id，空则用默认 OurAudioID
	RoutePin       string    `json:"route_pin,omitempty"`        // "" (auto) | home | away
	RouteLearned   string    `json:"route_learned,omitempty"`    // "" | home | away
	RouteStreak    int       `json:"-"`                          // 连续切到另一条线路成功的次数
	PlayAPILearned string    `json:"play_api_learned,omitempty"` // "" | music | url
	PlayAPIStreak  int       `json:"-"`                          // 连续降级到备选推流接口成功的次数
	FirstSeenAt    time.Time `json:"first_seen_at"`
	LastSeenAt     time.Time `json:"last_seen_at"`
	InAccount      bool      `json:"in_account"`
}

// DiscoveredDevice is what an account device list reports.
type DiscoveredDevice struct {
	DeviceID string
	Name     string
	Alias    string
	Model    string
	Hardware string
	MiotDID  string
	Presence string
}

// SyncResult summarises a device-list sync.
type SyncResult struct {
	Added   int `json:"added"`
	Updated int `json:"updated"`
	Missing int `json:"missing"`
}

// SyncDevices records the account's current device list. New speakers start in mode "off";
// existing ones keep the mode the user chose. Speakers no longer in the account are kept,
// marked in_account = 0, so their history and settings survive.
func (s *Store) SyncDevices(ctx context.Context, found []DiscoveredDevice, now time.Time) (SyncResult, error) {
	var res SyncResult
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return res, err
	}
	defer tx.Rollback()
	at := ts(now)
	seen := map[string]bool{}
	for _, d := range found {
		if d.DeviceID == "" || seen[d.DeviceID] {
			continue
		}
		seen[d.DeviceID] = true
		var exists int
		if err := tx.QueryRowContext(ctx, "SELECT COUNT(*) FROM devices WHERE device_id = ?", d.DeviceID).Scan(&exists); err != nil {
			return res, err
		}
		if exists == 0 {
			res.Added++
		} else {
			res.Updated++
		}
		_, err := tx.ExecContext(ctx, `INSERT INTO devices(device_id, name, alias, model, hardware, miot_did, presence, mode, first_seen_at, last_seen_at, in_account)
			VALUES (?, ?, ?, ?, ?, ?, ?, 'off', ?, ?, 1)
			ON CONFLICT(device_id) DO UPDATE SET name = excluded.name, alias = excluded.alias, model = excluded.model,
				hardware = excluded.hardware, miot_did = excluded.miot_did, presence = excluded.presence,
				last_seen_at = excluded.last_seen_at, in_account = 1`,
			d.DeviceID, d.Name, d.Alias, d.Model, d.Hardware, d.MiotDID, d.Presence, at, at)
		if err != nil {
			return res, err
		}
	}
	rows, err := tx.QueryContext(ctx, "SELECT device_id FROM devices WHERE in_account = 1")
	if err != nil {
		return res, err
	}
	var gone []string
	for rows.Next() {
		var id string
		if err := rows.Scan(&id); err != nil {
			rows.Close()
			return res, err
		}
		if !seen[id] {
			gone = append(gone, id)
		}
	}
	rows.Close()
	for _, id := range gone {
		if _, err := tx.ExecContext(ctx, "UPDATE devices SET in_account = 0 WHERE device_id = ?", id); err != nil {
			return res, err
		}
		if _, err := tx.ExecContext(ctx, "DELETE FROM alarm_grants WHERE device_id = ?", id); err != nil {
			return res, err
		}
	}
	res.Missing = len(gone)
	return res, tx.Commit()
}

// Devices lists all known speakers, those still in the account first.
func (s *Store) Devices(ctx context.Context) ([]Device, error) {
	rows, err := s.rd.QueryContext(ctx, `SELECT `+deviceCols+`
		FROM devices ORDER BY in_account DESC, name, device_id`)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := []Device{}
	for rows.Next() {
		d, err := scanDevice(rows)
		if err != nil {
			return nil, err
		}
		out = append(out, d)
	}
	return out, rows.Err()
}

// SetDeviceMode changes how TrackFerry treats one speaker.
func (s *Store) SetDeviceMode(ctx context.Context, id, mode string) (Device, error) {
	res, err := s.db.ExecContext(ctx, "UPDATE devices SET mode = ? WHERE device_id = ?", mode, id)
	if err != nil {
		return Device{}, err
	}
	if n, _ := res.RowsAffected(); n == 0 {
		return Device{}, ErrNotFound
	}
	row := s.rd.QueryRowContext(ctx, `SELECT `+deviceCols+`
		FROM devices WHERE device_id = ?`, id)
	d, err := scanDevice(row)
	if errors.Is(err, sql.ErrNoRows) {
		return Device{}, ErrNotFound
	}
	return d, err
}

// SetDeviceHush changes how a speaker is kept quiet while Xiao AI answers.
func (s *Store) SetDeviceHush(ctx context.Context, id, hush string) error {
	_, err := s.db.ExecContext(ctx, "UPDATE devices SET hush = ? WHERE device_id = ?", hush, id)
	return err
}

// SetDeviceMP3 turns the lossless-to-MP3 conversion on or off for one speaker. The column
// holds 0 while nobody chose, 1 for on and 2 for off.
func (s *Store) SetDeviceMP3(ctx context.Context, id string, on bool) error {
	v := 2
	if on {
		v = 1
	}
	_, err := s.db.ExecContext(ctx, "UPDATE devices SET mp3 = ? WHERE device_id = ?", v, id)
	return err
}

// SetDeviceCoverAudioID 设置带屏音箱的自定义静态默认封面 audio_id（空字符串表示恢复默认）。
func (s *Store) SetDeviceCoverAudioID(ctx context.Context, id, audioID string) error {
	_, err := s.db.ExecContext(ctx, "UPDATE devices SET cover_audio_id = ? WHERE device_id = ?", audioID, id)
	return err
}

// SetDeviceRoutePin 设置音箱的固定取歌线路（"" 自动 / "home" 在家 / "away" 在外）。
func (s *Store) SetDeviceRoutePin(ctx context.Context, id, pin string) error {
	_, err := s.db.ExecContext(ctx, "UPDATE devices SET route_pin = ? WHERE device_id = ?", pin, id)
	return err
}

// SetDeviceRouteLearned 更新音箱自动记住的线路与连续切换计数。
func (s *Store) SetDeviceRouteLearned(ctx context.Context, id, learned string, streak int) error {
	_, err := s.db.ExecContext(ctx, "UPDATE devices SET route_learned = ?, route_streak = ? WHERE device_id = ?", learned, streak, id)
	return err
}

// SetDevicePlayAPILearned 更新音箱自动记住的推流接口（music / url）与连续切换计数。
func (s *Store) SetDevicePlayAPILearned(ctx context.Context, id, learned string, streak int) error {
	_, err := s.db.ExecContext(ctx, "UPDATE devices SET play_api_learned = ?, play_api_streak = ? WHERE device_id = ?", learned, streak, id)
	return err
}

type scanner interface{ Scan(...any) error }

func scanDevice(r scanner) (Device, error) {
	var d Device
	var first, last string
	var in, mp3 int
	if err := r.Scan(&d.DeviceID, &d.Name, &d.Alias, &d.Model, &d.Hardware, &d.MiotDID, &d.Presence, &d.Mode, &first, &last, &in, &d.Hush, &mp3, &d.CoverAudioID, &d.RoutePin, &d.RouteLearned, &d.RouteStreak, &d.PlayAPILearned, &d.PlayAPIStreak); err != nil {
		return d, err
	}
	d.InAccount, d.MP3, d.MP3Off = in == 1, mp3 == 1, mp3 == 2
	d.FirstSeenAt, _ = time.Parse(time.RFC3339Nano, first)
	d.LastSeenAt, _ = time.Parse(time.RFC3339Nano, last)
	return d, nil
}
