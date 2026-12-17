// Package lists keeps the favourites and playlists: here, in TrackFerry's own database, or on
// the music server that provides the library, as the settings say. Songs of a list kept here are named by a ref rather than by a
// track ID, so a list outlives a rescan, a change of source and songs that are not in the
// library at all.
package lists

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"log/slog"
	"strconv"
	"strings"
	"sync"
	"unicode/utf8"

	"trackferry/internal/library"
	"trackferry/internal/names"
	"trackferry/internal/online"
	"trackferry/internal/store"
	"trackferry/internal/subsonic"
)

// Where the lists are kept.
const (
	HomeLocal  = "local"
	HomeServer = "server" // the music server that provides the library
	homeLegacy = "feiniu" // what HomeServer was called while 飞牛音乐 was the only server
)

const (
	settingHome   = "lists.home"
	settingSeeded = "lists.seeded" // the library's favourites were copied in once
)

// What a song of a list can do now.
const (
	StateLibrary = "library" // in the library
	StateOnline  = "online"  // an online song whose platform is switched on
	StateMissing = "missing" // neither, for now
)

// Ref prefixes.
const (
	refLibrary = "lib:"
	refOnline  = "on:"
)

// localPrefix marks the ID of a playlist kept here; a server's are its own IDs.
const localPrefix = "local:"

// Sources says which online platforms are switched on (online.Service).
type Sources interface {
	Enabled(name string) bool
	Order() []string // those switched on, in the order songs are looked for
	// Dead says why a song does not play, when it was found so a short while ago.
	Dead(key, title, artist string) (string, bool)
}

// Song is a song to put into a list: of the library, online, or known only by name.
type Song struct {
	Track      int64  `json:"track_id,omitempty"`
	Key        string `json:"key,omitempty"` // an online song, as search shows it
	Title      string `json:"title,omitempty"`
	Artist     string `json:"artist,omitempty"`
	Album      string `json:"album,omitempty"`
	DurationMS int64  `json:"duration_ms,omitempty"`
}

// Entry is one song of a list as it stands.
type Entry struct {
	Ref        string           `json:"ref"`
	Title      string           `json:"title"`
	Artist     string           `json:"artist"`
	Album      string           `json:"album,omitempty"`
	DurationMS int64            `json:"duration_ms,omitempty"`
	State      string           `json:"state"`
	Track      *store.TrackRow  `json:"track,omitempty"`     // StateLibrary
	Cover      string           `json:"cover,omitempty"`     // a song not in the library: its platform's cover, if it gave one
	Key        string           `json:"key,omitempty"`       // an online song
	Source     string           `json:"source,omitempty"`    // its platform
	Origin     string           `json:"origin,omitempty"`    // Subsonic 条目的来源分类标识
	Locations  []PlaylistSource `json:"locations,omitempty"` // which collections hold it
	// ByName: its own platform cannot play it (QQ, or one switched off), so it is looked for by
	// title and artist on those switched on when its turn comes. Key is then online.NameKey.
	ByName bool `json:"by_name,omitempty"`
	// Why an online song is StateMissing: it was found not to play a short while ago, on its own
	// platform and by name on the others.
	Why   string `json:"why,omitempty"`
	saved string
}

// List is a playlist. The JSON is as 飞牛音乐 named it, which the pages already read.
type List struct {
	ID     string `json:"guid"`
	Name   string `json:"name"`
	Cover  string `json:"coverId,omitempty"`
	Tracks int    `json:"trackCount"`
	Local  bool   `json:"local,omitempty"`
	From   string `json:"from,omitempty"` // the server it is on, when several are switched on
	// Read-only lists: a 网易云 playlist copied here ("mirror"), or a chart ("chart").
	Kind      string `json:"kind,omitempty"`
	ReadOnly  bool   `json:"read_only,omitempty"`
	Source    string `json:"source,omitempty"` // netease | kuwo | kugou | qq
	Liked     bool   `json:"liked,omitempty"`  // the 网易云 account's 我喜欢的音乐
	SyncedMS  int64  `json:"synced_ms,omitempty"`
	SyncError string `json:"sync_error,omitempty"`
	Library   int    `json:"library,omitempty"` // how many of its songs the library has, when known
}

// Errors for people.
var (
	ErrNotLinked  = errors.New("收藏和歌单存在曲库服务器上，可它现在没有连接；设置里把收藏和歌单改存本地就行")
	ErrOnline     = errors.New("这首是在线歌，曲库服务器存不了；设置里把收藏和歌单改存本地就行")
	ErrReadOnly   = errors.New("收藏和歌单现在存在曲库服务器上，歌单要到那边建、改、删")
	ErrNoSong     = errors.New("不知道是哪首歌")
	ErrGoneSong   = errors.New("找不到这首歌了，请重新搜索")
	ErrNoList     = errors.New("没有这个歌单了")
	ErrMirror     = errors.New("网易云的歌单只能看不能改")
	ErrChart      = errors.New("榜单只能看不能改；想改就先存成歌单")
	ErrQueued     = errors.New("正在转存到曲库，完成后自动加入歌单")
	ErrListLocked = errors.New("这个歌单有专人管理，要删歌请在 App 里删")
)

// ListLockedError 表示受管理者保护的歌单拒绝来自家庭设备（语音）的删歌请求。
type ListLockedError struct {
	Name string
}

