package subsonic

import (
	"context"
	"crypto/md5"
	"encoding/hex"
	"io"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"trackferry/internal/online"
)

// fake is a server with one account: alice / s3cret. noToken: it refuses tokens like an LDAP
// account does.
// rawRefused makes the fake answer a request for an original file the way servers that only let
// chosen users download do: 200 OK and an error.
var rawRefused atomic.Bool

// mp3Asked counts the times the fake was asked to convert.
var mp3Asked atomic.Int64

func fake(t *testing.T, noToken bool) *httptest.Server {
	t.Helper()
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		q := r.URL.Query()
		w.Header().Set("Content-Type", "application/json")
		reply := func(body string) {
			io.WriteString(w, `{"subsonic-response":{"status":"ok","version":"1.16.1","type":"navidrome","serverVersion":"0.53.3","openSubsonic":true`+body+`}}`)
		}
		fail := func(code int, msg string) {
			io.WriteString(w, `{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":`+strconv.Itoa(code)+`,"message":"`+msg+`"}}}`)
		}
		ok := false
		switch {
		case q.Get("t") != "":
			if noToken {
				fail(41, "Token authentication not supported")
				return
			}
			sum := md5.Sum([]byte("s3cret" + q.Get("s")))
			ok = q.Get("t") == hex.EncodeToString(sum[:])
		case q.Get("p") != "":
			ok = q.Get("p") == "enc:"+hex.EncodeToString([]byte("s3cret"))
		}
		if q.Get("u") != "alice" || !ok {
			fail(40, "Wrong username or password")
			return
		}
		switch {
		case r.URL.Path == "/music/rest/ping.view":
			reply("")
		case r.URL.Path == "/music/rest/getScanStatus.view":
			reply(`,"scanStatus":{"scanning":false,"count":12345}`)
		case r.URL.Path == "/music/rest/search3.view" && q.Get("songCount") == "0":
			if q.Get("albumCount") != "0" {
				reply(`,"searchResult3":{"album":[{"id":"al1","name":"叶惠美","artist":"周杰伦","artistId":"ar1","coverArt":"al-1","songCount":2,"year":2003}]}`)
			} else {
				reply(`,"searchResult3":{"artist":[{"id":"ar1","name":"周杰伦","albumCount":2}]}`)
			}
		case r.URL.Path == "/music/rest/getAlbum.view":
			switch q.Get("id") {
			case "al1":
				reply(`,"album":{"id":"al1","name":"叶惠美","artist":"周杰伦","coverArt":"al-1","year":2003,"song":[{"id":"a1","title":"晴天","artist":"周杰伦","album":"叶惠美","duration":269,"suffix":"flac"},{"id":"a4","title":"以父之名","artist":"周杰伦","album":"叶惠美","duration":342,"suffix":"flac"}]}`)
			case "al2":
				reply(`,"album":{"id":"al2","name":"七里香","artist":"周杰伦","year":2004,"song":[{"id":"a2","title":"七里香","artist":"周杰伦","album":"七里香","duration":299,"suffix":"mp3"}]}`)
			default:
				fail(70, "Album not found")
			}
		case r.URL.Path == "/music/rest/getArtist.view":
			reply(`,"artist":{"id":"ar1","name":"周杰伦","albumCount":2,"album":[{"id":"al1","name":"叶惠美","artist":"周杰伦","year":2003},{"id":"al2","name":"七里香","artist":"周杰伦","year":2004}]}`)
		case r.URL.Path == "/music/rest/search3.view":
			if q.Get("artistCount") != "0" || q.Get("albumCount") != "0" {
				t.Errorf("search3 asked for more than songs: %v", q)
			}
			reply(`,"searchResult3":{"song":[{"id":"a1","title":"晴天","artist":"周杰伦","album":"叶惠美","duration":269,"suffix":"flac","bitRate":900},{"id":"a2","title":"七里香","artist":"周杰伦","duration":299,"suffix":"mp3","bitRate":320},{"id":"a3","title":"晴天","artist":"周杰伦","duration":269,"suffix":"flac","isLocal":true}]}`)
		case r.URL.Path == "/music/rest/stream.view":
			if q.Get("format") == "raw" {
				if rawRefused.Load() {
					fail(50, "User is not authorized to download")
					return
				}
				w.Header().Set("Content-Type", "audio/flac")
				io.WriteString(w, "RAW "+q.Get("id"))
				return
			}
			mp3Asked.Add(1)
			w.Header().Set("Content-Type", "audio/mpeg")
			io.WriteString(w, "MP3 "+q.Get("id")+" "+q.Get("maxBitRate"))
		default:
			http.NotFound(w, r)
		}
	}))
	t.Cleanup(srv.Close)
	return srv
}

