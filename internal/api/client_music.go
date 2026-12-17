package api

import (
	"context"
	"net/http"
	"strconv"
	"strings"
	"time"

	"trackferry/internal/lists"
	"trackferry/internal/takeover"
	"trackferry/internal/tv"
)

// clientSearch 复用曲库搜索（可选聚合线上搜索），返回脱敏曲目、歌手与专辑。
func (s *Server) clientSearch(w http.ResponseWriter, r *http.Request) {
	if s.Library == nil {
		writeError(w, http.StatusServiceUnavailable, "no_library", "曲库服务暂不可用")
		return
	}
	q := strings.TrimSpace(r.URL.Query().Get("q"))
	if len([]rune(q)) > 100 {
		writeError(w, http.StatusBadRequest, "too_long", "搜索词太长了")
		return
	}
	scope := strings.ToLower(strings.TrimSpace(r.URL.Query().Get("scope")))
	if scope == "" {
		scope = "library"
	}
	resp := map[string]any{}
	if scope == "library" || scope == "all" {
		matches := s.Library.Find(q, 200)
		tracks := make([]clientTrack, 0, len(matches))
		for _, m := range matches {
			tracks = append(tracks, clientTrackFrom(m.TrackRow))
		}
		artists, albums := s.Library.FindNamed(q, 60)
		resp["tracks"] = tracks
		resp["artists"] = artists
		resp["albums"] = albums
	}
	if (scope == "online" || scope == "all") && s.Router != nil && s.Router.Online != nil && q != "" {
		ctx, cancel := context.WithTimeout(r.Context(), 12*time.Second)
		defer cancel()
		cands, _ := s.Router.Online.Search(ctx, q)
		resp["online"] = cands
	}
	writeJSON(w, http.StatusOK, resp)
}

// clientLyrics 查询曲库曲目或线上曲目的歌词（?track=<id> 或 ?online=<key>）。
func (s *Server) clientLyrics(w http.ResponseWriter, r *http.Request) {
	q := r.URL.Query()
	if key := strings.TrimSpace(q.Get("online")); key != "" {
		if s.Router == nil {
			writeError(w, http.StatusNotFound, "no_lyrics", "歌词服务暂不可用")
			return
		}
		if q.Get("key") == "" {
			r2 := r.Clone(r.Context())
			qv := r2.URL.Query()
			qv.Set("key", key)
			r2.URL.RawQuery = qv.Encode()
			r = r2
		}
		s.onlineLyrics(w, r)
		return
	}
	trackID := strings.TrimSpace(q.Get("track"))
	if trackID == "" {
		trackID = strings.TrimSpace(q.Get("track_id"))
	}
	if trackID == "" {
		writeError(w, http.StatusBadRequest, "bad_request", "请提供 track 或 online 参数")
		return
	}
	if s.Library == nil {
		writeError(w, http.StatusServiceUnavailable, "no_library", "曲库服务暂不可用")
		return
	}
	r.SetPathValue("id", trackID)
	s.lyrics(w, r, false)
}

func (s *Server) clientTrackLyrics(w http.ResponseWriter, r *http.Request) {
	if s.Library == nil {
		writeError(w, http.StatusServiceUnavailable, "no_library", "曲库服务暂不可用")
		return
	}
	s.lyrics(w, r, false)
}

// clientLyricsOffset 更新曲目歌词偏移（{"track_id": 123, "offset_ms": 300}）。
func (s *Server) clientLyricsOffset(w http.ResponseWriter, r *http.Request) {
	if s.Library == nil {
		writeError(w, http.StatusServiceUnavailable, "no_library", "曲库服务暂不可用")
		return
	}
	var req struct {
		TrackID  int64 `json:"track_id"`
		OffsetMS int   `json:"offset_ms"`
	}
	if !readJSON(w, r, &req) {
		return
	}
	if req.TrackID <= 0 {
		writeError(w, http.StatusBadRequest, "bad_track", "缺少有效的 track_id")
		return
	}
	if _, ok := s.Library.Track(req.TrackID); !ok {
		writeError(w, http.StatusNotFound, "no_track", "曲库里没有这首歌了")
		return
	}
	if req.OffsetMS < -maxOffset || req.OffsetMS > maxOffset {
		writeError(w, http.StatusBadRequest, "bad_offset", "歌词最多提前或延后 60 秒")
		return
	}
	if err := s.Store.SetSetting(r.Context(), settingOffset+strconv.FormatInt(req.TrackID, 10), strconv.Itoa(req.OffsetMS)); err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"track_id": req.TrackID, "offset_ms": req.OffsetMS})
}

func (s *Server) clientTrackLyricsOffset(w http.ResponseWriter, r *http.Request) {
	if s.Library == nil {
		writeError(w, http.StatusServiceUnavailable, "no_library", "曲库服务暂不可用")
		return
	}
	s.lyricsOffset(w, r)
}

