package stream

import (
	"context"
	"errors"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"
)

// fakeFFmpeg copies its input ("-" = stdin) to its last argument, prefixed, or fails on "bad".
// A rate other than 320k shows in the prefix.
func fakeFFmpeg(t *testing.T) string {
	t.Helper()
	p := filepath.Join(t.TempDir(), "ffmpeg")
	script := `#!/bin/sh
in=""; br=""; c=""; prev=""; for a in "$@"; do [ "$prev" = "-i" ] && in="$a"; [ "$prev" = "-b:a" ] && br="$a"; [ "$prev" = "-c:a" ] && c="$a"; prev="$a"; out="$a"; done
sleep 0.1
if [ "$in" = "-" ]; then data="$(cat)"; else data="$(cat "$in")"; fi
case "$data" in *bad*) echo "Invalid data" >&2; exit 1;; esac
tag="MP3"; [ "$br" != "320k" ] && tag="MP3@$br"; [ "$c" = "aac" ] && tag="AAC@$br"
printf '%s:%s' "$tag" "$data" > "$out"
`
	if err := os.WriteFile(p, []byte(script), 0o755); err != nil {
		t.Fatal(err)
	}
	return p
}

func TestMP3ConvertsOnceAndKeepsIt(t *testing.T) {
	m := NewMP3(fakeFFmpeg(t), t.TempDir(), 1<<20)
	src := filepath.Join(t.TempDir(), "a.flac")
	os.WriteFile(src, []byte("song"), 0o644)
	var wg sync.WaitGroup
	paths := make([]string, 3)
	for i := range paths {
		wg.Add(1)
		go func(i int) {
			defer wg.Done()
			p, err := m.Convert(context.Background(), "k", src, nil)
			if err != nil {
				t.Error(err)
			}
			paths[i] = p
		}(i)
	}
	wg.Wait()
	if paths[0] == "" || paths[0] != paths[1] || paths[1] != paths[2] {
		t.Fatal(paths)
	}
	if b, _ := os.ReadFile(paths[0]); string(b) != "MP3:song" {
		t.Fatalf("%q", b)
	}
	os.Remove(src) // from now on only the kept file serves
	if p, err := m.Convert(context.Background(), "k", src, nil); err != nil || p != paths[0] {
		t.Fatal(p, err)
	}
}

func TestMP3FailureLeavesNothing(t *testing.T) {
	dir := t.TempDir()
	m := NewMP3(fakeFFmpeg(t), dir, 1<<20)
	_, err := m.Convert(context.Background(), "k", "-", io.NopCloser(strings.NewReader("bad")))
	if err == nil || !strings.Contains(err.Error(), "Invalid data") {
		t.Fatal(err)
	}
	if es, _ := os.ReadDir(dir); len(es) != 0 {
		t.Fatal("left behind", es)
	}
	if _, ok := m.Cached("k"); ok {
		t.Fatal("a failure was kept")
	}
}

func TestMP3StaysUnderItsCap(t *testing.T) {
	dir := t.TempDir()
	m := NewMP3(fakeFFmpeg(t), dir, 25)
	for _, k := range []string{"a", "b", "c"} {
		if _, err := m.Convert(context.Background(), k, "-", io.NopCloser(strings.NewReader("0123456789"))); err != nil {
			t.Fatal(err)
		}
		time.Sleep(20 * time.Millisecond)
	}
	if _, ok := m.Cached("a"); ok {
		t.Fatal("the oldest should be gone")
	}
	if _, ok := m.Cached("c"); !ok {
		t.Fatal("the newest must stay")
	}
}

func TestMP3CallerGivesUpButTheConversionIsKept(t *testing.T) {
	m := NewMP3(fakeFFmpeg(t), t.TempDir(), 1<<20)
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Millisecond)
	defer cancel()
	if _, err := m.Convert(ctx, "k", "-", io.NopCloser(strings.NewReader("x"))); err == nil {
		t.Fatal("should not wait")
	}
	deadline := time.Now().Add(3 * time.Second)
	for time.Now().Before(deadline) {
		if _, ok := m.Cached("k"); ok {
			return
		}
		time.Sleep(20 * time.Millisecond)
	}
	t.Fatal("the conversion was not kept")
}

