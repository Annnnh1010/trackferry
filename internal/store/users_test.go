package store

import (
	"context"
	"crypto/sha256"
	"path/filepath"
	"testing"
	"time"
)

func TestUsersLifecycleGrantsAndListManagers(t *testing.T) {
	ctx := context.Background()
	s, err := Open(ctx, filepath.Join(t.TempDir(), "users.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer s.Close()

	// 初始化管理员
	if err := s.SetAdminCredential(ctx, AdminCredential{Hash: []byte("adminhash"), Salt: []byte("salt"), Iterations: 10}, false); err != nil {
		t.Fatal(err)
	}
	has, err := s.HasMembers(ctx)
	if err != nil || has {
		t.Fatalf("HasMembers before add = %v, %v", has, err)
	}

	// 创建成员（不区分大小写重名检查）
	mom, err := s.CreateMember(ctx, "Mom", "妈妈", AdminCredential{Hash: []byte("mh"), Salt: []byte("ms"), Iterations: 10})
	if err != nil || mom.ID <= 1 || mom.Role != RoleMember {
		t.Fatalf("CreateMember = %+v, %v", mom, err)
	}
	if _, err := s.CreateMember(ctx, "mom", "重复", AdminCredential{Hash: []byte("x"), Salt: []byte("x"), Iterations: 10}); err != ErrDuplicateUsername {
		t.Fatalf("duplicate username err = %v, want ErrDuplicateUsername", err)
	}
	has, err = s.HasMembers(ctx)
	if err != nil || !has {
		t.Fatalf("HasMembers after add = %v, %v", has, err)
	}

	// 会话与原生设备挂到成员
	now := time.Now().UTC()
	if err := s.CreateSessionForUser(ctx, mom.ID, "sess-mom-1", now.Add(time.Hour), "妈妈手机"); err != nil {
		t.Fatal(err)
	}
	tokSum := sha256.Sum256([]byte("dev-mom-tok"))
	if err := s.CreateClientDevice(ctx, ClientDevice{
		ID: "dev-mom-1", UserID: mom.ID, Name: "妈妈平板", Platform: PlatformPhone, PairedAt: now.Format(time.RFC3339),
	}, tokSum[:]); err != nil {
		t.Fatal(err)
	}
	gotU, sessName, err := s.SessionUser(ctx, "sess-mom-1", now)
	if err != nil || gotU.ID != mom.ID || sessName != "妈妈手机" {
		t.Fatalf("SessionUser = %+v, %q, %v", gotU, sessName, err)
	}

	// 停用成员立即作废会话和设备令牌
	dis := true
	if _, err := s.UpdateUser(ctx, mom.ID, nil, nil, &dis); err != nil {
		t.Fatal(err)
	}
	if _, _, err := s.SessionUser(ctx, "sess-mom-1", now); err != ErrNotFound {
		t.Fatalf("disabled user session should fail: %v", err)
	}
	if _, err := s.ClientDeviceByToken(ctx, tokSum[:]); err != ErrNotFound {
		t.Fatalf("disabled user device token should be revoked: %v", err)
	}

	// 不可停用或删除管理员
	if _, err := s.UpdateUser(ctx, 1, nil, nil, &dis); err != ErrAdminProtected {
		t.Fatalf("disable admin err = %v, want ErrAdminProtected", err)
	}
	if err := s.DeleteUser(ctx, 1); err != ErrAdminProtected {
		t.Fatalf("delete admin err = %v, want ErrAdminProtected", err)
	}

	// 歌单管理者与搬迁
	dis = false
	if _, err := s.UpdateUser(ctx, mom.ID, nil, nil, &dis); err != nil {
		t.Fatal(err)
	}
	if err := s.SetListManagers(ctx, "10", []int64{mom.ID}); err != nil {
		t.Fatal(err)
	}
	ms, err := s.ListManagers(ctx, "10")
	if err != nil || len(ms) != 1 || ms[0].ID != mom.ID || ms[0].Name != "妈妈" {
		t.Fatalf("ListManagers = %+v, %v", ms, err)
	}
	if err := s.MoveListManagers(ctx, "10", "feiniu~g1"); err != nil {
		t.Fatal(err)
	}
	msOld, _ := s.ListManagers(ctx, "10")
	msNew, _ := s.ListManagers(ctx, "feiniu~g1")
	if len(msOld) != 0 || len(msNew) != 1 || msNew[0].ID != mom.ID {
		t.Fatalf("MoveListManagers old=%+v new=%+v", msOld, msNew)
	}

	// 闹钟授权与清理
	if err := s.SetAlarmGrants(ctx, mom.ID, []string{"spk-bedroom", "spk-study"}); err != nil {
		t.Fatal(err)
	}
	ok, err := s.HasAlarmGrant(ctx, mom.ID, "spk-bedroom")
	if err != nil || !ok {
		t.Fatalf("HasAlarmGrant = %v, %v", ok, err)
	}
	if err := s.DeleteDeviceAlarmGrants(ctx, "spk-bedroom"); err != nil {
		t.Fatal(err)
	}
	ok, _ = s.HasAlarmGrant(ctx, mom.ID, "spk-bedroom")
	if ok {
		t.Fatal("grant should be removed after device deletion")
	}

	// 删除成员连同授权一起清除
	if err := s.DeleteUser(ctx, mom.ID); err != nil {
		t.Fatal(err)
	}
	if _, err := s.UserByID(ctx, mom.ID); err != ErrNotFound {
		t.Fatalf("deleted user lookup = %v, want ErrNotFound", err)
	}
	msAfterDel, _ := s.ListManagers(ctx, "feiniu~g1")
	if len(msAfterDel) != 0 {
		t.Fatalf("list managers after delete user = %+v", msAfterDel)
	}
}
