package store

import (
	"context"
	"database/sql"
	"encoding/hex"
	"errors"
	"strings"
	"time"
)

// 用户角色常量。
const (
	RoleAdmin  = "admin"
	RoleMember = "member"
)

// ErrDuplicateUsername 表示用户名已被占用（不区分大小写）。
var ErrDuplicateUsername = errors.New("duplicate username")

// ErrAdminProtected 表示管理员账号不可停用或删除。
var ErrAdminProtected = errors.New("admin protected")

// User 表示服务端持久化账号（id=1 为管理员，其余为家庭成员）。
type User struct {
	ID               int64  `json:"id"`
	Username         string `json:"username"`
	DisplayName      string `json:"display_name"`
	Role             string `json:"role"`
	ExperiencePolicy string `json:"-"`
	ExperienceMode   string `json:"-"`
	PasswordHash     []byte `json:"-"`
	Salt             []byte `json:"-"`
	Iterations       int    `json:"-"`
	Disabled         bool   `json:"disabled"`
	CreatedAt        string `json:"created_at"`
	UpdatedAt        string `json:"updated_at"`
}

// UserSession 表示单个网页会话摘要（ID 为 token_hash 十六进制，不暴露原始 Cookie）。
type UserSession struct {
	ID        string `json:"id"`
	UserID    int64  `json:"user_id"`
	Name      string `json:"name"`
	CreatedAt string `json:"created_at"`
	ExpiresAt string `json:"expires_at"`
}

// ListManager 表示歌单的单个管理者摘要。
type ListManager struct {
	ID   int64  `json:"id"`
	Name string `json:"name"`
}

func scanUser(row interface{ Scan(dest ...any) error }) (User, error) {
	var u User
	var disabled int
	err := row.Scan(
		&u.ID, &u.Username, &u.DisplayName, &u.Role,
		&u.PasswordHash, &u.Salt, &u.Iterations,
		&disabled, &u.CreatedAt, &u.UpdatedAt, &u.ExperiencePolicy,
	)
	if errors.Is(err, sql.ErrNoRows) {
		return User{}, ErrNotFound
	}
	u.Disabled = disabled != 0
	return u, err
}

// UserByID 按 ID 查询账号。
func (s *Store) UserByID(ctx context.Context, id int64) (User, error) {
	return scanUser(s.rd.QueryRowContext(ctx, `
		SELECT id, username, display_name, role, password_hash, salt, iterations, disabled, created_at, updated_at, experience_policy
		FROM users WHERE id = ?`, id))
}

// UserByUsername 按用户名（忽略大小写）查询账号。
func (s *Store) UserByUsername(ctx context.Context, username string) (User, error) {
	return scanUser(s.rd.QueryRowContext(ctx, `
		SELECT id, username, display_name, role, password_hash, salt, iterations, disabled, created_at, updated_at, experience_policy
		FROM users WHERE username = ? COLLATE NOCASE`, strings.TrimSpace(username)))
}

// AdminUser 返回管理员账号，未初始化时返回 ErrNotFound。
func (s *Store) AdminUser(ctx context.Context) (User, error) {
	return scanUser(s.rd.QueryRowContext(ctx, `
		SELECT id, username, display_name, role, password_hash, salt, iterations, disabled, created_at, updated_at, experience_policy
		FROM users WHERE role = 'admin' LIMIT 1`))
}

// ListUsers 返回全部账号（管理员置顶，成员按 ID 升序）。
func (s *Store) ListUsers(ctx context.Context) ([]User, error) {
	rows, err := s.rd.QueryContext(ctx, `
		SELECT id, username, display_name, role, password_hash, salt, iterations, disabled, created_at, updated_at, experience_policy
		FROM users ORDER BY CASE WHEN role = 'admin' THEN 0 ELSE 1 END, id ASC`)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := []User{}
	for rows.Next() {
		u, err := scanUser(rows)
		if err != nil {
			return nil, err
		}
		out = append(out, u)
	}
	return out, rows.Err()
}

// HasMembers 返回是否存在至少一个家庭成员账号（供登录页决定是否显示用户名框）。
func (s *Store) HasMembers(ctx context.Context) (bool, error) {
	var n int
	if err := s.rd.QueryRowContext(ctx, `SELECT COUNT(1) FROM users WHERE role = 'member'`).Scan(&n); err != nil {
		return false, err
	}
	return n > 0, nil
}

