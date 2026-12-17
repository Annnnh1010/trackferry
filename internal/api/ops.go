package api

import (
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"net/http"
	"os"
	"path/filepath"
	"regexp"
	"runtime"
	"slices"
	"strconv"
	"strings"
	"time"

	"trackferry/internal/acquire"
	"trackferry/internal/library"
	"trackferry/internal/logx"
	"trackferry/internal/online"
	"trackferry/internal/space"
	"trackferry/internal/store"
	"trackferry/internal/takeover"
	"trackferry/internal/xiaomi"
)

// logsList 返回经过脱敏的最近结构化日志，支持按级别、主题与关键字筛选。
func (s *Server) logsList(w http.ResponseWriter, r *http.Request) {
	if s.LogRing == nil {
		writeJSON(w, http.StatusOK, map[string]any{"entries": []logx.Entry{}, "topics": []string{}})
		return
	}
	q := r.URL.Query()
	limit, _ := strconv.Atoi(q.Get("limit"))
	if limit <= 0 {
		limit = 200
	}
	if limit > 1000 {
		limit = 1000
	}
	entries := s.LogRing.Query(q.Get("level"), q.Get("topic"), q.Get("q"), limit)
	writeJSON(w, http.StatusOK, map[string]any{
		"entries": entries,
		"topics":  s.LogRing.Topics(),
	})
}

// logsStream 以 SSE 推送新产生的脱敏日志条目，供网页日志页实时跟随。
func (s *Server) logsStream(w http.ResponseWriter, r *http.Request) {
	if s.LogRing == nil {
		writeError(w, http.StatusServiceUnavailable, "unavailable", "当前未启用日志流")
		return
	}
	// 外层的状态记录器只提供 Unwrap，直接断言 http.Flusher 会失败。
	rc := http.NewResponseController(w)
	_ = rc.SetReadDeadline(time.Time{})
	w.Header().Set("Content-Type", "text/event-stream")
	w.Header().Set("Cache-Control", "no-store")
	w.Header().Set("X-Accel-Buffering", "no")

	ch, unsub := s.LogRing.Subscribe()
	defer unsub()

	// 每次写之前顺延期限，否则会被服务器的 30 秒写超时掐断。
	send := func(format string, args ...any) bool {
		_ = rc.SetWriteDeadline(time.Now().Add(10 * time.Second))
		_, err := fmt.Fprintf(w, format, args...)
		return err == nil && rc.Flush() == nil
	}
	if !send(": connected\n\n") {
		return
	}

	ping := time.NewTicker(25 * time.Second)
	defer ping.Stop()

	for {
		select {
		case <-r.Context().Done():
			return
		case e, ok := <-ch:
			if !ok {
				return
			}
			b, err := json.Marshal(e)
			if err != nil {
				continue
			}
			if !send("event: log\ndata: %s\n\n", b) {
				return
			}
		case <-ping.C:
			if !send(": ping\n\n") {
				return
			}
		}
	}
}

func shortHash(v string) string {
	if v == "" {
		return ""
	}
	h := sha256.Sum256([]byte(v))
	return hex.EncodeToString(h[:6])
}

