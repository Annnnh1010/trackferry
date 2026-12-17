package api

import (
	"errors"
	"net/http"

	"trackferry/internal/online"
	"trackferry/internal/subsonic"
)

// subsonicServers are the servers with how each stands as a platform.
func (s *Server) subsonicServers() map[string]any {
	health := map[string]online.Health{}
	if s.Router.Online != nil {
		for _, h := range s.Router.Online.Health() {
			health[h.Source] = h
		}
	}
	type row struct {
		subsonic.View
		Health online.Health `json:"health"`
	}
	out := []row{}
	for _, v := range s.Subsonic.Servers() {
		out = append(out, row{v, health[v.Source]})
	}
	return map[string]any{"servers": out, "max": subsonic.MaxServers}
}

func (s *Server) subsonicList(w http.ResponseWriter, r *http.Request) {
	writeJSON(w, http.StatusOK, s.subsonicServers())
}

type subsonicDraft struct {
	ID string `json:"id,omitempty"` // the kept server whose password stands when none is typed
	subsonic.Draft
}

// subsonicTry asks a server as the form says and keeps nothing. How it went is the answer,
// failed or not.
func (s *Server) subsonicTry(w http.ResponseWriter, r *http.Request) {
	var d subsonicDraft
	if !readJSON(w, r, &d) {
		return
	}
	writeJSON(w, http.StatusOK, s.Subsonic.Try(r.Context(), d.ID, d.Draft))
}

func (s *Server) subsonicSave(w http.ResponseWriter, r *http.Request) {
	var d subsonic.Draft
	if !readJSON(w, r, &d) {
		return
	}
	v, rep, err := s.Subsonic.Save(r.Context(), r.PathValue("id"), d)
	switch {
	case errors.Is(err, subsonic.ErrNoServer):
		writeError(w, http.StatusNotFound, "no_server", err.Error())
		return
	case errors.Is(err, subsonic.ErrFailed):
		writeJSON(w, http.StatusUnprocessableEntity, map[string]any{"error": "subsonic_failed", "message": rep.Error, "report": rep})
		return
	case errors.Is(err, subsonic.ErrTwice), errors.Is(err, subsonic.ErrTooMany):
		writeError(w, http.StatusConflict, "subsonic_conflict", err.Error())
		return
	case err != nil:
		s.Log.Warn("Subsonic　服务器没存下", "原因", err)
		writeError(w, http.StatusInternalServerError, "internal", "没存下，再试一次")
		return
	}
	out := s.subsonicServers()
	out["server"], out["report"] = v, rep
	writeJSON(w, http.StatusOK, out)
}

func (s *Server) subsonicDelete(w http.ResponseWriter, r *http.Request) {
	if err := s.Subsonic.Delete(r.PathValue("id")); errors.Is(err, subsonic.ErrNoServer) {
		writeError(w, http.StatusNotFound, "no_server", err.Error())
		return
	} else if err != nil {
		writeError(w, http.StatusInternalServerError, "internal", "没删掉，再试一次")
		return
	}
	writeJSON(w, http.StatusOK, s.subsonicServers())
}

// subsonicKeep turns keeping a server's songs here on or off, and chooses how they are kept:
// {"keep": true} and/or {"mp3": false}.
func (s *Server) subsonicKeep(w http.ResponseWriter, r *http.Request) {
	var b struct {
		Keep    *bool `json:"keep"`
		MP3     *bool `json:"mp3"`
		CastMP3 *bool `json:"cast_mp3"`
	}
	if !readJSON(w, r, &b) {
		return
	}
	_, err := s.Subsonic.SetAudioPrefs(r.PathValue("id"), b.Keep, b.MP3, b.CastMP3)
	if errors.Is(err, subsonic.ErrNoServer) {
		writeError(w, http.StatusNotFound, "no_server", err.Error())
		return
	} else if err != nil {
		writeError(w, http.StatusInternalServerError, "internal", "没存下，再试一次")
		return
	}
	writeJSON(w, http.StatusOK, s.subsonicServers())
}

// subsonicBadge 换上或去掉一台服务器的自选角标：{"badge": "data:image/png;base64,…"}，空为恢复默认。
func (s *Server) subsonicBadge(w http.ResponseWriter, r *http.Request) {
	var b struct {
		Badge string `json:"badge"`
	}
	if !readJSONLimit(w, r, &b, subsonic.MaxBadge+1024) {
		return
	}
	_, err := s.Subsonic.SetBadge(r.PathValue("id"), b.Badge)
	switch {
	case errors.Is(err, subsonic.ErrNoServer):
		writeError(w, http.StatusNotFound, "no_server", err.Error())
		return
	case errors.Is(err, subsonic.ErrBadBadge):
		writeError(w, http.StatusBadRequest, "bad_badge", err.Error())
		return
	case err != nil:
		writeError(w, http.StatusInternalServerError, "internal", "没存下，再试一次")
		return
	}
	writeJSON(w, http.StatusOK, s.subsonicServers())
}

// subsonicSearch 对单台已保存的 Subsonic 服务器执行实时试搜，返回平台分类、封面、规格与响应耗时。
func (s *Server) subsonicSearch(w http.ResponseWriter, r *http.Request) {
	q := r.URL.Query().Get("q")
	hits, took, err := s.Subsonic.QuickSearch(r.Context(), r.PathValue("id"), q, 8)
	if errors.Is(err, subsonic.ErrNoServer) {
		writeError(w, http.StatusNotFound, "no_server", err.Error())
		return
	}
	if err != nil {
		logErr("音乐服务器搜索失败", r.URL.Path, err)
		writeError(w, http.StatusBadGateway, "subsonic_search_failed", "音乐服务器没有回应，稍后再试")
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"songs": hits, "ms": took})
}
