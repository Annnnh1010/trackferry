// Package acquire 负责将 Subsonic 服务器检索到的曲目下载落盘至自建曲库目录，
// 按用户策略内嵌元数据、高清封面与同步双语歌词，触发目标曲库服务器增量扫描，并在入库后回写收藏与远端歌单。
package acquire

import (
	"cmp"
	"context"
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"io/fs"
	"log/slog"
	"os"
	"path/filepath"
	"slices"
	"strconv"
	"strings"
	"sync"
	"time"
	"unicode"

	"trackferry/internal/audio"
	"trackferry/internal/cache"
	"trackferry/internal/fscheck"
	"trackferry/internal/library"
	"trackferry/internal/names"
	"trackferry/internal/online"
	"trackferry/internal/store"
	"trackferry/internal/subsonic"
)

// 存储于 settings 表的配置键。
const (
	settingAutoFavorite    = "acquire.auto_favorite"
	settingAutoPlaylist    = "acquire.auto_playlist"
	settingAutoScan        = "acquire.auto_scan"
	settingSubdir          = "acquire.subdir"
	settingPlace           = "acquire.place"
	settingLayout          = "acquire.layout"
	settingPreferQuality   = "acquire.prefer_quality"
	settingDuplicatePolicy = "acquire.duplicate_policy"
	settingEmbedTags       = "acquire.embed_tags"
	settingEmbedCover      = "acquire.embed_cover"
	settingEmbedLyrics     = "acquire.embed_lyrics"
	settingLRC             = "acquire.lrc"
	settingSaveAlbumCover  = "acquire.save_album_cover"

	LayoutFlat        = "flat"         // 歌手 - 歌名.ext
	LayoutTitleFirst  = "title_first"  // 歌名 - 歌手.ext
	LayoutArtistDir   = "artist_dir"   // 歌手/歌手 - 歌名.ext
	LayoutNested      = "nested"       // 歌手/专辑/歌手 - 歌名.ext
	LayoutTrackNested = "track_nested" // 歌手/专辑/01 - 歌名.ext

	QualityLossless = "lossless" // 无损原文件优先（FLAC/WAV/ALAC）
	QualityHigh     = "high"     // 高品质 MP3（320 kbps）优先

	DuplicateSkip    = "skip"    // 曲库已有同名同歌手曲目时跳过下载
	DuplicateUpgrade = "upgrade" // 曲库仅有损版本且开启无损优先时下载升级

	maxAudioBytes = 350 << 20
	maxTasksKept  = 160
)

// 任务状态常量。
const (
	StatusQueued      = "queued"
	StatusDownloading = "downloading"
	StatusTagging     = "tagging"
	StatusScanning    = "scanning"
	StatusDone        = "done"
	StatusExisted     = "existed"
	StatusFailed      = "failed"
)

// Settings 控制转存目录、命名规范、音质策略、元数据内嵌以及收藏/远端歌单自动联动。
type Settings struct {
	AutoFavorite bool `json:"auto_favorite"`
	AutoPlaylist bool `json:"auto_playlist"`
	AutoScan     bool `json:"auto_scan"`
	// Place 是下载存放位置的编号（见 Place.ID）；空着时按 Service.Places 的顺序挑第一个默认可用的。
	Place           string `json:"place"`
	Subdir          string `json:"subdir"`
	Layout          string `json:"layout"`
	PreferQuality   string `json:"prefer_quality"`
	DuplicatePolicy string `json:"duplicate_policy"`
	EmbedTags       bool   `json:"embed_tags"`
	EmbedCover      bool   `json:"embed_cover"`
	EmbedLyrics     bool   `json:"embed_lyrics"`
	LRC             bool   `json:"lrc"`
	SaveAlbumCover  bool   `json:"save_album_cover"`
}

// DefaultSettings 返回开箱即用的推荐转存配置。
func DefaultSettings() Settings {
	return Settings{
		AutoFavorite:    true,
		AutoPlaylist:    true,
		AutoScan:        true,
		Subdir:          "",
		Layout:          LayoutFlat,
		PreferQuality:   QualityLossless,
		DuplicatePolicy: DuplicateSkip,
		EmbedTags:       true,
		EmbedCover:      true,
		EmbedLyrics:     true,
		LRC:             true,
		SaveAlbumCover:  false,
	}
}

// TargetLibrary 描述当前已连接并可接收新入库文件的目标曲库。
type TargetLibrary struct {
	Kind string `json:"kind"`
	Name string `json:"name"`
	On   bool   `json:"on"`
}

// Place 是一个可以存放下载文件的位置。它们都来自 compose.yaml 里已有的挂载，不需要另加映射。
type Place struct {
	ID    string `json:"id"`
	Label string `json:"label"`
	// Root 是容器里的目录。
	Root string `json:"root"`
	// Says 说明这个位置的用处和要求。
	Says string `json:"says"`
	// Make 表示 Root 是 TrackFerry 自己的子目录：上一级存在时可以直接建出来。
	Make bool `json:"-"`
	// Default 表示没选过位置时可以默认用它（要已挂载且能写）。
	Default bool `json:"-"`
	// ReadOnlyFix 是挂载了但写不进去时的解决办法。
	ReadOnlyFix string `json:"-"`
}

// PlaceInfo 是一个存放位置此刻的状态。
type PlaceInfo struct {
	Place
	Mounted  bool  `json:"mounted"`
	Writable bool  `json:"writable"`
	FreeB    int64 `json:"free_bytes,omitempty"`
}

// DirInfo 描述下载目录挂载状态、磁盘空间、归档文件统计与 Subsonic 音源就绪情况。
type DirInfo struct {
	Dir             string          `json:"dir"`
	EffectiveDir    string          `json:"effective_dir"`
	Place           string          `json:"place"`
	Places          []PlaceInfo     `json:"places"`
	Mounted         bool            `json:"mounted"`
	Writable        bool            `json:"writable"`
	SubsonicReady   bool            `json:"subsonic_ready"`
	SubsonicCount   int             `json:"subsonic_count"`
	Ready           bool            `json:"ready"`
	UID             int             `json:"uid"`
	GID             int             `json:"gid"`
	FreeBytes       int64           `json:"free_bytes,omitempty"`
	DiskBytes       int64           `json:"disk_bytes,omitempty"`
	DownloadedFiles int             `json:"downloaded_files"`
	DownloadedBytes int64           `json:"downloaded_bytes"`
	Targets         []TargetLibrary `json:"targets"`
	From            []ServerRef     `json:"from"` // 从哪几台音乐服务器下载，页面画名字和角标
	Scanning        bool            `json:"scanning"`
	Error           string          `json:"error,omitempty"`
}

// ServerRef 是一台打开着的音乐服务器：来源名、自己起的名字、服务器软件。
type ServerRef struct {
	Source string `json:"source"`
	Name   string `json:"name"`
	Type   string `json:"type,omitempty"`
}

// SongReq 表示一首待通过 Subsonic 转存的歌曲请求。
type SongReq struct {
	Key    string `json:"key,omitempty"`
	Title  string `json:"title,omitempty"`
	Artist string `json:"artist,omitempty"`
	Album  string `json:"album,omitempty"`
}

// Task 记录单首歌曲从排队、下载、内嵌标签、触发扫描到回写收藏/歌单的完整生命周期。
type Task struct {
	ID            string   `json:"id"`
	Key           string   `json:"key,omitempty"`
	Source        string   `json:"source,omitempty"`
	Origin        string   `json:"origin,omitempty"`
	Title         string   `json:"title"`
	Artist        string   `json:"artist"`
	Album         string   `json:"album,omitempty"`
	Status        string   `json:"status"`
	Message       string   `json:"message,omitempty"`
	SavedPath     string   `json:"saved_path,omitempty"`
	Format        string   `json:"format,omitempty"`
	Bytes         int64    `json:"bytes,omitempty"`
	TrackID       int64    `json:"track_id,omitempty"`
	WantFavorites []string `json:"want_favorites,omitempty"`
	WantPlaylists []string `json:"want_playlists,omitempty"`
	CreatedMS     int64    `json:"created_ms"`
	UpdatedMS     int64    `json:"updated_ms"`
}

