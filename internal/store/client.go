package store

import (
	"context"
	"crypto/rand"
	"database/sql"
	"encoding/hex"
	"errors"
	"fmt"
	"strconv"
	"time"
)

// 客户端设备平台类型。
const (
	PlatformPhone   = "phone"
	PlatformDesktop = "desktop"
	PlatformTV      = "tv"
)

// 客户端最近链路来源。
const (
	LinkLAN = "lan"
	LinkWAN = "wan"
)

// 配对方式与状态。
const (
	PairingKindCode = "code"
	PairingKindQR   = "qr"

	PairingPending  = "pending"
	PairingApproved = "approved"
	PairingRejected = "rejected"
	PairingConsumed = "consumed"
	PairingExpired  = "expired"
)

// 曲库增量变更实体类型与动作。
const (
	EntityTrack    = "track"
	EntityPlaylist = "playlist"

	ChangeUpsert = "upsert"
	ChangeDelete = "delete"
)

const (
	settingServerID        = "server.id"
	settingMinSyncVersion  = "library.min_sync_version"
	settingSyncVersion     = "library.sync_version"
	defaultKeepChangeLimit = 50000
)

// ClientDevice 表示已配对或已登录的通用原生客户端设备。
type ClientDevice struct {
	ID            string `json:"id"`
	UserID        int64  `json:"user_id,omitempty"`
	Name          string `json:"name"`
	Platform      string `json:"platform"`
	OSVersion     string `json:"os_version,omitempty"`
	AppVersion    string `json:"app_version,omitempty"`
	PairedAt      string `json:"paired_at"`
	LastSeenAt    string `json:"last_seen_at,omitempty"`
	LastLink      string `json:"last_link,omitempty"`
	SyncedAwayURL string `json:"synced_away_url,omitempty"`
	SyncedAwayAt  string `json:"synced_away_at,omitempty"`
	RevokedAt     string `json:"revoked_at,omitempty"`
}

// ClientPairing 表示一次 6 位码或二维码配对会话。
type ClientPairing struct {
	ID          string `json:"id"`
	UserID      int64  `json:"user_id,omitempty"`
	Kind        string `json:"kind"`
	Code        string `json:"code,omitempty"`
	TokenHash   []byte `json:"-"`
	DeviceName  string `json:"device_name,omitempty"`
	Platform    string `json:"platform,omitempty"`
	OSVersion   string `json:"os_version,omitempty"`
	AppVersion  string `json:"app_version,omitempty"`
	Status      string `json:"status"`
	DeviceID    string `json:"device_id,omitempty"`
	IssuedToken string `json:"-"`
	CreatedAt   string `json:"created_at"`
	ExpiresAt   string `json:"expires_at"`
}

// LibraryChange 表示曲库增量同步日志中的单条记录。
type LibraryChange struct {
	Version    int64  `json:"version"`
	EntityType string `json:"entity_type"`
	EntityID   string `json:"entity_id"`
	Action     string `json:"action"`
	ChangedAt  string `json:"changed_at"`
}

// ServerID 返回持久化的服务端稳定唯一标识；不存在时自动生成 UUID v4 并落盘。
func (s *Store) ServerID(ctx context.Context) (string, error) {
	if id, err := s.Setting(ctx, settingServerID); err != nil {
		return "", err
	} else if id != "" {
		return id, nil
	}
	id, err := newUUIDv4()
	if err != nil {
		return "", err
	}
	if _, err := s.db.ExecContext(ctx, `INSERT OR IGNORE INTO settings(key, value) VALUES (?, ?)`, settingServerID, id); err != nil {
		return "", err
	}
	return s.Setting(ctx, settingServerID)
}

func newUUIDv4() (string, error) {
	var b [16]byte
	if _, err := rand.Read(b[:]); err != nil {
		return "", err
	}
	b[6] = (b[6] & 0x0f) | 0x40
	b[8] = (b[8] & 0x3f) | 0x80
	return fmt.Sprintf("%s-%s-%s-%s-%s",
		hex.EncodeToString(b[0:4]),
		hex.EncodeToString(b[4:6]),
		hex.EncodeToString(b[6:8]),
		hex.EncodeToString(b[8:10]),
		hex.EncodeToString(b[10:16]),
	), nil
}

