package api

import (
	"context"
	"encoding/json"
	"errors"
	"net/http"
	"net/url"
	"slices"
	"strconv"
	"strings"
	"sync"
	"time"

	"trackferry/internal/library"
	"trackferry/internal/lists"
	"trackferry/internal/store"
)

// listError answers a failure of the lists.
func listError(w http.ResponseWriter, err error) {
	var nf *lists.NotFound
	switch {
	case errors.Is(err, lists.ErrNoList) || errors.As(err, &nf):
		writeError(w, http.StatusNotFound, "no_list", err.Error())
	case errors.Is(err, lists.ErrGoneSong) || errors.Is(err, library.ErrNotRemote):
		writeError(w, http.StatusNotFound, "no_song", err.Error())
	case errors.Is(err, lists.ErrNoSong):
		writeError(w, http.StatusBadRequest, "no_song", err.Error())
	case errors.Is(err, lists.ErrOnline) || errors.Is(err, lists.ErrNotLinked) || errors.Is(err, lists.ErrReadOnly):
		writeError(w, http.StatusConflict, "lists_home", err.Error())
	case lists.IsReadOnly(err):
		writeError(w, http.StatusConflict, "read_only", err.Error())
	case errors.Is(err, lists.ErrNoCharts):
		writeError(w, http.StatusNotFound, "no_charts", err.Error())
	case errors.Is(err, store.ErrListFull):
		writeError(w, http.StatusConflict, "list_full", err.Error())
	default:
		msg := err.Error()
		var ue *url.Error
		if errors.As(err, &ue) || errors.Is(err, context.DeadlineExceeded) {
			msg = "连不上平台，可能是网络不好，过一会儿再试" // 不把平台地址和底层报错原样给页面
		}
		writeError(w, http.StatusBadGateway, "lists", msg)
	}
}

// hasLists answers when there are no lists in this server.
func (s *Server) hasLists(w http.ResponseWriter) bool {
	if s.Lists == nil {
		writeError(w, http.StatusNotFound, "no_lists", "收藏和歌单用不了")
		return false
	}
	return true
}

func tracksOf(es []lists.Entry) []store.TrackRow {
	out := []store.TrackRow{}
	for _, e := range es {
		if e.Track != nil {
			out = append(out, *e.Track)
		}
	}
	return out
}

// favoritesPage is how many favourites a page reads at a time; a page that reads again what it
// shows asks for up to favoritesMost.
const (
	favoritesPage = 60
	favoritesMost = 2000
)

// favSnapshot is the favourites as the first page read them: the next pages come from the same
// reading, so they neither ask every server again nor skip or repeat a song when one was
// taken off in between.
type favSnapshot struct {
	mu          sync.Mutex
	source      string
	at          time.Time
	es          []lists.Entry
	unavailable []lists.PlaylistSource
}

const favSnapshotFor = 5 * time.Minute

func (s *Server) favoritesOf(ctx context.Context, source string, fresh bool) ([]lists.Entry, []lists.PlaylistSource, error) {
	s.favs.mu.Lock()
	if !fresh && s.favs.es != nil && s.favs.source == source && time.Since(s.favs.at) < favSnapshotFor {
		es, un := s.favs.es, s.favs.unavailable
		s.favs.mu.Unlock()
		return es, un, nil
	}
	s.favs.mu.Unlock()
	es, unavailable, err := s.Lists.FavoritesView(ctx, source)
	if err != nil {
		return nil, nil, err
	}
	slices.Reverse(es) // the newest first
	s.favs.mu.Lock()
	s.favs.source, s.favs.at, s.favs.es, s.favs.unavailable = source, time.Now(), es, unavailable
	s.favs.mu.Unlock()
	return es, unavailable, nil
}