// diagnosticsExport 导出不含任何凭据、家庭地址或对话原文的脱敏诊断报告 JSON。
func (s *Server) diagnosticsExport(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	now := time.Now()

	type diagDevice struct {
		Ref              string `json:"ref"`
		Hardware         string `json:"hardware"`
		Model            string `json:"model,omitempty"`
		Presence         string `json:"presence"`
		Mode             string `json:"mode"`
		Hush             string `json:"hush"`
		MP3              bool   `json:"mp3"`
		UsesMusicAPI     bool   `json:"uses_music_api"`
		PlayAPILearned   string `json:"play_api_learned,omitempty"`
		EffectivePlayAPI string `json:"effective_play_api"`
		RoutePin         string `json:"route_pin,omitempty"`
		RouteLearned     string `json:"route_learned,omitempty"`
		CustomCover      bool   `json:"custom_cover"`
		InAccount        bool   `json:"in_account"`
	}
	devs, _ := s.Store.Devices(ctx)
	hwByID := make(map[string]string, len(devs))
	dlist := make([]diagDevice, 0, len(devs))
	for _, d := range devs {
		hwByID[d.DeviceID] = d.Hardware
		primaryAPI, _ := takeover.ResolvePlayAPI(d.Hardware, d.PlayAPILearned)
		dlist = append(dlist, diagDevice{
			Ref:              shortHash(d.DeviceID),
			Hardware:         d.Hardware,
			Model:            d.Model,
			Presence:         d.Presence,
			Mode:             d.Mode,
			Hush:             d.Hush,
			MP3:              xiaomi.WantsMP3(d.Hardware, d.MP3, d.MP3Off),
			UsesMusicAPI:     xiaomi.UsesMusicAPI(d.Hardware),
			PlayAPILearned:   d.PlayAPILearned,
			EffectivePlayAPI: xiaomi.PlayAPIMethod(primaryAPI),
			RoutePin:         d.RoutePin,
			RouteLearned:     d.RouteLearned,
			CustomCover:      d.CoverAudioID != "",
			InAccount:        d.InAccount,
		})
	}

	type diagSubsonic struct {
		ID            string `json:"id"`
		Name          string `json:"name"`
		Source        string `json:"source"`
		Type          string `json:"type,omitempty"`
		ServerVersion string `json:"server_version,omitempty"`
		Keep          bool   `json:"keep"`
		KeepMP3       bool   `json:"keep_mp3"`
		CastMP3       bool   `json:"cast_mp3"`
		HasBadge      bool   `json:"has_badge"`
		PasswordMode  bool   `json:"password_mode"`
	}
	subList := []diagSubsonic{}
	if s.Subsonic != nil {
		for _, sv := range s.Subsonic.Servers() {
			// 严格脱敏：绝不导出 URL、User、Password、Salt、Token。
			subList = append(subList, diagSubsonic{
				ID:            sv.ID,
				Name:          sv.Name,
				Source:        sv.Source,
				Type:          sv.Type,
				ServerVersion: sv.ServerVersion,
				Keep:          sv.Keep,
				KeepMP3:       sv.KeepMP3,
				CastMP3:       sv.CastMP3,
				HasBadge:      sv.Badge != "",
				PasswordMode:  sv.Password,
			})
		}
	}

	type diagStereo struct {
		LeadHardware string `json:"lead_hardware"`
		PeerHardware string `json:"peer_hardware"`
		PlayAPI      string `json:"play_api,omitempty"`
		Verified     bool   `json:"verified"`
	}
	pairs, _ := s.Store.StereoPairs(ctx)
	stereoList := make([]diagStereo, 0, len(pairs))
	for _, p := range pairs {
		stereoList = append(stereoList, diagStereo{
			LeadHardware: hwByID[p.LeadDeviceID],
			PeerHardware: hwByID[p.PeerDeviceID],
			PlayAPI:      p.PlayAPI,
			Verified:     p.Verified,
		})
	}

	var libSummary map[string]any
	if s.Library != nil {
		libSummary = map[string]any{
			"tracks":     s.Library.Size(),
			"server_mp3": s.serverMP3(),
		}
	}

	var logs []logx.Entry
	if s.LogRing != nil {
		logs = s.LogRing.Query("", "", "", 500)
	} else {
		logs = []logx.Entry{}
	}

	streamEndpoints := map[string]any{}
	if s.Stream != nil {
		streamEndpoints["has_both"] = s.Stream.HasBothBases()
		if b := s.Stream.Base(); b != "" {
			streamEndpoints["default"] = takeover.InspectStreamURL(b)
		}
		if b := s.Stream.HomeBase(); b != "" {
			streamEndpoints["home"] = takeover.InspectStreamURL(b)
		}
		if b := s.Stream.AwayBase(); b != "" {
			streamEndpoints["away"] = takeover.InspectStreamURL(b)
		}
	}

	type diagRunStep struct {
		Step   string `json:"step"`
		AtMS   int64  `json:"at_ms"`
		OK     bool   `json:"ok"`
		Detail string `json:"detail,omitempty"`
	}
	type diagRun struct {
		ID         int64         `json:"id"`
		DeviceRef  string        `json:"device_ref"`
		Hardware   string        `json:"hardware,omitempty"`
		Kind       string        `json:"kind"`
		Outcome    string        `json:"outcome"`
		DurationMS int64         `json:"duration_ms,omitempty"`
		Detail     string        `json:"detail,omitempty"`
		Steps      []diagRunStep `json:"steps,omitempty"`
	}
	recentIssues := []diagRun{}
	if runs, rerr := s.Store.Runs(ctx, 20); rerr == nil {
		for _, rn := range runs {
			if rn.Outcome != store.OutcomeDispatched && rn.Outcome != store.OutcomeFailed && rn.Outcome != store.OutcomeFetched {
				continue
			}
			steps := make([]diagRunStep, 0, len(rn.Steps))
			for _, st := range rn.Steps {
				steps = append(steps, diagRunStep{
					Step:   st.Step,
					AtMS:   st.AtMS,
					OK:     st.OK,
					Detail: logx.SanitizeText(st.Detail),
				})
			}
			var dur int64
			if rn.FinishedMS > rn.StartedMS {
				dur = rn.FinishedMS - rn.StartedMS
			}
			recentIssues = append(recentIssues, diagRun{
				ID:         rn.ID,
				DeviceRef:  shortHash(rn.DeviceID),
				Hardware:   hwByID[rn.DeviceID],
				Kind:       rn.Kind,
				Outcome:    rn.Outcome,
				DurationMS: dur,
				Detail:     logx.SanitizeText(rn.Detail),
				Steps:      steps,
			})
			if len(recentIssues) >= 10 {
				break
			}
		}
	}

	report := map[string]any{
		"generated_at": now.UTC().Format(time.RFC3339),
		"notice":       "已自动脱敏：不包含账号密码、令牌、Cookie、Subsonic 地址与用户名、取流令牌、家庭地址及语音对话原文。",
		"runtime": map[string]any{
			"version":    s.Build.Version,
			"commit":     s.Build.Commit,
			"go_version": runtime.Version(),
			"os":         runtime.GOOS,
			"arch":       runtime.GOARCH,
			"packaged":   s.Packaged,
			"ffmpeg":     s.Stream != nil && s.Stream.FFmpeg(),
			"started_at": s.Boot.StartedAt.UTC().Format(time.RFC3339),
		},
		"stream_endpoints":       streamEndpoints,
		"devices":                dlist,
		"stereo_pairs":           stereoList,
		"recent_takeover_issues": recentIssues,
		"library":                libSummary,
		"subsonic":               subList,
		"logs":                   logs,
	}

	filename := fmt.Sprintf("trackferry-diagnostics-%s.json", now.Format("20060102-150405"))
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.Header().Set("Content-Disposition", fmt.Sprintf(`attachment; filename="%s"`, filename))
	w.Header().Set("Cache-Control", "no-store")
	enc := json.NewEncoder(w)
	enc.SetIndent("", "  ")
	_ = enc.Encode(report)
}