func TestSongMP3OnlyForLossless(t *testing.T) {
	music := t.TempDir()
	os.WriteFile(filepath.Join(music, "a.mp3"), []byte("x"), 0o644)
	os.WriteFile(filepath.Join(music, "b.flac"), []byte("y"), 0o644)
	s := New("http://nas:1", music)
	s.MP3 = NewMP3(fakeFFmpeg(t), t.TempDir(), 1<<20)
	if _, err := s.SongMP3(context.Background(), "a.mp3", "", time.Minute); err != ErrNotLossless {
		t.Fatal(err)
	}
	h, err := s.SongMP3(context.Background(), "b.flac", "", time.Minute)
	if err != nil || !strings.HasSuffix(h.URL, ".mp3") || !h.Seekable() {
		t.Fatal(h, err)
	}
}

// 飞牛's songs are converted by 飞牛, ffmpeg or not; when it fails, ffmpeg takes over if it
// is there. Songs of the music folder need ffmpeg.
func TestFeiniuConvertsItsOwnSongs(t *testing.T) {
	music := t.TempDir()
	os.WriteFile(filepath.Join(music, "b.flac"), []byte("y"), 0o644)
	setup := func(ffmpeg string, fails bool) (*Server, *int) {
		s := New("http://nas:1", music)
		s.MP3 = NewMP3(ffmpeg, t.TempDir(), 1<<20)
		s.RemotePrefixes = []string{"fn:"}
		s.Remote = func(rel string) (Opener, string) {
			return func(context.Context, string) (*http.Response, error) {
				return &http.Response{StatusCode: 200, Body: io.NopCloser(strings.NewReader("flac"))}, nil
			}, ".flac"
		}
		n := 0
		s.Transcode = func(ctx context.Context, rel string, kbps int, w io.Writer) error {
			n++
			if fails {
				w.Write([]byte("half"))
				return errors.New("飞牛不行")
			}
			_, err := w.Write([]byte("ID3FN:" + rel))
			return err
		}
		return s, &n
	}
	read := func(s *Server, rel string) string {
		p, err := s.mp3Of(context.Background(), rel)
		if err != nil {
			return "error: " + err.Error()
		}
		b, _ := os.ReadFile(p)
		return string(b)
	}

	s, n := setup("", false)
	if got := read(s, "fn:g1"); got != "ID3FN:fn:g1" {
		t.Errorf("without ffmpeg: %s", got)
	}
	if read(s, "fn:g1"); *n != 1 {
		t.Errorf("converted %d times", *n)
	}
	if _, err := s.mp3Of(context.Background(), "b.flac"); !errors.Is(err, ErrNoConverter) {
		t.Errorf("a file without ffmpeg: %v", err)
	}

	s, _ = setup(fakeFFmpeg(t), true)
	if got := read(s, "fn:g1"); got != "MP3:flac" {
		t.Errorf("飞牛 failed, ffmpeg there: %s", got)
	}
	s, _ = setup("", true)
	if got := read(s, "fn:g1"); !strings.Contains(got, "飞牛不行") {
		t.Errorf("飞牛 failed, no ffmpeg: %s", got)
	}
	if entries, _ := os.ReadDir(s.MP3.Dir); len(entries) != 0 {
		t.Errorf("a failed conversion left %d files", len(entries))
	}

	// A server without a converter may send the file as it is: not kept as MP3.
	for _, ffmpeg := range []string{"", fakeFFmpeg(t)} {
		s, _ = setup(ffmpeg, false)
		s.Transcode = func(ctx context.Context, rel string, kbps int, w io.Writer) error {
			_, err := w.Write([]byte("fLaC raw"))
			return err
		}
		got := read(s, "fn:g1")
		if ffmpeg == "" && !strings.Contains(got, "不是 MP3") {
			t.Errorf("raw from the server, no ffmpeg: %s", got)
		}
		if ffmpeg != "" && got != "MP3:flac" {
			t.Errorf("raw from the server, ffmpeg there: %s", got)
		}
	}
}