func (s *Server) libraryFavorites(w http.ResponseWriter, r *http.Request) {
	q := r.URL.Query()
	from, _ := strconv.Atoi(q.Get("from"))
	limit, _ := strconv.Atoi(q.Get("limit"))
	if limit <= 0 {
		limit = favoritesPage
	}
	limit = min(limit, favoritesMost)
	if s.Lists == nil {
		ts, n := s.Library.Favorites(from, limit)
		writeJSON(w, http.StatusOK, map[string]any{"tracks": ts, "total": n})
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 8*time.Second)
	defer cancel()
	// The first page reads afresh; the pages after it go on with the same reading.
	es, unavailable, err := s.favoritesOf(ctx, q.Get("source"), from == 0)
	if err != nil {
		listError(w, err)
		return
	}
	n := len(es)
	from = max(0, min(from, n))
	page := es[from:min(n, from+limit)]
	writeJSON(w, http.StatusOK, map[string]any{"tracks": tracksOf(page), "entries": page, "total": n, "sources": s.Lists.PlaylistSources(ctx), "unavailable": unavailable})
}

func (s *Server) libraryPlaylists(w http.ResponseWriter, r *http.Request) {
	if source := r.URL.Query().Get("source"); source != "" {
		if !s.hasLists(w) {
			return
		}
		ctx, cancel := context.WithTimeout(r.Context(), 10*time.Second)
		defer cancel()
		var all []lists.List
		var unavailable []lists.PlaylistSource
		var err error
		if source == "all" {
			all, unavailable, err = s.Lists.PlaylistInventory(ctx)
			if err == nil && (strings.HasPrefix(r.URL.Path, tvAPI+"/") || r.URL.Path == clientAPI+"/playlists") {
				if synced, syncErr := s.Lists.Mirrors(ctx); syncErr == nil {
					all = append(all, synced...)
				}
			}
		} else {
			all, err = s.Lists.BrowsePlaylists(ctx, source)
		}
		if err != nil {
			listError(w, err)
			return
		}
		p := principalOrFamily(r.Context())
		writeJSON(w, http.StatusOK, map[string]any{
			"playlists": s.decorateLists(ctx, p, all), "sources": s.Lists.PlaylistSources(ctx), "unavailable": unavailable, "linked": true,
			"home": s.Lists.Home(), "writable": source == lists.HomeLocal,
		})
		return
	}
	out := []lists.List{}
	ready, home := false, lists.HomeLocal
	if s.Lists != nil {
		home = s.Lists.Home()
		if ready = s.Lists.Ready() == nil; ready {
			ctx, cancel := context.WithTimeout(r.Context(), 10*time.Second)
			defer cancel()
			all, err := s.Lists.Playlists(ctx)
			if err != nil {
				listError(w, err)
				return
			}
			out = all
		}
	}
	// linked: the playlists can be read. writable: they are kept here and can be made here.
	p := principalOrFamily(r.Context())
	writeJSON(w, http.StatusOK, map[string]any{"playlists": s.decorateLists(r.Context(), p, out), "linked": ready, "home": home, "writable": ready && home == lists.HomeLocal})
}

func (s *Server) libraryPlaylist(w http.ResponseWriter, r *http.Request) {
	if !s.hasLists(w) {
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 15*time.Second)
	defer cancel()
	l, es, err := s.Lists.Playlist(ctx, r.PathValue("guid"))
	if err != nil {
		listError(w, err)
		return
	}
	dl := s.decorateList(ctx, principalOrFamily(r.Context()), l)
	writeJSON(w, http.StatusOK, map[string]any{
		"name": l.Name, "coverId": l.Cover, "local": l.Local, "from": l.From,
		"tracks": tracksOf(es), "entries": es, "total": len(es),
		"random_excluded": s.Lists.RandomExcluded(ctx, l.ID),
		"listening":       s.Lists.PlaylistListening(ctx, l.ID),
		"resume":          s.Lists.ResumePlaylist(ctx, l.ID, es),
		"can_manage":      dl.CanManage,
		"managers":        dl.Managers,
	})
}

func (s *Server) listListening(w http.ResponseWriter, r *http.Request) {
	var rules lists.Listening
	if !readJSON(w, r, &rules) || !s.hasLists(w) {
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 12*time.Second)
	defer cancel()
	if err := s.Lists.SetPlaylistListening(ctx, r.PathValue("id"), rules); err != nil {
		listError(w, err)
		return
	}
	writeJSON(w, http.StatusOK, rules)
}