func (t Task) active() bool {
	switch t.Status {
	case StatusQueued, StatusDownloading, StatusTagging, StatusScanning:
		return true
	}
	return false
}

// Overview 是前端查询转存设置中心时返回的聚合视图。
type Overview struct {
	Settings Settings `json:"settings"`
	Status   DirInfo  `json:"status"`
	Tasks    []Task   `json:"tasks"`
}

// Service 管理后台转存队列与入库后置同步。并发安全。
type Service struct {
	// Dir 是固定的下载目录；Places 不为空时改由设置里选的位置决定。
	Dir string
	// Places 是可选的存放位置，按默认优先顺序排列。
	Places   []Place
	Store    *store.Store
	Library  *library.Library
	Online   *online.Service
	Subsonic *subsonic.Manager
	Log      *slog.Logger

	// ScanWait 控制入库后等待曲库索引的最长耗时；为 0 时默认等待 35 秒。
	ScanWait time.Duration
	// MinBytes 限制最小有效音频体积；为 0 时默认 128 字节。
	MinBytes int64

	// 入库并建立曲库索引后的回调钩子，由外部注入以避免与 lists 包循环依赖。
	OnImportedFavorites func(ctx context.Context, trackID int64, targets []string) error
	OnImportedPlaylists func(ctx context.Context, trackID int64, playlistIDs []string) error

	mu     sync.Mutex
	tasks  []*Task
	byID   map[string]*Task
	workCh chan string
	once   sync.Once

	statMu    sync.Mutex
	statAt    time.Time
	statDir   string
	statFiles int
	statBytes int64
}

// New 创建转存服务实例。调用 Start 启动后台消费协程。
func New(dir string, st *store.Store, lib *library.Library, on *online.Service, sub *subsonic.Manager, log *slog.Logger) *Service {
	return &Service{
		Dir:      strings.TrimSpace(dir),
		Store:    st,
		Library:  lib,
		Online:   on,
		Subsonic: sub,
		Log:      log,
		byID:     map[string]*Task{},
		workCh:   make(chan string, 512),
	}
}

// Start 启动固定并发度的转存工作池，随 ctx 结束而退出。
func (s *Service) Start(ctx context.Context) {
	s.once.Do(func() {
		for range 2 {
			go s.worker(ctx)
		}
		go s.sweepTemp()
	})
}

// wake 把任务交给下载工人。队列满了就在后台排着等，不另开下载，免得超出同时下载的数量。
func (s *Service) wake(ids []string) {
	for i, id := range ids {
		select {
		case s.workCh <- id:
		default:
			rest := slices.Clone(ids[i:])
			go func() {
				for _, id := range rest {
					s.workCh <- id
				}
			}()
			return
		}
	}
}

// sweepTemp 清掉上次进程被强行结束时留在存放位置里的半截临时文件（.tf-dl-*、.tf-aux-*）。
// 只删一小时前的，正在写的不碰。
func (s *Service) sweepTemp() {
	root, _, writable := s.activeDir()
	if root == "" || !writable {
		return
	}
	cutoff := time.Now().Add(-time.Hour)
	_ = filepath.WalkDir(root, func(path string, d fs.DirEntry, err error) error {
		if err != nil {
			return nil
		}
		name := d.Name()
		if d.IsDir() || !(strings.HasPrefix(name, ".tf-dl-") || strings.HasPrefix(name, ".tf-aux-")) {
			return nil
		}
		if fi, err := d.Info(); err == nil && fi.ModTime().Before(cutoff) {
			if os.Remove(path) == nil && s.Log != nil {
				s.Log.Info("入库　清掉上次留下的临时文件", "文件", path)
			}
		}
		return nil
	})
}

func validLayout(v string) string {
	switch v {
	case LayoutFlat, LayoutTitleFirst, LayoutArtistDir, LayoutNested, LayoutTrackNested:
		return v
	default:
		return LayoutFlat
	}
}

func cleanSubdir(raw string) string {
	raw = strings.TrimSpace(strings.ReplaceAll(raw, "\\", "/"))
	if raw == "" {
		return ""
	}
	var parts []string
	for seg := range strings.SplitSeq(raw, "/") {
		seg = sanitizeSegment(seg, "")
		if seg != "" && seg != "." && seg != ".." && len(parts) < 3 {
			parts = append(parts, seg)
		}
	}
	return strings.Join(parts, "/")
}

// Settings 读取当前持久化的转存配置。
func (s *Service) Settings(ctx context.Context) Settings {
	cfg := DefaultSettings()
	if s.Store == nil {
		return cfg
	}
	readBool := func(key string, dst *bool) {
		if v, _ := s.Store.Setting(ctx, key); v == "off" {
			*dst = false
		} else if v == "on" {
			*dst = true
		}
	}
	readBool(settingAutoFavorite, &cfg.AutoFavorite)
	readBool(settingAutoPlaylist, &cfg.AutoPlaylist)
	readBool(settingAutoScan, &cfg.AutoScan)
	readBool(settingEmbedTags, &cfg.EmbedTags)
	readBool(settingEmbedCover, &cfg.EmbedCover)
	readBool(settingEmbedLyrics, &cfg.EmbedLyrics)
	readBool(settingLRC, &cfg.LRC)
	readBool(settingSaveAlbumCover, &cfg.SaveAlbumCover)

	if v, _ := s.Store.Setting(ctx, settingSubdir); v != "" {
		cfg.Subdir = cleanSubdir(v)
	}
	if v, _ := s.Store.Setting(ctx, settingPlace); v != "" {
		cfg.Place = v
	}
	if v, _ := s.Store.Setting(ctx, settingLayout); v != "" {
		cfg.Layout = validLayout(v)
	}
	if v, _ := s.Store.Setting(ctx, settingPreferQuality); v == QualityHigh {
		cfg.PreferQuality = QualityHigh
	}
	if v, _ := s.Store.Setting(ctx, settingDuplicatePolicy); v == DuplicateUpgrade {
		cfg.DuplicatePolicy = DuplicateUpgrade
	}
	return cfg
}

// SaveSettings 校验并持久化转存配置。
func (s *Service) SaveSettings(ctx context.Context, in Settings) (Settings, error) {
	in.Layout = validLayout(in.Layout)
	in.Subdir = cleanSubdir(in.Subdir)
	if in.Place != "" && s.place(in.Place) == nil {
		in.Place = ""
	}
	if in.PreferQuality != QualityHigh {
		in.PreferQuality = QualityLossless
	}
	if in.DuplicatePolicy != DuplicateUpgrade {
		in.DuplicatePolicy = DuplicateSkip
	}
	if s.Store == nil {
		return in, nil
	}
	boolVal := func(b bool) string {
		if b {
			return "on"
		}
		return "off"
	}
	for _, kv := range [][2]string{
		{settingAutoFavorite, boolVal(in.AutoFavorite)},
		{settingAutoPlaylist, boolVal(in.AutoPlaylist)},
		{settingAutoScan, boolVal(in.AutoScan)},
		{settingSubdir, in.Subdir},
		{settingPlace, in.Place},
		{settingLayout, in.Layout},
		{settingPreferQuality, in.PreferQuality},
		{settingDuplicatePolicy, in.DuplicatePolicy},
		{settingEmbedTags, boolVal(in.EmbedTags)},
		{settingEmbedCover, boolVal(in.EmbedCover)},
		{settingEmbedLyrics, boolVal(in.EmbedLyrics)},
		{settingLRC, boolVal(in.LRC)},
		{settingSaveAlbumCover, boolVal(in.SaveAlbumCover)},
	} {
		if err := s.Store.SetSetting(ctx, kv[0], kv[1]); err != nil {
			return Settings{}, err
		}
	}
	s.invalidateDirStats()
	return s.Settings(ctx), nil
}

