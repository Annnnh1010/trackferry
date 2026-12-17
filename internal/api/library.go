package api

import (
	"context"
	"errors"
	"net/http"
	"os"
	"slices"
	"strconv"
	"strings"
	"sync"
	"time"

	"trackferry/internal/fscheck"
	"trackferry/internal/online"

	"trackferry/internal/intent"
	"trackferry/internal/library"
	"trackferry/internal/live"
)

func (s *Server) libraryStatus(w http.ResponseWriter, r *http.Request) {
	if principal, ok := principalFromContext(r.Context()); ok && principal.IsLocalPlayer() {
		status := s.Library.Status()
		writeJSON(w, http.StatusOK, map[string]any{
			"library": library.Status{Running: status.Running, Seen: status.Seen, Tracks: status.Tracks, Artists: status.Artists},
			"ffmpeg":  s.Stream != nil && s.Stream.FFmpeg(), "server_mp3": s.serverMP3(), "quality": s.Router.Quality(),
		})
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"library": s.Library.Status(), "sources": s.Router.Online.Health(),
		"every_minutes": s.Library.Every(r.Context()), "quality": s.Router.Quality(), "folder": s.folder(),
		"use": s.Library.Sources(r.Context()), "fill": s.fillStatus(r.Context()), "lx": s.Router.LX(),
		// ffmpeg is there: every song can be made smaller. Without it only library servers convert their own.
		"ffmpeg": s.Stream != nil && s.Stream.FFmpeg(), "server_mp3": s.serverMP3(), "cast_mp3": s.castMP3(r.Context())})
}

// CastMP3Setting holds whether lossless songs of the library go to a TV as MP3 ("1") rather
// than as they are: for TVs and DLNA players that do not play FLAC.
const CastMP3Setting = "cast.library_mp3"

func (s *Server) castMP3(ctx context.Context) bool {
	v, _ := s.Store.Setting(ctx, CastMP3Setting)
	return v == "1"
}

// castUpdate chooses how lossless songs of the library are cast: {"mp3": true}.
func (s *Server) castUpdate(w http.ResponseWriter, r *http.Request) {
	var req struct {
		MP3 bool `json:"mp3"`
	}
	if !readJSON(w, r, &req) {
		return
	}
	if req.MP3 && !s.canMP3() {
		writeError(w, http.StatusConflict, "no_ffmpeg", "没找到 ffmpeg，也没连上曲库服务器，转不了 MP3")
		return
	}
	v := ""
	if req.MP3 {
		v = "1"
	}
	if err := s.Store.SetSetting(r.Context(), CastMP3Setting, v); err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	s.Log.Info("投屏　改了曲库无损歌的格式", "转MP3", req.MP3)
	writeJSON(w, http.StatusOK, map[string]any{"cast_mp3": req.MP3})
}

// libraryEvery sets how often the library is read again.
func (s *Server) libraryEvery(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Minutes int `json:"minutes"`
	}
	if !readJSON(w, r, &req) {
		return
	}
	if !slices.Contains(library.Minutes, req.Minutes) {
		writeError(w, http.StatusBadRequest, "bad_minutes", "只能是 0（不自动同步）、5、15、30、60、180、360、720 或 1440 分钟")
		return
	}
	if err := s.Library.SetEvery(r.Context(), req.Minutes); err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]int{"every_minutes": req.Minutes})
}

func (s *Server) libraryScan(w http.ResponseWriter, _ *http.Request) {
	writeJSON(w, http.StatusAccepted, map[string]bool{"started": s.Library.Rescan()})
}

// libraryForgetEmpty drops at once the tracks of a music folder that reads empty.
func (s *Server) libraryForgetEmpty(w http.ResponseWriter, _ *http.Request) {
	writeJSON(w, http.StatusAccepted, map[string]bool{"started": s.Library.ForgetEmpty()})
}

func (s *Server) librarySearch(w http.ResponseWriter, r *http.Request) {
	q := strings.TrimSpace(r.URL.Query().Get("q"))
	if len([]rune(q)) > 100 {
		writeError(w, http.StatusBadRequest, "too_long", "搜索词太长了")
		return
	}
	artists, albums := s.Library.FindNamed(q, 60)
	writeJSON(w, http.StatusOK, map[string]any{"tracks": s.Library.Find(q, 200), "artists": artists, "albums": albums})
}

func (s *Server) libraryCatalog(w http.ResponseWriter, r *http.Request) {
	query := r.URL.Query()
	page, _ := strconv.Atoi(query.Get("page"))
	sort := query.Get("sort")
	if strings.HasSuffix(r.URL.Path, "/tracks") {
		size, _ := strconv.Atoi(query.Get("size"))
		writeJSON(w, http.StatusOK, s.Library.CatalogTracks(page, size, sort))
		return
	}
	if r.URL.Path == "/api/library/artists" {
		writeJSON(w, http.StatusOK, s.Library.CatalogArtists(page, sort))
		return
	}
	writeJSON(w, http.StatusOK, s.Library.CatalogAlbums(page, sort))
}

