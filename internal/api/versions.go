package api

import (
	"context"
	"net/http"
	"sort"
	"sync"
	"time"

	"trackferry/internal/names"
	"trackferry/internal/online"
)

// version is one way to play the song on screen: a file of the library or a platform's copy.
type version struct {
	TrackID    int64    `json:"track_id,omitempty"`
	Online     string   `json:"online,omitempty"` // key to play it by
	Source     string   `json:"source"`           // library | kuwo | kugou | migu | netease | subsonic-*
	Origin     string   `json:"origin,omitempty"` // Subsonic 条目的来源分类标识
	Title      string   `json:"title"`
	Artist     string   `json:"artist"`
	Album      string   `json:"album,omitempty"`
	Cover      string   `json:"cover,omitempty"`
	DurationMS int64    `json:"duration_ms"`
	Tech       techView `json:"tech"`
	Error      string   `json:"error,omitempty"` // the platform has it but would not play it
}

// Versions are probed for real, so a list is kept a while: opening the panel again does not
// ask every platform again.
var (
	versionsMu   sync.Mutex
	versionsKept = map[string]keptVersions{}
)

type keptVersions struct {
	at   time.Time
	list []version
}

const versionsFor = 10 * time.Minute

// versions lists the copies of a song there are: ?title=&artist=.
func (s *Server) versions(w http.ResponseWriter, r *http.Request) {
	q := r.URL.Query()
	title, artist := q.Get("title"), q.Get("artist")
	if names.Norm(title) == "" || len(title) > 300 || len(artist) > 300 {
		writeError(w, http.StatusBadRequest, "bad_request", "要歌名")
		return
	}
	key := names.Norm(title) + "\x00" + names.Norm(artist)
	versionsMu.Lock()
	if k, ok := versionsKept[key]; ok && time.Since(k.at) < versionsFor && q.Get("fresh") == "" {
		versionsMu.Unlock()
		writeJSON(w, http.StatusOK, map[string]any{"versions": k.list})
		return
	}
	versionsMu.Unlock()

	var out []version
	plain := names.Norm(title)
	for _, m := range s.Library.Song(title, artist, title).Matches {
		if names.Norm(m.Title) != plain || artist != "" && !names.ArtistMatch(m.Artist, artist) {
			continue
		}
		out = append(out, version{TrackID: m.ID, Source: "library", Title: m.Title, Artist: m.Artist, Album: m.Album, Cover: m.Cover,
			DurationMS: m.DurationMS, Tech: s.trackTech(m.TrackRow)})
	}

	// One copy per platform, the closest to the song, each actually fetched to read what it is.
	ctx, cancel := context.WithTimeout(r.Context(), 12*time.Second)
	defer cancel()
	found, _ := s.Router.Online.Search(ctx, title+" "+artist)
	picked := map[string]bool{}
	var candidates []online.Candidate
	var onlineVers []version
	for _, c := range found {
		pickKey := c.Source + "\x00" + c.Origin
		if picked[pickKey] || c.Restricted || c.Key == "" || names.Norm(c.Title) != plain || artist != "" && !names.ArtistMatch(c.Artist, artist) {
			continue
		}
		picked[pickKey] = true
		candidates = append(candidates, c)
		onlineVers = append(onlineVers, version{Online: c.Key, Source: c.Source, Origin: c.Origin, Title: c.Title, Artist: c.Artist, Album: c.Album, Cover: c.Cover, DurationMS: c.DurationMS})
	}
	var wg sync.WaitGroup
	for i := range onlineVers {
		cand := candidates[i]
		wg.Add(1)
		go func(v *version, c online.Candidate) {
			defer wg.Done()
			f, err := s.Router.Online.Take(ctx, v.Online)
			if err != nil {
				v.Error = err.Error()
				return
			}
			// 若音源提供原始高规格文件（如无损 FLAC），展示其原始规格而非兼容转码流规格
			if c.Format != "" && c.Format != "mp3" && s.Router.Online.Shapes(c.Source) {
				t := c.File
				t.Format = c.Format
				v.Tech = viewOf(t, t.Kbps > 0 || t.SampleRate > 0)
			} else {
				v.Tech = viewOf(onlineTech(f.Stream.Kbps, f.Stream.SampleRate), f.Stream.Kbps > 0)
			}
			if d := f.Stream.Duration.Milliseconds(); d > 0 {
				v.DurationMS = d
			}
		}(&onlineVers[i], cand)
	}
	wg.Wait()
	out = append(out, onlineVers...)
	rank := map[string]int{"hires": 0, "lossless": 1, "high": 2, "standard": 3, "": 4}
	sort.SliceStable(out, func(i, j int) bool {
		if (out[i].Error == "") != (out[j].Error == "") {
			return out[i].Error == ""
		}
		if rank[out[i].Tech.Tier] != rank[out[j].Tech.Tier] {
			return rank[out[i].Tech.Tier] < rank[out[j].Tech.Tier]
		}
		return out[i].Tech.Kbps > out[j].Tech.Kbps
	})
	if out == nil {
		out = []version{}
	}
	versionsMu.Lock()
	for k, v := range versionsKept {
		if time.Since(v.at) > versionsFor {
			delete(versionsKept, k)
		}
	}
	versionsKept[key] = keptVersions{time.Now(), out}
	versionsMu.Unlock()
	writeJSON(w, http.StatusOK, map[string]any{"versions": out})
}