func (s *Service) place(id string) *Place {
	for i := range s.Places {
		if s.Places[i].ID == id {
			return &s.Places[i]
		}
	}
	return nil
}

// probe 查看一个目录是否存在、能否写入。目录写不进去时，退到里面已经交给本程序的 TrackFerry 子目录。
func probe(root string, own bool) (dir string, mounted, writable bool) {
	if root == "" {
		return "", false, false
	}
	if own {
		if fi, err := os.Stat(filepath.Dir(root)); err == nil && fi.IsDir() {
			_ = os.MkdirAll(root, 0o755)
		}
	}
	fi, err := os.Stat(root)
	if err != nil || !fi.IsDir() {
		return root, false, false
	}
	if fscheck.CheckData(root).Writable {
		return root, true, true
	}
	sub := filepath.Join(root, "TrackFerry")
	if sfi, serr := os.Stat(sub); serr == nil && sfi.IsDir() && fscheck.CheckData(sub).Writable {
		return sub, true, true
	}
	return root, true, false
}

// look 只看不动：自己管的目录还没建时，上一级在、能写就当它能用，真要往里写时 probe 再建。
func look(root string, own bool) (dir string, mounted, writable bool) {
	if own && root != "" {
		if _, err := os.Stat(root); errors.Is(err, fs.ErrNotExist) {
			if fi, err := os.Stat(filepath.Dir(root)); err == nil && fi.IsDir() {
				return root, true, fscheck.CheckData(filepath.Dir(root)).Writable
			}
		}
	}
	return probe(root, false)
}

type prober func(root string, own bool) (dir string, mounted, writable bool)

// chosen 返回此刻要用的存放位置：选过的用选的，没选过的按顺序找第一个默认可用的。
// 没有 Places 时返回 nil，由固定的 Dir 决定。see 是怎么查一个目录：要写时 probe，只看时 look。
func (s *Service) chosen(cfg Settings, see prober) *Place {
	if len(s.Places) == 0 {
		return nil
	}
	if p := s.place(cfg.Place); p != nil {
		return p
	}
	for i := range s.Places {
		p := &s.Places[i]
		if !p.Default {
			continue
		}
		if _, mounted, writable := see(p.Root, p.Make); mounted && writable {
			return p
		}
	}
	return nil
}

// activeDir 返回实际写入的根目录，以及它是否已挂载、能否写入；自己管的目录没有时建好。
func (s *Service) activeDir() (dir string, mounted, writable bool) {
	if len(s.Places) > 0 {
		p := s.chosen(s.Settings(context.Background()), probe)
		if p == nil {
			return "", false, false
		}
		return probe(p.Root, p.Make)
	}
	return probe(s.Dir, false)
}

func (s *Service) invalidateDirStats() {
	s.statMu.Lock()
	s.statAt = time.Time{}
	s.statMu.Unlock()
}

var audioExts = map[string]bool{".flac": true, ".mp3": true, ".wav": true, ".m4a": true, ".aac": true, ".ogg": true}

func (s *Service) dirUsage(dir string) (files int, bytes int64) {
	if dir == "" {
		return 0, 0
	}
	s.statMu.Lock()
	if s.statDir == dir && time.Since(s.statAt) < 15*time.Second {
		f, b := s.statFiles, s.statBytes
		s.statMu.Unlock()
		return f, b
	}
	s.statMu.Unlock()

	seenEntries := 0
	_ = filepath.WalkDir(dir, func(p string, d fs.DirEntry, err error) error {
		if err != nil {
			return nil
		}
		if d.IsDir() {
			if p != dir && strings.HasPrefix(d.Name(), ".") {
				return fs.SkipDir
			}
			return nil
		}
		seenEntries++
		if seenEntries > 15000 {
			return fs.SkipAll
		}
		if strings.HasPrefix(d.Name(), ".") || !audioExts[strings.ToLower(filepath.Ext(d.Name()))] {
			return nil
		}
		if fi, ierr := d.Info(); ierr == nil {
			files++
			bytes += fi.Size()
		}
		return nil
	})

	s.statMu.Lock()
	s.statDir, s.statAt, s.statFiles, s.statBytes = dir, time.Now(), files, bytes
	s.statMu.Unlock()
	return files, bytes
}

// DirStatus 检查下载目录挂载、空间、权限、目标曲库与 Subsonic 音源可用性。
func (s *Service) DirStatus() DirInfo {
	return s.DirStatusWithContext(context.Background())
}

// DirStatusWithContext 读取带上下文目标曲库状态的完整目录诊断信息。
func (s *Service) DirStatusWithContext(ctx context.Context) DirInfo {
	uid, gid := os.Getuid(), os.Getgid()
	cfg := s.Settings(ctx)
	// 只看不建，每个目录只查一遍
	type seen struct {
		dir             string
		mounted, writes bool
	}
	memo := map[string]seen{}
	see := func(root string, own bool) (string, bool, bool) {
		if v, ok := memo[root]; ok {
			return v.dir, v.mounted, v.writes
		}
		d, m, w := look(root, own)
		memo[root] = seen{d, m, w}
		return d, m, w
	}
	place := s.chosen(cfg, see)
	var targetDir string
	var mounted, writable bool
	switch {
	case len(s.Places) == 0:
		targetDir, mounted, writable = see(s.Dir, false)
	case place != nil:
		targetDir, mounted, writable = see(place.Root, place.Make)
	}
	effective := targetDir
	if targetDir != "" && cfg.Subdir != "" {
		effective = filepath.Join(targetDir, filepath.FromSlash(cfg.Subdir))
	}
	info := DirInfo{
		Places:       []PlaceInfo{},
		Dir:          targetDir,
		EffectiveDir: effective,
		Mounted:      mounted,
		Writable:     writable,
		UID:          uid,
		GID:          gid,
		Targets:      []TargetLibrary{},
		From:         []ServerRef{},
	}
	if s.Subsonic != nil {
		enabled := s.Subsonic.EnabledSources()
		info.SubsonicCount = len(enabled)
		info.SubsonicReady = len(enabled) > 0
		views := s.Subsonic.Servers()
		for _, src := range enabled {
			ref := ServerRef{Source: src, Name: "音乐服务器"}
			for _, v := range views {
				if v.Source == src {
					ref.Name, ref.Type = cmp.Or(strings.TrimSpace(v.Name), ref.Name), v.Type
				}
			}
			info.From = append(info.From, ref)
		}
	}
	if s.Library != nil {
		info.Scanning = s.Library.Status().Running
		for _, srv := range s.Library.On(ctx) {
			info.Targets = append(info.Targets, TargetLibrary{Kind: srv.Kind(), Name: srv.Name(), On: true})
		}
		if s.Library.Sources(ctx).Folder {
			info.Targets = append(info.Targets, TargetLibrary{Kind: "files", Name: "音乐文件夹", On: true})
		}
	}
	if mounted && targetDir != "" {
		if freeB, totalB, serr := cache.Space(targetDir); serr == nil {
			info.FreeBytes, info.DiskBytes = freeB, totalB
		}
		if writable {
			statRoot := effective
			if _, err := os.Stat(statRoot); err != nil {
				statRoot = targetDir
			}
			info.DownloadedFiles, info.DownloadedBytes = s.dirUsage(statRoot)
		}
	}
	for _, p := range s.Places {
		_, m, w := see(p.Root, p.Make)
		if !m { // 没挂载的位置选不了，不列出来
			continue
		}
		pi := PlaceInfo{Place: p, Mounted: m, Writable: w}
		if m {
			root := p.Root
			if _, err := os.Stat(root); err != nil { // 还没建：看上一级的空间
				root = filepath.Dir(root)
			}
			if freeB, _, serr := cache.Space(root); serr == nil {
				pi.FreeB = freeB
			}
		}
		info.Places = append(info.Places, pi)
	}
	if place != nil {
		info.Place = place.ID
	}
	if len(s.Places) > 0 && place == nil {
		info.Error = "还没选存到哪里，在上面挑一个位置"
		return info
	}
	if len(s.Places) == 0 && s.Dir == "" {
		info.Error = "还没选存到哪里"
		return info
	}
	if !mounted {
		info.Error = fmt.Sprintf("%s 没有挂载，换一个位置，或在 compose.yaml 里把它挂上", targetDir)
		return info
	}
	if !info.Writable {
		fix := fmt.Sprintf("在 compose.yaml 里把 PUID / PGID 改成这个文件夹主人的编号（现在是 %d:%d）后重新启动", uid, gid)
		if place != nil && place.ReadOnlyFix != "" {
			fix = place.ReadOnlyFix
		}
		info.Error = fmt.Sprintf("%s 写不进去：%s", targetDir, fix)
		return info
	}
	switch {
	case !info.SubsonicReady:
		info.Error = "还没加或没打开音乐服务器，在「设置 → 找歌」里加一台"
	default:
		info.Ready = true
	}
	return info
}

