package library

import (
	"maps"
	"slices"

	"trackferry/internal/store"
)

// Marks are the favourites when they are kept here rather than in 飞牛音乐: the paths of the
// songs marked. Nil leaves each song's own mark. The index shows the marks; what the database
// holds stays as it was, so turning them off again brings it back.
func (l *Library) SetMarks(paths map[string]bool) {
	l.setMarks(paths, false)
}

// SetCombinedMarks shows TrackFerry's favourites together with the linked libraries' marks.
func (l *Library) SetCombinedMarks(paths map[string]bool) {
	l.setMarks(paths, true)
}

func (l *Library) setMarks(paths map[string]bool, combined bool) {
	l.mu.Lock()
	defer l.mu.Unlock()
	l.marks = paths
	l.combinedMarks = combined
	x := *l.idx
	x.rows = slices.Clone(x.rows)
	x.stored = maps.Clone(x.stored)
	l.idx = x.mark(paths, combined)
}

// Mark marks one song of the library, or takes the mark off, while the marks are in use.
func (l *Library) Mark(path string, on bool) {
	l.mu.Lock()
	defer l.mu.Unlock()
	if l.marks == nil {
		return
	}
	l.marks = maps.Clone(l.marks)
	if on {
		l.marks[path] = true
	} else {
		delete(l.marks, path)
	}
	x := *l.idx
	i, ok := x.byPath[path]
	if !ok {
		return
	}
	x.rows = slices.Clone(x.rows)
	x.stored = maps.Clone(x.stored)
	x.markRow(i, x.marked(i, l.marks) || l.combinedMarks && x.originalMark(i, true))
	l.idx = &x
}

// mark shows marks on the index's rows; with nil, the rows as saved come back.
func (x *index) mark(paths map[string]bool, combined bool) *index {
	for i := range x.rows {
		on := x.marked(i, paths)
		if paths == nil || combined {
			on = on || x.originalMark(i, combined)
		}
		x.markRow(i, on)
	}
	return x
}

func (x *index) originalMark(i int, remoteOnly bool) bool {
	row := x.rows[i]
	if original, ok := x.stored[i]; ok {
		row = original
	}
	if row.Favorite && (!remoteOnly || row.GUID != "") {
		return true
	}
	for _, twin := range x.twins[row.ID] {
		if twin.Favorite && (!remoteOnly || twin.GUID != "") {
			return true
		}
	}
	return false
}

func (x *index) marked(i int, paths map[string]bool) bool {
	row := x.rows[i]
	if paths[row.Path] {
		return true
	}
	for _, twin := range x.twins[row.ID] {
		if paths[twin.Path] {
			return true
		}
	}
	return false
}

func (x *index) markRow(i int, on bool) {
	if x.rows[i].Favorite == on {
		return
	}
	if _, ok := x.stored[i]; !ok {
		if x.stored == nil {
			x.stored = map[int]store.TrackRow{}
		}
		x.stored[i] = x.rows[i] // a scan compares with what is saved, not with the marks
	}
	x.rows[i].Favorite = on
}