func (s *Server) playlistProgress(w http.ResponseWriter, r *http.Request) {
	var p store.PlaylistProgress
	if !readJSON(w, r, &p) || !s.hasLists(w) {
		return
	}
	if err := s.Lists.RecordPlaylistProgress(r.Context(), r.PathValue("id"), p); err != nil {
		writeError(w, http.StatusBadRequest, "playlist_progress", err.Error())
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

func (s *Server) listRandomExclusion(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Exclude bool `json:"exclude"`
	}
	if !readJSON(w, r, &req) || !s.hasLists(w) {
		return
	}
	listID := r.PathValue("id")
	if !s.checkListManage(w, r, listID, "修改这个歌单的随机设置") {
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 12*time.Second)
	defer cancel()
	if err := s.Lists.SetRandomExcluded(ctx, listID, req.Exclude); err != nil {
		listError(w, err)
		return
	}
	writeJSON(w, http.StatusOK, map[string]bool{"random_excluded": req.Exclude})
}

// libraryPlaylistAdd puts a song of the library or an online one into a playlist.
func (s *Server) libraryPlaylistAdd(w http.ResponseWriter, r *http.Request) {
	var req struct {
		TrackID int64  `json:"track_id"`
		Key     string `json:"key"`
	}
	if !readJSON(w, r, &req) || !s.hasLists(w) {
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 15*time.Second)
	defer cancel()
	changed, err := s.Lists.Put(ctx, r.PathValue("guid"), lists.Song{Track: req.TrackID, Key: req.Key}, true)
	if errors.Is(err, lists.ErrQueued) {
		writeJSON(w, http.StatusAccepted, map[string]any{"changed": false, "queued": true, "message": err.Error()})
		return
	}
	if err != nil {
		listError(w, err)
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"changed": changed})
}

func (s *Server) isFavorite(w http.ResponseWriter, r *http.Request) {
	id, _ := strconv.ParseInt(r.PathValue("id"), 10, 64)
	if s.Lists == nil {
		t, _ := s.Library.Track(id)
		writeJSON(w, http.StatusOK, map[string]any{"favorite": t.Favorite})
		return
	}
	s.replyFavorite(w, r, lists.Song{Track: id})
}

func (s *Server) favorite(w http.ResponseWriter, r *http.Request) {
	var req struct {
		On      bool     `json:"on"`
		Targets []string `json:"targets"`
	}
	if !readJSON(w, r, &req) || !s.hasLists(w) {
		return
	}
	id, _ := strconv.ParseInt(r.PathValue("id"), 10, 64)
	s.writeFavorites(w, r, lists.Song{Track: id}, req.On, req.Targets)
}

// onlineFavorite says whether an online song is among the favourites.
func (s *Server) onlineFavorite(w http.ResponseWriter, r *http.Request) {
	if !s.hasLists(w) {
		return
	}
	s.replyFavorite(w, r, lists.Song{Key: r.URL.Query().Get("key")})
}

func (s *Server) onlineFavoriteSet(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Key     string   `json:"key"`
		On      bool     `json:"on"`
		Targets []string `json:"targets"`
	}
	if !readJSON(w, r, &req) || !s.hasLists(w) {
		return
	}
	if req.Key == "" {
		writeError(w, http.StatusBadRequest, "no_song", "不知道是哪首歌")
		return
	}
	s.writeFavorites(w, r, lists.Song{Key: req.Key}, req.On, req.Targets)
}

func (s *Server) replyFavorite(w http.ResponseWriter, r *http.Request, song lists.Song) {
	on, _ := s.Lists.IsFavorite(r.Context(), song)
	where := s.Lists.FavoriteLocations(r.Context(), song)
	writeJSON(w, http.StatusOK, map[string]any{"favorite": on, "locations": where})
}

