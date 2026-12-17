package api

import (
	"bytes"
	"context"
	"errors"
	"io"
	"math"
	"net"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"time"
	"trackferry/internal/netcover"
	"trackferry/internal/online"
	"trackferry/internal/subsonic"

	"trackferry/internal/feiniu"
	"trackferry/internal/library"
	"trackferry/internal/lists"
	"trackferry/internal/store"
)

func (s *Server) feiniuStatus(w http.ResponseWriter, r *http.Request) {
	writeJSON(w, http.StatusOK, map[string]any{"feiniu": s.Feiniu.Status(), "suggested": s.suggestedFeiniu(r.Context()),
		"use": s.Library.Sources(r.Context())})
}

func (s *Server) suggestedFeiniu(ctx context.Context) string {
	if base, err := feiniu.Base(s.Config.FeiniuURL); err == nil {
		return base
	}
	for _, raw := range []string{s.deployURL(), s.publicURL(ctx)} {
		if u, err := url.Parse(raw); err == nil && u.Hostname() != "" {
			return (&url.URL{Scheme: "https", Host: net.JoinHostPort(u.Hostname(), "5667")}).String()
		}
	}
	return "https://127.0.0.1:5667"
}

// feiniuDiscover looks for 飞牛音乐 around this machine.
func (s *Server) feiniuDiscover(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	var hosts []string
	for _, raw := range []string{s.deployURL(), s.publicURL(ctx)} {
		if u, err := url.Parse(raw); err == nil && u.Hostname() != "" {
			hosts = append(hosts, u.Hostname())
		}
	}
	writeJSON(w, http.StatusOK, feiniu.Discover(ctx, hosts, s.Feiniu.Status().Base, s.Config.FeiniuURL))
}

func (s *Server) feiniuLogin(w http.ResponseWriter, r *http.Request) {
	key := "feiniu:" + clientKey(r)
	if ok, wait := s.fnLimiter.Allow(key, time.Now()); !ok {
		w.Header().Set("Retry-After", strconv.Itoa(int(wait.Seconds())+1))
		writeError(w, http.StatusTooManyRequests, "throttled", "失败次数太多，请 15 分钟后再试")
		return
	}
	var in struct {
		Base     string `json:"base"`
		User     string `json:"user"`
		Password string `json:"password"`
		Code     string `json:"code"`
	}
	if !readJSON(w, r, &in) {
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 25*time.Second)
	defer cancel()
	err := s.Feiniu.Login(ctx, in.Base, in.User, in.Password, in.Code)
	in.Password, in.Code = "", ""
	var ae *feiniu.APIError
	switch {
	case err == nil:
	case errors.As(err, &ae):
		s.fnLimiter.Fail(key, time.Now())
		msg := "飞牛音乐没有接受这个用户名和密码。要填的是飞牛音乐里的用户；只用飞牛授权登录过的账号，先在飞牛音乐里设一个密码"
		if ae.Code == 120002 {
			msg = "这个飞牛音乐用户被停用了"
		}
		writeJSON(w, http.StatusBadGateway, map[string]string{"error": "feiniu_refused", "message": msg, "detail": err.Error()})
		return
	case errors.Is(err, feiniu.ErrGate):
		writeError(w, http.StatusBadGateway, "feiniu_gate", "这台飞牛要先过访问码。填上访问码再连；没有开访问码的话，看看地址是不是飞牛的")
		return
	case errors.Is(err, feiniu.ErrGateCode):
		s.fnLimiter.Fail(key, time.Now())
		writeError(w, http.StatusBadGateway, "feiniu_gate", "飞牛没有接受这个访问码")
		return
	default:
		writeError(w, http.StatusBadGateway, "feiniu_unreachable", err.Error())
		return
	}
	s.fnLimiter.Reset(key)
	s.Log.Info("飞牛音乐　已连接")
	// 连上就由飞牛音乐提供曲库，音乐文件夹让位（开关记在库里，刷新、重启都不丢）。
	if err := s.Library.Linked(r.Context(), library.KindFeiniu); err != nil {
		s.Log.Warn("曲库　来源开关没有存上", "原因", err)
		s.Library.Restart()
	}
	s.feiniuStatus(w, r)
}