func (e *ListLockedError) Error() string {
	name := strings.TrimSpace(e.Name)
	if name == "" {
		return ErrListLocked.Error()
	}
	return name + "有专人管理，要删歌请在 App 里删"
}

func (e *ListLockedError) Unwrap() error { return ErrListLocked }

// Acquirer 描述将在线曲目后台转存并在扫描后自动回写远端曲库收藏与歌单的能力。
type Acquirer interface {
	CanAutoFavorite(ctx context.Context) bool
	CanAutoPlaylist(ctx context.Context) bool
	EnqueueForLists(ctx context.Context, key, title, artist, album string, favTargets, playlistIDs []string) error
}

// OriginResolver 依据音源所属服务端声明的类型解析条目的来源平台（subsonic.Manager）。
type OriginResolver interface {
	ResolveIDOrigin(source, songID string) string
}

// NotFound is a playlist name that matched none.
type NotFound struct {
	Name string
	Have []List
}

func (e *NotFound) Error() string {
	if len(e.Have) == 0 {
		return "还没有歌单"
	}
	return "没有叫“" + e.Name + "”的歌单，有" + Names(e.Have)
}

// Service is safe for concurrent use.
type Service struct {
	St     *store.Store
	Lib    *library.Library
	Online Sources // nil: no online songs
	Log    *slog.Logger

	Netease      *online.Netease     // reads the 网易云 playlists copied here; nil: none
	Charts       *online.ChartReader // nil: no charts
	Catalog      *online.Catalog     // online albums and artists; nil: none
	Acquire      Acquirer            // 在线曲目自动转存与回写服务；nil 表示未启用
	Origins      OriginResolver      // 为旧记录补齐 Subsonic 条目的来源平台；nil 时按未知服务端类型处理
	DefaultCover []byte
	Event        func(kind string, data map[string]any) // tells of what happened (event push); nil: nobody

	mu          sync.Mutex
	home        string
	favoriteMu  sync.Mutex
	createMu    sync.Mutex
	randomMu    sync.Mutex
	randomRules map[string][]string // canonical playlist id → last known member paths
	syncing     map[int64]bool      // the mirrors being read now

	prepared sync.Map // chart id → the AtMS of the reading whose online songs are kept known
	shelves  shelfCache
}

// remote is the server that provides the library now, nil when none does.
func (s *Service) remote() library.Server {
	if s.Lib == nil {
		return nil
	}
	return s.Lib.Active(context.Background())
}

func (s *Service) linked() bool { return s.remote() != nil }

// listOn finds the server a playlist is on, and its ID there: "kind~ID" for a server not first
// in the order, the bare ID for the first. (Not "/": IDs go into URLs.)
func (s *Service) listOn(ctx context.Context, id string) (library.Server, string, error) {
	if kind, raw, ok := strings.Cut(id, "~"); ok {
		for _, r := range s.Lib.On(ctx) {
			if r.Kind() == kind {
				return r, raw, nil
			}
		}
		// The list names a server that is off now: another server holding a list by that ID
		// would be the wrong list.
		for _, r := range s.Lib.Servers {
			if r.Kind() == kind {
				return nil, "", fmt.Errorf("这张歌单在%s上，%s现在没有接上", r.Name(), r.Name())
			}
		}
	}
	r, err := s.server()
	return r, id, err
}

// copyOn is the copy of a library song that r holds. Songs kept before paths named their
// server belong to whichever is on.
func (s *Service) copyOn(r library.Server, id int64) (store.TrackRow, bool) {
	if t, ok := s.Lib.CopyOn(id, r.Kind()); ok {
		return t, true
	}
	t, ok := s.Lib.Track(id)
	return t, ok && r.Kind() == library.KindFeiniu && t.GUID != "" && s.Lib.ServerOf(t.Path) == nil
}

// server is the server the lists are kept on, or why there is none.
func (s *Service) server() (library.Server, error) {
	if r := s.remote(); r != nil {
		return r, nil
	}
	return nil, ErrNotLinked
}

// Start settles where the lists are kept. The first time: on the library's server when one is
// linked, as before, otherwise here. That is then remembered, so linking a server later moves
// nothing.
func (s *Service) Start(ctx context.Context) error {
	if err := s.loadRandomRules(ctx); err != nil {
		return err
	}
	h, err := s.St.Setting(ctx, settingHome)
	if err != nil {
		return err
	}
	if h == homeLegacy {
		h = HomeServer
	}
	if h != HomeLocal && h != HomeServer {
		h = HomeLocal
		if s.linked() {
			h = HomeServer
		}
		if err := s.St.SetSetting(ctx, settingHome, h); err != nil {
			return err
		}
	}
	s.mu.Lock()
	s.home = h
	s.mu.Unlock()
	return s.useLocal(ctx)
}

// Home is where the lists are kept.
func (s *Service) Home() string {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.home == "" {
		return HomeLocal
	}
	return s.home
}

func (s *Service) local() bool { return s.Home() == HomeLocal }

// Linked reports whether a server is there to copy from or keep the lists on.
func (s *Service) Linked() bool { return s.linked() }

// SetHome keeps the lists here or on the library's server from now on. Nothing is moved: the
// other side keeps what it has; CopyFromServer brings the server's here.
func (s *Service) SetHome(ctx context.Context, h string) error {
	switch h {
	case HomeLocal:
	case HomeServer, homeLegacy:
		h = HomeServer
		if !s.linked() {
			return errors.New("曲库现在没有连着音乐服务器")
		}
	default:
		return errors.New("只能存本地或曲库服务器")
	}
	if err := s.St.SetSetting(ctx, settingHome, h); err != nil {
		return err
	}
	s.mu.Lock()
	s.home = h
	s.mu.Unlock()
	return nil
}