const configBackupSchemaVersion = 1

type configBackup struct {
	SchemaVersion int                        `json:"schema_version"`
	ExportedAt    string                     `json:"exported_at"`
	AppVersion    string                     `json:"app_version,omitempty"`
	Notice        string                     `json:"notice,omitempty"`
	Settings      map[string]string          `json:"settings"`
	Devices       []configBackupDevice       `json:"devices"`
	Subsonic      []configBackupSub          `json:"subsonic"`
	Alarms        []configBackupAlarm        `json:"alarms,omitempty"`
	Credentials   map[string]json.RawMessage `json:"credentials,omitempty"`
}

type configBackupSubURLRef struct {
	ID   string `json:"id"`
	Name string `json:"name"`
	URL  string `json:"url"`
}

type configImportOptions struct {
	RestoreCredentials bool              `json:"restore_credentials"`
	SubsonicURLMap     map[string]string `json:"subsonic_url_map,omitempty"`
}

type configImportEnvelope struct {
	Backup  *configBackup       `json:"backup,omitempty"`
	Options configImportOptions `json:"options,omitempty"`
}

// 白名单：允许用户主动勾选迁移的私有凭据文件（不含本机 admin_token / setup_code / tv-key）。
var migratableCredFiles = []struct {
	file  string
	label string
}{
	{"xiaomi.json", "小米账号"},
	{"subsonic.json", "Subsonic 服务器"},
	{"feiniu.json", "飞牛音乐"},
	{"netease.json", "网易云音乐"},
	{"navidrome.json", "Navidrome"},
	{"jellyfin.json", "Jellyfin"},
	{"emby.json", "Emby"},
	{"hooks.json", "事件推送"},
	{"ai-mode.json", "AI 问答"},
}

