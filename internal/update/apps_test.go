package update

import (
	"context"
	"crypto/ed25519"
	"crypto/sha256"
	"encoding/base64"
	"encoding/hex"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"sync"
	"sync/atomic"
	"testing"
	"time"
)

func TestNativeAppPreparationSharesProgressAndRepairsTampering(t *testing.T) {
	const packageBytes = "native-app-package-fixture"
	target := AppTarget{Platform: "windows", Arch: "x64"}
	pub, signing, err := ed25519.GenerateKey(nil)
	if err != nil {
		t.Fatal(err)
	}
	oldKey, oldSite := publicKey, githubSite
	publicKey = base64.StdEncoding.EncodeToString(pub)
	var downloads atomic.Int32
	allowed := make(chan struct{})
	release := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		const path = "/owner/repo/releases/download/v1.2.3/trackferry-windows-1.2.3-x64-setup.exe"
		switch r.URL.Path {
		case path:
			downloads.Add(1)
			<-allowed
			_, _ = io.WriteString(w, packageBytes)
		case path + ".sig":
			hash := sha256.Sum256([]byte(packageBytes))
			proof := ed25519.Sign(signing, Message("1.2.3", "windows/x64", hex.EncodeToString(hash[:])))
			_, _ = io.WriteString(w, base64.StdEncoding.EncodeToString(proof))
		default:
			http.NotFound(w, r)
		}
	}))
	githubSite = release.URL
	t.Cleanup(func() { publicKey, githubSite = oldKey, oldSite; release.Close() })
	checker := New("owner/repo", "1.2.3", true, nil)
	checker.SetClientAppDir(t.TempDir())
	ctx := context.Background()
	var callers sync.WaitGroup
	for range 2 {
		callers.Go(func() {
			state, err := checker.PrepareClientApp(ctx, target)
			if err != nil || state.Phase != "download" {
				t.Errorf("prepare: %+v, %v", state, err)
			}
		})
	}
	callers.Wait()
	close(allowed)
	waitReady := func() {
		deadline := time.Now().Add(3 * time.Second)
		for time.Now().Before(deadline) {
			state, err := checker.ClientApp(target)
			if err != nil {
				t.Fatal(err)
			}
			if state.Phase == "ready" {
				return
			}
			if state.Phase == "failed" {
				t.Fatalf("prepare failed: %+v", state)
			}
			time.Sleep(10 * time.Millisecond)
		}
		t.Fatal("prepare timed out")
	}
	waitReady()
	if downloads.Load() != 1 {
		t.Fatal("concurrent clients downloaded the same package twice")
	}
	file, state, err := checker.OpenClientApp(ctx, target)
	if err != nil {
		t.Fatal(err)
	}
	bytes, err := io.ReadAll(file)
	info, _ := file.Stat()
	path := file.Name()
	_ = file.Close()
	if err != nil || string(bytes) != packageBytes || state.Signature == "" {
		t.Fatalf("verified bytes missing: %v, %+v", err, state)
	}
	bytes[0] ^= 1
	if err := os.WriteFile(path, bytes, 0o600); err != nil {
		t.Fatal(err)
	}
	if err := os.Chtimes(path, info.ModTime(), info.ModTime()); err != nil {
		t.Fatal(err)
	}
	if file, _, err := checker.OpenClientApp(ctx, target); err == nil {
		_ = file.Close()
		t.Fatal("same-size modified package was served")
	}
	waitReady()
	if downloads.Load() != 2 {
		t.Fatal("damaged package did not trigger a clean download")
	}
}