// TriggerScanNow 立即通知所有已启用的远端曲库服务器执行增量扫描，并触发 TrackFerry 曲库刷新。
func (s *Service) TriggerScanNow(ctx context.Context) error {
	if s.Library == nil {
		return nil
	}
	err := s.Library.TriggerServerScans(ctx)
	s.Library.Rescan()
	return err
}

// CanAutoFavorite 判断点击收藏在线歌曲时是否可触发自动下载并回写远端曲库红心。
func (s *Service) CanAutoFavorite(ctx context.Context) bool {
	if s == nil {
		return false
	}
	return s.DirStatusWithContext(ctx).Ready && s.Settings(ctx).AutoFavorite
}

// CanAutoPlaylist 判断将在线歌曲加入远端曲库歌单时是否可触发自动转存。
func (s *Service) CanAutoPlaylist(ctx context.Context) bool {
	if s == nil {
		return false
	}
	return s.DirStatusWithContext(ctx).Ready && s.Settings(ctx).AutoPlaylist
}

// Overview 返回配置、目录状态与按时间倒序排列的任务快照。
func (s *Service) Overview(ctx context.Context) Overview {
	s.mu.Lock()
	tasks := make([]Task, 0, len(s.tasks))
	for i := len(s.tasks) - 1; i >= 0; i-- {
		tasks = append(tasks, cloneTask(s.tasks[i]))
	}
	s.mu.Unlock()
	return Overview{
		Settings: s.Settings(ctx),
		Status:   s.DirStatusWithContext(ctx),
		Tasks:    tasks,
	}
}

// ClearFinished 清理已完成、已存在或失败的历史任务记录，保留进行中的任务。
func (s *Service) ClearFinished() int {
	s.mu.Lock()
	defer s.mu.Unlock()
	kept := make([]*Task, 0, len(s.tasks))
	removed := 0
	for _, t := range s.tasks {
		if t.active() {
			kept = append(kept, t)
		} else {
			delete(s.byID, t.ID)
			removed++
		}
	}
	s.tasks = kept
	return removed
}

// RetryFailed 重新排队执行指定的失败任务；若 taskID 为空，则一键重试队列中所有失败任务。
func (s *Service) RetryFailed(ctx context.Context, taskID string) ([]Task, error) {
	st := s.DirStatusWithContext(ctx)
	if !st.Ready {
		return nil, errors.New(st.Error)
	}
	s.Start(context.Background())

	s.mu.Lock()
	var toWake []string
	retried := []Task{}
	now := time.Now().UnixMilli()
	for _, t := range s.tasks {
		if t.Status != StatusFailed {
			continue
		}
		if taskID != "" && t.ID != taskID {
			continue
		}
		t.Status = StatusQueued
		t.Message = "已重新加入转存队列"
		t.UpdatedMS = now
		toWake = append(toWake, t.ID)
		retried = append(retried, cloneTask(t))
	}
	s.mu.Unlock()

	if taskID != "" && len(retried) == 0 {
		return nil, errors.New("没有没下成的歌可以重试")
	}
	s.wake(toWake)
	return retried, nil
}

func isLosslessFormat(format string) bool {
	switch strings.ToLower(strings.TrimSpace(format)) {
	case "flac", "wav", "alac", "ape", "aiff", "dsf", "dff", "wv":
		return true
	default:
		return false
	}
}

// EnqueueForLists 实现 lists.Acquirer 接口，供收藏或远端歌单写入在线歌时自动入队。
func (s *Service) EnqueueForLists(ctx context.Context, key, title, artist, album string, favTargets, playlistIDs []string) error {
	_, err := s.Enqueue(ctx, []SongReq{{Key: key, Title: title, Artist: artist, Album: album}}, favTargets, playlistIDs)
	return err
}

// Enqueue 将一首或多首歌曲加入转存队列，自动合并同一歌曲上的并发收藏/歌单回写目标。
func (s *Service) Enqueue(ctx context.Context, songs []SongReq, favTargets, playlistIDs []string) ([]Task, error) {
	st := s.DirStatusWithContext(ctx)
	if !st.Ready {
		return nil, errors.New(st.Error)
	}
	if len(songs) == 0 {
		return nil, errors.New("没说要转存哪首歌")
	}
	s.Start(context.Background())

	cfg := s.Settings(ctx)
	favTargets = compactStrings(favTargets)
	playlistIDs = compactStrings(playlistIDs)
	wantServers := collectTargetServers(favTargets, playlistIDs)

	out := make([]Task, 0, len(songs))
	var toWake []string

	for _, rawReq := range songs {
		req := s.enrichReq(ctx, rawReq)
		if req.Key == "" && strings.TrimSpace(req.Title) == "" {
			continue
		}

		// 若曲库及所有目标远端曲库服务器中已存在此曲（且未命中“无损升级有损”策略），直接执行后置同步
		if strings.TrimSpace(req.Title) != "" && s.Library != nil {
			if existingTrack, ok := s.Library.Locate(req.Title, req.Artist); ok && s.hasCopiesOn(ctx, existingTrack.ID, wantServers) {
				wantUpgrade := cfg.DuplicatePolicy == DuplicateUpgrade && cfg.PreferQuality == QualityLossless && !isLosslessFormat(existingTrack.Format)
				if !wantUpgrade {
					err := s.runPostActions(ctx, existingTrack.ID, nil, favTargets, playlistIDs)
					now := time.Now().UnixMilli()
					msg := "曲库里已经有了"
					if len(favTargets)+len(playlistIDs) > 0 {
						msg = "曲库里已经有了，收藏和歌单已同步"
					}
					status := StatusExisted
					if err != nil {
						status = StatusFailed
						msg = "曲库里已经有了，但收藏和歌单没同步上"
					}
					rec := &Task{
						ID:            newTaskID(),
						Key:           req.Key,
						Source:        sourceOfKey(req.Key),
						Origin:        s.originOfKey(req.Key),
						Title:         req.Title,
						Artist:        req.Artist,
						Album:         req.Album,
						Format:        existingTrack.Format,
						Bytes:         existingTrack.Size,
						Status:        status,
						Message:       msg,
						TrackID:       existingTrack.ID,
						WantFavorites: slices.Clone(favTargets),
						WantPlaylists: slices.Clone(playlistIDs),
						CreatedMS:     now,
						UpdatedMS:     now,
					}
					s.mu.Lock()
					s.appendTaskLocked(rec)
					snap := cloneTask(rec)
					s.mu.Unlock()
					out = append(out, snap)
					continue
				}
			}
		}

		s.mu.Lock()
		if active := s.findActiveLocked(req); active != nil {
			active.WantFavorites = compactStrings(append(active.WantFavorites, favTargets...))
			active.WantPlaylists = compactStrings(append(active.WantPlaylists, playlistIDs...))
			active.UpdatedMS = time.Now().UnixMilli()
			snap := cloneTask(active)
			s.mu.Unlock()
			out = append(out, snap)
			continue
		}
		// 同一首之前没下成：把那条重新排队，不再新添一行（否则自动收藏、补缺歌会把同一首堆成几十条失败记录）
		if failed := s.requeueFailedLocked(req, favTargets, playlistIDs); failed != nil {
			snap := cloneTask(failed)
			s.mu.Unlock()
			toWake = append(toWake, failed.ID)
			out = append(out, snap)
			continue
		}

		now := time.Now().UnixMilli()
		title := strings.TrimSpace(req.Title)
		if title == "" {
			title = req.Key
		}
		task := &Task{
			ID:            newTaskID(),
			Key:           req.Key,
			Source:        sourceOfKey(req.Key),
			Origin:        s.originOfKey(req.Key),
			Title:         title,
			Artist:        strings.TrimSpace(req.Artist),
			Album:         strings.TrimSpace(req.Album),
			Status:        StatusQueued,
			Message:       "排队中",
			WantFavorites: slices.Clone(favTargets),
			WantPlaylists: slices.Clone(playlistIDs),
			CreatedMS:     now,
			UpdatedMS:     now,
		}
		s.appendTaskLocked(task)
		snap := cloneTask(task)
		s.mu.Unlock()

		toWake = append(toWake, task.ID)
		out = append(out, snap)
	}

	if len(out) == 0 {
		return nil, errors.New("这些歌缺歌名，没法转存")
	}
	s.wake(toWake)
	return out, nil
}

