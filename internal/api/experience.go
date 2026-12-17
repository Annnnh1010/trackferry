package api

import (
	"context"
	"crypto/sha256"
	"encoding/json"
	"errors"
	"net/http"
	"sync"
	"time"

	"trackferry/internal/store"
)

type experienceView struct {
	Policy    ExperiencePolicy `json:"policy"`
	Mode      ExperienceMode   `json:"mode"`
	CanChange bool             `json:"can_change_mode"`
}

func (p Principal) experienceView() experienceView {
	return experienceView{p.ExperiencePolicy, p.ExperienceMode, p.CanChangeExperienceMode()}
}

func (s *Server) writeIdentity(w http.ResponseWriter, r *http.Request, principal Principal, body map[string]any) {
	w.Header().Set("Cache-Control", "private, no-store")
	w.Header().Add("Vary", experienceHeader)
	if experienceNegotiated(r) && principal.Kind == PrincipalUser && body["user"] != nil {
		id, err := s.Store.ServerID(r.Context())
		if err != nil || id == "" {
			writeError(w, 500, "internal", "暂时无法确认服务端身份")
			return
		}
		body["server_id"], body["experience"] = id, principal.experienceView()
	}
	writeJSON(w, http.StatusOK, body)
}

func policyInput(w http.ResponseWriter, raw json.RawMessage, fallback string) (string, bool) {
	if raw == nil {
		return fallback, true
	}
	var value string
	if json.Unmarshal(raw, &value) != nil || !store.ValidPolicy(value) {
		writeError(w, 400, "bad_experience_policy", "请选择有效的播放权限")
		return "", false
	}
	return value, true
}

func writeUser(w http.ResponseWriter, r *http.Request, code int, user store.User) {
	if !experienceNegotiated(r) {
		writeJSON(w, code, user)
		return
	}
	writeJSON(w, code, struct {
		store.User
		Policy string `json:"experience_policy"`
	}{user, user.ExperiencePolicy})
}

func (s *Server) experienceUpdate(w http.ResponseWriter, r *http.Request) {
	p, ok := principalFromContext(r.Context())
	_, cookieErr := r.Cookie(sessionCookie)
	native := r.Pattern == "PUT "+clientAPI+"/me/experience"
	if !ok || p.Kind != PrincipalUser || native && (cookieErr == nil || p.DeviceID == "") ||
		!native && (p.SessionToken == "" || r.Header.Get("Authorization") != "") {
		writeError(w, http.StatusForbidden, "forbidden", "这台设备不能切换播放体验")
		return
	}
	var req struct {
		Mode json.RawMessage `json:"mode"`
	}
	if !readJSON(w, r, &req) {
		return
	}
	var mode string
	if json.Unmarshal(req.Mode, &mode) != nil || mode != store.HomeControl && mode != store.LocalPlayer {
		writeError(w, http.StatusBadRequest, "bad_experience_mode", "请选择有效的使用模式")
		return
	}
	var err error
	var policy string
	if p.DeviceID != "" {
		digest := sha256.Sum256([]byte(extractBearerToken(r)))
		policy, err = s.Store.SetClientDeviceExperienceMode(r.Context(), p.UserID, p.DeviceID, digest[:], mode)
	} else {
		policy, err = s.Store.SetSessionExperienceMode(r.Context(), p.UserID, p.SessionToken, mode)
	}
	switch {
	case errors.Is(err, store.ErrLocalOnly):
		writeLocalOnly(w)
	case errors.Is(err, store.ErrNotFound):
		w.Header().Set("WWW-Authenticate", `Bearer realm="trackferry"`)
		writeError(w, http.StatusUnauthorized, "unauthorized", "登录状态已失效，请重新登录")
	case errors.Is(err, store.ErrExperience):
		writeError(w, http.StatusBadRequest, "bad_experience_mode", "播放体验设置无效")
	case err != nil:
		writeError(w, http.StatusInternalServerError, "internal", "暂时无法保存使用模式")
	default:
		p.ExperiencePolicy, p.ExperienceMode = ExperiencePolicy(policy), ExperienceMode(mode)
		if p.IsLocalPlayer() {
			s.experience.invalidate(p.UserID, p.credential())
		}
		w.Header().Set("Cache-Control", "private, no-store")
		writeJSON(w, http.StatusOK, map[string]any{"experience": p.experienceView()})
	}
}

func writeLocalOnly(w http.ResponseWriter) {
	writeError(w, http.StatusForbidden, "local_only", "当前使用纯听模式")
}

