package library

import "context"

// SetRandomExcluded supplies the paths of tracks in playlists exempted from automatic music.
// The index resolves alternate copies of those paths to the same recording.
func (l *Library) SetRandomExcluded(paths map[string]bool) {
	l.mu.Lock()
	l.randomExcluded = paths
	l.mu.Unlock()
}

func (l *Library) randomBlocked(x *index) map[int]bool {
	l.mu.RLock()
	paths := l.randomExcluded
	l.mu.RUnlock()
	out := make(map[int]bool, len(paths))
	for path := range paths {
		if i, ok := x.byPath[path]; ok {
			out[i] = true
		}
	}
	return out
}

func (l *Library) randomMusic(x *index) []int {
	blocked := l.randomBlocked(x)
	order := l.Sources(context.Background()).Order
	rank := rankOf(order)
	for _, source := range order {
		if server := l.ServerKind(source); server != nil && !server.Ready() {
			rank[source] = len(order) + 1
		}
	}
	best := len(rank) + 1
	var all []int
	for i, t := range x.rows {
		if blocked[i] {
			continue
		}
		source := l.sourceOf(t)
		sourceRank, known := rank[source]
		if !known {
			sourceRank = len(rank)
		}
		if sourceRank < best {
			all, best = all[:0], sourceRank
		}
		if sourceRank == best {
			all = append(all, i)
		}
	}
	return all
}
