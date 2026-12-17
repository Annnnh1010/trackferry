package library

import (
	"context"
	"path/filepath"
	"testing"

	"trackferry/internal/store"
)

func TestFormatCategoryAndOrder(t *testing.T) {
	cases := []struct {
		row  store.TrackRow
		want string
	}{
		{store.TrackRow{Format: "mp3"}, FormatMP3},
		{store.TrackRow{Format: "flac", SampleRate: 44100, Bits: 16}, FormatLossless},
		{store.TrackRow{Format: "wav", SampleRate: 48000, Bits: 16}, FormatLossless},
		{store.TrackRow{Format: "alac", SampleRate: 48000, Bits: 16}, FormatLossless},
		{store.TrackRow{Format: "flac", SampleRate: 96000, Bits: 16}, FormatHiRes},
		{store.TrackRow{Format: "flac", SampleRate: 44100, Bits: 24}, FormatHiRes},
		{store.TrackRow{Format: "alac", SampleRate: 96000, Bits: 24}, FormatHiRes},
		{store.TrackRow{Format: "m4a"}, FormatAACOGG},
		{store.TrackRow{Format: "aac"}, FormatAACOGG},
		{store.TrackRow{Format: "ogg"}, FormatAACOGG},
	}
	for _, c := range cases {
		if got := FormatCategory(c.row); got != c.want {
			t.Errorf("FormatCategory(%+v) = %q, want %q", c.row, got, c.want)
		}
	}
}

func TestSongFormatPriorityAndRecordingFavorite(t *testing.T) {
	rows := []store.TrackRow{
		{ID: 1, Path: "a/mp3.mp3", Title: "晴天", Artist: "周杰伦", Album: "叶惠美", DurationMS: 269000, Format: "mp3", Tagged: true, Favorite: true},
		{ID: 2, Path: "a/flac.flac", Title: "晴天", Artist: "周杰伦", Album: "叶惠美", DurationMS: 270500, Format: "flac", SampleRate: 44100, Bits: 16, Tagged: true},
		{ID: 3, Path: "a/hires.flac", Title: "晴天", Artist: "周杰伦", Album: "叶惠美", DurationMS: 269500, Format: "flac", SampleRate: 96000, Bits: 24, Tagged: true},
		{ID: 4, Path: "a/live.flac", Title: "晴天 (Live)", Artist: "周杰伦", Album: "演唱会", DurationMS: 270000, Format: "flac", SampleRate: 44100, Bits: 16, Tagged: true},
		{ID: 5, Path: "a/other.flac", Title: "晴天", Artist: "周杰伦", Album: "重录", DurationMS: 280000, Format: "flac", SampleRate: 44100, Bits: 16, Tagged: true},
	}
	lib := &Library{idx: newIndex(rows)}

	// 默认 MP3 优先：命中 MP3
	res := lib.Song("晴天", "周杰伦", "播放周杰伦的晴天")
	if len(res.Matches) == 0 || res.Matches[0].ID != 1 {
		t.Fatalf("default mp3 mode got %+v, want ID 1", res.Matches)
	}

	// 无损优先：同录音的 FLAC 共享 MP3 的收藏标记，因此 FLAC 排第一，且不选 Live 版，也不选时长差 11 秒的不同录音
	lib.SetFormatPrefs(FormatPrefs{Mode: FormatModeLossless})
	res = lib.Song("晴天", "周杰伦", "播放周杰伦的晴天")
	if len(res.Matches) < 5 || res.Matches[0].ID != 2 {
		t.Fatalf("lossless mode got first=%+v, want ID 2", res.Matches[0])
	}
	if !res.Matches[0].RecordingFavorite {
		t.Fatalf("expected FLAC copy of same recording to inherit RecordingFavorite")
	}
	// Hi-Res 同录音也算收藏，排第 2；MP3 排第 3；时长差 11 秒的非同录音 FLAC 排第 4；Live 排最后
	wantOrder := []int64{2, 3, 1, 5, 4}
	for i, id := range wantOrder {
		if res.Matches[i].ID != id {
			t.Fatalf("lossless mode pos %d = ID %d, want %d (all: %+v)", i, res.Matches[i].ID, id, res.Matches)
		}
	}

	// 自定义顺序：Hi-Res 排第一
	lib.SetFormatPrefs(FormatPrefs{
		Mode:  FormatModeCustom,
		Order: []string{FormatHiRes, FormatAACOGG, FormatLossless, FormatMP3},
	})
	res = lib.Song("晴天", "周杰伦", "播放周杰伦的晴天")
	if res.Matches[0].ID != 3 {
		t.Fatalf("custom hires-first got ID %d, want 3", res.Matches[0].ID)
	}

	// 即使 Hi-Res 排第一，也不会为了无损/Hi-Res 放成 Live 版
	rows2 := []store.TrackRow{
		{ID: 10, Path: "b/studio.mp3", Title: "稻香", Artist: "周杰伦", Album: "魔杰座", DurationMS: 223000, Format: "mp3", Tagged: true},
		{ID: 11, Path: "b/live.flac", Title: "稻香 (Live)", Artist: "周杰伦", Album: "演唱会", DurationMS: 223000, Format: "flac", SampleRate: 96000, Bits: 24, Tagged: true},
	}
	lib2 := &Library{idx: newIndex(rows2)}
	lib2.SetFormatPrefs(FormatPrefs{Mode: FormatModeLossless})
	res2 := lib2.Song("稻香", "周杰伦", "播放周杰伦的稻香")
	if len(res2.Matches) != 2 || res2.Matches[0].ID != 10 {
		t.Fatalf("must not pick live lossless over studio mp3, got %+v", res2.Matches)
	}

	// FindRecordingMP3：同录音 FLAC 能找到现成 MP3，不同录音（时长差超 3 秒）和 Live 找不到
	if alt, ok := lib.FindRecordingMP3(2, nil); !ok || alt.ID != 1 {
		t.Fatalf("FindRecordingMP3(2) = (%+v, %v), want ID 1", alt, ok)
	}
	if alt, ok := lib.FindRecordingMP3(5, nil); ok {
		t.Fatalf("FindRecordingMP3(5) unexpectedly matched %+v", alt)
	}
	if alt, ok := lib.FindRecordingMP3(4, nil); ok {
		t.Fatalf("FindRecordingMP3(4 live) unexpectedly matched %+v", alt)
	}
}

func TestFormatPrefsPersistence(t *testing.T) {
	ctx := context.Background()
	st, err := store.Open(ctx, filepath.Join(t.TempDir(), "test.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer st.Close()
	if got := LoadFormatPrefs(ctx, st); got.Mode != FormatModeMP3 {
		t.Fatalf("default mode = %q, want mp3", got.Mode)
	}
	want := FormatPrefs{Mode: FormatModeCustom, Order: []string{FormatHiRes, FormatLossless, FormatMP3, FormatAACOGG}}
	if err := SaveFormatPrefs(ctx, st, want); err != nil {
		t.Fatal(err)
	}
	got := LoadFormatPrefs(ctx, st)
	if got.Mode != want.Mode || len(got.Order) != 4 || got.Order[0] != FormatHiRes || got.Order[3] != FormatAACOGG {
		t.Fatalf("loaded = %+v, want %+v", got, want)
	}
}