func (s *Service) enrichReq(ctx context.Context, req SongReq) SongReq {
	req.Key = strings.TrimSpace(req.Key)
	req.Title = strings.TrimSpace(req.Title)
	req.Artist = strings.TrimSpace(req.Artist)
	req.Album = strings.TrimSpace(req.Album)

	if req.Key != "" {
		if title, artist, byName := online.ByName(req.Key); byName {
			if req.Title == "" {
				req.Title = title
			}
			if req.Artist == "" {
				req.Artist = artist
			}
			req.Key = ""
			return req
		}
		if (req.Title == "" || req.Artist == "") && s.Store != nil {
			if raw, ok, err := s.Store.RecallOnline(ctx, req.Key); err == nil && ok {
				var saved online.Saved
				if json.Unmarshal([]byte(raw), &saved) == nil {
					if req.Title == "" {
						req.Title = saved.Title
					}
					if req.Artist == "" {
						req.Artist = saved.Artist
					}
					if req.Album == "" {
						req.Album = saved.Album
					}
				}
			}
		}
	}
	return req
}

func (s *Service) findActiveLocked(req SongReq) *Task {
	return s.findLocked(req, (*Task).active)
}

// requeueFailedLocked 把同一首没下成的旧记录重新排队并合并回写目标，顺手删掉它的重复失败记录；没有就返回 nil。
func (s *Service) requeueFailedLocked(req SongReq, favTargets, playlistIDs []string) *Task {
	failed := s.findLocked(req, func(t *Task) bool { return t.Status == StatusFailed })
	if failed == nil {
		return nil
	}
	failed.Status = StatusQueued
	failed.Message = "已重新加入转存队列"
	failed.WantFavorites = compactStrings(append(failed.WantFavorites, favTargets...))
	failed.WantPlaylists = compactStrings(append(failed.WantPlaylists, playlistIDs...))
	failed.UpdatedMS = time.Now().UnixMilli()
	s.dropFailedTwinsLocked(failed)
	return failed
}

// dropFailedTwinsLocked 删掉和 keep 同一首、也没下成的旧记录（老版本会重复添加）。
func (s *Service) dropFailedTwinsLocked(keep *Task) {
	normT, normA := names.Norm(keep.Title), names.Norm(keep.Artist)
	s.tasks = slices.DeleteFunc(s.tasks, func(t *Task) bool {
		if t == keep || t.Status != StatusFailed {
			return false
		}
		same := (keep.Key != "" && t.Key == keep.Key) || (normT != "" && names.Norm(t.Title) == normT && names.Norm(t.Artist) == normA)
		if same {
			delete(s.byID, t.ID)
		}
		return same
	})
}

// findLocked 找同一首歌（同一个在线键，或歌名歌手相同）且满足 keep 的任务。
func (s *Service) findLocked(req SongReq, keep func(*Task) bool) *Task {
	normT, normA := names.Norm(req.Title), names.Norm(req.Artist)
	for _, t := range s.tasks {
		if !keep(t) {
			continue
		}
		if req.Key != "" && t.Key == req.Key {
			return t
		}
		if normT != "" && names.Norm(t.Title) == normT && names.Norm(t.Artist) == normA {
			return t
		}
	}
	return nil
}

func (s *Service) appendTaskLocked(t *Task) {
	s.tasks = append(s.tasks, t)
	s.byID[t.ID] = t
	if len(s.tasks) <= maxTasksKept {
		return
	}
	for i := 0; i < len(s.tasks) && len(s.tasks) > maxTasksKept; {
		if !s.tasks[i].active() {
			delete(s.byID, s.tasks[i].ID)
			s.tasks = slices.Delete(s.tasks, i, i+1)
			continue
		}
		i++
	}
}

func (s *Service) worker(ctx context.Context) {
	for {
		select {
		case <-ctx.Done():
			return
		case id := <-s.workCh:
			s.process(ctx, id)
		}
	}
}

func (s *Service) updateTask(id string, fn func(*Task)) (Task, bool) {
	s.mu.Lock()
	defer s.mu.Unlock()
	t, ok := s.byID[id]
	if !ok {
		return Task{}, false
	}
	fn(t)
	t.UpdatedMS = time.Now().UnixMilli()
	return cloneTask(t), true
}