func credLabel(file string) string {
	for _, it := range migratableCredFiles {
		if it.file == file {
			return it.label
		}
	}
	return file
}

func isAllowedCredFile(file string) bool {
	for _, it := range migratableCredFiles {
		if it.file == file {
			return true
		}
	}
	return false
}

type configBackupDevice struct {
	Name         string `json:"name"`
	Hardware     string `json:"hardware"`
	Mode         string `json:"mode"`
	Hush         string `json:"hush"`
	MP3          bool   `json:"mp3"`
	MP3Off       bool   `json:"mp3_off"`
	CoverAudioID string `json:"cover_audio_id,omitempty"`
}

type configBackupSub struct {
	ID      string `json:"id"`
	Name    string `json:"name"`
	Keep    bool   `json:"keep"`
	KeepMP3 bool   `json:"keep_mp3"`
	CastMP3 bool   `json:"cast_mp3"`
	Badge   string `json:"badge,omitempty"`
}

type configBackupAlarm struct {
	Name          string `json:"name"`
	DeviceName    string `json:"device_name"`
	Hardware      string `json:"hardware,omitempty"`
	Hour          int    `json:"hour"`
	Minute        int    `json:"minute"`
	RepeatKind    string `json:"repeat_kind"`
	WeekdaysMask  int    `json:"weekdays_mask"`
	SourceKind    string `json:"source_kind"`
	SourceRef     string `json:"source_ref"`
	SourceLabel   string `json:"source_label"`
	Shuffle       bool   `json:"shuffle"`
	EndMode       string `json:"end_mode"`
	EndValue      int    `json:"end_value"`
	Volume        int    `json:"volume"`
	RestoreVolume bool   `json:"restore_volume"`
	ConflictMode  string `json:"conflict_mode"`
	FallbackTone  bool   `json:"fallback_tone"`
}

// 能随备份带走的设置：只收用户自己调的偏好，每项都校验取值。播放进度、初始化标记、按本机音箱或歌曲编号
// 记的状态、本机磁盘位置、依赖已连账号的曲库来源顺序都不带——换到另一台机器上它们要么没意义，要么会指错。
var onOff = func(v string) bool { return v == "on" || v == "off" }

var portableSettings = map[string]func(string) bool{
	"library.every_minutes": func(v string) bool {
		n, err := strconv.Atoi(v)
		return err == nil && slices.Contains(library.Minutes, n)
	},
	"library.fill":             onOff,
	"library.folder":           onOff,
	library.SettingFormatMode:  library.ValidFormatMode,
	library.SettingFormatOrder: library.ValidFormatOrderSetting,
	CastMP3Setting:             func(v string) bool { return v == "" || v == "1" },
	"online.quality":           func(v string) bool { return v == string(online.Standard) || v == string(online.High) },
	SettingCache:               func(v string) bool { n, err := strconv.Atoi(v); return err == nil && space.Valid(n) },
	SettingSongs:               onOff,
	takeover.SettingSingle:     onOff,
	takeover.SettingPool:       func(v string) bool { return v == "library" || v == "favorites" },
	takeover.SettingHours:      func(v string) bool { n, err := strconv.Atoi(v); return err == nil && n >= 0 && n <= 24 },
	"acquire.auto_favorite":    onOff,
	"acquire.auto_playlist":    onOff,
	"acquire.auto_scan":        onOff,
	"acquire.embed_tags":       onOff,
	"acquire.embed_cover":      onOff,
	"acquire.embed_lyrics":     onOff,
	"acquire.lrc":              onOff,
	"acquire.save_album_cover": onOff,
	"acquire.layout": func(v string) bool {
		return slices.Contains([]string{acquire.LayoutFlat, acquire.LayoutTitleFirst, acquire.LayoutArtistDir, acquire.LayoutNested, acquire.LayoutTrackNested}, v)
	},
	"acquire.prefer_quality":   func(v string) bool { return v == acquire.QualityLossless || v == acquire.QualityHigh },
	"acquire.duplicate_policy": func(v string) bool { return v == acquire.DuplicateSkip || v == acquire.DuplicateUpgrade },
}

var onlineSourceName = regexp.MustCompile(`^source\.[a-z0-9_-]{1,32}$`)

// portableSetting 报告一项设置能不能随备份导出、导入。
func portableSetting(k, v string) bool {
	if ok, known := portableSettings[k]; known {
		return ok(v)
	}
	return onlineSourceName.MatchString(k) && onOff(v)
}