// Ready says why the lists cannot be read, or nil.
func (s *Service) Ready() error {
	if !s.local() && !s.linked() {
		return ErrNotLinked
	}
	return nil
}

// useLocal shows the favourites kept here on the library. The first time, the songs the
// library marks as favourites come along: the music folder's, and a server's as of the last sync.
func (s *Service) useLocal(ctx context.Context) error {
	fav, err := s.St.Favorites(ctx)
	if err != nil {
		return err
	}
	if v, _ := s.St.Setting(ctx, settingSeeded); v == "" {
		rows, err := s.St.FavoriteTracks(ctx)
		if err != nil {
			return err
		}
		items := make([]store.ListItem, 0, len(rows))
		for _, t := range rows {
			if !s.local() && t.GUID != "" {
				continue // already represented by the remote collection
			}
			items = append(items, store.ListItem{Ref: refLibrary + t.Path, Title: t.Title, Artist: t.Artist, Album: t.Album, DurationMS: t.DurationMS})
		}
		if _, err := s.St.AddListItems(ctx, fav.ID, items); err != nil && !errors.Is(err, store.ErrListFull) {
			return err
		}
		if err := s.St.SetSetting(ctx, settingSeeded, "1"); err != nil {
			return err
		}
	}
	return s.favoriteMarks(ctx)
}

// mark puts the favourites kept here on the library.
func (s *Service) markLocal(ctx context.Context) error {
	fav, err := s.St.Favorites(ctx)
	if err != nil {
		return err
	}
	items, err := s.St.ListItems(ctx, fav.ID)
	if err != nil {
		return err
	}
	marks := map[string]bool{}
	for _, it := range items {
		if p, ok := strings.CutPrefix(it.Ref, refLibrary); ok {
			marks[p] = true
		}
	}
	s.Lib.SetCombinedMarks(marks)
	return nil
}

// resolve says what a song of a list kept here can do now. The library comes first: a song
// that moved, or an online one the library has by now, plays from the library.
func (s *Service) resolve(it store.ListItem) Entry {
	e := Entry{Ref: it.Ref, Title: it.Title, Artist: it.Artist, Album: it.Album, DurationMS: it.DurationMS, State: StateMissing, saved: it.Song}
	if p, ok := strings.CutPrefix(it.Ref, refLibrary); ok {
		if t, ok := s.Lib.ByPath(p); ok {
			e.State, e.Track = StateLibrary, &t
			return e
		}
	}
	if strings.TrimSpace(it.Title) != "" {
		if t, ok := s.Lib.Locate(it.Title, it.Artist); ok {
			e.State, e.Track = StateLibrary, &t
			return e
		}
	}
	if it.Song != "" {
		var c struct {
			Cover  string `json:"cover"`
			Origin string `json:"origin"`
		}
		if json.Unmarshal([]byte(it.Song), &c) == nil {
			e.Cover = c.Cover
			e.Origin = c.Origin
		}
	}
	if k, ok := strings.CutPrefix(it.Ref, refOnline); ok {
		e.Key = k
		var songID string
		e.Source, songID, _ = strings.Cut(k, ":")
		if e.Origin == "" && strings.HasPrefix(e.Source, subsonic.Prefix) {
			if s.Origins != nil {
				e.Origin = s.Origins.ResolveIDOrigin(e.Source, songID)
			} else {
				e.Origin = subsonic.ResolveIDOrigin("", songID)
			}
		}
		if s.Online != nil && s.Online.Enabled(e.Source) {
			e.State = StateOnline
			return s.notDead(e)
		}
	}
	// Its own platform cannot play it: those switched on are asked by name when it is played.
	if strings.TrimSpace(it.Title) != "" && s.Online != nil && len(s.Online.Order()) > 0 {
		e.State, e.ByName, e.Key = StateOnline, true, online.NameKey(it.Title, it.Artist)
		return s.notDead(e)
	}
	return e
}

// notDead leaves out of what plays an online song found not to play a short while ago.
func (s *Service) notDead(e Entry) Entry {
	if why, dead := s.Online.Dead(e.Key, e.Title, e.Artist); dead {
		e.State, e.Why = StateMissing, why
	}
	return e
}

// fromRemote says what a song of a server's lists can do now.
func (s *Service) fromRemote(r library.Server, f library.RemoteSong) Entry {
	p := r.Prefix() + f.GUID
	e := Entry{Ref: refLibrary + p, Title: f.Title, Artist: f.Artist, Album: f.Album, DurationMS: f.DurationMS, State: StateMissing}
	if t, ok := s.Lib.ByPath(p); ok {
		e.State, e.Track = StateLibrary, &t
		e.Title, e.Artist = t.Title, t.Artist
	}
	return e
}

