package lists

import (
	"context"
	"errors"
	"strings"
	"testing"

	"trackferry/internal/library"
	"trackferry/internal/store"
)

func TestVoiceRemoveBlockedWhenListHasManager(t *testing.T) {
	ctx := context.Background()
	s := service(t, nil)
	if err := s.St.SetAdminCredential(ctx, store.AdminCredential{Hash: []byte("h"), Salt: []byte("s"), Iterations: 1}, false); err != nil {
		t.Fatal(err)
	}
	mama, err := s.St.CreateMember(ctx, "mama", "妈妈", store.AdminCredential{Hash: []byte("h"), Salt: []byte("s"), Iterations: 1})
	if err != nil {
		t.Fatal(err)
	}

	// 1. 新建两个本地歌单：跑步（有管理者）、随便听（无管理者）
	runList, err := s.CreateLocal(ctx, "跑步")
	if err != nil {
		t.Fatal(err)
	}
	freeList, err := s.CreateLocal(ctx, "随便听")
	if err != nil {
		t.Fatal(err)
	}
	if err := s.St.SetListManagers(ctx, runList.ID, []int64{mama.ID}); err != nil {
		t.Fatal(err)
	}

	matches := s.Lib.Find("晴天", 1)
	if len(matches) == 0 {
		t.Fatal("missing track")
	}
	sg := Song{Track: matches[0].ID}

	// 2. 语音往有管理者的歌单加歌：允许
	if _, _, err := s.PutNamed(ctx, sg, "跑步", true); err != nil {
		t.Fatalf("voice add to managed list should succeed: %v", err)
	}
	if _, _, err := s.PutNamed(ctx, sg, "随便听", true); err != nil {
		t.Fatalf("voice add to unmanaged list should succeed: %v", err)
	}

	// 3. 语音从有管理者的歌单删歌：拒绝并返回专人管理提示，且歌曲仍在歌单中
	_, _, err = s.WriteNamed(ctx, sg, "跑步", false)
	if !errors.Is(err, ErrListLocked) {
		t.Fatalf("voice remove from managed list: got err=%v, want ErrListLocked", err)
	}
	if !strings.Contains(err.Error(), "跑步") || !strings.Contains(err.Error(), "有专人管理") {
		t.Fatalf("unexpected voice locked error message: %q", err.Error())
	}
	_, es, err := s.Playlist(ctx, runList.ID)
	if err != nil || len(es) != 1 {
		t.Fatalf("managed list track should remain intact, len=%d err=%v", len(es), err)
	}

	// 4. 语音从无管理者的歌单删歌：照常删除
	if _, changed, err := s.PutNamed(ctx, sg, "随便听", false); err != nil || !changed {
		t.Fatalf("voice remove from unmanaged list failed: changed=%v err=%v", changed, err)
	}
	_, es, err = s.Playlist(ctx, freeList.ID)
	if err != nil || len(es) != 0 {
		t.Fatalf("unmanaged list should be empty, len=%d err=%v", len(es), err)
	}
}

func TestCopyFromServerMigratesAndDropsListManagers(t *testing.T) {
	ctx := context.Background()
	s := service(t, nil)
	if err := s.St.SetAdminCredential(ctx, store.AdminCredential{Hash: []byte("h"), Salt: []byte("s"), Iterations: 1}, false); err != nil {
		t.Fatal(err)
	}
	mama, err := s.St.CreateMember(ctx, "mama", "妈妈", store.AdminCredential{Hash: []byte("h"), Salt: []byte("s"), Iterations: 1})
	if err != nil {
		t.Fatal(err)
	}

	remote := &writableLibrary{playlistLibrary: playlistLibrary{kind: library.KindFeiniu}}
	s.Lib.Servers = []library.Server{remote}
	if err := s.St.SetSetting(ctx, library.SettingOrder, "feiniu"); err != nil {
		t.Fatal(err)
	}

	// 场景 A：远端歌单 feiniu~commute 设有管理者，本地没有同名歌单 → 复制后管理者搬到新本地 ID
	if err := s.St.SetListManagers(ctx, "feiniu~commute", []int64{mama.ID}); err != nil {
		t.Fatal(err)
	}
	copied, err := s.CopyFromServer(ctx)
	if err != nil {
		t.Fatal(err)
	}
	if copied.ManagersMigrated != 1 {
		t.Fatalf("expected 1 migrated manager set, got %+v", copied)
	}
	newID := copied.IDMap["feiniu~commute"]
	if newID == "" {
		t.Fatalf("missing IDMap for feiniu~commute: %+v", copied)
	}
	ms, err := s.St.ListManagers(ctx, newID)
	if err != nil || len(ms) != 1 || ms[0].ID != mama.ID {
		t.Fatalf("managers not migrated to %s: %+v err=%v", newID, ms, err)
	}

	// 场景 B：再次给 feiniu~commute 设管理者，此时本地已有同名歌单「通勤」→ 合并丢弃管理者并报告
	if err := s.St.SetListManagers(ctx, "feiniu~commute", []int64{mama.ID}); err != nil {
		t.Fatal(err)
	}
	copied2, err := s.CopyFromServer(ctx)
	if err != nil {
		t.Fatal(err)
	}
	if len(copied2.ManagersDropped) != 1 || copied2.ManagersDropped[0] != "通勤" {
		t.Fatalf("expected ManagersDropped=[通勤], got %+v", copied2)
	}
	if oldMs, _ := s.St.ListManagers(ctx, "feiniu~commute"); len(oldMs) != 0 {
		t.Fatalf("old remote managers should be cleaned after merge, got %+v", oldMs)
	}
}
