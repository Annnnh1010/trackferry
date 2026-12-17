package library

import (
	"context"
	"fmt"
	"io"
	"net/http"
	"path"
	"slices"
	"strings"
	"time"

	"trackferry/internal/feiniu"
	"trackferry/internal/store"
)

// RemotePrefix marks the Path of a song that 飞牛音乐 holds.
const RemotePrefix = "fn:"

const pageSize = 200

// FeiniuAPI is what 飞牛音乐's account (feiniu.Manager) offers.
type FeiniuAPI interface {
	Linked() bool
	Ready() bool
	Songs(ctx context.Context, page, size int) ([]feiniu.Song, int, error)
	Open(ctx context.Context, guid, rng string) (*http.Response, error)
	MP3(ctx context.Context, guid string, kbps, rate int, w io.Writer) (time.Duration, error)
	Cover(ctx context.Context, id, size string) (*http.Response, error)
	Lyrics(ctx context.Context, guid string) (string, error)
	Favorite(ctx context.Context, guid string, on bool) error
	Favorites(ctx context.Context) ([]feiniu.Song, error)
	Playlists(ctx context.Context) ([]feiniu.Playlist, error)
	PlaylistSongs(ctx context.Context, guid string) ([]feiniu.Song, error)
	PutInPlaylist(ctx context.Context, playlist, guid string, on bool) (bool, error)
}

// Feiniu is 飞牛音乐 as a library server.
type Feiniu struct{ FeiniuAPI }

func (Feiniu) Kind() string   { return KindFeiniu }
func (Feiniu) Name() string   { return "飞牛音乐" }
func (Feiniu) Prefix() string { return RemotePrefix }

func (f Feiniu) Rows(ctx context.Context, page, size int) ([]Row, int, error) {
	songs, total, err := f.Songs(ctx, page, size)
	out := make([]Row, 0, len(songs))
	for _, s := range songs {
		t, why := remoteRow(s)
		out = append(out, Row{Track: t, FilePath: s.Audio.Path, Skip: why, Name: skippedName(s)})
	}
	return out, total, err
}

func (f Feiniu) Favorites(ctx context.Context) ([]RemoteSong, error) {
	songs, err := f.FeiniuAPI.Favorites(ctx)
	return feiniuSongs(songs), err
}

func (f Feiniu) PlaylistSongs(ctx context.Context, id string) ([]RemoteSong, error) {
	songs, err := f.FeiniuAPI.PlaylistSongs(ctx, id)
	return feiniuSongs(songs), err
}

func (f Feiniu) Playlists(ctx context.Context) ([]RemoteList, error) {
	all, err := f.FeiniuAPI.Playlists(ctx)
	out := make([]RemoteList, 0, len(all))
	for _, p := range all {
		out = append(out, RemoteList{GUID: p.GUID, Name: p.Name, Cover: p.Cover, Tracks: p.Tracks})
	}
	return out, err
}

func (f Feiniu) CreatePlaylist(ctx context.Context, name string, cover []byte) (string, error) {
	if creator, ok := f.FeiniuAPI.(PlaylistCreator); ok {
		return creator.CreatePlaylist(ctx, name, cover)
	}
	return "", ErrPlaylistCreate
}

// TriggerScan 通知飞牛音乐立即执行媒体目录增量扫描。
func (f Feiniu) TriggerScan(ctx context.Context) error {
	if sc, ok := f.FeiniuAPI.(Scanner); ok {
		return sc.TriggerScan(ctx)
	}
	return nil
}

// RecentRows 拉取飞牛音乐最新入库的曲目行，供新下载音频快速建立索引。
func (f Feiniu) RecentRows(ctx context.Context, _ string, limit int) ([]Row, error) {
	rc, ok := f.FeiniuAPI.(interface {
		RecentSongs(ctx context.Context, size int) ([]feiniu.Song, error)
	})
	if !ok {
		return nil, nil
	}
	songs, err := rc.RecentSongs(ctx, limit)
	if err != nil {
		return nil, err
	}
	out := make([]Row, 0, len(songs))
	for _, s := range songs {
		t, why := remoteRow(s)
		out = append(out, Row{Track: t, FilePath: s.Audio.Path, Skip: why, Name: skippedName(s)})
	}
	return out, nil
}