// clientFavorites 复用现有收藏列表逻辑。
func (s *Server) clientFavorites(w http.ResponseWriter, r *http.Request) {
	if s.Library == nil {
		writeError(w, http.StatusServiceUnavailable, "no_library", "曲库服务暂不可用")
		return
	}
	s.libraryFavorites(w, r)
}

func (s *Server) clientFavoriteAdd(w http.ResponseWriter, r *http.Request) {
	s.clientFavoriteToggle(w, r, true)
}

func (s *Server) clientFavoriteRemove(w http.ResponseWriter, r *http.Request) {
	s.clientFavoriteToggle(w, r, false)
}

func (s *Server) clientFavoriteToggle(w http.ResponseWriter, r *http.Request, on bool) {
	if s.Library == nil {
		writeError(w, http.StatusServiceUnavailable, "no_library", "曲库服务暂不可用")
		return
	}
	var req struct {
		TrackID int64    `json:"track_id"`
		Online  string   `json:"online"`
		Title   string   `json:"title"`
		Artist  string   `json:"artist"`
		Targets []string `json:"targets"`
	}
	if r.Body != nil && r.ContentLength != 0 {
		if !readJSON(w, r, &req) {
			return
		}
	}
	if req.TrackID == 0 {
		if raw := strings.TrimSpace(r.URL.Query().Get("track_id")); raw != "" {
			req.TrackID, _ = strconv.ParseInt(raw, 10, 64)
		}
	}
	if req.Online == "" {
		req.Online = strings.TrimSpace(r.URL.Query().Get("online"))
	}
	if req.TrackID <= 0 && req.Online == "" {
		writeError(w, http.StatusBadRequest, "bad_request", "请提供 track_id 或 online")
		return
	}
	if len(req.Targets) > 5 {
		writeError(w, http.StatusBadRequest, "bad_targets", "收藏位置过多")
		return
	}
	if req.Online != "" {
		if !s.hasLists(w) {
			return
		}
		s.writeFavorites(w, r, lists.Song{Key: req.Online, Title: req.Title, Artist: req.Artist}, on, req.Targets)
		return
	}
	t, ok := s.Library.Track(req.TrackID)
	if !ok {
		writeError(w, http.StatusNotFound, "no_track", "曲库里没有这首歌了")
		return
	}
	if s.Lists != nil {
		s.writeFavorites(w, r, lists.Song{Track: t.ID}, on, req.Targets)
		return
	}
	if _, err := s.Library.SetFavorite(r.Context(), t.ID, on); err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"track_id": t.ID, "favorite": on})
}

func (s *Server) clientPlaylists(w http.ResponseWriter, r *http.Request) {
	if s.Library == nil {
		writeError(w, http.StatusServiceUnavailable, "no_library", "曲库服务暂不可用")
		return
	}
	s.libraryPlaylists(w, r)
}

func (s *Server) clientPlaylistDetail(w http.ResponseWriter, r *http.Request) {
	if !s.hasLists(w) {
		return
	}
	s.writeListDetail(w, r, true)
}

func (s *Server) clientPlaylistProgress(w http.ResponseWriter, r *http.Request) {
	if !s.hasLists(w) {
		return
	}
	s.playlistProgress(w, r)
}

func (s *Server) clientCharts(w http.ResponseWriter, r *http.Request) {
	if !s.hasLists(w) {
		return
	}
	s.charts(w, r)
}

func (s *Server) clientChartsOf(w http.ResponseWriter, r *http.Request) {
	if !s.hasLists(w) {
		return
	}
	s.chartsOf(w, r)
}

func (s *Server) clientChartDetail(w http.ResponseWriter, r *http.Request) {
	if !s.hasLists(w) {
		return
	}
	s.tvChart(w, r)
}

func (s *Server) clientComments(w http.ResponseWriter, r *http.Request) {
	if s.Comments == nil {
		writeJSON(w, http.StatusOK, map[string]any{"on": false, "items": []any{}, "total": 0})
		return
	}
	s.songComments(w, r)
}

// clientOutputItem 是面向客户端统一的远程输出目标（小爱音箱 / 电视 / 投屏）。
type clientOutputItem struct {
	ID              string `json:"id"`
	Type            string `json:"type"` // speaker | tv
	Kind            string `json:"kind,omitempty"`
	Name            string `json:"name"`
	Online          bool   `json:"online"`
	Mode            string `json:"mode,omitempty"`
	TakeoverAllowed bool   `json:"takeover_allowed,omitempty"`
	Playing         bool   `json:"playing,omitempty"`
	CurrentTitle    string `json:"current_title,omitempty"`
	CurrentArtist   string `json:"current_artist,omitempty"`
}

