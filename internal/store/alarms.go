package store

import (
	"context"
	"database/sql"
	"errors"
	"time"
)

// Alarm 表示一条服务端音乐闹钟 / 定时播单规则。
type Alarm struct {
	ID            int64  `json:"id"`
	Name          string `json:"name"`
	Enabled       bool   `json:"enabled"`
	DeviceID      string `json:"device_id"`
	Hour          int    `json:"hour"`
	Minute        int    `json:"minute"`
	RepeatKind    string `json:"repeat_kind"`   // once | weekdays | cn_workday | cn_restday | cn_holiday
	WeekdaysMask  int    `json:"weekdays_mask"` // bit0=周日 .. bit6=周六
	SourceKind    string `json:"source_kind"`   // track | online | list | favorites | chart
	SourceRef     string `json:"source_ref"`    // JSON
	SourceLabel   string `json:"source_label"`
	Shuffle       bool   `json:"shuffle"`
	EndMode       string `json:"end_mode"`  // once | repeat_count | duration
	EndValue      int    `json:"end_value"` // 次数或分钟数
	Volume        int    `json:"volume"`    // 0 沿用当前音量，1-100 指定音量
	RestoreVolume bool   `json:"restore_volume"`
	ConflictMode  string `json:"conflict_mode"` // interrupt | skip
	FallbackTone  bool   `json:"fallback_tone"`
	LastRunAt     string `json:"last_run_at,omitempty"`
	LastStatus    string `json:"last_status,omitempty"` // "" | ok | skipped | failed | stopped
	LastError     string `json:"last_error,omitempty"`
	CreatedBy     int64  `json:"created_by,omitempty"`
	CreatedAt     string `json:"created_at,omitempty"`
	UpdatedAt     string `json:"updated_at,omitempty"`
}

const alarmCols = `id, name, enabled, device_id, hour, minute, repeat_kind, weekdays_mask,
	source_kind, source_ref, source_label, shuffle, end_mode, end_value,
	volume, restore_volume, conflict_mode, fallback_tone,
	last_run_at, last_status, last_error, created_by, created_at, updated_at`

func scanAlarm(r scanner) (Alarm, error) {
	var a Alarm
	var en, sh, rv, fb int
	err := r.Scan(
		&a.ID, &a.Name, &en, &a.DeviceID, &a.Hour, &a.Minute, &a.RepeatKind, &a.WeekdaysMask,
		&a.SourceKind, &a.SourceRef, &a.SourceLabel, &sh, &a.EndMode, &a.EndValue,
		&a.Volume, &rv, &a.ConflictMode, &fb,
		&a.LastRunAt, &a.LastStatus, &a.LastError, &a.CreatedBy, &a.CreatedAt, &a.UpdatedAt,
	)
	a.Enabled = en == 1
	a.Shuffle = sh == 1
	a.RestoreVolume = rv == 1
	a.FallbackTone = fb == 1
	return a, err
}

func boolInt(b bool) int {
	if b {
		return 1
	}
	return 0
}

// Alarms 返回所有音乐闹钟，按时间升序排列。
func (s *Store) Alarms(ctx context.Context) ([]Alarm, error) {
	rows, err := s.rd.QueryContext(ctx, `SELECT `+alarmCols+` FROM alarms ORDER BY hour, minute, id`)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := []Alarm{}
	for rows.Next() {
		a, err := scanAlarm(rows)
		if err != nil {
			return nil, err
		}
		out = append(out, a)
	}
	return out, rows.Err()
}

// Alarm 返回指定 ID 的音乐闹钟。
func (s *Store) Alarm(ctx context.Context, id int64) (Alarm, error) {
	a, err := scanAlarm(s.rd.QueryRowContext(ctx, `SELECT `+alarmCols+` FROM alarms WHERE id = ?`, id))
	if errors.Is(err, sql.ErrNoRows) {
		return a, ErrNotFound
	}
	return a, err
}

// CreateAlarm 创建一条音乐闹钟。
func (s *Store) CreateAlarm(ctx context.Context, a Alarm, now time.Time) (Alarm, error) {
	at := ts(now)
	createdBy := a.CreatedBy
	if createdBy <= 0 {
		createdBy = 1
	}
	res, err := s.db.ExecContext(ctx, `INSERT INTO alarms(
		name, enabled, device_id, hour, minute, repeat_kind, weekdays_mask,
		source_kind, source_ref, source_label, shuffle, end_mode, end_value,
		volume, restore_volume, conflict_mode, fallback_tone,
		last_run_at, last_status, last_error, created_by, created_at, updated_at
	) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, '', '', '', ?, ?, ?)`,
		a.Name, boolInt(a.Enabled), a.DeviceID, a.Hour, a.Minute, a.RepeatKind, a.WeekdaysMask,
		a.SourceKind, a.SourceRef, a.SourceLabel, boolInt(a.Shuffle), a.EndMode, a.EndValue,
		a.Volume, boolInt(a.RestoreVolume), a.ConflictMode, boolInt(a.FallbackTone),
		createdBy, at, at,
	)
	if err != nil {
		return Alarm{}, err
	}
	id, _ := res.LastInsertId()
	return s.Alarm(ctx, id)
}

// UpdateAlarm 更新一条音乐闹钟的配置。
func (s *Store) UpdateAlarm(ctx context.Context, a Alarm, now time.Time) (Alarm, error) {
	res, err := s.db.ExecContext(ctx, `UPDATE alarms SET
		name = ?, enabled = ?, device_id = ?, hour = ?, minute = ?, repeat_kind = ?, weekdays_mask = ?,
		source_kind = ?, source_ref = ?, source_label = ?, shuffle = ?, end_mode = ?, end_value = ?,
		volume = ?, restore_volume = ?, conflict_mode = ?, fallback_tone = ?, updated_at = ?
		WHERE id = ?`,
		a.Name, boolInt(a.Enabled), a.DeviceID, a.Hour, a.Minute, a.RepeatKind, a.WeekdaysMask,
		a.SourceKind, a.SourceRef, a.SourceLabel, boolInt(a.Shuffle), a.EndMode, a.EndValue,
		a.Volume, boolInt(a.RestoreVolume), a.ConflictMode, boolInt(a.FallbackTone), ts(now), a.ID,
	)
	if err != nil {
		return Alarm{}, err
	}
	if n, _ := res.RowsAffected(); n == 0 {
		return Alarm{}, ErrNotFound
	}
	return s.Alarm(ctx, a.ID)
}

// DeleteAlarm 删除一条音乐闹钟。
func (s *Store) DeleteAlarm(ctx context.Context, id int64) error {
	res, err := s.db.ExecContext(ctx, `DELETE FROM alarms WHERE id = ?`, id)
	if err != nil {
		return err
	}
	if n, _ := res.RowsAffected(); n == 0 {
		return ErrNotFound
	}
	return nil
}

// RecordAlarmRun 记录闹钟最近一次执行结果；disableOnce 为 true 时自动关闭单次闹钟。
func (s *Store) RecordAlarmRun(ctx context.Context, id int64, at time.Time, status, errMsg string, disableOnce bool) error {
	if disableOnce {
		_, err := s.db.ExecContext(ctx, `UPDATE alarms SET last_run_at = ?, last_status = ?, last_error = ?, enabled = 0, updated_at = ? WHERE id = ?`,
			ts(at), status, errMsg, ts(at), id)
		return err
	}
	_, err := s.db.ExecContext(ctx, `UPDATE alarms SET last_run_at = ?, last_status = ?, last_error = ?, updated_at = ? WHERE id = ?`,
		ts(at), status, errMsg, ts(at), id)
	return err
}