func localRoute(pattern string) bool {
	switch pattern {
	case "POST /api/password", "PUT /api/me/password", "GET /api/me", "PUT /api/me",
		"PUT /api/me/experience", "GET /api/me/devices", "DELETE /api/me/devices/{kind}/{devId}",
		"GET /api/devices", "GET /api/about/funding", "GET /api/about/partners/avatar/{name}",
		"GET /api/library", "GET /api/here", "GET /api/here/audio", "GET /api/library/search",
		"GET /api/library/shelf", "GET /api/library/albums", "GET /api/library/artists", "GET /api/library/tracks",
		"GET /api/library/albums/{id}", "GET /api/library/artist", "GET /api/library/favorites",
		"GET /api/library/playlists", "GET /api/library/playlists/{guid}", "POST /api/library/playlists/{guid}/tracks",
		"GET /api/library/online", "GET /api/library/online/albums", "GET /api/library/online/artists",
		"GET /api/library/online/artists/{source}/{id}/albums", "GET /api/library/tracks/{id}/lyrics",
		"PUT /api/library/tracks/{id}/lyrics", "GET /api/library/tracks/{id}/favorite", "PUT /api/library/tracks/{id}/favorite",
		"GET /api/library/online/favorite", "PUT /api/library/online/favorite", "GET /api/lists", "POST /api/lists",
		"GET /api/lists/covers", "GET /api/lists/{id}/cover", "PUT /api/lists/{id}/cover", "DELETE /api/lists/{id}/cover",
		"GET /api/lists/{id}", "PATCH /api/lists/{id}", "DELETE /api/lists/{id}", "POST /api/lists/{id}/items",
		"DELETE /api/lists/{id}/items", "PUT /api/lists/{id}/random-exclusion", "PUT /api/lists/{id}/listening",
		"PUT /api/lists/{id}/progress", "GET /api/lists/netease",
		"GET /api/charts", "GET /api/charts/{platform}", "POST /api/charts/{platform}/{key}/save",
		"GET /api/comments", "GET /api/online/lyrics", "POST /api/online/prepared", "GET /api/cover/find",
		"GET /api/cover/{id}", "GET /api/tech", "GET /api/versions", "GET /api/network":
		return true
	case "GET " + clientAPI + "/me", "PUT " + clientAPI + "/me/experience", "POST " + clientAPI + "/network/ack", "POST " + clientAPI + "/logout",
		"GET " + clientAPI + "/devices", "PATCH " + clientAPI + "/devices/{id}", "DELETE " + clientAPI + "/devices/{id}",
		"POST " + clientAPI + "/pair/approve", "POST " + clientAPI + "/pair/{id}/approve", "POST " + clientAPI + "/pair/qr/create",
		"GET " + clientAPI + "/update", "POST " + clientAPI + "/update/app", "GET " + clientAPI + "/update/app/file",
		"GET " + clientAPI + "/library/sync", "GET " + clientAPI + "/stream/{ref}", "GET " + clientAPI + "/download/{ref}",
		"GET " + clientAPI + "/cover/{id...}", "GET " + clientAPI + "/search", "GET " + clientAPI + "/lyrics",
		"GET " + clientAPI + "/tracks/{id}/lyrics", "PUT " + clientAPI + "/lyrics/offset", "PUT " + clientAPI + "/tracks/{id}/lyrics/offset",
		"GET " + clientAPI + "/favorites", "POST " + clientAPI + "/favorites", "DELETE " + clientAPI + "/favorites",
		"GET " + clientAPI + "/playlists", "GET " + clientAPI + "/playlists/{id}", "PUT " + clientAPI + "/playlists/{id}/progress",
		"GET " + clientAPI + "/charts", "GET " + clientAPI + "/charts/{platform}", "GET " + clientAPI + "/charts/{platform}/{key}",
		"GET " + clientAPI + "/comments", "GET " + clientAPI + "/outputs":
		return true
	}
	return false
}

