package feiniu

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"sync/atomic"
	"testing"
	"time"
)

// sha256("pw")
const pwHash = "30c952fab122c3f9759f02a6d95c3758b246b4fee239957b2d4fee46e26170c4"

func nas(t *testing.T, valid *bool) *httptest.Server {
	reply := func(w http.ResponseWriter, code int, data any) {
		w.Header().Set("Content-Type", "application/json")
		json.NewEncoder(w).Encode(map[string]any{"code": code, "msg": "", "data": data})
	}
	mux := http.NewServeMux()
	mux.HandleFunc("/music/api/v1/sys/config", func(w http.ResponseWriter, r *http.Request) {
		reply(w, 0, map[string]any{"serverName": "nas", "serverVersion": "1.1.19"})
	})
	mux.HandleFunc("/music/api/v1/user/password-login", func(w http.ResponseWriter, r *http.Request) {
		var in map[string]string
		json.NewDecoder(r.Body).Decode(&in)
		if in["username"] != "me" || in["password"] != pwHash || len(in["deviceId"]) != 32 {
			reply(w, 100001, nil)
			return
		}
		reply(w, 0, map[string]any{"userToken": "tok", "user": map[string]any{}})
	})
	authed := func(p string, f http.HandlerFunc) {
		mux.HandleFunc("/music/api/v1"+p, func(w http.ResponseWriter, r *http.Request) {
			if c, err := r.Cookie("music-token"); err != nil || c.Value != "tok" || !*valid {
				reply(w, 99999, nil)
				return
			}
			f(w, r)
		})
	}
	authed("/track/list", func(w http.ResponseWriter, r *http.Request) {
		var list []map[string]any
		for i := range 3 {
			list = append(list, map[string]any{"guid": fmt.Sprint("g", i), "title": "歌", "duration": 1000, "createdAt": 5,
				"artists": []any{map[string]any{"name": "甲", "coverId": nil}}, "album": nil, "coverId": nil,
				"audioSpec": map[string]any{"path": "/vol1/1000/音乐/a.flac", "bitDepth": nil}})
		}
		reply(w, 0, map[string]any{"list": list, "total": 3})
	})
	authed("/lyric/list", func(w http.ResponseWriter, r *http.Request) {
		reply(w, 0, map[string]any{"list": []any{map[string]any{"guid": "a", "content": "x"}, map[string]any{"guid": "b", "content": "[00:01.00]y"}}, "preferred": "b"})
	})
	authed("/track/stream", func(w http.ResponseWriter, r *http.Request) {
		http.ServeContent(w, r, "a.flac", time.Time{}, strings.NewReader("0123456789"))
	})
	authed("/favorite-track/list", func(w http.ResponseWriter, r *http.Request) {
		// Two pages.
		list := []any{map[string]any{"guid": "f" + r.URL.Query().Get("page"), "title": "歌"}}
		reply(w, 0, map[string]any{"list": list, "total": 2, "sort": r.URL.Query().Get("sort")})
	})
	authed("/playlist/list", func(w http.ResponseWriter, r *http.Request) {
		reply(w, 0, map[string]any{"list": []any{map[string]any{"guid": "p1", "name": "测试", "createdAt": 1, "coverId": nil},
			// 插件生成的歌单，编号不是飞牛音乐自己的格式，不该列出
			map[string]any{"guid": "plugin://guess/今日", "name": "猜你喜欢"}}})
	})
	in := []string{"g0"}
	authed("/track/playlist-detail/list", func(w http.ResponseWriter, r *http.Request) {
		list := []any{}
		for _, g := range in {
			if r.URL.Query().Get("playlistGUID") == "p1" {
				list = append(list, map[string]any{"guid": g, "title": "歌"})
			}
		}
		reply(w, 0, map[string]any{"list": list, "total": len(list)})
	})
	authed("/playlist/add-track", func(w http.ResponseWriter, r *http.Request) {
		var b struct {
			GUID   string   `json:"guid"`
			Tracks []string `json:"trackGUIDs"`
		}
		json.NewDecoder(r.Body).Decode(&b)
		if r.Method != http.MethodPost || b.GUID != "p1" {
			reply(w, 100001, nil)
			return
		}
		in = append(in, b.Tracks...)
		reply(w, 0, nil)
	})
	authed("/playlist/remove-track", func(w http.ResponseWriter, r *http.Request) {
		in = in[:1]
		reply(w, 0, nil)
	})
	s := httptest.NewTLSServer(mux)
	t.Cleanup(s.Close)
	return s
}

