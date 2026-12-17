package lists

import (
	"context"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"sync/atomic"
	"testing"

	"trackferry/internal/library"
	"trackferry/internal/online"
	"trackferry/internal/store"
)

type sources map[string]bool

func (s sources) Enabled(n string) bool                      { return s[n] }
func (s sources) Dead(string, string, string) (string, bool) { return "", false }
func (s sources) Order() []string {
	var out []string
	for _, n := range []string{"kugou", "kuwo", "netease"} {
		if s[n] {
			out = append(out, n)
		}
	}
	return out
}

func service(t *testing.T, on sources) *Service {
	t.Helper()
	ctx := context.Background()
	st, err := store.Open(ctx, filepath.Join(t.TempDir(), "t.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { st.Close() })
	root := t.TempDir()
	if err := os.WriteFile(filepath.Join(root, "a.flac"), []byte("x"), 0o600); err != nil {
		t.Fatal(err)
	}
	if err := st.SaveTracks(ctx, 1, []store.TrackRow{{Path: "a.flac", GUID: "a", Title: "晴天", Artist: "周杰伦"}}, nil); err != nil {
		t.Fatal(err)
	}
	log := slog.New(slog.NewTextHandler(io.Discard, nil))
	lib := library.New(root, st, log)
	if err := lib.Load(ctx); err != nil {
		t.Fatal(err)
	}
	s := &Service{St: st, Lib: lib, Log: log, Online: on}
	if err := s.Start(ctx); err != nil {
		t.Fatal(err)
	}
	return s
}

type playlistLibrary struct {
	library.Server
	kind string
}

func (s playlistLibrary) Kind() string   { return s.kind }
func (s playlistLibrary) Name() string   { return s.kind }
func (s playlistLibrary) Prefix() string { return s.kind + ":" }
func (s playlistLibrary) Linked() bool   { return true }
func (s playlistLibrary) Ready() bool    { return true }

func (s playlistLibrary) Playlists(context.Context) ([]library.RemoteList, error) {
	return []library.RemoteList{{GUID: "same", Name: s.kind + " playlist"}}, nil
}

func (s playlistLibrary) PlaylistSongs(context.Context, string) ([]library.RemoteSong, error) {
	return nil, nil
}

func TestBrowsePlaylistsBySource(t *testing.T) {
	ctx := context.Background()
	s := service(t, nil)
	s.Lib.Servers = []library.Server{playlistLibrary{kind: library.KindFeiniu}, playlistLibrary{kind: library.KindJellyfin}}
	if err := s.St.SetSetting(ctx, library.SettingOrder, "feiniu,jellyfin"); err != nil {
		t.Fatal(err)
	}
	for _, source := range []string{"feiniu", "jellyfin"} {
		got, err := s.BrowsePlaylists(ctx, source)
		if err != nil || len(got) != 1 || got[0].ID != source+"~same" {
			t.Fatalf("%s: %+v, %v", source, got, err)
		}
		list, _, err := s.Playlist(ctx, got[0].ID)
		if err != nil || list.From != source {
			t.Fatalf("selected %s, got %+v, %v", source, list, err)
		}
	}
	s.home = HomeServer
	local, err := s.CreateLocal(ctx, "本地歌单")
	if err != nil || !local.Local {
		t.Fatalf("create local with server defaults: %+v, %v", local, err)
	}
	got, err := s.BrowsePlaylists(ctx, HomeLocal)
	if err != nil || len(got) != 1 || got[0].ID != local.ID {
		t.Fatalf("browse local with server defaults: %+v, %v", got, err)
	}
}

func TestFindChart(t *testing.T) {
	s := &Service{Online: sources{"kugou": true, "kuwo": true}}
	for _, c := range []struct{ name, platform, want string }{
		{"热歌榜", "", "kugou/hot"}, // the first in the order that has it
		{"热歌", "kuwo", "kuwo/hot"},
		{"TOP500榜", "kugou", "kugou/hot"},
		{"新歌榜", "qq", "qq/new"},
		{"原创榜", "", "netease/original"}, // only 网易云 has one
		{"畅销榜", "", "kuwo/sales"},
		{"流行指数榜", "", "qq/pop"},
	} {
		got, err := s.FindChart(c.name, c.platform)
		if err != nil || got.Platform+"/"+got.Key != c.want {
			t.Errorf("%s %s = %s/%s %v, want %s", c.platform, c.name, got.Platform, got.Key, err, c.want)
		}
	}
	if _, err := s.FindChart("摇滚榜", "kuwo"); err == nil {
		t.Error("a chart that is not there was found")
	}
}

func TestByName(t *testing.T) {
	s := service(t, sources{"kuwo": true})
	es := s.chartEntries(online.ChartSongs{Songs: []online.Saved{
		{Source: "qq", ID: "m1", Title: "晴天", Artist: "周杰伦"},     // the library has it
		{Source: "qq", ID: "m2", Title: "稻香", Artist: "周杰伦"},     // QQ plays nothing: by name
		{Source: "kuwo", ID: "9", Title: "七里香", Artist: "周杰伦"},   // kuwo is on
		{Source: "netease", ID: "5", Title: "夜曲", Artist: "周杰伦"}, // netease is off: by name
	}})
	if es[0].State != StateLibrary || es[1].State != StateOnline || !es[1].ByName || es[1].Key != online.NameKey("稻香", "周杰伦") {
		t.Fatalf("entries %+v %+v", es[0], es[1])
	}
	if es[2].ByName || es[2].Key != "kuwo:9" || !es[3].ByName {
		t.Fatalf("entries %+v %+v", es[2], es[3])
	}
	if c := Count(es); c != (Summary{Total: 4, Library: 1, Online: 3, ByName: 2}) {
		t.Fatalf("count %+v", c)
	}
	off := service(t, sources{})
	if e := off.chartEntries(online.ChartSongs{Songs: []online.Saved{{Source: "qq", ID: "m2", Title: "稻香"}}}); e[0].State != StateMissing {
		t.Fatalf("nothing on, yet %+v", e[0])
	}
}

func TestMirror(t *testing.T) {
	var fail atomic.Bool
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if fail.Load() {
			w.WriteHeader(http.StatusInternalServerError)
			return
		}
		r.ParseForm()
		switch r.URL.Path {
		case "/api/v6/playlist/detail":
			fmt.Fprint(w, `{"code":200,"playlist":{"id":123456,"name":"跑步","trackCount":3,"specialType":0,
				"tracks":[{"id":1,"name":"晴天","dt":269000,"ar":[{"name":"周杰伦"}],"al":{"name":"叶惠美"}},{"id":2,"name":"不在","dt":1000,"ar":[{"name":"某人"}],"al":{"name":""}}],
				"trackIds":[{"id":2},{"id":1},{"id":3}]}}`)
		case "/api/v3/song/detail":
			fmt.Fprint(w, `{"songs":[{"id":3,"name":"夜曲","dt":226000,"ar":[{"name":"周杰伦"}],"al":{"name":"十一月的萧邦"}}]}`)
		default:
			w.WriteHeader(http.StatusNotFound)
		}
	}))
	defer srv.Close()
	s := service(t, sources{"netease": true})
	s.Netease = &online.Netease{Client: srv.Client(), Base: srv.URL}
	var synced []map[string]any
	var syncFailed []map[string]any
	s.Event = func(kind string, data map[string]any) {
		if kind == "list.synced" {
			synced = append(synced, data)
		}
		if kind == "list.sync_failed" {
			syncFailed = append(syncFailed, data)
		}
	}
	ctx := context.Background()
	l, err := s.Follow(ctx, "https://music.163.com/#/playlist?id=123456")
	if err != nil {
		t.Fatal(err)
	}
	if !l.ReadOnly || l.Kind != "mirror" || l.Tracks != 3 || l.Library != 1 || !strings.HasPrefix(l.ID, "mirror:") {
		t.Fatalf("list %+v", l)
	}
	_, es, err := s.Playlist(ctx, l.ID)
	if err != nil || len(es) != 3 || es[0].Title != "不在" || es[1].State != StateLibrary || es[2].Key != "netease:3" {
		t.Fatalf("entries %v %+v", err, es)
	}
	if len(synced) != 1 || synced[0]["total"] != 3 || synced[0]["library"] != 1 {
		t.Fatalf("events %+v", synced)
	}
	// Read-only, by voice too.
	if _, err := s.Put(ctx, l.ID, Song{Track: 1}, true); !errors.Is(err, ErrMirror) {
		t.Fatalf("put: %v", err)
	}
	if _, _, err := s.PutNamed(ctx, Song{Track: 1}, "跑步", true); !errors.Is(err, ErrMirror) {
		t.Fatalf("put by name: %v", err)
	}
	if p, err := s.Find(ctx, "跑步"); err != nil || p.ID != l.ID {
		t.Fatalf("find %+v %v", p, err)
	}
	// One that can be changed wins over a mirror of the same name.
	mine, err := s.Create(ctx, "跑步")
	if err != nil {
		t.Fatal(err)
	}
	if p, _ := s.Find(ctx, "跑步"); p.ID != mine.ID {
		t.Fatalf("find picked %+v", p)
	}
	if p, err := s.FindMirror(ctx, "跑步", false); err != nil || p.ID != l.ID {
		t.Fatalf("find mirror %+v %v", p, err)
	}
	// A failed read keeps the copy and says why.
	fail.Store(true)
	if _, err := s.Sync(ctx, l.ID); err == nil {
		t.Fatal("sync did not fail")
	}
	if len(syncFailed) != 1 || syncFailed[0]["id"] != l.ID || syncFailed[0]["list"] != "跑步" {
		t.Fatalf("failed sync events = %+v", syncFailed)
	}
	ms, _ := s.Mirrors(ctx)
	if len(ms) != 1 || ms[0].Tracks != 3 || ms[0].SyncError == "" {
		t.Fatalf("after failure %+v", ms)
	}
	lacking, _ := s.Lacking(ctx)
	if len(lacking) != 2 || lacking[0].List != "跑步" {
		t.Fatalf("lacking %+v", lacking)
	}
	if err := s.Delete(ctx, l.ID); err != nil {
		t.Fatal(err)
	}
	if ms, _ := s.Mirrors(ctx); len(ms) != 0 {
		t.Fatal("still followed")
	}
}

func TestImport(t *testing.T) {
	s := service(t, sources{})
	ctx := context.Background()
	l, added, err := s.Import(ctx, "导入", []Song{{Title: "晴天", Artist: "周杰伦"}, {Title: "没有的歌", Artist: "谁"}, {}})
	if err != nil || added != 2 {
		t.Fatalf("import %d %v", added, err)
	}
	_, es, _ := s.Playlist(ctx, l.ID)
	if len(es) != 2 || es[0].State != StateLibrary || !strings.HasPrefix(es[0].Ref, "lib:") || es[1].State != StateMissing {
		t.Fatalf("entries %+v", es)
	}
	if _, _, err := s.SaveChart(ctx, "kuwo", "hot", ""); !errors.Is(err, ErrNoCharts) {
		t.Fatalf("save chart without charts: %v", err)
	}
}