// CreateClientDevice 持久化一台新客户端设备及其令牌哈希。
func (s *Store) CreateClientDevice(ctx context.Context, d ClientDevice, tokenHash []byte) error {
	uid := d.UserID
	if uid <= 0 {
		uid = 1
	}
	_, err := s.db.ExecContext(ctx, insertClientSQL,
		d.ID, uid, d.Name, d.Platform, d.OSVersion, d.AppVersion, tokenHash, d.PairedAt, d.LastSeenAt, d.LastLink, uid)
	return err
}

// ClientDeviceByToken 根据令牌哈希查找未吊销的客户端设备。
func (s *Store) ClientDeviceByToken(ctx context.Context, tokenHash []byte) (ClientDevice, error) {
	var d ClientDevice
	err := s.rd.QueryRowContext(ctx, `
		SELECT id, user_id, name, platform, os_version, app_version, paired_at, last_seen_at, last_link, synced_away_url, synced_away_at, revoked_at
		FROM client_devices WHERE token_hash = ? AND revoked_at = ''`, tokenHash).
		Scan(&d.ID, &d.UserID, &d.Name, &d.Platform, &d.OSVersion, &d.AppVersion, &d.PairedAt, &d.LastSeenAt, &d.LastLink, &d.SyncedAwayURL, &d.SyncedAwayAt, &d.RevokedAt)
	if errors.Is(err, sql.ErrNoRows) {
		return ClientDevice{}, ErrNotFound
	}
	return d, err
}

// ClientDevice 按 ID 查询单台客户端设备（包含已吊销）。
func (s *Store) ClientDevice(ctx context.Context, id string) (ClientDevice, error) {
	var d ClientDevice
	err := s.rd.QueryRowContext(ctx, `
		SELECT id, user_id, name, platform, os_version, app_version, paired_at, last_seen_at, last_link, synced_away_url, synced_away_at, revoked_at
		FROM client_devices WHERE id = ?`, id).
		Scan(&d.ID, &d.UserID, &d.Name, &d.Platform, &d.OSVersion, &d.AppVersion, &d.PairedAt, &d.LastSeenAt, &d.LastLink, &d.SyncedAwayURL, &d.SyncedAwayAt, &d.RevokedAt)
	if errors.Is(err, sql.ErrNoRows) {
		return ClientDevice{}, ErrNotFound
	}
	return d, err
}

// ClientDevices 列出所有未吊销的客户端设备，按最近活跃时间与配对时间倒序排列。
func (s *Store) ClientDevices(ctx context.Context) ([]ClientDevice, error) {
	rows, err := s.rd.QueryContext(ctx, `
		SELECT id, user_id, name, platform, os_version, app_version, paired_at, last_seen_at, last_link, synced_away_url, synced_away_at, revoked_at
		FROM client_devices WHERE revoked_at = ''
		ORDER BY CASE WHEN last_seen_at = '' THEN paired_at ELSE last_seen_at END DESC, id`)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := []ClientDevice{}
	for rows.Next() {
		var d ClientDevice
		if err := rows.Scan(&d.ID, &d.UserID, &d.Name, &d.Platform, &d.OSVersion, &d.AppVersion, &d.PairedAt, &d.LastSeenAt, &d.LastLink, &d.SyncedAwayURL, &d.SyncedAwayAt, &d.RevokedAt); err != nil {
			return nil, err
		}
		out = append(out, d)
	}
	return out, rows.Err()
}

// ClientDevicesByUser 列出指定用户未吊销的客户端设备。
func (s *Store) ClientDevicesByUser(ctx context.Context, userID int64) ([]ClientDevice, error) {
	rows, err := s.rd.QueryContext(ctx, `
		SELECT id, user_id, name, platform, os_version, app_version, paired_at, last_seen_at, last_link, synced_away_url, synced_away_at, revoked_at
		FROM client_devices WHERE user_id = ? AND revoked_at = ''
		ORDER BY CASE WHEN last_seen_at = '' THEN paired_at ELSE last_seen_at END DESC, id`, userID)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := []ClientDevice{}
	for rows.Next() {
		var d ClientDevice
		if err := rows.Scan(&d.ID, &d.UserID, &d.Name, &d.Platform, &d.OSVersion, &d.AppVersion, &d.PairedAt, &d.LastSeenAt, &d.LastLink, &d.SyncedAwayURL, &d.SyncedAwayAt, &d.RevokedAt); err != nil {
			return nil, err
		}
		out = append(out, d)
	}
	return out, rows.Err()
}

