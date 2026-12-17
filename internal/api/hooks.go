package api

import (
	"context"
	"errors"
	"net/http"
	"time"

	"trackferry/internal/hooks"
)

type hookView struct {
	ID               string            `json:"id"`
	URL              string            `json:"url,omitempty"`
	Secret           string            `json:"secret,omitempty"`
	Events           []string          `json:"events"`
	On               bool              `json:"on"`
	Provider         hooks.Provider    `json:"provider"`
	Name             string            `json:"name,omitempty"`
	Target           string            `json:"target"`
	Keyword          string            `json:"keyword,omitempty"`
	HasSigningSecret bool              `json:"has_signing_secret"`
	ChatID           string            `json:"chat_id,omitempty"`
	ThreadID         int               `json:"thread_id,omitempty"`
	Templates        map[string]string `json:"templates,omitempty"`
}

func publicHook(h hooks.Hook) hookView {
	view := hookView{
		ID: h.ID, Events: h.Events, On: h.On, Provider: h.Kind(), Name: h.Name,
		Target: h.Target(), Keyword: h.Keyword, HasSigningSecret: h.SigningSecret != "",
		ChatID: h.ChatID, ThreadID: h.ThreadID, Templates: h.Templates,
	}
	if view.Provider == hooks.Generic {
		view.URL, view.Secret = h.URL, h.Secret
	}
	if view.Events == nil {
		view.Events = []string{}
	}
	return view
}

// hooksView lists the addresses events go to, the events there are and how the last 20
// sendings went.
func (s *Server) hooksView(w http.ResponseWriter, _ *http.Request) {
	hs, rs := s.Hooks.Hooks(), s.Hooks.Results()
	configured := make([]hookView, 0, len(hs))
	for _, h := range hs {
		configured = append(configured, publicHook(h))
	}
	if rs == nil {
		rs = []hooks.Result{}
	}
	fields := make(map[string][]string, len(hooks.Kinds))
	jsonFields := make(map[string][]string, len(hooks.Kinds))
	for _, event := range hooks.Kinds {
		fields[event] = hooks.TemplateFields(event)
		jsonFields[event] = hooks.JSONTemplateFields(event)
	}
	writeJSON(w, http.StatusOK, map[string]any{"hooks": configured, "events": hooks.Kinds, "results": rs, "last": s.Hooks.LastResults(),
		"header": hooks.Header, "fields": fields, "json_fields": jsonFields, "json_template_bytes": hooks.MaxJSONTemplateBytes})
}

func hookError(w http.ResponseWriter, err error) {
	if errors.Is(err, hooks.ErrNoHook) {
		writeError(w, http.StatusNotFound, "no_hook", err.Error())
		return
	}
	writeError(w, http.StatusBadRequest, "bad_hook", err.Error())
}

// hookPut adds an address (POST) or changes one (PUT); a new one gets a secret of its own.
func (s *Server) hookPut(w http.ResponseWriter, r *http.Request) {
	var req struct {
		URL                string            `json:"url"`
		Events             []string          `json:"events"`
		On                 bool              `json:"on"`
		Provider           hooks.Provider    `json:"provider"`
		Name               string            `json:"name"`
		Keyword            string            `json:"keyword"`
		SigningSecret      string            `json:"signing_secret"`
		ClearSigningSecret bool              `json:"clear_signing_secret"`
		BotToken           string            `json:"bot_token"`
		ChatID             string            `json:"chat_id"`
		ThreadID           int               `json:"thread_id"`
		Templates          map[string]string `json:"templates"`
	}
	if !readJSONLimit(w, r, &req, 256<<10) {
		return
	}
	if req.Provider == hooks.Telegram && req.BotToken != "" {
		var err error
		req.URL, err = hooks.TelegramURL(req.BotToken)
		if err != nil {
			hookError(w, err)
			return
		}
	}
	h, err := s.Hooks.Save(hooks.Hook{
		ID: r.PathValue("id"), URL: req.URL, Events: req.Events, On: req.On,
		Provider: req.Provider, Name: req.Name, Keyword: req.Keyword, SigningSecret: req.SigningSecret,
		ChatID: req.ChatID, ThreadID: req.ThreadID, Templates: req.Templates,
	}, req.ClearSigningSecret)
	if err != nil {
		hookError(w, err)
		return
	}
	writeJSON(w, http.StatusOK, publicHook(h))
}

func (s *Server) hookPreview(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Event    string `json:"event"`
		Keyword  string `json:"keyword"`
		Template string `json:"template"`
		JSON     bool   `json:"json"`
	}
	if !readJSONLimit(w, r, &req, 32<<10) {
		return
	}
	var text string
	var err error
	if req.JSON {
		text, err = hooks.PreviewJSON(req.Event, req.Template)
	} else {
		text, err = hooks.Preview(req.Event, req.Keyword, req.Template)
	}
	if err != nil {
		hookError(w, err)
		return
	}
	writeJSON(w, http.StatusOK, map[string]string{"text": text})
}

func (s *Server) hookDelete(w http.ResponseWriter, r *http.Request) {
	if err := s.Hooks.Delete(r.PathValue("id")); err != nil {
		hookError(w, err)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

// hookSecret gives an address a new secret; the old one stops being used at once.
func (s *Server) hookSecret(w http.ResponseWriter, r *http.Request) {
	h, err := s.Hooks.NewSecret(r.PathValue("id"))
	if err != nil {
		hookError(w, err)
		return
	}
	writeJSON(w, http.StatusOK, publicHook(h))
}

// hookTry sends a test event to an address now.
func (s *Server) hookTry(w http.ResponseWriter, r *http.Request) {
	ctx, cancel := context.WithTimeout(r.Context(), 15*time.Second)
	defer cancel()
	res, err := s.Hooks.TryEvent(ctx, r.PathValue("id"), r.URL.Query().Get("event"))
	if err != nil {
		hookError(w, err)
		return
	}
	writeJSON(w, http.StatusOK, res)
}