func TestBase(t *testing.T) {
	for in, want := range map[string]string{
		"192.168.1.10:4533":                "http://192.168.1.10:4533",
		"https://music.example.org/rest/":  "https://music.example.org",
		"http://nas:4533/navidrome/?x=1#y": "http://nas:4533/navidrome",
		" http://nas:4533/navidrome/REST ": "http://nas:4533/navidrome",
	} {
		u, err := Base(in)
		if err != nil || u.String() != want {
			t.Errorf("Base(%q) = %v, %v; want %s", in, u, err, want)
		}
	}
	for _, bad := range []string{"", "ftp://nas", "http://", "http://user:pw@nas"} {
		if _, err := Base(bad); err == nil {
			t.Errorf("Base(%q) accepted", bad)
		}
	}
}

func TestTry(t *testing.T) {
	srv := fake(t, false)
	r := try(context.Background(), Draft{URL: srv.URL + "/music/rest", User: "alice", Password: "s3cret"})
	if !r.OK || r.Name != "Navidrome" || r.Base != srv.URL+"/music" {
		t.Fatalf("try = %+v", r)
	}
	if len(r.Steps) != 5 || r.Steps[3].Detail != "12,345 首" || !r.Info.Token {
		t.Errorf("steps = %+v", r.Steps)
	}
	if len(r.Samples) != 2 || r.Samples[0].Note != "FLAC 无损" {
		t.Errorf("samples = %+v", r.Samples)
	}

	r = try(context.Background(), Draft{URL: srv.URL + "/music", User: "alice", Password: "nope"})
	if r.OK || r.Error != ErrSignIn.Error() || r.Steps[len(r.Steps)-1].Name != StepSignIn || !r.Steps[1].OK {
		t.Errorf("wrong password: %+v", r)
	}
	r = try(context.Background(), Draft{URL: srv.URL + "/elsewhere", User: "alice", Password: "s3cret"})
	if r.OK || r.Error != ErrNotSubsonic.Error() {
		t.Errorf("not a server: %+v", r)
	}
}

func TestTryWithoutTokens(t *testing.T) {
	srv := fake(t, true)
	r := try(context.Background(), Draft{URL: srv.URL + "/music", User: "alice", Password: "s3cret"})
	if !r.OK || r.Info.Token {
		t.Fatalf("try = %+v", r)
	}
}

