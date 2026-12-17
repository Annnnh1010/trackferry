package api

import (
	"context"
	"errors"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"time"

	"trackferry/internal/fill"
	"trackferry/internal/netcover"
	"trackferry/internal/online"
)

// netCover serves a platform's cover picture, kept on disk after the first ask.
func (s *Server) netCover(w http.ResponseWriter, r *http.Request, id string) {
	if s.NetCovers == nil {
		writeError(w, http.StatusNotFound, "no_cover", "没有这张封面")
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 20*time.Second)
	defer cancel()
	mime, b, err := s.NetCovers.Get(ctx, id)
	if err != nil {
		code := http.StatusBadGateway
		if errors.Is(err, netcover.ErrNoCover) {
			code = http.StatusNotFound
		}
		writeError(w, code, "no_cover", "没有这张封面")
		return
	}
	w.Header().Set("Content-Type", mime)
	// The ID is the picture's address: it never names another picture.
	w.Header().Set("Cache-Control", "private, max-age=2592000, immutable")
	w.Write(b)
}

// A miss is asked for again after this; lyrics found are kept.
const onlineLyricsAgain = 3 * 24 * time.Hour

// onlineLyrics gets an online song's lyrics: ?key=. The copy that really played first, then its own
// platform; when that has none, the same way a library song's are found: the library's copy of the
// song, then the other platforms. Kept once found, misses for a while.
func (s *Server) onlineLyrics(w http.ResponseWriter, r *http.Request) {
	key := r.URL.Query().Get("key")
	source, _, ok := strings.Cut(key, ":")
	if !ok || len(key) > 300 {
		writeError(w, http.StatusBadRequest, "bad_request", "要 key")
		return
	}
	kept, keptFrom, at, hit, err := s.Store.OnlineLyrics(r.Context(), key)
	hit = hit && err == nil
	if hit && kept != "" {
		writeJSON(w, http.StatusOK, map[string]any{"lyrics": kept, "from": elsewhere(keptFrom, source)})
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 12*time.Second)
	defer cancel()
	// 这首实际放的那一份（按歌名找来的、别家代放的）先问：和正在听的版本对得上，也比按歌名再找一遍快
	if c, ok := s.Router.Online.PlayedAs(key); ok {
		if text, err := s.Router.Online.LyricsOf(ctx, c); err == nil && strings.TrimSpace(text) != "" {
			_ = s.Store.KeepOnlineLyrics(context.WithoutCancel(ctx), key, text, c.Source)
			writeJSON(w, http.StatusOK, map[string]any{"lyrics": text, "from": elsewhere(c.Source, source)})
			return
		}
	}
	if hit && time.Since(at) < onlineLyricsAgain {
		writeJSON(w, http.StatusOK, map[string]any{"lyrics": "", "from": ""})
		return
	}
	if title, artist, ok := online.ByName(key); ok { // a song known by its names only: wherever has them
		text, from := s.lyricsByName(ctx, title, artist, 0, "")
		if text == "" && ctx.Err() != nil {
			writeError(w, http.StatusBadGateway, "no_lyrics", "歌词暂时读不到")
			return
		}
		_ = s.Store.KeepOnlineLyrics(context.WithoutCancel(ctx), key, text, from)
		writeJSON(w, http.StatusOK, map[string]any{"lyrics": text, "from": from})
		return
	}
	text, err := s.Router.Online.Lyrics(ctx, key)
	from := source
	switch {
	case err == nil, errors.Is(err, online.ErrNoLyrics):
	case errors.Is(err, online.ErrGone):
		writeError(w, http.StatusNotFound, "gone", err.Error())
		return
	default:
		text = "" // its platform cannot be reached now: the others may have them
	}
	if strings.TrimSpace(text) == "" {
		text, from = s.lyricsElsewhere(ctx, key, source)
	}
	if text == "" && (err != nil && !errors.Is(err, online.ErrNoLyrics) || ctx.Err() != nil) {
		writeError(w, http.StatusBadGateway, "no_lyrics", "歌词暂时读不到") // not kept: asked again next time
		return
	}
	_ = s.Store.KeepOnlineLyrics(context.WithoutCancel(ctx), key, text, from)
	writeJSON(w, http.StatusOK, map[string]any{"lyrics": text, "from": elsewhere(from, source)})
}

