package mediasrv

import (
	"context"
	"encoding/json"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"testing"
)

const secret = "s3cret-pass"

// fakeNavidrome answers the few Subsonic calls the library makes.
func fakeNavidrome(t *testing.T, starred *[]string) *httptest.Server {
	var mu sync.Mutex
	ok := func(w http.ResponseWriter, body map[string]any) {
		body["status"], body["version"], body["type"], body["serverVersion"] = "ok", "1.16.1", "navidrome", "0.55.0"
		json.NewEncoder(w).Encode(map[string]any{"subsonic-response": body})
	}
	return httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		q := r.URL.Query()
		if q.Get("p") != "" || q.Get("t") == "" || q.Get("s") == "" {
			t.Errorf("signed in without a token: %v", r.URL.Path)
		}
		switch strings.TrimSuffix(strings.TrimPrefix(r.URL.Path, "/rest/"), ".view") {
		case "ping", "getScanStatus":
			ok(w, map[string]any{"scanStatus": map[string]any{"count": 3}})
		case "search3":
			songs := []map[string]any{
				{"id": "a", "title": "晴天", "artist": "周杰伦", "album": "叶惠美", "albumId": "al1", "coverArt": "al-al1", "duration": 269, "suffix": "flac", "samplingRate": 44100, "bitDepth": 16, "starred": "2024-01-01T00:00:00Z", "created": "2023-05-01T10:00:00Z"},
				{"id": "b", "title": "无损", "artist": "某人", "suffix": "ape"},
				{"id": "c", "title": "七里香", "artist": "周杰伦", "suffix": "mp3", "duration": 299},
			}
			if q.Get("songOffset") != "0" {
				songs = nil
			}
			ok(w, map[string]any{"searchResult3": map[string]any{"song": songs}})
		case "star", "unstar":
			mu.Lock()
			*starred = append(*starred, r.URL.Path+":"+q.Get("id"))
			mu.Unlock()
			ok(w, map[string]any{})
		case "stream":
			if q.Get("format") == "raw" && q.Get("id") == "refused" {
				ok(w, map[string]any{"status": "failed"})
				return
			}
			w.Header().Set("Content-Type", "audio/flac")
			io.WriteString(w, "fLaC")
		default:
			http.NotFound(w, r)
		}
	}))
}

func TestNavidrome(t *testing.T) {
	ctx := context.Background()
	var starred []string
	srv := fakeNavidrome(t, &starred)
	defer srv.Close()
	dir := t.TempDir()
	n, err := NewNavidrome(dir)
	if err != nil || n.Linked() {
		t.Fatal(err, n.Linked())
	}
	rep := n.Login(ctx, srv.URL+"/rest/", "me", secret)
	if !rep.OK || len(rep.Steps) != 4 || !n.Linked() {
		t.Fatalf("login: %+v", rep)
	}
	raw, _ := os.ReadFile(filepath.Join(dir, "navidrome.json"))
	if strings.Contains(string(raw), secret) {
		t.Fatal("the password must not be kept")
	}
	if fi, _ := os.Stat(filepath.Join(dir, "navidrome.json")); fi.Mode().Perm() != 0o600 {
		t.Fatal("the account file must be private", fi.Mode())
	}

	// A restart reads the account back.
	n2, _ := NewNavidrome(dir)
	rows, total, err := n2.Rows(ctx, 1, 200)
	if err != nil || total != -1 || len(rows) != 3 {
		t.Fatal(err, total, len(rows))
	}
	a := rows[0].Track
	if a.Path != "nd:a" || a.GUID != "a" || a.Format != "flac" || !a.Favorite || a.Cover != "nd:al-al1" || a.AlbumID != "nd:al1" || a.DurationMS != 269000 || a.AddedMS == 0 {
		t.Fatalf("row: %+v", a)
	}
	if rows[1].Skip != "format" || rows[2].Skip != "" {
		t.Fatalf("skips: %+v", rows)
	}

	if err := n2.Favorite(ctx, "c", true); err != nil || len(starred) != 1 || !strings.Contains(starred[0], "star.view:c") {
		t.Fatal(err, starred)
	}
	resp, err := n2.Open(ctx, "a", "bytes=0-")
	if err != nil {
		t.Fatal(err)
	}
	resp.Body.Close()
	if _, err := n2.Open(ctx, "refused", ""); err != ErrRefused {
		t.Fatal("a reply in words is not audio:", err)
	}

	if err := n2.Logout(ctx); err != nil || n2.Linked() {
		t.Fatal(err)
	}
	if _, err := os.Stat(filepath.Join(dir, "navidrome.json")); !os.IsNotExist(err) {
		t.Fatal("logout must drop the account file")
	}
}