func (s *Server) feiniuLogout(w http.ResponseWriter, r *http.Request) {
	if err := s.Feiniu.Logout(r.Context()); err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	// 断开就把开关记成关：页面上看到的和实际一致，下次连上时再打开。
	if err := s.Library.SetFeiniu(r.Context(), false); err != nil {
		s.Log.Warn("曲库　来源开关没有存上", "原因", err)
		s.Library.Restart()
	}
	s.feiniuStatus(w, r)
}

// cover passes a cover through. Cover IDs name fixed images, so browsers may keep them.
func (s *Server) cover(w http.ResponseWriter, r *http.Request) {
	if id := r.PathValue("id"); strings.HasPrefix(id, library.LocalCover) {
		s.localCover(w, r, id)
		return
	} else if strings.HasPrefix(id, online.NetCover) {
		s.netCover(w, r, id)
		return
	}
	size := r.URL.Query().Get("size")
	if size != "160" && size != "600" && size != "1024" {
		size = "600"
	}
	var resp *http.Response
	var err error
	if id := r.PathValue("id"); strings.HasPrefix(id, subsonic.CoverPrefix) && s.Subsonic != nil {
		px, _ := strconv.Atoi(size)
		if s.NetCovers != nil {
			ctx, cancel := context.WithTimeout(r.Context(), 20*time.Second)
			defer cancel()
			mime, b, cerr := s.NetCovers.GetOrFetch(ctx, id+"@"+size, func(fctx context.Context) (*http.Response, error) {
				return s.Subsonic.Cover(fctx, id, px)
			})
			if cerr != nil {
				code := http.StatusBadGateway
				if errors.Is(cerr, netcover.ErrNoCover) || errors.Is(cerr, subsonic.ErrAddress) {
					code = http.StatusNotFound
				}
				writeError(w, code, "no_cover", "没有这张封面")
				return
			}
			w.Header().Set("Content-Type", mime)
			w.Header().Set("Cache-Control", "private, max-age=2592000, immutable")
			w.Write(b)
			return
		}
		resp, err = s.Subsonic.Cover(r.Context(), id, px)
	} else {
		resp, err = s.Library.ServerCover(r.Context(), r.PathValue("id"), size)
	}
	if err != nil {
		writeError(w, http.StatusNotFound, "no_cover", "没有这张封面")
		return
	}
	defer resp.Body.Close()
	if resp.StatusCode >= 300 {
		writeError(w, http.StatusNotFound, "no_cover", "没有这张封面")
		return
	}
	ctype, _, _ := strings.Cut(strings.ToLower(strings.TrimSpace(resp.Header.Get("Content-Type"))), ";")
	if ctype == "image/jpg" {
		ctype = "image/jpeg"
	}
	var head []byte
	switch ctype {
	case "image/jpeg", "image/png", "image/webp", "image/avif", "image/gif":
	default:
		// 部分服务端返回 application/octet-stream，按图片文件头魔数兜底识别
		buf := make([]byte, 512)
		n, _ := io.ReadFull(resp.Body, buf)
		if n < 16 {
			writeError(w, http.StatusNotFound, "no_cover", "没有这张封面")
			return
		}
		head = buf[:n]
		detected := http.DetectContentType(head)
		switch detected {
		case "image/jpeg", "image/png", "image/webp", "image/gif":
			ctype = detected
		default:
			writeError(w, http.StatusNotFound, "no_cover", "没有这张封面")
			return
		}
	}
	w.Header().Set("Content-Type", ctype)
	w.Header().Set("Cache-Control", "private, max-age=2592000, immutable")
	if len(head) > 0 {
		io.Copy(w, io.LimitReader(io.MultiReader(bytes.NewReader(head), resp.Body), 8<<20))
		return
	}
	io.Copy(w, io.LimitReader(resp.Body, 8<<20))
}

// localCover serves a cover of the music folder: a song's own picture or its folder's image.
// The ID names a path, not the picture, so browsers check back after a day.
func (s *Server) localCover(w http.ResponseWriter, r *http.Request, id string) {
	size, _ := strconv.Atoi(r.URL.Query().Get("size"))
	if size != 160 && size != 600 && size != 1024 {
		size = 600
	}
	tag, err := s.Library.CoverTag(id, size)
	if err != nil {
		writeError(w, http.StatusNotFound, "no_cover", "没有这张封面")
		return
	}
	w.Header().Set("ETag", `"`+tag+`"`)
	w.Header().Set("Cache-Control", "private, max-age=86400")
	if r.Header.Get("If-None-Match") == `"`+tag+`"` {
		w.WriteHeader(http.StatusNotModified)
		return
	}
	mime, b, err := s.Library.SizedCover(id, size)
	if err != nil {
		writeError(w, http.StatusNotFound, "no_cover", "没有这张封面")
		return
	}
	w.Header().Set("Content-Type", mime)
	w.Write(b)
}

