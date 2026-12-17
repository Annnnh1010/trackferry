package routing

import (
	"context"
	"fmt"
	"math/rand/v2"
	"slices"
	"strings"
	"time"

	"trackferry/internal/intent"
	"trackferry/internal/library"
	"trackferry/internal/lists"
	"trackferry/internal/online"
)

// listWait bounds the time a list may take; Xiao AI talks meanwhile.
const listWait = 8 * time.Second

// Queue is the songs to play one after another, the chosen one first.
func (r *Route) Queue() []int64 { return r.queue }

// Order is the same list as it stands, not shuffled.
func (r *Route) Order() []int64 { return r.order }

// Outside is an online song of a list. It is found when its turn comes: audio does not last.
type Outside struct {
	Key, Title, Artist string
}

// Outside are the online songs of the list, by their negative ids in Queue and Order.
func (r *Route) Outside() map[int64]Outside { return r.outside }

// list plays the favourites or a playlist in random order: the songs of the library first, so
// the first one sounds at once, the online ones after them.
func (r *Router) list(ctx context.Context, rt *Route, in intent.Intent) {
	start := time.Now()
	l := Layer{Name: "library", State: online.StateMiss, Candidates: []Candidate{}}
	defer func() { l.MS = time.Since(start).Milliseconds(); rt.Layers = append(rt.Layers, l) }()
	if r.Lists == nil {
		rt.Reason = "没有收藏和歌单"
		return
	}
	ctx, cancel := context.WithTimeout(ctx, listWait)
	defer cancel()
	name := "我的收藏"
	var es []lists.Entry
	var resume *lists.Resume
	ranked := false // a chart plays in its order
	fail := func(err error) { l.State, rt.Reason = online.StateError, err.Error() }
	switch in.Control {
	case intent.ListChart, intent.ListChartMine:
		c, err := r.Lists.FindChart(in.Title, in.Artist)
		if err != nil {
			fail(err)
			return
		}
		p, all, err := r.Lists.Chart(ctx, c.Platform, c.Key)
		if err != nil {
			fail(fmt.Errorf("%s%s没读到：%w", online.PlatformName(c.Platform), c.Title, err))
			return
		}
		name, es, ranked = p.Name, all, true
		if in.Control == intent.ListChartMine {
			es = nil
			for _, e := range all {
				if e.State == lists.StateLibrary {
					es = append(es, e)
				}
			}
			if len(es) == 0 {
				rt.Reason = fmt.Sprintf("%s的 %d 首，你的曲库一首都没有", name, len(all))
				return
			}
			name += "里曲库有的"
		}
	case intent.ListNetease, intent.ListNeteaseLiked:
		p, err := r.Lists.FindMirror(ctx, in.Title, in.Control == intent.ListNeteaseLiked)
		if err != nil {
			fail(err)
			return
		}
		name = "网易云歌单“" + p.Name + "”"
		rules := r.Lists.PlaylistListening(ctx, p.ID)
		rt.Ordered = rules.Ordered
		if rules.Remember {
			rt.PlaylistID = r.Lists.PlaylistKey(ctx, p.ID)
		}
		if _, es, err = r.Lists.Playlist(ctx, p.ID); err != nil {
			fail(err)
			return
		}
	case intent.ListFavorites:
		var err error
		if es, err = r.Lists.Favorites(ctx); err != nil {
			fail(err)
			return
		}
	default:
		p, err := r.Lists.Find(ctx, in.Title)
		if err != nil {
			fail(err)
			return
		}
		name = "歌单“" + p.Name + "”"
		rules := r.Lists.PlaylistListening(ctx, p.ID)
		rt.Ordered = rules.Ordered
		if rules.Remember {
			rt.PlaylistID = r.Lists.PlaylistKey(ctx, p.ID)
		}
		if p.Kind != "" {
			name = "网易云" + name
		}
		if _, es, err = r.Lists.Playlist(ctx, p.ID); err != nil {
			fail(err)
			return
		}
	}
	if rt.PlaylistID != "" {
		resume = r.Lists.ResumePlaylist(ctx, rt.PlaylistID, es)
	}
	var ids []int64
	var outside []lists.Entry
	at := map[int]int64{} // position in es → id of an online song
	seen := map[int64]bool{}
	for i, e := range es {
		switch {
		case e.State == lists.StateLibrary && !seen[e.Track.ID]:
			seen[e.Track.ID] = true
			ids = append(ids, e.Track.ID)
		case e.State == lists.StateOnline && r.Online != nil:
			outside = append(outside, e)
			at[i] = -int64(len(outside))
		}
	}
	total := len(es)
	if r.Missing != nil {
		n := 0
		for _, e := range es {
			if e.State == lists.StateMissing && n < 20 { // enough to act on; a whole list of them is noise
				n++
				r.Missing(e.Title, e.Artist, name)
			}
		}
	}
	switch {
	case total == 0:
		rt.Reason = name + "里没有歌"
		return
	case len(ids)+len(outside) == 0:
		rt.Reason = name + "里的歌暂时都放不了"
		return
	}
	// The order as it stands keeps the online songs where the list has them.
	rt.outside = map[int64]Outside{}
	for i, e := range outside {
		rt.outside[-int64(i+1)] = Outside{Key: e.Key, Title: e.Title, Artist: e.Artist}
	}
	seen = map[int64]bool{}
	for i, e := range es {
		if e.State == lists.StateLibrary && !seen[e.Track.ID] {
			seen[e.Track.ID] = true
			rt.order = append(rt.order, e.Track.ID)
		} else if id, ok := at[i]; ok {
			rt.order = append(rt.order, id)
		}
	}
	more := make([]int64, 0, len(outside))
	for i := range outside {
		more = append(more, -int64(i+1))
	}
	if !ranked && !rt.Ordered {
		rand.Shuffle(len(ids), func(i, j int) { ids[i], ids[j] = ids[j], ids[i] })
		rand.Shuffle(len(more), func(i, j int) { more[i], more[j] = more[j], more[i] })
	}
	r.Lists.Prepare(context.WithoutCancel(ctx), outside)
	detail := func(n int) {
		l.State, l.Detail = online.StateHit, fmt.Sprintf("%s，%d 首连着放", name, n)
		if len(ids) > 0 && len(outside) > 0 {
			l.Detail += fmt.Sprintf("，曲库有 %d 首", len(ids))
		}
		if k := total - len(ids) - len(outside); k > 0 {
			l.Detail += fmt.Sprintf("（另有 %d 首暂时放不了）", k)
		}
		rt.Because("选它", "%s", l.Detail)
	}
	first := 0
	if resume != nil {
		id := resume.TrackID
		if id == 0 {
			for i, item := range outside {
				if item.Key == resume.Online {
					id = -int64(i + 1)
					break
				}
			}
		}
		first = max(0, slices.Index(rt.order, id))
	}
	if (ranked || rt.Ordered || resume != nil) && r.chartFromTop(ctx, rt, name, ids, more, &l, detail, first) {
		if resume != nil && (resume.TrackID > 0 && rt.TrackID == resume.TrackID || resume.Online != "" && (rt.Online == resume.Online || rt.queue[0] == rt.order[first])) {
			rt.PositionMS = resume.Position
		}
		return
	}
	if rt.Ordered && first > 0 { // 按顺序放一次：后面的放不了就停，不从头重来
		rt.outside, rt.order = nil, nil
		l.State, l.Detail = online.StateError, "文件暂时读不到"
		rt.Reason = name + "里接下来的歌暂时放不了"
		return
	}
	for i, id := range ids[:min(5, len(ids))] {
		m, ok := r.Track(id)
		if !ok {
			continue
		}
		rt.take(m)
		rt.List = name
		rt.queue = append(append(append([]int64{}, ids[i:]...), more...), ids[:i]...)
		if ranked { // the first the library has, then the chart from the top
			rt.queue = []int64{id}
			for _, o := range rt.order {
				if o != id {
					rt.queue = append(rt.queue, o)
				}
			}
		}
		l.Candidates = show([]library.Match{m})
		detail(len(ids) + len(more))
		return
	}
	// Nothing of the library plays: the first online song that can be had leads.
	for i, id := range more[:min(3, len(more))] {
		o := rt.outside[id]
		f, err := r.Online.Take(ctx, o.Key)
		if err != nil {
			r.Log.Info("列表　在线歌取不到", "歌名", o.Title, "原因", err)
			continue
		}
		rt.takeOnline(f)
		rt.List = name
		// The library songs that did not answer just now stay in the queue: one file read at a
		// bad moment is no reason to lose the rest of the list.
		rt.queue = append(append(append([]int64{}, more[i:]...), ids...), more[:i]...)
		if ranked {
			rt.queue = []int64{id}
			for _, o := range rt.order {
				if o != id {
					rt.queue = append(rt.queue, o)
				}
			}
		}
		l.Name = f.Candidate.Source
		l.Candidates = []Candidate{{Title: o.Title, Artist: o.Artist}}
		detail(len(ids) + len(more))
		return
	}
	rt.outside, rt.order = nil, nil
	l.State, l.Detail = online.StateError, "文件暂时读不到"
	rt.Reason = name + "里的歌暂时放不了"
}