// configExport 导出配置备份 JSON；支持通过查询参数自主勾选是否包含设置/音箱/Subsonic/闹钟/账号凭据。
func (s *Server) configExport(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	q := r.URL.Query()
	want := func(key string, def bool) bool {
		v := q.Get(key)
		if v == "" {
			return def
		}
		return v == "1" || strings.EqualFold(v, "true")
	}
	incSettings := want("settings", true)
	incDevices := want("devices", true)
	incSubsonic := want("subsonic", true)
	incAlarms := want("alarms", true)
	incCreds := want("credentials", false)

	filtered := map[string]string{}
	if incSettings {
		rawSettings, err := s.Store.AllSettings(ctx)
		if err != nil {
			writeError(w, http.StatusInternalServerError, "internal", err.Error())
			return
		}
		for k, v := range rawSettings {
			if portableSetting(k, v) {
				filtered[k] = v
			}
		}
	}

	devs, _ := s.Store.Devices(ctx)
	devByID := make(map[string]store.Device, len(devs))
	bDevs := []configBackupDevice{}
	for _, d := range devs {
		devByID[d.DeviceID] = d
		if incDevices {
			bDevs = append(bDevs, configBackupDevice{
				Name:         d.Name,
				Hardware:     d.Hardware,
				Mode:         d.Mode,
				Hush:         d.Hush,
				MP3:          d.MP3,
				MP3Off:       d.MP3Off,
				CoverAudioID: d.CoverAudioID,
			})
		}
	}

	bSubs := []configBackupSub{}
	if s.Subsonic != nil {
		for _, sv := range s.Subsonic.Servers() {
			if incSubsonic {
				bSubs = append(bSubs, configBackupSub{
					ID:      sv.ID,
					Name:    sv.Name,
					Keep:    sv.Keep,
					KeepMP3: sv.KeepMP3,
					CastMP3: sv.CastMP3,
					Badge:   sv.Badge,
				})
			}
		}
	}

	bAlarms := []configBackupAlarm{}
	if incAlarms {
		if alarms, err := s.Store.Alarms(ctx); err == nil {
			for _, a := range alarms {
				dev := devByID[a.DeviceID]
				bAlarms = append(bAlarms, configBackupAlarm{
					Name:          a.Name,
					DeviceName:    dev.Name,
					Hardware:      dev.Hardware,
					Hour:          a.Hour,
					Minute:        a.Minute,
					RepeatKind:    a.RepeatKind,
					WeekdaysMask:  a.WeekdaysMask,
					SourceKind:    a.SourceKind,
					SourceRef:     a.SourceRef,
					SourceLabel:   a.SourceLabel,
					Shuffle:       a.Shuffle,
					EndMode:       a.EndMode,
					EndValue:      a.EndValue,
					Volume:        a.Volume,
					RestoreVolume: a.RestoreVolume,
					ConflictMode:  a.ConflictMode,
					FallbackTone:  a.FallbackTone,
				})
			}
		}
	}

	var creds map[string]json.RawMessage
	if incCreds && s.Config.DataDir != "" {
		privDir := filepath.Join(s.Config.DataDir, "private")
		for _, it := range migratableCredFiles {
			b, err := os.ReadFile(filepath.Join(privDir, it.file))
			if err != nil || len(b) == 0 || !json.Valid(b) {
				continue
			}
			if creds == nil {
				creds = make(map[string]json.RawMessage)
			}
			creds[it.file] = json.RawMessage(b)
		}
	}

	notice := "不包含本地音频文件；恢复闹钟后默认处于关闭状态。"
	if len(creds) > 0 {
		notice = "包含已勾选的账号与服务器登录凭据，请妥善保管切勿公开分享；恢复闹钟后默认处于关闭状态。"
	}

	out := configBackup{
		SchemaVersion: configBackupSchemaVersion,
		ExportedAt:    time.Now().UTC().Format(time.RFC3339),
		AppVersion:    s.Build.Version,
		Notice:        notice,
		Settings:      filtered,
		Devices:       bDevs,
		Subsonic:      bSubs,
		Alarms:        bAlarms,
		Credentials:   creds,
	}

	filename := fmt.Sprintf("trackferry-backup-%s.json", time.Now().Format("20060102-150405"))
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.Header().Set("Content-Disposition", fmt.Sprintf(`attachment; filename="%s"`, filename))
	w.Header().Set("Cache-Control", "no-store")
	enc := json.NewEncoder(w)
	enc.SetIndent("", "  ")
	_ = enc.Encode(out)
}