func TestManager(t *testing.T) {
	srv := fake(t, false)
	h := srv.Config.Handler
	dir := t.TempDir()
	path := filepath.Join(dir, "private", "subsonic.json")
	svc := online.New(slog.New(slog.DiscardHandler), online.Client())
	m, err := Open(path, svc)
	if err != nil {
		t.Fatal(err)
	}
	ctx := context.Background()
	if _, _, err := m.Save(ctx, "", Draft{URL: srv.URL + "/music", User: "alice", Password: "bad"}); err != ErrFailed {
		t.Fatalf("bad password saved: %v", err)
	}
	v, _, err := m.Save(ctx, "", Draft{Name: "书房", URL: srv.URL + "/music", User: "alice", Password: "s3cret"})
	if err != nil || v.Name != "书房" || v.Source != Prefix+v.ID {
		t.Fatalf("save = %+v, %v", v, err)
	}
	if _, _, err := m.Save(ctx, "", Draft{URL: srv.URL + "/music/", User: "alice", Password: "s3cret"}); err != ErrTwice {
		t.Errorf("added twice: %v", err)
	}
	if fi, err := os.Stat(path); err != nil || fi.Mode().Perm() != 0o600 {
		t.Errorf("file = %v, %v", fi, err)
	}
	hs := svc.Health()
	if len(hs) != 1 || hs[0].Label != "书房" || hs[0].Kind != "subsonic" || !hs[0].Enabled {
		t.Fatalf("health = %+v", hs)
	}

	// The platforms' client reaches it now, and the search goes through it.
	cands, outs := svc.Search(ctx, "晴天")
	if len(cands) != 2 || cands[0].Source != v.Source || outs[0].State != online.StateHit {
		t.Fatalf("search = %+v %+v", cands, outs)
	}

	// Rename without the password: no try needed. The switch stays.
	svc.SetEnabled(v.Source, false)
	srv.Config.Handler = http.NotFoundHandler()
	r, _, err := m.Save(ctx, v.ID, Draft{Name: "客厅", URL: v.URL, User: "alice"})
	if err != nil || r.Name != "客厅" || svc.Enabled(v.Source) {
		t.Fatalf("rename = %+v, %v; enabled %v", r, err, svc.Enabled(v.Source))
	}

	// Read again from disk.
	again, err := Open(path, online.New(slog.New(slog.DiscardHandler), online.Client()))
	if err != nil || len(again.Servers()) != 1 || again.Servers()[0].Name != "客厅" {
		t.Fatalf("reopen = %+v, %v", again.Servers(), err)
	}
	raw, _ := os.ReadFile(path)
	if strings.Contains(string(raw), "s3cret") || !strings.Contains(string(raw), `"token"`) {
		t.Errorf("a server that takes tokens keeps a token, never the password: %s", raw)
	}
	if again.Servers()[0].Password {
		t.Error("shown as keeping the password")
	}
	// The token kept signs in: a try without the password typed again passes.
	srv.Config.Handler = h
	if r := m.Try(ctx, v.ID, Draft{URL: v.URL, User: "alice"}); !r.OK {
		t.Fatalf("token kept does not sign in: %+v", r)
	}

	if err := m.Delete(v.ID); err != nil || len(m.Servers()) != 0 || len(svc.Health()) != 0 {
		t.Errorf("delete: %v, %+v", err, svc.Health())
	}
}

func TestStreamCarriesNoPassword(t *testing.T) {
	u, _ := Base("http://nas:4533")
	c := NewClient(u, "alice", "s3cret", http.DefaultClient)
	s := c.Stream("a1", 320)
	if strings.Contains(s, "s3cret") || !strings.Contains(s, "format=mp3") || !strings.Contains(s, "maxBitRate=320") || !strings.Contains(s, "/rest/stream.view") {
		t.Errorf("stream = %s", s)
	}
}

func TestTakes(t *testing.T) {
	speaker, lossless, browser := online.Player{}, online.Player{Lossless: true}, online.Player{Browser: true}
	for _, c := range []struct {
		f    string
		p    online.Player
		want bool
	}{
		{"mp3", speaker, true}, {"m4a", speaker, true},
		{"flac", speaker, false}, {"flac", lossless, true}, {"flac", browser, true},
		{"wav", lossless, true}, {"alac", lossless, false}, {"alac", browser, false},
		{"ape", browser, false}, {"ogg", speaker, false}, {"opus", browser, false}, {"", browser, false},
	} {
		if got := takes(c.p, c.f); got != c.want {
			t.Errorf("takes(%+v, %q) = %v", c.p, c.f, got)
		}
	}
	if format(Song{Suffix: "m4a", BitRate: 256}) != "m4a" || format(Song{Suffix: "M4A", BitRate: 980}) != "alac" || format(Song{Suffix: ".FLAC"}) != "flac" {
		t.Error("format")
	}
}

