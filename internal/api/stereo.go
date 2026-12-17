package api

import (
	"context"
	"errors"
	"net/http"
	"strings"
	"time"

	"trackferry/internal/live"
	"trackferry/internal/store"
	"trackferry/internal/stream"
	"trackferry/internal/takeover"
	"trackferry/internal/xiaomi"
)

type stereoPairView struct {
	store.StereoPair
	LeadName      string `json:"lead_name"`
	PeerName      string `json:"peer_name"`
	LeadHardware  string `json:"lead_hardware"`
	PeerHardware  string `json:"peer_hardware"`
	LeadMode      string `json:"lead_mode"`
	PeerMode      string `json:"peer_mode"`
	LeadOnline    bool   `json:"lead_online"`
	PeerOnline    bool   `json:"peer_online"`
	PlayAPIMethod string `json:"play_api_method,omitempty"`
}

func (s *Server) stereoPairs(w http.ResponseWriter, r *http.Request) {
	pairs, err := s.Store.StereoPairs(r.Context())
	if err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	devs, err := s.Store.Devices(r.Context())
	if err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	byID := make(map[string]store.Device, len(devs))
	for _, d := range devs {
		byID[d.DeviceID] = d
	}
	out := make([]stereoPairView, 0, len(pairs))
	for _, p := range pairs {
		out = append(out, buildStereoPairView(p, byID))
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"pairs":        out,
		"stream_ready": s.Stream != nil && s.Stream.Ready() == nil,
	})
}

func (s *Server) stereoSave(w http.ResponseWriter, r *http.Request) {
	var req struct {
		ID           string `json:"id"`
		Name         string `json:"name"`
		LeadDeviceID string `json:"lead_device_id"`
		PeerDeviceID string `json:"peer_device_id"`
		PlayAPI      string `json:"play_api"`
		Verified     bool   `json:"verified"`
	}
	if !readJSON(w, r, &req) {
		return
	}
	req.ID = strings.TrimSpace(req.ID)
	req.Name = strings.TrimSpace(req.Name)
	req.LeadDeviceID = strings.TrimSpace(req.LeadDeviceID)
	req.PeerDeviceID = strings.TrimSpace(req.PeerDeviceID)
	req.PlayAPI = strings.TrimSpace(req.PlayAPI)

	if req.LeadDeviceID == "" || req.PeerDeviceID == "" {
		writeError(w, http.StatusBadRequest, "bad_devices", "请选择两台音箱")
		return
	}
	if req.LeadDeviceID == req.PeerDeviceID {
		writeError(w, http.StatusBadRequest, "same_device", "主推音箱和配对音箱不能是同一台")
		return
	}
	if req.PlayAPI != "" && !xiaomi.ValidPlayAPI(req.PlayAPI) {
		writeError(w, http.StatusBadRequest, "bad_play_api", "推流路线只能是 url、music_type 或 music")
		return
	}
	if req.Verified && !xiaomi.ValidPlayAPI(req.PlayAPI) {
		writeError(w, http.StatusBadRequest, "play_api_required", "确认启用前请先选择实测满意的推流路线")
		return
	}

	lead, err := s.Store.Device(r.Context(), req.LeadDeviceID)
	if errors.Is(err, store.ErrNotFound) {
		writeError(w, http.StatusNotFound, "no_lead_device", "找不到主推音箱")
		return
	}
	if err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	peer, err := s.Store.Device(r.Context(), req.PeerDeviceID)
	if errors.Is(err, store.ErrNotFound) {
		writeError(w, http.StatusNotFound, "no_peer_device", "找不到配对音箱")
		return
	}
	if err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	if !lead.InAccount || !peer.InAccount {
		writeError(w, http.StatusConflict, "device_missing", "所选音箱已不在当前小米账号中")
		return
	}
	if req.Name == "" {
		req.Name = firstNonEmpty(lead.Alias, lead.Name) + " 立体声"
	}

	saved, err := s.Store.SaveStereoPair(r.Context(), store.StereoPair{
		ID:           req.ID,
		Name:         req.Name,
		LeadDeviceID: req.LeadDeviceID,
		PeerDeviceID: req.PeerDeviceID,
		PlayAPI:      req.PlayAPI,
		Verified:     req.Verified,
	}, time.Now())
	if errors.Is(err, store.ErrStereoConflict) {
		writeError(w, http.StatusConflict, "stereo_conflict", "其中一台音箱已经在其他立体声组合中")
		return
	}
	if errors.Is(err, store.ErrNotFound) {
		writeError(w, http.StatusNotFound, "not_found", "找不到这个立体声组合")
		return
	}
	if err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	// 方案 A：用户确认启用立体声组合时，顺手把已放行接管但尚未切到「接管」模式的主/副音箱切为接管，
	// 确保无论喊哪一只都能接管并归并；事后用户仍可随时单机切回观察（观察模式下严格不打断、不静音）。
	if saved.Active() {
		if lead.Mode != store.ModeTakeover && s.takeoverAllowed(lead) {
			if updated, uerr := s.Store.SetDeviceMode(r.Context(), lead.DeviceID, store.ModeTakeover); uerr == nil {
				lead = updated
			}
		}
		if peer.Mode != store.ModeTakeover && s.takeoverAllowed(peer) {
			if updated, uerr := s.Store.SetDeviceMode(r.Context(), peer.DeviceID, store.ModeTakeover); uerr == nil {
				peer = updated
			}
		}
	}
	s.Log.Info("立体声　保存组合", "组合", saved.Name, "主推", firstNonEmpty(lead.Alias, lead.Name),
		"配对", firstNonEmpty(peer.Alias, peer.Name), "推流接口", saved.PlayAPI, "已确认", saved.Verified)
	view := buildStereoPairView(saved, map[string]store.Device{lead.DeviceID: lead, peer.DeviceID: peer})
	writeJSON(w, http.StatusOK, map[string]any{"pair": view})
}

