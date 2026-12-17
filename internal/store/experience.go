package store

import (
	"context"
	"database/sql"
	"errors"
	"time"
)

const (
	Switchable  = "switchable"
	LocalOnly   = "local_only"
	HomeControl = "home_control"
	LocalPlayer = "local_player"

	initialModeSQL  = `CASE (SELECT experience_policy FROM users WHERE id = ?) WHEN 'local_only' THEN 'local_player' ELSE 'home_control' END`
	insertClientSQL = `INSERT INTO client_devices(id, user_id, name, platform, os_version, app_version, token_hash, paired_at, last_seen_at, last_link, revoked_at, experience_mode)
		VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, '', ` + initialModeSQL + `)`
)

var (
	ErrExperience = errors.New("invalid playback experience")
	ErrLocalOnly  = errors.New("local playback only")
)

type PolicyChange struct {
	User     User
	Previous string
	Affected int64
}

func ValidPolicy(policy string) bool {
	return policy == Switchable || policy == LocalOnly
}

func (s *Store) SetUserExperiencePolicy(ctx context.Context, userID int64, policy string) (PolicyChange, error) {
	if !ValidPolicy(policy) {
		return PolicyChange{}, ErrExperience
	}
	return s.UpdateUserWithPolicy(ctx, userID, nil, nil, nil, policy)
}

func (s *Store) ClientUserByToken(ctx context.Context, tokenHash []byte) (ClientDevice, User, error) {
	var device ClientDevice
	var user User
	err := s.rd.QueryRowContext(ctx, `SELECT d.id, d.user_id, d.name, d.platform, d.os_version, d.app_version, d.paired_at, d.last_seen_at, d.last_link,
		u.username, u.display_name, u.role, u.experience_policy, d.experience_mode
		FROM client_devices d JOIN users u ON d.user_id = u.id
		WHERE d.token_hash = ? AND d.revoked_at = '' AND u.disabled = 0`, tokenHash).Scan(
		&device.ID, &device.UserID, &device.Name, &device.Platform, &device.OSVersion, &device.AppVersion,
		&device.PairedAt, &device.LastSeenAt, &device.LastLink, &user.Username, &user.DisplayName,
		&user.Role, &user.ExperiencePolicy, &user.ExperienceMode)
	if errors.Is(err, sql.ErrNoRows) {
		return ClientDevice{}, User{}, ErrNotFound
	}
	user.ID = device.UserID
	return device, user, err
}

func (s *Store) SetSessionExperienceMode(ctx context.Context, userID int64, token, mode string) (string, error) {
	return s.setExperienceMode(ctx, userID, "", hashToken(token), mode)
}

func (s *Store) SetClientDeviceExperienceMode(ctx context.Context, userID int64, deviceID string, tokenHash []byte, mode string) (string, error) {
	if deviceID == "" {
		return "", ErrNotFound
	}
	return s.setExperienceMode(ctx, userID, deviceID, tokenHash, mode)
}

func (s *Store) setExperienceMode(ctx context.Context, userID int64, deviceID string, digest []byte, mode string) (string, error) {
	if mode != HomeControl && mode != LocalPlayer {
		return "", ErrExperience
	}
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return "", err
	}
	defer tx.Rollback()
	var policy, expiry string
	if deviceID == "" {
		err = tx.QueryRowContext(ctx, `SELECT u.experience_policy, s.expires_at FROM users u JOIN sessions s ON s.user_id = u.id
			WHERE u.disabled = 0 AND u.id = ? AND s.token_hash = ?`, userID, digest).Scan(&policy, &expiry)
		if err == nil {
			until, parseErr := time.Parse(time.RFC3339Nano, expiry)
			if parseErr != nil || !time.Now().Before(until) {
				return "", ErrNotFound
			}
		}
	} else {
		err = tx.QueryRowContext(ctx, `SELECT u.experience_policy FROM users u JOIN client_devices d ON d.user_id = u.id
			WHERE u.disabled = 0 AND u.id = ? AND d.id = ? AND d.token_hash = ? AND d.revoked_at = ''`, userID, deviceID, digest).Scan(&policy)
	}
	if errors.Is(err, sql.ErrNoRows) {
		return "", ErrNotFound
	}
	if err != nil {
		return "", err
	}
	if !ValidPolicy(policy) || policy == LocalOnly && mode == HomeControl {
		return "", ErrLocalOnly
	}
	var result sql.Result
	if deviceID == "" {
		result, err = tx.ExecContext(ctx, `UPDATE sessions SET experience_mode = ? WHERE user_id = ? AND token_hash = ?`, mode, userID, digest)
	} else {
		result, err = tx.ExecContext(ctx, `UPDATE client_devices SET experience_mode = ? WHERE user_id = ? AND id = ? AND token_hash = ? AND revoked_at = ''`, mode, userID, deviceID, digest)
	}
	if err != nil {
		return "", err
	}
	if count, err := result.RowsAffected(); err != nil {
		return "", err
	} else if count != 1 {
		return "", ErrNotFound
	}
	return policy, tx.Commit()
}