// item turns a song into what a list kept here holds.
func (s *Service) item(ctx context.Context, sg Song) (store.ListItem, error) {
	switch {
	case sg.Track != 0:
		t, ok := s.Lib.Track(sg.Track)
		if !ok {
			return store.ListItem{}, ErrGoneSong
		}
		return store.ListItem{Ref: refLibrary + t.Path, Title: t.Title, Artist: t.Artist, Album: t.Album, DurationMS: t.DurationMS}, nil
	case sg.Key != "":
		// 榜单、歌单里本平台放不了的歌，前端给的是按歌名找的键：按歌名、歌手记下即可。
		if title, artist, byName := online.ByName(sg.Key); byName {
			if strings.TrimSpace(title) == "" {
				return store.ListItem{}, ErrGoneSong
			}
			return store.ListItem{Title: strings.TrimSpace(title), Artist: strings.TrimSpace(artist), Album: strings.TrimSpace(sg.Album), DurationMS: sg.DurationMS}, nil
		}
		raw, ok, err := s.St.RecallOnline(ctx, sg.Key)
		if err != nil {
			return store.ListItem{}, err
		}
		var o online.Saved
		if !ok || json.Unmarshal([]byte(raw), &o) != nil || o.Source+":"+o.ID != sg.Key {
			// 早先记下的在线歌已过期：带了歌名就按歌名、歌手记下，放的时候再找。
			if strings.TrimSpace(sg.Title) != "" {
				return store.ListItem{Title: strings.TrimSpace(sg.Title), Artist: strings.TrimSpace(sg.Artist), Album: strings.TrimSpace(sg.Album), DurationMS: sg.DurationMS}, nil
			}
			return store.ListItem{}, ErrGoneSong
		}
		return store.ListItem{Ref: refOnline + sg.Key, Title: o.Title, Artist: o.Artist, Album: o.Album, DurationMS: o.ListedMS, Song: raw}, nil
	case strings.TrimSpace(sg.Title) != "":
		return store.ListItem{Title: strings.TrimSpace(sg.Title), Artist: strings.TrimSpace(sg.Artist), Album: strings.TrimSpace(sg.Album), DurationMS: sg.DurationMS}, nil
	}
	return store.ListItem{}, ErrNoSong
}

func (s *Service) entries(ctx context.Context, id int64) ([]Entry, error) {
	items, err := s.St.ListItems(ctx, id)
	if err != nil {
		return nil, err
	}
	out := make([]Entry, 0, len(items))
	for _, it := range items {
		out = append(out, s.resolve(it))
	}
	return out, nil
}

func sameItem(a, b store.ListItem) bool {
	if a.Ref != "" || b.Ref != "" {
		return a.Ref == b.Ref
	}
	return names.Norm(a.Title) == names.Norm(b.Title) && names.Norm(a.Artist) == names.Norm(b.Artist)
}

func localID(id string) (int64, bool) {
	v, ok := strings.CutPrefix(id, localPrefix)
	if !ok {
		return 0, false
	}
	n, err := strconv.ParseInt(v, 10, 64)
	return n, err == nil && n > 0
}

// Playlists are the playlists, the oldest first, then the 网易云 ones copied here.
func (s *Service) Playlists(ctx context.Context) ([]List, error) {
	out, err := s.writable(ctx)
	if err != nil {
		return nil, err
	}
	ms, err := s.Mirrors(ctx)
	if err != nil {
		return nil, err
	}
	return append(out, ms...), nil
}

// writable are the playlists that can be changed: those kept here or on the library server.
func (s *Service) writable(ctx context.Context) ([]List, error) {
	if err := s.Ready(); err != nil {
		return nil, err
	}
	out := []List{}
	if !s.local() {
		// The playlists of every server switched on. Those of the first keep their own IDs (as
		// they had while it was the only one); the others' carry the server's kind.
		on := s.Lib.On(ctx)
		if len(on) == 0 {
			return nil, ErrNotLinked
		}
		read := 0
		var failed error
		for i, r := range on {
			all, err := r.Playlists(ctx)
			if err != nil {
				failed = fmt.Errorf("没能读到%s的歌单：%w", r.Name(), err)
				continue
			}
			read++
			for _, p := range all {
				l := List{ID: p.GUID, Name: p.Name, Cover: p.Cover, Tracks: p.Tracks}
				if i > 0 {
					l.ID = r.Kind() + "~" + p.GUID
				}
				if len(on) > 1 {
					l.From = r.Name()
				}
				out = append(out, l)
			}
		}
		if read == 0 {
			return nil, failed
		}
		return out, nil
	}
	return s.localPlaylists(ctx)
}

func (s *Service) localPlaylists(ctx context.Context) ([]List, error) {
	rows, err := s.St.Lists(ctx)
	if err != nil {
		return nil, err
	}
	out := make([]List, 0, len(rows))
	for _, l := range rows {
		out = append(out, List{ID: localPrefix + strconv.FormatInt(l.ID, 10), Name: l.Name, Tracks: l.Count, Local: true})
	}
	return out, nil
}

type PlaylistSource struct {
	ID        string `json:"id"`
	Name      string `json:"name"`
	CanCreate bool   `json:"can_create,omitempty"`
}

// PlaylistSources lists the locations that can be browsed independently of favourites.
func (s *Service) PlaylistSources(ctx context.Context) []PlaylistSource {
	out := []PlaylistSource{{ID: HomeLocal, Name: "TrackFerry 本地", CanCreate: true}}
	for _, r := range s.Lib.On(ctx) {
		_, canCreate := r.(library.PlaylistCreator)
		out = append(out, PlaylistSource{ID: r.Kind(), Name: r.Name(), CanCreate: canCreate})
	}
	return out
}