// configImport 校验并导入配置备份，支持 ?dry_run=1 预检、可选恢复凭据与换机路径/Subsonic 地址改写。
func (s *Server) configImport(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	dryRun := r.URL.Query().Get("dry_run") == "1"

	var rawBody json.RawMessage
	dec := json.NewDecoder(http.MaxBytesReader(w, r.Body, 4<<20))
	if err := dec.Decode(&rawBody); err != nil {
		writeError(w, http.StatusBadRequest, "bad_backup", "备份文件格式不对或超过 4 MB："+err.Error())
		return
	}

	var in configBackup
	var opts configImportOptions
	var env configImportEnvelope
	if json.Unmarshal(rawBody, &env) == nil && env.Backup != nil {
		in = *env.Backup
		opts = env.Options
	} else if err := json.Unmarshal(rawBody, &in); err != nil {
		writeError(w, http.StatusBadRequest, "bad_backup", "备份文件格式不对："+err.Error())
		return
	}
	if in.SchemaVersion != configBackupSchemaVersion {
		writeError(w, http.StatusBadRequest, "bad_version", fmt.Sprintf("不支持的备份版本：%d", in.SchemaVersion))
		return
	}

	// 只收白名单里取值合法的设置，其余跳过并告诉用户
	safeSettings := make(map[string]string, len(in.Settings))
	skippedSettings := []string{}
	for k, v := range in.Settings {
		if portableSetting(k, v) {
			safeSettings[k] = v
		} else {
			skippedSettings = append(skippedSettings, k)
		}
	}
	slices.Sort(skippedSettings)

	// 校验设备字段
	for _, bd := range in.Devices {
		if bd.Mode != "" && bd.Mode != store.ModeOff && bd.Mode != store.ModeObserve && bd.Mode != store.ModeTakeover {
			writeError(w, http.StatusBadRequest, "bad_device_mode", "备份中包含无效的音箱模式："+bd.Mode)
			return
		}
		if len(bd.CoverAudioID) > 32 {
			writeError(w, http.StatusBadRequest, "bad_cover_audio_id", "备份中包含无效的默认封面编号")
			return
		}
		for _, ch := range bd.CoverAudioID {
			if ch < '0' || ch > '9' {
				writeError(w, http.StatusBadRequest, "bad_cover_audio_id", "备份中包含非数字的默认封面编号")
				return
			}
		}
	}

	// 匹配现有设备
	curDevs, err := s.Store.Devices(ctx)
	if err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	matchDevice := func(name, hardware string) (store.Device, bool) {
		for _, d := range curDevs {
			if d.Name == name && (hardware == "" || strings.EqualFold(d.Hardware, hardware)) {
				return d, true
			}
		}
		for _, d := range curDevs {
			if d.Name == name {
				return d, true
			}
		}
		return store.Device{}, false
	}

	appliedDevices := []string{}
	skippedDevices := []string{}
	type devPatch struct {
		id     string
		mode   string
		hush   string
		mp3    bool
		mp3Off bool
		cover  string
	}
	var devPatches []devPatch
	for _, bd := range in.Devices {
		d, ok := matchDevice(bd.Name, bd.Hardware)
		if !ok {
			skippedDevices = append(skippedDevices, bd.Name)
			continue
		}
		mode := bd.Mode
		if mode == store.ModeTakeover && !s.takeoverAllowed(d) {
			mode = store.ModeObserve
		}
		devPatches = append(devPatches, devPatch{
			id: d.DeviceID, mode: mode, hush: bd.Hush, mp3: bd.MP3, mp3Off: bd.MP3Off, cover: bd.CoverAudioID,
		})
		appliedDevices = append(appliedDevices, d.Name)
	}

	// 匹配现有 Subsonic 服务器（只恢复非凭据偏好）
	appliedSub := []string{}
	pendingSub := []string{}
	type subPatch struct {
		id      string
		keep    bool
		keepMP3 bool
		castMP3 bool
		badge   string
	}
	var subPatches []subPatch
	if len(in.Subsonic) > 0 {
		var curSubs []struct{ id, name string }
		if s.Subsonic != nil {
			for _, sv := range s.Subsonic.Servers() {
				curSubs = append(curSubs, struct{ id, name string }{sv.ID, sv.Name})
			}
		}
		findSub := func(id, name string) (string, bool) {
			for _, cs := range curSubs {
				if id != "" && cs.id == id {
					return cs.id, true
				}
			}
			for _, cs := range curSubs {
				if name != "" && cs.name == name {
					return cs.id, true
				}
			}
			return "", false
		}
		for _, bs := range in.Subsonic {
			if sid, ok := findSub(bs.ID, bs.Name); ok {
				subPatches = append(subPatches, subPatch{id: sid, keep: bs.Keep, keepMP3: bs.KeepMP3, castMP3: bs.CastMP3, badge: bs.Badge})
				appliedSub = append(appliedSub, firstNonEmpty(bs.Name, bs.ID))
			} else {
				pendingSub = append(pendingSub, firstNonEmpty(bs.Name, bs.ID))
			}
		}
	}

	// 校验闹钟（导入时全部默认关闭，并按 音箱+名称+时间 去重避免重复导入复制）
	existingAlarms, _ := s.Store.Alarms(ctx)
	findExistingAlarm := func(devID, name string, hour, minute int) (int64, bool) {
		for _, ea := range existingAlarms {
			if ea.DeviceID == devID && ea.Name == name && ea.Hour == hour && ea.Minute == minute {
				return ea.ID, true
			}
		}
		return 0, false
	}
	importedAlarms := []string{}
	skippedAlarms := []string{}
	var toCreateAlarms []store.Alarm
	var toUpdateAlarms []store.Alarm
	for _, ba := range in.Alarms {
		label := firstNonEmpty(strings.TrimSpace(ba.Name), "未命名闹钟")
		d, ok := matchDevice(ba.DeviceName, ba.Hardware)
		if !ok {
			skippedAlarms = append(skippedAlarms, label+"（找不到音箱）")
			continue
		}
		a := store.Alarm{
			Name:          ba.Name,
			Enabled:       false, // 安全起见，导入后默认关闭
			DeviceID:      d.DeviceID,
			Hour:          ba.Hour,
			Minute:        ba.Minute,
			RepeatKind:    ba.RepeatKind,
			WeekdaysMask:  ba.WeekdaysMask,
			SourceKind:    ba.SourceKind,
			SourceRef:     ba.SourceRef,
			SourceLabel:   ba.SourceLabel,
			Shuffle:       ba.Shuffle,
			EndMode:       ba.EndMode,
			EndValue:      ba.EndValue,
			Volume:        ba.Volume,
			RestoreVolume: ba.RestoreVolume,
			ConflictMode:  ba.ConflictMode,
			FallbackTone:  ba.FallbackTone,
		}
		if _, msg := normalizeAlarm(&a); msg != "" {
			skippedAlarms = append(skippedAlarms, label+"（"+msg+"）")
			continue
		}
		name := a.Name
		if existID, found := findExistingAlarm(d.DeviceID, name, ba.Hour, ba.Minute); found {
			a.ID = existID
			toUpdateAlarms = append(toUpdateAlarms, a)
		} else {
			toCreateAlarms = append(toCreateAlarms, a)
		}
		importedAlarms = append(importedAlarms, name)
	}

	// 识别备份内包含的可迁移凭据
	credItems := []string{}
	for _, it := range migratableCredFiles {
		if b, ok := in.Credentials[it.file]; ok && len(b) > 0 && json.Valid(b) {
			credItems = append(credItems, it.label)
		}
	}
	restoredCreds := []string{}

	if !dryRun {
		if err := s.Store.SetSettings(ctx, safeSettings); err != nil {
			writeError(w, http.StatusInternalServerError, "internal", "写入设置失败："+err.Error())
			return
		}
		if s.Library != nil {
			s.Library.SetFormatPrefs(library.LoadFormatPrefs(ctx, s.Store))
		}
		for _, dp := range devPatches {
			if dp.mode != "" {
				_, _ = s.Store.SetDeviceMode(ctx, dp.id, dp.mode)
			}
			_ = s.Store.SetDeviceHush(ctx, dp.id, dp.hush)
			if dp.mp3 {
				_ = s.Store.SetDeviceMP3(ctx, dp.id, true)
			} else if dp.mp3Off {
				_ = s.Store.SetDeviceMP3(ctx, dp.id, false)
			}
			_ = s.Store.SetDeviceCoverAudioID(ctx, dp.id, dp.cover)
		}
		if s.Subsonic != nil {
			for _, sp := range subPatches {
				keep, keepMP3, castMP3 := sp.keep, sp.keepMP3, sp.castMP3
				_, _ = s.Subsonic.SetAudioPrefs(sp.id, &keep, &keepMP3, &castMP3)
				if sp.badge != "" {
					_, _ = s.Subsonic.SetBadge(sp.id, sp.badge)
				}
			}
		}
		for _, a := range toCreateAlarms {
			_, _ = s.Store.CreateAlarm(ctx, a, time.Now())
		}
		for _, a := range toUpdateAlarms {
			_, _ = s.Store.UpdateAlarm(ctx, a, time.Now())
		}
		// 若用户主动选择恢复凭据，按白名单原子写回 data/private/，并应用 Subsonic 新地址映射
		if opts.RestoreCredentials && len(in.Credentials) > 0 && s.Config.DataDir != "" {
			privDir := filepath.Join(s.Config.DataDir, "private")
			_ = os.MkdirAll(privDir, 0o700)
			for file, raw := range in.Credentials {
				if !isAllowedCredFile(file) || len(raw) == 0 || !json.Valid(raw) {
					continue
				}
				data := []byte(raw)
				if file == "subsonic.json" && len(opts.SubsonicURLMap) > 0 {
					data = rewriteSubsonicURLs(data, opts.SubsonicURLMap)
				}
				tmpPath := filepath.Join(privDir, file+".tmp")
				dstPath := filepath.Join(privDir, file)
				if os.WriteFile(tmpPath, data, 0o600) == nil && os.Rename(tmpPath, dstPath) == nil {
					restoredCreds = append(restoredCreds, credLabel(file))
				} else {
					_ = os.Remove(tmpPath)
				}
			}
		}
		s.Log.Info("配置　已导入备份", "设置数", len(safeSettings), "音箱数", len(appliedDevices), "Subsonic数", len(appliedSub), "闹钟数", len(importedAlarms), "凭据数", len(restoredCreds))
	}

	// Subsonic 地址只在备份带了凭据时才有，从凭据里读出来供换地址
	subURLs := subsonicURLsOf(in.Credentials["subsonic.json"])

	writeJSON(w, http.StatusOK, map[string]any{
		"dry_run":             dryRun,
		"applied_settings":    len(safeSettings),
		"skipped_settings":    skippedSettings,
		"applied_devices":     appliedDevices,
		"skipped_devices":     skippedDevices,
		"applied_subsonic":    appliedSub,
		"pending_subsonic":    pendingSub,
		"imported_alarms":     importedAlarms,
		"skipped_alarms":      skippedAlarms,
		"has_credentials":     len(credItems) > 0,
		"credential_items":    credItems,
		"restored_creds":      restoredCreds,
		"restart_recommended": !dryRun && (len(restoredCreds) > 0 || len(safeSettings) > 0),
		"subsonic_urls":       subURLs,
	})
}

// subsonicURLsOf 从备份里的 Subsonic 凭据读出每台服务器的地址。
func subsonicURLsOf(raw json.RawMessage) []configBackupSubURLRef {
	var list []struct {
		ID   string `json:"id"`
		Name string `json:"name"`
		URL  string `json:"url"`
	}
	out := []configBackupSubURLRef{}
	if len(raw) == 0 || json.Unmarshal(raw, &list) != nil {
		return out
	}
	for _, it := range list {
		if it.ID != "" && it.URL != "" {
			out = append(out, configBackupSubURLRef{ID: it.ID, Name: it.Name, URL: it.URL})
		}
	}
	return out
}

func rewriteSubsonicURLs(raw []byte, urlMap map[string]string) []byte {
	var list []map[string]any
	if json.Unmarshal(raw, &list) != nil {
		return raw
	}
	changed := false
	for _, item := range list {
		id, _ := item["id"].(string)
		if next := strings.TrimSpace(urlMap[id]); next != "" {
			item["url"] = next
			changed = true
		}
	}
	if !changed {
		return raw
	}
	b, err := json.MarshalIndent(list, "", "  ")
	if err != nil {
		return raw
	}
	return b
}