func TestLinkUseAndExpiry(t *testing.T) {
	ctx := context.Background()
	valid := true
	s := nas(t, &valid)
	file := filepath.Join(t.TempDir(), "private", "feiniu.json")
	m, err := NewManager(file)
	if err != nil {
		t.Fatal(err)
	}
	var ae *APIError
	if err := m.Login(ctx, s.URL, "me", "wrong", ""); !errors.As(err, &ae) || m.Linked() {
		t.Fatalf("wrong password: %v", err)
	}
	if err := m.Login(ctx, s.URL, "me", "pw", ""); err != nil {
		t.Fatal(err)
	}
	raw, _ := os.ReadFile(file)
	if fi, _ := os.Stat(file); fi.Mode().Perm() != 0o600 || strings.Contains(string(raw), pwHash) {
		t.Errorf("session file mode %v", fi.Mode())
	}
	if m, err = NewManager(file); err != nil || !m.Ready() {
		t.Fatalf("reload: %v", err)
	}
	if songs, n, err := m.Songs(ctx, 1, 200); err != nil || n != 3 || songs[0].Artists[0].Name != "甲" {
		t.Errorf("songs: %v %d %v", songs, n, err)
	}
	if s, err := m.Favorites(ctx); err != nil || len(s) != 2 || s[1].GUID != "f2" {
		t.Errorf("favourites: %v %v", s, err)
	}
	if p, err := m.Playlists(ctx); err != nil || len(p) != 1 || p[0] != (Playlist{GUID: "p1", Name: "测试", Tracks: 1}) {
		t.Errorf("playlists: %v %v", p, err)
	}
	if _, err := m.PlaylistSongs(ctx, "plugin://guess/今日"); !errors.Is(err, ErrForeignPlaylist) {
		t.Fatalf("plugin playlist opened as %v", err)
	}
	for _, x := range []struct{ on, changed bool }{{true, true}, {true, false}, {false, true}, {false, false}} {
		if changed, err := m.PutInPlaylist(ctx, "p1", "g1", x.on); err != nil || changed != x.changed {
			t.Errorf("put %v: %v %v", x, changed, err)
		}
	}
	if s, err := m.PlaylistSongs(ctx, "p1"); err != nil || len(s) != 1 || s[0].GUID != "g0" {
		t.Errorf("playlist: %v %v", s, err)
	}
	if l, err := m.Lyrics(ctx, "g0"); err != nil || l != "[00:01.00]y" {
		t.Errorf("lyrics %q %v", l, err)
	}
	resp, err := m.Open(ctx, "g0", "bytes=2-4")
	if err != nil {
		t.Fatal(err)
	}
	b, _ := io.ReadAll(resp.Body)
	resp.Body.Close()
	if string(b) != "234" || resp.StatusCode != 206 {
		t.Errorf("stream %q %d", b, resp.StatusCode)
	}
	if _, err := m.Cover(ctx, "../x", "600"); err == nil {
		t.Error("bad cover id accepted")
	}
	valid = false
	if _, err := m.Open(ctx, "g0", ""); !errors.Is(err, ErrAuth) || m.Ready() || !m.Status().Expired {
		t.Errorf("expired: %v", err)
	}
}

func TestChangedCertificateIsRefused(t *testing.T) {
	valid := true
	s := nas(t, &valid)
	c := newClient(s.URL, "tok", strings.Repeat("0", 64))
	if _, err := c.songs(context.Background(), 1, 1); !errors.Is(err, ErrCert) {
		t.Errorf("got %v", err)
	}
}

