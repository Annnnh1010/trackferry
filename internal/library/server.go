package library

import (
	"context"
	"errors"
	"io"
	"net/http"
	"slices"
	"strings"
	"time"

	"trackferry/internal/store"
)

var ErrPlaylistCreate = errors.New("这个曲库不支持创建歌单")

// PlaylistCreator is an optional capability of a library server.
type PlaylistCreator interface {
	CreatePlaylist(ctx context.Context, name string, cover []byte) (id string, err error)
}

// Scanner 是曲库服务器的可选能力：通知服务器立即扫描新增音频文件。
type Scanner interface {
	TriggerScan(ctx context.Context) error
}

// RecentScanner 是曲库服务器的可选能力：无需全量翻页即可拉取最新入库或匹配标题的曲目。
type RecentScanner interface {
	RecentRows(ctx context.Context, title string, limit int) ([]Row, error)
}

// Server is a music server the library can mirror: 飞牛音乐, Navidrome, Jellyfin or Emby. One
// of them at a time provides the library (or the music folder does). Its songs are indexed
// with Path = Prefix() + their ID on the server, and GUID = that ID.
type Server interface {
	Kind() string   // feiniu | navidrome | jellyfin | emby
	Name() string   // how the page and the log call it
	Prefix() string // "fn:", "nd:", "jf:", "em:"
	Linked() bool   // an account is linked
	Ready() bool    // linked and answering
	// Rows reads one page of the server's songs (page counts from 1). total < 0: the server
	// does not say how many it has; reading stops at the first short page.
	Rows(ctx context.Context, page, size int) (rows []Row, total int, err error)
	// Open fetches a song as it is stored; rng is an HTTP Range value or "".
	Open(ctx context.Context, guid, rng string) (*http.Response, error)
	// MP3 has the server convert a song to MP3 at kbps, written to w. short: how much of the
	// end the server left out, when it says.
	MP3(ctx context.Context, guid string, kbps, rate int, w io.Writer) (short time.Duration, err error)
	// Cover fetches a cover by the ID kept on the song, without the prefix; size is 160, 600 or 1024.
	Cover(ctx context.Context, id, size string) (*http.Response, error)
	Lyrics(ctx context.Context, guid string) (string, error)
	Favorite(ctx context.Context, guid string, on bool) error
	Favorites(ctx context.Context) ([]RemoteSong, error)
	Playlists(ctx context.Context) ([]RemoteList, error)
	PlaylistSongs(ctx context.Context, id string) ([]RemoteSong, error)
	PutInPlaylist(ctx context.Context, playlist, guid string, on bool) (changed bool, err error)
}

// Row is one song a server listed: its index row, or why it was left out (see skipReasons)
// with the name to show for it.
type Row struct {
	Track    store.TrackRow
	FilePath string
	Skip     string
	Name     string
}

// RemoteSong is a song in a server's favourites or playlists.
type RemoteSong struct {
	GUID       string
	Title      string
	Artist     string
	Album      string
	DurationMS int64
}

// RemoteList is one of a server's playlists. Cover is a cover ID as songs keep it.
type RemoteList struct {
	GUID   string
	Name   string
	Cover  string
	Tracks int
}

// Server kinds.
const (
	KindFeiniu    = "feiniu"
	KindNavidrome = "navidrome"
	KindJellyfin  = "jellyfin"
	KindEmby      = "emby"
)

// ServerOf finds the server a path or cover ID belongs to, by its prefix.
func (l *Library) ServerOf(id string) Server {
	for _, s := range l.Servers {
		if strings.HasPrefix(id, s.Prefix()) {
			return s
		}
	}
	return nil
}

// ServerKind finds a server by its kind.
func (l *Library) ServerKind(kind string) Server {
	for _, s := range l.Servers {
		if s.Kind() == kind {
			return s
		}
	}
	return nil
}

// Active is the server first in the order of the library's sources, nil when none is on.
func (l *Library) Active(ctx context.Context) Server {
	return l.ServerKind(l.Sources(ctx).Server)
}

// On are the servers switched on, in the order of the library's sources.
func (l *Library) On(ctx context.Context) []Server {
	var out []Server
	for _, k := range l.Sources(ctx).Order {
		if srv := l.ServerKind(k); srv != nil {
			out = append(out, srv)
		}
	}
	return out
}

// ServerCover fetches a song's cover from the server that holds it. Covers of 飞牛音乐 carry no
// prefix: theirs is what is left.
func (l *Library) ServerCover(ctx context.Context, id, size string) (*http.Response, error) {
	if s := l.ServerOf(id); s != nil {
		return s.Cover(ctx, strings.TrimPrefix(id, s.Prefix()), size)
	}
	if s := l.ServerKind(KindFeiniu); s != nil {
		return s.Cover(ctx, id, size)
	}
	return nil, ErrNotRemote
}

// RemoteLyrics reads a server song's lyrics; ok false: the song is not a server's.
func (l *Library) RemoteLyrics(ctx context.Context, t store.TrackRow) (text string, ok bool, err error) {
	if t.GUID == "" {
		return "", false, nil
	}
	s := l.ServerOf(t.Path)
	if s == nil {
		return "", true, ErrNotRemote
	}
	text, err = s.Lyrics(ctx, t.GUID)
	return text, true, err
}