func (s *Server) stereoDelete(w http.ResponseWriter, r *http.Request) {
	id := strings.TrimSpace(r.PathValue("id"))
	if id == "" {
		writeError(w, http.StatusBadRequest, "bad_id", "缺少组合编号")
		return
	}
	if err := s.Store.DeleteStereoPair(r.Context(), id); errors.Is(err, store.ErrNotFound) {
		writeError(w, http.StatusNotFound, "not_found", "找不到这个立体声组合")
		return
	} else if err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	s.Log.Info("立体声　解散组合", "编号", id)
	writeJSON(w, http.StatusOK, map[string]any{"ok": true})
}

// stereoTest 使用精确指定的推流接口向候选主推音箱推送立体声测试音（左→右→双声道）或曲库歌曲，
// 不自动切换路线，也不覆盖单机学习记录，让用户亲耳确认哪条路径能稳定触发双边立体声。
func (s *Server) stereoTest(w http.ResponseWriter, r *http.Request) {
	if s.Engine == nil || s.Stream == nil {
		writeError(w, http.StatusServiceUnavailable, "unavailable", "这个版本没有接管功能")
		return
	}
	var req struct {
		DeviceID     string `json:"device_id"`
		PeerDeviceID string `json:"peer_device_id"`
		PlayAPI      string `json:"play_api"` // url | music_type | music
		Source       string `json:"source"`   // stereo_tone | library
	}
	if !readJSON(w, r, &req) {
		return
	}
	req.DeviceID = strings.TrimSpace(req.DeviceID)
	req.PeerDeviceID = strings.TrimSpace(req.PeerDeviceID)
	req.PlayAPI = strings.TrimSpace(req.PlayAPI)
	if req.Source == "" {
		req.Source = "stereo_tone"
	}
	if req.DeviceID == "" {
		writeError(w, http.StatusBadRequest, "bad_device", "请指定要测试的主推音箱")
		return
	}
	if !xiaomi.ValidPlayAPI(req.PlayAPI) {
		writeError(w, http.StatusBadRequest, "bad_play_api", "推流路线只能是 url、music_type 或 music")
		return
	}
	if req.Source != "stereo_tone" && req.Source != "library" {
		writeError(w, http.StatusBadRequest, "bad_source", "source 只能是 stereo_tone 或 library")
		return
	}
	if s.Xiaomi == nil || !s.Xiaomi.Status().Linked {
		writeError(w, http.StatusConflict, "not_linked", "请先关联小米账号")
		return
	}
	if err := s.Stream.Ready(); err != nil {
		writeError(w, http.StatusConflict, "no_public_url", "请先在「设置 → 取歌地址」确认局域网地址")
		return
	}
	d, err := s.Store.Device(r.Context(), req.DeviceID)
	if errors.Is(err, store.ErrNotFound) {
		writeError(w, http.StatusNotFound, "not_found", "找不到这台音箱")
		return
	}
	if err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	if !d.InAccount {
		writeError(w, http.StatusConflict, "device_missing", "这台音箱已不在当前小米账号中")
		return
	}
	if req.PeerDeviceID != "" && req.PeerDeviceID != d.DeviceID {
		s.Engine.Release(req.PeerDeviceID)
	}

	wantsMP3 := xiaomi.WantsMP3(d.Hardware, d.MP3, d.MP3Off)
	convertedMP3 := false
	var h *stream.Handle
	length := time.Duration(0)
	if req.Source == "stereo_tone" {
		if h, err = s.Stream.StereoToneFor(wantsMP3); err == nil {
			length = h.Duration
		}
	} else {
		openSong := func(rel, label string, dur time.Duration) (*stream.Handle, bool, error) {
			if wantsMP3 {
				ctx, cancel := context.WithTimeout(r.Context(), 90*time.Second)
				mh, merr := s.Stream.SongMP3(ctx, rel, label, dur)
				cancel()
				if merr == nil {
					return mh, true, nil
				}
			}
			sh, serr := s.Stream.Song(rel, label, dur)
			return sh, false, serr
		}
		if s.Library != nil && s.Library.Size() > 0 {
			m, _ := s.Library.Random()
			h, convertedMP3, err = openSong(m.Path, strings.Trim(m.Artist+" - "+m.Title, " -"), time.Duration(m.DurationMS)*time.Millisecond)
		} else {
			var rel string
			if rel, err = s.Stream.RandomFile(); err == nil {
				h, convertedMP3, err = openSong(rel, "", 0)
			}
		}
	}
	if err != nil {
		writeError(w, http.StatusConflict, "no_audio", "准备立体声测试音频失败："+err.Error())
		return
	}

	tr := s.Live.Begin(live.Flow{
		Kind:     "test",
		DeviceID: d.DeviceID,
		Device:   firstNonEmpty(d.Alias, d.Name),
		Said:     "立体声测试 · " + xiaomi.PlayAPIMethod(req.PlayAPI),
	})
	takeover.Follow(h, tr)
	track := takeover.Track{
		URL:       h.URL,
		Label:     h.Label,
		Fetched:   h.Fetched(),
		Restarted: h.Restarted(),
		Duration:  length,
		Length:    h.Duration,
		Lost:      h.Lost,
		Resume:    takeover.RoutedResumer(h, tr, s.Store, d.DeviceID, s.Stream),
		Seekable:  h.Seekable(),
		MP3:       convertedMP3,
	}
	takeover.ApplyTrackRoute(&track, h, d, s.Stream)
	run, err := s.Engine.Start(r.Context(), takeover.Request{
		DeviceID:     d.DeviceID,
		Hardware:     d.Hardware,
		Kind:         "test",
		Trace:        tr,
		Track:        track,
		ForcePlayAPI: req.PlayAPI,
	})
	if err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	s.Log.Info("立体声　开始专项测试", "音箱", d.Name, "推流接口", xiaomi.PlayAPIMethod(req.PlayAPI), "音频", req.Source, "记录", run.ID)
	run.DeviceName = firstNonEmpty(d.Alias, d.Name)
	writeJSON(w, http.StatusAccepted, run)
}

func buildStereoPairView(p store.StereoPair, byID map[string]store.Device) stereoPairView {
	lead := byID[p.LeadDeviceID]
	peer := byID[p.PeerDeviceID]
	v := stereoPairView{
		StereoPair:   p,
		LeadName:     firstNonEmpty(lead.Alias, lead.Name, p.LeadDeviceID),
		PeerName:     firstNonEmpty(peer.Alias, peer.Name, p.PeerDeviceID),
		LeadHardware: lead.Hardware,
		PeerHardware: peer.Hardware,
		LeadMode:     lead.Mode,
		PeerMode:     peer.Mode,
		LeadOnline:   lead.InAccount && strings.EqualFold(lead.Presence, "online"),
		PeerOnline:   peer.InAccount && strings.EqualFold(peer.Presence, "online"),
	}
	if p.PlayAPI != "" {
		v.PlayAPIMethod = xiaomi.PlayAPIMethod(p.PlayAPI)
	}
	return v
}