func TestBase(t *testing.T) {
	for in, want := range map[string]string{
		"10.0.0.2":             "https://10.0.0.2:5667",
		"http://10.0.0.2:5666": "http://10.0.0.2:5666",
		"http://10.0.0.2":      "http://10.0.0.2:80",
		"10.0.0.2:80":          "http://10.0.0.2:80",
		"http://10.0.0.2:80":   "http://10.0.0.2:80",
		"https://10.0.0.2:80":  "https://10.0.0.2:80",
		"https://nas":          "https://nas:443",
		"https://nas:8443/x":   "https://nas:8443",
		"fd00::1":              "https://[fd00::1]:5667",
		"https://[::1]:8443/x": "https://[::1]:8443",
		"https://[fd00::1]":    "https://[fd00::1]:443",
		"https://nas:70000":    "",
		"ftp://x":              "",
		"":                     "",
	} {
		if got, err := Base(in); got != want || (want == "") != (err != nil) {
			t.Errorf("%q -> %q %v", in, got, err)
		}
	}
}

func TestLoginUsesHTTPEntryAndStaysOnNAS(t *testing.T) {
	ctx := context.Background()
	valid := true
	music := nas(t, &valid)
	secure := httptest.NewTLSServer(music.Config.Handler)
	defer secure.Close()
	var unauthorizedEntryRequest atomic.Bool
	entry := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Method != http.MethodGet || r.URL.Path != apiPath+systemPath || len(r.Cookies()) != 0 || r.Header.Get("x-access-code") != "" {
			unauthorizedEntryRequest.Store(true)
		}
		http.Redirect(w, r, secure.URL+"/music", http.StatusMovedPermanently)
	}))
	defer entry.Close()
	manager, err := NewManager(filepath.Join(t.TempDir(), "feiniu.json"))
	if err != nil {
		t.Fatal(err)
	}
	if err := manager.Login(ctx, entry.URL, "me", "pw", ""); err != nil {
		t.Fatal(err)
	}
	if got := manager.Status().Base; got != secure.URL || unauthorizedEntryRequest.Load() {
		t.Fatalf("linked base = %q, credentials sent to HTTP = %v", got, unauthorizedEntryRequest.Load())
	}
	if manager.ses.Cert == "" {
		t.Fatal("HTTPS certificate was not pinned after the redirect")
	}
}

func TestHTTPMusicCanBeSuggestedAndLinkedExplicitly(t *testing.T) {
	ctx := context.Background()
	valid := true
	music := httptest.NewServer(nas(t, &valid).Config.Handler)
	defer music.Close()
	discovery := Discover(ctx, nil, music.URL)
	if len(discovery.Servers) != 0 || discovery.HTTP != music.URL {
		t.Fatalf("HTTP was not suggested separately: %+v", discovery)
	}
	manager, err := NewManager(filepath.Join(t.TempDir(), "feiniu.json"))
	if err != nil {
		t.Fatal(err)
	}
	if err := manager.Login(ctx, music.URL, "me", "pw", ""); err != nil {
		t.Fatal(err)
	}
	if got := manager.Status().Base; got != music.URL {
		t.Fatalf("linked base = %q, want %q", got, music.URL)
	}
}

func TestHTTPLoginOnlyAcceptsLocalAddresses(t *testing.T) {
	for address, want := range map[string]bool{
		"http://127.0.0.1:80": true, "http://192.168.1.10:80": true,
		"http://[fd00::1]:80": true, "http://[::ffff:10.0.0.2]:80": true,
		"http://192.0.2.10:80": false, "http://nas.example:80": false,
	} {
		if got := localHTTP(address); got != want {
			t.Errorf("%s: local = %v, want %v", address, got, want)
		}
	}
}

func TestLoginRejectsHTTPRedirectToAnotherHost(t *testing.T) {
	valid := true
	music := nas(t, &valid)
	secure := httptest.NewTLSServer(music.Config.Handler)
	defer secure.Close()
	destination, _ := url.Parse(secure.URL)
	destination.Host = "localhost:" + destination.Port()
	entry := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		http.Redirect(w, r, destination.String(), http.StatusFound)
	}))
	defer entry.Close()
	manager, err := NewManager(filepath.Join(t.TempDir(), "feiniu.json"))
	if err != nil {
		t.Fatal(err)
	}
	if err := manager.Login(context.Background(), entry.URL, "me", "pw", ""); err == nil || manager.Linked() {
		t.Fatalf("cross-host redirect should require entering the final address: %v", err)
	}
}