// Each player gets the form it takes, and the MP3 when the server will not give the original.
func TestPlayersGetTheirForm(t *testing.T) {
	srv := fake(t, false)
	svc := online.New(slog.New(slog.DiscardHandler), online.Client())
	m, err := Open(filepath.Join(t.TempDir(), "subsonic.json"), svc)
	if err != nil {
		t.Fatal(err)
	}
	ctx := context.Background()
	if _, _, err := m.Save(ctx, "", Draft{URL: srv.URL + "/music", User: "alice", Password: "s3cret"}); err != nil {
		t.Fatal(err)
	}
	cands, _ := svc.Search(ctx, "周杰伦")
	if len(cands) != 2 || cands[0].Format != "flac" || cands[1].Format != "mp3" {
		t.Fatalf("search = %+v", cands)
	}
	if !svc.Shapes(cands[0].Source) || svc.Shapes("kuwo") {
		t.Error("shapes")
	}
	sv := m.Servers()[0]
	base, _ := Base(sv.URL)
	c := NewClient(base, sv.User, "s3cret", online.Client())
	body := func(cand online.Candidate, p online.Player, q online.Quality) string {
		t.Helper()
		u := c.Stream(cand.ID, map[online.Quality]int{online.High: 320, online.Standard: 128}[q]) // as Resolve gives
		c := cand
		resp, err := svc.OpenerFor(&online.Found{Candidate: c, Stream: online.Stream{URL: u}}, p)(ctx, "")
		if err != nil {
			t.Fatalf("open %s for %+v: %v", c.ID, p, err)
		}
		defer resp.Body.Close()
		b, _ := io.ReadAll(resp.Body)
		return string(b)
	}
	flac, mp3 := cands[0], cands[1]
	speaker, lossless, browser := online.Player{}, online.Player{Lossless: true}, online.Player{Browser: true}
	for _, c := range []struct {
		c    online.Candidate
		p    online.Player
		q    online.Quality
		want string
	}{
		{flac, speaker, online.High, "MP3 a1 320"},
		{flac, lossless, online.High, "RAW a1"},
		{flac, browser, online.High, "RAW a1"},
		{flac, browser, online.Standard, "MP3 a1 128"},
		{mp3, speaker, online.High, "RAW a2"},
		{flac, online.Player{Format: "flac"}, online.High, "RAW a1"},
		{flac, online.Player{Format: "mp3"}, online.High, "MP3 a1 320"},
		{mp3, online.Player{Format: "mp3", Original: true}, online.High, "RAW a2"},
		{mp3, online.Player{Format: "mp3"}, online.High, "MP3 a2 320"},
	} {
		if got := body(c.c, c.p, c.q); got != c.want {
			t.Errorf("%s for %+v at %s = %q, want %q", c.c.ID, c.p, c.q, got, c.want)
		}
	}
	rawRefused.Store(true)
	defer rawRefused.Store(false)
	if got := body(flac, browser, online.High); got != "MP3 a1 320" {
		t.Errorf("refused original = %q", got)
	}
	// A song saved before formats were kept plays as MP3.
	old := flac
	old.Format = ""
	if got := body(old, browser, online.High); got != "MP3 a1 320" {
		t.Errorf("no format = %q", got)
	}
}

