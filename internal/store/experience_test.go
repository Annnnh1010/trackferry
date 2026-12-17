package store

import (
	"errors"
	"path/filepath"
	"sync"
	"testing"
	"time"
)

func TestExperiencePolicyAndDevices(t *testing.T) {
	ctx := t.Context()
	db, err := Open(ctx, filepath.Join(t.TempDir(), "modes.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer db.Close()
	cred := AdminCredential{Hash: []byte("fixture"), Salt: []byte("sample"), Iterations: 10}
	if err := db.SetAdminCredential(ctx, cred, false); err != nil {
		t.Fatal(err)
	}
	member, err := db.CreateMember(ctx, "listener", "听众", cred)
	if err != nil || member.ExperiencePolicy != Switchable {
		t.Fatal(err, member.ExperiencePolicy)
	}
	now := time.Now()
	uid := member.ID
	if err := db.CreateSessionForUser(ctx, uid, "browser", now.Add(time.Hour), "网页"); err != nil {
		t.Fatal(err)
	}
	phone := ClientDevice{UserID: uid, ID: "phone", Platform: PlatformPhone}
	if err := db.CreateClientDevice(ctx, phone, hashToken("phone")); err != nil {
		t.Fatal(err)
	}
	check := func(webMode, phoneMode, policy string) {
		t.Helper()
		web, _, err := db.SessionUser(ctx, "browser", time.Now())
		if err != nil || web.ExperiencePolicy != policy || web.ExperienceMode != webMode {
			t.Fatalf("browser %s/%s %v", web.ExperiencePolicy, web.ExperienceMode, err)
		}
		device, account, err := db.ClientUserByToken(ctx, hashToken("phone"))
		if err != nil || device.ID != phone.ID || account.ExperiencePolicy != policy || account.ExperienceMode != phoneMode {
			t.Fatalf("phone %s/%s %v", account.ExperiencePolicy, account.ExperienceMode, err)
		}
	}
	check(HomeControl, HomeControl, Switchable)
	if _, err := db.SetSessionExperienceMode(ctx, uid, "browser", LocalPlayer); err != nil {
		t.Fatal(err)
	}
	check(LocalPlayer, HomeControl, Switchable)
	if _, err := db.SetClientDeviceExperienceMode(ctx, uid, phone.ID, hashToken("other"), LocalPlayer); !errors.Is(err, ErrNotFound) {
		t.Fatal(err)
	}
	if _, err := db.SetSessionExperienceMode(ctx, 1, "browser", HomeControl); !errors.Is(err, ErrNotFound) {
		t.Fatal(err)
	}
	if _, err := db.SetUserExperiencePolicy(ctx, 1, LocalOnly); !errors.Is(err, ErrAdminProtected) {
		t.Fatal(err)
	}
	for range 5 {
		var group sync.WaitGroup
		group.Go(func() {
			if _, err := db.SetClientDeviceExperienceMode(ctx, uid, phone.ID, hashToken("phone"), HomeControl); err != nil && !errors.Is(err, ErrLocalOnly) {
				t.Error(err)
			}
		})
		group.Go(func() {
			if _, err := db.SetUserExperiencePolicy(ctx, uid, LocalOnly); err != nil {
				t.Error(err)
			}
		})
		group.Wait()
		check(LocalPlayer, LocalPlayer, LocalOnly)
		if _, err := db.SetSessionExperienceMode(ctx, uid, "browser", HomeControl); !errors.Is(err, ErrLocalOnly) {
			t.Fatal(err)
		}
		if _, err := db.SetUserExperiencePolicy(ctx, uid, Switchable); err != nil {
			t.Fatal(err)
		}
		check(LocalPlayer, LocalPlayer, Switchable)
	}
	if err := db.CreateSessionForUser(ctx, uid, "expired", now.Add(-time.Minute), "旧网页"); err != nil {
		t.Fatal(err)
	}
	if _, err := db.SetSessionExperienceMode(ctx, uid, "expired", LocalPlayer); !errors.Is(err, ErrNotFound) {
		t.Fatal(err)
	}
	if err := db.RevokeClientDevice(ctx, phone.ID, now); err != nil {
		t.Fatal(err)
	}
	if _, err := db.SetClientDeviceExperienceMode(ctx, uid, phone.ID, hashToken("phone"), HomeControl); !errors.Is(err, ErrNotFound) {
		t.Fatal(err)
	}
}
