package lists

import (
	"context"
	"encoding/json"
	"errors"
	"strconv"
	"strings"
	"time"

	"trackferry/internal/online"
	"trackferry/internal/store"
)

// mirrorPrefix marks the ID of a 网易云 playlist copied here; chartPrefix a chart's.
const (
	mirrorPrefix = "mirror:"
	chartPrefix  = "chart:"
)

// mirrorStale is how old a copy may get before it is read again.
const mirrorStale = 24 * time.Hour

func mirrorID(id string) (int64, bool) {
	v, ok := strings.CutPrefix(id, mirrorPrefix)
	if !ok {
		return 0, false
	}
	n, err := strconv.ParseInt(v, 10, 64)
	return n, err == nil && n > 0
}

func chartID(id string) (platform, key string, ok bool) {
	v, ok := strings.CutPrefix(id, chartPrefix)
	if !ok {
		return "", "", false
	}
	platform, key, ok = strings.Cut(v, ":")
	return platform, key, ok && platform != "" && key != ""
}

// ChartID is the list ID of a chart.
func ChartID(platform, key string) string { return chartPrefix + platform + ":" + key }

// readOnly is the error for a change to a list that cannot be changed.
func readOnly(id string) error {
	if _, ok := mirrorID(id); ok {
		return ErrMirror
	}
	if _, _, ok := chartID(id); ok {
		return ErrChart
	}
	if _, _, _, ok := shelfID(id); ok {
		return ErrShelf
	}
	return nil
}

// IsReadOnly reports a list that cannot be changed.
func IsReadOnly(err error) bool {
	return errors.Is(err, ErrMirror) || errors.Is(err, ErrChart) || errors.Is(err, ErrShelf)
}

func mirrorList(l store.ListRow) List {
	return List{ID: mirrorPrefix + strconv.FormatInt(l.ID, 10), Name: l.Name, Cover: l.Cover, Tracks: l.Count, Kind: store.ListMirror,
		ReadOnly: true, Source: l.Source, Liked: l.Tag == tagLiked, SyncedMS: l.SyncedMS, SyncError: l.SyncError}
}

const tagLiked = "liked"

// Mirrors are the 网易云 playlists copied here, in the order they were followed.
func (s *Service) Mirrors(ctx context.Context) ([]List, error) {
	rows, err := s.St.Mirrors(ctx)
	if err != nil {
		return nil, err
	}
	out := make([]List, 0, len(rows))
	for _, l := range rows {
		out = append(out, mirrorList(l))
	}
	return out, nil
}

// mirror is a copy and its songs. A copy older than a day is read again meanwhile; this time
// plays what was copied before.
func (s *Service) mirror(ctx context.Context, n int64) (List, []Entry, error) {
	l, err := s.St.List(ctx, n)
	if errors.Is(err, store.ErrNoList) || err == nil && l.Kind != store.ListMirror {
		return List{}, nil, ErrNoList
	}
	if err != nil {
		return List{}, nil, err
	}
	es, err := s.entries(ctx, n)
	if err != nil {
		return List{}, nil, err
	}
	if time.Since(time.UnixMilli(l.SyncedMS)) > mirrorStale {
		go func() {
			ctx, cancel := context.WithTimeout(context.Background(), time.Minute)
			defer cancel()
			_, _ = s.Sync(ctx, mirrorPrefix+strconv.FormatInt(n, 10))
		}()
	}
	out := mirrorList(l)
	out.Library = Count(es).Library
	return out, es, nil
}

// ErrNoNetease is 网易云 not being there to read from.
var ErrNoNetease = errors.New("网易云没有接上，读不了它的歌单")

// Follow copies a 网易云 playlist here, by its link or ID, and reads its songs. One followed
// already is read again.
func (s *Service) Follow(ctx context.Context, link string) (List, error) {
	id, err := s.Netease.PlaylistLink(ctx, link)
	if err != nil {
		return List{}, err
	}
	return s.follow(ctx, id, "")
}

