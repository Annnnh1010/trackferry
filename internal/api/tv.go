package api

import (
	"context"
	"errors"
	"net"
	"net/http"
	"path/filepath"
	"strconv"
	"strings"
	"time"
	"unicode"
	"unicode/utf8"

	"trackferry/internal/auth"
	"trackferry/internal/library"
	"trackferry/internal/listrules"
	"trackferry/internal/online"
	"trackferry/internal/store"
	"trackferry/internal/takeover"
	"trackferry/internal/tv"
	"trackferry/internal/update"
)

const tvAPI = "/api/tv/v1"

// TVHandler is served on the pinned TLS port. It never mounts the admin application.
func (s *Server) TVHandler() http.Handler {
	return s.tvHandler(false)
}

func (s *Server) tvHandler(web bool) http.Handler {
	mux := http.NewServeMux()
	mux.HandleFunc("GET "+tvAPI+"/info", func(w http.ResponseWriter, r *http.Request) {
		name := s.TV.Name
		if web {
			name = "TrackFerry"
		}
		writeJSON(w, http.StatusOK, map[string]any{"name": name, "protocol": 1, "id": s.TV.Pin, "version": s.Build.Version, "web": web})
	})
	mux.HandleFunc("POST "+tvAPI+"/pair", func(w http.ResponseWriter, r *http.Request) {
		s.tvPairStart(w, r, web)
	})
	mux.HandleFunc("POST "+tvAPI+"/pair/status", s.tvPairStatus)
	mux.HandleFunc("POST "+tvAPI+"/pair/cancel", s.tvPairCancel)
	read := func(path string, handler http.HandlerFunc) { mux.Handle("GET "+tvAPI+path, s.tvAuth(handler)) }
	read("/shelf", s.tvShelf)
	read("/search", s.tvSearch)
	read("/online", s.librarySearchOnline)
	// 在线的专辑和歌手，与网页搜索页同一份：搜、翻页、歌手的专辑
	read("/online/albums", s.onlineShelves("album"))
	read("/online/artists", s.onlineShelves("artist"))
	read("/online/artists/{source}/{id}/albums", s.onlineArtistAlbums)
	read("/pending", s.tvPending)
	// 跟随显示：电视不出声，只跟着一台音箱或另一台电视显示封面和歌词（#57）
	read("/follow", s.tvFollowList)
	read("/follow/{id}", s.tvFollowOne)
	mux.Handle("POST "+tvAPI+"/sync", s.tvAuth(http.HandlerFunc(s.tvSync)))
	mux.Handle("POST "+tvAPI+"/resolve", s.tvAuth(http.HandlerFunc(s.tvResolve)))
	read("/playlists", s.libraryPlaylists)
	read("/tracks", s.tvAllTracks) // 全部歌曲，与网页同一份分页
	read("/tracks/{id}/favorite", s.isFavorite)
	mux.Handle("PUT "+tvAPI+"/tracks/{id}/favorite", s.tvAuth(http.HandlerFunc(s.favorite)))
	mux.Handle("POST "+tvAPI+"/playlists/{guid}/tracks", s.tvAuth(http.HandlerFunc(s.libraryPlaylistAdd)))
	read("/queue", s.tvQueue)
	read("/lyrics/{id}", s.tvLyrics)
	mux.Handle("PUT "+tvAPI+"/lyrics/{id}/offset", s.tvAuth(http.HandlerFunc(s.lyricsOffset)))
	read("/app", s.tvAppStatus)
	mux.Handle("POST "+tvAPI+"/app", s.tvAuth(http.HandlerFunc(s.tvAppPrepare)))
	read("/app/apk", s.tvAppFile)
	read("/cover/find", s.tvFindCover) // 没封面的歌按歌名找，和网页同一份答案
	read("/cover/{id}", s.tvCover)
	read("/tech", s.tech)
	read("/versions", s.versions)
	read("/online-lyrics", s.onlineLyrics)
	mux.Handle("POST "+tvAPI+"/online-prepared", s.tvAuth(http.HandlerFunc(s.onlinePrepared))) // 播放列表的预载情况
	read("/sources", s.tvSources)                                                              // 自己加的音乐服务器（Subsonic 等）叫什么，电视照着显示
	read("/comments", s.songComments)                                                          // 歌曲热评，与网页同一份开关和缓存
	read("/network", s.tvNetwork)                                                              // 下发在家/在外地址，电视自动保存第二个地址，无需重新配对
	read("/audio", s.tvAudio)
	// 榜单，与网页「榜单」页同一份；电视只拿到歌的信息，不带文件路径
	read("/charts", s.charts)
	read("/charts/{platform}", s.chartsOf)
	read("/charts/{platform}/{key}", s.tvChart)
	mux.Handle("POST "+tvAPI+"/charts/{platform}/{key}/save", s.tvAuth(http.HandlerFunc(s.chartSave)))
	s.tvListRoutes(mux)
	return securityHeaders(mux)
}