// A browser on a slow connection gets a smaller copy of any song, kept apart from the
// speakers' 320k one.
func TestSongHereAtALowerRate(t *testing.T) {
	music := t.TempDir()
	os.WriteFile(filepath.Join(music, "a.mp3"), []byte("x"), 0o644)
	os.WriteFile(filepath.Join(music, "b.flac"), []byte("y"), 0o644)
	s := New("http://nas:1", music)
	s.MP3 = NewMP3(fakeFFmpeg(t), t.TempDir(), 1<<20)
	getAs := func(rel string, kbps int, aac bool) string {
		w := httptest.NewRecorder()
		if err := s.SongHereAt(w, httptest.NewRequest("GET", "/api/here/audio", nil), rel, "", kbps, aac); err != nil {
			return "error: " + err.Error()
		}
		if want := map[bool]string{false: "audio/mpeg", true: "audio/mp4"}[aac && s.AAC()]; w.Header().Get("Content-Type") != want {
			return "type " + w.Header().Get("Content-Type")
		}
		return w.Body.String()
	}
	get := func(rel string, kbps int) string { return getAs(rel, kbps, false) }
	if got := get("a.mp3", 128); got != "MP3@128k:x" {
		t.Errorf("an MP3 at 128k: %s", got)
	}
	if !s.HasAt("a.mp3", 128, false) || s.HasAt("a.mp3", 192, false) || s.HasAt("a.mp3", 320, false) || s.HasAt("a.mp3", 128, true) {
		t.Error("kept copies are not told apart by rate")
	}
	if got := get("b.flac", 192); got != "MP3@192k:y" {
		t.Errorf("a FLAC at 192k: %s", got)
	}
	if p, err := s.mp3Of(context.Background(), "b.flac"); err != nil {
		t.Fatal(err)
	} else if b, _ := os.ReadFile(p); string(b) != "MP3:y" {
		t.Errorf("the speakers' copy: %s", b)
	}
	if got := get("b.flac", 100); !strings.HasPrefix(got, "error") {
		t.Errorf("a rate that is not offered: %s", got)
	}

	// AAC when asked (#55): a copy of its own, in an .m4a beside the MP3s.
	if got := getAs("b.flac", 192, true); got != "AAC@192k:y" {
		t.Errorf("a FLAC as AAC: %s", got)
	}
	if !s.HasAt("b.flac", 192, true) || !s.HasAt("b.flac", 192, false) {
		t.Error("the AAC and the MP3 copies are not both kept")
	}
	if m4a, _ := filepath.Glob(filepath.Join(s.MP3.Dir, "*.m4a")); len(m4a) != 1 {
		t.Errorf("AAC copies: %v", m4a)
	}
	// Without ffmpeg nothing makes AAC: the browser gets MP3 from the server.
	s.MP3.FFmpeg = ""
	s.Transcode = func(ctx context.Context, rel string, kbps int, w io.Writer) error {
		_, err := w.Write([]byte("ID3 server"))
		return err
	}
	s.RemotePrefixes = []string{"fn:"}
	s.Remote = func(string) (Opener, string) {
		return func(context.Context, string) (*http.Response, error) { return nil, io.EOF }, ".flac"
	}
	if got := getAs("fn:g", 128, true); got != "ID3 server" {
		t.Errorf("AAC without ffmpeg: %s", got)
	}
}

// The copies may move to the disk mounted for the cache (#55): new ones go there, the old
// place is emptied of copies and of nothing else.
func TestMP3SetDir(t *testing.T) {
	m := NewMP3(fakeFFmpeg(t), t.TempDir(), 1<<20)
	src := filepath.Join(t.TempDir(), "a.flac")
	os.WriteFile(src, []byte("song"), 0o644)
	old, err := m.Convert(context.Background(), "a", src, nil)
	if err != nil {
		t.Fatal(err)
	}
	other := filepath.Join(m.Dir, "notes.txt")
	os.WriteFile(other, []byte("mine"), 0o644)
	to := t.TempDir()
	m.SetDir(to)
	p, err := m.Convert(context.Background(), "a", src, nil)
	if err != nil || filepath.Dir(p) != to {
		t.Fatalf("after the move: %s %v", p, err)
	}
	for range 50 {
		if _, err := os.Stat(old); os.IsNotExist(err) {
			break
		}
		time.Sleep(10 * time.Millisecond)
	}
	if _, err := os.Stat(old); !os.IsNotExist(err) {
		t.Error("the old copy is still there")
	}
	if _, err := os.Stat(other); err != nil {
		t.Error("a file that is not a copy went too")
	}
}
