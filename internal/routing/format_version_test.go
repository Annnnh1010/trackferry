package routing

import (
	"context"
	"log/slog"
	"path/filepath"
	"testing"

	"trackferry/internal/intent"
	"trackferry/internal/library"
	"trackferry/internal/store"
)

func TestVersionAndSungByRecognition(t *testing.T) {
	ctx := context.Background()
	st, err := store.Open(ctx, filepath.Join(t.TempDir(), "t.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer st.Close()
	rows := []store.TrackRow{
		{Path: "a/later_lry.flac", Title: "后来", Artist: "刘若英", Album: "我等你", DurationMS: 341000, Format: "flac", SampleRate: 44100, Bits: 16, Tagged: true},
		{Path: "a/later_lry.mp3", Title: "后来", Artist: "刘若英", Album: "我等你", DurationMS: 340500, Format: "mp3", Tagged: true},
		{Path: "a/later_live.flac", Title: "后来 (现场版)", Artist: "刘若英", Album: "演唱会", DurationMS: 360000, Format: "flac", SampleRate: 44100, Bits: 16, Tagged: true},
		{Path: "a/qingtian.flac", Title: "晴天", Artist: "周杰伦", Album: "叶惠美", DurationMS: 269000, Format: "flac", SampleRate: 44100, Bits: 16, Tagged: true},
		{Path: "a/qingtian.mp3", Title: "晴天", Artist: "周杰伦", Album: "叶惠美", DurationMS: 269000, Format: "mp3", Tagged: true},
	}
	if err := st.SaveTracks(ctx, 1, rows, nil); err != nil {
		t.Fatal(err)
	}
	lib := library.New(t.TempDir(), st, slog.New(slog.DiscardHandler))
	if err := lib.Load(ctx); err != nil {
		t.Fatal(err)
	}
	lib.SetFormatPrefs(library.FormatPrefs{Mode: library.FormatModeLossless})
	r := &Router{Library: lib, Log: slog.New(slog.DiscardHandler)}

	// 1. 「某某版本的」「某某的版本的」「某某演唱的」命中正确歌手且在无损优先下选 FLAC
	for _, q := range []string{"播放刘若英版本的后来", "播放刘若英的版本的后来", "播放刘若英演唱的后来"} {
		rt := r.Decide(ctx, intent.Parse(q), q)
		if rt.Decision != Local || rt.Path != "a/later_lry.flac" {
			t.Errorf("%q -> decision=%s path=%q, want local a/later_lry.flac", q, rt.Decision, rt.Path)
		}
	}

	// 2. 会转 MP3 的音箱强制选现成 MP3，不受无损设置影响
	rt := r.Decide(PreferMP3(ctx), intent.Parse("播放周杰伦演唱的晴天"), "播放周杰伦演唱的晴天")
	if rt.Decision != Local || rt.Path != "a/qingtian.mp3" {
		t.Fatalf("PreferMP3 speaker got decision=%s path=%q, want local a/qingtian.mp3", rt.Decision, rt.Path)
	}

	// 3. Readings 顺序：去掉「版本」后的歌手读法在整句字面歌名之前，字面歌名保持在最后
	rds := Readings(intent.Parse("播放张学友版本的吻别"))
	if len(rds) != 3 {
		t.Fatalf("Readings len = %d, want 3 (%+v)", len(rds), rds)
	}
	if rds[1].Artist != "张学友" || rds[1].Title != "吻别" {
		t.Fatalf("rds[1] = %+v, want artist=张学友 title=吻别", rds[1])
	}
	if rds[2].Title != "张学友版本的吻别" || rds[2].Artist != "" {
		t.Fatalf("rds[2] = %+v, want literal phrase last", rds[2])
	}

	// 4. 「现场版」不是歌手名，versionOf 必须返回空
	if got := versionOf("现场版"); got != "" {
		t.Fatalf("versionOf(现场版) = %q, want empty", got)
	}
}