// chartFromTop starts a chart at its first place: the first of the top few songs that can be
// had, the library's copy or the online one, and the chart in its order after it.
func (r *Router) chartFromTop(ctx context.Context, rt *Route, name string, ids, more []int64, l *Layer, detail func(int), first int) bool {
	for i, id := range rt.order[first:min(first+5, len(rt.order))] {
		if id > 0 {
			m, ok := r.Track(id)
			if !ok {
				continue
			}
			rt.take(m)
			l.Candidates = show([]library.Match{m})
		} else {
			if r.Online == nil {
				continue
			}
			o := rt.outside[id]
			f, err := r.TakeOnline(ctx, o.Key, o.Title, o.Artist)
			if err != nil {
				r.Log.Info("列表　在线歌取不到", "歌名", o.Title, "原因", err)
				continue
			}
			rt.takeOnline(f)
			l.Name = f.Candidate.Source
			l.Candidates = []Candidate{{Title: o.Title, Artist: o.Artist}}
		}
		rt.List = name
		i += first
		rt.queue = append(append([]int64{}, rt.order[i:]...), rt.order[:i]...)
		detail(len(ids) + len(more))
		return true
	}
	return false
}

// album plays an album of the library; without a title the one that song is from.
func (r *Router) album(ctx context.Context, rt *Route, in intent.Intent, song int64) {
	start := time.Now()
	l := Layer{Name: "library", State: online.StateMiss, Candidates: []Candidate{}}
	defer func() { l.MS = time.Since(start).Milliseconds(); rt.Layers = append(rt.Layers, l) }()
	var a library.Album
	if in.Title == "" {
		t, ok := r.Library.Track(song)
		switch {
		case !ok:
			rt.Reason = "不知道说的是哪张专辑"
			return
		case t.AlbumID == "":
			rt.Reason = "《" + t.Title + "》没有专辑信息"
			return
		}
		a.ID = t.AlbumID
	} else {
		as := r.Library.FindAlbums(in.Title, in.Artist)
		if len(as) == 0 {
			rt.Reason = "曲库里没有专辑“" + strings.TrimSpace(in.Artist+" "+in.Title) + "”"
			return
		}
		a = as[0]
	}
	a, ts := r.Library.AlbumTracks(a.ID)
	var resume *lists.Resume
	if r.Lists != nil && a.ID != "" {
		key := lists.AlbumKey(a.ID)
		rules := r.Lists.PlaylistListening(ctx, key)
		if rules.ByTitle {
			library.ByTitle(ts)
		}
		rt.Ordered = rules.Ordered
		if rules.Remember {
			rt.PlaylistID = key
			es := make([]lists.Entry, len(ts))
			for i := range ts {
				t := ts[i]
				es[i] = lists.Entry{Title: t.Title, Artist: t.Artist, Album: t.Album, DurationMS: t.DurationMS, State: lists.StateLibrary, Track: &t}
			}
			resume = r.Lists.ResumePlaylist(ctx, key, es)
		}
	}
	ids := make([]int64, 0, len(ts))
	for _, t := range ts {
		ids = append(ids, t.ID)
	}
	from := 0
	if resume != nil && resume.TrackID > 0 {
		if idx := slices.Index(ids, resume.TrackID); idx >= 0 {
			from = idx
		}
	}
	first := -1
	var m library.Match
	tries := len(ids)
	if rt.Ordered { // 按顺序放一次：到尾就停，不绕回第一首
		tries -= from
	}
	for step := range tries {
		i := (from + step) % len(ids)
		if got, ok := r.Track(ids[i]); ok {
			first, m = i, got
			break
		}
	}
	if first < 0 {
		l.State, l.Detail, rt.Reason = online.StateError, "文件暂时读不到", "专辑“"+a.Name+"”里的歌暂时读不到"
		return
	}
	rt.take(m)
	if resume != nil && resume.TrackID > 0 && rt.TrackID == resume.TrackID {
		rt.PositionMS = resume.Position
	}
	rt.List, rt.order = "专辑“"+a.Name+"”", ids
	rt.queue = append(append([]int64{}, ids[first:]...), ids[:first]...)
	l.State, l.Detail = online.StateHit, fmt.Sprintf("%s，%d 首连着放", rt.List, len(ids))
	l.Candidates = show([]library.Match{m})
	rt.Because("选它", "%s", l.Detail)
}