// FollowLiked copies the linked account's 我喜欢的音乐 here.
func (s *Service) FollowLiked(ctx context.Context) (List, error) {
	if s.Netease == nil {
		return List{}, ErrNoNetease
	}
	mine, err := s.Netease.MyPlaylists(ctx)
	if err != nil {
		return List{}, err
	}
	for _, p := range mine {
		if p.Liked {
			return s.follow(ctx, p.ID, tagLiked)
		}
	}
	return List{}, errors.New("网易云账号里没有“我喜欢的音乐”")
}

// NeteaseMine are the linked account's playlists, each saying whether it is followed here.
func (s *Service) NeteaseMine(ctx context.Context) ([]online.NeteaseList, map[string]string, error) {
	if s.Netease == nil {
		return nil, nil, ErrNoNetease
	}
	mine, err := s.Netease.MyPlaylists(ctx)
	if err != nil {
		return nil, nil, err
	}
	followed := map[string]string{} // 网易云's ID → the copy's ID here
	rows, _ := s.St.Mirrors(ctx)
	for _, l := range rows {
		if l.Source == "netease" {
			followed[l.ExtID] = mirrorPrefix + strconv.FormatInt(l.ID, 10)
		}
	}
	return mine, followed, nil
}

func (s *Service) follow(ctx context.Context, ext, tag string) (List, error) {
	if s.Netease == nil {
		return List{}, ErrNoNetease
	}
	p, err := s.Netease.Playlist(ctx, ext)
	if err != nil {
		return List{}, err
	}
	if tag == "" && p.Liked {
		tag = tagLiked
	}
	name := p.Name
	if p.Liked {
		name = "我喜欢的音乐"
	}
	row, err := s.St.CreateMirror(ctx, "netease", p.ID, tag, name, p.Cover)
	if err != nil {
		return List{}, err
	}
	if err := s.keep(ctx, row.ID, p); err != nil {
		return List{}, err
	}
	l, _, err := s.mirror(ctx, row.ID)
	return l, err
}

// keep puts what was read of a playlist in place of its copy, and tells of it.
func (s *Service) keep(ctx context.Context, n int64, p online.NeteaseList) error {
	items := make([]store.ListItem, 0, len(p.Songs))
	for _, sg := range p.Songs {
		raw, _ := json.Marshal(sg)
		items = append(items, store.ListItem{Ref: refOnline + sg.Source + ":" + sg.ID, Title: sg.Title, Artist: sg.Artist, Album: sg.Album,
			DurationMS: sg.ListedMS, Song: string(raw)})
	}
	row, err := s.St.List(ctx, n)
	if err != nil {
		return err
	}
	name := p.Name
	if row.Tag == tagLiked {
		name = "我喜欢的音乐"
	}
	if err := s.St.SetMirror(ctx, n, name, p.Cover, items); err != nil {
		return err
	}
	if s.Event != nil {
		if es, err := s.entries(ctx, n); err == nil {
			c := Count(es)
			s.Event("list.synced", map[string]any{"list": name, "id": mirrorPrefix + strconv.FormatInt(n, 10), "source": "netease",
				"total": c.Total, "library": c.Library, "online": c.Online, "missing": c.Missing})
		}
	}
	return nil
}

// Sync reads a copied playlist again and puts it in place of its copy. On failure the copy
// stays as it was and says why.
func (s *Service) Sync(ctx context.Context, id string) (List, error) {
	n, ok := mirrorID(id)
	if !ok {
		return List{}, ErrNoList
	}
	s.mu.Lock()
	if s.syncing == nil {
		s.syncing = map[int64]bool{}
	}
	busy := s.syncing[n]
	s.syncing[n] = true
	s.mu.Unlock()
	if busy {
		l, _, err := s.mirror(ctx, n)
		return l, err
	}
	defer func() {
		s.mu.Lock()
		delete(s.syncing, n)
		s.mu.Unlock()
	}()
	row, err := s.St.List(ctx, n)
	if errors.Is(err, store.ErrNoList) || err == nil && row.Kind != store.ListMirror {
		return List{}, ErrNoList
	}
	if err != nil {
		return List{}, err
	}
	if s.Netease == nil {
		return List{}, ErrNoNetease
	}
	p, err := s.Netease.Playlist(ctx, row.ExtID)
	if err == nil {
		err = s.keep(ctx, n, p)
	}
	if err != nil {
		_ = s.St.MirrorFailed(context.WithoutCancel(ctx), n, err.Error())
		if s.Event != nil && ctx.Err() == nil {
			s.Event("list.sync_failed", map[string]any{"id": id, "list": row.Name, "source": "netease", "reason": "读取或保存网易云歌单失败"})
		}
		if s.Log != nil {
			s.Log.Warn("列表　网易云歌单没刷新成", "歌单", row.Name, "原因", err)
		}
		return List{}, err
	}
	l, _, err := s.mirror(ctx, n)
	return l, err
}