func (s *Server) tvPairStart(w http.ResponseWriter, r *http.Request, web bool) {
	var req struct {
		Name       string `json:"name"`
		Commitment string `json:"commitment"`
		TokenHash  string `json:"token_hash"`
	}
	if !readJSON(w, r, &req) {
		return
	}
	address, _, err := net.SplitHostPort(r.RemoteAddr)
	if err != nil {
		address = r.RemoteAddr
	}
	peer := net.ParseIP(address)
	remote := web || !(peer.IsPrivate() || peer.IsLoopback() || peer.IsLinkLocalUnicast()) ||
		r.Header.Get("Forwarded") != "" || r.Header.Get("X-Forwarded-For") != "" || r.Header.Get("X-Real-IP") != ""
	id, err := s.TV.Start(address, req.Name, req.Commitment, req.TokenHash, remote)
	if err != nil {
		tvError(w, err)
		return
	}
	writeJSON(w, http.StatusCreated, map[string]string{"id": id})
}

type tvPairProof struct {
	ID   string `json:"id"`
	Seed string `json:"seed"`
}

func (s *Server) tvPairStatus(w http.ResponseWriter, r *http.Request) {
	var req tvPairProof
	if !readJSON(w, r, &req) {
		return
	}
	status, err := s.TV.Status(r.Context(), req.ID, req.Seed)
	if err != nil {
		tvError(w, err)
		return
	}
	writeJSON(w, http.StatusOK, map[string]string{"status": status})
}

func (s *Server) tvPairCancel(w http.ResponseWriter, r *http.Request) {
	var req tvPairProof
	if !readJSON(w, r, &req) {
		return
	}
	s.TV.Cancel(req.ID, req.Seed)
	writeJSON(w, http.StatusOK, map[string]bool{"ok": true})
}

func (s *Server) tvApprove(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Code     string `json:"code"`
		Password string `json:"password"`
	}
	if !readJSON(w, r, &req) {
		return
	}
	verified := false
	if req.Password != "" {
		if s.throttled(w, r) {
			return
		}
		user, err := s.Store.AdminUser(r.Context())
		if err != nil || user.Disabled || !auth.Verify(req.Password, user.PasswordHash, user.Salt, user.Iterations) {
			s.limiter.Fail(clientKey(r), time.Now())
			writeError(w, http.StatusForbidden, "bad_password", "管理员密码不正确")
			return
		}
		verified = true
	}
	d, err := s.TV.Approve(r.Context(), req.Code, verified)
	if err != nil {
		tvError(w, err)
		return
	}
	writeJSON(w, http.StatusCreated, d)
}

func (s *Server) tvDevices(w http.ResponseWriter, r *http.Request) {
	devices, err := s.Store.TVs(r.Context())
	if err != nil {
		tvError(w, err)
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"devices": devices})
}

