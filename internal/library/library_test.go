package library

import (
	"bytes"
	"context"
	"encoding/binary"
	"log/slog"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"testing"
	"time"

	"golang.org/x/text/encoding/simplifiedchinese"

	"trackferry/internal/audio"
	"trackferry/internal/store"
)

func flac(title, artist string, secs int) []byte {
	var b bytes.Buffer
	b.WriteString("fLaC")
	si := make([]byte, 34)
	binary.BigEndian.PutUint64(si[10:], 44100<<44|1<<41|15<<36|uint64(44100*secs))
	b.Write([]byte{0, 0, 0, 34})
	b.Write(si)
	var c bytes.Buffer
	str := func(s string) { binary.Write(&c, binary.LittleEndian, uint32(len(s))); c.WriteString(s) }
	str("x")
	binary.Write(&c, binary.LittleEndian, uint32(2))
	str("TITLE=" + title)
	str("artist=" + artist)
	b.Write([]byte{0x84, 0, 0, byte(c.Len())})
	b.Write(c.Bytes())
	return b.Bytes()
}

func id3(title, artist string) []byte {
	var fr bytes.Buffer
	for id, v := range map[string]string{"TIT2": title, "TPE1": artist} {
		g, _ := simplifiedchinese.GBK.NewEncoder().String(v)
		fr.WriteString(id)
		binary.Write(&fr, binary.BigEndian, uint32(len(g)+1))
		fr.Write([]byte{0, 0, 0})
		fr.WriteString(g)
	}
	n := fr.Len()
	out := []byte{'I', 'D', '3', 3, 0, 0, 0, 0, byte(n >> 7), byte(n & 0x7f)}
	out = append(out, fr.Bytes()...)
	frame := make([]byte, 417) // MPEG1 layer III, 128 kbps, 44.1 kHz
	copy(frame, []byte{0xff, 0xfb, 0x90, 0x00})
	for range 100 {
		out = append(out, frame...)
	}
	return out
}

