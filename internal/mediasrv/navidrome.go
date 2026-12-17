package mediasrv

import (
	"context"
	"errors"
	"io"
	"net/http"
	"path/filepath"
	"strconv"
	"strings"
	"time"

	"trackferry/internal/library"
	"trackferry/internal/store"
	"trackferry/internal/subsonic"
)

// Navidrome is a Navidrome server as the library, through the Subsonic API: any server that
// speaks it and lists every song for an empty search works the same.
type Navidrome struct {
	base
	http *http.Client
}

// NewNavidrome reads the account kept in dir.
func NewNavidrome(dir string) (*Navidrome, error) {
	n := &Navidrome{base: base{kind: library.KindNavidrome, name: "Navidrome", prefix: "nd:", path: filepath.Join(dir, "navidrome.json")}, http: httpClient()}
	return n, n.load()
}

func (n *Navidrome) client() (*subsonic.Client, error) {
	a, err := n.account()
	if err != nil {
		return nil, err
	}
	u, err := subsonic.Base(a.URL)
	if err != nil {
		return nil, err
	}
	return subsonic.TokenClient(u, a.User, a.Salt, a.Token, n.http), nil
}

// words turns the Subsonic client's errors into this package's, where they mean the same.
func words(err error) error {
	switch {
	case errors.Is(err, subsonic.ErrUnreachable):
		return ErrUnreachable
	case errors.Is(err, subsonic.ErrTimeout):
		return ErrTimeout
	case errors.Is(err, subsonic.ErrSignIn):
		return ErrSignIn
	}
	return err
}

func (n *Navidrome) done(err error) error {
	err = words(err)
	n.note(err)
	return err
}

// Login signs in, step by step, and keeps a token made from the password (not the password).
func (n *Navidrome) Login(ctx context.Context, raw, user, password string) Report {
	s := newSteps()
	u, err := subsonic.Base(raw)
	if err != nil {
		return s.fail(StepAddress, ErrAddress)
	}
	s.ok(StepAddress, u.Host)
	user = strings.TrimSpace(user)
	if user == "" {
		return s.fail(StepSignIn, ErrNoUser)
	}
	salt, token := subsonic.Token(password)
	c := subsonic.TokenClient(u, user, salt, token, n.http)
	ctx, cancel := context.WithTimeout(ctx, 15*time.Second)
	defer cancel()
	info, err := c.Ping(ctx)
	switch {
	case errors.Is(err, subsonic.ErrSignIn):
		s.ok(StepConnect, "是 Subsonic 接口")
		return s.fail(StepSignIn, ErrSignIn)
	case err != nil:
		return s.fail(StepConnect, words(err))
	}
	kind := info.Type
	if kind == "" {
		kind = "Subsonic"
	} else if strings.EqualFold(kind, "navidrome") {
		kind = "Navidrome"
	}
	s.ok(StepConnect, strings.TrimSpace(kind+" "+info.ServerVersion))
	s.ok(StepSignIn, "用令牌登录，密码不保存")
	songs, err := c.Search(ctx, "", 1, 0)
	if err != nil {
		return s.fail(StepLibrary, words(err))
	}
	lib := "能读到歌"
	if count, _, ok := c.Count(ctx); ok {
		lib = strconv.FormatInt(count, 10) + " 首"
	} else if len(songs) == 0 {
		lib = "曲库是空的"
	}
	s.ok(StepLibrary, lib)
	a := Account{URL: u.String(), User: user, Salt: salt, Token: token, ServerName: kind, ServerVersion: info.ServerVersion, LinkedMS: time.Now().UnixMilli()}
	if err := n.keep(a); err != nil {
		return s.fail(StepLibrary, err)
	}
	s.r.OK = true
	v := n.View()
	s.r.View = &v
	return s.r
}

// Logout forgets the account. Subsonic tokens cannot be revoked; changing the password does.
func (n *Navidrome) Logout(context.Context) error { return n.forget() }

// Rows reads a page of songs: an empty search lists them all.
func (n *Navidrome) Rows(ctx context.Context, page, size int) ([]library.Row, int, error) {
	c, err := n.client()
	if err != nil {
		return nil, 0, err
	}
	songs, err := c.Search(ctx, "", size, (page-1)*size)
	if err = n.done(err); err != nil {
		return nil, 0, err
	}
	out := make([]library.Row, 0, len(songs))
	for _, s := range songs {
		out = append(out, n.row(s))
	}
	return out, -1, nil
}

func (n *Navidrome) row(s subsonic.Song) library.Row {
	name := strings.TrimSpace(s.Title)
	if s.Suffix != "" {
		name += "（" + s.Suffix + "）"
	}
	f := format(s.Suffix, "")
	if f == "" && strings.Contains(strings.ToLower(s.ContentType), "flac") {
		f = "flac"
	}
	switch {
	case s.ID == "" || strings.TrimSpace(s.Title) == "" || s.IsDir:
		return library.Row{Skip: "broken", Name: name}
	case s.Type != "" && s.Type != "music":
		return library.Row{Skip: "format", Name: name}
	case f == "":
		return library.Row{Skip: "format", Name: name}
	}
	t := store.TrackRow{Path: n.prefix + s.ID, GUID: s.ID, Root: n.root(), Size: s.Size, Title: strings.TrimSpace(s.Title),
		Artist: strings.TrimSpace(s.Artist), Album: strings.TrimSpace(s.Album), DurationMS: int64(s.Duration) * 1000, Format: f,
		SampleRate: s.SamplingRate, Bits: s.BitDepth, Tagged: true, Favorite: s.Starred != "", AddedMS: added(s.Created),
		TrackNo: max(s.Track, 0), DiscNo: max(s.DiscNumber, 0)}
	if s.AlbumID != "" {
		t.AlbumID = n.prefix + s.AlbumID
	}
	if s.CoverArt != "" {
		t.Cover = n.prefix + s.CoverArt
	}
	return library.Row{Track: t, FilePath: s.Path, Name: name}
}