func (s *Server) tvRename(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Name string `json:"name"`
	}
	if !readJSON(w, r, &req) {
		return
	}
	name := strings.TrimSpace(req.Name)
	if name == "" || utf8.RuneCountInString(name) > 20 || strings.ContainsFunc(name, unicode.IsControl) {
		writeError(w, http.StatusBadRequest, "bad_name", "电视名称请填写 1 到 20 个字符")
		return
	}
	d, err := s.Store.RenameTV(r.Context(), r.PathValue("id"), name)
	if errors.Is(err, store.ErrNotFound) {
		writeError(w, http.StatusNotFound, "no_tv", "这台电视已解除配对")
	} else if err != nil {
		tvError(w, err)
	} else {
		writeJSON(w, http.StatusOK, d)
	}
}

func (s *Server) tvRevoke(w http.ResponseWriter, r *http.Request) {
	if err := s.Store.RevokeTV(r.Context(), r.PathValue("id")); err != nil {
		tvError(w, err)
		return
	}
	s.Remote.Revoke(r.PathValue("id"))
	w.WriteHeader(http.StatusNoContent)
}

func (s *Server) tvAuth(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		token, _ := strings.CutPrefix(r.Header.Get("Authorization"), "Bearer ")
		id, err := s.TV.Device(r.Context(), token)
		if err != nil {
			tvError(w, err)
			return
		}
		if id == "" {
			writeError(w, http.StatusUnauthorized, "tv_unauthorized", "请在 TrackFerry 网页上重新配对电视")
			return
		}
		next.ServeHTTP(w, r.WithContext(context.WithValue(r.Context(), tvDeviceKey{}, id)))
	})
}

func tvError(w http.ResponseWriter, err error) {
	switch {
	case errors.Is(err, tv.ErrPassword):
		writeError(w, http.StatusForbidden, "tv_password_required", err.Error())
	case errors.Is(err, tv.ErrExpired):
		writeError(w, http.StatusGone, "pair_expired", err.Error())
	case errors.Is(err, tv.ErrInvalid):
		writeError(w, http.StatusBadRequest, "bad_pair", err.Error())
	case errors.Is(err, tv.ErrBusy):
		writeError(w, http.StatusTooManyRequests, "pair_busy", err.Error())
	default:
		writeError(w, http.StatusInternalServerError, "tv_error", "电视服务暂不可用")
	}
}

type tvTrack struct {
	Online     string `json:"online,omitempty"`
	ID         int64  `json:"id"`
	Title      string `json:"title"`
	Artist     string `json:"artist"`
	Album      string `json:"album,omitempty"`
	AlbumID    string `json:"album_id,omitempty"`
	DurationMS int64  `json:"duration_ms"`
	Cover      string `json:"cover,omitempty"`
	// 在线歌：出自哪个音源、背后的原始平台（Subsonic 服务器上的歌），以及是不是只知道歌名
	Source string `json:"source,omitempty"`
	Origin string `json:"origin,omitempty"`
	ByName bool   `json:"by_name,omitempty"`
}

func tvTrackFrom(t store.TrackRow) tvTrack {
	return tvTrack{ID: t.ID, Title: t.Title, Artist: t.Artist, Album: t.Album, AlbumID: t.AlbumID, DurationMS: t.DurationMS, Cover: t.Cover}
}

func tvTracks(rows []store.TrackRow) []tvTrack {
	out := make([]tvTrack, 0, len(rows))
	for _, t := range rows {
		out = append(out, tvTrackFrom(t))
	}
	return out
}

// tvAllTracks pages through every song like the web's 「全部歌曲」, fifty at a time,
// in the TV's own track shape: no file paths leave for the television.
func (s *Server) tvAllTracks(w http.ResponseWriter, r *http.Request) {
	page, _ := strconv.Atoi(r.URL.Query().Get("page"))
	got := s.Library.CatalogTracks(page, 0, r.URL.Query().Get("sort"))
	writeJSON(w, http.StatusOK, library.CatalogPage[tvTrack]{Items: tvTracks(got.Items), Page: got.Page, Pages: got.Pages, Total: got.Total})
}