// BrowsePlaylists reads just the collection the user selected.
func (s *Service) BrowsePlaylists(ctx context.Context, source string) ([]List, error) {
	if source == HomeLocal {
		return s.localPlaylists(ctx)
	}
	for _, r := range s.Lib.On(ctx) {
		if r.Kind() == source {
			return remotePlaylists(ctx, r)
		}
	}
	return nil, ErrNotLinked
}

func remotePlaylists(ctx context.Context, r library.Server) ([]List, error) {
	all, err := r.Playlists(ctx)
	if err != nil {
		return nil, fmt.Errorf("没能读到%s的歌单：%w", r.Name(), err)
	}
	out := make([]List, 0, len(all))
	for _, p := range all {
		out = append(out, List{ID: r.Kind() + "~" + p.GUID, Name: p.Name, Cover: p.Cover, Tracks: p.Tracks, From: r.Name()})
	}
	return out, nil
}

// Playlist is one playlist and its songs.
func (s *Service) Playlist(ctx context.Context, id string) (List, []Entry, error) {
	if aid, ok := strings.CutPrefix(id, libAlbumPrefix); ok {
		return s.libraryAlbum(ctx, aid)
	}
	l, es, err := s.playlist(ctx, id)
	if err == nil && s.PlaylistListening(ctx, id).ByTitle {
		sortPlaylist(es)
	}
	return l, es, err
}

// libAlbumPrefix 开头的是曲库里的一张专辑：顺序与进度、不参与随机这些设置和歌单共用一套，
// 按这个键记。
const libAlbumPrefix = "libalbum:"

// AlbumKey 是曲库专辑在顺序与进度、随机排除里用的键。
func AlbumKey(id string) string { return libAlbumPrefix + id }

// libraryAlbum 把曲库的一张专辑当成一张只读歌单列出来；排序和专辑页一致。
func (s *Service) libraryAlbum(ctx context.Context, id string) (List, []Entry, error) {
	if s.Lib == nil || id == "" {
		return List{}, nil, ErrNoList
	}
	a, ts := s.Lib.AlbumTracks(id)
	if a.ID == "" {
		return List{}, nil, ErrNoList
	}
	if s.PlaylistListening(ctx, AlbumKey(id)).ByTitle {
		library.ByTitle(ts)
	}
	es := make([]Entry, 0, len(ts))
	for _, t := range ts {
		es = append(es, Entry{Ref: refLibrary + t.Path, Title: t.Title, Artist: t.Artist, Album: t.Album, DurationMS: t.DurationMS, State: StateLibrary, Track: &t})
	}
	return List{ID: AlbumKey(id), Name: a.Name, Tracks: len(es)}, es, nil
}

func (s *Service) playlist(ctx context.Context, id string) (List, []Entry, error) {
	if n, ok := mirrorID(id); ok {
		return s.mirror(ctx, n)
	}
	if p, k, ok := chartID(id); ok {
		return s.Chart(ctx, p, k)
	}
	if _, _, _, ok := shelfID(id); ok {
		return s.Shelf(ctx, id)
	}
	if n, ok := localID(id); ok {
		l, err := s.St.List(ctx, n)
		if errors.Is(err, store.ErrNoList) || err == nil && l.Kind != store.ListPlaylist {
			return List{}, nil, ErrNoList
		}
		if err != nil {
			return List{}, nil, err
		}
		es, err := s.entries(ctx, n)
		return List{ID: id, Name: l.Name, Tracks: l.Count, Local: true}, es, err
	}
	if s.local() && !strings.Contains(id, "~") {
		return List{}, nil, ErrNoList
	}
	r, raw, err := s.listOn(ctx, id)
	if err != nil {
		return List{}, nil, err
	}
	all, err := remotePlaylists(ctx, r)
	if err != nil {
		return List{}, nil, err
	}
	for _, p := range all {
		if p.ID != r.Kind()+"~"+raw {
			continue
		}
		p.ID = id
		songs, err := r.PlaylistSongs(ctx, raw)
		if err != nil {
			return p, nil, fmt.Errorf("没能读到歌单“%s”：%w", p.Name, err)
		}
		out := make([]Entry, 0, len(songs))
		for _, f := range songs {
			out = append(out, s.fromRemote(r, f))
		}
		return p, out, nil
	}
	return List{}, nil, ErrNoList
}

// Find picks a playlist by what was said: the same name, then one holding the other, then one
// with a single character misheard. Without a name, the only playlist there is.
func (s *Service) Find(ctx context.Context, name string) (List, error) {
	all, unavailable, source, title, err := s.voicePlaylists(ctx, name)
	if err != nil {
		return List{}, err
	}
	if hits := exactVoicePlaylists(all, title); len(hits) != 0 {
		return s.preferPlaylist(ctx, hits, title)
	}
	if source != "" {
		return pick(all, title)
	}
	ms, _ := s.Mirrors(ctx)
	if len(unavailable) != 0 && len(all) == 0 && len(ms) == 0 {
		return List{}, fmt.Errorf("没能读到%s的歌单", unavailable[0].Name)
	}
	if name != "" && len(all) > 0 {
		// One that can be changed wins over a 网易云 one of the same name.
		if p, err := pick(all, name); err == nil {
			return p, nil
		} else if _, nf := err.(*NotFound); !nf {
			return List{}, err
		}
	}
	all = append(all, ms...)
	if len(all) == 0 {
		return List{}, &NotFound{Name: name}
	}
	if name == "" {
		if len(all) == 1 {
			return all[0], nil
		}
		return List{}, errors.New("没说是哪个歌单，有" + Names(all))
	}
	return pick(all, name)
}

