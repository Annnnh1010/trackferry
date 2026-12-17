package api

import (
	"crypto/sha256"
	"net/http"
	"strings"
	"unicode/utf8"

	"trackferry/internal/store"
)

// deviceName is a first name for a browser that signs in, from what it says it is. The
// family renames it in settings: 客厅 iPad, 妈妈的手机.
func deviceName(ua string) string {
	switch {
	case strings.Contains(ua, "iPad"):
		return "iPad"
	case strings.Contains(ua, "iPhone"):
		return "iPhone"
	case strings.Contains(ua, "Android") && strings.Contains(ua, "Mobile"):
		return "安卓手机"
	case strings.Contains(ua, "Android"):
		return "安卓平板"
	case strings.Contains(ua, "Macintosh"):
		return "Mac"
	case strings.Contains(ua, "Windows"):
		return "Windows 电脑"
	case strings.Contains(ua, "Linux"), strings.Contains(ua, "CrOS"):
		return "电脑"
	}
	return "浏览器"
}

func (s *Server) clientDeviceOf(r *http.Request) (store.ClientDevice, bool) {
	if s.Store == nil {
		return store.ClientDevice{}, false
	}
	token := extractBearerToken(r)
	if token == "" {
		return store.ClientDevice{}, false
	}
	sum := sha256.Sum256([]byte(token))
	dev, err := s.Store.ClientDeviceByToken(r.Context(), sum[:])
	if err != nil {
		return store.ClientDevice{}, false
	}
	return dev, true
}

// who is what the browser or paired native client asking is called; "" for the script token or TV.
// A session from before names existed is named now.
func (s *Server) who(r *http.Request) string {
	if ck, err := r.Cookie(sessionCookie); err == nil && ck.Value != "" {
		name, err := s.Store.SessionName(r.Context(), ck.Value)
		if err != nil || name != "" {
			return name
		}
		name = s.Store.FreeName(r.Context(), deviceName(r.UserAgent()))
		if s.Store.RenameSession(r.Context(), ck.Value, name) != nil {
			return ""
		}
		return name
	}
	if dev, ok := s.clientDeviceOf(r); ok {
		return dev.Name
	}
	return ""
}

func (s *Server) me(w http.ResponseWriter, r *http.Request) {
	writeJSON(w, http.StatusOK, map[string]string{"name": s.who(r)})
}

// meRename names this browser or paired native client; other devices keep theirs.
func (s *Server) meRename(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Name string `json:"name"`
	}
	if !readJSON(w, r, &req) {
		return
	}
	name := strings.Join(strings.Fields(req.Name), " ")
	if name == "" || utf8.RuneCountInString(name) > 20 {
		writeError(w, http.StatusBadRequest, "bad_name", "名字要 1 到 20 个字")
		return
	}
	if ck, err := r.Cookie(sessionCookie); err == nil && ck.Value != "" {
		if err := s.Store.RenameSession(r.Context(), ck.Value, name); err != nil {
			writeError(w, http.StatusInternalServerError, "internal", err.Error())
			return
		}
		writeJSON(w, http.StatusOK, map[string]string{"name": name})
		return
	}
	if dev, ok := s.clientDeviceOf(r); ok {
		updated, err := s.Store.RenameClientDevice(r.Context(), dev.ID, name)
		if err != nil {
			writeError(w, http.StatusInternalServerError, "internal", err.Error())
			return
		}
		writeJSON(w, http.StatusOK, map[string]string{"name": updated.Name})
		return
	}
	writeError(w, http.StatusBadRequest, "no_session", "只有已登录的浏览器或客户端设备能起名字")
}
