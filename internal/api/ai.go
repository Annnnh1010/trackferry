package api

import (
	"context"
	"net/http"
	"strconv"
	"strings"
	"time"
	"unicode/utf8"

	"trackferry/internal/aimode"
	"trackferry/internal/store"
)

func (s *Server) aiState(w http.ResponseWriter, _ *http.Request) {
	writeJSON(w, http.StatusOK, s.AI.View())
}

func (s *Server) aiHistory(w http.ResponseWriter, r *http.Request) {
	page, _ := strconv.Atoi(r.URL.Query().Get("page"))
	anchor, _ := strconv.ParseInt(r.URL.Query().Get("anchor"), 10, 64)
	writeJSON(w, http.StatusOK, s.AI.History(page, anchor))
}

func (s *Server) aiHistoryTurn(w http.ResponseWriter, r *http.Request) {
	id, _ := strconv.ParseInt(r.PathValue("id"), 10, 64)
	detail, ok := s.AI.Turn(id)
	if !ok {
		writeError(w, http.StatusNotFound, "ai_history", "这条记录已过期")
		return
	}
	writeJSON(w, http.StatusOK, detail)
}

func (s *Server) aiSave(w http.ResponseWriter, r *http.Request) {
	var cfg aimode.Config
	if !readJSON(w, r, &cfg) {
		return
	}
	ids := map[string]bool{}
	current := 0
	for _, pref := range cfg.Devices {
		d, err := s.Store.Device(r.Context(), pref.ID)
		if ids[pref.ID] || err != nil {
			writeError(w, 400, "invalid_device", "请从音箱列表选择设备，每台只能选一次")
			return
		}
		if d.InAccount && d.Mode != store.ModeOff {
			current++
		}
		ids[pref.ID] = true
	}
	if cfg.Enabled && current == 0 {
		writeError(w, 400, "invalid_device", "请选择至少一台设为观察或接管的音箱")
		return
	}
	if err := s.AI.Save(cfg); err != nil {
		writeError(w, 400, "ai_config", err.Error())
		return
	}
	writeJSON(w, http.StatusOK, s.AI.View())
}

func (s *Server) aiModels(w http.ResponseWriter, r *http.Request) {
	var provider aimode.Provider
	if !readJSON(w, r, &provider) {
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 12*time.Second)
	defer cancel()
	ids, err := aimode.Models(ctx, s.AI.Chat(provider))
	if err != nil {
		writeError(w, 502, "models", err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"models": ids})
}

func (s *Server) aiTest(w http.ResponseWriter, r *http.Request) {
	var body struct {
		Chat     aimode.Provider `json:"chat"`
		Identity string          `json:"identity"`
		Prompt   string          `json:"prompt"`
		Text     string          `json:"text"`
	}
	if !readJSON(w, r, &body) {
		return
	}
	if strings.TrimSpace(body.Text) == "" || utf8.RuneCountInString(body.Text) > 400 || len(body.Prompt) > 6000 || utf8.RuneCountInString(body.Identity) > 200 {
		writeError(w, 400, "text", "请输入 1 至 400 个字的测试问题")
		return
	}
	start := time.Now()
	ctx, cancel := context.WithTimeout(r.Context(), 25*time.Second)
	defer cancel()
	text, err := aimode.Reply(ctx, s.AI.Chat(body.Chat), aimode.Instructions(body.Identity, body.Prompt), []aimode.Message{{Role: "user", Content: body.Text}})
	if err != nil {
		writeError(w, 502, "reply", err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"text": text, "ms": time.Since(start).Milliseconds()})
}

func (s *Server) aiMusicPreview(w http.ResponseWriter, r *http.Request) {
	var body struct {
		Chat   aimode.Provider `json:"chat"`
		Text   string          `json:"text"`
		Device string          `json:"device"`
	}
	if !readJSON(w, r, &body) {
		return
	}
	if strings.TrimSpace(body.Text) == "" || utf8.RuneCountInString(body.Text) > 400 {
		writeError(w, 400, "text", "请输入 1 至 400 个字的找歌线索")
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 25*time.Second)
	defer cancel()
	result, err := s.AI.PreviewMusic(ctx, body.Chat, body.Device, body.Text)
	if err != nil {
		writeError(w, 502, "music_preview", err.Error())
		return
	}
	writeJSON(w, 200, result)
}

func (s *Server) aiPreview(w http.ResponseWriter, r *http.Request) {
	var body struct {
		Voice  aimode.Voice `json:"voice"`
		Text   string       `json:"text"`
		Device string       `json:"device"`
	}
	if !readJSON(w, r, &body) {
		return
	}
	if strings.TrimSpace(body.Text) == "" || utf8.RuneCountInString(body.Text) > 180 {
		writeError(w, 400, "text", "请输入 1 至 180 个字的试听文本")
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 22*time.Second)
	defer cancel()
	if body.Device != "" {
		if err := s.AI.Preview(ctx, body.Device, body.Voice, body.Text); err != nil {
			writeError(w, 502, "preview", err.Error())
			return
		}
		w.WriteHeader(http.StatusNoContent)
		return
	}
	a, err := aimode.Synthesize(ctx, s.AI.Voice(body.Voice), body.Text)
	if err != nil {
		writeError(w, 502, "preview", err.Error())
		return
	}
	kind := "audio/mpeg"
	if a.Format == "wav" {
		kind = "audio/wav"
	}
	w.Header().Set("Content-Type", kind)
	w.Header().Set("Cache-Control", "no-store")
	w.Write(a.Data)
}

func (s *Server) aiStop(w http.ResponseWriter, r *http.Request) {
	session, err := strconv.ParseInt(r.URL.Query().Get("session"), 10, 64)
	if err != nil || session <= 0 {
		writeError(w, http.StatusBadRequest, "ai_session", "请指定要结束的 AI 会话")
		return
	}
	if !s.AI.End(r.PathValue("id"), session) {
		writeError(w, http.StatusConflict, "ai_session", "这次会话已经结束或换成了新的会话")
		return
	}
	w.WriteHeader(http.StatusNoContent)
}