// pick is the one of all that name means.
func pick(all []List, name string) (List, error) {
	want := names.Norm(name)
	for _, same := range []func(string) bool{
		func(s string) bool { return s == want || s == want+"歌单" },
		func(s string) bool { return s != "" && (strings.Contains(s, want) || strings.Contains(want, s)) },
		func(s string) bool { return nearly(s, want) },
	} {
		var hit []List
		for _, p := range all {
			if want != "" && same(names.Norm(p.Name)) {
				hit = append(hit, p)
			}
		}
		if len(hit) == 1 {
			return hit[0], nil
		}
		if len(hit) > 1 {
			return List{}, errors.New("有几个歌单都像“" + name + "”：" + Names(hit) + "，说全名")
		}
	}
	return List{}, &NotFound{Name: name, Have: all}
}

// nearly reports names of three or more characters with one misheard.
func nearly(a, b string) bool {
	x, y := []rune(a), []rune(b)
	if len(x) != len(y) || len(x) < 3 {
		return false
	}
	n := 0
	for i := range x {
		if x[i] != y[i] {
			n++
		}
	}
	return n == 1
}

// Names lists a few playlists for saying aloud.
func Names(ps []List) string {
	var s []string
	for _, p := range ps[:min(5, len(ps))] {
		s = append(s, p.Name)
	}
	out := strings.Join(s, "、")
	if len(ps) > 5 {
		out += fmt.Sprintf(" 等 %d 个", len(ps))
	}
	return out
}

// Put adds a song to a playlist, or takes it out; changed is false when it was that way already.
func (s *Service) Put(ctx context.Context, id string, sg Song, on bool) (changed bool, err error) {
	defer func() {
		if changed {
			s.refreshRandomRule(ctx, id)
		}
	}()
	if err := readOnly(id); err != nil {
		return false, err
	}
	if n, ok := localID(id); ok {
		l, err := s.St.List(ctx, n)
		if errors.Is(err, store.ErrNoList) || err == nil && l.Kind != store.ListPlaylist {
			return false, ErrNoList
		}
		if err != nil {
			return false, err
		}
		it, err := s.item(ctx, sg)
		if err != nil {
			return false, err
		}
		if !on {
			return s.St.RemoveListItem(ctx, n, it)
		}
		added, err := s.St.AddListItems(ctx, n, []store.ListItem{it})
		return added > 0, err
	}
	if s.local() && !strings.Contains(id, "~") {
		return false, ErrNoList
	}
	r, raw, err := s.listOn(ctx, id)
	if err != nil {
		return false, err
	}
	trackID := sg.Track
	var onlineItem store.ListItem
	if trackID == 0 {
		it, ierr := s.item(ctx, sg)
		if ierr != nil {
			return false, ierr
		}
		onlineItem = it
		if strings.TrimSpace(it.Title) != "" {
			if found, ok := s.Lib.Locate(it.Title, it.Artist); ok {
				trackID = found.ID
			}
		}
	}
	if trackID == 0 {
		if on && s.Acquire != nil && s.Acquire.CanAutoPlaylist(ctx) {
			canonicalID := r.Kind() + "~" + raw
			if qerr := s.Acquire.EnqueueForLists(ctx, sg.Key, onlineItem.Title, onlineItem.Artist, onlineItem.Album, nil, []string{canonicalID}); qerr == nil {
				return false, ErrQueued
			}
		}
		return false, ErrOnline
	}
	t, ok := s.copyOn(r, trackID)
	if !ok {
		if sg.Track == 0 && on && s.Acquire != nil && s.Acquire.CanAutoPlaylist(ctx) {
			canonicalID := r.Kind() + "~" + raw
			if qerr := s.Acquire.EnqueueForLists(ctx, sg.Key, onlineItem.Title, onlineItem.Artist, onlineItem.Album, nil, []string{canonicalID}); qerr == nil {
				return false, ErrQueued
			}
		}
		return false, fmt.Errorf("%s里没有这首歌，进不了那边的歌单", r.Name())
	}
	return r.PutInPlaylist(ctx, raw, t.GUID, on)
}

// PutNamed is Put for a playlist named aloud; list is the playlist's own name.
func (s *Service) PutNamed(ctx context.Context, sg Song, name string, on bool) (list string, changed bool, err error) {
	list, results, err := s.WriteNamed(ctx, sg, name, on)
	if err != nil {
		return "", false, err
	}
	ok, n, _ := WriteCounts(results)
	if ok == 0 && len(results) > 0 {
		if len(results) == 1 && results[0].Message == ErrMirror.Error() {
			return list, false, ErrMirror
		}
		return list, false, errors.New(results[0].Message)
	}
	return list, n > 0, nil
}

// MaxName bounds a playlist's name, in characters.
const MaxName = 40

func cleanName(name string) (string, error) {
	name = strings.Join(strings.Fields(name), " ")
	if name == "" || utf8.RuneCountInString(name) > MaxName {
		return "", badName(fmt.Sprintf("歌单名要在 1 到 %d 字之间", MaxName))
	}
	return name, nil
}

// Create makes an empty playlist kept here.
func (s *Service) Create(ctx context.Context, name string) (List, error) {
	if !s.local() {
		return List{}, ErrReadOnly
	}
	return s.CreateLocal(ctx, name)
}