// RenameClientDevice 修改未吊销客户端设备的名称。
func (s *Store) RenameClientDevice(ctx context.Context, id, name string) (ClientDevice, error) {
	var d ClientDevice
	err := s.db.QueryRowContext(ctx, `
		UPDATE client_devices SET name = ? WHERE id = ? AND revoked_at = ''
		RETURNING id, user_id, name, platform, os_version, app_version, paired_at, last_seen_at, last_link, synced_away_url, synced_away_at, revoked_at`, name, id).
		Scan(&d.ID, &d.UserID, &d.Name, &d.Platform, &d.OSVersion, &d.AppVersion, &d.PairedAt, &d.LastSeenAt, &d.LastLink, &d.SyncedAwayURL, &d.SyncedAwayAt, &d.RevokedAt)
	if errors.Is(err, sql.ErrNoRows) {
		return ClientDevice{}, ErrNotFound
	}
	return d, err
}

// RevokeClientDevice 即时吊销客户端设备令牌。
func (s *Store) RevokeClientDevice(ctx context.Context, id string, at time.Time) error {
	res, err := s.db.ExecContext(ctx, `UPDATE client_devices SET revoked_at = ? WHERE id = ? AND revoked_at = ''`,
		at.UTC().Format(time.RFC3339), id)
	if err != nil {
		return err
	}
	n, err := res.RowsAffected()
	if err != nil {
		return err
	}
	if n == 0 {
		return ErrNotFound
	}
	return nil
}

// RevokeUserClientDevices 即时吊销指定用户全部客户端设备。
func (s *Store) RevokeUserClientDevices(ctx context.Context, userID int64, at time.Time) error {
	_, err := s.db.ExecContext(ctx, `UPDATE client_devices SET revoked_at = ? WHERE user_id = ? AND revoked_at = ''`,
		at.UTC().Format(time.RFC3339), userID)
	return err
}

// RevokeUserClientDevicesExcept 吊销指定用户除 keepDeviceID 外的全部客户端设备。
func (s *Store) RevokeUserClientDevicesExcept(ctx context.Context, userID int64, keepDeviceID string, at time.Time) error {
	if keepDeviceID == "" {
		return s.RevokeUserClientDevices(ctx, userID, at)
	}
	_, err := s.db.ExecContext(ctx, `UPDATE client_devices SET revoked_at = ? WHERE user_id = ? AND id <> ? AND revoked_at = ''`,
		at.UTC().Format(time.RFC3339), userID, keepDeviceID)
	return err
}

// RevokeClientDeviceForUser 仅当设备属于 userID 时将其吊销。
func (s *Store) RevokeClientDeviceForUser(ctx context.Context, userID int64, id string, at time.Time) error {
	res, err := s.db.ExecContext(ctx, `UPDATE client_devices SET revoked_at = ? WHERE id = ? AND user_id = ? AND revoked_at = ''`,
		at.UTC().Format(time.RFC3339), id, userID)
	if err != nil {
		return err
	}
	n, err := res.RowsAffected()
	if err != nil {
		return err
	}
	if n == 0 {
		return ErrNotFound
	}
	return nil
}

// TouchClientDevice 更新设备最近活跃时间与链路来源（lan / wan）。
func (s *Store) TouchClientDevice(ctx context.Context, id, link string, at time.Time) error {
	_, err := s.db.ExecContext(ctx, `UPDATE client_devices SET last_seen_at = ?, last_link = ? WHERE id = ? AND revoked_at = ''`,
		at.UTC().Format(time.RFC3339), link, id)
	return err
}

// SetClientDeviceSyncedAway 记录客户端已收到并落盘的在外地址及上报时间。
func (s *Store) SetClientDeviceSyncedAway(ctx context.Context, id, awayURL string, at time.Time) error {
	_, err := s.db.ExecContext(ctx, `UPDATE client_devices SET synced_away_url = ?, synced_away_at = ? WHERE id = ? AND revoked_at = ''`,
		awayURL, at.UTC().Format(time.RFC3339), id)
	return err
}

// --- 配对会话 ---