func TestChartFallbackKeepsSongIDForLyricsAndReplay(t *testing.T) {
	const songID = "disc:7/track+2"
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path != "/rest/search3.view" && r.URL.Query().Get("id") != songID {
			t.Errorf("unexpected song ID on %s", r.URL.Path)
			http.NotFound(w, r)
			return
		}
		switch r.URL.Path {
		case "/rest/search3.view":
			io.WriteString(w, `{"subsonic-response":{"status":"ok","version":"1.16.1","searchResult3":{"song":[{"id":"disc:7/track+2","title":"潮汐来信","artist":"示例歌手","duration":200}]}}}`)
		case "/rest/stream.view":
			w.Header().Set("Content-Type", "audio/mpeg")
			w.WriteHeader(http.StatusPartialContent)
		case "/rest/getLyricsBySongId.view":
			io.WriteString(w, `{"subsonic-response":{"status":"ok","version":"1.16.1","lyricsList":{"structuredLyrics":[{"synced":true,"line":[{"start":1000,"value":"示例歌词"}]}]}}}`)
		default:
			http.NotFound(w, r)
		}
	}))
	defer srv.Close()
	base, err := Base(srv.URL)
	if err != nil {
		t.Fatal(err)
	}
	source := &Source{name: Prefix + "test", c: NewClient(base, "test", "test", srv.Client())}
	service := online.New(slog.New(slog.DiscardHandler), srv.Client(), source)
	found, err := service.TakeOr(t.Context(), "kuwo:missing", "潮汐来信", "示例歌手")
	if err != nil {
		t.Fatal(err)
	}
	key := found.Candidate.Key
	if key != source.Name()+":"+songID {
		t.Fatalf("unexpected playback key %q", key)
	}
	if lyrics, err := service.Lyrics(t.Context(), key); err != nil || lyrics != "[00:01.00]示例歌词" {
		t.Fatalf("lyrics %q, err %v", lyrics, err)
	}
	if _, err := service.Take(t.Context(), key); err != nil {
		t.Fatal(err)
	}
}

func TestCoverIDKeepsSignInOff(t *testing.T) {
	id := coverID("ab12cd34", "al-9/x?y")
	if !strings.HasPrefix(id, CoverPrefix+"ab12cd34-") || strings.ContainsAny(id, "/?=&") {
		t.Fatalf("cover ID = %q", id)
	}
	if coverID("ab12cd34", "") != "" || coverID("", "al-1") != "" {
		t.Fatal("an empty cover or server makes an ID")
	}
	m := &Manager{}
	if _, err := m.Cover(context.Background(), id, 160); err == nil {
		t.Fatal("a server not kept gave a cover")
	}
}

// Getting a song of the server ready does not have it convert anything, and what shows as the
// song's quality is the form that was sent.
func TestServerSongIsNotConvertedToBeProbed(t *testing.T) {
	srv := fake(t, false)
	svc := online.New(slog.New(slog.DiscardHandler), online.Client())
	m, err := Open(filepath.Join(t.TempDir(), "subsonic.json"), svc)
	if err != nil {
		t.Fatal(err)
	}
	ctx := context.Background()
	if _, _, err := m.Save(ctx, "", Draft{URL: srv.URL + "/music", User: "alice", Password: "s3cret"}); err != nil {
		t.Fatal(err)
	}
	cands, _ := svc.Search(ctx, "周杰伦")
	mp3Asked.Store(0)
	f, err := svc.Take(ctx, cands[0].Key)
	if err != nil {
		t.Fatal(err)
	}
	if n := mp3Asked.Load(); n != 0 {
		t.Fatalf("the server converted %d times to get the song ready", n)
	}
	if f.Stream.Duration != 269*time.Second {
		t.Fatalf("duration = %v", f.Stream.Duration)
	}
	play := func(p online.Player) online.Tech {
		t.Helper()
		resp, err := svc.OpenerFor(f, p)(ctx, "")
		if err != nil {
			t.Fatal(err)
		}
		resp.Body.Close()
		tech, _ := svc.TechOf(cands[0].Source + ":" + cands[0].ID)
		return tech
	}
	if tech := play(online.Player{Browser: true}); tech.Format != "flac" || tech.Kbps != 900 {
		t.Fatalf("original shows as %+v", tech)
	}
	if tech := play(online.Player{}); tech.Format != "mp3" {
		t.Fatalf("converted shows as %+v", tech)
	}
	// The original refused: the MP3 is probed as before.
	rawRefused.Store(true)
	defer rawRefused.Store(false)
	mp3Asked.Store(0)
	_, _ = svc.Take(ctx, cands[0].Key) // the fake's MP3 is not real audio: only the asking counts here
	if mp3Asked.Load() == 0 {
		t.Fatal("refused original: the MP3 was not probed")
	}
}
