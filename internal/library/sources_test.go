package library

import (
	"context"
	"errors"
	"slices"
	"testing"

	"trackferry/internal/store"
)

func TestSourceSwitches(t *testing.T) {
	ctx := context.Background()
	l, _ := newLib(t, map[string][]byte{"a/甲 - 歌.mp3": id3("歌", "甲")})
	f := &fakeRemote{songs: nil}
	l.Servers = []Server{Feiniu{f}}

	// 从没设过：没连飞牛就读文件夹。
	if s := l.Sources(ctx); s.Feiniu || !s.Folder {
		t.Fatalf("default: %+v", s)
	}
	if err := l.Scan(ctx); err != nil || l.Size() != 1 {
		t.Fatal(err, l.Size())
	}

	// 两个都关：曲库空，但文件夹里读过的还在库里，再打开立刻回来。
	if err := l.SetFolder(ctx, false); err != nil {
		t.Fatal(err)
	}
	if err := l.Scan(ctx); err != nil || l.Size() != 0 {
		t.Fatal("off must empty the library", err, l.Size())
	}
	if err := l.Load(ctx); err != nil || l.Size() != 0 {
		t.Fatal("off must survive a reload", err, l.Size())
	}
	var rule ErrSourceRule
	if err := l.SetFeiniu(ctx, true); !errors.As(err, &rule) {
		t.Fatal("飞牛 cannot be on while not linked", err)
	}
	if err := l.SetFolder(ctx, true); err != nil {
		t.Fatal(err)
	}
	if err := l.Load(ctx); err != nil || l.Size() != 1 {
		t.Fatal("back on", err, l.Size())
	}

	// 连上飞牛：飞牛加进来排在文件夹后面，两个同时开。
	f.linked = true
	if err := l.Linked(ctx, KindFeiniu); err != nil {
		t.Fatal(err)
	}
	if s := l.Sources(ctx); !s.Feiniu || !s.Folder || !slices.Equal(s.Order, []string{SourceFiles, KindFeiniu}) {
		t.Fatalf("linked: %+v", s)
	}
	// 关掉飞牛（账号还连着）：只剩文件夹。
	if err := l.SetFeiniu(ctx, false); err != nil {
		t.Fatal(err)
	}
	if s := l.Sources(ctx); s.Feiniu || !s.Folder || !s.Linked {
		t.Fatalf("feiniu off: %+v", s)
	}
	// 再开飞牛，然后把它排到前面。
	if err := l.SetFeiniu(ctx, true); err != nil {
		t.Fatal(err)
	}
	if err := l.SetOrder(ctx, []string{KindFeiniu, SourceFiles}); err != nil {
		t.Fatal(err)
	}
	if s := l.Sources(ctx); s.Server != KindFeiniu || !slices.Equal(s.Order, []string{KindFeiniu, SourceFiles}) {
		t.Fatalf("reordered: %+v", s)
	}
	if err := l.SetOrder(ctx, []string{KindFeiniu}); !errors.As(err, &rule) {
		t.Fatal("an order missing a source on must be refused", err)
	}

	// 应用包：文件夹永远不能开。
	f.linked = false
	l.FolderBlock = func() string { return FolderPackaged }
	if s := l.Sources(ctx); s.Folder || s.FolderAllowed || s.FolderWhy != FolderPackaged {
		t.Fatalf("packaged: %+v", s)
	}
	if err := l.SetFolder(ctx, true); !errors.As(err, &rule) {
		t.Fatal("packaged must refuse the folder", err)
	}
}

func TestFolderCheck(t *testing.T) {
	dir := t.TempDir()
	t.Setenv("TRACKFERRY_DOCKER", "")
	if got := FolderCheck(dir, true)(); got != FolderPackaged {
		t.Fatalf("packaged: %q", got)
	}
	if !InDocker() {
		if got := FolderCheck(dir, false)(); got != FolderNotDocker {
			t.Fatalf("bare binary: %q", got)
		}
	}
	t.Setenv("TRACKFERRY_DOCKER", "1")
	if got := FolderCheck(dir+"/nope", false)(); got != FolderMissing {
		t.Fatalf("docker, no dir: %q", got)
	}
	if got := FolderCheck(dir, true)(); got != FolderPackaged {
		t.Fatalf("packaged wins: %q", got)
	}

	info := "36 35 98:0 / / rw - overlay overlay rw\n" +
		"40 36 0:44 /vol1/1000/Music /music ro - ext4 /dev/sda1 ro\n" +
		"41 36 0:45 /vol2/Live /music2/现场 ro - ext4 /dev/sdb1 ro\n"
	for path, want := range map[string]bool{"/music": true, "/music/": true, "/music2": true, "/mus": false, "/data": false} {
		if got := mountedIn(info, path); got != want {
			t.Errorf("%s: %v", path, got)
		}
	}
}