func (s *Server) tvShelf(w http.ResponseWriter, r *http.Request) {
	var batch uint64
	if value := r.URL.Query().Get("batch"); value != "" {
		var err error
		batch, err = strconv.ParseUint(value, 10, 64)
		if err != nil {
			writeError(w, http.StatusBadRequest, "bad_batch", "推荐批次无效")
			return
		}
	}
	picks, albums, artists := s.Library.TVBrowse(time.Now(), batch)
	favorites := len(s.Library.FavoriteIDs())
	writeJSON(w, http.StatusOK, map[string]any{"picks": tvTracks(picks), "albums": albums, "artists": artists, "favorite_count": favorites})
}

func (s *Server) tvSearch(w http.ResponseWriter, r *http.Request) {
	q := strings.TrimSpace(r.URL.Query().Get("q"))
	if len([]rune(q)) > 100 {
		writeError(w, http.StatusBadRequest, "too_long", "搜索词太长了")
		return
	}
	matches := s.Library.Find(q, 50)
	tracks := make([]store.TrackRow, 0, len(matches))
	for _, m := range matches {
		tracks = append(tracks, m.TrackRow)
	}
	writeJSON(w, http.StatusOK, map[string]any{"tracks": tvTracks(tracks)})
}

func (s *Server) tvQueue(w http.ResponseWriter, r *http.Request) {
	q := r.URL.Query()
	var picks []int64
	for _, raw := range q["pick"] {
		id, err := strconv.ParseInt(raw, 10, 64)
		if err != nil {
			writeError(w, http.StatusBadRequest, "bad_track", "曲目无效")
			return
		}
		picks = append(picks, id)
	}
	var name string
	var songs []listSong
	if q.Get("source") == "random" { // what comes after a song that was put on alone, as in the browser
		name = "接着随机放"
		for _, id := range s.following(listrules.Follow) {
			if t, ok := s.Library.Track(id); ok {
				songs = append(songs, listSong{Item: takeover.Item{ID: t.ID}})
			}
		}
	} else {
		var ok bool
		if name, songs, ok = s.collectSongs(w, r, q.Get("source"), q.Get("id"), q.Get("name"), picks, q.Get("only"), q.Get("order")); !ok {
			return
		}
	}
	out := make([]tvTrack, 0, len(songs))
	for _, x := range songs {
		if x.ID > 0 {
			if t, ok := s.Library.Track(x.ID); ok {
				out = append(out, tvTrackFrom(t))
			}
			continue
		}
		_, _, named := online.ByName(x.Online)
		out = append(out, tvTrack{Online: x.Online, Title: x.Title, Artist: x.Artist, Album: x.Album, DurationMS: x.DurationMS, Cover: x.Cover,
			Source: x.Source, Origin: x.Origin, ByName: named})
	}
	key, rules := s.playlistScope(r, q.Get("source"), q.Get("id"))
	resume := s.resumeOf(r.Context(), key, rules, songs)
	writeJSON(w, http.StatusOK, map[string]any{"name": name, "tracks": out, "playlist_id": key, "listening": rules, "resume": resume})
}

func (s *Server) tvLyrics(w http.ResponseWriter, r *http.Request) {
	s.lyrics(w, r, false)
}

func (s *Server) tvCover(w http.ResponseWriter, r *http.Request) {
	s.cover(w, r)
}

// tvSources names the online platforms for the television: the built-in ones by key, the
// music servers people added by the name they gave them. Errors and addresses stay here.
func (s *Server) tvSources(w http.ResponseWriter, r *http.Request) {
	type named struct {
		Source string `json:"source"`
		Label  string `json:"label,omitempty"`
		Kind   string `json:"kind,omitempty"`
		Brand  string `json:"brand,omitempty"` // 服务器软件，电视照它挑角标：navidrome、gonic…
		Badge  string `json:"badge,omitempty"` // 用户给这台服务器换上的角标图（data URL）
	}
	out := []named{}
	for _, h := range s.Router.Online.Health() {
		out = append(out, named{h.Source, h.Label, h.Kind, h.Brand, h.Badge})
	}
	writeJSON(w, http.StatusOK, map[string]any{"sources": out})
}