// CreatePairing 保存新的配对会话（6 位码或二维码）。
func (s *Store) CreatePairing(ctx context.Context, p ClientPairing) error {
	_, err := s.db.ExecContext(ctx, `
		INSERT INTO client_pairings(id, user_id, kind, code, token_hash, device_name, platform, os_version, app_version, status, device_id, issued_token, created_at, expires_at)
		VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
		p.ID, p.UserID, p.Kind, p.Code, p.TokenHash, p.DeviceName, p.Platform, p.OSVersion, p.AppVersion, p.Status, p.DeviceID, p.IssuedToken, p.CreatedAt, p.ExpiresAt)
	return err
}

// GetPairing 按 ID 读取配对会话。
func (s *Store) GetPairing(ctx context.Context, id string) (ClientPairing, error) {
	var p ClientPairing
	err := s.rd.QueryRowContext(ctx, `
		SELECT id, user_id, kind, code, token_hash, device_name, platform, os_version, app_version, status, device_id, issued_token, created_at, expires_at
		FROM client_pairings WHERE id = ?`, id).
		Scan(&p.ID, &p.UserID, &p.Kind, &p.Code, &p.TokenHash, &p.DeviceName, &p.Platform, &p.OSVersion, &p.AppVersion, &p.Status, &p.DeviceID, &p.IssuedToken, &p.CreatedAt, &p.ExpiresAt)
	if errors.Is(err, sql.ErrNoRows) {
		return ClientPairing{}, ErrNotFound
	}
	return p, err
}

// GetPendingPairingByCode 按 6 位配对码查找处于等待确认状态的配对会话。
func (s *Store) GetPendingPairingByCode(ctx context.Context, code string) (ClientPairing, error) {
	var p ClientPairing
	err := s.rd.QueryRowContext(ctx, `
		SELECT id, user_id, kind, code, token_hash, device_name, platform, os_version, app_version, status, device_id, issued_token, created_at, expires_at
		FROM client_pairings WHERE kind = ? AND code = ? AND status = ? ORDER BY created_at DESC LIMIT 1`,
		PairingKindCode, code, PairingPending).
		Scan(&p.ID, &p.UserID, &p.Kind, &p.Code, &p.TokenHash, &p.DeviceName, &p.Platform, &p.OSVersion, &p.AppVersion, &p.Status, &p.DeviceID, &p.IssuedToken, &p.CreatedAt, &p.ExpiresAt)
	if errors.Is(err, sql.ErrNoRows) {
		return ClientPairing{}, ErrNotFound
	}
	return p, err
}

// PendingPairings 列出未过期的待确认 6 位码配对请求。
func (s *Store) PendingPairings(ctx context.Context, now time.Time) ([]ClientPairing, error) {
	rows, err := s.rd.QueryContext(ctx, `
		SELECT id, user_id, kind, code, device_name, platform, os_version, app_version, status, device_id, created_at, expires_at
		FROM client_pairings WHERE kind = ? AND status = ? AND expires_at > ?
		ORDER BY created_at DESC`, PairingKindCode, PairingPending, now.UTC().Format(time.RFC3339))
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := []ClientPairing{}
	for rows.Next() {
		var p ClientPairing
		if err := rows.Scan(&p.ID, &p.UserID, &p.Kind, &p.Code, &p.DeviceName, &p.Platform, &p.OSVersion, &p.AppVersion, &p.Status, &p.DeviceID, &p.CreatedAt, &p.ExpiresAt); err != nil {
			return nil, err
		}
		out = append(out, p)
	}
	return out, rows.Err()
}

// ApprovePairing 在单事务中确认配对并创建对应的客户端设备，将一次性令牌暂存待客户端领取。
func (s *Store) ApprovePairing(ctx context.Context, pairingID string, dev ClientDevice, tokenHash []byte, issuedToken string, now time.Time) error {
	uid := dev.UserID
	if uid <= 0 {
		uid = 1
	}
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return err
	}
	defer tx.Rollback()
	res, err := tx.ExecContext(ctx, `
		UPDATE client_pairings SET status = ?, device_id = ?, issued_token = ?, user_id = ?
		WHERE id = ? AND kind = ? AND status = ? AND expires_at > ?`,
		PairingApproved, dev.ID, issuedToken, uid, pairingID, PairingKindCode, PairingPending, now.UTC().Format(time.RFC3339))
	if err != nil {
		return err
	}
	n, err := res.RowsAffected()
	if err != nil {
		return err
	}
	if n == 0 {
		return ErrNotFound
	}
	if _, err := tx.ExecContext(ctx, insertClientSQL,
		dev.ID, uid, dev.Name, dev.Platform, dev.OSVersion, dev.AppVersion, tokenHash, dev.PairedAt, dev.LastSeenAt, dev.LastLink, uid); err != nil {
		return err
	}
	return tx.Commit()
}

// RejectPairing 拒绝处于等待确认状态的配对请求。
func (s *Store) RejectPairing(ctx context.Context, pairingID string) error {
	res, err := s.db.ExecContext(ctx, `UPDATE client_pairings SET status = ? WHERE id = ? AND status = ?`,
		PairingRejected, pairingID, PairingPending)
	if err != nil {
		return err
	}
	n, err := res.RowsAffected()
	if err != nil {
		return err
	}
	if n == 0 {
		return ErrNotFound
	}
	return nil
}

// ConsumePairingToken 原子领取已批准配对的设备令牌，并立即清空暂存令牌将状态置为 consumed。
func (s *Store) ConsumePairingToken(ctx context.Context, pairingID string) (token string, deviceID string, err error) {
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return "", "", err
	}
	defer tx.Rollback()
	err = tx.QueryRowContext(ctx, `
		SELECT issued_token, device_id FROM client_pairings
		WHERE id = ? AND status = ? AND issued_token <> ''`, pairingID, PairingApproved).
		Scan(&token, &deviceID)
	if errors.Is(err, sql.ErrNoRows) {
		return "", "", ErrNotFound
	}
	if err != nil {
		return "", "", err
	}
	if _, err := tx.ExecContext(ctx, `UPDATE client_pairings SET status = ?, issued_token = '' WHERE id = ?`,
		PairingConsumed, pairingID); err != nil {
		return "", "", err
	}
	if err := tx.Commit(); err != nil {
		return "", "", err
	}
	return token, deviceID, nil
}

// ConsumeQRPairing 原子核销一次性二维码配对令牌并创建新客户端设备（归属生成二维码的用户）。
func (s *Store) ConsumeQRPairing(ctx context.Context, qrTokenHash []byte, dev ClientDevice, deviceTokenHash []byte, now time.Time) error {
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return err
	}
	defer tx.Rollback()
	var uid int64
	err = tx.QueryRowContext(ctx, `
		UPDATE client_pairings SET status = ?, device_id = ?, device_name = ?, platform = ?, os_version = ?, app_version = ?
		WHERE kind = ? AND token_hash = ? AND status = ? AND expires_at > ?
		RETURNING user_id`,
		PairingConsumed, dev.ID, dev.Name, dev.Platform, dev.OSVersion, dev.AppVersion,
		PairingKindQR, qrTokenHash, PairingPending, now.UTC().Format(time.RFC3339)).Scan(&uid)
	if errors.Is(err, sql.ErrNoRows) {
		return ErrNotFound
	}
	if err != nil {
		return err
	}
	if uid <= 0 {
		uid = 1
	}
	if _, err := tx.ExecContext(ctx, insertClientSQL,
		dev.ID, uid, dev.Name, dev.Platform, dev.OSVersion, dev.AppVersion, deviceTokenHash, dev.PairedAt, dev.LastSeenAt, dev.LastLink, uid); err != nil {
		return err
	}
	return tx.Commit()
}

// PrunePairings 清理已过期的配对记录（并清除残留的暂存令牌）。
func (s *Store) PrunePairings(ctx context.Context, now time.Time) error {
	cutoff := now.Add(-24 * time.Hour).UTC().Format(time.RFC3339)
	nowStr := now.UTC().Format(time.RFC3339)
	if _, err := s.db.ExecContext(ctx, `UPDATE client_pairings SET status = ?, issued_token = '' WHERE status IN (?, ?) AND expires_at <= ?`,
		PairingExpired, PairingPending, PairingApproved, nowStr); err != nil {
		return err
	}
	_, err := s.db.ExecContext(ctx, `DELETE FROM client_pairings WHERE expires_at <= ?`, cutoff)
	return err
}

// --- 曲库同步版本号与变更日志 ---

// LibraryVersion 返回当前曲库全局单调递增版本号。
func (s *Store) LibraryVersion(ctx context.Context) (int64, error) {
	var maxV sql.NullInt64
	if err := s.rd.QueryRowContext(ctx, `SELECT MAX(version) FROM library_changes`).Scan(&maxV); err != nil {
		return 0, err
	}
	v := maxV.Int64
	if raw, err := s.Setting(ctx, settingSyncVersion); err == nil && raw != "" {
		if sv, err := strconv.ParseInt(raw, 10, 64); err == nil && sv > v {
			v = sv
		}
	}
	return v, nil
}

// MinLibraryVersion 返回仍可支持增量同步的最小基准版本号（0 表示尚无修剪截断）。
func (s *Store) MinLibraryVersion(ctx context.Context) (int64, error) {
	raw, err := s.Setting(ctx, settingMinSyncVersion)
	if err != nil || raw == "" {
		return 0, err
	}
	v, err := strconv.ParseInt(raw, 10, 64)
	if err != nil {
		return 0, nil
	}
	return v, nil
}

// RecordLibraryChange 写入一条曲库变更记录并返回新的版本号。
func (s *Store) RecordLibraryChange(ctx context.Context, entityType, entityID, action string) (int64, error) {
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return 0, err
	}
	defer tx.Rollback()
	v, err := recordLibraryChangeTx(ctx, tx, entityType, entityID, action)
	if err != nil {
		return 0, err
	}
	if err := tx.Commit(); err != nil {
		return 0, err
	}
	return v, nil
}

func recordLibraryChangeTx(ctx context.Context, tx *sql.Tx, entityType, entityID, action string) (int64, error) {
	res, err := tx.ExecContext(ctx, `INSERT INTO library_changes(entity_type, entity_id, action, changed_at) VALUES (?, ?, ?, ?)`,
		entityType, entityID, action, time.Now().UTC().Format(time.RFC3339Nano))
	if err != nil {
		return 0, err
	}
	v, err := res.LastInsertId()
	if err != nil {
		return 0, err
	}
	if _, err := tx.ExecContext(ctx, `INSERT INTO settings(key, value) VALUES (?, ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value`,
		settingSyncVersion, strconv.FormatInt(v, 10)); err != nil {
		return 0, err
	}
	return v, nil
}

// LibraryChangesSince 读取版本号大于 since 的增量变更，最多返回 limit 条。
func (s *Store) LibraryChangesSince(ctx context.Context, since int64, limit int) ([]LibraryChange, error) {
	if limit <= 0 {
		limit = 500
	}
	rows, err := s.rd.QueryContext(ctx, `
		SELECT version, entity_type, entity_id, action, changed_at
		FROM library_changes WHERE version > ? ORDER BY version ASC LIMIT ?`, since, limit)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := []LibraryChange{}
	for rows.Next() {
		var c LibraryChange
		if err := rows.Scan(&c.Version, &c.EntityType, &c.EntityID, &c.Action, &c.ChangedAt); err != nil {
			return nil, err
		}
		out = append(out, c)
	}
	return out, rows.Err()
}

// PruneLibraryChanges 只保留最近 keep 条曲库变更记录，并更新最小可增量同步版本号。
func (s *Store) PruneLibraryChanges(ctx context.Context, keep int) error {
	if keep <= 0 {
		keep = defaultKeepChangeLimit
	}
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return err
	}
	defer tx.Rollback()
	var cutoff sql.NullInt64
	err = tx.QueryRowContext(ctx, `
		SELECT version FROM library_changes ORDER BY version DESC LIMIT 1 OFFSET ?`, keep).Scan(&cutoff)
	if errors.Is(err, sql.ErrNoRows) || !cutoff.Valid {
		return nil
	}
	if err != nil {
		return err
	}
	if _, err := tx.ExecContext(ctx, `DELETE FROM library_changes WHERE version <= ?`, cutoff.Int64); err != nil {
		return err
	}
	if _, err := tx.ExecContext(ctx, `INSERT INTO settings(key, value) VALUES (?, ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value`,
		settingMinSyncVersion, strconv.FormatInt(cutoff.Int64, 10)); err != nil {
		return err
	}
	return tx.Commit()
}