func newLib(t *testing.T, files map[string][]byte) (*Library, string) {
	t.Helper()
	dir := t.TempDir()
	for name, data := range files {
		p := filepath.Join(dir, name)
		os.MkdirAll(filepath.Dir(p), 0o755)
		if err := os.WriteFile(p, data, 0o644); err != nil {
			t.Fatal(err)
		}
	}
	st, err := store.Open(context.Background(), filepath.Join(t.TempDir(), "t.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { st.Close() })
	return New(dir, st, slog.New(slog.DiscardHandler)), dir
}

func TestTagsAndFileNames(t *testing.T) {
	m, err := audio.ReadMeta(bytes.NewReader(flac("晴天", "周杰伦", 269)), ".flac", 0)
	if err != nil || m.Title != "晴天" || m.Artist != "周杰伦" || m.Duration != 269*time.Second || m.Bits != 16 || m.SampleRate != 44100 {
		t.Fatalf("flac: %+v %v", m, err)
	}
	raw := id3("海阔天空", "Beyond")
	m, err = audio.ReadMeta(bytes.NewReader(raw), ".mp3", int64(len(raw)))
	if err != nil || m.Title != "海阔天空" || m.Artist != "Beyond" || m.Duration < 2500*time.Millisecond || m.Duration > 2700*time.Millisecond {
		t.Fatalf("gbk id3: %+v %v", m, err)
	}
	for name, want := range map[string][2]string{
		"a/周杰伦 - 晴天.wav": {"晴天", "周杰伦"}, "01. 晴天.mp3": {"晴天", ""}, "1874.mp3": {"1874", ""}, "7 Years.mp3": {"7 Years", ""}, "03-小幸运.wav": {"小幸运", ""},
	} {
		if ti, ar := audio.FromName(name); ti != want[0] || ar != want[1] {
			t.Errorf("%s: %q %q", name, ti, ar)
		}
	}
}

func TestCorruptFilesDoNotPanic(t *testing.T) {
	good := flac("晴天", "周杰伦", 1)
	for _, src := range [][]byte{good, id3("a", "b"), []byte("RIFFxxxxWAVEfmt \xff\xff\xff\xff"), []byte("\x00\x00\x00\x08ftyp\xff\xff\xff\xffmoov")} {
		for n := range len(src) {
			if n > 600 {
				break
			}
			for _, ext := range []string{".flac", ".mp3", ".m4a", ".wav"} {
				audio.ReadMeta(bytes.NewReader(src[:n]), ext, int64(n))
			}
		}
	}
}

// A labelled cover does not make the plain song ambiguous; two plain versions do.
func TestAmbiguityIgnoresLabelledVersions(t *testing.T) {
	l, _ := newLib(t, map[string][]byte{
		"A/a.flac": flac("晴天", "周杰伦", 269),
		"A/b.flac": flac("晴天 (女声治愈版)", "某歌手", 240),
		"A/c.flac": flac("传奇", "王菲", 270),
		"A/d.flac": flac("传奇", "李健", 290),
	})
	if err := l.Scan(context.Background()); err != nil {
		t.Fatal(err)
	}
	if r := l.Song("晴天", "", "播放晴天"); r.Ambiguous || len(r.Matches) == 0 || r.Matches[0].Artist != "周杰伦" {
		t.Fatalf("plain song: %+v", r)
	}
	if r := l.Song("传奇", "", "播放传奇"); !r.Ambiguous {
		t.Fatalf("two plain songs: %+v", r)
	}
}

func TestScanAndLookup(t *testing.T) {
	ctx := context.Background()
	l, dir := newLib(t, map[string][]byte{
		"A/晴天.flac":          flac("晴天", "周杰伦", 269),
		"A/晴天live.flac":      flac("晴天 (Live)", "周杰伦", 280),
		"A/海阔天空.mp3":         id3("海阔天空", "Beyond"),
		"B/信乐团 - 海阔天空.wav":   []byte("not a wav"),
		"B/我的天空.flac":        flac("我的天空", "南征北战", 200),
		"B/@eaDir/skip.flac": flac("x", "y", 1),
		"B/cover.jpg":        {1},
	})
	if err := l.Scan(ctx); err != nil {
		t.Fatal(err)
	}
	s := l.Status()
	if s.Tracks != 5 || len(s.Last.Roots) != 2 || s.Last.Roots[1].Damaged != 1 || s.Last.Roots[1].ByName != 1 {
		t.Fatalf("status %+v %+v", s, s.Last)
	}
	if r := l.Song("晴天", "周杰倫", "播放周杰伦的晴天"); len(r.Matches) != 2 || r.Matches[0].Title != "晴天" {
		t.Fatalf("studio version first, traditional artist: %+v", r)
	}
	if r := l.Song("海阔天空", "", ""); !r.Ambiguous || len(r.Artists) != 2 {
		t.Fatalf("want ambiguous: %+v", r)
	}
	if r := l.Song("海阔天空", "beyond", ""); r.Ambiguous || len(r.Matches) != 1 {
		t.Fatalf("artist decides: %+v", r)
	}
	for _, q := range []string{"晴天 周杰伦", "周杰伦晴天", "晴天周杰伦"} {
		if r, title, artist := l.Split(q, q); len(r.Matches) == 0 || title != "晴天" || artist != "周杰伦" {
			t.Errorf("split %q: %q %q %d", q, title, artist, len(r.Matches))
		}
	}
	if m, n := l.Artist("周杰伦"); n != 2 || m.Title != "晴天" {
		t.Fatalf("artist pick: %+v %d", m, n)
	}

	// Second scan: nothing reread, a deleted file goes, an unreadable root keeps its tracks.
	os.Remove(filepath.Join(dir, "A/晴天live.flac"))
	os.Chmod(filepath.Join(dir, "B"), 0)
	defer os.Chmod(filepath.Join(dir, "B"), 0o755)
	if err := l.Scan(ctx); err != nil {
		t.Fatal(err)
	}
	s = l.Status()
	if s.Last.Added != 0 || s.Last.Removed != 1 {
		t.Fatalf("rescan: %+v", s.Last)
	}
	if os.Getuid() != 0 && (s.Last.Roots[1].Error == "" || s.Tracks != 4) {
		t.Fatalf("unreadable root: %+v tracks %d", s.Last.Roots[1], s.Tracks)
	}
}

// A track of the album with no credit at all does not wipe the album's main artist away:
// once the album takes an empty credit it can never recover one.
func TestAlbumKeepsItsArtistOverAnEmptyCredit(t *testing.T) {
	x := newIndex([]store.TrackRow{
		{ID: 1, Title: "晴天", Artist: "周杰伦", Album: "叶惠美", AlbumID: "7", Format: "flac"},
		{ID: 2, Title: "轨迹", Artist: "", Album: "叶惠美", AlbumID: "7", Format: "flac"},
	})
	for _, a := range x.albums {
		if a.Name != "叶惠美" {
			continue
		}
		if a.Artist != "周杰伦" || a.Tracks != 2 {
			t.Fatalf("album artist wiped by the empty credit: %+v", a)
		}
		return
	}
	t.Fatal("no album")
}

// A search that matches nothing as typed still finds what was meant by one misheard character.
func TestFindToleratesAMisheardCharacter(t *testing.T) {
	l, _ := newLib(t, map[string][]byte{
		"A/a.flac": flac("乌兰巴托的夜", "洋澜一", 240),
		"A/b.flac": flac("哭砂", "洋澜一", 250),
		"A/c.flac": flac("晴天", "周杰伦", 269),
	})
	if err := l.Scan(context.Background()); err != nil {
		t.Fatal(err)
	}
	if ms := l.Find("洋澜一", 50); len(ms) != 2 {
		t.Fatalf("as typed: %d", len(ms))
	}
	ms := l.Find("杨澜一", 50) // 洋 written as its homophone 杨, as recognition often does
	if len(ms) != 2 || ms[0].Artist != "洋澜一" {
		t.Fatalf("near singer: %+v", ms)
	}
	if ms := l.Find("乌兰巴托之夜", 50); len(ms) != 1 || ms[0].Title != "乌兰巴托的夜" {
		t.Fatalf("near title: %+v", ms)
	}
	if ms := l.Find("张三李四", 50); len(ms) != 0 {
		t.Fatalf("nothing near: %+v", ms)
	}
}

func TestEmptiedFolderKeepsTracksUntilItStaysEmpty(t *testing.T) {
	ctx := context.Background()
	l, dir := newLib(t, map[string][]byte{"A/晴天.flac": flac("晴天", "周杰伦", 269)})
	if err := l.Scan(ctx); err != nil || l.Size() != 1 {
		t.Fatal(err, l.Size())
	}
	os.RemoveAll(filepath.Join(dir, "A")) // a share that dropped reads just like this
	if err := l.Scan(ctx); err != nil {
		t.Fatal(err)
	}
	s := l.Status()
	if s.Tracks != 1 || s.EmptySince == 0 {
		t.Fatalf("an empty read must not drop at once: %+v", s)
	}
	first := s.EmptySince
	if err := l.Scan(ctx); err != nil || l.Status().EmptySince != first {
		t.Fatalf("the first empty read counts: %v %+v", err, l.Status())
	}

	// Back with its music: the mark goes.
	os.MkdirAll(filepath.Join(dir, "A"), 0o755)
	os.WriteFile(filepath.Join(dir, "A/晴天.flac"), flac("晴天", "周杰伦", 269), 0o644)
	if err := l.Scan(ctx); err != nil || l.Size() != 1 || l.Status().EmptySince != 0 {
		t.Fatalf("refilled: %v %+v", err, l.Status())
	}

	// Empty for longer than the grace: the tracks go.
	os.RemoveAll(filepath.Join(dir, "A"))
	old := time.Now().Add(-EmptyGrace - time.Minute).UnixMilli()
	l.st.SetSetting(ctx, settingEmptySince, strconv.FormatInt(old, 10))
	l.Load(ctx)
	if err := l.Scan(ctx); err != nil {
		t.Fatal(err)
	}
	if s := l.Status(); s.Tracks != 0 || s.EmptySince != 0 || s.Last.Removed != 1 {
		t.Fatalf("after the grace: %+v %+v", s, s.Last)
	}
	if r := l.Find("晴天", 5); len(r) != 0 {
		t.Fatalf("still found: %+v", r)
	}
}

func TestForgetEmptyDropsAtOnce(t *testing.T) {
	ctx := context.Background()
	l, dir := newLib(t, map[string][]byte{"晴天.flac": flac("晴天", "周杰伦", 269)})
	if err := l.Scan(ctx); err != nil || l.Size() != 1 {
		t.Fatal(err, l.Size())
	}
	os.Remove(filepath.Join(dir, "晴天.flac"))
	l.Scan(ctx)
	if l.Size() != 1 {
		t.Fatal("dropped too soon")
	}
	l.mu.Lock()
	l.forget = true
	l.mu.Unlock()
	if err := l.Scan(ctx); err != nil || l.Size() != 0 || l.Status().EmptySince != 0 {
		t.Fatalf("asked to forget: %v %+v", err, l.Status())
	}
}

// Some tags title a song "歌手 - 歌名": asked for by its name, it is found all the same (#44).
func TestTitleThatCarriesTheSinger(t *testing.T) {
	x := newIndex([]store.TrackRow{
		{ID: 1, Title: "周杰伦 - 晴天", Artist: "周杰伦", Tagged: true, Format: "mp3"},
		{ID: 2, Title: "后来 - 刘若英", Artist: "刘若英", Tagged: true, Format: "mp3"},
		{ID: 3, Title: "晴天 - Live", Artist: "孙燕姿", Tagged: true, Format: "mp3"},
		{ID: 4, Title: "赵本山 - 慌啥子嘛", Tagged: true, Format: "mp3"}, // no artist at all
		{ID: 5, Title: "稻香 - Live", Tagged: true, Format: "mp3"},
		{ID: 6, Title: "卖拐 - 赵本山", Tagged: true, Format: "mp3"}, // the other way round
		{ID: 7, Title: "不差钱", Artist: "赵本山", Tagged: true, Format: "mp3"},
		{ID: 8, Title: "小品 - 无名氏", Tagged: true, Format: "mp3"},                    // nobody known
		{ID: 9, Path: "七里香 - 周杰伦.mp3", Title: "周杰伦", Artist: "七里香", Format: "mp3"}, // file name, no tags
	})
	l := &Library{idx: x}
	for i, want := range map[int]string{0: "晴天/周杰伦", 3: "慌啥子嘛/赵本山", 5: "卖拐/赵本山", 7: "小品 - 无名氏/", 8: "七里香/周杰伦"} {
		if got := x.rows[i].Title + "/" + x.rows[i].Artist; got != want {
			t.Errorf("row %d shows as %s", i+1, got)
		}
	}
	if x.stored[0].Title != "周杰伦 - 晴天" || x.stored[8].Artist != "七里香" || len(x.stored) != 5 {
		t.Errorf("rows as saved: %+v", x.stored)
	}
	for name, want := range map[string]string{"赵本山": "467", "无名氏": "8", "小品": "8", "周杰伦": "19", "七里香": ""} {
		got := ""
		for _, id := range l.ArtistIDs(name) {
			got += strconv.FormatInt(id, 10)
		}
		if got != want {
			t.Errorf("songs of %s: %s", name, got)
		}
	}
	if r := x.song("周杰伦", "七里香", "播放七里香的周杰伦"); len(r.Matches) != 0 {
		t.Errorf("a file read the right way round is not turned back: %+v", r.Matches)
	}
	for _, c := range []struct {
		title, artist string
		id            int64
	}{
		{"慌啥子嘛", "赵本山", 4}, {"慌啥子嘛", "", 4}, {"卖拐", "赵本山", 6}, {"卖拐", "", 6},
		{"小品", "无名氏", 8}, {"无名氏", "小品", 8},
	} {
		r := x.song(c.title, c.artist, "播放"+c.artist+c.title)
		if len(r.Matches) != 1 || r.Matches[0].ID != c.id || r.Matches[0].Title != c.title {
			t.Fatalf("%s by %q: %+v", c.title, c.artist, r.Matches)
		}
	}
	if r := x.song("赵本山", "", "播放赵本山"); len(r.Matches) != 0 {
		t.Fatalf("the singer is not a song: %+v", r.Matches)
	}
	if r := x.song("稻香", "", "播放稻香"); len(r.Matches) != 1 || r.Matches[0].Title != "稻香 - Live" {
		t.Fatalf("稻香: %+v", r.Matches)
	}
	if r := x.song("晴天", "周杰伦", "播放周杰伦的晴天"); len(r.Matches) != 1 || r.Matches[0].ID != 1 {
		t.Fatalf("晴天: %+v", r.Matches)
	}
	if r := x.song("后来", "", "播放后来"); len(r.Matches) != 1 || r.Matches[0].ID != 2 {
		t.Fatalf("后来: %+v", r.Matches)
	}
	if r := x.song("Live", "", "播放Live"); len(r.Matches) != 0 {
		t.Fatalf("a version is not a song: %+v", r.Matches)
	}
}

// An album lists its songs as their files are numbered, not as they came in (#43).
func TestAlbumInFileOrder(t *testing.T) {
	x := newIndex([]store.TrackRow{
		{ID: 1, Path: "a/100 晚.mp3", Title: "晚", Album: "A", AlbumID: "1"},
		{ID: 2, Path: "a/000 早.mp3", Title: "早", Album: "A", AlbumID: "1"},
		{ID: 3, Path: "a/10 午.mp3", Title: "午", Album: "A", AlbumID: "1"},
		{ID: 4, Path: "a/2 晨.mp3", Title: "晨", Album: "A", AlbumID: "1"},
		{ID: 5, Path: "fn:x", GUID: "x", Title: "Track 10", Album: "B", AlbumID: "2"},
		{ID: 6, Path: "fn:y", GUID: "y", Title: "Track 9", Album: "B", AlbumID: "2"},
		// A music server numbers its songs (#54): its order, discs first, not the titles'.
		{ID: 7, Path: "nd:c", GUID: "c", Title: "Clair", Album: "C", AlbumID: "3", TrackNo: 1, DiscNo: 2},
		{ID: 8, Path: "nd:a", GUID: "a", Title: "Alba", Album: "C", AlbumID: "3", TrackNo: 2, DiscNo: 1},
		{ID: 9, Path: "nd:b", GUID: "b", Title: "Brume", Album: "C", AlbumID: "3", TrackNo: 1, DiscNo: 1},
		{ID: 10, Path: "nd:z", GUID: "z", Title: "Zéphyr", Album: "C", AlbumID: "3", TrackNo: 10, DiscNo: 1},
		// One song unnumbered: the titles, as before.
		{ID: 11, Path: "nd:q", GUID: "q", Title: "Quai", Album: "D", AlbumID: "4", TrackNo: 1},
		{ID: 12, Path: "nd:p", GUID: "p", Title: "Port", Album: "D", AlbumID: "4"},
	})
	l := &Library{idx: x}
	for id, want := range map[string]string{"1": "早晨午晚", "2": "Track 9Track 10", "3": "BrumeAlbaZéphyrClair", "4": "PortQuai"} {
		_, rows := l.AlbumTracks(id)
		got := ""
		for _, r := range rows {
			got += r.Title
		}
		if got != want {
			t.Errorf("album %s: %s", id, got)
		}
	}
}

// An album page may show its songs by their titles (#54): as the catalog orders names.
func TestByTitle(t *testing.T) {
	rows := []store.TrackRow{{Title: "晚风"}, {Title: "Track 10"}, {Title: "安静"}, {Title: "track 9"}, {Title: "春天"}}
	ByTitle(rows)
	var got []string
	for _, r := range rows {
		got = append(got, r.Title)
	}
	if s := strings.Join(got, "|"); s != "track 9|Track 10|安静|春天|晚风" {
		t.Fatal(s)
	}
}
