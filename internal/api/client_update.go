package api

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"io"
	"net/http"
	"path/filepath"
	"time"

	"trackferry/internal/update"
)

type clientUpdateView struct {
	Server any              `json:"server"`
	App    update.AppStatus `json:"app"`
}

type clientServerVersion struct {
	Current string `json:"current"`
	Latest  string `json:"latest,omitempty"`
	Newer   bool   `json:"newer"`
}

func updateTarget(r *http.Request) update.AppTarget {
	return nativeAppTarget(r.URL.Query().Get("platform"), r.URL.Query().Get("arch"))
}

func nativeAppTarget(platform, arch string) update.AppTarget {
	if platform != "android" && platform != "windows" {
		return update.AppTarget{}
	}
	return update.AppTarget{Platform: platform, Arch: arch}
}

func (s *Server) clientUpdateView(r *http.Request) (clientUpdateView, error) {
	if s.Update == nil {
		return clientUpdateView{}, errors.New("这个服务端未启用客户端更新")
	}
	app, err := s.Update.ClientApp(updateTarget(r))
	if err != nil {
		return clientUpdateView{}, err
	}
	server := s.Update.Status()
	principal, _ := principalFromContext(r.Context())
	var serverView any = clientServerVersion{server.Current, server.Latest, server.Newer}
	if principal.IsAdmin() && !principal.IsLocalPlayer() {
		server.Proxy, server.URL = "", ""
		serverView = server
	}
	return clientUpdateView{Server: serverView, App: app}, nil
}

func (s *Server) clientUpdateStatus(w http.ResponseWriter, r *http.Request) {
	state, err := s.clientUpdateView(r)
	if err != nil {
		writeClientUpdateError(w, err)
		return
	}
	w.Header().Set("Cache-Control", "no-store")
	writeJSON(w, http.StatusOK, state)
}

func (s *Server) clientUpdatePrepare(w http.ResponseWriter, r *http.Request) {
	if s.Update == nil {
		writeError(w, http.StatusNotFound, "no_update", "这个服务端未启用客户端更新")
		return
	}
	target := updateTarget(r)
	if target.Platform == "" {
		var payload struct {
			Platform string `json:"platform"`
			Arch     string `json:"arch"`
		}
		if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 4096)).Decode(&payload); err != nil {
			writeError(w, http.StatusBadRequest, "bad_request", "请指定客户端平台和处理器")
			return
		}
		target = nativeAppTarget(payload.Platform, payload.Arch)
	}
	state, err := s.Update.PrepareClientApp(r.Context(), target)
	if err != nil {
		writeClientUpdateError(w, err)
		return
	}
	writeJSON(w, http.StatusAccepted, state)
}

func (s *Server) clientUpdateFile(w http.ResponseWriter, r *http.Request) {
	if s.Update == nil {
		writeError(w, http.StatusNotFound, "no_update", "这个服务端未启用客户端更新")
		return
	}
	file, state, err := s.Update.OpenClientApp(r.Context(), updateTarget(r))
	if err != nil {
		writeClientUpdateError(w, err)
		return
	}
	defer file.Close()
	serveClientUpdateFile(w, r, filepath.Base(file.Name()), file, state)
}

func serveClientUpdateFile(w http.ResponseWriter, r *http.Request, name string, file io.ReadSeeker, state update.AppStatus) {
	w.Header().Set("Content-Disposition", `attachment; filename="`+name+`"`)
	w.Header().Set("ETag", `"`+state.SHA256+`"`)
	w.Header().Set("Cache-Control", "private, no-cache")
	w.Header().Set("X-TrackFerry-SHA256", state.SHA256)
	w.Header().Set("X-TrackFerry-Version", state.Version)
	http.ServeContent(w, r, name, time.Time{}, file)
}

func (s *Server) canUpdateServer(w http.ResponseWriter, r *http.Request) bool {
	principal, _ := principalFromContext(r.Context())
	if !principal.IsAdmin() {
		writeError(w, http.StatusForbidden, "forbidden", "请管理员更新服务端")
		return false
	}
	if s.Update == nil {
		writeError(w, http.StatusNotFound, "no_update", "这个服务端未启用在线更新")
		return false
	}
	return true
}

func (s *Server) clientUpdateServerCheck(w http.ResponseWriter, r *http.Request) {
	if s.canUpdateServer(w, r) {
		state := s.Update.CheckNow(r.Context())
		state.Proxy, state.URL = "", ""
		writeJSON(w, http.StatusOK, state)
	}
}

func (s *Server) clientUpdateServerInstall(w http.ResponseWriter, r *http.Request) {
	if !s.canUpdateServer(w, r) {
		return
	}
	if err := s.Update.Install(context.WithoutCancel(r.Context())); err != nil {
		writeError(w, http.StatusConflict, "no_update", err.Error())
		return
	}
	state := s.Update.Status()
	state.Proxy, state.URL = "", ""
	writeJSON(w, http.StatusAccepted, state)
}

func (s *Server) clientUpdateEvents(r *http.Request) func() []byte {
	if s.Update == nil || updateTarget(r).Platform == "" {
		return nil
	}
	var previous []byte
	return func() []byte {
		state, err := s.clientUpdateView(r)
		if err != nil {
			return nil
		}
		data, err := json.Marshal(state)
		if err != nil || bytes.Equal(previous, data) {
			return nil
		}
		previous = data
		return append(append([]byte("event: update\ndata: "), data...), '\n', '\n')
	}
}

func writeClientUpdateError(w http.ResponseWriter, err error) {
	if errors.Is(err, update.ErrAppTarget) {
		writeError(w, http.StatusBadRequest, "bad_platform", err.Error())
		return
	}
	writeError(w, http.StatusConflict, "not_ready", err.Error())
}