// CreateMember 创建新的家庭成员账号。
func (s *Store) CreateMember(ctx context.Context, username, displayName string, cred AdminCredential) (User, error) {
	return s.CreateMemberWithPolicy(ctx, username, displayName, cred, Switchable)
}

func (s *Store) CreateMemberWithPolicy(ctx context.Context, username, displayName string, cred AdminCredential, policy string) (User, error) {
	if !ValidPolicy(policy) {
		return User{}, ErrExperience
	}
	now := ts(time.Now())
	res, err := s.db.ExecContext(ctx, `
		INSERT INTO users(username, display_name, role, password_hash, salt, iterations, disabled, created_at, updated_at, experience_policy)
		VALUES (?, ?, 'member', ?, ?, ?, 0, ?, ?, ?)`,
		strings.TrimSpace(username), strings.TrimSpace(displayName), cred.Hash, cred.Salt, cred.Iterations, now, now, policy)
	if err != nil {
		if strings.Contains(strings.ToLower(err.Error()), "unique") {
			return User{}, ErrDuplicateUsername
		}
		return User{}, err
	}
	id, err := res.LastInsertId()
	if err != nil {
		return User{}, err
	}
	return s.UserByID(ctx, id)
}

// UpdateUser 更新账号用户名、显示名与停用状态；用户名不区分大小写地去重。
// 停用成员时在同一事务内立即吊销其所有网页会话和原生端设备。
func (s *Store) UpdateUser(ctx context.Context, id int64, username, displayName *string, disabled *bool) (User, error) {
	change, err := s.UpdateUserWithPolicy(ctx, id, username, displayName, disabled, "")
	return change.User, err
}

func (s *Store) UpdateUserWithPolicy(ctx context.Context, id int64, username, displayName *string, disabled *bool, policy string) (PolicyChange, error) {
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return PolicyChange{}, err
	}
	defer tx.Rollback()

	cur, err := scanUser(tx.QueryRowContext(ctx, `
		SELECT id, username, display_name, role, password_hash, salt, iterations, disabled, created_at, updated_at, experience_policy
		FROM users WHERE id = ?`, id))
	if err != nil {
		return PolicyChange{}, err
	}
	if cur.Role == RoleAdmin && (policy != "" || disabled != nil && *disabled) {
		return PolicyChange{}, ErrAdminProtected
	}
	change := PolicyChange{Previous: cur.ExperiencePolicy}
	if policy == "" {
		policy = cur.ExperiencePolicy
	}
	if !ValidPolicy(policy) {
		return PolicyChange{}, ErrExperience
	}
	if policy == cur.ExperiencePolicy && username == nil && displayName == nil && disabled == nil {
		change.User = cur
		return change, nil
	}

	nextUsername := cur.Username
	if username != nil {
		nextUsername = strings.TrimSpace(*username)
	}
	nextName := cur.DisplayName
	if displayName != nil {
		nextName = strings.TrimSpace(*displayName)
	}
	nextDisabled := cur.Disabled
	if disabled != nil {
		nextDisabled = *disabled
	}
	disInt := 0
	if nextDisabled {
		disInt = 1
	}
	now := time.Now().UTC()
	if _, err := tx.ExecContext(ctx, `UPDATE users SET username = ?, display_name = ?, disabled = ?, updated_at = ?, experience_policy = ? WHERE id = ?`,
		nextUsername, nextName, disInt, ts(now), policy, id); err != nil {
		if strings.Contains(strings.ToLower(err.Error()), "unique") {
			return PolicyChange{}, ErrDuplicateUsername
		}
		return PolicyChange{}, err
	}
	if policy == LocalOnly && change.Previous != LocalOnly {
		for _, query := range []string{
			`UPDATE sessions SET experience_mode = 'local_player' WHERE user_id = ? AND experience_mode <> 'local_player'`,
			`UPDATE client_devices SET experience_mode = 'local_player' WHERE user_id = ? AND revoked_at = '' AND experience_mode <> 'local_player'`,
		} {
			result, err := tx.ExecContext(ctx, query, id)
			if err != nil {
				return PolicyChange{}, err
			}
			count, err := result.RowsAffected()
			if err != nil {
				return PolicyChange{}, err
			}
			change.Affected += count
		}
	}
	if nextDisabled {
		if _, err := tx.ExecContext(ctx, `DELETE FROM sessions WHERE user_id = ?`, id); err != nil {
			return PolicyChange{}, err
		}
		if _, err := tx.ExecContext(ctx, `UPDATE client_devices SET revoked_at = ? WHERE user_id = ? AND revoked_at = ''`,
			now.Format(time.RFC3339), id); err != nil {
			return PolicyChange{}, err
		}
	}
	if err := tx.Commit(); err != nil {
		return PolicyChange{}, err
	}
	cur.Username, cur.DisplayName, cur.Disabled = nextUsername, nextName, nextDisabled
	cur.UpdatedAt, cur.ExperiencePolicy = ts(now), policy
	change.User = cur
	return change, nil
}

