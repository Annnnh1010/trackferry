package library

import (
	"bytes"
	"cmp"
	"slices"
	"sync"

	"golang.org/x/text/collate"
	"golang.org/x/text/language"

	"trackferry/internal/listrules"
	"trackferry/internal/store"
)

// TrackPageSize is a page of 「全部歌曲」: the same on every screen (design/list-rules.json), whatever
// a client asks for.
func TrackPageSize(int) int {
	return listrules.LibraryPage
}

// trackOrder holds positions in index.rows, not copies: a library of tens of thousands of
// songs keeps one int32 per song and order, and a page copies only its fifty rows.
type trackOrder struct {
	byAdded, byName []int32
}

// trackOrderFor sorts once, the first time someone asks for all songs, not on every sync.
// Names sort by collation keys made once per song: comparing them is a byte compare.
func trackOrderFor(rows []store.TrackRow) func() trackOrder {
	return sync.OnceValue(func() trackOrder {
		all := make([]int32, len(rows))
		for i := range all {
			all[i] = int32(i)
		}
		byAdded := slices.Clone(all)
		slices.SortStableFunc(byAdded, func(a, b int32) int {
			return cmp.Or(cmp.Compare(rows[b].AddedMS, rows[a].AddedMS), cmp.Compare(rows[b].ID, rows[a].ID))
		})
		order := collate.New(language.Chinese, collate.IgnoreCase, collate.Numeric)
		var buf collate.Buffer
		keys := make([][]byte, len(rows))
		for i, t := range rows {
			keys[i] = append([]byte(nil), order.KeyFromString(&buf, t.Title)...)
			buf.Reset()
		}
		byName := all
		slices.SortStableFunc(byName, func(a, b int32) int {
			return cmp.Or(bytes.Compare(keys[a], keys[b]), cmp.Compare(rows[a].ID, rows[b].ID))
		})
		return trackOrder{byAdded: byAdded, byName: byName}
	})
}

// CatalogTracks pages through every song: sort "name" by title, otherwise newest first.
// size is clamped by TrackPageSize.
func (l *Library) CatalogTracks(page, size int, sort string) CatalogPage[store.TrackRow] {
	size = TrackPageSize(size)
	x := l.index()
	positions := x.tracks().byAdded
	if sort == "name" {
		positions = x.tracks().byName
	}
	total := len(positions)
	pages := max(1, (total+size-1)/size)
	page = min(max(1, page), pages)
	start := (page - 1) * size
	items := make([]store.TrackRow, 0, min(size, max(0, total-start)))
	for _, i := range positions[start:min(start+size, total)] {
		items = append(items, x.rows[i])
	}
	return CatalogPage[store.TrackRow]{Items: items, Page: page, Pages: pages, Total: total}
}