func feiniuSongs(songs []feiniu.Song) []RemoteSong {
	out := make([]RemoteSong, 0, len(songs))
	for _, f := range songs {
		var as []string
		for _, a := range f.Artists {
			if a.Name != "" {
				as = append(as, a.Name)
			}
		}
		s := RemoteSong{GUID: f.GUID, Title: f.Title, Artist: strings.Join(as, "/"), DurationMS: int64(f.Duration)}
		if f.Album != nil {
			s.Album = f.Album.Name
		}
		out = append(out, s)
	}
	return out
}

// sync mirrors a server's index. Nothing is removed unless every page was read. Songs of the
// other servers stay in the database, hidden, so switching back needs no full read.
func (l *Library) sync(ctx context.Context, id int64, rep *Report, srv Server) error {
	l.mu.Lock()
	rep.Source = srv.Kind()
	l.mu.Unlock()
	rows, err := l.st.Tracks(ctx)
	if err != nil {
		return err
	}
	known := map[string]store.TrackRow{}
	for _, t := range rows {
		if t.GUID != "" && strings.HasPrefix(t.Path, srv.Prefix()) {
			known[t.Path] = t
		}
	}
	roots := map[string]int{}
	got, total, unknown := 0, 0, false
	seen := make(map[string]bool, len(known))
	prev := ""
	for page := 1; ; page++ {
		songs, n, err := srv.Rows(ctx, page, pageSize)
		if err != nil {
			return err
		}
		if n < 0 && len(songs) > 0 {
			// Paged to the end only when a server says nothing of its size: one that ignores the
			// offset gives the same page again, and then nothing may be taken for gone.
			first, last := songs[0], songs[len(songs)-1]
			sig := first.Track.Path + "\x00" + first.Name + "\x00" + last.Track.Path + "\x00" + last.Name
			if sig == prev {
				return fmt.Errorf("%s翻页时给的总是同一页，这次没有删任何歌", srv.Name())
			}
			prev = sig
		}
		var changed []store.TrackRow
		l.mu.Lock()
		if n < 0 {
			unknown = true
		}
		if unknown { // the server does not say: as many as read so far, and a page more while pages are full
			n = got + len(songs)
			if len(songs) >= pageSize {
				n++
			}
		}
		total, rep.Total = n, n
		for _, s := range songs {
			got++
			l.seen++
			t, why := s.Track, s.Skip
			if why != "" {
				rep.Skipped++
				if rep.SkippedBy == nil {
					rep.SkippedBy, rep.SkippedSome = map[string]int{}, map[string][]string{}
				}
				rep.SkippedBy[why]++
				if len(rep.SkippedSome[why]) < 3 {
					rep.SkippedSome[why] = append(rep.SkippedSome[why], s.Name)
				}
				continue
			}
			i, ok := roots[t.Root]
			if !ok {
				i = len(rep.Roots)
				roots[t.Root] = i
				rep.Roots = append(rep.Roots, RootReport{Name: t.Root, Samples: []string{}})
			}
			rep.Roots[i].Tracks++
			old := known[t.Path]
			t.ID = old.ID
			if t.Cover == "" && strings.HasPrefix(old.Cover, NetCover) {
				t.Cover = old.Cover // found online; the server has none
			}
			seen[t.Path] = true
			if old.ID == 0 || old != t {
				changed = append(changed, t)
				rep.Added++
			}
		}
		l.mu.Unlock()
		if len(changed) > 0 {
			if err := l.st.SaveTracks(ctx, id, changed, nil); err != nil {
				return err
			}
		}
		// A server that says nothing of its size may give fewer than asked on any page (some
		// bound a page below pageSize): only an empty page is its end.
		if len(songs) == 0 || !unknown && (len(songs) < pageSize || got >= total) {
			break
		}
	}
	if unknown && got == 0 && len(known) > 0 {
		return fmt.Errorf("%s这次一首歌都没给，曲库里原有的 %d 首先不删", srv.Name(), len(known))
	}
	if got < total && !unknown {
		return fmt.Errorf("%s说有 %d 首，只读到 %d 首", srv.Name(), total, got)
	}
	if unknown {
		l.mu.Lock()
		rep.Total = got
		l.mu.Unlock()
	}
	l.mu.Lock()
	for why, n := range rep.SkippedBy {
		l.log.Info("曲库　"+srv.Name()+"里这些歌没收进来", "原因", skipReasons[why], "首数", n, "例如", strings.Join(rep.SkippedSome[why], "；"))
	}
	l.mu.Unlock()
	var n int64
	var gone []int64
	for p, t := range known {
		if !seen[p] {
			gone = append(gone, t.ID)
		}
	}
	for part := range slices.Chunk(gone, 500) {
		if err := l.st.DropTracks(ctx, part); err != nil {
			return err
		}
		n += int64(len(part))
	}
	l.mu.Lock()
	rep.Removed = n
	same := rep.Added == 0 && n == 0
	l.mu.Unlock()
	if same {
		return nil // the index in memory is this one
	}
	return l.Load(ctx)
}

