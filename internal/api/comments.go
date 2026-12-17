package api

import (
	"context"
	"errors"
	"net/http"
	"strconv"
	"strings"
	"time"

	"trackferry/internal/comments"
	"trackferry/internal/subsonic"
)

// Settings of the hot comments; both are on unless turned off.
const (
	commentsOff    = "comments.off"
	commentsCovers = "comments.no_covers"
)

type commentsPrefs struct {
	On     bool `json:"on"`
	Covers bool `json:"covers"` // a cover's comments when the original is not on 网易云
}

func (s *Server) commentsPrefs(ctx context.Context) commentsPrefs {
	off, _ := s.Store.Setting(ctx, commentsOff)
	no, _ := s.Store.Setting(ctx, commentsCovers)
	return commentsPrefs{On: off != "1", Covers: no != "1"}
}

func (s *Server) commentsSettings(w http.ResponseWriter, r *http.Request) {
	writeJSON(w, http.StatusOK, s.commentsPrefs(r.Context()))
}

func (s *Server) commentsSave(w http.ResponseWriter, r *http.Request) {
	p := s.commentsPrefs(r.Context()) // what is left out stays
	if !readJSON(w, r, &p) {
		return
	}
	flag := func(b bool) string {
		if b {
			return ""
		}
		return "1"
	}
	if err := s.Store.SetSetting(r.Context(), commentsOff, flag(p.On)); err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	if err := s.Store.SetSetting(r.Context(), commentsCovers, flag(p.Covers)); err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	writeJSON(w, http.StatusOK, p)
}

// songComments gives a page of a song's hot or newest comments. Whatever goes wrong, the answer
// is an empty page: the comments are a nicety, never a failure on the page.
func (s *Server) songComments(w http.ResponseWriter, r *http.Request) {
	q := r.URL.Query()
	title, artist, key := q.Get("title"), q.Get("artist"), q.Get("online")
	if len(title) > 300 || len(artist) > 300 || len(key) > 300 || (title == "" && key == "") {
		writeError(w, http.StatusBadRequest, "bad_request", "要歌名")
		return
	}
	prefs := s.commentsPrefs(r.Context())
	if !prefs.On {
		writeJSON(w, http.StatusOK, map[string]any{"on": false, "items": []any{}, "total": 0})
		return
	}
	offset, _ := strconv.Atoi(q.Get("offset"))
	// 当在线歌曲来自 Subsonic 聚合的网易云条目时，直接映射为网易云歌曲 ID 以精准获取原曲热评
	if src, songID, ok := strings.Cut(key, ":"); ok && strings.HasPrefix(src, subsonic.Prefix) {
		if nid := subsonic.NeteaseSongID(songID); nid != "" {
			key = "netease:" + nid
		}
	}
	ctx, cancel := context.WithTimeout(r.Context(), 12*time.Second)
	defer cancel()
	p, err := s.Comments.Get(ctx, comments.Query{Title: title, Artist: artist, Online: key, Covers: prefs.Covers}, q.Get("tab"), offset)
	if err != nil && !errors.Is(err, context.Canceled) && s.Log != nil {
		s.Log.Debug("热评　没取到", "歌", title, "歌手", artist, "原因", err.Error())
	}
	writeJSON(w, http.StatusOK, struct {
		On bool `json:"on"`
		comments.Page
	}{true, p})
}
