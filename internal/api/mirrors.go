package api

import (
	"context"
	"encoding/csv"
	"encoding/json"
	"errors"
	"net/http"
	"slices"
	"time"

	"trackferry/internal/lists"
	"trackferry/internal/online"
	"trackferry/internal/store"
)

// listDetail is one list as it stands: the favourites ("favorites"), a playlist, a 网易云
// playlist copied here or a chart, each song with what it can do now, and the sum of that.
func (s *Server) listDetail(w http.ResponseWriter, r *http.Request) {
	s.writeListDetail(w, r, false)
}

func (s *Server) writeListDetail(w http.ResponseWriter, r *http.Request, includeProgress bool) {
	if !s.hasLists(w) {
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 20*time.Second)
	defer cancel()
	l, es, ok := s.listOf(ctx, w, r.PathValue("id"))
	if !ok {
		return
	}
	dl := s.decorateList(ctx, principalOrFamily(r.Context()), l)
	detail := map[string]any{
		"list":            dl,
		"entries":         es,
		"tracks":          tracksOf(es),
		"summary":         lists.Count(es),
		"random_excluded": s.Lists.RandomExcluded(ctx, l.ID),
		"can_manage":      dl.CanManage,
		"managers":        dl.Managers,
	}
	if includeProgress {
		detail["total"] = len(es)
		detail["listening"] = s.Lists.PlaylistListening(ctx, l.ID)
		detail["resume"] = s.Lists.ResumePlaylist(ctx, l.ID, es)
	}
	writeJSON(w, http.StatusOK, detail)
}

func (s *Server) listOf(ctx context.Context, w http.ResponseWriter, id string) (lists.List, []lists.Entry, bool) {
	if id == "favorites" {
		es, err := s.Lists.Favorites(ctx)
		if err != nil {
			listError(w, err)
			return lists.List{}, nil, false
		}
		slices.Reverse(es)
		return lists.List{ID: id, Name: "我的收藏", Tracks: len(es), Local: s.Lists.Home() == lists.HomeLocal}, es, true
	}
	l, es, err := s.Lists.Playlist(ctx, id)
	if err != nil {
		listError(w, err)
		return lists.List{}, nil, false
	}
	return l, es, true
}

// listLacking exports the songs of a list the library does not have: those that play online
// and those that do not play at all.
func (s *Server) listLacking(w http.ResponseWriter, r *http.Request) {
	if !s.hasLists(w) {
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 20*time.Second)
	defer cancel()
	l, es, ok := s.listOf(ctx, w, r.PathValue("id"))
	if !ok {
		return
	}
	h := w.Header()
	h.Set("Content-Type", "text/csv; charset=utf-8")
	h.Set("Content-Disposition", `attachment; filename="trackferry-list-missing.csv"`)
	h.Set("Cache-Control", "no-store")
	w.Write([]byte{0xEF, 0xBB, 0xBF})
	c := csv.NewWriter(w)
	c.Write([]string{"歌名", "歌手", "专辑", "现在", "列表"})
	for _, e := range es {
		if e.State == lists.StateLibrary {
			continue
		}
		now := "暂时放不了"
		if e.State == lists.StateOnline {
			now = "在线可放"
			if e.ByName {
				now = "在线按歌名找"
			}
		}
		c.Write([]string{cell(e.Title), cell(e.Artist), cell(e.Album), now, cell(l.Name)})
	}
	c.Flush()
}

// listImport makes a playlist kept here of up to 2000 songs, known by title and artist.
func (s *Server) listImport(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Name  string       `json:"name"`
		Items []lists.Song `json:"items"`
	}
	dec := json.NewDecoder(http.MaxBytesReader(w, r.Body, 2<<20))
	dec.DisallowUnknownFields()
	if err := dec.Decode(&req); err != nil {
		logErr("请求格式不对", r.URL.Path, err)
		writeError(w, http.StatusBadRequest, "bad_json", "请求格式不对，刷新页面再试")
		return
	}
	if !s.hasLists(w) {
		return
	}
	if len(req.Items) == 0 {
		writeError(w, http.StatusBadRequest, "bad_list", "没有歌")
		return
	}
	cut := max(0, len(req.Items)-store.MaxListItems)
	ctx, cancel := context.WithTimeout(r.Context(), time.Minute)
	defer cancel()
	l, added, err := s.Lists.Import(ctx, req.Name, req.Items)
	if err != nil {
		if errors.Is(err, lists.ErrBadName) {
			writeError(w, http.StatusBadRequest, "bad_name", err.Error())
			return
		}
		listError(w, err)
		return
	}
	if p := principalOrFamily(r.Context()); p.IsMember() && s.Store != nil {
		_ = s.Store.SetListManagers(ctx, l.ID, []int64{p.UserID})
	}
	_, es, err := s.Lists.Playlist(ctx, l.ID)
	if err != nil {
		listError(w, err)
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"list": l, "added": added, "cut": cut, "summary": lists.Count(es)})
}