// clientOutputs 返回当前可用的小爱音箱与电视/投屏输出设备列表。
func (s *Server) clientOutputs(w http.ResponseWriter, r *http.Request) {
	if p, ok := principalFromContext(r.Context()); ok && p.IsLocalPlayer() {
		writeJSON(w, http.StatusOK, map[string]any{
			"speakers": []any{},
			"tvs":      []any{},
			"now_ms":   time.Now().UnixMilli(),
		})
		return
	}
	speakers := []clientOutputItem{}
	if devs, err := s.Store.Devices(r.Context()); err == nil {
		for _, d := range devs {
			if !d.InAccount {
				continue
			}
			item := clientOutputItem{
				ID:              d.DeviceID,
				Type:            "speaker",
				Kind:            d.Hardware,
				Name:            firstNonEmpty(d.Alias, d.Name),
				Online:          d.Presence != "offline",
				Mode:            d.Mode,
				TakeoverAllowed: s.takeoverAllowed(d),
			}
			if s.Live != nil {
				if f, run, ok := s.speakerPlayback(d.DeviceID, 0); ok && f.Player != nil && f.Player.Phase == "playing" {
					item.Playing = true
					if run.Song != nil {
						item.CurrentTitle = run.Song.Title
						item.CurrentArtist = run.Song.Artist
					}
				}
			}
			speakers = append(speakers, item)
		}
	}

	tvs := []clientOutputItem{}
	if s.Remote != nil {
		if s.TV != nil {
			if list, err := s.Store.TVs(r.Context()); err == nil {
				for _, d := range list {
					p, online := s.Remote.State(d.ID, false)
					tvs = append(tvs, clientOutputItem{
						ID:            d.ID,
						Type:          "tv",
						Kind:          "tv",
						Name:          d.Name,
						Online:        online,
						Playing:       p.Phase == "playing",
						CurrentTitle:  p.Current.Title,
						CurrentArtist: p.Current.Artist,
					})
				}
			}
		}
		if s.Cast != nil {
			for _, d := range s.Cast.On() {
				p, online := s.Remote.State(d.ID, false)
				tvs = append(tvs, clientOutputItem{
					ID:            d.ID,
					Type:          "tv",
					Kind:          d.Kind,
					Name:          d.Name,
					Online:        online,
					Playing:       p.Phase == "playing",
					CurrentTitle:  p.Current.Title,
					CurrentArtist: p.Current.Artist,
				})
			}
		}
	}

	writeJSON(w, http.StatusOK, map[string]any{
		"speakers": speakers,
		"tvs":      tvs,
		"now_ms":   time.Now().UnixMilli(),
	})
}

func (s *Server) clientTVSnapshot(w http.ResponseWriter, r *http.Request) {
	if s.Remote == nil {
		writeError(w, http.StatusServiceUnavailable, "no_tv", "电视遥控服务未启用")
		return
	}
	s.tvSnapshot(w, r)
}

func (s *Server) clientTVCommand(w http.ResponseWriter, r *http.Request) {
	if s.Remote == nil {
		writeError(w, http.StatusServiceUnavailable, "no_tv", "电视遥控服务未启用")
		return
	}
	s.tvCommand(w, r)
}