func TestNavidromeWrongPassword(t *testing.T) {
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		io.WriteString(w, `{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":40,"message":"Wrong username or password"}}}`)
	}))
	defer srv.Close()
	n, _ := NewNavidrome(t.TempDir())
	rep := n.Login(context.Background(), srv.URL, "me", "bad")
	if rep.OK || n.Linked() || rep.Error != ErrSignIn.Error() {
		t.Fatalf("%+v", rep)
	}
}

// fakeJellyfin answers as Jellyfin (emby false) or Emby would.
type fakeJellyfin struct {
	emby  bool
	solo  bool // one user besides a disabled one
	calls []string
	mu    sync.Mutex
}

func (f *fakeJellyfin) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	f.mu.Lock()
	f.calls = append(f.calls, r.Method+" "+r.URL.Path)
	f.mu.Unlock()
	authed := r.Header.Get("Authorization")
	if f.emby {
		authed = r.Header.Get("X-Emby-Token")
	}
	product := "Jellyfin Server"
	if f.emby {
		product = "Emby Server"
	}
	switch {
	case r.URL.Path == "/System/Info/Public":
		json.NewEncoder(w).Encode(map[string]any{"ServerName": "家里", "Version": "10.10.3", "ProductName": product, "Id": "x"})
		return
	case r.URL.Path == "/Users/AuthenticateByName":
		var in map[string]string
		json.NewDecoder(r.Body).Decode(&in)
		if in["Pw"] != secret {
			w.WriteHeader(http.StatusUnauthorized)
			return
		}
		json.NewEncoder(w).Encode(map[string]any{"AccessToken": "tok123", "User": map[string]any{"Id": "u1", "Name": in["Username"]}})
		return
	}
	if !strings.Contains(authed, "tok123") && !strings.Contains(authed, "key999") {
		w.WriteHeader(http.StatusUnauthorized)
		return
	}
	switch {
	case r.URL.Path == "/Users":
		users := []map[string]any{{"Id": "u1", "Name": "me"}, {"Id": "u2", "Name": "kid"}, {"Id": "u3", "Name": "old", "Policy": map[string]any{"IsDisabled": true}}}
		if f.solo {
			users = append(users[:1], users[2])
		}
		json.NewEncoder(w).Encode(users)
	case r.URL.Path == "/Sessions/Logout":
		io.WriteString(w, "")
	case r.URL.Path == "/Items" || r.URL.Path == "/Users/u1/Items":
		if f.emby != (r.URL.Path == "/Users/u1/Items") {
			w.WriteHeader(http.StatusNotFound)
			return
		}
		all := []map[string]any{
			{"Id": "s1", "Name": "晴天", "Type": "Audio", "Artists": []string{"周杰伦"}, "Album": "叶惠美", "AlbumId": "al1", "AlbumPrimaryImageTag": "t", "RunTimeTicks": 2_690_000_000, "Path": "/music/晴天.flac", "DateCreated": "2023-05-01T10:00:00.0000000Z",
				"UserData": map[string]any{"IsFavorite": true}, "MediaSources": []map[string]any{{"Container": "flac", "Size": 30000000, "MediaStreams": []map[string]any{{"Type": "Audio", "Codec": "flac", "SampleRate": 96000, "BitDepth": 24}}}}},
			{"Id": "s2", "Name": "苹果", "Type": "Audio", "Path": "/music/a.m4a", "MediaSources": []map[string]any{{"Container": "mov,mp4,m4a", "MediaStreams": []map[string]any{{"Type": "Audio", "Codec": "alac"}}}}},
			{"Id": "s3", "Name": "环绕", "Type": "Audio", "Path": "/music/b.dts", "MediaSources": []map[string]any{{"Container": "dts", "MediaStreams": []map[string]any{{"Type": "Audio", "Codec": "dts"}}}}},
		}
		if r.URL.Query().Get("Limit") == "0" {
			all = nil
		}
		json.NewEncoder(w).Encode(map[string]any{"Items": all, "TotalRecordCount": 3})
	case strings.HasPrefix(r.URL.Path, "/UserFavoriteItems/"):
		w.WriteHeader(http.StatusNotFound) // an older Jellyfin
	case strings.HasPrefix(r.URL.Path, "/Users/u1/FavoriteItems/"):
		if f.emby && r.Method == http.MethodDelete {
			w.WriteHeader(http.StatusMethodNotAllowed)
			return
		}
		io.WriteString(w, "{}")
	case strings.HasPrefix(r.URL.Path, "/Audio/") && strings.HasSuffix(r.URL.Path, "/stream"):
		w.Header().Set("Content-Type", "audio/flac")
		io.WriteString(w, "fLaC")
	default:
		w.WriteHeader(http.StatusNotFound)
	}
}