// Track is a song of the library, if its file can be read right now.
func (r *Router) Track(id int64) (library.Match, bool) {
	t, ok := r.Library.Track(id)
	m := library.Match{TrackRow: t}
	return m, ok && r.openable(m)
}

// Next is the route of a later song of a list.
func (r *Router) Next(id int64, list string) (*Route, bool) {
	m, ok := r.Track(id)
	if !ok {
		return nil, false
	}
	rt := &Route{Layers: []Layer{{Name: "library", State: online.StateHit, Detail: list, Candidates: show([]library.Match{m})}}}
	rt.take(m)
	rt.List = list
	return rt, true
}

// shuffled puts ids in random order, first at the beginning.
func shuffled(ids []int64, first int64) []int64 {
	out := []int64{first}
	for _, id := range ids {
		if id != first {
			out = append(out, id)
		}
	}
	rand.Shuffle(len(out)-1, func(i, j int) { out[i+1], out[j+1] = out[j+1], out[i+1] })
	return out
}

// FromOnline is the route of an online song picked by hand.
func FromOnline(f *online.Found) *Route {
	c := f.Candidate
	rt := &Route{Layers: []Layer{{Name: c.Source, State: online.StateHit, Candidates: []Candidate{}}},
		asked: askedKey(intent.Intent{Title: c.Title, Artist: c.Artist}, c.Title)}
	rt.takeOnline(f)
	return rt
}

// TakeOnline resolves an online selection, including a retained copy when its source is enabled.
func (r *Router) TakeOnline(ctx context.Context, key, title, artist string) (*online.Found, error) {
	if r.CachedKey != nil {
		if f := r.CachedKey(key); f != nil && r.Online.Enabled(f.Candidate.Source) {
			r.Online.Ahead(key)
			return f, nil
		}
	}
	return r.Online.TakeOr(ctx, key, title, artist)
}
