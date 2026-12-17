package stream

import (
	"bytes"
	"context"
	"errors"
	"io"
	"net/http"
	"net/http/httptest"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func TestToneIsServedAndFetchRecorded(t *testing.T) {
	s := New("http://nas:18561/", t.TempDir())
	h, err := s.Tone()
	if err != nil {
		t.Fatal(err)
	}
	if !strings.HasPrefix(h.URL, "http://nas:18561/stream/") || !strings.HasSuffix(h.URL, ".wav") {
		t.Fatal(h.URL)
	}
	select {
	case <-h.Fetched():
		t.Fatal("fetched before any request")
	default:
	}
	path := strings.TrimPrefix(h.URL, "http://nas:18561")
	req := httptest.NewRequest(http.MethodGet, path, nil)
	req.Header.Set("Range", "bytes=0-99")
	rec := httptest.NewRecorder()
	s.ServeHTTP(rec, req)
	if rec.Code != http.StatusPartialContent || rec.Body.Len() != 100 || !strings.HasPrefix(rec.Body.String(), "RIFF") {
		t.Fatalf("code %d len %d", rec.Code, rec.Body.Len())
	}
	select {
	case <-h.Fetched():
	default:
		t.Fatal("fetch not recorded")
	}
	if f, n := h.First(); n != 1 || f.Range != "bytes=0-99" {
		t.Fatal(f, n)
	}
	// An immediate second request from the start is the player probing, not a replay.
	s.ServeHTTP(httptest.NewRecorder(), httptest.NewRequest(http.MethodGet, path, nil))
	select {
	case <-h.Restarted():
		t.Fatal("probe counted as a replay")
	default:
	}
	h.mu.Lock()
	h.first.At = h.first.At.Add(-ToneLength) // the track has played through
	h.mu.Unlock()
	s.ServeHTTP(httptest.NewRecorder(), httptest.NewRequest(http.MethodGet, path, nil))
	select {
	case <-h.Restarted():
	default:
		t.Fatal("replay not detected")
	}

	rec = httptest.NewRecorder()
	s.ServeHTTP(rec, httptest.NewRequest(http.MethodGet, "/stream/deadbeef.wav", nil))
	if rec.Code != http.StatusNotFound {
		t.Fatal("unknown token served")
	}
}

func TestFileStaysInsideMusicDir(t *testing.T) {
	dir := t.TempDir()
	os.MkdirAll(filepath.Join(dir, "a"), 0o755)
	os.WriteFile(filepath.Join(dir, "a", "song.mp3"), []byte("ID3fake"), 0o644)
	os.WriteFile(filepath.Join(dir, "cover.jpg"), []byte("x"), 0o644)
	s := New("http://nas", dir)
	if _, err := s.File("../etc/passwd", ""); err == nil {
		t.Fatal("escaped the music directory")
	}
	rel, err := s.RandomFile()
	if err != nil || rel != "a/song.mp3" {
		t.Fatal(rel, err)
	}
	h, err := s.File(rel, "")
	if err != nil || !strings.HasSuffix(h.URL, ".mp3") || h.Label != "song.mp3" {
		t.Fatal(h, err)
	}
	srv := httptest.NewServer(s)
	defer srv.Close()
	resp, err := http.Get(srv.URL + strings.TrimPrefix(h.URL, "http://nas"))
	if err != nil {
		t.Fatal(err)
	}
	body, _ := io.ReadAll(resp.Body)
	resp.Body.Close()
	if string(body) != "ID3fake" || resp.Header.Get("Content-Type") != "audio/mpeg" {
		t.Fatalf("%q %s", body, resp.Header.Get("Content-Type"))
	}
}

func TestNoBaseURL(t *testing.T) {
	if _, err := New("", t.TempDir()).Tone(); err != ErrNoBaseURL {
		t.Fatal(err)
	}
}

func TestSpeechReplacesReplayWithPlayableSilence(t *testing.T) {
	s := New("http://nas:18561", t.TempDir())
	voice := chime()
	h, err := s.Speech(voice, "wav")
	if err != nil || h.Duration != ToneLength {
		t.Fatalf("duration %v error %v", h, err)
	}
	path := strings.TrimPrefix(h.URL, "http://nas:18561")
	head := httptest.NewRecorder()
	s.ServeHTTP(head, httptest.NewRequest(http.MethodHead, path, nil))
	select {
	case <-h.Fetched():
		t.Fatal("a metadata probe counted as an audio fetch")
	default:
	}
	first := httptest.NewRecorder()
	s.ServeHTTP(first, httptest.NewRequest(http.MethodGet, path, nil))
	if first.Code != http.StatusOK || !bytes.Equal(first.Body.Bytes(), voice) {
		t.Fatal(first.Code)
	}
	h.mu.Lock()
	h.first.At = h.first.At.Add(-h.Duration)
	h.mu.Unlock()
	replay := httptest.NewRecorder()
	s.ServeHTTP(replay, httptest.NewRequest(http.MethodGet, path, nil))
	if replay.Code != http.StatusOK || replay.Body.Len() != len(voice) || string(replay.Body.Bytes()[:4]) != "RIFF" || bytes.Count(replay.Body.Bytes()[44:], []byte{0}) != len(voice)-44 {
		t.Fatalf("replay returned %d", replay.Code)
	}
	rangeReq := httptest.NewRequest(http.MethodGet, path, nil)
	rangeReq.Header.Set("Range", "bytes=221800-")
	tail := httptest.NewRecorder()
	s.ServeHTTP(tail, rangeReq)
	if tail.Code != http.StatusPartialContent || tail.Body.Len() != len(voice)-221800 || bytes.Count(tail.Body.Bytes(), []byte{0}) != tail.Body.Len() {
		t.Fatalf("tail range returned %d with %d bytes", tail.Code, tail.Body.Len())
	}
	select {
	case <-h.Restarted():
	default:
		t.Fatal("replay went unreported")
	}
}

func TestSpeechSilencePreservesMP3Ranges(t *testing.T) {
	s := New("http://nas:18561", t.TempDir())
	// Uneven final size exercises Range clients retaining the original content length.
	voice := append(bytes.Repeat(mp3Silence[:], 8), 0)
	h, err := s.Speech(voice, "mp3")
	if err != nil {
		t.Fatal(err)
	}
	h.SilenceSpeech()
	req := httptest.NewRequest(http.MethodGet, strings.TrimPrefix(h.URL, "http://nas:18561"), nil)
	req.Header.Set("Range", "bytes=191-384")
	res := httptest.NewRecorder()
	s.ServeHTTP(res, req)
	if res.Code != http.StatusPartialContent || res.Header().Get("Content-Type") != "audio/mpeg" || !bytes.Equal(res.Body.Bytes(), voice[191:385]) {
		t.Fatalf("silent range status=%d length=%d", res.Code, res.Body.Len())
	}
}

func TestSpeechRetirementAllowsAnIncompleteFetchToResume(t *testing.T) {
	s := New("http://nas", t.TempDir())
	voice := chime()
	h, err := s.Speech(voice, "wav")
	if err != nil {
		t.Fatal(err)
	}
	path := strings.TrimPrefix(h.URL, "http://nas")
	pull := func(rng string) *httptest.ResponseRecorder {
		req := httptest.NewRequest(http.MethodGet, path, nil)
		req.Header.Set("Range", rng)
		res := httptest.NewRecorder()
		s.ServeHTTP(res, req)
		return res
	}
	if got := pull("bytes=0-221799"); got.Code != http.StatusPartialContent || !bytes.Equal(got.Body.Bytes(), voice[:221800]) {
		t.Fatal("wrong first segment")
	}
	h.CompleteSpeech()
	if h.SpeechDelivered() {
		t.Fatal("partial fetch counted as complete")
	}
	if got := pull("bytes=221800-"); got.Code != http.StatusPartialContent || !bytes.Equal(got.Body.Bytes(), voice[221800:]) {
		t.Fatal("range resume was replaced prematurely")
	}
	if got := pull("bytes=0-"); !h.SpeechDelivered() || got.Code != http.StatusPartialContent || bytes.Equal(got.Body.Bytes(), voice) {
		t.Fatal("complete speech still repeats")
	}
}

// A source that failed is logged with its reason, never with its address.
func TestFailedSourceSaysWhyWithoutTheAddress(t *testing.T) {
	err := &url.Error{Op: "Get", URL: "http://10.0.0.2:5666/a?token=x", Err: errors.New("dial tcp 10.0.0.2:5666: connect: connection refused")}
	if got := withoutAddress(err); strings.Contains(got, "10.0.0.2") || strings.Contains(got, "token") || !strings.Contains(got, "connection refused") {
		t.Fatal(got)
	}
	if got := withoutAddress(errors.New("飞牛音乐返回 HTTP 404 from https://nas.example.com/x")); got != "飞牛音乐返回 HTTP 404 from …" {
		t.Fatal(got)
	}
}

// A song that played through and is asked for from the start again is held back: the next one is
// put on meanwhile. Release lets it through; a speaker that moved on gets nothing.
func TestReplayIsHeldUntilReleased(t *testing.T) {
	s := New("http://nas:18561/", t.TempDir())
	h, err := s.Tone()
	if err != nil {
		t.Fatal(err)
	}
	h.HoldReplays()
	path := strings.TrimPrefix(h.URL, "http://nas:18561")
	s.ServeHTTP(httptest.NewRecorder(), httptest.NewRequest(http.MethodGet, path, nil))
	h.mu.Lock()
	h.first.At = h.first.At.Add(-ToneLength)
	h.mu.Unlock()

	rec := httptest.NewRecorder()
	done := make(chan struct{})
	go func() { s.ServeHTTP(rec, httptest.NewRequest(http.MethodGet, path, nil)); close(done) }()
	<-h.Restarted()
	select {
	case <-done:
		t.Fatal("replay served at once")
	case <-time.After(80 * time.Millisecond):
	}
	h.Release()
	select {
	case <-done:
	case <-time.After(2 * time.Second):
		t.Fatal("release did not let it through")
	}
	if !strings.HasPrefix(rec.Body.String(), "RIFF") {
		t.Fatal("released replay got no audio")
	}

	// Once more, and the speaker hangs up: nothing is written.
	h2, _ := s.Tone()
	h2.HoldReplays()
	p2 := strings.TrimPrefix(h2.URL, "http://nas:18561")
	s.ServeHTTP(httptest.NewRecorder(), httptest.NewRequest(http.MethodGet, p2, nil))
	h2.mu.Lock()
	h2.first.At = h2.first.At.Add(-ToneLength)
	h2.mu.Unlock()
	ctx, cancel := context.WithCancel(context.Background())
	rec2 := httptest.NewRecorder()
	done2 := make(chan struct{})
	go func() {
		s.ServeHTTP(rec2, httptest.NewRequest(http.MethodGet, p2, nil).WithContext(ctx))
		close(done2)
	}()
	<-h2.Restarted()
	cancel()
	select {
	case <-done2:
	case <-time.After(2 * time.Second):
		t.Fatal("hung up request still waiting")
	}
	if rec2.Body.Len() != 0 {
		t.Fatal("bytes written after the speaker moved on")
	}
}