func (s *Service) process(parentCtx context.Context, id string) {
	if s.resumeSaved(parentCtx, id) {
		return
	}
	snap, ok := s.updateTask(id, func(t *Task) {
		t.Status = StatusDownloading
		t.Message = "正在" + s.serversSaid() + "里找这首歌"
	})
	if !ok {
		return
	}

	ctx, cancel := context.WithTimeout(parentCtx, 5*time.Minute)
	defer cancel()

	cfg := s.Settings(ctx)
	preferLossless := cfg.PreferQuality != QualityHigh

	source, songID, matchedSong, err := s.resolveSubsonicSong(ctx, snap, preferLossless)
	if err != nil {
		s.failTask(id, err.Error())
		return
	}

	brand := ""
	if s.Subsonic != nil {
		brand = s.Subsonic.BrandOf(source)
	}
	matchedSong.ID = songID
	origin := subsonic.ResolveSongOrigin(brand, matchedSong)
	s.updateTask(id, func(t *Task) {
		t.Source = source
		if origin != "" {
			t.Origin = origin
		}
		if matchedSong.Title != "" && (t.Title == "" || t.Title == t.Key) {
			t.Title = strings.TrimSpace(matchedSong.Title)
		}
		if a := subsonic.SongArtist(matchedSong); a != "" && t.Artist == "" {
			t.Artist = a
		}
		if alb := subsonic.SongAlbum(matchedSong); alb != "" && t.Album == "" {
			t.Album = alb
		}
		if preferLossless {
			t.Message = "正在从「" + s.serverName(source) + "」取原文件"
		} else {
			t.Message = "正在从「" + s.serverName(source) + "」取 MP3"
		}
	})

	sg, resp, err := s.Subsonic.OpenStream(ctx, source, songID, preferLossless)
	if err != nil {
		s.failWith(id, "「"+s.serverName(source)+"」没给出这首歌", err)
		return
	}
	defer resp.Body.Close()

	sg = mergeSongMeta(sg, matchedSong)
	title := strings.TrimSpace(sg.Title)
	artist := subsonic.SongArtist(sg)
	album := subsonic.SongAlbum(sg)
	if origin == "" {
		origin = subsonic.ResolveSongOrigin(brand, sg)
	}
	snap, _ = s.updateTask(id, func(t *Task) {
		if title != "" {
			t.Title = title
		} else {
			title = t.Title
		}
		if artist != "" {
			t.Artist = artist
		} else {
			artist = t.Artist
		}
		if album != "" {
			t.Album = album
		} else {
			album = t.Album
		}
		if origin != "" {
			t.Origin = origin
		}
	})

	head := make([]byte, 8192)
	headN, readErr := io.ReadFull(resp.Body, head)
	if readErr != nil && !errors.Is(readErr, io.EOF) && !errors.Is(readErr, io.ErrUnexpectedEOF) {
		s.failWith(id, "下载到一半断了", readErr)
		return
	}
	head = head[:headN]
	minBytes := s.MinBytes
	if minBytes <= 0 {
		minBytes = 128
	}
	suffixHint := sg.Suffix
	if !preferLossless {
		suffixHint = "mp3"
	}
	ext := audio.SniffExt(head, resp.Header.Get("Content-Type"), suffixHint)

	root, _, writable := s.activeDir()
	if root == "" || !writable {
		s.failTask(id, "存放位置现在写不进去，到「设置 → 转存」里换一个")
		return
	}
	destPath, relPath, hasAlbumDir := s.buildDestPath(root, cfg, artist, album, title, sg.Track, ext)
	destDir := filepath.Dir(destPath)
	if err := os.MkdirAll(destDir, 0o755); err != nil {
		s.failWith(id, "建不了文件夹，看看磁盘空间和权限", err)
		return
	}

	tmpAudio, err := os.CreateTemp(destDir, ".tf-dl-*"+ext)
	if err != nil {
		s.failWith(id, "保存文件失败，看看磁盘空间和权限", err)
		return
	}
	tmpPath := tmpAudio.Name()
	cleanupTmp := true
	defer func() {
		if cleanupTmp {
			_ = os.Remove(tmpPath)
		}
	}()

	var written int64
	if len(head) > 0 {
		n, werr := tmpAudio.Write(head)
		written += int64(n)
		if werr != nil {
			tmpAudio.Close()
			s.failWith(id, "保存文件失败，看看磁盘空间和权限", werr)
			return
		}
	}
	more, copyErr := io.Copy(tmpAudio, io.LimitReader(resp.Body, maxAudioBytes+1))
	written += more
	if copyErr != nil {
		tmpAudio.Close()
		s.failWith(id, "下载到一半断了", copyErr)
		return
	}
	if written > maxAudioBytes {
		tmpAudio.Close()
		s.failTask(id, fmt.Sprintf("文件超过 %d MB，没有存", maxAudioBytes>>20))
		return
	}
	if err := tmpAudio.Sync(); err != nil {
		tmpAudio.Close()
		s.failWith(id, "保存文件失败，看看磁盘空间和权限", err)
		return
	}
	if err := tmpAudio.Close(); err != nil {
		s.failWith(id, "保存文件失败，看看磁盘空间和权限", err)
		return
	}
	if written < minBytes {
		s.failTask(id, "拿到的音频不完整")
		return
	}

	s.updateTask(id, func(t *Task) {
		t.Status = StatusTagging
		t.Bytes = written
		t.Format = strings.TrimPrefix(ext, ".")
		t.Message = "正在写入歌名、封面和歌词"
	})

	var coverBytes []byte
	var coverMIME string
	if cfg.EmbedCover || (cfg.SaveAlbumCover && hasAlbumDir) {
		for _, art := range []string{sg.CoverArt, sg.AlbumID} {
			if strings.TrimSpace(art) == "" {
				continue
			}
			cctx, ccancel := context.WithTimeout(ctx, 12*time.Second)
			b, m, cerr := s.Subsonic.FetchCoverBytes(cctx, source, art)
			ccancel()
			if cerr == nil && len(b) > 0 {
				coverBytes, coverMIME = b, m
				break
			}
		}
	}

	var lyrics string
	if (cfg.EmbedLyrics || cfg.LRC) && s.Subsonic != nil {
		if cl, ok := s.Subsonic.ClientOf(source); ok {
			lctx, lcancel := context.WithTimeout(ctx, 10*time.Second)
			lrc, lerr := cl.Lyrics(lctx, sg)
			lcancel()
			if lerr == nil {
				lyrics = strings.TrimSpace(lrc)
			}
		}
	}

	if cfg.EmbedTags || cfg.EmbedCover || cfg.EmbedLyrics {
		td := audio.TagData{}
		if cfg.EmbedTags {
			td.Title = title
			td.Artist = artist
			td.Album = album
			td.AlbumArtist = firstArtist(artist)
			td.TrackNo = sg.Track
			td.DiscNo = sg.DiscNumber
			td.Year = sg.Year
		}
		if cfg.EmbedLyrics {
			td.Lyrics = lyrics
		}
		if cfg.EmbedCover {
			td.Cover = coverBytes
			td.CoverMIME = coverMIME
		}
		tagErr := audio.WriteTags(tmpPath, ext, td)
		if tagErr != nil && s.Log != nil {
			s.Log.Warn("入库　内嵌标签未成功，保留原音频落盘", "歌", title, "格式", ext, "原因", tagErr)
		}
	}
	if fi, ferr := os.Stat(tmpPath); ferr == nil && fi.Size() > 0 {
		written = fi.Size()
	}
	_ = os.Chmod(tmpPath, 0o644)

	if err := os.Rename(tmpPath, destPath); err != nil {
		s.failWith(id, "保存文件失败，看看磁盘空间和权限", err)
		return
	}
	cleanupTmp = false
	if cfg.LRC && lyrics != "" {
		lrcPath := strings.TrimSuffix(destPath, filepath.Ext(destPath)) + ".lrc"
		writeCompanionFile(lrcPath, []byte(lyrics+"\n"))
	}
	if cfg.SaveAlbumCover && hasAlbumDir && len(coverBytes) > 0 {
		coverExt := ".jpg"
		if coverMIME == "image/png" {
			coverExt = ".png"
		}
		albumCoverPath := filepath.Join(destDir, "cover"+coverExt)
		if _, serr := os.Stat(albumCoverPath); errors.Is(serr, os.ErrNotExist) {
			writeCompanionFile(albumCoverPath, coverBytes)
		}
	}

	s.invalidateDirStats()

	if s.Log != nil {
		s.Log.Info("转存　已写进曲库目录", "歌", title, "歌手", artist, "路径", relPath, "格式", strings.TrimPrefix(ext, "."), "字节", written)
	}

	s.afterSaved(ctx, id, cfg, title, artist, relPath, written)
}

// resumeSaved 接着做文件已经存好的任务：只差曲库扫到和同步收藏、歌单。文件不在了就重新下。
func (s *Service) resumeSaved(parentCtx context.Context, id string) bool {
	s.mu.Lock()
	cur := s.byID[id]
	var t Task
	if cur != nil {
		t = cloneTask(cur)
	}
	s.mu.Unlock()
	if cur == nil || t.SavedPath == "" {
		return false
	}
	root, _, _ := s.activeDir()
	if root == "" {
		return false
	}
	if _, err := os.Stat(filepath.Join(root, filepath.FromSlash(t.SavedPath))); err != nil {
		s.updateTask(id, func(t *Task) { t.SavedPath = "" })
		return false
	}
	ctx, cancel := context.WithTimeout(parentCtx, 5*time.Minute)
	defer cancel()
	s.afterSaved(ctx, id, s.Settings(ctx), t.Title, t.Artist, t.SavedPath, 0)
	return true
}

