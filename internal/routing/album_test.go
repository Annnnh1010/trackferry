package routing

import (
	"context"
	"log/slog"
	"path/filepath"
	"slices"
	"strings"
	"testing"
	"time"

	"trackferry/internal/intent"
	"trackferry/internal/library"
	"trackferry/internal/lists"
	"trackferry/internal/store"
)

func TestAlbums(t *testing.T) {
	ctx, log := context.Background(), slog.New(slog.DiscardHandler)
	st, err := store.Open(ctx, filepath.Join(t.TempDir(), "t.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer st.Close()
	row := func(p, title, artist, album, id string) store.TrackRow {
		return store.TrackRow{Path: p, Title: title, Artist: artist, Album: album, AlbumID: id, GUID: p, DurationMS: 200000, Tagged: true}
	}
	if err := st.SaveTracks(ctx, 1, []store.TrackRow{
		row("1", "爱在西元前", "周杰伦", "范特西", "f"), row("2", "简单爱", "周杰伦", "范特西", "f"), row("3", "双截棍", "周杰伦", "范特西 (豪华版)", "g"),
		row("4", "翻唱", "别人", "范特西", "h"), row("5", "叶子", "阿桑", "受了点伤", "i"), row("6", "散歌", "阿桑", "", ""),
	}, nil); err != nil {
		t.Fatal(err)
	}
	lib := library.New("", st, log)
	if err := lib.Load(ctx); err != nil {
		t.Fatal(err)
	}
	r := &Router{Library: lib, Log: log}
	ask := func(q string, track int64) *Route {
		c := ctx
		if track != 0 {
			c = After(ctx, Previous{Title: "x", Track: track})
		}
		return r.Decide(c, intent.Parse(q), q)
	}
	for q, want := range map[string]string{"播放专辑范特西": "范特西", "播放周杰伦的专辑范特西": "范特西", "播放受了点伤这张专辑": "受了点伤", "播放受了点上专辑": "受了点伤", "播放范特西的专辑": "范特西"} {
		if rt := ask(q, 0); rt.Decision != Local || rt.List != "专辑“"+want+"”" || len(rt.Queue()) == 0 || rt.Queue()[0] != rt.TrackID {
			t.Errorf("%s: %+v", q, rt)
		}
	}
	if rt := ask("播放周杰伦的范特西专辑", 0); len(rt.Queue()) != 2 || rt.Artist != "周杰伦" {
		t.Errorf("%+v", rt)
	}
	loose := lib.Song("散歌", "", "散歌").Matches[0].ID
	leaf := lib.Song("叶子", "", "叶子").Matches[0].ID
	if rt := ask("播放这张专辑", leaf); rt.List != "专辑“受了点伤”" {
		t.Errorf("%+v", rt)
	}
	for q, c := range map[string]struct {
		track int64
		why   string
	}{"播放这张专辑": {0, "不知道"}, "播放这首歌的专辑": {loose, "没有专辑信息"}, "播放不存在的东西专辑": {0, "曲库里没有专辑"}} {
		if rt := ask(q, c.track); rt.Decision != Native || !strings.Contains(rt.Reason, c.why) {
			t.Errorf("%s: %+v", q, rt)
		}
	}
}

func TestAlbumProgressAndRules(t *testing.T) {
	ctx, log := context.Background(), slog.New(slog.DiscardHandler)
	st, err := store.Open(ctx, filepath.Join(t.TempDir(), "t.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer st.Close()
	row := func(p, title string) store.TrackRow {
		return store.TrackRow{Path: p, Title: title, Artist: "示例讲书人", Album: "示例历史", AlbumID: "hist", GUID: p, DurationMS: 180000, Tagged: true}
	}
	if err := st.SaveTracks(ctx, 1, []store.TrackRow{
		row("03.m4a", "第3集 战国"),
		row("01.m4a", "第1集 华夏"),
		row("02.m4a", "第2集 春秋"),
	}, nil); err != nil {
		t.Fatal(err)
	}
	lib := library.New("", st, log)
	if err := lib.Load(ctx); err != nil {
		t.Fatal(err)
	}
	shelf := &lists.Service{Lib: lib, St: st, Log: log}
	r := &Router{Library: lib, Lists: shelf, Log: log}
	key := lists.AlbumKey("hist")
	if err := shelf.SetPlaylistListening(ctx, key, lists.Listening{Ordered: true, Remember: true, ByTitle: true}); err != nil {
		t.Fatal(err)
	}
	_, es, err := shelf.Playlist(ctx, key)
	if err != nil || len(es) != 3 {
		t.Fatalf("playlist: %v %d", err, len(es))
	}
	now := time.Now().UnixMilli()
	// 记住第 2 集的 16 秒位置，语音再次点播专辑应从第 2 集继续，并保留 PlaylistID 和 Ordered。
	if err := shelf.RecordPlaylistProgress(ctx, key, store.PlaylistProgress{
		TrackID: es[1].Track.ID, Position: 16000, SessionMS: now - 100, SampleMS: now,
	}); err != nil {
		t.Fatal(err)
	}
	rt := r.Decide(ctx, intent.Parse("播放专辑示例历史"), "播放专辑示例历史")
	if rt.Decision != Local || rt.PlaylistID != key || !rt.Ordered {
		t.Fatalf("unexpected route scope: %+v", rt)
	}
	if rt.TrackID != es[1].Track.ID || rt.PositionMS != 16000 {
		t.Fatalf("did not resume album track: got track=%d pos=%d want track=%d pos=16000", rt.TrackID, rt.PositionMS, es[1].Track.ID)
	}
	wantOrder := []int64{es[0].Track.ID, es[1].Track.ID, es[2].Track.ID}
	if !slices.Equal(rt.Order(), wantOrder) || rt.Queue()[0] != es[1].Track.ID {
		t.Fatalf("order=%v queue=%v want=%v", rt.Order(), rt.Queue(), wantOrder)
	}
	// 第 2 集播完后，再次语音点播应从第 3 集开头继续。
	if err := shelf.RecordPlaylistProgress(ctx, key, store.PlaylistProgress{
		TrackID: es[1].Track.ID, Position: 180000, Finished: true, SessionMS: now, SampleMS: now + 10,
	}); err != nil {
		t.Fatal(err)
	}
	rt = r.Decide(ctx, intent.Parse("播放示例历史专辑"), "播放示例历史专辑")
	if rt.TrackID != es[2].Track.ID || rt.PositionMS != 0 {
		t.Fatalf("did not advance to next episode: track=%d pos=%d want=%d", rt.TrackID, rt.PositionMS, es[2].Track.ID)
	}
	// 按顺序放一次：最后一集读不到就说读不到，不绕回第 1 集。
	r.Openable = func(p string) bool { return p != es[2].Track.Path }
	if rt = r.Decide(ctx, intent.Parse("播放示例历史专辑"), "播放示例历史专辑"); rt.Decision == Local {
		t.Fatalf("wrapped to the first episode: %+v", rt)
	}
}
