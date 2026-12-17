package api

import (
	"context"
	"net/http"
	"path/filepath"
	"testing"

	"trackferry/internal/library"
)

// Lossless songs of the library go to a TV as MP3 only where they can be converted.
func TestCastMP3NeedsAConverter(t *testing.T) {
	s, tok := newServer(t)
	h := s.Handler()
	if rec := call(h, http.MethodPut, "/api/library/cast", tok, `{"mp3":true}`); rec.Code != http.StatusConflict {
		t.Fatalf("no ffmpeg, no library server: %d %s", rec.Code, rec.Body)
	}
	if s.castMP3(context.Background()) {
		t.Fatal("turned on without a converter")
	}
	if rec := call(h, http.MethodPut, "/api/library/cast", tok, `{"mp3":false}`); rec.Code != http.StatusOK {
		t.Fatalf("off: %d %s", rec.Code, rec.Body)
	}
	if v, _ := s.Store.Setting(context.Background(), CastMP3Setting); v != "" {
		t.Fatalf("stored %q", v)
	}
}

// Navidrome, Jellyfin and Emby convert their own songs like 飞牛 does: one of them linked is enough.
func TestCastMP3OnAnyLibraryServer(t *testing.T) {
	s, tok := newServer(t)
	s.Library = library.New(filepath.Join(t.TempDir(), "music"), s.Store, s.Log)
	nd := &readyServer{kind: library.KindNavidrome}
	s.Library.Servers = []library.Server{nd}
	h := s.Handler()
	if rec := call(h, http.MethodPut, "/api/library/cast", tok, `{"mp3":true}`); rec.Code != http.StatusConflict {
		t.Fatalf("Navidrome not answering: %d %s", rec.Code, rec.Body)
	}
	nd.ready = true
	if rec := call(h, http.MethodPut, "/api/library/cast", tok, `{"mp3":true}`); rec.Code != http.StatusOK {
		t.Fatalf("Navidrome answering: %d %s", rec.Code, rec.Body)
	}
	if !s.castMP3(context.Background()) {
		t.Fatal("not turned on")
	}
	d, err := s.Store.Device(context.Background(), "d1")
	if err != nil {
		t.Fatal(err)
	}
	if !s.deviceView(d).ServerMP3 {
		t.Fatal("speakers not told the server converts")
	}
}

type readyServer struct {
	library.Server
	kind  string
	ready bool
}

func (r *readyServer) Kind() string { return r.kind }
func (r *readyServer) Ready() bool  { return r.ready }
