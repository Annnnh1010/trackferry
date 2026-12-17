package api

import (
	"trackferry/internal/space"

	"encoding/csv"
	"encoding/json"
	"net/http"
	"slices"
	"strconv"
	"strings"
	"time"

	"trackferry/internal/library"
	"trackferry/internal/names"
)

func (s *Server) missing(w http.ResponseWriter, r *http.Request) ([]library.Missing, bool) {
	plays, err := s.Store.OnlinePlays(r.Context())
	if err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return nil, false
	}
	gone := s.dismissed(r)
	out := []library.Missing{}
	for _, m := range s.Library.Missing(plays) {
		if !m.Owned && !slices.ContainsFunc(gone, song{m.Title, m.Artist}.same) {
			out = append(out, m)
		}
	}
	// The songs of the 网易云 playlists copied here that the library lacks, saying which.
	if s.Lists != nil {
		lacked, err := s.Lists.Lacking(r.Context())
		if err != nil {
			s.Log.Warn("缺歌　网易云歌单读不到", "原因", err)
		}
		for _, l := range lacked {
			k := song{l.Title, l.Artist}
			if slices.ContainsFunc(gone, k.same) {
				continue
			}
			i := slices.IndexFunc(out, func(m library.Missing) bool { return k.same(song{m.Title, m.Artist}) })
			if i < 0 {
				out = append(out, library.Missing{Title: l.Title, Artist: l.Artist})
				i = len(out) - 1
			}
			if !slices.Contains(out[i].Lists, l.List) {
				out[i].Lists = append(out[i].Lists, l.List)
			}
		}
	}
	return out, true
}

// settingDismissed lists the songs taken off the list by hand.
const settingDismissed = "missing.dismissed"

const maxDismissed = 2000

// song names a song by words; singers may be credited differently from play to play.
type song struct {
	Title  string `json:"title"`
	Artist string `json:"artist"`
}

func (a song) same(b song) bool {
	return names.Norm(a.Title) == names.Norm(b.Title) && (names.Norm(a.Artist) == names.Norm(b.Artist) || names.SameArtist(a.Artist, b.Artist))
}

func (s *Server) dismissed(r *http.Request) (out []song) {
	raw, _ := s.Store.Setting(r.Context(), settingDismissed)
	json.Unmarshal([]byte(raw), &out)
	return out
}

// libraryMissingDismiss takes a song off the list for good, or puts it back.
func (s *Server) libraryMissingDismiss(w http.ResponseWriter, r *http.Request) {
	var req struct {
		song
		Back bool `json:"back"`
	}
	if !readJSON(w, r, &req) {
		return
	}
	if names.Norm(req.Title) == "" || len(req.Title)+len(req.Artist) > 600 {
		writeError(w, http.StatusBadRequest, "bad_song", "没说是哪首歌")
		return
	}
	s.missMu.Lock()
	defer s.missMu.Unlock()
	gone := slices.DeleteFunc(s.dismissed(r), req.song.same)
	if !req.Back {
		gone = append(gone, req.song)
	}
	if len(gone) > maxDismissed {
		gone = gone[len(gone)-maxDismissed:]
	}
	raw, _ := json.Marshal(gone)
	if err := s.Store.SetSetting(r.Context(), settingDismissed, string(raw)); err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	s.libraryMissing(w, r)
}

func (s *Server) libraryMissing(w http.ResponseWriter, r *http.Request) {
	if songs, ok := s.missing(w, r); ok {
		writeJSON(w, http.StatusOK, map[string]any{"songs": songs})
	}
}

// libraryMissingCSV exports what the library still lacks.
func (s *Server) libraryMissingCSV(w http.ResponseWriter, r *http.Request) {
	songs, ok := s.missing(w, r)
	if !ok {
		return
	}
	h := w.Header()
	h.Set("Content-Type", "text/csv; charset=utf-8")
	h.Set("Content-Disposition", `attachment; filename="trackferry-missing.csv"`)
	h.Set("Cache-Control", "no-store")
	w.Write([]byte{0xEF, 0xBB, 0xBF}) // a BOM: spreadsheets take it for another encoding otherwise
	c := csv.NewWriter(w)
	c.Write([]string{"歌名", "歌手", "次数", "最近一次", "在哪些网易云歌单里"})
	for _, m := range songs {
		last := ""
		if m.LastMS > 0 {
			last = time.UnixMilli(m.LastMS).Format("2006-01-02 15:04")
		}
		c.Write([]string{cell(m.Title), cell(m.Artist), strconv.Itoa(m.Plays), last, cell(strings.Join(m.Lists, "、"))})
	}
	c.Flush()
}

// cell keeps a spreadsheet from taking a platform's text for a formula.
func cell(s string) string {
	if s != "" && strings.ContainsRune("=+-@\t\r", rune(s[0])) {
		return "'" + s
	}
	return s
}

func (s *Server) cacheStatus(w http.ResponseWriter, _ *http.Request) {
	writeJSON(w, http.StatusOK, s.Cache.Status())
}

// Settings of what is cached: the one limit every cache shares, in MB or space.NoLimit, and
// whether online songs are kept ("off": not, "on": yes).
const (
	SettingCache = "space.limit_mb"
	SettingSongs = "cache.songs"
	// SettingOldCache is the limit of the online songs alone, from before the limit was shared:
	// 0 switched them off. It is read until a shared limit is set.
	SettingOldCache = "cache.limit_mb"
)

// Limits reads the settings. Without a shared limit yet, one comes from the old limit of the
// songs alone: never below the default, as the converted MP3s and the covers now count too, so
// that what was kept before is not cleared on the first start.
func Limits(v, old, songs string) (mb int, on bool) {
	mb = space.DefaultMB
	n, err := strconv.Atoi(old)
	oldOff := err == nil && n == 0
	on = songs == "on" || songs == "" && !oldOff
	if l, err := strconv.Atoi(v); err == nil && space.Valid(l) {
		return l, on
	}
	switch {
	case err != nil || n == 0:
	case n == space.NoLimit:
		mb = space.NoLimit
	case n > 0:
		mb = min(max(n, space.DefaultMB), space.MaxMB)
	}
	return mb, on
}

func (s *Server) cacheLimit(w http.ResponseWriter, r *http.Request) {
	var req struct {
		LimitMB *int  `json:"limit_mb"`
		On      *bool `json:"on"`
	}
	if !readJSON(w, r, &req) {
		return
	}
	if req.LimitMB == nil && req.On == nil || req.LimitMB != nil && !space.Valid(*req.LimitMB) {
		writeError(w, http.StatusBadRequest, "bad_limit", "上限要在 512 MB 到 100 GB 之间，或者不限")
		return
	}
	if req.LimitMB != nil {
		if err := s.Store.SetSetting(r.Context(), SettingCache, strconv.Itoa(*req.LimitMB)); err != nil {
			writeError(w, http.StatusInternalServerError, "internal", err.Error())
			return
		}
		if s.Space != nil {
			s.Space.SetLimit(*req.LimitMB)
		}
	}
	if req.On != nil {
		v := "on"
		if !*req.On {
			v = "off"
		}
		if err := s.Store.SetSetting(r.Context(), SettingSongs, v); err != nil {
			writeError(w, http.StatusInternalServerError, "internal", err.Error())
			return
		}
		s.Cache.SetOn(*req.On)
	}
	s.cacheStatus(w, r)
}

func (s *Server) cacheClear(w http.ResponseWriter, r *http.Request) {
	s.Cache.Clear()
	s.cacheStatus(w, r)
}