// Run reads every copied playlist again once a day, until ctx ends. 网易云 asking to slow
// down ends the round; the next one is an hour later.
func (s *Service) Run(ctx context.Context) {
	t := time.NewTicker(time.Hour)
	defer t.Stop()
	for {
		s.refreshRandomRules(ctx)
		rows, _ := s.St.Mirrors(ctx)
		for _, l := range rows {
			if time.Since(time.UnixMilli(l.SyncedMS)) < mirrorStale {
				continue
			}
			c, cancel := context.WithTimeout(ctx, 2*time.Minute)
			_, err := s.Sync(c, mirrorPrefix+strconv.FormatInt(l.ID, 10))
			cancel()
			if errors.Is(err, online.ErrLimited) || ctx.Err() != nil {
				break
			}
		}
		select {
		case <-ctx.Done():
			return
		case <-t.C:
		}
	}
}

// Summary counts a list's songs by what they can do now.
type Summary struct {
	Total   int `json:"total"`
	Library int `json:"library"`
	Online  int `json:"online"`
	Missing int `json:"missing"`
	ByName  int `json:"by_name"` // of Online: to be looked for by name
}

// Count sums up a list's songs.
func Count(es []Entry) Summary {
	c := Summary{Total: len(es)}
	for _, e := range es {
		switch e.State {
		case StateLibrary:
			c.Library++
		case StateOnline:
			c.Online++
			if e.ByName {
				c.ByName++
			}
		default:
			c.Missing++
		}
	}
	return c
}

// FindMirror picks a copied 网易云 playlist by what was said; liked asks for 我喜欢的音乐.
func (s *Service) FindMirror(ctx context.Context, name string, liked bool) (List, error) {
	ms, err := s.Mirrors(ctx)
	if err != nil {
		return List{}, err
	}
	if liked {
		for _, m := range ms {
			if m.Liked {
				return m, nil
			}
		}
		return List{}, errors.New("还没有同步网易云的“我喜欢的音乐”，到曲库页「歌单」的「看全部」里加上")
	}
	if len(ms) == 0 {
		return List{}, errors.New("还没有同步网易云的歌单，到曲库页「歌单」的「看全部」里加上")
	}
	if name == "" {
		if len(ms) == 1 {
			return ms[0], nil
		}
		return List{}, errors.New("没说是哪个网易云歌单，有" + Names(ms))
	}
	p, err := pick(ms, name)
	var nf *NotFound
	if errors.As(err, &nf) {
		return List{}, errors.New("网易云歌单里没有叫“" + name + "”的，有" + Names(ms))
	}
	return p, err
}

// Lacked is a song of a copied playlist the library does not have.
type Lacked struct {
	Title, Artist, List string
}

// Lacking are the songs of the copied playlists the library does not have, list by list.
func (s *Service) Lacking(ctx context.Context) ([]Lacked, error) {
	rows, err := s.St.Mirrors(ctx)
	if err != nil {
		return nil, err
	}
	var out []Lacked
	for _, l := range rows {
		es, err := s.entries(ctx, l.ID)
		if err != nil {
			return nil, err
		}
		for _, e := range es {
			if e.State != StateLibrary && strings.TrimSpace(e.Title) != "" {
				out = append(out, Lacked{Title: e.Title, Artist: e.Artist, List: l.Name})
			}
		}
	}
	return out, nil
}