// lyricsElsewhere finds an online song's lyrics where it did not come from: the library's
// copy of the same song, then the other platforms. from is "library" or the platform.
func (s *Server) lyricsElsewhere(ctx context.Context, key, source string) (text, from string) {
	c, ok := s.Router.Online.Song(key)
	if !ok {
		return "", ""
	}
	return s.lyricsByName(ctx, c.Title, c.Artist, c.Duration.Milliseconds(), source)
}

// lyricsByName finds a song's lyrics by its title and singer: the library's copy, then the
// platforms (but skip, where the song came from). from is "library" or the platform.
func (s *Server) lyricsByName(ctx context.Context, title, artist string, ms int64, skip string) (text, from string) {
	if t, ok := s.Library.Locate(title, artist); ok {
		if text, err := s.trackLyrics(ctx, t); err == nil && strings.TrimSpace(text) != "" {
			return text, "library"
		}
	}
	if s.Fill != nil && s.Fill.On(ctx) {
		return s.Fill.LookLyrics(ctx, title, artist, ms, skip)
	}
	// Filling the library's lyrics is off: the platforms are still asked for this one song.
	c, ok := s.Router.Online.Lookup(ctx, title, artist, ms, func(src string) bool { return src == skip }, func(online.Candidate) bool { return true })
	if !ok {
		return "", ""
	}
	if text, err := s.Router.Online.LyricsOf(ctx, c); err == nil && strings.TrimSpace(text) != "" {
		return text, c.Source
	}
	return "", ""
}

// elsewhere is where lyrics came from when not from the song's own platform, else "".
func elsewhere(from, source string) string {
	if from == source {
		return ""
	}
	return from
}

// findCover is the cover a song shows when where it came from has none, by its names:
// ?title=&artist=&album=&duration_ms=, and quick=1 to only look at what is already known (the
// library, covers found before), as lists do. It sends the picture's own address, or 204.
func (s *Server) findCover(w http.ResponseWriter, r *http.Request) {
	q := r.URL.Query()
	title, artist := q.Get("title"), q.Get("artist")
	if title == "" || artist == "" || len(title)+len(artist)+len(q.Get("album")) > 600 || s.Fill == nil {
		w.WriteHeader(http.StatusNoContent)
		return
	}
	ms, _ := strconv.ParseInt(q.Get("duration_ms"), 10, 64)
	ctx, cancel := context.WithTimeout(r.Context(), 12*time.Second)
	defer cancel()
	id := s.Fill.SongCover(ctx, title, artist, q.Get("album"), ms, q.Get("quick") == "1")
	if id == "" { // no content rather than not found: a page asks for many, and a browser logs every 404
		w.Header().Set("Cache-Control", "private, max-age=300")
		w.WriteHeader(http.StatusNoContent)
		return
	}
	size := q.Get("size")
	if size != "160" && size != "600" && size != "1024" {
		size = "600"
	}
	w.Header().Set("Cache-Control", "private, max-age=3600")
	http.Redirect(w, r, "/api/cover/"+url.PathEscape(id)+"?size="+size, http.StatusFound)
}

func (s *Server) fillStatus(ctx context.Context) *fill.Status {
	if s.Fill == nil {
		return nil
	}
	st := s.Fill.Status(ctx)
	return &st
}

func (s *Server) fillUpdate(w http.ResponseWriter, r *http.Request) {
	var req struct {
		On bool `json:"on"`
	}
	if !readJSON(w, r, &req) {
		return
	}
	if s.Fill == nil {
		writeError(w, http.StatusNotFound, "no_fill", "这个服务器不补封面歌词")
		return
	}
	if err := s.Fill.SetOn(r.Context(), req.On); err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"fill": s.fillStatus(r.Context())})
}