// SetUserPassword 更新指定用户的密码哈希；若为管理员同时写回旧 admin 表便于回滚。
func (s *Store) SetUserPassword(ctx context.Context, id int64, cred AdminCredential) error {
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return err
	}
	defer tx.Rollback()

	now := ts(time.Now())
	res, err := tx.ExecContext(ctx, `
		UPDATE users SET password_hash = ?, salt = ?, iterations = ?, updated_at = ? WHERE id = ?`,
		cred.Hash, cred.Salt, cred.Iterations, now, id)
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
	if id == 1 {
		if _, err := tx.ExecContext(ctx, `
			INSERT INTO admin(id, password_hash, salt, iterations, created_at, updated_at) VALUES (1, ?, ?, ?, ?, ?)
			ON CONFLICT(id) DO UPDATE SET password_hash = excluded.password_hash, salt = excluded.salt, iterations = excluded.iterations, updated_at = excluded.updated_at`,
			cred.Hash, cred.Salt, cred.Iterations, now, now); err != nil {
			return err
		}
	}
	return tx.Commit()
}

// DeleteUser 删除成员账号并级联清除其会话、设备、歌单管理权和闹钟授权；不可删除管理员。
func (s *Store) DeleteUser(ctx context.Context, id int64) error {
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return err
	}
	defer tx.Rollback()

	var role string
	err = tx.QueryRowContext(ctx, `SELECT role FROM users WHERE id = ?`, id).Scan(&role)
	if errors.Is(err, sql.ErrNoRows) {
		return ErrNotFound
	}
	if err != nil {
		return err
	}
	if role == RoleAdmin {
		return ErrAdminProtected
	}
	if _, err := tx.ExecContext(ctx, `DELETE FROM sessions WHERE user_id = ?`, id); err != nil {
		return err
	}
	if _, err := tx.ExecContext(ctx, `DELETE FROM client_devices WHERE user_id = ?`, id); err != nil {
		return err
	}
	if _, err := tx.ExecContext(ctx, `DELETE FROM list_managers WHERE user_id = ?`, id); err != nil {
		return err
	}
	if _, err := tx.ExecContext(ctx, `DELETE FROM alarm_grants WHERE user_id = ?`, id); err != nil {
		return err
	}
	if _, err := tx.ExecContext(ctx, `DELETE FROM users WHERE id = ?`, id); err != nil {
		return err
	}
	return tx.Commit()
}

// --- 会话按人管理 ---

// SessionUser 查询有效且所属账号未停用的会话用户，同时返回会话设备名。
func (s *Store) SessionUser(ctx context.Context, token string, now time.Time) (User, string, error) {
	var u User
	var disabled int
	var exp, sessName string
	err := s.rd.QueryRowContext(ctx, `
		SELECT u.id, u.username, u.display_name, u.role, u.password_hash, u.salt, u.iterations, u.disabled, u.created_at, u.updated_at,
		       s.expires_at, s.name, u.experience_policy, s.experience_mode
		FROM sessions s
		JOIN users u ON u.id = s.user_id
		WHERE s.token_hash = ?`, hashToken(token)).Scan(
		&u.ID, &u.Username, &u.DisplayName, &u.Role,
		&u.PasswordHash, &u.Salt, &u.Iterations,
		&disabled, &u.CreatedAt, &u.UpdatedAt,
		&exp, &sessName, &u.ExperiencePolicy, &u.ExperienceMode,
	)
	if errors.Is(err, sql.ErrNoRows) {
		return User{}, "", ErrNotFound
	}
	if err != nil {
		return User{}, "", err
	}
	u.Disabled = disabled != 0
	if u.Disabled {
		return User{}, "", ErrNotFound
	}
	t, err := time.Parse(time.RFC3339Nano, exp)
	if err != nil || !now.Before(t) {
		return User{}, "", ErrNotFound
	}
	return u, sessName, nil
}