func (s *Server) writeFavorites(w http.ResponseWriter, r *http.Request, song lists.Song, on bool, targets []string) {
	if len(targets) > 5 {
		writeError(w, http.StatusBadRequest, "bad_targets", "收藏位置过多")
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 12*time.Second)
	defer cancel()
	results, err := s.Lists.WriteFavorites(ctx, song, on, targets)
	if err != nil {
		listError(w, err)
		return
	}
	now, err := s.Lists.IsFavorite(ctx, song)
	if err != nil {
		listError(w, err)
		return
	}
	_, changed, _ := lists.WriteCounts(results)
	reply := map[string]any{"favorite": now, "targets": results, "changed": changed > 0}
	if song.Track > 0 {
		reply["track_id"] = song.Track
		if changed > 0 && s.Store != nil {
			_, _ = s.Store.RecordLibraryChange(r.Context(), store.EntityTrack, strconv.FormatInt(song.Track, 10), store.ChangeUpsert)
		}
	} else {
		reply["online"] = song.Key
	}
	writeJSON(w, http.StatusOK, reply)
}

// listsView is where the lists are kept and what there is.
func (s *Server) listsView(w http.ResponseWriter, r *http.Request) {
	if !s.hasLists(w) {
		return
	}
	out := map[string]any{"home": s.Lists.Home(), "feiniu": s.Lists.Linked(), "playlists": []lists.List{}}
	if err := s.Lists.Ready(); err != nil {
		out["error"] = err.Error()
		writeJSON(w, http.StatusOK, out)
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 10*time.Second)
	defer cancel()
	if all, err := s.Lists.Playlists(ctx); err == nil {
		out["playlists"] = s.decorateLists(ctx, principalOrFamily(r.Context()), all)
	} else {
		out["error"] = err.Error()
	}
	writeJSON(w, http.StatusOK, out)
}

func (s *Server) listsHome(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Home string `json:"home"`
	}
	if !readJSON(w, r, &req) || !s.hasLists(w) {
		return
	}
	if err := s.Lists.SetHome(r.Context(), req.Home); err != nil {
		writeError(w, http.StatusConflict, "lists_home", err.Error())
		return
	}
	s.Log.Info("列表　收藏和歌单改了存放位置", "存在", req.Home)
	writeJSON(w, http.StatusOK, map[string]any{"home": s.Lists.Home()})
}

func (s *Server) listsCopy(w http.ResponseWriter, r *http.Request) {
	if !s.hasLists(w) {
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 2*time.Minute)
	defer cancel()
	c, err := s.Lists.CopyFromServer(ctx)
	if err != nil {
		logErr("从曲库服务器复制失败", r.URL.Path, err)
		writeError(w, http.StatusBadGateway, "server", "曲库服务器没有回应，稍后再试")
		return
	}
	s.Log.Info("列表　从曲库服务器复制了收藏和歌单", "收藏", c.Favorites, "新歌单", c.Lists, "歌单里的歌", c.Songs)
	writeJSON(w, http.StatusOK, c)
}

func (s *Server) listCreate(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Name   string `json:"name"`
		Source string `json:"source"`
	}
	if !readJSON(w, r, &req) || !s.hasLists(w) {
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 20*time.Second)
	defer cancel()
	l, err := s.Lists.CreateAt(ctx, req.Source, req.Name)
	if err != nil {
		if errors.Is(err, lists.ErrBadName) {
			writeError(w, http.StatusBadRequest, "bad_name", err.Error())
			return
		}
		listError(w, err)
		return
	}
	p := principalOrFamily(r.Context())
	if p.IsMember() && s.Store != nil {
		_ = s.Store.SetListManagers(ctx, l.ID, []int64{p.UserID})
	}
	writeJSON(w, http.StatusOK, s.decorateList(ctx, p, l))
}

func (s *Server) writePlaylists(w http.ResponseWriter, r *http.Request) {
	var req struct {
		IDs  []string   `json:"ids"`
		Song lists.Song `json:"song"`
	}
	if !readJSON(w, r, &req) || !s.hasLists(w) {
		return
	}
	if len(req.IDs) == 0 || len(req.IDs) > 30 || req.Song.Track <= 0 && req.Song.Key == "" {
		writeError(w, http.StatusBadRequest, "bad_playlist_write", "请选择歌单和要加入的歌曲")
		return
	}
	for _, id := range req.IDs {
		if len(id) > 512 || id == "" {
			writeError(w, http.StatusBadRequest, "bad_playlist_id", "歌单标识不正确")
			return
		}
	}
	ctx, cancel := context.WithTimeout(r.Context(), 15*time.Second)
	defer cancel()
	writeJSON(w, http.StatusOK, map[string]any{"targets": s.Lists.WritePlaylists(ctx, req.Song, req.IDs, true)})
}