func remoteRoute(pattern string) bool {
	switch pattern {
	case "GET /api/live", "GET /api/logs/stream", "POST /api/devices/{id}/play", "GET /api/devices/{id}/queue",
		"POST /api/devices/sync", "PATCH /api/devices/{id}", "POST /api/devices/{id}/takeover-test",
		"GET /api/stereo", "POST /api/stereo", "DELETE /api/stereo/{id}", "POST /api/stereo/test",
		"PUT /api/cast/{id}", "POST /api/alarms/calendar/refresh",
		"POST /api/devices/{id}/queue", "GET /api/devices/{id}/handoff", "POST /api/devices/{id}/handoff",
		"POST /api/devices/{id}/handoff/pause", "POST /api/devices/{id}/control", "GET /api/devices/{id}/control",
		"GET /api/cast", "POST /api/cast/scan", "GET /api/observer", "GET /api/commands",
		"GET /api/takeover/runs", "GET /api/playing", "PUT /api/playing", "GET /api/voice-format", "PUT /api/voice-format", "GET /api/listening", "PUT /api/listening",
		"GET /api/alarms", "POST /api/alarms", "PUT /api/alarms/{id}", "DELETE /api/alarms/{id}",
		"POST /api/alarms/preview", "POST /api/alarms/prepare", "POST /api/alarms/{id}/test",
		"POST /api/alarms/{id}/stop", "POST /api/alarms/{id}/snooze",
		"GET /api/home", "POST /api/ha/speakers/{id}/control",
		"GET /api/tv/outputs", "GET /api/tv/outputs/{id}/snapshot", "POST /api/tv/outputs/{id}/commands",
		"GET /api/tv/outputs/{id}/commands/{command}", "DELETE /api/tv/outputs/{id}/commands/{command}",
		"GET /api/tv/devices", "POST /api/tv/devices", "PUT /api/tv/devices/{id}", "DELETE /api/tv/devices/{id}",
		"GET /api/xiaomi", "DELETE /api/xiaomi", "POST /api/xiaomi/qr", "GET /api/xiaomi/qr",
		"DELETE /api/xiaomi/qr", "GET /api/xiaomi/qr.png", "POST /api/xiaomi/password", "GET /api/xiaomi/password",
		"DELETE /api/xiaomi/password", "POST /api/xiaomi/password/captcha", "GET /api/xiaomi/password/captcha.png",
		"POST /api/xiaomi/password/captcha/refresh", "POST /api/xiaomi/password/verify",
		"GET /api/ai-mode", "GET /api/ai-mode/history", "GET /api/ai-mode/history/{id}",
		"PUT /api/ai-mode", "POST /api/ai-mode/models", "POST /api/ai-mode/test",
		"POST /api/ai-mode/preview", "POST /api/ai-mode/music/preview", "DELETE /api/ai-mode/session/{id}",
		"GET " + clientAPI + "/live", "GET " + clientAPI + "/outputs/{id}/snapshot", "POST " + clientAPI + "/outputs/{id}/commands",
		"POST " + clientAPI + "/handoff":
		return true
	}
	return false
}

type experienceRequest struct {
	user       int64
	credential [32]byte
	cancel     context.CancelCauseFunc
}

type experienceRequests struct {
	sync.Mutex
	active map[*experienceRequest]struct{}
}

func (p Principal) credential() [32]byte {
	if p.DeviceID != "" {
		return sha256.Sum256([]byte("client:" + p.DeviceID))
	}
	return sha256.Sum256([]byte(p.SessionToken))
}

func (requests *experienceRequests) invalidate(user int64, credential [32]byte) {
	requests.Lock()
	defer requests.Unlock()
	for entry := range requests.active {
		if entry.user == user && (credential == [32]byte{} || entry.credential == credential) {
			entry.cancel(store.ErrLocalOnly)
		}
	}
}

func (requests *experienceRequests) watch(r *http.Request, principal Principal) (*http.Request, func()) {
	ctx, cancel := context.WithCancelCause(r.Context())
	entry := &experienceRequest{principal.UserID, principal.credential(), cancel}
	requests.Lock()
	if requests.active == nil {
		requests.active = make(map[*experienceRequest]struct{})
	}
	requests.active[entry] = struct{}{}
	requests.Unlock()
	return r.WithContext(ctx), func() {
		requests.Lock()
		delete(requests.active, entry)
		requests.Unlock()
		cancel(nil)
	}
}

func (s *Server) guardExperience(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		principal, ok := principalFromContext(r.Context())
		if !ok {
			writeError(w, 401, "unauthorized", "请先登录")
			return
		}
		if principal.Kind == PrincipalUser && !localRoute(r.Pattern) {
			if !principal.CanUseHomeControl() {
				writeLocalOnly(w)
				return
			}
		}
		if principal.Kind == PrincipalUser && remoteRoute(r.Pattern) {
			var stop func()
			r, stop = s.experience.watch(r, principal)
			defer stop()
			if !s.requireHomeControl(w, r) {
				return
			}
		}
		next.ServeHTTP(w, r)
	})
}

func (s *Server) requireHomeControl(w http.ResponseWriter, r *http.Request) bool {
	principal, ok := principalFromContext(r.Context())
	if !ok {
		return r.Pattern == "POST /api/ha/speakers/{id}/control"
	}
	if principal.Kind == PrincipalSystem || principal.Kind == PrincipalFamily {
		return true
	}
	var user store.User
	var err error
	if principal.DeviceID == "" {
		user, _, err = s.Store.SessionUser(r.Context(), principal.SessionToken, time.Now())
	} else {
		token := extractBearerToken(r)
		if token == "" {
			token = r.URL.Query().Get("token")
		}
		digest := sha256.Sum256([]byte(token))
		_, user, err = s.Store.ClientUserByToken(r.Context(), digest[:])
	}
	if err == nil && user.ID == principal.UserID && userPrincipal(user, principal.DeviceID, principal.SessionToken).CanUseHomeControl() && r.Context().Err() == nil {
		return true
	}
	writeLocalOnly(w)
	return false
}
