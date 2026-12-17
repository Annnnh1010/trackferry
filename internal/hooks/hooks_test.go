package hooks

import (
	"context"
	"encoding/json"
	"io"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"sync/atomic"
	"testing"
	"time"
)

func TestSignedAndRetried(t *testing.T) {
	var calls atomic.Int32
	var got []byte
	var sig string
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if calls.Add(1) < 3 {
			w.WriteHeader(http.StatusBadGateway)
			return
		}
		got, _ = io.ReadAll(r.Body)
		sig = r.Header.Get(Header)
	}))
	defer srv.Close()
	s := &Service{File: filepath.Join(t.TempDir(), "hooks.json")}
	h, err := s.Put(Hook{URL: srv.URL, Events: []string{SongPlayed}, On: true})
	if err != nil {
		t.Fatal(err)
	}
	if len(h.Secret) != 64 || h.ID == "" {
		t.Fatalf("hook %+v", h)
	}
	r := s.deliver(context.Background(), job{h, body(SongPlayed, map[string]any{"title": "晴天"}), SongPlayed}, []time.Duration{0, 0, 0})
	if !r.OK || r.Tries != 3 {
		t.Fatalf("result %+v", r)
	}
	if sig != Sign(h.Secret, got) {
		t.Fatalf("signature %q", sig)
	}
	var b struct {
		Event string         `json:"event"`
		Data  map[string]any `json:"data"`
	}
	if json.Unmarshal(got, &b) != nil || b.Event != SongPlayed || b.Data["title"] != "晴天" {
		t.Fatalf("body %s", got)
	}
	if rs := s.Results(); len(rs) != 1 || !rs[0].OK {
		t.Fatalf("results %+v", rs)
	}
}

func TestGivesUpAfterThreeMore(t *testing.T) {
	var calls atomic.Int32
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		calls.Add(1)
		w.WriteHeader(http.StatusInternalServerError)
	}))
	defer srv.Close()
	s := &Service{File: filepath.Join(t.TempDir(), "hooks.json")}
	h, _ := s.Put(Hook{URL: srv.URL, Events: Kinds, On: true})
	r := s.deliver(context.Background(), job{h, []byte(`{}`), Command}, []time.Duration{0, 0, 0})
	if r.OK || calls.Load() != 4 || r.Status != 500 {
		t.Fatalf("result %+v after %d calls", r, calls.Load())
	}
}

func TestKeptAndChecked(t *testing.T) {
	f := filepath.Join(t.TempDir(), "hooks.json")
	s := &Service{File: f}
	if _, err := s.Put(Hook{URL: "ftp://x"}); err == nil {
		t.Fatal("ftp accepted")
	}
	if _, err := s.Put(Hook{URL: "http://a/b", Events: []string{"nope"}}); err == nil {
		t.Fatal("unknown event accepted")
	}
	h, _ := s.Put(Hook{URL: "http://a/b", Events: []string{Command}})
	h2, err := s.Put(Hook{ID: h.ID, URL: "http://a/c", Events: []string{Command}, On: true})
	if err != nil || h2.Secret != h.Secret {
		t.Fatalf("edit lost the secret: %v", err)
	}
	again := &Service{File: f}
	if err := again.Load(); err != nil || len(again.Hooks()) != 1 || again.Hooks()[0].URL != "http://a/c" {
		t.Fatalf("reload %v %+v", err, again.Hooks())
	}
	if err := again.Delete(h.ID); err != nil || len(again.Hooks()) != 0 {
		t.Fatal("delete")
	}
}

// One address that answers slowly does not hold up the others.
func TestSlowAddressHoldsUpOnlyItself(t *testing.T) {
	release := make(chan struct{})
	slow := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { <-release }))
	defer slow.Close()
	defer close(release)
	got := make(chan struct{}, 4)
	fast := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { got <- struct{}{} }))
	defer fast.Close()
	s := &Service{File: filepath.Join(t.TempDir(), "hooks.json")}
	s.Put(Hook{URL: slow.URL, Events: []string{SongPlayed}, On: true})
	s.Put(Hook{URL: fast.URL, Events: []string{SongPlayed}, On: true})
	s.Emit(SongPlayed, nil)
	s.Emit(SongPlayed, nil)
	for range 2 {
		select {
		case <-got:
		case <-time.After(3 * time.Second):
			t.Fatal("the slow address held up the other")
		}
	}
}
