package api

import (
	"errors"
	"net/http"
	"strconv"
	"strings"

	"trackferry/internal/listrules"
	"trackferry/internal/online"
	"trackferry/internal/takeover"
)

// queued is a song that comes on a speaker, as a page shows it.
type queued struct {
	takeover.Pick
	Title      string `json:"title"`
	Artist     string `json:"artist"`
	Cover      string `json:"cover,omitempty"`
	DurationMS int64  `json:"duration_ms,omitempty"`
	// 在线歌的来源：页面据此画平台图标和 Subsonic 服务器角标
	Source string `json:"source,omitempty"`
	Origin string `json:"origin,omitempty"`
	Online string `json:"online,omitempty"`
	// 预载情况：已备好、在准备、放不了，以及实际用的那一份
	Prep *online.Prep `json:"prep,omitempty"`
}

func (s *Server) named(q queued) queued {
	if s.Library == nil || q.ID <= 0 {
		return q
	}
	if t, ok := s.Library.Track(q.ID); ok {
		q.Title, q.Artist, q.Cover, q.DurationMS = t.Title, t.Artist, t.Cover, t.DurationMS
	} else {
		q.Title = "曲库里没有这首歌了"
	}
	return q
}

func (s *Server) queueSong(slot takeover.ListedSlot) queued {
	item := slot.Online
	q := queued{Pick: takeover.Pick{Slot: slot.Slot}, Title: item.Title, Artist: item.Artist}
	if slot.ID >= 0 {
		return s.named(q)
	}
	if _, _, named := online.ByName(item.Online); item.Online != "" && !named {
		q.Source, _, _ = strings.Cut(item.Online, ":")
		q.Online = item.Online
	}
	if item.Online != "" && s.Router != nil && s.Router.Online != nil {
		if p := s.Router.Online.Prepared(item.Online, item.Title, item.Artist); p.State != "" || p.As != nil {
			q.Prep = &p
		}
		if song, ok := s.Router.Online.Song(item.Online); ok {
			q.Cover, q.DurationMS, q.Origin = song.Cover, song.DurationMS, song.Origin
			if q.Title == "" {
				q.Title = song.Title
			}
			if q.Artist == "" {
				q.Artist = song.Artist
			}
		}
	}
	if q.Title == "" {
		q.Title = "在线曲目"
	}
	return q
}

// queue lists what comes on a speaker.
func (s *Server) queue(w http.ResponseWriter, r *http.Request) {
	out := struct {
		On     bool     `json:"on"` // a song of ours is
		List   string   `json:"list"`
		Total  int      `json:"total"`
		Aside  bool     `json:"aside"`
		Mode   string   `json:"mode"`
		Wishes []queued `json:"wishes"`
		Songs  []queued `json:"songs"`
		Left   int      `json:"left"` // songs after these
	}{Wishes: []queued{}, Songs: []queued{}}
	dev := r.PathValue("id")
	l, on := s.Dispatcher.Listing(r.Context(), dev)
	out.On, out.List, out.Total, out.Aside, out.Mode = on, l.List, l.Total, l.Aside, s.Dispatcher.PlayMode(r.Context(), dev)
	from, _ := strconv.Atoi(r.URL.Query().Get("from"))
	from = min(max(0, from), len(l.Songs))
	to := min(from+listrules.Page, len(l.Songs))
	for _, x := range l.Songs[from:to] {
		out.Songs = append(out.Songs, s.queueSong(x))
	}
	for _, x := range l.Wishes {
		out.Wishes = append(out.Wishes, s.named(queued{Pick: takeover.Pick{Wish: x.ID, Slot: takeover.Slot{ID: x.Track}}, Title: x.Title, Artist: x.Artist}))
	}
	out.Left = len(l.Songs) - to
	writeJSON(w, http.StatusOK, out)
}

// queueChange plays one of the songs that come, or takes it off the list.
func (s *Server) queueChange(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Action string `json:"action"` // play | remove
		Now    bool   `json:"now"`    // remove: the song that is on
		takeover.Pick
	}
	if !readJSON(w, r, &req) {
		return
	}
	var err error
	if !s.requireHomeControl(w, r) {
		return
	}
	dev := r.PathValue("id")
	switch {
	case req.Action == "play":
		d, ok := s.target(w, r)
		if !ok {
			return
		}
		err = s.Dispatcher.Jump(r.Context(), d.DeviceID, req.Pick)
	case req.Action == "remove" && req.Now:
		d, ok := s.target(w, r)
		if !ok {
			return
		}
		err = s.Dispatcher.RemoveCurrent(r.Context(), d.DeviceID)
	case req.Action == "remove":
		err = s.Dispatcher.Remove(dev, req.Pick)
	default:
		writeError(w, http.StatusBadRequest, "bad_action", "action 只能是 play 或 remove")
		return
	}
	switch {
	case errors.Is(err, takeover.ErrNoQueue), errors.Is(err, takeover.ErrMoved), errors.Is(err, takeover.ErrNoSong):
		writeError(w, http.StatusConflict, "moved", err.Error())
	case err != nil:
		logErr("队列操作没做成", r.URL.Path, err)
		writeError(w, http.StatusBadGateway, "not_done", "音箱没有回应，稍后再试")
	default:
		w.WriteHeader(http.StatusNoContent)
	}
}

// onlinePrepared 说一批在线歌各自备好了没有、实际用哪一份：播放列表开着时隔几秒问一次。
func (s *Server) onlinePrepared(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Songs []struct {
			Key    string `json:"key"`
			Title  string `json:"title"`
			Artist string `json:"artist"`
		} `json:"songs"`
	}
	if !readJSON(w, r, &req) {
		return
	}
	out := map[string]online.Prep{}
	if s.Router == nil || s.Router.Online == nil {
		writeJSON(w, http.StatusOK, out)
		return
	}
	for _, x := range req.Songs[:min(len(req.Songs), 40)] {
		if x.Key == "" || len(x.Key) > 200 {
			continue
		}
		if p := s.Router.Online.Prepared(x.Key, x.Title, x.Artist); p.State != "" || p.As != nil {
			out[x.Key] = p
		}
	}
	writeJSON(w, http.StatusOK, out)
}
