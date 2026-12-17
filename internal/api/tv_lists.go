package api

import (
	"fmt"
	"net/http"

	"trackferry/internal/acquire"
)

// tvListRoutes 是电视端收藏在线歌、加歌单、转存用到的接口，
// 与网页同一份逻辑；电视只拿到歌和任务的状态，不带下载目录、文件路径这些。
func (s *Server) tvListRoutes(mux *http.ServeMux) {
	auth := func(method, path string, h http.HandlerFunc) { mux.Handle(method+" "+tvAPI+path, s.tvAuth(h)) }
	// 在线歌的收藏，和网页的红心同一份
	auth("GET", "/online/favorite", s.onlineFavorite)
	auth("PUT", "/online/favorite", s.onlineFavoriteSet)
	// 加入一张或几张歌单：曲库的歌、在线歌都行；在线歌加进飞牛等曲库服务器的歌单时先转存再加
	auth("POST", "/lists/playlist-writes", s.writePlaylists)
	// 转存：看能不能转存、各首到哪一步了，以及把一首加进队列
	auth("GET", "/acquire", s.tvAcquire)
	auth("POST", "/acquire/tasks", s.tvAcquireEnqueue)
}

// tvAcquireTask 是电视看得到的一首下载任务：不带保存路径。
type tvAcquireTask struct {
	ID        string `json:"id"`
	Key       string `json:"key,omitempty"`
	Title     string `json:"title"`
	Artist    string `json:"artist"`
	Status    string `json:"status"`
	Message   string `json:"message,omitempty"`
	TrackID   int64  `json:"track_id,omitempty"`
	UpdatedMS int64  `json:"updated_ms"`
}

// tvAcquireView 是电视看得到的转存概况。
type tvAcquireView struct {
	On           bool            `json:"on"`            // 服务开着
	Ready        bool            `json:"ready"`         // 存放位置和 Subsonic 服务器都就绪，能下
	AutoPlaylist bool            `json:"auto_playlist"` // 在线歌可以加进曲库服务器的歌单（先转存再加）
	Error        string          `json:"error,omitempty"`
	Via          string          `json:"via,omitempty"` // 经哪台下：「名字」，几台时「名字」等 N 台
	Tasks        []tvAcquireTask `json:"tasks"`
}

// 电视最多看最近这么多首任务，够找到刚加的那几首。
const tvAcquireTasks = 200

func tvAcquireOf(o acquire.Overview, on bool) tvAcquireView {
	v := tvAcquireView{On: on, Ready: o.Status.Ready, AutoPlaylist: o.Settings.AutoPlaylist, Error: o.Status.Error, Tasks: []tvAcquireTask{}}
	switch from := o.Status.From; len(from) {
	case 0:
	case 1:
		v.Via = "「" + from[0].Name + "」"
	default:
		v.Via = fmt.Sprintf("「%s」等 %d 台", from[0].Name, len(from))
	}
	for i, t := range o.Tasks {
		if i >= tvAcquireTasks {
			break
		}
		v.Tasks = append(v.Tasks, tvAcquireTask{ID: t.ID, Key: t.Key, Title: t.Title, Artist: t.Artist, Status: t.Status,
			Message: t.Message, TrackID: t.TrackID, UpdatedMS: t.UpdatedMS})
	}
	return v
}

func (s *Server) tvAcquire(w http.ResponseWriter, r *http.Request) {
	if s.Acquire == nil {
		writeJSON(w, http.StatusOK, tvAcquireView{Error: "转存服务未启用", Tasks: []tvAcquireTask{}})
		return
	}
	writeJSON(w, http.StatusOK, tvAcquireOf(s.Acquire.Overview(r.Context()), true))
}

// tvAcquireEnqueue 把电视上选的歌加进转存队列：{"songs":[{"key":…,"title":…,"artist":…,"album":…}]}，一次最多 50 首。
func (s *Server) tvAcquireEnqueue(w http.ResponseWriter, r *http.Request) {
	if s.Acquire == nil {
		writeError(w, http.StatusNotFound, "no_acquire", "转存服务未启用")
		return
	}
	var req struct {
		Songs []acquire.SongReq `json:"songs"`
	}
	if !readJSON(w, r, &req) {
		return
	}
	if len(req.Songs) == 0 || len(req.Songs) > 50 {
		writeError(w, http.StatusBadRequest, "bad_songs", "单次可提交 1 到 50 首歌曲转存")
		return
	}
	tasks, err := s.Acquire.Enqueue(r.Context(), req.Songs, nil, nil)
	if err != nil {
		writeError(w, http.StatusConflict, "acquire_unavailable", err.Error())
		return
	}
	added := tvAcquireOf(acquire.Overview{Tasks: tasks}, true).Tasks
	writeJSON(w, http.StatusAccepted, map[string]any{"tasks": added, "overview": tvAcquireOf(s.Acquire.Overview(r.Context()), true)})
}
