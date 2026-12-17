package api

import (
	"context"
	"net/http"
	"time"

	"trackferry/internal/lists"
)

// tvChartEntry is one song of a chart as the television reads it: a library song comes as a
// tvTrack (no file paths), an online one by its key.
type tvChartEntry struct {
	Title      string   `json:"title"`
	Artist     string   `json:"artist"`
	Album      string   `json:"album,omitempty"`
	DurationMS int64    `json:"duration_ms,omitempty"`
	State      string   `json:"state"` // library | online | missing
	Track      *tvTrack `json:"track,omitempty"`
	Cover      string   `json:"cover,omitempty"`
	Key        string   `json:"key,omitempty"`
	Source     string   `json:"source,omitempty"`
	Origin     string   `json:"origin,omitempty"` // Subsonic 服务器上的歌背后的原始平台
	ByName     bool     `json:"by_name,omitempty"`
}

// tvChart is one chart, rank by rank, the same chart the web page shows.
func (s *Server) tvChart(w http.ResponseWriter, r *http.Request) {
	if !s.hasLists(w) {
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 20*time.Second)
	defer cancel()
	l, es, ok := s.listOf(ctx, w, "chart:"+r.PathValue("platform")+":"+r.PathValue("key"))
	if !ok {
		return
	}
	out := make([]tvChartEntry, 0, len(es))
	for _, e := range es {
		x := tvChartEntry{Title: e.Title, Artist: e.Artist, Album: e.Album, DurationMS: e.DurationMS, State: e.State,
			Cover: e.Cover, Key: e.Key, Source: e.Source, Origin: e.Origin, ByName: e.ByName}
		if e.Track != nil {
			t := tvTrackFrom(*e.Track)
			x.Track = &t
		}
		out = append(out, x)
	}
	writeJSON(w, http.StatusOK, map[string]any{"name": l.Name, "synced_ms": l.SyncedMS, "entries": out, "summary": lists.Count(es)})
}