// clientHandoff 统一的播放接力入口，将当前客户端队列与进度接力到小爱音箱或电视。
func (s *Server) clientHandoff(w http.ResponseWriter, r *http.Request) {
	var req struct {
		TargetType string   `json:"target_type"` // speaker | tv
		TargetID   string   `json:"target_id"`
		Wait       bool     `json:"wait_for_confirmation"`
		TrackIDs   []int64  `json:"track_ids"`
		Items      []tv.Ref `json:"items"`
		Index      int      `json:"index"`
		PositionMS int64    `json:"position_ms"`
		Drift      *bool    `json:"drift"`
		Mode       string   `json:"mode"`
		List       string   `json:"list"`
		PlaylistID string   `json:"playlist_id"`
		SessionMS  int64    `json:"session_ms"`
	}
	if !tvJSON(w, r, &req) {
		return
	}
	targetType := strings.ToLower(strings.TrimSpace(req.TargetType))
	targetID := strings.TrimSpace(req.TargetID)
	if targetID == "" || (targetType != "speaker" && targetType != "tv") {
		writeError(w, http.StatusBadRequest, "bad_target", "target_type 必须为 speaker 或 tv，且需指定 target_id")
		return
	}

	refs := req.Items
	if len(refs) == 0 && len(req.TrackIDs) > 0 {
		refs = make([]tv.Ref, 0, len(req.TrackIDs))
		for _, id := range req.TrackIDs {
			refs = append(refs, tv.Ref{ID: id})
		}
	}
	if len(refs) == 0 || req.Index < 0 || req.Index >= len(refs) || len(refs) > tv.MaxQueue || req.PositionMS < 0 ||
		req.PositionMS > (7*24*time.Hour).Milliseconds() || len(req.List) > 300 || len(req.PlaylistID) > 512 ||
		req.Mode != "" && req.Mode != takeover.ModeLoop && req.Mode != takeover.ModeShuffle && req.Mode != takeover.ModeOne && req.Mode != takeover.ModeOrder {
		writeError(w, http.StatusBadRequest, "bad_queue", "接力队列或进度无效")
		return
	}
	for _, ref := range refs {
		if ref.ID < 0 || (ref.ID > 0) == (ref.Online != "") || len(ref.Online) > 512 || len(ref.Title) > 300 || len(ref.Artist) > 300 {
			writeError(w, http.StatusBadRequest, "bad_queue", "接力曲目无效")
			return
		}
	}

	if targetType == "tv" {
		if s.Remote == nil {
			writeError(w, http.StatusServiceUnavailable, "no_tv", "电视遥控服务未启用")
			return
		}
		drift := len(refs) == 1
		if req.Drift != nil {
			drift = *req.Drift
		}
		cmd := tv.Command{
			Action:     "load",
			Items:      refs,
			Index:      req.Index,
			Position:   req.PositionMS,
			Drift:      &drift,
			Mode:       req.Mode,
			List:       req.List,
			PlaylistID: req.PlaylistID,
			SessionMS:  req.SessionMS,
		}
		if !s.requireHomeControl(w, r) {
			return
		}
		st, err := s.Remote.Submit(targetID, cmd)
		if err != nil {
			writeError(w, http.StatusConflict, "tv_offline", err.Error())
			return
		}
		if req.Wait {
			s.confirmTVHandoff(w, r, targetID, st.ID)
			return
		}
		writeJSON(w, http.StatusAccepted, map[string]any{"target_type": "tv", "target_id": targetID, "command": st})
		return
	}

	// speaker 接力
	if s.Dispatcher == nil || s.Engine == nil || req.Wait && s.Live == nil {
		writeError(w, http.StatusServiceUnavailable, "no_speaker", "音箱接力服务未启用")
		return
	}
	d, err := s.Store.Device(r.Context(), targetID)
	if err != nil {
		writeError(w, http.StatusNotFound, "no_device", "没有这台音箱")
		return
	}
	items := make([]takeover.Item, 0, len(refs))
	for _, ref := range refs {
		if ref.ID > 0 && s.Library != nil {
			if _, ok := s.Library.Track(ref.ID); !ok {
				writeError(w, http.StatusNotFound, "no_track", "队列中有曲目已离开曲库")
				return
			}
		}
		items = append(items, takeover.Item{ID: ref.ID, Online: ref.Online, Title: ref.Title, Artist: ref.Artist})
	}
	drift := len(items) == 1
	if req.Drift != nil {
		drift = *req.Drift
	}
	if !s.requireHomeControl(w, r) {
		return
	}
	had := s.Dispatcher.By(d.DeviceID)
	run, err := s.Dispatcher.ReceiveContinuation(r.Context(), d, items, req.Index, time.Duration(req.PositionMS)*time.Millisecond,
		takeover.Continuation{Drift: drift, Mode: req.Mode, List: req.List, PlaylistID: req.PlaylistID, SessionMS: req.SessionMS})
	if err != nil {
		writeError(w, http.StatusConflict, "cannot_handoff", err.Error())
		return
	}
	if req.Wait {
		s.confirmSpeakerHandoff(w, r, d, run, s.who(r), had)
		return
	}
	if dev, ok := clientDeviceFromContext(r.Context()); ok && dev.Name != "" {
		s.Dispatcher.Tag(d.DeviceID, dev.Name)
	}
	writeJSON(w, http.StatusAccepted, map[string]any{"target_type": "speaker", "target_id": d.DeviceID, "run_id": run.ID})
}

func (s *Server) confirmTVHandoff(w http.ResponseWriter, r *http.Request, target, command string) {
	defer s.Remote.Cancel(target, command)
	ctx, cancel := context.WithTimeout(r.Context(), tv.CommandFor)
	defer cancel()
	tick := time.NewTicker(200 * time.Millisecond)
	defer tick.Stop()
	for {
		status := s.Remote.Status(target, command)
		if status.State == "done" {
			if !s.requireHomeControl(w, r) {
				return
			}
			writeJSON(w, http.StatusOK, map[string]any{"confirmed": true, "target_id": target, "command": status})
			return
		}
		if status.State != "pending" {
			message := status.Message
			if message == "" {
				message = "电视未确认接力，原设备继续播放"
			}
			writeError(w, http.StatusConflict, "unconfirmed", message)
			return
		}
		select {
		case <-ctx.Done():
			writeError(w, http.StatusGatewayTimeout, "unconfirmed", "电视未及时确认接力，原设备继续播放")
			return
		case <-tick.C:
		}
	}
}