// TriggerServerScans 通知所有已启用的曲库服务器立即执行增量扫描。
func (l *Library) TriggerServerScans(ctx context.Context) error {
	var firstErr error
	for _, srv := range l.On(ctx) {
		sc, ok := srv.(Scanner)
		if !ok {
			continue
		}
		c, cancel := context.WithTimeout(ctx, 8*time.Second)
		err := sc.TriggerScan(c)
		cancel()
		if err != nil && firstErr == nil {
			firstErr = err
		}
	}
	return firstErr
}

// matchSavedPath 判断曲库服务器上报的磁盘路径与刚写入下载目录的相对路径是否指向同一音频文件。
func matchSavedPath(serverPath, savedRelPath string) bool {
	s := strings.Trim(strings.ReplaceAll(strings.TrimSpace(serverPath), "\\", "/"), "/")
	rel := strings.Trim(strings.ReplaceAll(strings.TrimSpace(savedRelPath), "\\", "/"), "/")
	if s == "" || rel == "" {
		return false
	}
	return s == rel || strings.HasSuffix(s, "/"+rel)
}

// AwaitImportedTrack 触发曲库扫描并等待刚写入下载目录的新歌进入索引。
// 支持按落盘相对路径精确匹配（避免远端服务器云端刮削改写跨语种歌手或标题后无法定位），并兼容标题歌手检索。
func (l *Library) AwaitImportedTrack(ctx context.Context, title, artist, savedRelPath string, wantServers []string, timeout time.Duration) (store.TrackRow, map[string]int64, bool) {
	if timeout <= 0 {
		timeout = 35 * time.Second
	}
	deadline := time.Now().Add(timeout)
	matchedByServer := map[string]string{}

	findCandidate := func() (store.TrackRow, bool) {
		for _, p := range matchedByServer {
			if row, ok := l.ByPath(p); ok {
				return row, true
			}
		}
		if savedRelPath != "" && l.Sources(ctx).Folder {
			x := l.index()
			for _, row := range x.rows {
				if row.GUID == "" && matchSavedPath(row.Path, savedRelPath) {
					return row, true
				}
			}
		}
		return l.Locate(title, artist)
	}

	// ready 找到这首歌；各台服务器扫出来的若不是同一条曲目，per 记下每台各自那一条。
	ready := func(strict bool) (store.TrackRow, map[string]int64, bool) {
		t, ok := findCandidate()
		if !ok {
			return store.TrackRow{}, nil, false
		}
		per := map[string]int64{}
		for _, srv := range l.On(ctx) {
			kind := srv.Kind()
			if !slices.Contains(wantServers, kind) {
				continue
			}
			if _, has := l.CopyOn(t.ID, kind); has {
				per[kind] = t.ID
				continue
			}
			if p := matchedByServer[kind]; p != "" {
				if row, exists := l.ByPath(p); exists {
					per[kind] = row.ID
					continue
				}
			}
			if strict {
				return store.TrackRow{}, nil, false
			}
		}
		return t, per, true
	}

	_ = l.TriggerServerScans(ctx)
	if l.Sources(ctx).Folder {
		_ = l.Scan(ctx)
	}
	if t, per, ok := ready(true); ok {
		return t, per, true
	}

	waits := []time.Duration{
		800 * time.Millisecond,
		1500 * time.Millisecond,
		2500 * time.Millisecond,
		4 * time.Second,
		5 * time.Second,
		6 * time.Second,
		8 * time.Second,
		8 * time.Second,
	}
	for attempt, d := range waits {
		rem := time.Until(deadline)
		if rem <= 0 {
			break
		}
		if d > rem {
			d = rem
		}
		timer := time.NewTimer(d)
		select {
		case <-ctx.Done():
			timer.Stop()
			return ready(false)
		case <-timer.C:
		}

		if attempt == 3 {
			_ = l.TriggerServerScans(ctx)
		}

		needFullScan := l.Sources(ctx).Folder
		var added []store.TrackRow
		for _, srv := range l.On(ctx) {
			rs, ok := srv.(RecentScanner)
			if !ok {
				needFullScan = true
				continue
			}
			c, cancel := context.WithTimeout(ctx, 6*time.Second)
			rows, err := rs.RecentRows(c, title, 50)
			cancel()
			if err != nil {
				continue
			}
			if rows == nil {
				needFullScan = true
				continue
			}
			for _, r := range rows {
				if r.Skip != "" || r.Track.Path == "" {
					continue
				}
				if matchSavedPath(r.FilePath, savedRelPath) {
					matchedByServer[srv.Kind()] = r.Track.Path
				}
				if existing, exists := l.ByPath(r.Track.Path); exists {
					r.Track.ID = existing.ID
					if existing == r.Track {
						continue
					}
				}
				added = append(added, r.Track)
			}
		}
		if len(added) > 0 {
			if err := l.st.SaveTracks(ctx, 0, added, nil); err == nil {
				_ = l.Load(ctx)
			}
		}
		if needFullScan {
			_ = l.Scan(ctx)
		}
		if t, per, ok := ready(true); ok {
			l.Rescan()
			return t, per, true
		}
	}
	return ready(false)
}
