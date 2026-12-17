package lists

import (
	"context"
	"encoding/json"
	"errors"
	"strings"
	"sync"

	"trackferry/internal/names"
	"trackferry/internal/online"
	"trackferry/internal/store"
)

// ErrNoCharts is charts not being there to read.
var ErrNoCharts = errors.New("榜单用不了")

// chartEntries resolves a chart's songs the way a list's are: the library first.
func (s *Service) chartEntries(c online.ChartSongs) []Entry {
	out := make([]Entry, 0, len(c.Songs))
	for _, sg := range c.Songs {
		raw, _ := json.Marshal(sg)
		out = append(out, s.resolve(store.ListItem{Ref: refOnline + sg.Source + ":" + sg.ID, Title: sg.Title, Artist: sg.Artist, Album: sg.Album,
			DurationMS: sg.ListedMS, Song: string(raw)}))
	}
	return out
}

func chartList(c online.Chart, n int) List {
	return List{ID: ChartID(c.Platform, c.Key), Name: online.PlatformName(c.Platform) + c.Title, Tracks: n, Kind: "chart", ReadOnly: true, Source: c.Platform}
}

// Chart is a chart as it stands, read at most half an hour ago.
func (s *Service) Chart(ctx context.Context, platform, key string) (List, []Entry, error) {
	if s.Charts == nil {
		return List{}, nil, ErrNoCharts
	}
	c, err := s.Charts.Read(ctx, platform, key)
	if errors.Is(err, online.ErrNoChart) {
		return List{}, nil, ErrNoList
	}
	if err != nil {
		return List{}, nil, err
	}
	es := s.chartEntries(c)
	// Its online songs are kept known once per reading, so their lyrics and audio can be had
	// before anyone searched for them.
	if at, _ := s.prepared.Load(ChartID(platform, key)); at != c.AtMS {
		s.Prepare(context.WithoutCancel(ctx), es)
		s.prepared.Store(ChartID(platform, key), c.AtMS)
	}
	l := chartList(c.Chart, len(es))
	l.Library, l.SyncedMS = Count(es).Library, c.AtMS
	return l, es, nil
}

// ChartView is a chart and how its songs stand, without the songs.
type ChartView struct {
	List
	Key     string  `json:"key"`
	Title   string  `json:"title"`
	Summary Summary `json:"summary"`
	Error   string  `json:"error,omitempty"`
}

// ChartsOf reads a platform's charts at once and sums each up.
func (s *Service) ChartsOf(ctx context.Context, platform string) ([]ChartView, error) {
	if s.Charts == nil {
		return nil, ErrNoCharts
	}
	var cs []online.Chart
	for _, c := range online.Charts() {
		if c.Platform == platform {
			cs = append(cs, c)
		}
	}
	if len(cs) == 0 {
		return nil, ErrNoList
	}
	out := make([]ChartView, len(cs))
	var wg sync.WaitGroup
	for i, c := range cs {
		wg.Go(func() {
			v := ChartView{List: chartList(c, 0), Key: c.Key, Title: c.Title}
			if l, es, err := s.Chart(ctx, c.Platform, c.Key); err != nil {
				v.Error = err.Error()
			} else {
				v.List, v.Summary = l, Count(es)
			}
			out[i] = v
		})
	}
	wg.Wait()
	return out, nil
}

// FindChart picks a chart by what was said: its name ("热歌榜", "飙升", "TOP500") and maybe the
// platform ("酷狗"). Without one, the first platform in the order songs are looked for that
// has such a chart; QQ, which plays nothing itself, only when nothing else does.
func (s *Service) FindChart(name, platform string) (online.Chart, error) {
	want := chartWord(name)
	if want == "" {
		return online.Chart{}, errors.New("没听清是哪个榜")
	}
	var order []string
	if platform != "" {
		order = []string{platform}
	} else {
		if s.Online != nil {
			order = s.Online.Order()
		}
		order = append(order, online.ChartPlatforms...)
	}
	for _, p := range order {
		for _, c := range online.Charts() {
			if c.Platform != p {
				continue
			}
			for _, n := range c.Names() {
				if chartWord(n) == want {
					return c, nil
				}
			}
		}
	}
	var have []string
	for _, c := range online.Charts() {
		if platform == "" || c.Platform == platform {
			have = append(have, online.PlatformName(c.Platform)+c.Title)
		}
	}
	return online.Chart{}, errors.New("没有“" + strings.TrimSpace(online.PlatformName(platform)+name) + "”，有" + strings.Join(have[:min(6, len(have))], "、") + "等")
}

// chartWord is a chart's name without what people leave off: "榜", "巅峰榜".
func chartWord(s string) string {
	s = strings.ToLower(names.Norm(s))
	s = strings.TrimPrefix(s, "巅峰榜")
	s = strings.TrimSuffix(s, "榜单")
	s = strings.TrimSuffix(s, "榜")
	switch s {
	case "top五百", "top500", "500":
		return "top500"
	case "热门", "热歌", "最热":
		return "热歌"
	case "新歌", "最新", "新":
		return "新歌"
	case "飙升", "上升":
		return "飙升"
	}
	return s
}

// SaveChart copies a chart as it stands into a new playlist kept here.
func (s *Service) SaveChart(ctx context.Context, platform, key, name string) (List, int, error) {
	l, es, err := s.Chart(ctx, platform, key)
	if err != nil {
		return List{}, 0, err
	}
	if strings.TrimSpace(name) == "" {
		name = l.Name
	}
	return s.saveAs(ctx, name, es)
}

// saveAs puts songs into a new playlist kept here.
func (s *Service) saveAs(ctx context.Context, name string, es []Entry) (List, int, error) {
	p, err := s.CreateLocal(ctx, name)
	if err != nil {
		return List{}, 0, err
	}
	n, _ := localID(p.ID)
	items := make([]store.ListItem, 0, len(es))
	for _, e := range es {
		it := store.ListItem{Ref: e.Ref, Title: e.Title, Artist: e.Artist, Album: e.Album, DurationMS: e.DurationMS, Song: e.saved}
		if e.Track != nil && !strings.HasPrefix(e.Ref, refLibrary) {
			it.Ref, it.Song = refLibrary+e.Track.Path, ""
		}
		items = append(items, it)
	}
	added, err := s.St.AddListItems(ctx, n, items)
	p.Tracks = added
	return p, added, err
}

// Import makes a playlist kept here of songs known by title and artist (or by a library ID or
// an online key), 2000 at most: those the library has are kept as its songs.
func (s *Service) Import(ctx context.Context, name string, songs []Song) (List, int, error) {
	if !s.local() {
		return List{}, 0, ErrReadOnly
	}
	if len(songs) > store.MaxListItems {
		songs = songs[:store.MaxListItems]
	}
	p, err := s.Create(ctx, name)
	if err != nil {
		return List{}, 0, err
	}
	n, _ := localID(p.ID)
	items := make([]store.ListItem, 0, len(songs))
	for _, sg := range songs {
		it, err := s.item(ctx, sg)
		if err != nil {
			continue
		}
		// A song named only: the library's own, when it has it.
		if it.Ref == "" {
			if t, ok := s.Lib.Locate(it.Title, it.Artist); ok {
				it = store.ListItem{Ref: refLibrary + t.Path, Title: t.Title, Artist: t.Artist, Album: t.Album, DurationMS: t.DurationMS}
			}
		}
		items = append(items, it)
	}
	added, err := s.St.AddListItems(ctx, n, items)
	p.Tracks = added
	return p, added, err
}