// ListUserSessions 列出指定用户当前未过期的网页会话。
func (s *Store) ListUserSessions(ctx context.Context, userID int64, now time.Time) ([]UserSession, error) {
	rows, err := s.rd.QueryContext(ctx, `
		SELECT token_hash, user_id, name, created_at, expires_at
		FROM sessions WHERE user_id = ? AND expires_at >= ?
		ORDER BY created_at DESC`, userID, ts(now))
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := []UserSession{}
	for rows.Next() {
		var h []byte
		var item UserSession
		if err := rows.Scan(&h, &item.UserID, &item.Name, &item.CreatedAt, &item.ExpiresAt); err != nil {
			return nil, err
		}
		item.ID = hex.EncodeToString(h)
		out = append(out, item)
	}
	return out, rows.Err()
}

// DeleteUserSessions 删除指定用户全部网页会话。
func (s *Store) DeleteUserSessions(ctx context.Context, userID int64) error {
	_, err := s.db.ExecContext(ctx, `DELETE FROM sessions WHERE user_id = ?`, userID)
	return err
}

// DeleteUserSessionsExcept 删除指定用户除 keepToken 以外的全部网页会话。
func (s *Store) DeleteUserSessionsExcept(ctx context.Context, userID int64, keepToken string) error {
	if keepToken == "" {
		return s.DeleteUserSessions(ctx, userID)
	}
	_, err := s.db.ExecContext(ctx, `DELETE FROM sessions WHERE user_id = ? AND token_hash <> ?`, userID, hashToken(keepToken))
	return err
}

// DeleteSessionByHashHex 按十六进制哈希删除指定用户的单个网页会话。
func (s *Store) DeleteSessionByHashHex(ctx context.Context, userID int64, hashHex string) error {
	h, err := hex.DecodeString(strings.TrimSpace(hashHex))
	if err != nil || len(h) == 0 {
		return ErrNotFound
	}
	res, err := s.db.ExecContext(ctx, `DELETE FROM sessions WHERE user_id = ? AND token_hash = ?`, userID, h)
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

// --- 歌单管理者（list_managers） ---

// ListManagers 返回指定歌单的管理者列表（按用户 ID 升序）。
func (s *Store) ListManagers(ctx context.Context, listID string) ([]ListManager, error) {
	rows, err := s.rd.QueryContext(ctx, `
		SELECT u.id, u.display_name
		FROM list_managers lm
		JOIN users u ON u.id = lm.user_id
		WHERE lm.list_id = ? AND u.disabled = 0
		ORDER BY u.id ASC`, listID)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := []ListManager{}
	for rows.Next() {
		var m ListManager
		if err := rows.Scan(&m.ID, &m.Name); err != nil {
			return nil, err
		}
		out = append(out, m)
	}
	return out, rows.Err()
}

// AllListManagers 一次性读取全部歌单的管理者映射，避免列表页 N+1 查询。
func (s *Store) AllListManagers(ctx context.Context) (map[string][]ListManager, error) {
	rows, err := s.rd.QueryContext(ctx, `
		SELECT lm.list_id, u.id, u.display_name
		FROM list_managers lm
		JOIN users u ON u.id = lm.user_id
		WHERE u.disabled = 0
		ORDER BY lm.list_id, u.id ASC`)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := map[string][]ListManager{}
	for rows.Next() {
		var lid string
		var m ListManager
		if err := rows.Scan(&lid, &m.ID, &m.Name); err != nil {
			return nil, err
		}
		out[lid] = append(out[lid], m)
	}
	return out, rows.Err()
}

// SetListManagers 替换指定歌单的管理者集合（传空切片即恢复为「所有人可删」）。
func (s *Store) SetListManagers(ctx context.Context, listID string, userIDs []int64) error {
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return err
	}
	defer tx.Rollback()
	if _, err := tx.ExecContext(ctx, `DELETE FROM list_managers WHERE list_id = ?`, listID); err != nil {
		return err
	}
	seen := map[int64]bool{}
	for _, uid := range userIDs {
		if uid <= 0 || seen[uid] {
			continue
		}
		seen[uid] = true
		if _, err := tx.ExecContext(ctx, `INSERT OR IGNORE INTO list_managers(list_id, user_id) VALUES (?, ?)`, listID, uid); err != nil {
			return err
		}
	}
	return tx.Commit()
}

// AddListManager 将单个用户添加为指定歌单的管理者（成员新建歌单时调用）。
func (s *Store) AddListManager(ctx context.Context, listID string, userID int64) error {
	if listID == "" || userID <= 0 {
		return nil
	}
	_, err := s.db.ExecContext(ctx, `INSERT OR IGNORE INTO list_managers(list_id, user_id) VALUES (?, ?)`, listID, userID)
	return err
}