func TestJellyfin(t *testing.T) {
	ctx := context.Background()
	f := &fakeJellyfin{}
	srv := httptest.NewServer(f)
	defer srv.Close()
	dir := t.TempDir()
	j, _ := NewJellyfin(dir, "test")
	if rep := j.Login(ctx, srv.URL, "me", "wrong"); rep.OK || rep.Error != ErrSignIn.Error() {
		t.Fatalf("%+v", rep)
	}
	rep := j.Login(ctx, srv.URL, "me", secret)
	if !rep.OK || len(rep.Steps) != 4 || rep.Steps[3].Detail != "3 首" {
		t.Fatalf("%+v", rep)
	}
	raw, _ := os.ReadFile(filepath.Join(dir, "jellyfin.json"))
	if strings.Contains(string(raw), secret) || !strings.Contains(string(raw), "tok123") {
		t.Fatal("keep the token, never the password")
	}
	rows, total, err := j.Rows(ctx, 1, 200)
	if err != nil || total != 3 || len(rows) != 3 {
		t.Fatal(err, total, len(rows))
	}
	a := rows[0].Track
	if a.Path != "jf:s1" || a.Format != "flac" || a.SampleRate != 96000 || a.Bits != 24 || !a.Favorite || a.Cover != "jf:al1" || a.DurationMS != 269000 || a.Artist != "周杰伦" {
		t.Fatalf("row: %+v", a)
	}
	if rows[1].Track.Format != "alac" || rows[2].Skip != "dts" {
		t.Fatalf("rows: %+v", rows)
	}
	if err := j.Favorite(ctx, "s1", false); err != nil {
		t.Fatal("an older Jellyfin takes the old path:", err)
	}
	resp, err := j.Open(ctx, "s1", "")
	if err != nil {
		t.Fatal(err)
	}
	resp.Body.Close()

	// The Emby card refuses a Jellyfin server, and the other way round.
	e, _ := NewEmby(t.TempDir(), "test")
	if rep := e.Login(ctx, srv.URL, "me", secret); rep.OK || !strings.Contains(rep.Error, "Jellyfin") {
		t.Fatalf("%+v", rep)
	}
}

func TestEmby(t *testing.T) {
	ctx := context.Background()
	f := &fakeJellyfin{emby: true}
	srv := httptest.NewServer(f)
	defer srv.Close()
	e, _ := NewEmby(t.TempDir(), "test")
	if rep := e.Login(ctx, srv.URL, "me", secret); !rep.OK {
		t.Fatalf("%+v", rep)
	}
	rows, _, err := e.Rows(ctx, 1, 200)
	if err != nil || len(rows) != 3 || rows[0].Track.Path != "em:s1" {
		t.Fatal(err, rows)
	}
	if err := e.Favorite(ctx, "s1", false); err != nil {
		t.Fatal("Emby without DELETE takes POST …/Delete:", err)
	}
	if !strings.Contains(strings.Join(f.calls, "\n"), "POST /Users/u1/FavoriteItems/s1/Delete") {
		t.Fatal(f.calls)
	}
	if text, err := e.Lyrics(ctx, "s1"); err != nil || text != "" {
		t.Fatal(text, err)
	}
}

func TestJellyfinKey(t *testing.T) {
	ctx := context.Background()
	f := &fakeJellyfin{}
	srv := httptest.NewServer(f)
	defer srv.Close()
	dir := t.TempDir()
	j, _ := NewJellyfin(dir, "test")
	if rep := j.LoginKey(ctx, srv.URL, "me", "nope"); rep.OK || rep.Error != ErrKey.Error() {
		t.Fatalf("a wrong key: %+v", rep)
	}
	if rep := j.LoginKey(ctx, srv.URL, "", "key999"); rep.OK || !strings.Contains(rep.Error, "2 个用户") {
		t.Fatalf("two users and none named: %+v", rep)
	}
	if rep := j.LoginKey(ctx, srv.URL, "nobody", "key999"); rep.OK || !strings.Contains(rep.Error, "nobody") {
		t.Fatalf("%+v", rep)
	}
	rep := j.LoginKey(ctx, srv.URL, "ME", "key999")
	if !rep.OK || rep.View == nil || !rep.View.Key || rep.View.User != "me" {
		t.Fatalf("%+v", rep)
	}
	if rows, _, err := j.Rows(ctx, 1, 200); err != nil || len(rows) != 3 {
		t.Fatal(err, len(rows))
	}
	if err := j.Logout(ctx); err != nil {
		t.Fatal(err)
	}
	if strings.Contains(strings.Join(f.calls, "\n"), "/Sessions/Logout") {
		t.Fatal("unlinking must not end the sessions an API key stands for")
	}
	// One user that may sign in, beside a disabled one: no name is needed.
	f.solo = true
	if rep := j.LoginKey(ctx, srv.URL, "", "key999"); !rep.OK || rep.View.User != "me" {
		t.Fatalf("the one enabled user: %+v", rep)
	}
}
