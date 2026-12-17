package api

import (
	"bytes"
	"encoding/json"
	"io"
	"net/http"

	"trackferry/internal/acquire"
	"trackferry/internal/lists"
)

func (s *Server) acquireOverview(w http.ResponseWriter, r *http.Request) {
	if s.Acquire == nil {
		writeJSON(w, http.StatusOK, acquire.Overview{
			Settings: acquire.DefaultSettings(),
			Status:   acquire.DirInfo{Error: "转存服务未启用", Targets: []acquire.TargetLibrary{}},
			Tasks:    []acquire.Task{},
		})
		return
	}
	writeJSON(w, http.StatusOK, s.Acquire.Overview(r.Context()))
}

func (s *Server) acquireSettingsSave(w http.ResponseWriter, r *http.Request) {
	if s.Acquire == nil {
		writeError(w, http.StatusNotFound, "no_acquire", "转存服务未启用")
		return
	}
	// 以当前持久化配置为基底解码，支持前端增量或全量提交而不会将未传字段重置为零值
	req := s.Acquire.Settings(r.Context())
	if !readJSON(w, r, &req) {
		return
	}
	if _, err := s.Acquire.SaveSettings(r.Context(), req); err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	writeJSON(w, http.StatusOK, s.Acquire.Overview(r.Context()))
}

func (s *Server) acquireEnqueue(w http.ResponseWriter, r *http.Request) {
	if s.Acquire == nil {
		writeError(w, http.StatusNotFound, "no_acquire", "转存服务未启用")
		return
	}
	var req struct {
		Songs     []acquire.SongReq `json:"songs"`
		Favorite  bool              `json:"favorite"`
		Favorites []string          `json:"favorites"`
		Playlists []string          `json:"playlists"`
	}
	if !readJSON(w, r, &req) {
		return
	}
	if len(req.Songs) == 0 || len(req.Songs) > 200 {
		writeError(w, http.StatusBadRequest, "bad_songs", "单次可提交 1 到 200 首歌曲转存")
		return
	}

	favTargets := req.Favorites
	if req.Favorite {
		if len(favTargets) == 0 && s.Library != nil {
			for _, srv := range s.Library.On(r.Context()) {
				favTargets = append(favTargets, srv.Kind())
			}
		}
		if s.Lists != nil {
			for _, sg := range req.Songs {
				_, _ = s.Lists.WriteFavorites(r.Context(), lists.Song{Key: sg.Key, Title: sg.Title, Artist: sg.Artist, Album: sg.Album}, true, []string{lists.HomeLocal})
			}
		}
	}

	tasks, err := s.Acquire.Enqueue(r.Context(), req.Songs, favTargets, req.Playlists)
	if err != nil {
		writeError(w, http.StatusConflict, "acquire_unavailable", err.Error())
		return
	}
	writeJSON(w, http.StatusAccepted, map[string]any{
		"tasks":    tasks,
		"overview": s.Acquire.Overview(r.Context()),
	})
}

func (s *Server) acquireRetry(w http.ResponseWriter, r *http.Request) {
	if s.Acquire == nil {
		writeError(w, http.StatusNotFound, "no_acquire", "转存服务未启用")
		return
	}
	var req struct {
		ID string `json:"id"`
	}
	if r.ContentLength != 0 {
		dec := http.MaxBytesReader(w, r.Body, 4<<10)
		defer dec.Close()
		if err := decodeOptionalJSON(dec, &req); err != nil {
			writeError(w, http.StatusBadRequest, "bad_json", "请求格式不对")
			return
		}
	}
	tasks, err := s.Acquire.RetryFailed(r.Context(), req.ID)
	if err != nil {
		writeError(w, http.StatusConflict, "retry_unavailable", err.Error())
		return
	}
	writeJSON(w, http.StatusAccepted, map[string]any{
		"tasks":    tasks,
		"overview": s.Acquire.Overview(r.Context()),
	})
}

func (s *Server) acquireScan(w http.ResponseWriter, r *http.Request) {
	if s.Acquire == nil {
		writeError(w, http.StatusNotFound, "no_acquire", "转存服务未启用")
		return
	}
	if err := s.Acquire.TriggerScanNow(r.Context()); err != nil {
		logErr("通知曲库扫描失败", r.URL.Path, err)
		writeError(w, http.StatusBadGateway, "scan_failed", "没能让曲库重新扫描，稍后再试")
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":       true,
		"overview": s.Acquire.Overview(r.Context()),
	})
}

func (s *Server) acquireMissing(w http.ResponseWriter, r *http.Request) {
	if s.Acquire == nil {
		writeError(w, http.StatusNotFound, "no_acquire", "转存服务未启用")
		return
	}
	var req struct {
		Limit int `json:"limit"`
	}
	if r.ContentLength != 0 {
		dec := http.MaxBytesReader(w, r.Body, 4<<10)
		defer dec.Close()
		if err := decodeOptionalJSON(dec, &req); err != nil {
			writeError(w, http.StatusBadRequest, "bad_json", "请求格式不对")
			return
		}
	}
	limit := req.Limit
	if limit <= 0 {
		limit = 50
	}
	limit = min(limit, 200)

	missingSongs, ok := s.missing(w, r)
	if !ok {
		return
	}
	if len(missingSongs) == 0 {
		writeJSON(w, http.StatusOK, map[string]any{
			"queued":   0,
			"tasks":    []acquire.Task{},
			"overview": s.Acquire.Overview(r.Context()),
		})
		return
	}
	if len(missingSongs) > limit {
		missingSongs = missingSongs[:limit]
	}
	reqs := make([]acquire.SongReq, 0, len(missingSongs))
	for _, m := range missingSongs {
		reqs = append(reqs, acquire.SongReq{Title: m.Title, Artist: m.Artist})
	}
	tasks, err := s.Acquire.Enqueue(r.Context(), reqs, nil, nil)
	if err != nil {
		writeError(w, http.StatusConflict, "acquire_unavailable", err.Error())
		return
	}
	writeJSON(w, http.StatusAccepted, map[string]any{
		"queued":   len(tasks),
		"tasks":    tasks,
		"overview": s.Acquire.Overview(r.Context()),
	})
}

func (s *Server) acquireClear(w http.ResponseWriter, r *http.Request) {
	if s.Acquire == nil {
		writeError(w, http.StatusNotFound, "no_acquire", "转存服务未启用")
		return
	}
	removed := s.Acquire.ClearFinished()
	writeJSON(w, http.StatusOK, map[string]any{
		"removed":  removed,
		"overview": s.Acquire.Overview(r.Context()),
	})
}

func decodeOptionalJSON(r io.Reader, dst any) error {
	b, err := io.ReadAll(r)
	if err != nil {
		return err
	}
	if len(bytes.TrimSpace(b)) == 0 {
		return nil
	}
	dec := json.NewDecoder(bytes.NewReader(b))
	dec.DisallowUnknownFields()
	return dec.Decode(dst)
}