// routeTry answers "who would play this" without touching a speaker.
func (s *Server) routeTry(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Text string `json:"text"`
	}
	if !readJSON(w, r, &req) {
		return
	}
	text := strings.TrimSpace(req.Text)
	if text == "" || len([]rune(text)) > 100 {
		writeError(w, http.StatusBadRequest, "bad_text", "说一句点歌的话，100 字以内")
		return
	}
	in := intent.Parse(text)
	if !in.Music() {
		in = intent.Parse("播放" + text) // a bare song name
	}
	tr := s.Live.Begin(live.Flow{Kind: "try", Said: text, Intent: in})
	rt := s.Router.Decide(live.With(r.Context(), tr), in, text)
	tr.Done("")
	rt.Preview = true
	writeJSON(w, http.StatusOK, map[string]any{"intent": in, "route": rt})
}

// intentGuide lists what is understood; intentExplain says how one sentence is.
func (s *Server) intentGuide(w http.ResponseWriter, _ *http.Request) {
	writeJSON(w, http.StatusOK, intent.TheGuide())
}

func (s *Server) intentExplain(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Text string `json:"text"`
	}
	if !readJSON(w, r, &req) {
		return
	}
	if len([]rune(req.Text)) > 100 {
		writeError(w, http.StatusBadRequest, "bad_text", "100 字以内")
		return
	}
	writeJSON(w, http.StatusOK, intent.Explain(req.Text))
}

func (s *Server) qualityUpdate(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Quality string `json:"quality"`
	}
	if !readJSON(w, r, &req) {
		return
	}
	ok, err := s.Router.SetQuality(r.Context(), s.Store, online.Quality(req.Quality))
	if err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	if !ok {
		writeError(w, http.StatusBadRequest, "bad_quality", "音质只能是 standard 或 high")
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"quality": s.Router.Quality()})
}

func (s *Server) sourceUpdate(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Enabled bool `json:"enabled"`
	}
	if !readJSON(w, r, &req) {
		return
	}
	ok, err := s.Router.SetSource(r.Context(), s.Store, r.PathValue("name"), req.Enabled)
	if err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	if !ok {
		writeError(w, http.StatusNotFound, "no_source", "没有这个音源")
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"sources": s.Router.Online.Health()})
}

// lxUpdate switches the 洛雪 script layer: off means every platform gives only its own
// addresses, and the script is not asked at all. The script stays loaded, so no restart.
func (s *Server) lxUpdate(w http.ResponseWriter, r *http.Request) {
	var req struct {
		On bool `json:"on"`
	}
	if !readJSON(w, r, &req) {
		return
	}
	if lx := s.Router.LX(); !lx.Ready {
		writeError(w, http.StatusConflict, "lx_not_ready", "洛雪音源没起来，先看配置里的 lx_source")
		return
	}
	if err := s.Router.SetLX(r.Context(), s.Store, req.On); err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	s.Log.Info("音源　洛雪音源开关", "开", req.On)
	writeJSON(w, http.StatusOK, map[string]any{"lx": s.Router.LX()})
}

// folder says what the music folder holds: whether it is there, readable and read-only.
// The check writes a probe file when the folder is writable, so it runs at most once a minute.
func (s *Server) folder() fscheck.Music {
	folderMu.Lock()
	defer folderMu.Unlock()
	if time.Since(folderAt) < time.Minute {
		return folderLast
	}
	m := fscheck.CheckMusic(s.Config.MusicDir)
	if _, err := os.Stat(s.Config.MusicDir); errors.Is(err, os.ErrNotExist) {
		m.Error = "missing"
	} else if s.Library.FolderBlock != nil && s.Library.FolderBlock() != "" {
		// 目录在，但没有被真正挂进来（镜像自带的空 /music），或是飞牛应用包：都当没有。
		m.Error = "missing"
	}
	folderLast, folderAt = m, time.Now()
	return m
}

var (
	folderMu   sync.Mutex
	folderAt   time.Time
	folderLast fscheck.Music
)

// librarySources switches one source on or off. The rules live in the library; a switch
// they refuse comes back as 409 with words for the page.
func (s *Server) librarySources(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Feiniu *bool    `json:"feiniu"`
		Folder *bool    `json:"folder"`
		Order  []string `json:"order"`
		Server *struct {
			Kind string `json:"kind"`
			On   bool   `json:"on"`
		} `json:"server"`
	}
	if !readJSON(w, r, &req) {
		return
	}
	var err error
	switch {
	case req.Feiniu != nil:
		err = s.Library.SetFeiniu(r.Context(), *req.Feiniu)
	case req.Server != nil:
		err = s.Library.SetServer(r.Context(), req.Server.Kind, req.Server.On)
	case req.Folder != nil:
		err = s.Library.SetFolder(r.Context(), *req.Folder)
	case req.Order != nil:
		err = s.Library.SetOrder(r.Context(), req.Order)
	default:
		writeError(w, http.StatusBadRequest, "bad_request", "要说开哪一个")
		return
	}
	var rule library.ErrSourceRule
	switch {
	case errors.As(err, &rule):
		writeError(w, http.StatusConflict, "source_rule", rule.Error())
		return
	case err != nil:
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"sources": s.Library.Sources(r.Context())})
}

// sourceList 返回各在线音源的开关与健康状况，供首页航线与流转页河流按已启用的音源排布站点。
func (s *Server) sourceList(w http.ResponseWriter, r *http.Request) {
	writeJSON(w, http.StatusOK, map[string]any{"sources": s.Router.Online.Health()})
}