// neteaseLists are the 网易云 playlists copied here, and whether an account is linked.
func (s *Server) neteaseLists(w http.ResponseWriter, r *http.Request) {
	if !s.hasLists(w) {
		return
	}
	ms, err := s.Lists.Mirrors(r.Context())
	if err != nil {
		listError(w, err)
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"lists": ms, "linked": s.Netease != nil && s.Netease.Linked()})
}

// neteaseMine are the linked account's playlists, each with the ID of its copy here if any.
func (s *Server) neteaseMine(w http.ResponseWriter, r *http.Request) {
	if !s.hasLists(w) {
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 15*time.Second)
	defer cancel()
	mine, followed, err := s.Lists.NeteaseMine(ctx)
	if err != nil {
		neteaseError(w, err)
		return
	}
	type row struct {
		online.NeteaseList
		Followed string `json:"followed,omitempty"`
	}
	out := make([]row, 0, len(mine))
	for _, p := range mine {
		out = append(out, row{p, followed[p.ID]})
	}
	writeJSON(w, http.StatusOK, map[string]any{"lists": out})
}

func neteaseError(w http.ResponseWriter, err error) {
	switch {
	case errors.Is(err, online.ErrBadLink):
		writeError(w, http.StatusBadRequest, "bad_link", err.Error())
	case errors.Is(err, online.ErrNotSigned):
		writeError(w, http.StatusConflict, "not_signed", err.Error())
	case errors.Is(err, online.ErrNoPlaylist):
		writeError(w, http.StatusNotFound, "no_list", err.Error())
	case errors.Is(err, online.ErrLimited):
		writeError(w, http.StatusTooManyRequests, "limited", "网易云让慢一点，过几分钟再试")
	case errors.Is(err, lists.ErrNoNetease):
		writeError(w, http.StatusNotFound, "no_netease", err.Error())
	default:
		listError(w, err)
	}
}

// neteaseFollow copies a 网易云 playlist here: by its link or ID, or the account's 我喜欢的音乐.
func (s *Server) neteaseFollow(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Link  string `json:"link"`
		Liked bool   `json:"liked"`
	}
	if !readJSON(w, r, &req) || !s.hasLists(w) {
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), time.Minute)
	defer cancel()
	var l lists.List
	var err error
	if req.Liked {
		l, err = s.Lists.FollowLiked(ctx)
	} else {
		l, err = s.Lists.Follow(ctx, req.Link)
	}
	if err != nil {
		neteaseError(w, err)
		return
	}
	s.Log.Info("列表　同步了网易云歌单", "歌单", l.Name, "歌", l.Tracks)
	writeJSON(w, http.StatusOK, l)
}

// listSync reads a copied 网易云 playlist again.
func (s *Server) listSync(w http.ResponseWriter, r *http.Request) {
	if !s.hasLists(w) {
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), time.Minute)
	defer cancel()
	l, err := s.Lists.Sync(ctx, r.PathValue("id"))
	if err != nil {
		neteaseError(w, err)
		return
	}
	writeJSON(w, http.StatusOK, l)
}

// charts are the charts there are, platform by platform.
func (s *Server) charts(w http.ResponseWriter, _ *http.Request) {
	type platform struct {
		Key    string         `json:"key"`
		Name   string         `json:"name"`
		Charts []online.Chart `json:"charts"`
		Plays  bool           `json:"plays"` // its songs play from it; QQ's are looked for elsewhere
	}
	out := []platform{}
	for _, p := range online.ChartPlatforms {
		x := platform{Key: p, Name: online.PlatformName(p), Plays: p != "qq"}
		for _, c := range online.Charts() {
			if c.Platform == p {
				x.Charts = append(x.Charts, c)
			}
		}
		out = append(out, x)
	}
	writeJSON(w, http.StatusOK, map[string]any{"platforms": out})
}

// chartsOf reads a platform's charts and says how many of each the library has.
func (s *Server) chartsOf(w http.ResponseWriter, r *http.Request) {
	if !s.hasLists(w) {
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 20*time.Second)
	defer cancel()
	cs, err := s.Lists.ChartsOf(ctx, r.PathValue("platform"))
	if err != nil {
		listError(w, err)
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"charts": cs})
}

// chartSave copies a chart as it stands into a new playlist kept here.
func (s *Server) chartSave(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Name string `json:"name"`
	}
	if !readJSON(w, r, &req) || !s.hasLists(w) {
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 30*time.Second)
	defer cancel()
	l, added, err := s.Lists.SaveChart(ctx, r.PathValue("platform"), r.PathValue("key"), req.Name)
	if err != nil {
		if errors.Is(err, lists.ErrBadName) {
			writeError(w, http.StatusBadRequest, "bad_name", err.Error())
			return
		}
		listError(w, err)
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"list": l, "added": added})
}