// root is how the library page names where the songs come from.
func (n *Navidrome) root() string {
	if a, err := n.account(); err == nil && a.ServerName != "" {
		return a.ServerName
	}
	return n.name
}

func (n *Navidrome) Open(ctx context.Context, guid, rng string) (*http.Response, error) {
	c, err := n.client()
	if err != nil {
		return nil, err
	}
	resp, err := c.Get(ctx, c.Original(guid), rng)
	if err = n.done(err); err != nil {
		return nil, err
	}
	return audio(resp)
}

func (n *Navidrome) MP3(ctx context.Context, guid string, kbps, _ int, w io.Writer) (time.Duration, error) {
	c, err := n.client()
	if err != nil {
		return 0, err
	}
	resp, err := c.Get(ctx, c.Stream(guid, kbps), "")
	if err = n.done(err); err != nil {
		return 0, err
	}
	if resp, err = audio(resp); err != nil {
		return 0, err
	}
	defer resp.Body.Close()
	_, err = io.Copy(w, resp.Body)
	return 0, err
}

func (n *Navidrome) Cover(ctx context.Context, id, size string) (*http.Response, error) {
	c, err := n.client()
	if err != nil {
		return nil, err
	}
	px, _ := strconv.Atoi(size)
	resp, err := c.Get(ctx, c.CoverArt(id, max(px, 160)), "")
	if err = n.done(err); err != nil {
		return nil, err
	}
	return image(resp)
}

func (n *Navidrome) Lyrics(ctx context.Context, guid string) (string, error) {
	c, err := n.client()
	if err != nil {
		return "", err
	}
	s, err := c.Song(ctx, guid)
	if err = n.done(err); err != nil {
		return "", err
	}
	text, err := c.Lyrics(ctx, s)
	return text, n.done(err)
}

func (n *Navidrome) Favorite(ctx context.Context, guid string, on bool) error {
	c, err := n.client()
	if err != nil {
		return err
	}
	return n.done(c.Star(ctx, guid, on))
}

func (n *Navidrome) Favorites(ctx context.Context) ([]library.RemoteSong, error) {
	c, err := n.client()
	if err != nil {
		return nil, err
	}
	songs, err := c.Starred(ctx)
	return remoteSongs(songs), n.done(err)
}

func (n *Navidrome) Playlists(ctx context.Context) ([]library.RemoteList, error) {
	c, err := n.client()
	if err != nil {
		return nil, err
	}
	all, err := c.Playlists(ctx)
	if err = n.done(err); err != nil {
		return nil, err
	}
	out := make([]library.RemoteList, 0, len(all))
	for _, p := range all {
		l := library.RemoteList{GUID: p.ID, Name: p.Name, Tracks: p.SongCount}
		if p.CoverArt != "" {
			l.Cover = n.prefix + p.CoverArt
		}
		out = append(out, l)
	}
	return out, nil
}

func (n *Navidrome) PlaylistSongs(ctx context.Context, id string) ([]library.RemoteSong, error) {
	c, err := n.client()
	if err != nil {
		return nil, err
	}
	p, err := c.Playlist(ctx, id)
	return remoteSongs(p.Entry), n.done(err)
}

func (n *Navidrome) CreatePlaylist(ctx context.Context, name string, _ []byte) (string, error) {
	c, err := n.client()
	if err != nil {
		return "", err
	}
	id, err := c.CreatePlaylist(ctx, name)
	return id, n.done(err)
}

func (n *Navidrome) PutInPlaylist(ctx context.Context, playlist, guid string, on bool) (bool, error) {
	c, err := n.client()
	if err != nil {
		return false, err
	}
	changed, err := c.PutInPlaylist(ctx, playlist, guid, on)
	return changed, n.done(err)
}

// TriggerScan 通知 Navidrome 立即扫描媒体目录。
func (n *Navidrome) TriggerScan(ctx context.Context) error {
	c, err := n.client()
	if err != nil {
		return err
	}
	return n.done(c.StartScan(ctx))
}

// RecentRows 按标题搜索 Navidrome 中刚刚扫描入库的候选曲目。
func (n *Navidrome) RecentRows(ctx context.Context, title string, limit int) ([]library.Row, error) {
	c, err := n.client()
	if err != nil {
		return nil, err
	}
	songs, err := c.Search(ctx, title, max(limit, 20), 0)
	if err = n.done(err); err != nil {
		return nil, err
	}
	out := make([]library.Row, 0, len(songs))
	for _, s := range songs {
		out = append(out, n.row(s))
	}
	return out, nil
}

func remoteSongs(songs []subsonic.Song) []library.RemoteSong {
	out := make([]library.RemoteSong, 0, len(songs))
	for _, s := range songs {
		out = append(out, library.RemoteSong{GUID: s.ID, Title: s.Title, Artist: s.Artist, Album: s.Album, DurationMS: int64(s.Duration) * 1000})
	}
	return out
}