func TestFindNamed(t *testing.T) {
	ctx := context.Background()
	l, _ := newLib(t, map[string][]byte{"a/甲 - 歌.mp3": id3("歌", "陈奕迅"), "b/乙 - 曲.mp3": id3("曲", "陈绮贞"), "c/丙.mp3": id3("丙", "林俊杰")})
	if err := l.Scan(ctx); err != nil {
		t.Fatal(err)
	}
	artists, albums := l.FindNamed("陈", 10)
	if len(artists) != 2 || albums == nil {
		t.Fatalf("陈: %+v %+v", artists, albums)
	}
	if artists, _ := l.FindNamed("陈 迅", 10); len(artists) != 1 || artists[0].Name != "陈奕迅" {
		t.Fatalf("every word must hold: %+v", artists)
	}
	if artists, _ := l.FindNamed("  ", 10); len(artists) != 0 {
		t.Fatal("blank finds nothing")
	}
}

// fakeServer is a server other than 飞牛音乐, with a fixed list of songs.
type fakeServer struct {
	Server
	linked bool
	titles []string
}

func (*fakeServer) Kind() string   { return KindNavidrome }
func (*fakeServer) Name() string   { return "Navidrome" }
func (*fakeServer) Prefix() string { return "nd:" }
func (f *fakeServer) Linked() bool { return f.linked }
func (f *fakeServer) Rows(_ context.Context, page, _ int) ([]Row, int, error) {
	if page > 1 {
		return nil, -1, nil
	}
	var out []Row
	for i, t := range f.titles {
		id := string(rune('a' + i))
		out = append(out, Row{Track: store.TrackRow{Path: "nd:" + id, GUID: id, Title: t, Artist: "乙", Format: "flac", Tagged: true, DurationMS: 200000}})
	}
	return out, -1, nil
}

func TestSwitchServers(t *testing.T) {
	ctx := context.Background()
	l, _ := newLib(t, nil)
	f := &fakeRemote{linked: true}
	f.songs = append(f.songs, song(1, "飞牛的歌", "甲", "/vol1/1000/音乐/x.flac"))
	f.total = 1
	nd := &fakeServer{titles: []string{"一", "二"}}
	l.Servers = []Server{Feiniu{f}, nd}
	if err := l.Linked(ctx, KindFeiniu); err != nil {
		t.Fatal(err)
	}
	if err := l.Scan(ctx); err != nil || l.Size() != 1 {
		t.Fatal(err, l.Size())
	}
	first, _ := l.ByPath("fn:g1")

	if err := l.SetServer(ctx, KindNavidrome, true); err == nil {
		t.Fatal("a server not linked cannot be switched on")
	}
	nd.linked = true
	if err := l.Linked(ctx, KindNavidrome); err != nil {
		t.Fatal(err)
	}
	if s := l.Sources(ctx); s.Server != KindFeiniu || !slices.Equal(s.Order, []string{KindFeiniu, KindNavidrome}) {
		t.Fatalf("%+v", s)
	}
	if err := l.Scan(ctx); err != nil || l.Size() != 3 {
		t.Fatal("both servers play:", err, l.Size())
	}
	if p := l.Status().Last.Parts; len(p) != 2 || p[0].Total != 1 || p[1].Total != 2 {
		t.Fatalf("one report per server: %+v", p)
	}

	// 飞牛 off: its songs hide; on again, they come back with the IDs they had.
	if err := l.SetFeiniu(ctx, false); err != nil {
		t.Fatal(err)
	}
	if err := l.Scan(ctx); err != nil || l.Size() != 2 {
		t.Fatal(err, l.Size())
	}
	if _, ok := l.ByPath("fn:g1"); ok {
		t.Fatal("飞牛's songs hide while it is off")
	}
	if err := l.SetFeiniu(ctx, true); err != nil {
		t.Fatal(err)
	}
	if err := l.Scan(ctx); err != nil || l.Size() != 3 {
		t.Fatal(err, l.Size())
	}
	if again, ok := l.ByPath("fn:g1"); !ok || again.ID != first.ID {
		t.Fatal("a song must keep its ID across a switch", first.ID, again.ID)
	}

	// Logging Navidrome out drops its songs at the next scan.
	nd.linked = false
	if err := l.Scan(ctx); err != nil {
		t.Fatal(err)
	}
	rows, _ := l.st.Tracks(ctx)
	for _, r := range rows {
		if r.GUID != "" && r.Path[:3] == "nd:" {
			t.Fatal("songs of a server logged out must go", r.Path)
		}
	}
}