// CreateLocal makes a TrackFerry playlist regardless of where favourites are stored.
func (s *Service) CreateLocal(ctx context.Context, name string) (List, error) {
	name, err := cleanName(name)
	if err != nil {
		return List{}, err
	}
	all, err := s.St.Lists(ctx)
	if err != nil {
		return List{}, err
	}
	for _, l := range all {
		if names.Norm(l.Name) == names.Norm(name) {
			return List{}, badName("已经有叫“" + l.Name + "”的歌单了")
		}
	}
	l, err := s.St.CreateList(ctx, name)
	if err != nil {
		return List{}, err
	}
	return List{ID: localPrefix + strconv.FormatInt(l.ID, 10), Name: l.Name, Local: true}, nil
}

// Rename names a playlist kept here anew.
func (s *Service) Rename(ctx context.Context, id, name string) error {
	if err := readOnly(id); err != nil {
		return err
	}
	n, ok := localID(id)
	if !ok {
		return ErrReadOnly
	}
	name, err := cleanName(name)
	if err != nil {
		return err
	}
	if err := s.St.RenameList(ctx, n, name); errors.Is(err, store.ErrNoList) {
		return ErrNoList
	} else {
		return err
	}
}

// Delete removes a playlist kept here.
func (s *Service) Delete(ctx context.Context, id string) error {
	if n, ok := mirrorID(id); ok {
		if err := s.St.DeleteMirror(ctx, n); errors.Is(err, store.ErrNoList) {
			return ErrNoList
		} else {
			return err
		}
	}
	if err := readOnly(id); err != nil {
		return err
	}
	n, ok := localID(id)
	if !ok {
		return ErrReadOnly
	}
	if err := s.St.DeleteList(ctx, n); errors.Is(err, store.ErrNoList) {
		return ErrNoList
	} else {
		return err
	}
}

// Add puts songs at the end of a playlist kept here, or of the favourites with id
// "favorites"; songs it holds already are skipped. Songs known only by name are welcome.
func (s *Service) Add(ctx context.Context, id string, songs []Song) (added int, err error) {
	defer func() {
		if added > 0 {
			s.refreshRandomRule(ctx, id)
		}
	}()
	if err := readOnly(id); err != nil {
		return 0, err
	}
	var n int64
	switch {
	case id == "favorites":
		fav, err := s.St.Favorites(ctx)
		if err != nil {
			return 0, err
		}
		n = fav.ID
	default:
		var ok bool
		if n, ok = localID(id); !ok {
			return 0, ErrReadOnly
		}
	}
	items := make([]store.ListItem, 0, len(songs))
	for _, sg := range songs {
		it, err := s.item(ctx, sg)
		if err != nil {
			continue
		}
		items = append(items, it)
	}
	added, err = s.St.AddListItems(ctx, n, items)
	if errors.Is(err, store.ErrNoList) {
		return 0, ErrNoList
	}
	if id == "favorites" && added > 0 {
		if e := s.favoriteMarks(ctx); e != nil && err == nil {
			err = e
		}
	}
	return added, err
}

// Copied is what CopyFromServer brought over.
type Copied struct {
	Favorites        int               `json:"favorites"`
	Lists            int               `json:"lists"`
	Songs            int               `json:"songs"`
	IDMap            map[string]string `json:"id_map,omitempty"`
	ManagersMigrated int               `json:"managers_migrated,omitempty"`
	ManagersDropped  []string          `json:"managers_dropped,omitempty"`
}

// CopyFromServer copies the library server's favourites and playlists here. The server keeps them; a playlist
// of the same name here gets the songs it lacks.
func (s *Service) CopyFromServer(ctx context.Context) (Copied, error) {
	var c Copied
	on := s.Lib.On(ctx)
	if len(on) == 0 {
		return c, errors.New("曲库现在没有连着音乐服务器")
	}
	// Every server switched on, in order; a playlist two servers both have becomes one.
	for _, r := range on {
		if err := s.copyFrom(ctx, r, &c); err != nil {
			return c, err
		}
	}
	if s.local() {
		return c, s.favoriteMarks(ctx)
	}
	return c, nil
}

