package store

import (
	"context"
	"crypto/sha256"
	"path/filepath"
	"testing"
	"time"
)

func TestServerIDPersistsAcrossReopen(t *testing.T) {
	ctx := context.Background()
	path := filepath.Join(t.TempDir(), "t.db")
	s, err := Open(ctx, path)
	if err != nil {
		t.Fatal(err)
	}
	id1, err := s.ServerID(ctx)
	if err != nil || len(id1) != 36 {
		t.Fatalf("ServerID = %q, %v", id1, err)
	}
	id2, err := s.ServerID(ctx)
	if err != nil || id2 != id1 {
		t.Fatalf("ServerID second call = %q, want %q, err=%v", id2, id1, err)
	}
	if err := s.Close(); err != nil {
		t.Fatal(err)
	}
	s, err = Open(ctx, path)
	if err != nil {
		t.Fatal(err)
	}
	defer s.Close()
	id3, err := s.ServerID(ctx)
	if err != nil || id3 != id1 {
		t.Fatalf("ServerID after reopen = %q, want %q, err=%v", id3, id1, err)
	}
}

func TestClientDevicesLifecycle(t *testing.T) {
	ctx := context.Background()
	s, err := Open(ctx, filepath.Join(t.TempDir(), "t.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer s.Close()
	if err := s.SetAdminCredential(ctx, AdminCredential{Hash: []byte("h"), Salt: []byte("s"), Iterations: 1}, false); err != nil {
		t.Fatal(err)
	}

	now := time.Now().UTC().Truncate(time.Second)
	sum := sha256.Sum256([]byte("secret-token-1"))
	dev := ClientDevice{
		ID:         "dev-1",
		Name:       "我的手机",
		Platform:   PlatformPhone,
		OSVersion:  "Android 15",
		AppVersion: "1.0.0",
		PairedAt:   now.Format(time.RFC3339),
		LastSeenAt: now.Format(time.RFC3339),
		LastLink:   LinkLAN,
	}
	if err := s.CreateClientDevice(ctx, dev, sum[:]); err != nil {
		t.Fatal(err)
	}
	got, err := s.ClientDeviceByToken(ctx, sum[:])
	if err != nil || got.ID != "dev-1" || got.Platform != PlatformPhone || got.LastLink != LinkLAN {
		t.Fatalf("ClientDeviceByToken = %+v, %v", got, err)
	}
	if err := s.TouchClientDevice(ctx, "dev-1", LinkWAN, now.Add(time.Minute)); err != nil {
		t.Fatal(err)
	}
	renamed, err := s.RenameClientDevice(ctx, "dev-1", "主力机")
	if err != nil || renamed.Name != "主力机" || renamed.LastLink != LinkWAN {
		t.Fatalf("RenameClientDevice = %+v, %v", renamed, err)
	}
	list, err := s.ClientDevices(ctx)
	if err != nil || len(list) != 1 || list[0].Name != "主力机" {
		t.Fatalf("ClientDevices = %+v, %v", list, err)
	}
	if err := s.RevokeClientDevice(ctx, "dev-1", now.Add(2*time.Minute)); err != nil {
		t.Fatal(err)
	}
	if _, err := s.ClientDeviceByToken(ctx, sum[:]); err != ErrNotFound {
		t.Fatalf("revoked device must not authenticate: %v", err)
	}
	list, err = s.ClientDevices(ctx)
	if err != nil || len(list) != 0 {
		t.Fatalf("revoked device must not be listed: %+v, %v", list, err)
	}
}

func TestClientPairingsCodeAndQR(t *testing.T) {
	ctx := context.Background()
	s, err := Open(ctx, filepath.Join(t.TempDir(), "t.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer s.Close()
	if err := s.SetAdminCredential(ctx, AdminCredential{Hash: []byte("h"), Salt: []byte("s"), Iterations: 1}, false); err != nil {
		t.Fatal(err)
	}

	now := time.Now().UTC()
	p := ClientPairing{
		ID:         "pair-1",
		Kind:       PairingKindCode,
		Code:       "123456",
		DeviceName: "MacBook",
		Platform:   PlatformDesktop,
		OSVersion:  "macOS 15",
		AppVersion: "1.0.0",
		Status:     PairingPending,
		CreatedAt:  now.Format(time.RFC3339),
		ExpiresAt:  now.Add(5 * time.Minute).Format(time.RFC3339),
	}
	if err := s.CreatePairing(ctx, p); err != nil {
		t.Fatal(err)
	}
	pending, err := s.PendingPairings(ctx, now)
	if err != nil || len(pending) != 1 || pending[0].Code != "123456" {
		t.Fatalf("PendingPairings = %+v, %v", pending, err)
	}
	tokHash := sha256.Sum256([]byte("issued-device-token"))
	dev := ClientDevice{
		ID:       "dev-mac",
		Name:     "MacBook",
		Platform: PlatformDesktop,
		PairedAt: now.Format(time.RFC3339),
		LastLink: LinkLAN,
	}
	if err := s.ApprovePairing(ctx, "pair-1", dev, tokHash[:], "issued-device-token", now); err != nil {
		t.Fatal(err)
	}
	tok, devID, err := s.ConsumePairingToken(ctx, "pair-1")
	if err != nil || tok != "issued-device-token" || devID != "dev-mac" {
		t.Fatalf("ConsumePairingToken = %q, %q, %v", tok, devID, err)
	}
	// 第二次消费必须失败（一次性领取）
	if _, _, err := s.ConsumePairingToken(ctx, "pair-1"); err != ErrNotFound {
		t.Fatalf("second consume = %v, want ErrNotFound", err)
	}

	// 二维码一次性配对
	qrHash := sha256.Sum256([]byte("qr-secret"))
	qp := ClientPairing{
		ID:        "qr-1",
		Kind:      PairingKindQR,
		TokenHash: qrHash[:],
		Status:    PairingPending,
		CreatedAt: now.Format(time.RFC3339),
		ExpiresAt: now.Add(5 * time.Minute).Format(time.RFC3339),
	}
	if err := s.CreatePairing(ctx, qp); err != nil {
		t.Fatal(err)
	}
	dev2Hash := sha256.Sum256([]byte("qr-device-token"))
	dev2 := ClientDevice{ID: "dev-phone", Name: "Pixel", Platform: PlatformPhone, PairedAt: now.Format(time.RFC3339)}
	if err := s.ConsumeQRPairing(ctx, qrHash[:], dev2, dev2Hash[:], now); err != nil {
		t.Fatal(err)
	}
	// 重复扫码必须被拒
	if err := s.ConsumeQRPairing(ctx, qrHash[:], dev2, dev2Hash[:], now); err != ErrNotFound {
		t.Fatalf("reuse QR = %v, want ErrNotFound", err)
	}
}

func TestLibraryVersionAndChanges(t *testing.T) {
	ctx := context.Background()
	s, err := Open(ctx, filepath.Join(t.TempDir(), "t.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer s.Close()

	if err := s.SaveTracks(ctx, 1, []TrackRow{
		{Path: "a.flac", Title: "晴天", Artist: "歌手甲"},
		{Path: "b.mp3", Title: "稻香", Artist: "歌手乙"},
	}, nil); err != nil {
		t.Fatal(err)
	}
	v1, err := s.LibraryVersion(ctx)
	if err != nil || v1 != 2 {
		t.Fatalf("LibraryVersion = %d, %v; want 2", v1, err)
	}
	if err := s.SetFavorite(ctx, 1, true); err != nil {
		t.Fatal(err)
	}
	if err := s.DropTracks(ctx, []int64{2}); err != nil {
		t.Fatal(err)
	}
	v2, err := s.LibraryVersion(ctx)
	if err != nil || v2 != 4 {
		t.Fatalf("LibraryVersion after fav+drop = %d, %v; want 4", v2, err)
	}
	changes, err := s.LibraryChangesSince(ctx, v1, 10)
	if err != nil || len(changes) != 2 {
		t.Fatalf("changes = %+v, %v", changes, err)
	}
	if changes[0].Action != ChangeUpsert || changes[0].EntityID != "1" || changes[1].Action != ChangeDelete || changes[1].EntityID != "2" {
		t.Fatalf("unexpected changes: %+v", changes)
	}
	if err := s.PruneLibraryChanges(ctx, 2); err != nil {
		t.Fatal(err)
	}
	minV, err := s.MinLibraryVersion(ctx)
	if err != nil || minV != 2 {
		t.Fatalf("MinLibraryVersion = %d, %v; want 2", minV, err)
	}
}