// tvFindCover answers what /api/cover/find does, but sends the picture itself: the television
// cannot follow a redirect to the admin cover path.
func (s *Server) tvFindCover(w http.ResponseWriter, r *http.Request) {
	q := r.URL.Query()
	title, artist := q.Get("title"), q.Get("artist")
	if title == "" || artist == "" || len(title)+len(artist)+len(q.Get("album")) > 600 || s.Fill == nil {
		writeError(w, http.StatusNotFound, "no_cover", "没有这张封面")
		return
	}
	ms, _ := strconv.ParseInt(q.Get("duration_ms"), 10, 64)
	ctx, cancel := context.WithTimeout(r.Context(), 12*time.Second)
	defer cancel()
	id := s.Fill.SongCover(ctx, title, artist, q.Get("album"), ms, q.Get("quick") == "1")
	if id == "" {
		w.Header().Set("Cache-Control", "private, max-age=300")
		writeError(w, http.StatusNotFound, "no_cover", "没有这张封面")
		return
	}
	r.SetPathValue("id", id)
	s.cover(w, r)
}

// tvNetwork 在已配对认证后向电视下发在家与在外地址，以及服务端是否支持转码。
func (s *Server) tvNetwork(w http.ResponseWriter, r *http.Request) {
	out := s.clientNetwork(s.LoadNetworkConfig(r.Context()))
	out["tv_port"] = s.TVPort // 在家直连电视接口用的端口，0 为没有开
	writeJSON(w, http.StatusOK, out)
}

func (s *Server) tvAudio(w http.ResponseWriter, r *http.Request) {
	// 同时兼容 ?kbps=320 与 ?quality=320|192|128|original 两种写法，交给统一的 hereAudio 处理。
	q := r.URL.Query()
	if q.Get("kbps") == "" {
		if qual := strings.TrimSpace(q.Get("quality")); qual == "320" || qual == "192" || qual == "128" {
			r2 := r.Clone(r.Context())
			qv := r2.URL.Query()
			qv.Set("kbps", qual)
			r2.URL.RawQuery = qv.Encode()
			r = r2
		}
	}
	s.hereAudio(w, r)
}

// tvAppStatus says which app goes with this server and whether it is ready for the television.
func (s *Server) tvAppStatus(w http.ResponseWriter, r *http.Request) {
	if s.Update == nil {
		writeError(w, http.StatusNotFound, "no_update", "这个服务器不提供电视应用更新")
		return
	}
	st, err := s.Update.TVApp(r.URL.Query().Get("abi"))
	if err != nil {
		writeError(w, http.StatusNotFound, "no_update", err.Error())
		return
	}
	writeJSON(w, http.StatusOK, st)
}

func (s *Server) tvAppPrepare(w http.ResponseWriter, r *http.Request) {
	if s.Update == nil {
		writeError(w, http.StatusNotFound, "no_update", "这个服务器不提供电视应用更新")
		return
	}
	st, err := s.Update.PrepareTV(r.Context(), r.URL.Query().Get("abi"))
	if err != nil {
		writeError(w, http.StatusNotFound, "no_update", err.Error())
		return
	}
	writeJSON(w, http.StatusAccepted, st)
}

// tvAppFile sends the checked app. The television checks the sum again before installing it.
func (s *Server) tvAppFile(w http.ResponseWriter, r *http.Request) {
	if s.Update == nil {
		writeError(w, http.StatusNotFound, "no_update", "这个服务器不提供电视应用更新")
		return
	}
	f, st, err := s.Update.OpenClientApp(r.Context(), update.AppTarget{Platform: "tv", Arch: r.URL.Query().Get("abi")})
	if err != nil {
		writeError(w, http.StatusConflict, "not_ready", err.Error())
		return
	}
	defer f.Close()
	w.Header().Set("Content-Type", "application/vnd.android.package-archive")
	w.Header().Set("X-TrackFerry-SHA256", st.SHA256)
	w.Header().Set("X-TrackFerry-Version", st.Version)
	http.ServeContent(w, r, filepath.Base(f.Name()), time.Time{}, f)
}