func (s *Service) copyFrom(ctx context.Context, r library.Server, c *Copied) error {
	toItems := func(songs []library.RemoteSong) []store.ListItem {
		out := make([]store.ListItem, 0, len(songs))
		for _, f := range songs {
			e := s.fromRemote(r, f)
			if e.Track != nil {
				e.Ref = refLibrary + e.Track.Path // the copy shown: a song two servers hold is kept once
			}
			out = append(out, store.ListItem{Ref: e.Ref, Title: e.Title, Artist: e.Artist, Album: e.Album, DurationMS: e.DurationMS})
		}
		return out
	}
	songs, err := r.Favorites(ctx)
	if err != nil {
		return fmt.Errorf("没能读到%s的收藏：%w", r.Name(), err)
	}
	fav, err := s.St.Favorites(ctx)
	if err != nil {
		return err
	}
	n, err := s.St.AddListItems(ctx, fav.ID, toItems(songs))
	c.Favorites += n
	if err != nil && !errors.Is(err, store.ErrListFull) {
		return err
	}
	all, err := r.Playlists(ctx)
	if err != nil {
		return fmt.Errorf("没能读到%s的歌单：%w", r.Name(), err)
	}
	have, err := s.St.Lists(ctx)
	if err != nil {
		return err
	}
	for _, p := range all {
		songs, err := r.PlaylistSongs(ctx, p.GUID)
		if err != nil {
			return fmt.Errorf("没能读到歌单“%s”：%w", p.Name, err)
		}
		var id int64
		for _, l := range have {
			if names.Norm(l.Name) == names.Norm(p.Name) {
				id = l.ID
			}
		}
		oldID := r.Kind() + "~" + p.GUID
		if id == 0 {
			name, err := cleanName(p.Name)
			if err != nil {
				name = r.Name() + "的歌单"
				if r := []rune(strings.TrimSpace(p.Name)); len(r) > 0 {
					name = string(r[:min(MaxName, len(r))])
				}
			}
			l, err := s.St.CreateList(ctx, name)
			if err != nil {
				return err
			}
			id = l.ID
			have = append(have, l)
			c.Lists++

			// 搬迁歌单管理者。
			newID := strconv.FormatInt(l.ID, 10)
			if c.IDMap == nil {
				c.IDMap = map[string]string{}
			}
			c.IDMap[oldID] = newID
			migrated := false
			for _, candidateOld := range []string{oldID, p.GUID} {
				if candidateOld == "" || candidateOld == newID {
					continue
				}
				if ms, merr := s.St.ListManagers(ctx, candidateOld); merr == nil && len(ms) > 0 {
					if err := s.St.MoveListManagers(ctx, candidateOld, newID); err == nil {
						migrated = true
					}
				}
			}
			if migrated {
				c.ManagersMigrated++
			}
		} else {
			// 同名合并到本地已有歌单：无法一一对照，丢掉旧远端歌单管理者并告知管理员
			dropped := false
			for _, candidateOld := range []string{oldID, p.GUID} {
				if candidateOld == "" {
					continue
				}
				if ms, merr := s.St.ListManagers(ctx, candidateOld); merr == nil && len(ms) > 0 {
					_ = s.St.DeleteListManagers(ctx, candidateOld)
					dropped = true
				}
			}
			if dropped {
				c.ManagersDropped = append(c.ManagersDropped, p.Name)
			}
		}
		n, err := s.St.AddListItems(ctx, id, toItems(songs))
		c.Songs += n
		if err != nil && !errors.Is(err, store.ErrListFull) {
			return err
		}
	}
	if s.local() {
		return s.favoriteMarks(ctx)
	}
	return nil
}

// Prepare gets the online songs of a list ready for online.Service.Take: what a list keeps
// keeps them known after the platform's search has long forgotten them.
func (s *Service) Prepare(ctx context.Context, es []Entry) {
	keep := map[string]string{}
	for _, e := range es {
		if e.Key != "" && e.saved != "" && e.State == StateOnline && !e.ByName {
			keep[e.Key] = e.saved
		}
	}
	if err := s.St.RememberOnline(ctx, keep); err != nil && s.Log != nil {
		s.Log.Warn("列表　在线歌记不住", "原因", err)
	}
}

// Remove takes a song of a list out by what the list shows of it: its ref, or for a song known
// only by name, its title and artist. id is a playlist, or "favorites".
func (s *Service) Remove(ctx context.Context, id, ref, title, artist string) (removed bool, result error) {
	defer func() {
		if removed {
			s.refreshRandomRule(ctx, id)
		}
	}()
	if err := readOnly(id); err != nil {
		return false, err
	}
	if err := s.Ready(); err != nil {
		return false, err
	}
	it := store.ListItem{Ref: ref, Title: title, Artist: artist}
	if id == "favorites" {
		fav, err := s.St.Favorites(ctx)
		if err != nil {
			return false, err
		}
		changed, err := s.St.RemoveListItem(ctx, fav.ID, it)
		if p, ok := strings.CutPrefix(ref, refLibrary); ok && changed {
			s.Lib.Mark(p, false)
		}
		return changed, err
	}
	if n, ok := localID(id); ok {
		changed, err := s.St.RemoveListItem(ctx, n, it)
		if errors.Is(err, store.ErrNoList) {
			return false, ErrNoList
		}
		return changed, err
	}
	if s.local() && !strings.Contains(id, "~") {
		return false, ErrNoList
	}
	// A server: its songs are named by their ID there.
	r, raw, err := s.listOn(ctx, id)
	if err != nil {
		return false, err
	}
	p, _ := strings.CutPrefix(ref, refLibrary)
	// A song the list shows from this server is named by its ID there already, even when the
	// library shows another source's copy of it or has none.
	if guid, ok := strings.CutPrefix(p, r.Prefix()); ok && guid != "" && id != "favorites" {
		return r.PutInPlaylist(ctx, raw, guid, false)
	}
	shown, ok := s.Lib.ByPath(p)
	if !ok {
		return false, library.ErrNotRemote
	}
	if id == "favorites" {
		t := shown
		if !t.Favorite {
			return false, nil
		}
		_, err := s.Lib.SetFavorite(ctx, t.ID, false)
		return err == nil, err
	}
	t, ok := s.copyOn(r, shown.ID)
	if !ok {
		return false, library.ErrNotRemote
	}
	return r.PutInPlaylist(ctx, raw, t.GUID, false)
}

// ErrBadName: a list name that cannot be used (empty, too long, already taken). The error
// itself says why, for the page.
var ErrBadName = errors.New("歌单名不能用")

type badName string

func (b badName) Error() string { return string(b) }
func (badName) Unwrap() error   { return ErrBadName }