func (s *Server) listRename(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Name string `json:"name"`
	}
	if !readJSON(w, r, &req) || !s.hasLists(w) {
		return
	}
	listID := r.PathValue("id")
	if !s.checkListManage(w, r, listID, "改这个歌单的名字") {
		return
	}
	if err := s.Lists.Rename(r.Context(), listID, req.Name); err != nil {
		if errors.Is(err, lists.ErrBadName) {
			writeError(w, http.StatusBadRequest, "bad_name", err.Error())
			return
		}
		listError(w, err)
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"name": strings.Join(strings.Fields(req.Name), " ")})
}

func (s *Server) listDelete(w http.ResponseWriter, r *http.Request) {
	if !s.hasLists(w) {
		return
	}
	listID := r.PathValue("id")
	if !s.checkListManage(w, r, listID, "删除这个歌单") {
		return
	}
	if err := s.Lists.Delete(r.Context(), listID); err != nil {
		listError(w, err)
		return
	}
	if s.Store != nil {
		_ = s.Store.DeleteListManagers(r.Context(), listID)
	}
	if err := s.Store.SetListCover(r.Context(), listID, nil); err != nil {
		s.Log.Warn("歌单　未能清除自定义封面", "原因", err)
	}
	if err := s.Lists.SetRandomExcluded(r.Context(), listID, false); err != nil {
		s.Log.Warn("歌单　未能清除随机排除设置", "原因", err)
	}
	if err := s.Store.ClearPlaylistProgress(r.Context(), s.Lists.PlaylistKey(r.Context(), listID)); err != nil {
		s.Log.Warn("歌单　未能清除播放进度", "原因", err)
	}
	_ = s.Store.SetSetting(r.Context(), "lists.listening:"+s.Lists.PlaylistKey(r.Context(), listID), "")
	w.WriteHeader(http.StatusNoContent)
}

// listAdd puts songs into a playlist kept here, or the favourites ("favorites"): songs of the
// library, online ones, or songs known only by title and artist, which are then looked for in
// the library.
func (s *Server) listAdd(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Songs []lists.Song `json:"songs"`
	}
	dec := json.NewDecoder(http.MaxBytesReader(w, r.Body, 1<<20))
	dec.DisallowUnknownFields()
	if err := dec.Decode(&req); err != nil {
		logErr("请求格式不对", r.URL.Path, err)
		writeError(w, http.StatusBadRequest, "bad_json", "请求格式不对，刷新页面再试")
		return
	}
	if !s.hasLists(w) {
		return
	}
	if len(req.Songs) == 0 || len(req.Songs) > store.MaxListItems {
		writeError(w, http.StatusBadRequest, "bad_list", "一次放 1 到 2000 首")
		return
	}
	added, err := s.Lists.Add(r.Context(), r.PathValue("id"), req.Songs)
	full := errors.Is(err, store.ErrListFull)
	if err != nil && !full {
		listError(w, err)
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"added": added, "full": full})
}

func (s *Server) listRemove(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Ref    string `json:"ref"`
		Title  string `json:"title"`
		Artist string `json:"artist"`
	}
	if !readJSON(w, r, &req) || !s.hasLists(w) {
		return
	}
	if req.Ref == "" && strings.TrimSpace(req.Title) == "" {
		writeError(w, http.StatusBadRequest, "no_song", "不知道是哪首歌")
		return
	}
	listID := r.PathValue("id")
	if !s.checkListManage(w, r, listID, "删里面的歌") {
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 15*time.Second)
	defer cancel()
	changed, err := s.Lists.Remove(ctx, listID, req.Ref, req.Title, req.Artist)
	if err != nil {
		listError(w, err)
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"changed": changed})
}
