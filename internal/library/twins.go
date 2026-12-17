package library

import (
	"slices"

	"trackferry/internal/names"
	"trackferry/internal/store"
)

// A song several sources hold is shown once: the copy of the source first in the order. The
// others are its twins: they keep their IDs (a queue or a list may point at one, and finds the
// shown copy), and playing falls back to them when the shown one cannot be reached.

// twinGap is how far apart two copies' lengths may be and still be one song: tags and
// encoders round differently, a live take or another edit is longer.
const twinGap = 3000

// sourceOf names where a song comes from: a server's kind, or "files"; "" when no known
// server's (kept before paths named their server).
func (l *Library) sourceOf(t store.TrackRow) string {
	if t.GUID == "" {
		return SourceFiles
	}
	if srv := l.ServerOf(t.Path); srv != nil {
		return srv.Kind()
	}
	return ""
}

// twin pairs the rows (in the order of their sources) into songs: it returns those shown and,
// by the ID of each shown, its twins in the order of their sources. Only copies from different
// sources pair: two takes in one library are both meant to be there.
func (l *Library) twin(rows []store.TrackRow, rank map[string]int) ([]store.TrackRow, map[int64][]store.TrackRow) {
	if len(rank) < 2 {
		return rows, nil
	}
	src := make([]string, len(rows))
	for i, t := range rows {
		src[i] = l.sourceOf(t)
	}
	groups := map[string][]int{}
	for i, t := range rows {
		title := names.Norm(t.Title)
		if title == "" {
			continue
		}
		k := title + "\x00" + names.Norm(t.Artist)
		groups[k] = append(groups[k], i)
	}
	var twins map[int64][]store.TrackRow
	gone := map[int]bool{}
	for _, g := range groups {
		if len(g) < 2 {
			continue
		}
		slices.SortStableFunc(g, func(a, b int) int { return rank[src[a]] - rank[src[b]] })
		type shown struct {
			i    int
			from map[string]bool
		}
		var kept []shown
		for _, i := range g {
			placed := false
			for j := range kept {
				p := rows[kept[j].i]
				if kept[j].from[src[i]] || !sameLength(p.DurationMS, rows[i].DurationMS) {
					continue
				}
				if twins == nil {
					twins = map[int64][]store.TrackRow{}
				}
				twins[p.ID] = append(twins[p.ID], rows[i])
				kept[j].from[src[i]] = true
				gone[i], placed = true, true
				break
			}
			if !placed {
				kept = append(kept, shown{i, map[string]bool{src[i]: true}})
			}
		}
	}
	if len(gone) == 0 {
		return rows, nil
	}
	out := make([]store.TrackRow, 0, len(rows)-len(gone))
	for i, t := range rows {
		if !gone[i] {
			out = append(out, t)
		}
	}
	return out, twins
}

// sameLength: a song of unknown length is the same as none, since a hidden version (a live
// one, say) is lost to the listener, while one shown twice is merely seen twice.
func sameLength(a, b int64) bool {
	if a <= 0 || b <= 0 {
		return false
	}
	d := a - b
	return d <= twinGap && d >= -twinGap
}

// join records the twins: their IDs and paths find the copy shown, and a song is a
// favourite when any copy is.
func (x *index) join(twins map[int64][]store.TrackRow) *index {
	if len(twins) == 0 {
		return x
	}
	x.twins = twins
	for id, ts := range twins {
		i, ok := x.byID[id]
		if !ok {
			continue
		}
		for _, t := range ts {
			x.byID[t.ID], x.byPath[t.Path] = i, i
			if t.Favorite && !x.rows[i].Favorite {
				x.markRow(i, true)
			}
		}
	}
	return x
}

// twinFavorite reports whether a twin of row i is a favourite as saved.
func (x *index) twinFavorite(i int) bool {
	for _, t := range x.twins[x.rows[i].ID] {
		if t.Favorite {
			return true
		}
	}
	return false
}

// Copies are the copies of a song to play it from: the one shown first, then its twins in
// the order of their sources. None when the song is not in the library.
func (l *Library) Copies(id int64) []store.TrackRow {
	x := l.index()
	i, ok := x.byID[id]
	if !ok {
		return nil
	}
	t := x.rows[i]
	return append([]store.TrackRow{t}, x.twins[t.ID]...)
}

// Sources ranks: each source on by its place in the order.
func rankOf(order []string) map[string]int {
	r := make(map[string]int, len(order))
	for i, k := range order {
		r[k] = i
	}
	return r
}

// CopiesAt are the copies of the song at a path, that path's own first: a queue that holds a
// copy keeps playing that one while its source answers.
func (l *Library) CopiesAt(path string) []store.TrackRow {
	x := l.index()
	i, ok := x.byPath[path]
	if !ok {
		return nil
	}
	all := append([]store.TrackRow{x.rows[i]}, x.twins[x.rows[i].ID]...)
	for j, t := range all {
		if t.Path == path && j > 0 {
			return append([]store.TrackRow{t}, slices.Delete(slices.Clone(all), j, j+1)...)
		}
	}
	return all
}

// CopyOn is the copy of a song that a server holds.
func (l *Library) CopyOn(id int64, kind string) (store.TrackRow, bool) {
	for _, c := range l.Copies(id) {
		if srv := l.ServerOf(c.Path); c.GUID != "" && srv != nil && srv.Kind() == kind {
			return c, true
		}
	}
	return store.TrackRow{}, false
}