// skipReasons says why a song of a server was left out, for the log; the page has its own words.
var skipReasons = map[string]string{"cue": "CUE 分轨", "format": "格式不支持", "dts": "DTS 编码", "broken": "服务器没给出歌的信息"}

// skippedName is how a left-out song is shown: its file, else its title, with what 飞牛 says it is.
func skippedName(s feiniu.Song) string {
	name := path.Base(s.Audio.Path)
	if s.Audio.Path == "" {
		name = s.Title
	}
	if f := strings.TrimSpace(s.Audio.Format + " " + s.Audio.Codec); f != "" {
		name += "（" + f + "）"
	}
	return name
}

// remoteRow converts a song; why says what kept it out ("" when it is in): see skipReasons.
// A song without a title is named after its file, as the music folder does.
func remoteRow(s feiniu.Song) (store.TrackRow, string) {
	format := formats[strings.ToLower(path.Ext(s.Audio.Path))]
	if format == "" {
		format = formats["."+strings.ToLower(s.Audio.Format)]
	}
	if format == "" {
		format = formats["."+strings.ToLower(s.Audio.Container)]
	}
	title := strings.TrimSpace(s.Title)
	if title == "" && s.Audio.Path != "" {
		title = strings.TrimSpace(strings.TrimSuffix(path.Base(s.Audio.Path), path.Ext(s.Audio.Path)))
	}
	switch {
	case s.GUID == "" || title == "":
		return store.TrackRow{}, "broken"
	case s.Cue:
		return store.TrackRow{}, "cue"
	case format == "":
		return store.TrackRow{}, "format"
	case strings.Contains(strings.ToLower(s.Audio.Codec), "dts"):
		return store.TrackRow{}, "dts"
	}
	var as []string
	for _, a := range s.Artists {
		if a.Name != "" {
			as = append(as, a.Name)
		}
	}
	t := store.TrackRow{Path: RemotePrefix + s.GUID, GUID: s.GUID, Root: libraryOf(s.Audio.Path), Size: s.Audio.Size, Title: title,
		Artist: strings.Join(as, "/"), Cover: s.CoverID, DurationMS: int64(s.Duration), Format: format,
		SampleRate: s.Audio.SampleRate, Bits: s.Audio.Bits, Tagged: strings.TrimSpace(s.Title) != "", Favorite: s.Favorite, AddedMS: s.Created * 1000,
		TrackNo: max(s.TrackNo, 0), DiscNo: max(s.DiscNo, 0)}
	if strings.EqualFold(s.Audio.Codec, "alac") {
		t.Format = "alac"
	}
	if s.Album != nil {
		t.Album, t.AlbumID = s.Album.Name, s.Album.GUID
		if t.Cover == "" {
			t.Cover = s.Album.CoverID
		}
	}
	return t, ""
}

// libraryOf names the shared folder a song lies in: "/vol1/1000/音乐/…" is 音乐.
func libraryOf(p string) string {
	f := strings.Split(strings.Trim(p, "/"), "/")
	if len(f) > 3 && strings.HasPrefix(f[0], "vol") {
		return f[2]
	}
	return "飞牛音乐"
}