// DeleteListManagers 删除歌单时同步清除其管理者记录。
func (s *Store) DeleteListManagers(ctx context.Context, listID string) error {
	_, err := s.db.ExecContext(ctx, `DELETE FROM list_managers WHERE list_id = ?`, listID)
	return err
}

// MoveListManagers 歌单切换存放位置或复制后，将管理者映射从 oldID 搬迁到 newID。
func (s *Store) MoveListManagers(ctx context.Context, oldID, newID string) error {
	if oldID == "" || newID == "" || oldID == newID {
		return nil
	}
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return err
	}
	defer tx.Rollback()
	if _, err := tx.ExecContext(ctx, `
		INSERT OR IGNORE INTO list_managers(list_id, user_id)
		SELECT ?, user_id FROM list_managers WHERE list_id = ?`, newID, oldID); err != nil {
		return err
	}
	if _, err := tx.ExecContext(ctx, `DELETE FROM list_managers WHERE list_id = ?`, oldID); err != nil {
		return err
	}
	return tx.Commit()
}

// UserManagedListIDs 返回每个用户管理的歌单 ID 列表。
func (s *Store) UserManagedListIDs(ctx context.Context) (map[int64][]string, error) {
	rows, err := s.rd.QueryContext(ctx, `SELECT user_id, list_id FROM list_managers ORDER BY user_id, list_id`)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := map[int64][]string{}
	for rows.Next() {
		var uid int64
		var lid string
		if err := rows.Scan(&uid, &lid); err != nil {
			return nil, err
		}
		out[uid] = append(out[uid], lid)
	}
	return out, rows.Err()
}

// --- 闹钟音箱授权（alarm_grants） ---

// AlarmGrantDevices 返回指定成员被授权管理闹钟的音箱 ID 列表。
func (s *Store) AlarmGrantDevices(ctx context.Context, userID int64) ([]string, error) {
	rows, err := s.rd.QueryContext(ctx, `SELECT device_id FROM alarm_grants WHERE user_id = ? ORDER BY device_id`, userID)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := []string{}
	for rows.Next() {
		var did string
		if err := rows.Scan(&did); err != nil {
			return nil, err
		}
		out = append(out, did)
	}
	return out, rows.Err()
}

// HasAlarmGrant 判断指定成员是否拥有某台音箱的闹钟管理权。
func (s *Store) HasAlarmGrant(ctx context.Context, userID int64, deviceID string) (bool, error) {
	var n int
	err := s.rd.QueryRowContext(ctx, `SELECT COUNT(1) FROM alarm_grants WHERE user_id = ? AND device_id = ?`, userID, deviceID).Scan(&n)
	return n > 0, err
}

// SetAlarmGrants 替换指定成员的闹钟音箱授权集合。
func (s *Store) SetAlarmGrants(ctx context.Context, userID int64, deviceIDs []string) error {
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return err
	}
	defer tx.Rollback()
	if _, err := tx.ExecContext(ctx, `DELETE FROM alarm_grants WHERE user_id = ?`, userID); err != nil {
		return err
	}
	seen := map[string]bool{}
	for _, did := range deviceIDs {
		did = strings.TrimSpace(did)
		if did == "" || seen[did] {
			continue
		}
		seen[did] = true
		if _, err := tx.ExecContext(ctx, `INSERT OR IGNORE INTO alarm_grants(user_id, device_id) VALUES (?, ?)`, userID, did); err != nil {
			return err
		}
	}
	return tx.Commit()
}

// DeleteDeviceAlarmGrants 在音箱被删除或移出账号时清理其全部闹钟授权。
func (s *Store) DeleteDeviceAlarmGrants(ctx context.Context, deviceID string) error {
	_, err := s.db.ExecContext(ctx, `DELETE FROM alarm_grants WHERE device_id = ?`, deviceID)
	return err
}

// UserAlarmGrantMap 返回全部用户的闹钟音箱授权映射。
func (s *Store) UserAlarmGrantMap(ctx context.Context) (map[int64][]string, error) {
	rows, err := s.rd.QueryContext(ctx, `SELECT user_id, device_id FROM alarm_grants ORDER BY user_id, device_id`)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := map[int64][]string{}
	for rows.Next() {
		var uid int64
		var did string
		if err := rows.Scan(&uid, &did); err != nil {
			return nil, err
		}
		out[uid] = append(out[uid], did)
	}
	return out, rows.Err()
}
