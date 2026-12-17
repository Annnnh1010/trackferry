package api

import (
	"context"
	"net/http"
	"strconv"
	"time"

	"trackferry/internal/mediasrv"
)

// MediaServer is a music server that can provide the library besides 飞牛音乐 (mediasrv).
type MediaServer interface {
	Kind() string
	View() mediasrv.View
	Login(ctx context.Context, url, user, password string) mediasrv.Report
	Logout(ctx context.Context) error
}

func (s *Server) mediaServer(w http.ResponseWriter, r *http.Request) MediaServer {
	kind := r.PathValue("kind")
	for _, m := range s.MediaServers {
		if m.Kind() == kind {
			return m
		}
	}
	writeError(w, http.StatusNotFound, "no_server", "没有这种曲库")
	return nil
}

func (s *Server) mediaViews() []mediasrv.View {
	out := make([]mediasrv.View, 0, len(s.MediaServers))
	for _, m := range s.MediaServers {
		out = append(out, m.View())
	}
	return out
}

func (s *Server) mediaList(w http.ResponseWriter, r *http.Request) {
	writeJSON(w, http.StatusOK, map[string]any{"libraries": s.mediaViews(), "sources": s.Library.Sources(r.Context())})
}

// mediaLogin signs in and, when that works, has the server provide the library: as linking
// 飞牛音乐 does. The report says how each step went either way.
func (s *Server) mediaLogin(w http.ResponseWriter, r *http.Request) {
	m := s.mediaServer(w, r)
	if m == nil {
		return
	}
	key := "media:" + clientKey(r)
	if ok, wait := s.fnLimiter.Allow(key, time.Now()); !ok {
		w.Header().Set("Retry-After", strconv.Itoa(int(wait.Seconds())+1))
		writeError(w, http.StatusTooManyRequests, "throttled", "失败次数太多，请 15 分钟后再试")
		return
	}
	var in struct {
		URL      string `json:"url"`
		User     string `json:"user"`
		Password string `json:"password"`
		Key      string `json:"key"` // an API key instead of the password, where the server has them
	}
	if !readJSON(w, r, &in) {
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 25*time.Second)
	defer cancel()
	var rep mediasrv.Report
	if k, ok := m.(interface {
		LoginKey(ctx context.Context, url, user, key string) mediasrv.Report
	}); ok && in.Key != "" {
		rep = k.LoginKey(ctx, in.URL, in.User, in.Key)
	} else {
		rep = m.Login(ctx, in.URL, in.User, in.Password)
	}
	in.Password, in.Key = "", ""
	if !rep.OK {
		for _, st := range rep.Steps {
			if st.Name == mediasrv.StepSignIn && !st.OK {
				s.fnLimiter.Fail(key, time.Now())
			}
		}
		writeJSON(w, http.StatusOK, map[string]any{"report": rep})
		return
	}
	s.fnLimiter.Reset(key)
	s.Log.Info("曲库　已连接", "服务器", m.View().Name)
	if err := s.Library.Linked(r.Context(), m.Kind()); err != nil {
		s.Log.Warn("曲库　来源开关没有存上", "原因", err)
		s.Library.Restart()
	}
	writeJSON(w, http.StatusOK, map[string]any{"report": rep, "libraries": s.mediaViews(), "sources": s.Library.Sources(r.Context())})
}

func (s *Server) mediaLogout(w http.ResponseWriter, r *http.Request) {
	m := s.mediaServer(w, r)
	if m == nil {
		return
	}
	if err := m.Logout(r.Context()); err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	s.Log.Info("曲库　已断开", "服务器", m.View().Name)
	if err := s.Library.SetServer(r.Context(), m.Kind(), false); err != nil {
		s.Log.Warn("曲库　来源开关没有存上", "原因", err)
		s.Library.Restart()
	}
	s.mediaList(w, r)
}
