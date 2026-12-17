package api

import (
	"context"
	"encoding/json"
	"net/http/httptest"
	"os"
	"path/filepath"
	"testing"

	"trackferry/internal/library"
	"trackferry/internal/routing"
	"trackferry/internal/store"
	"trackferry/internal/stream"
)

// The web player's 音质: a lossless song comes as a smaller MP3, and the badge says so; without
// a way to convert it, the original plays rather than nothing.
func TestHereAudioAtALowerRate(t *testing.T) {
	s, tok := newServer(t)
	ctx := context.Background()
	music := t.TempDir()
	os.WriteFile(filepath.Join(music, "a.flac"), []byte("flac"), 0o644)
	if err := s.Store.SaveTracks(ctx, 1, []store.TrackRow{{Path: "a.flac", Title: "歌", Artist: "人", Format: "flac", SampleRate: 44100, Bits: 16}}, nil); err != nil {
		t.Fatal(err)
	}
	s.Library = library.New(music, s.Store, s.Log)
	if err := s.Library.Load(ctx); err != nil {
		t.Fatal(err)
	}
	s.Router = &routing.Router{Library: s.Library}
	s.Stream = stream.New("http://nas", music)
	h := s.Handler()

	if rec := call(h, "GET", "/api/here/audio?track=1&kbps=128", tok, ""); rec.Code != 200 || rec.Body.String() != "flac" {
		t.Fatalf("no converter: %d %q", rec.Code, rec.Body)
	}

	ff := filepath.Join(t.TempDir(), "ffmpeg")
	os.WriteFile(ff, []byte("#!/bin/sh\nfor a in \"$@\"; do out=\"$a\"; done\nprintf 'MP3' > \"$out\"\n"), 0o755)
	s.Stream.MP3 = stream.NewMP3(ff, t.TempDir(), 1<<20)
	tech := func() map[string]any {
		var v map[string]any
		rec := httptest.NewRecorder()
		s.tech(rec, httptest.NewRequest("GET", "/api/tech?track=1&kbps=128", nil)) // routed only with 飞牛 set up
		json.Unmarshal(rec.Body.Bytes(), &v)
		return v
	}
	if v := tech(); v["from"] != nil {
		t.Errorf("a copy not made yet: %v", v)
	}
	rec := call(h, "GET", "/api/here/audio?track=1&kbps=128", tok, "")
	if rec.Code != 200 || rec.Body.String() != "MP3" || rec.Header().Get("Content-Type") != "audio/mpeg" {
		t.Fatalf("converted: %d %q %s", rec.Code, rec.Body, rec.Header().Get("Content-Type"))
	}
	if v := tech(); v["from"] != "FLAC 16bit 44.1kHz" || v["kbps"] != float64(128) {
		t.Errorf("the badge: %v", v)
	}
	if rec := call(h, "GET", "/api/here/audio?track=1&kbps=100", tok, ""); rec.Body.String() != "flac" {
		t.Errorf("a rate not offered: %q", rec.Body)
	}
}