func (s *Server) libraryShelf(w http.ResponseWriter, _ *http.Request) {
	writeJSON(w, http.StatusOK, s.Library.Shelf())
}

func (s *Server) libraryAlbum(w http.ResponseWriter, r *http.Request) {
	a, ts := s.Library.AlbumTracks(r.PathValue("id"))
	if a.ID == "" {
		writeError(w, http.StatusNotFound, "no_album", "曲库里没有这张专辑")
		return
	}
	out := map[string]any{"album": a, "tracks": ts}
	byTitle := r.URL.Query().Get("order") == "title"
	if s.Lists != nil {
		key := lists.AlbumKey(a.ID)
		rules := s.Lists.PlaylistListening(r.Context(), key)
		byTitle = byTitle || rules.ByTitle
		out["listening"], out["random_excluded"] = rules, s.Lists.RandomExcluded(r.Context(), key)
		if rules.Remember {
			if _, es, err := s.Lists.Playlist(r.Context(), key); err == nil {
				out["resume"] = s.Lists.ResumePlaylist(r.Context(), key, es)
			}
		}
	}
	if byTitle {
		library.ByTitle(ts)
	}
	writeJSON(w, http.StatusOK, out)
}

func (s *Server) libraryArtist(w http.ResponseWriter, r *http.Request) {
	writeJSON(w, http.StatusOK, map[string]any{"tracks": s.Library.ArtistTracks(r.URL.Query().Get("name"), math.MaxInt)})
}

func (s *Server) libraryLyrics(w http.ResponseWriter, r *http.Request) {
	s.lyrics(w, r, true)
}

func (s *Server) lyrics(w http.ResponseWriter, r *http.Request, includeTrack bool) {
	id, _ := strconv.ParseInt(r.PathValue("id"), 10, 64)
	t, ok := s.Library.Track(id)
	if !ok {
		writeError(w, http.StatusNotFound, "no_track", "曲库里没有这首歌了")
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 8*time.Second)
	defer cancel()
	text, err := s.trackLyrics(ctx, t)
	if err != nil {
		writeError(w, http.StatusBadGateway, "no_lyrics", "歌词暂时读不到")
		return
	}
	from := ""
	if strings.TrimSpace(text) == "" && s.Fill != nil {
		// The song has none of its own: what a platform has for the same song.
		text, from = s.Fill.Lyrics(ctx, t)
	}
	out := map[string]any{"lyrics": text, "offset_ms": s.offset(r, id), "from": from}
	if includeTrack {
		out["track"] = t
	}
	writeJSON(w, http.StatusOK, out)
}

func (s *Server) trackLyrics(ctx context.Context, t store.TrackRow) (string, error) {
	if text, ok, err := s.Library.RemoteLyrics(ctx, t); ok {
		return text, err
	}
	return s.Library.Lyrics(t.Path)
}

const settingOffset = "lyrics.offset."

// maxOffset bounds how far lyrics can be moved, in ms.
const maxOffset = 60_000

// offset is how much sooner than they say the lines of a song's lyrics come, in ms.
func (s *Server) offset(r *http.Request, id int64) int {
	v, _ := s.Store.Setting(r.Context(), settingOffset+strconv.FormatInt(id, 10))
	n, _ := strconv.Atoi(v)
	return n
}

func (s *Server) lyricsOffset(w http.ResponseWriter, r *http.Request) {
	var req struct {
		OffsetMS int `json:"offset_ms"`
	}
	if !readJSON(w, r, &req) {
		return
	}
	id, _ := strconv.ParseInt(r.PathValue("id"), 10, 64)
	if _, ok := s.Library.Track(id); !ok {
		writeError(w, http.StatusNotFound, "no_track", "曲库里没有这首歌了")
		return
	}
	if req.OffsetMS < -maxOffset || req.OffsetMS > maxOffset {
		writeError(w, http.StatusBadRequest, "bad_offset", "歌词最多提前或延后 60 秒")
		return
	}
	if err := s.Store.SetSetting(r.Context(), settingOffset+strconv.FormatInt(id, 10), strconv.Itoa(req.OffsetMS)); err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]int{"offset_ms": req.OffsetMS})
}