// afterSaved 是文件存好之后的几步：等曲库扫到，再把收藏和歌单同步过去。
// 扫不到或同步没成时任务记成没成，文件留着；重试时直接从这一步接着来，不再重新下载。
func (s *Service) afterSaved(ctx context.Context, id string, cfg Settings, title, artist, relPath string, written int64) {
	snap, _ := s.updateTask(id, func(t *Task) {
		t.Status = StatusScanning
		if written > 0 {
			t.Bytes = written
		}
		t.SavedPath = relPath
		t.Message = "已存好，等曲库扫出来"
	})

	if s.Library == nil || !cfg.AutoScan {
		s.updateTask(id, func(t *Task) {
			t.Status = StatusDone
			t.Message = "已存进文件夹"
		})
		return
	}

	wantServers := collectTargetServers(snap.WantFavorites, snap.WantPlaylists)
	track, perServer, indexed := s.Library.AwaitImportedTrack(ctx, title, artist, relPath, wantServers, s.scanWait())

	s.mu.Lock()
	var finalFavs, finalPlaylists []string
	if cur := s.byID[id]; cur != nil {
		finalFavs = slices.Clone(cur.WantFavorites)
		finalPlaylists = slices.Clone(cur.WantPlaylists)
	}
	s.mu.Unlock()

	if !indexed {
		s.updateTask(id, func(t *Task) {
			if len(finalFavs)+len(finalPlaylists) > 0 {
				t.Status = StatusFailed
				t.Message = "已存好，曲库还没扫到，收藏和歌单没同步；点重试再同步"
				return
			}
			t.Status = StatusDone
			t.Message = "已存好，曲库还没扫到"
		})
		return
	}

	postErr := s.runPostActions(ctx, track.ID, perServer, finalFavs, finalPlaylists)
	s.updateTask(id, func(t *Task) {
		t.TrackID = track.ID
		if postErr != nil {
			t.Status = StatusFailed
			t.Message = "已入库，收藏和歌单有的没同步上；点重试再同步"
			return
		}
		t.Status = StatusDone
		if len(finalFavs)+len(finalPlaylists) > 0 {
			t.Message = "已入库，收藏和歌单已同步"
		} else {
			t.Message = "已入库"
		}
	})
}

// failWith 把任务标成没下成：页面上写 say，原始错误只进日志。
func (s *Service) failWith(id, say string, err error) {
	if err != nil && s.Log != nil {
		s.Log.Warn("入库　出错细节", "任务", id, "错误", err)
	}
	s.failTask(id, say)
}

// serverName 是一台音乐服务器在页面上的名字，取不到时写「音乐服务器」。
func (s *Service) serverName(source string) string {
	if s.Subsonic != nil {
		for _, v := range s.Subsonic.Servers() {
			if v.Source == source && strings.TrimSpace(v.Name) != "" {
				return strings.TrimSpace(v.Name)
			}
		}
	}
	return "音乐服务器"
}

// serversSaid 说找歌要问哪几台：一台写「名字」，几台写「名字」等 N 台。
func (s *Service) serversSaid() string {
	if s.Subsonic == nil {
		return "音乐服务器"
	}
	on := s.Subsonic.EnabledSources()
	switch len(on) {
	case 0:
		return "音乐服务器"
	case 1:
		return "「" + s.serverName(on[0]) + "」"
	}
	return fmt.Sprintf("「%s」等 %d 台", s.serverName(on[0]), len(on))
}

func (s *Service) failTask(id, msg string) {
	snap, ok := s.updateTask(id, func(t *Task) {
		t.Status = StatusFailed
		t.Message = msg
	})
	if ok && s.Log != nil {
		s.Log.Warn("转存　没成", "歌", snap.Title, "歌手", snap.Artist, "原因", msg)
	}
}

func (s *Service) resolveSubsonicSong(ctx context.Context, task Task, preferLossless bool) (source, songID string, matched subsonic.Song, err error) {
	if s.Subsonic == nil {
		return "", "", subsonic.Song{}, errors.New("还没加音乐服务器")
	}
	if src, sid, ok := strings.Cut(task.Key, ":"); ok && strings.HasPrefix(src, subsonic.Prefix) && sid != "" {
		if cl, exists := s.Subsonic.ClientOf(src); exists {
			sg, _ := cl.Song(ctx, sid)
			if sg.ID == "" {
				sg.ID = sid
			}
			return src, sid, sg, nil
		}
	}

	title := strings.TrimSpace(task.Title)
	if title == "" {
		return "", "", subsonic.Song{}, errors.New("缺歌名，没法找")
	}
	sources := s.Subsonic.EnabledSources()
	if len(sources) == 0 {
		return "", "", subsonic.Song{}, errors.New("没有打开的音乐服务器")
	}

	queries := []string{strings.TrimSpace(task.Artist + " " + title)}
	if strings.TrimSpace(task.Artist) != "" {
		queries = append(queries, title)
	}

	bestScore := -1
	var bestSrc string
	var bestSong subsonic.Song

	for _, src := range sources {
		cl, ok := s.Subsonic.ClientOf(src)
		if !ok {
			continue
		}
		for _, q := range queries {
			sctx, cancel := context.WithTimeout(ctx, 10*time.Second)
			songs, serr := cl.Search(sctx, q, 25, 0)
			cancel()
			if serr != nil {
				continue
			}
			for _, sg := range songs {
				score := scoreCandidate(sg, title, task.Artist, preferLossless)
				if score > bestScore {
					bestScore, bestSrc, bestSong = score, src, sg
				}
			}
			if bestScore >= 1000 {
				break
			}
		}
	}
	if bestScore < 0 || bestSong.ID == "" {
		return "", "", subsonic.Song{}, fmt.Errorf("%s里没找到《%s》", s.serversSaid(), title)
	}
	return bestSrc, bestSong.ID, bestSong, nil
}

func scoreCandidate(sg subsonic.Song, wantTitle, wantArtist string, preferLossless bool) int {
	if sg.ID == "" || sg.IsDir || strings.TrimSpace(sg.Title) == "" {
		return -1
	}
	wantPlain, _ := names.SplitTitle(wantTitle)
	gotPlain, _ := names.SplitTitle(sg.Title)
	exactTitle := names.Norm(sg.Title) == names.Norm(wantTitle)
	plainMatch := names.Norm(gotPlain) != "" && names.Norm(gotPlain) == names.Norm(wantPlain)
	if !exactTitle && !plainMatch {
		return -1
	}
	wantVers := names.Versions(wantTitle)
	gotVers := names.Versions(sg.Title + " " + sg.Album)
	for _, v := range wantVers {
		if !slices.Contains(gotVers, v) {
			return -1
		}
	}
	if len(wantVers) == 0 && len(gotVers) > 0 {
		return -1
	}

	candArtist := subsonic.SongArtist(sg)
	if strings.TrimSpace(wantArtist) != "" && candArtist != "" && !names.ArtistMatch(candArtist, wantArtist) {
		return -1
	}

	score := 100
	if exactTitle {
		score += 200
	}
	ext := strings.ToLower(strings.TrimPrefix(sg.Suffix, "."))
	if preferLossless {
		switch {
		case ext == "flac" || ext == "wav":
			score += 1000
		case (ext == "m4a" || ext == "mp4") && sg.BitRate > 400:
			score += 950
		}
		score += min(max(sg.BitRate, 0), 500)
	} else {
		if ext == "mp3" {
			score += 600
		}
		score += min(max(sg.BitRate, 0), 320)
	}
	if sg.CoverArt != "" || sg.AlbumID != "" {
		score += 40
	}
	return score
}

// runPostActions 把收藏和歌单同步到各台服务器。perServer 是各台服务器上这首歌各自的曲目
// （几台服务器扫出来不是同一条时），没列出的用 trackID。
func (s *Service) runPostActions(ctx context.Context, trackID int64, perServer map[string]int64, favTargets, playlistIDs []string) error {
	idOf := func(kind string) int64 {
		if id, ok := perServer[kind]; ok && id != 0 {
			return id
		}
		return trackID
	}
	favBy := map[int64][]string{}
	for _, t := range favTargets {
		id := idOf(t)
		favBy[id] = append(favBy[id], t)
	}
	listBy := map[int64][]string{}
	for _, pid := range playlistIDs {
		kind, _, _ := strings.Cut(pid, "~")
		id := idOf(kind)
		listBy[id] = append(listBy[id], pid)
	}
	var errs []error
	if s.OnImportedFavorites != nil {
		for id, targets := range favBy {
			if err := s.OnImportedFavorites(ctx, id, targets); err != nil {
				errs = append(errs, err)
			}
		}
	}
	if s.OnImportedPlaylists != nil {
		for id, ids := range listBy {
			if err := s.OnImportedPlaylists(ctx, id, ids); err != nil {
				errs = append(errs, err)
			}
		}
	}
	return errors.Join(errs...)
}

