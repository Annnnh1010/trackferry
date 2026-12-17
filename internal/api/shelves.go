package api

import (
	"errors"
	"net/http"
	"strconv"
	"strings"

	"trackferry/internal/online"
)

// shelfPage is how many albums or artists a search shows at a time.
const shelfPage = 20

// onlineShelves finds albums or artists online by name, a page at a time: the search page's
// 歌手、专辑 tabs, and 加载更多 under them.
func (s *Server) onlineShelves(kind string) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		q := strings.TrimSpace(r.URL.Query().Get("q"))
		if q == "" || len([]rune(q)) > 100 {
			writeError(w, http.StatusBadRequest, "bad_text", "搜索词要在 1 到 100 字之间")
			return
		}
		c := s.catalog(w)
		if c == nil {
			return
		}
		pn, _ := strconv.Atoi(r.URL.Query().Get("page"))
		pn = min(max(pn, 1), 50)
		p, err := c.Find(r.Context(), kind, q, pn, shelfPage)
		if err != nil {
			writeError(w, http.StatusBadGateway, "online_failed", "在线平台这次没有回应："+online.Describe(err))
			return
		}
		writeJSON(w, http.StatusOK, map[string]any{"items": p.Items, "total": p.Total, "more": p.More, "page": pn})
	}
}

// onlineArtistAlbums are an online artist's albums, the newest first, a page at a time.
func (s *Server) onlineArtistAlbums(w http.ResponseWriter, r *http.Request) {
	c := s.catalog(w)
	if c == nil {
		return
	}
	pn, _ := strconv.Atoi(r.URL.Query().Get("page"))
	pn = min(max(pn, 1), 50)
	p, err := c.ArtistAlbums(r.Context(), r.PathValue("source"), r.PathValue("id"), pn, shelfPage)
	switch {
	case errors.Is(err, online.ErrNoShelf):
		writeError(w, http.StatusNotFound, "not_found", err.Error())
		return
	case err != nil:
		writeError(w, http.StatusBadGateway, "online_failed", "在线平台这次没有回应："+online.Describe(err))
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"items": p.Items, "total": p.Total, "more": p.More, "page": pn})
}

func (s *Server) catalog(w http.ResponseWriter) *online.Catalog {
	if s.Lists == nil || s.Lists.Catalog == nil {
		writeError(w, http.StatusServiceUnavailable, "no_catalog", online.ErrNoCatalog.Error())
		return nil
	}
	return s.Lists.Catalog
}