// A song two sources hold shows once, from the source first in the order; the other copy
// finds it, and is there to play from.
func TestTwins(t *testing.T) {
	ctx := context.Background()
	l, _ := newLib(t, nil)
	f := &fakeRemote{linked: true, total: 2}
	f.songs = append(f.songs, song(1, "一", "乙", "/vol1/1000/音乐/x.flac"), song(2, "飞牛独有", "乙", "/vol1/1000/音乐/x.flac"))
	f.songs[0].Duration = 201000 // within the gap of Navidrome's 200 s
	nd := &fakeServer{titles: []string{"一", "二"}, linked: true}
	l.Servers = []Server{Feiniu{f}, nd}
	if err := l.Linked(ctx, KindNavidrome); err != nil {
		t.Fatal(err)
	}
	if err := l.Linked(ctx, KindFeiniu); err != nil {
		t.Fatal(err)
	}
	if err := l.Scan(ctx); err != nil || l.Size() != 3 {
		t.Fatal(err, l.Size())
	}
	shown, ok := l.ByPath("nd:a")
	if !ok || shown.Path != "nd:a" {
		t.Fatalf("Navidrome is first: %+v", shown)
	}
	twin, ok := l.ByPath("fn:g1")
	if !ok || twin.ID != shown.ID {
		t.Fatalf("the twin finds the copy shown: %+v", twin)
	}
	if c := l.Copies(shown.ID); len(c) != 2 || c[1].Path != "fn:g1" {
		t.Fatalf("copies: %+v", c)
	}
	if err := l.SetOrder(ctx, []string{KindFeiniu, KindNavidrome}); err != nil {
		t.Fatal(err)
	}
	if err := l.Scan(ctx); err != nil {
		t.Fatal(err)
	}
	if s, _ := l.ByPath("nd:a"); s.Path != "fn:g1" {
		t.Fatalf("飞牛 first now: %+v", s)
	}
	// A length unknown is no match: a live version must not hide behind it.
	if sameLength(0, 200000) || sameLength(200000, 0) || !sameLength(200000, 201000) {
		t.Fatal("unknown length paired")
	}
}

// pagedServer says nothing of its size and gives at most per songs a page, fewer than asked.
type pagedServer struct {
	fakeServer
	per    int
	repeat bool // ignores the offset: every page is the first
}

func (p *pagedServer) Rows(_ context.Context, page, _ int) ([]Row, int, error) {
	if p.repeat {
		page = 1
	}
	var out []Row
	for i, t := range p.titles {
		if i/p.per+1 != page {
			continue
		}
		id := string(rune('a' + i))
		out = append(out, Row{Track: store.TrackRow{Path: "nd:" + id, GUID: id, Title: t, Artist: "乙", Format: "flac", Tagged: true}})
	}
	return out, -1, nil
}

func TestUnknownSizePagesToTheEnd(t *testing.T) {
	ctx := context.Background()
	l, _ := newLib(t, nil)
	nd := &pagedServer{fakeServer: fakeServer{linked: true, titles: []string{"一", "二", "三", "四", "五"}}, per: 2}
	l.Servers = []Server{nd}
	if err := l.Linked(ctx, KindNavidrome); err != nil {
		t.Fatal(err)
	}
	if err := l.Scan(ctx); err != nil || l.Size() != 5 {
		t.Fatal("short pages are not the end:", err, l.Size())
	}
	failed := func(err error) bool {
		if err != nil {
			return true
		}
		for _, p := range l.Status().Last.Parts {
			if p.Error != "" {
				return true
			}
		}
		return l.Status().Last.Error != ""
	}
	nd.repeat = true
	if err := l.Scan(ctx); !failed(err) || l.Size() != 5 {
		t.Fatal("a server giving the same page over and over must delete nothing:", err, l.Size())
	}
	nd.repeat, nd.titles = false, nil
	if err := l.Scan(ctx); !failed(err) || l.Size() != 5 {
		t.Fatal("an empty answer must delete nothing:", err, l.Size())
	}
}