func (s *Service) hasCopiesOn(ctx context.Context, trackID int64, servers []string) bool {
	if s.Library == nil || len(servers) == 0 {
		return true
	}
	on := s.Library.On(ctx)
	for _, kind := range servers {
		enabled := slices.ContainsFunc(on, func(srv library.Server) bool { return srv.Kind() == kind })
		if !enabled {
			continue
		}
		if _, ok := s.Library.CopyOn(trackID, kind); !ok {
			return false
		}
	}
	return true
}

func (s *Service) scanWait() time.Duration {
	if s.ScanWait > 0 {
		return s.ScanWait
	}
	return 35 * time.Second
}

// buildDestPath 拼出存放路径；baseDir 是调用方刚核对过可写的存放位置，不在这里再查一次。
func (s *Service) buildDestPath(baseDir string, cfg Settings, artist, album, title string, trackNo int, ext string) (abs, rel string, hasAlbumDir bool) {
	safeTitle := sanitizeSegment(title, "未命名歌曲")
	safeArtist := sanitizeSegment(artist, "")
	artistDir := safeArtist
	if artistDir == "" {
		artistDir = "未知歌手"
	}
	albumDir := sanitizeSegment(album, "单曲")

	artistTitle := safeTitle + ext
	if safeArtist != "" {
		artistTitle = safeArtist + " - " + safeTitle + ext
	}
	titleArtist := safeTitle + ext
	if safeArtist != "" {
		titleArtist = safeTitle + " - " + safeArtist + ext
	}
	trackTitle := artistTitle
	if trackNo > 0 && trackNo < 1000 {
		trackTitle = fmt.Sprintf("%02d - %s%s", trackNo, safeTitle, ext)
	}

	var parts []string
	if cfg.Subdir != "" {
		parts = append(parts, strings.Split(cfg.Subdir, "/")...)
	}

	switch validLayout(cfg.Layout) {
	case LayoutTitleFirst:
		parts = append(parts, titleArtist)
	case LayoutArtistDir:
		parts = append(parts, artistDir, artistTitle)
	case LayoutNested:
		parts = append(parts, artistDir, albumDir, artistTitle)
		hasAlbumDir = true
	case LayoutTrackNested:
		parts = append(parts, artistDir, albumDir, trackTitle)
		hasAlbumDir = true
	default:
		parts = append(parts, artistTitle)
	}

	rel = strings.Join(parts, "/")
	abs = filepath.Join(append([]string{baseDir}, parts...)...)

	// 若目标路径已存在其他同名不同曲文件，按序号避让避免静默覆盖无关曲目
	if fi, err := os.Stat(abs); err == nil && fi.Size() > 0 {
		if m, merr := audio.ReadFile(abs, ext); merr == nil && m.Title != "" && names.Norm(m.Title) != names.Norm(title) {
			stem := strings.TrimSuffix(abs, ext)
			relStem := strings.TrimSuffix(rel, ext)
			for i := 2; i <= 20; i++ {
				cand := stem + " (" + strconv.Itoa(i) + ")" + ext
				if _, cerr := os.Stat(cand); errors.Is(cerr, os.ErrNotExist) {
					abs = cand
					rel = relStem + " (" + strconv.Itoa(i) + ")" + ext
					break
				}
			}
		}
	}
	return abs, rel, hasAlbumDir
}

func sanitizeSegment(raw, fallback string) string {
	s := strings.Map(func(r rune) rune {
		if r == 0 || unicode.IsControl(r) {
			return -1
		}
		switch r {
		case '/', '\\', ':', '*', '?', '"', '<', '>', '|':
			return ' '
		}
		return r
	}, raw)
	s = strings.Join(strings.Fields(s), " ")
	s = strings.Trim(s, ". ")
	if rs := []rune(s); len(rs) > 80 {
		s = strings.Trim(string(rs[:80]), ". ")
	}
	if s == "" || s == "." || s == ".." {
		return fallback
	}
	return s
}

func writeCompanionFile(destPath string, content []byte) {
	dir := filepath.Dir(destPath)
	tmp, err := os.CreateTemp(dir, ".tf-aux-*")
	if err != nil {
		return
	}
	tmpName := tmp.Name()
	if _, err := tmp.Write(content); err != nil {
		tmp.Close()
		_ = os.Remove(tmpName)
		return
	}
	_ = tmp.Chmod(0o644)
	if err := tmp.Close(); err != nil {
		_ = os.Remove(tmpName)
		return
	}
	if err := os.Rename(tmpName, destPath); err != nil {
		_ = os.Remove(tmpName)
	}
}

func mergeSongMeta(primary, fallback subsonic.Song) subsonic.Song {
	if primary.Title == "" {
		primary.Title = fallback.Title
	}
	if primary.Artist == "" {
		primary.Artist = fallback.Artist
	}
	if primary.DisplayArtist == "" {
		primary.DisplayArtist = fallback.DisplayArtist
	}
	if len(primary.Artists) == 0 {
		primary.Artists = fallback.Artists
	}
	if primary.Album == "" {
		primary.Album = fallback.Album
	}
	if primary.AlbumID == "" {
		primary.AlbumID = fallback.AlbumID
	}
	if primary.ArtistID == "" {
		primary.ArtistID = fallback.ArtistID
	}
	if primary.CoverArt == "" {
		primary.CoverArt = fallback.CoverArt
	}
	if primary.Suffix == "" {
		primary.Suffix = fallback.Suffix
	}
	if primary.Track == 0 {
		primary.Track = fallback.Track
	}
	if primary.DiscNumber == 0 {
		primary.DiscNumber = fallback.DiscNumber
	}
	if primary.Year == 0 {
		primary.Year = fallback.Year
	}
	if primary.Path == "" {
		primary.Path = fallback.Path
	}
	return primary
}

func firstArtist(artist string) string {
	for _, sep := range []string{" / ", "/", "、", "&"} {
		if a, _, ok := strings.Cut(artist, sep); ok && strings.TrimSpace(a) != "" {
			return strings.TrimSpace(a)
		}
	}
	return strings.TrimSpace(artist)
}

func sourceOfKey(key string) string {
	src, _, ok := strings.Cut(key, ":")
	if ok {
		return src
	}
	return ""
}

func (s *Service) originOfKey(key string) string {
	src, id, ok := strings.Cut(key, ":")
	if ok && strings.HasPrefix(src, subsonic.Prefix) {
		if s.Subsonic != nil {
			return s.Subsonic.ResolveIDOrigin(src, id)
		}
		return subsonic.ResolveIDOrigin("", id)
	}
	return ""
}

func collectTargetServers(favTargets, playlistIDs []string) []string {
	var out []string
	for _, t := range favTargets {
		if t != "" && t != "local" {
			out = append(out, t)
		}
	}
	for _, pid := range playlistIDs {
		if strings.HasPrefix(pid, "local:") {
			continue
		}
		if kind, _, ok := strings.Cut(pid, "~"); ok && kind != "" && kind != "local" {
			out = append(out, kind)
		}
	}
	return compactStrings(out)
}

func compactStrings(in []string) []string {
	var out []string
	for _, s := range in {
		s = strings.TrimSpace(s)
		if s != "" && !slices.Contains(out, s) {
			out = append(out, s)
		}
	}
	return out
}

func cloneTask(t *Task) Task {
	c := *t
	c.WantFavorites = slices.Clone(t.WantFavorites)
	c.WantPlaylists = slices.Clone(t.WantPlaylists)
	return c
}

func newTaskID() string {
	var b [6]byte
	_, _ = rand.Read(b[:])
	return hex.EncodeToString(b[:])
}
