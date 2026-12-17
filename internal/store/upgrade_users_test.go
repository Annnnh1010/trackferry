package store

import (
	"context"
	"crypto/sha256"
	"database/sql"
	"path/filepath"
	"testing"
	"time"
)

// 从多用户之前（第 21 号迁移）的旧库升级：管理员凭据、旧网页会话、旧原生端设备都要归到 id=1 的管理员，
// 歌单没有管理者，闹钟授权为空。
func TestUpgradeFromSingleAdminKeepsEverythingOnAdmin(t *testing.T) {
	ctx := context.Background()
	path := filepath.Join(t.TempDir(), "old.db")

	raw, err := sql.Open("sqlite", "file:"+path+"?_pragma=foreign_keys(ON)")
	if err != nil {
		t.Fatal(err)
	}
	raw.SetMaxOpenConns(1)
	old := &Store{db: raw}
	if _, err := raw.ExecContext(ctx, `CREATE TABLE schema_migrations (version INTEGER PRIMARY KEY, name TEXT NOT NULL, applied_at TEXT NOT NULL)`); err != nil {
		t.Fatal(err)
	}
	migs, err := loadMigrations()
	if err != nil {
		t.Fatal(err)
	}
	for _, m := range migs {
		if m.version >= 22 {
			break
		}
		if err := old.apply(ctx, m); err != nil {
			t.Fatalf("apply %s: %v", m.name, err)
		}
	}
	now := time.Now().UTC().Format(time.RFC3339Nano)
	exp := time.Now().Add(time.Hour).UTC().Format(time.RFC3339Nano)
	hash, salt := []byte("fake-hash-0123456789"), []byte("fake-salt")
	if _, err := raw.ExecContext(ctx, `INSERT INTO admin(id, password_hash, salt, iterations, created_at, updated_at) VALUES (1, ?, ?, 600000, ?, ?)`, hash, salt, now, now); err != nil {
		t.Fatal(err)
	}
	if _, err := raw.ExecContext(ctx, `INSERT INTO sessions(token_hash, created_at, expires_at, name) VALUES (?, ?, ?, '客厅 iPad')`, hashToken("old-web-session"), now, exp); err != nil {
		t.Fatal(err)
	}
	devSum := sha256.Sum256([]byte("old-device-token"))
	if _, err := raw.ExecContext(ctx, `INSERT INTO client_devices(id, name, platform, token_hash, paired_at) VALUES ('dev-old', '旧手机', 'android', ?, ?)`, devSum[:], now); err != nil {
		t.Fatal(err)
	}
	raw.Close()

	s, err := Open(ctx, path)
	if err != nil {
		t.Fatalf("upgrade: %v", err)
	}
	defer s.Close()

	admin, err := s.UserByID(ctx, 1)
	if err != nil {
		t.Fatalf("admin user after upgrade: %v", err)
	}
	if admin.Role != RoleAdmin || admin.Username != "admin" || string(admin.PasswordHash) != string(hash) || string(admin.Salt) != string(salt) || admin.Iterations != 600000 {
		t.Fatalf("admin not carried over intact: %+v", admin)
	}
	cred, err := s.AdminCredential(ctx)
	if err != nil || string(cred.Hash) != string(hash) {
		t.Fatalf("admin credential after upgrade = %+v, %v", cred, err)
	}
	u, name, err := s.SessionUser(ctx, "old-web-session", time.Now())
	if err != nil || u.ID != 1 || name != "客厅 iPad" || u.ExperiencePolicy != Switchable || u.ExperienceMode != HomeControl {
		t.Fatalf("old web session should belong to admin: user=%+v name=%q err=%v", u, name, err)
	}
	dev, err := s.ClientDeviceByToken(ctx, devSum[:])
	if err != nil || dev.UserID != 1 {
		t.Fatalf("old native device should belong to admin: %+v, %v", dev, err)
	}
	managers, err := s.AllListManagers(ctx)
	if err != nil || len(managers) != 0 {
		t.Fatalf("lists must have no managers after upgrade: %v, %v", managers, err)
	}
	grants, err := s.AlarmGrantDevices(ctx, 1)
	if err != nil || len(grants) != 0 {
		t.Fatalf("alarm grants must be empty after upgrade: %v, %v", grants, err)
	}
}
