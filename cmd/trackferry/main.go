// Command trackferry runs the TrackFerry home song-request service.
package main

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"net"
	"net/http"
	"os"
	"os/signal"
	"path/filepath"
	"runtime"
	"slices"
	"strings"
	"syscall"
	"time"
	_ "time/tzdata" // the runtime image has no zoneinfo
	"trackferry/funding"
	"trackferry/internal/cast"
	"trackferry/internal/comments"
	"trackferry/internal/fill"
	"trackferry/internal/netcover"
	"trackferry/internal/tv"
	"unicode/utf8"

	"trackferry/internal/acquire"
	"trackferry/internal/aimode"
	"trackferry/internal/api"
	"trackferry/internal/auth"
	"trackferry/internal/cache"
	"trackferry/internal/config"
	"trackferry/internal/feiniu"
	"trackferry/internal/fscheck"
	"trackferry/internal/home"
	"trackferry/internal/hooks"
	"trackferry/internal/intent"
	"trackferry/internal/library"
	"trackferry/internal/lists"
	"trackferry/internal/live"
	"trackferry/internal/logx"
	"trackferry/internal/lxsource"
	"trackferry/internal/mediasrv"
	"trackferry/internal/observe"
	"trackferry/internal/online"
	"trackferry/internal/privs"
	"trackferry/internal/relay"
	"trackferry/internal/routing"
	"trackferry/internal/space"
	"trackferry/internal/store"
	"trackferry/internal/stream"
	"trackferry/internal/subsonic"
	"trackferry/internal/takeover"
	"trackferry/internal/update"
	"trackferry/internal/webui"
	"trackferry/internal/xiaomi"
)

// Set at build time with -ldflags "-X main.version=... -X main.commit=...".
var (
	version = "dev"
	commit  = "unknown"
	repo    = "madrays/trackferry" // where releases are published
)

func main() {
	cmd := "serve"
	if len(os.Args) > 1 {
		cmd = os.Args[1]
	}
	// Before anything in the data folder is read, let alone run.
	if err := drop(cmd); err != nil {
		fmt.Fprintln(os.Stderr, "trackferry:", err)
		os.Exit(1)
	}
	var err error
	switch cmd {
	case "serve", "setup-code", "reset-admin":
		launch(cmd == "serve")
	}
	switch cmd {
	case "serve":
		err = serve()
	case "relay":
		err = runRelay()
	case "healthcheck":
		err = healthcheck()
	case "setup-code":
		err = setupCode()
	case "reset-admin":
		err = resetAdmin()
	case "version":
		fmt.Printf("trackferry %s (%s)\n", version, commit)
	default:
		err = fmt.Errorf("unknown command %q (want serve, relay, healthcheck, setup-code, reset-admin or version)", cmd)
	}
	if errors.Is(err, errRestart) {
		err = update.Relaunch(handOver)
	}
	if err != nil {
		fmt.Fprintln(os.Stderr, "trackferry:", err)
		os.Exit(1)
	}
}

// dataMount is where the image keeps its data; only this and the relay's volume are ever
// given away, whatever a configuration file says.
const dataMount = "/data"

// cacheMount is where the kept online songs go when a folder was mounted for them. The image
// has no /cache, so the folder above exists only then.
const cacheMount = "/cache/trackferry"

// acquireCachePlace 说「缓存目录」这一项指向哪里，返回空的 root 就表示不列这一项。
//
// 优先用 TRACKFERRY_CACHE_DIR：飞牛包是软链实现缓存目录的，程序眼里路径没变，
// 但转存要让人看见这块盘，所以包脚本把应用设置里选的目录显式传进来。
// 没设时退回 Docker 的老约定 /cache/trackferry；两处都没有就返回空，
// 界面上那一项自然不出现（acquire 只列已挂载的位置）。
func acquireCachePlace(dataDir string) (root, label, says string) {
	if d := cacheDirSetting(dataDir); d != "" {
		if filepath.Clean(d) == filepath.Clean(dataDir) {
			return "", "", "" // 就是数据目录那块盘，别和下面那一项重复
		}
		return filepath.Join(d, "downloads"), "缓存目录",
			"应用设置里选的缓存目录下的 downloads，不占缓存上限，也不会被清理"
	}
	if isDir(filepath.Dir(cacheMount)) {
		return filepath.Join(cacheMount, "downloads"), "缓存目录",
			"挂给缓存的那块盘里的 trackferry/downloads，不占缓存上限，也不会被清理"
	}
	return "", "", ""
}

// cacheDirSetting 是应用设置里选的缓存目录，没有或不可用时是空串。
//
// 两个来源，任一可用即可：
//  1. TRACKFERRY_CACHE_DIR：Docker 在 compose 里设的，或 fpk 启动脚本 export 的；
//  2. 数据目录旁边的 cache_dir 文件：飞牛的应用设置把选的目录写在这里。
//
// 第二个来源是必须的：飞牛装完后不保证 cmd/ 还在（安装、改设置那会儿才临时跑一次
// 脚本），光靠脚本 export，抢先更新或者应用中心自己拉起进程时就传不进来。
// 程序自己读这个文件，装完立刻生效，不用重装应用包。
func cacheDirSetting(dataDir string) string {
	if d := strings.TrimSpace(os.Getenv("TRACKFERRY_CACHE_DIR")); d != "" && isDir(d) {
		return d
	}
	// dataDir 是 <应用数据目录>/data，设置文件就在它的上一级。
	for _, name := range []string{"cache_dir", "cache-dir"} {
		b, err := os.ReadFile(filepath.Join(filepath.Dir(dataDir), name))
		if err != nil {
			continue
		}
		if d := strings.TrimSpace(string(b)); d != "" && isDir(d) {
			return d
		}
	}
	return ""
}

// packageCache 是飞牛应用设置里另选的缓存目录；没另选、或就是数据目录那块时为空。
func packageCache(dataDir string) string {
	d := cacheDirSetting(dataDir)
	if d == "" || filepath.Clean(d) == filepath.Clean(dataDir) || filepath.Clean(d) == filepath.Clean(filepath.Dir(dataDir)) {
		return ""
	}
	return d
}

func isDir(p string) bool {
	fi, err := os.Lstat(p)
	return err == nil && fi.IsDir()
}

// openCache 按设置把听过的歌放进 at 里选的那个位置；那里写不进去就放另一个，记下原因。
// at 为空：没有缓存目录，只能放在 data/cache。
func openCache(data string, on bool, place string, at map[string]string, log *slog.Logger) (*cache.Cache, error) {
	dir := filepath.Join(data, "cache")
	if at == nil {
		return cache.Open(dir, "", on, log)
	}
	want, other := "cache", "data"
	if place == "data" {
		want, other = "data", "cache"
	}
	c, err := cache.Open(dir, at[want], on, log)
	if err == nil {
		return c, nil
	}
	name := map[string]string{"cache": "缓存目录", "data": "数据目录"}
	fix := fmt.Sprintf("给身份 %d:%d 写权限，然后重启", os.Getuid(), os.Getgid())
	log.Warn("缓存　听过的歌放不进"+name[want]+"，这次放在"+name[other], "原因", err, "解决", fix)
	c, err = cache.Open(dir, at[other], on, log)
	if c != nil {
		c.Unmounted(name[want] + "写不进去，" + fix)
	}
	return c, err
}

// linkedInto 说 data 下的 name 是不是飞牛启动脚本软链进缓存目录 pkg 的那个文件夹。
// 脚本没搬成（目录没授权）时它还是数据目录里的普通文件夹，那就不算。
func linkedInto(dataDir, name, pkg string) bool {
	if pkg == "" {
		return false
	}
	p := filepath.Join(dataDir, name)
	if fi, err := os.Lstat(p); err != nil || fi.Mode()&os.ModeSymlink == 0 {
		return false
	}
	r, err := filepath.EvalSymlinks(p)
	if err != nil {
		return false
	}
	if pr, err := filepath.EvalSymlinks(pkg); err == nil {
		pkg = pr
	}
	rel, err := filepath.Rel(pkg, r)
	return err == nil && rel != ".." && !strings.HasPrefix(rel, "../")
}

// drop leaves root behind, after handing over the folders the command is the owner of.
func drop(cmd string) error {
	var dirs []string
	switch cmd {
	case "serve":
		dirs = []string{dataMount, filepath.Dir(relay.Socket)}
		if os.Geteuid() == 0 && isDir(filepath.Dir(cacheMount)) { // never the mount itself: it may hold other things
			os.Mkdir(cacheMount, 0o700)
			dirs = append(dirs, cacheMount)
		}
	case "relay":
		dirs = []string{filepath.Dir(relay.Socket)}
	}
	err := privs.Drop(dirs...)
	if errors.Is(err, privs.ErrCannotDrop) && cmd != "healthcheck" {
		logx.Banner(os.Stderr, "启动不了：不能切换到普通身份",
			logx.Row{Name: "原因", Value: err.Error()},
			logx.Row{Name: "解决", Value: "compose.yaml 里加 cap_add: [CHOWN, DAC_OVERRIDE, SETGID, SETUID]"},
			logx.Row{Name: "或者", Value: "用 user 指定身份，并把 data 的属主改成它"})
	}
	return err
}

// errRestart asks main to start again, into an update.
var errRestart = errors.New("restart")

// handOver replaces this process, keeping its process ID and arguments, the name it was started
// by among them: a package's scripts know their program by its command line.
func handOver(path string, env []string) error {
	args := append([]string{os.Args[0]}, os.Args[1:]...)
	return syscall.Exec(path, args, env)
}

// launch runs the version installed from the settings page, if there is one.
func launch(serving bool) {
	cfg, err := config.Load(configPath())
	if err != nil {
		return // the command reports it
	}
	if note := update.Launch(cfg.DataDir, version, serving, handOver); note != "" {
		newLog().Warn("更新　" + note)
	}
}

func configPath() string {
	if p := os.Getenv("TRACKFERRY_CONFIG"); p != "" {
		return p
	}
	return "/data/config.yaml"
}

func newLog() *slog.Logger {
	return logx.New(os.Stdout, os.Getenv("TRACKFERRY_LOG"), os.Getenv("TRACKFERRY_DEBUG") != "")
}

// writable explains a data folder that the identity we run as cannot write, and that could
// not be given to it: the container was told who to be, or the mount refuses.
func writable(dir string) error {
	d := fscheck.CheckData(dir)
	if d.Writable {
		return nil
	}
	logx.Banner(os.Stderr, "启动不了：数据目录不可写",
		logx.Row{Name: "目录", Value: dir + "（compose.yaml 同级的 data）"},
		logx.Row{Name: "原因", Value: d.Error},
		logx.Row{Name: "解决", Value: fmt.Sprintf("在 compose.yaml 所在目录执行 sudo chown -R %d:%d data", os.Getuid(), os.Getgid())},
		logx.Row{Name: "然后", Value: "docker compose restart"},
		logx.Row{Name: "或者", Value: "换成最新的 compose.yaml（没有 user 一行），启动时会自动处理"})
	return errors.New("data directory is not writable: " + d.Error)
}

func serve() error {
	log := newLog()
	ctx, stop := signal.NotifyContext(context.Background(), syscall.SIGINT, syscall.SIGTERM)
	defer stop()

	cfg, err := config.Load(configPath())
	if err != nil {
		return err
	}
	if err := writable(cfg.DataDir); err != nil {
		return err
	}
	logRing := logx.NewRing(1000, filepath.Join(cfg.DataDir, "events.jsonl"))
	log = logx.NewWithRing(os.Stdout, os.Getenv("TRACKFERRY_LOG"), os.Getenv("TRACKFERRY_DEBUG") != "", logRing)
	st, err := store.Open(ctx, filepath.Join(cfg.DataDir, "trackferry.db"))
	if err != nil {
		return err
	}
	defer st.Close()
	boot, err := st.RecordBoot(ctx, version, commit, time.Now())
	if err != nil {
		return err
	}
	token, err := api.LoadOrCreateToken(filepath.Join(cfg.DataDir, "private", "admin_token"))
	if err != nil {
		return err
	}

	private := filepath.Join(cfg.DataDir, "private")
	setupCodePath := filepath.Join(private, "setup_code")
	firstCode := ""
	// Deliberately logged: whoever can read the container log owns the install.
	showCode := func(code string) { logx.SetupCode(os.Stdout, code, cfg.PublicBaseURL) }
	if _, err := st.AdminCredential(ctx); errors.Is(err, store.ErrNotFound) {
		if firstCode, err = auth.LoadOrCreateSetupCode(setupCodePath); err != nil {
			return err
		}
	} else if err != nil {
		return err
	}
	sink := func(ctx context.Context, found []xiaomi.Device) error {
		devs := make([]store.DiscoveredDevice, 0, len(found))
		for _, d := range found {
			devs = append(devs, store.DiscoveredDevice{DeviceID: d.DeviceID, Name: d.Name, Alias: d.Alias,
				Model: d.Model, Hardware: d.Hardware, MiotDID: d.MiotDID, Presence: d.Presence})
		}
		res, err := st.SyncDevices(ctx, devs, time.Now())
		if err == nil {
			log.Info("音箱　列表已保存", "新增", res.Added, "更新", res.Updated, "不见了", res.Missing)
		}
		return err
	}
	xm, err := xiaomi.NewManager(xiaomi.NewClient(xiaomi.DefaultEndpoints), filepath.Join(private, "xiaomi.json"), sink, log)
	if err != nil {
		return err
	}
	go xm.Run(ctx)
	hub := live.New()
	// 页面里改过的地址存在设置里，优先于配置文件；这样装完能自己修，不用改文件重启。
	// 部署时写的那个另外记着：页面上「恢复成部署配置」要回到它，而不是回到刚存的值。
	deployURL := cfg.PublicBaseURL
	if v, err := st.Setting(ctx, api.SettingPublicURL); err == nil && strings.TrimSpace(v) != "" {
		cfg.PublicBaseURL = strings.TrimRight(strings.TrimSpace(v), "/")
	}
	streams := stream.New(cfg.PublicBaseURL, cfg.MusicDir)
	streams.Log = log
	// One limit for everything cached: online songs, converted MP3s, cover pictures, small covers.
	limitMB, keepSongs := cacheSettings(ctx, st)
	// The converted copies go in the data folder, or on the disk mounted for the cache when
	// so chosen (#55): one can then keep them off a small system disk.
	pkgCache := packageCache(cfg.DataDir)
	mp3Data, mp3Cache := filepath.Join(cfg.DataDir, "mp3"), ""
	if linkedInto(cfg.DataDir, "mp3", pkgCache) {
		// 飞牛包：启动脚本把 data/mp3 软链到了缓存目录，选数据目录时另放在 data/mp3-data
		mp3Data, mp3Cache = filepath.Join(cfg.DataDir, "mp3-data"), filepath.Join(cfg.DataDir, "mp3")
	} else if isDir(filepath.Dir(cacheMount)) {
		if d := filepath.Join(cacheMount, "mp3"); os.MkdirAll(d, 0o755) == nil && fscheck.CheckData(d).Writable {
			mp3Cache = d
		}
	}
	placed, _ := st.Setting(ctx, api.SettingTranscode)
	if placed == "" && pkgCache != "" {
		placed = "cache" // 飞牛包没选过时照旧放缓存目录
	}
	mp3Dir, mp3Place := api.TranscodePlace(placed, mp3Data, mp3Cache)
	if placed == "cache" && mp3Place != "cache" {
		log.Warn("缓存　转码的文件设在缓存目录，但缓存目录没挂上或写不进去，这次放在数据目录", "目录", mp3Dir)
	}
	var streamsMP3 *stream.MP3
	spaces := []api.Space{
		{Kind: "mp3", Path: mp3Data, Files: space.Files{Where: func() string { return streamsMP3.Where() }, Top: true, Match: stream.Converted}},
		{Kind: "covers", Path: filepath.Join(cfg.DataDir, "netcovers"), Files: space.Files{Dir: filepath.Join(cfg.DataDir, "netcovers")}},
		{Kind: "thumbs", Path: filepath.Join(cfg.DataDir, "thumbs"), Files: space.Files{Dir: filepath.Join(cfg.DataDir, "thumbs")}},
	}
	budget := space.New(limitMB)
	for _, p := range spaces {
		budget.Add(p.Files)
	}
	spaces = append(spaces, api.Space{Kind: "db", Path: filepath.Join(cfg.DataDir, "trackferry.db")})
	// Without ffmpeg it still keeps what 飞牛音乐 converts.
	ff := stream.FindFFmpeg(cfg.FFmpeg)
	streams.MP3 = stream.NewMP3(ff, mp3Dir, 0)
	streams.MP3.Grew = budget.Grew
	streamsMP3 = streams.MP3
	if ff != "" {
		log.Info("转码　找到 ffmpeg，音箱可以打开“无损转 MP3”", "路径", ff)
	} else if cfg.FFmpeg != "" {
		log.Warn("转码　配置的 ffmpeg 找不到，“无损转 MP3”不可用", "配置", cfg.FFmpeg)
	}
	if streams.Ready() != nil {
		log.Warn("配置　没有填 TRACKFERRY_URL，音箱取不到歌，接管不会开始")
	}
	if err := st.FailRunningRuns(ctx, time.Now()); err != nil {
		return err
	}
	engine := takeover.New(xm, st, log, takeover.DefaultTiming)
	engine.Style = func(id string) string {
		d, err := st.Device(ctx, id)
		if err != nil {
			return takeover.HushNormal
		}
		return takeover.HushStyle(d.Hush, d.Hardware, d.MiotDID)
	}
	engine.Floor = func(id string) int {
		if d, err := st.Device(ctx, id); err == nil {
			if n, ok := xiaomi.VolumeFloor(d.Hardware); ok {
				return n
			}
		}
		return takeover.DefaultFloor
	}
	engine.Deep = func(c context.Context, id string, on bool) error {
		d, err := st.Device(ctx, id)
		if err != nil || !xiaomi.CanHush(d.Hardware, d.MiotDID) {
			return nil
		}
		return xm.Hush(c, d.Hardware, d.MiotDID, on)
	}
	go func() { // what the first request would otherwise wait for
		defer logx.Recover(log, "音箱")
		devs, _ := st.Devices(ctx)
		for _, d := range devs {
			if !d.InAccount || d.Mode != store.ModeTakeover {
				continue
			}
			if engine.Style(d.DeviceID) != takeover.HushNormal {
				xm.WarmHome(ctx)
			}
		}
	}()
	go engine.Refresh(ctx, func() (out []string) {
		devs, _ := st.Devices(ctx)
		for _, d := range devs {
			if d.InAccount && d.Mode == store.ModeTakeover {
				out = append(out, d.DeviceID)
			}
		}
		return out
	})
	go engine.RecoverVolumes(ctx) // a crash mid-takeover must not leave a speaker muted
	lib := library.New(cfg.MusicDir, st, log)
	lib.SetFormatPrefs(library.LoadFormatPrefs(ctx, st))
	lib.SetThumbs(filepath.Join(cfg.DataDir, "thumbs"), budget.Grew) // small covers of the music folder
	fn, err := feiniu.NewManager(filepath.Join(private, "feiniu.json"))
	if err != nil {
		return err
	}
	navidrome, err := mediasrv.NewNavidrome(private)
	if err != nil {
		log.Warn("曲库　Navidrome 的登录记录读不出来，按没连接处理")
	}
	jellyfin, err := mediasrv.NewJellyfin(private, version)
	if err != nil {
		log.Warn("曲库　Jellyfin 的登录记录读不出来，按没连接处理")
	}
	emby, err := mediasrv.NewEmby(private, version)
	if err != nil {
		log.Warn("曲库　Emby 的登录记录读不出来，按没连接处理")
	}
	lib.Servers = []library.Server{library.Feiniu{FeiniuAPI: fn}, navidrome, jellyfin, emby}
	// 飞牛应用包没有音乐文件夹；容器里只有真挂进来的 /music 才算。
	lib.FolderBlock = library.FolderCheck(cfg.MusicDir, os.Getenv("TRACKFERRY_PACKAGED") != "")
	for _, srv := range lib.Servers {
		streams.RemotePrefixes = append(streams.RemotePrefixes, srv.Prefix())
	}
	// A song several servers hold plays from the copy asked for; when that server does not
	// answer, from the next copy (of the same format: the speaker was told the type).
	type copyAt struct {
		srv library.Server
		t   store.TrackRow
	}
	copies := func(rel string) []copyAt {
		var out []copyAt
		for _, t := range lib.CopiesAt(rel) {
			if srv := lib.ServerOf(t.Path); srv != nil && t.GUID != "" && srv.Ready() {
				out = append(out, copyAt{srv, t})
			}
		}
		return out
	}
	streams.Remote = func(rel string) (stream.Opener, string) {
		all := copies(rel)
		if len(all) == 0 {
			return nil, ""
		}
		format := all[0].t.Format
		all = slices.DeleteFunc(all, func(c copyAt) bool { return c.t.Format != format })
		ext := format
		if ext == "alac" {
			ext = "m4a"
		}
		return func(ctx context.Context, rng string) (resp *http.Response, err error) {
			for i, c := range all {
				if resp, err = c.srv.Open(ctx, c.t.GUID, rng); err == nil || ctx.Err() != nil {
					if err == nil && i > 0 {
						log.Info("曲库　换一份放", "歌", c.t.Title, "从", c.srv.Name())
					}
					return resp, err
				}
			}
			return nil, err
		}, "." + ext
	}
	streams.Transcode = func(ctx context.Context, rel string, kbps int, w io.Writer) error {
		all := copies(rel)
		if len(all) == 0 {
			return errors.New("曲库服务器里没有这首歌，或者没连上")
		}
		var err error
		for _, c := range all {
			cw := &countWriter{w: w}
			var short time.Duration
			short, err = c.srv.MP3(ctx, c.t.GUID, kbps, c.t.SampleRate, cw)
			if err == nil && short > 0 {
				log.Info("转码　服务器转成 MP3，最后一段没给，结尾短一点", "服务器", c.srv.Name(), "歌", c.t.Title, "码率", kbps, "短了秒", fmt.Sprintf("%.1f", short.Seconds()))
			}
			if err == nil || ctx.Err() != nil || cw.n > 0 { // once bytes went out, another copy cannot follow on
				return err
			}
		}
		return err
	}
	go fn.Run(ctx)
	shelf := &lists.Service{St: st, Lib: lib, Log: log, DefaultCover: webui.DefaultPlaylistCover()}
	// Before the library loads: favourites kept here show on it from the first read.
	if err := shelf.Start(ctx); err != nil {
		log.Warn("列表　收藏和歌单没准备好", "原因", err)
	}
	go lib.Run(ctx)
	client := online.Client()
	netease := &online.Netease{Client: client, File: filepath.Join(private, "netease.json")}
	if err := netease.Load(); err != nil {
		log.Warn("网易云　登录记录读不出来，按没登录处理")
	}
	go netease.Run(ctx)
	// 洛雪（LX Music）自定义源：只负责把平台压着的歌换成可播地址，搜索仍由平台自己做。
	// 脚本自己的请求走 PublicClient：音乐接口在公网上，域名事先不知道，但内网一律不许进。
	platforms := []online.Source{&online.Kuwo{Client: client}, &online.Kugou{Client: client}, &online.Migu{Client: client}, netease}
	if cfg.LXSource != "" {
		lx, lxErr := lxsource.Load(ctx, cfg.LXSource, filepath.Join(private, "lx_source.js"), online.PublicClient(), log)
		if lxErr != nil {
			log.Warn("音源　洛雪音源没起来，这次只用平台自己的地址", "原因", lxErr)
			online.NoteLXFailed(lxErr) // 设置页那一行照实说原因，不用翻日志
		} else {
			for i, s := range platforms {
				platforms[i] = online.WrapLX(s, lx)
			}
			var covered []string
			for _, p := range lx.Platforms() {
				covered = append(covered, p.Key)
			}
			log.Info("音源　洛雪音源已就绪", "音源", lx.Label(), "平台", strings.Join(covered, "、"))
			online.NoteLX(lx.Label(), covered)
		}
	}
	sources := online.New(log, client, platforms...)
	// Online songs once shown stay playable by their key: across restarts, and long after the search.
	sources.Remember = func(songs map[string]online.Saved) {
		rows := make(map[string]string, len(songs))
		for k, v := range songs {
			if b, err := json.Marshal(v); err == nil {
				rows[k] = string(b)
			}
		}
		if err := st.RememberOnline(context.Background(), rows); err != nil {
			log.Warn("音源　搜到的歌没记下来", "原因", err)
		}
	}
	sources.Recall = func(key string) (online.Saved, bool) {
		var saved online.Saved
		row, ok, err := st.RecallOnline(context.Background(), key)
		if err != nil || !ok || json.Unmarshal([]byte(row), &saved) != nil {
			return online.Saved{}, false
		}
		return saved, true
	}
	// The music servers people added join the platforms before their switches are read.
	servers, err := subsonic.Open(filepath.Join(private, "subsonic.json"), sources)
	if err != nil {
		log.Warn("Subsonic　服务器列表读不出来，按没加过处理")
	}
	shelf.Online = sources
	shelf.Origins = servers
	shelf.Netease, shelf.Charts = netease, &online.ChartReader{Client: client, Netease: netease}
	shelf.Catalog = &online.Catalog{Online: sources, Kuwo: &online.KuwoCatalog{Client: client}, Netease: netease}
	acq := acquire.New("", st, lib, sources, servers, log)
	// 下载存到哪：优先识别应用设置里配置的缓存目录（含飞牛软链）或 Docker 已有挂载；没挂载的不列出来。
	cacheRoot, cacheLabel, cacheSays := acquireCachePlace(cfg.DataDir)
	acq.Places = []acquire.Place{
		{ID: "music", Label: "音乐文件夹", Root: cfg.MusicDir, Says: "挂成曲库的音乐文件夹，存进去的歌 TrackFerry 自己的曲库也能扫到", Default: true,
			ReadOnlyFix: "compose.yaml 里这一行挂载末尾是 :ro（只读），去掉 :ro 后重新启动；写进去的文件属主跟 PUID / PGID 走"},
		{ID: "cache", Label: cacheLabel, Root: cacheRoot, Says: cacheSays, Make: true},
		{ID: "data", Label: "数据目录", Root: filepath.Join(cfg.DataDir, "downloads"), Says: "data/downloads，和数据库在同一块盘；要让曲库服务器扫到，得把这个文件夹也加进它的媒体库", Make: true},
	}
	acq.OnImportedFavorites = func(c context.Context, trackID int64, targets []string) error {
		res, werr := shelf.WriteFavorites(c, lists.Song{Track: trackID}, true, targets)
		if werr != nil {
			return werr
		}
		_, _, failed := lists.WriteCounts(res)
		if len(failed) > 0 {
			return fmt.Errorf("%s 收藏未更新", strings.Join(failed, "、"))
		}
		return nil
	}
	acq.OnImportedPlaylists = func(c context.Context, trackID int64, playlistIDs []string) error {
		res := shelf.WritePlaylists(c, lists.Song{Track: trackID}, playlistIDs, true)
		_, _, failed := lists.WriteCounts(res)
		if len(failed) > 0 {
			return fmt.Errorf("%s 歌单未写入", strings.Join(failed, "、"))
		}
		return nil
	}
	acq.Start(ctx)
	shelf.Acquire = acq
	pushes := &hooks.Service{File: filepath.Join(private, "hooks.json"), Log: log}
	if err := pushes.Load(); err != nil {
		log.Warn("推送　私有配置无法读取")
	}
	shelf.Event = pushes.Emit
	go shelf.Run(ctx) // 网易云 playlists copied here are read again once a day
	router := &routing.Router{Library: lib, Online: sources, Log: log, Openable: streams.Openable}
	covers := netcover.New(filepath.Join(cfg.DataDir, "netcovers"), client)
	covers.Grew = budget.Grew
	filler := fill.New(lib, st, sources, log)
	go filler.Run(ctx)
	router.LoadSettings(ctx, st)
	// 听过的歌两个位置各放哪个文件夹（交给 cache.Open/Move，空串是缓存自己的 data/cache）
	var songsAt map[string]string
	cacheDisk := ""
	if linkedInto(cfg.DataDir, "cache", pkgCache) {
		// 飞牛包：data/cache 软链到了缓存目录，选数据目录时放在 data/heard
		songsAt = map[string]string{"cache": "", "data": filepath.Join(cfg.DataDir, "heard")}
	} else if isDir(filepath.Dir(cacheMount)) {
		songsAt, cacheDisk = map[string]string{"cache": cacheMount, "data": ""}, cacheMount
	}
	songsPlace, _ := st.Setting(ctx, api.SettingSongsPlace)
	kept, err := openCache(cfg.DataDir, keepSongs, songsPlace, songsAt, log)
	if err != nil {
		log.Warn("缓存　打不开，这次不用", "原因", err)
	} else {
		router.Cached = kept.Find
		router.CachedKey = kept.FindKey
		kept.Grew = budget.Grew
		budget.Add(kept)
	}
	go budget.Trim() // a limit made smaller, or shared now, holds from the start
	speakerName := func(id string) string {
		d, err := st.Device(ctx, id)
		if err != nil {
			return ""
		}
		if d.Alias != "" {
			return d.Alias
		}
		return d.Name
	}
	// athome: a song from a music server people added that they did not ask to keep here.
	athome := func(source string) bool { return sources.Shapes(source) && !servers.Keeps(source) }
	dispatcher := &takeover.Dispatcher{Live: hub, Name: speakerName, Engine: engine, Store: st, Router: router, Streams: streams, Log: log,
		// Lossless songs reach it as MP3 when it is set so, or is a model known to stay silent on
		// them. What cannot be converted (no ffmpeg, not 飞牛's) is played as it is.
		MP3: func(id string) bool {
			d, err := st.Device(context.Background(), id)
			if err != nil {
				return false
			}
			if xiaomi.WantsMP3(d.Hardware, d.MP3, d.MP3Off) {
				return true
			}
			// 双地址下音箱走在外线路时，无损默认先转成 320k MP3；已明确关闭「无损转 MP3」的尊重用户选择。
			if streams.HasBothBases() && !d.MP3Off {
				if d.RoutePin == store.RouteAway || (d.RoutePin == store.RouteAuto && d.RouteLearned == store.RouteAway) {
					return true
				}
			}
			return false
		},
		Allowed: func(id string) bool {
			name := speakerName(id)
			return name != "" && cfg.TakeoverAllowed(name)
		},
		Online: func(ctx context.Context, key string) (*routing.Route, error) {
			if router.Online == nil {
				return nil, errors.New("在线音源没有开")
			}
			f, err := router.TakeOnline(ctx, key, "", "")
			if err != nil {
				return nil, err
			}
			return routing.FromOnline(f), nil
		},
		Open: func(rt *routing.Route, p online.Player) stream.Opener {
			f := rt.Found()
			if p.Format == "" && sources.Shapes(f.Candidate.Source) && sources.Quality() == online.Standard {
				p.Format = "mp3"
			}
			remote := sources.OpenerFor(f, p)
			if kept == nil {
				return remote
			}
			if p.Format == "" && sources.Shapes(f.Candidate.Source) && f.Candidate.Format != "mp3" && p.Takes(f.Candidate.Format) {
				return kept.PreferRemote(f, p, remote)
			}
			return kept.Opener(f, p, remote)
		},
		Keep: func(rt *routing.Route) {
			if kept == nil || athome(rt.Found().Candidate.Source) {
				return
			}
			defer logx.Recover(log, "缓存")
			kctx, cancel := context.WithTimeout(ctx, 10*time.Minute)
			defer cancel()
			f := rt.Found()
			form := ""
			open := sources.Opener(f)
			original := false
			if sources.Shapes(f.Candidate.Source) {
				form = "mp3"
				if servers.KeepsOriginal(f.Candidate.Source) && cache.Keeps(f.Candidate.Format) {
					form = f.Candidate.Format
					original = true
				}
				open = sources.OpenerFor(f, online.Player{Format: form, Original: original})
			}
			err := kept.Keep(kctx, f, rt.Asked(), open, form)
			if original && (errors.Is(err, cache.ErrFetch) || errors.Is(err, cache.ErrNotForm) || errors.Is(err, cache.ErrTooBig)) {
				err = kept.Keep(kctx, f, rt.Asked(), sources.OpenerFor(f, online.Player{Format: "mp3"}), "")
			}
			if err != nil && ctx.Err() == nil {
				log.Warn("缓存　没有存下", "音频", rt.Label(), "原因", cache.Reason(err))
			}
		}}
	obs := observe.New(xm, st, log, observe.DefaultIntervalMS*time.Millisecond)
	obs.Apply(observe.LoadPrefs(ctx, st))
	obs.Live = hub
	router.Lists = shelf
	dispatcher.Favorite, dispatcher.Put = shelf.SetFavorite, shelf.PutNamed
	dispatcher.FavoriteReport, dispatcher.PutReport = shelf.WriteFavorites, shelf.WriteNamed
	dispatcher.CreatePlaylist, dispatcher.PutPlaylist = shelf.CreateLocal, shelf.Put
	dispatcher.RecordProgress = shelf.RecordPlaylistProgress
	if kept != nil {
		dispatcher.Skipped = func(rt *routing.Route, why string) {
			if !athome(rt.Found().Candidate.Source) {
				kept.Skipped(rt.Found().Candidate.Title, why)
			}
		}
	}
	dispatcher.Create = func(ctx context.Context, name string) (string, error) {
		l, err := shelf.Create(ctx, name)
		return l.Name, err
	}
	dispatcher.Next = router.Next
	// What happens goes out to the addresses people gave (设置 → 设备与安全 → 事件推送).
	playbackData := func(dev string, rt *routing.Route, list string) map[string]any {
		from := "online"
		switch {
		case rt.Source == "library":
			from = "library"
		case sources.Shapes(rt.Source):
			from = "server"
		}
		return map[string]any{"device": speakerName(dev), "title": rt.Title, "artist": rt.Artist, "album": rt.Album,
			"source": rt.Source, "from": from, "list": list}
	}
	dispatcher.Started = func(dev string, rt *routing.Route, list string) {
		pushes.Emit(hooks.SongPlayed, playbackData(dev, rt, list))
	}
	dispatcher.PlaybackEvent = func(dev string, rt *routing.Route, list string, event takeover.PlaybackEvent) {
		data := playbackData(dev, rt, list)
		switch event {
		case takeover.PlaybackConfirmed:
			pushes.Emit(hooks.SongStarted, data)
		case takeover.PlaybackFinished:
			pushes.Emit(hooks.SongFinished, data)
		case takeover.PlaybackFailed:
			data["reason"] = "音箱未能播放这首歌"
			pushes.Emit(hooks.SongFailed, data)
		}
	}
	router.Missing = func(title, artist, list string) {
		pushes.Emit(hooks.SongMissing, map[string]any{"title": title, "artist": artist, "list": list})
	}
	hub.OnDone = func(f live.Flow) {
		if f.Kind != "command" {
			return
		}
		rt, _ := f.Route.(routing.Route)
		in, _ := f.Intent.(intent.Intent)
		done := map[string]any{"device": f.Device, "said": f.Said, "intent": in, "decision": rt.Decision, "reason": rt.Reason,
			"title": rt.Title, "artist": rt.Artist, "source": rt.Source, "list": rt.List, "note": f.Note}
		pushes.Emit(hooks.Command, done)
		if (in.Kind == intent.KindSong || in.Kind == intent.KindArtist) && rt.Decision == routing.Native && rt.Title == "" {
			pushes.Emit(hooks.SongMissing, map[string]any{"title": in.Title, "artist": in.Artist, "said": f.Said, "device": f.Device, "reason": rt.Reason})
		}
	}
	dispatcher.Random = func(n int) []int64 { return takeover.Following(ctx, st, lib, n) }
	dispatcher.Draw = func(n int) []int64 { return takeover.Draw(ctx, st, lib, n) }
	played := func(dev, title, artist string, track int64) {
		dispatcher.Drop(dev) // a song sent by hand ends a list
		dispatcher.Remember(dev, title, artist, track, "")
	}
	alarmSvc := setupAlarms(ctx, cfg.DataDir, cfg.HolidayURL, st, xm, engine, dispatcher, router, lib, shelf, streams, hub, log)
	obs.Follows = dispatcher.Follows
	obs.OnCommand(func(ctx context.Context, c store.Command, hardware, mode string) {
		if in := intent.Parse(c.Query); in.Kind == intent.KindControl && in.Control == "stop" {
			alarmSvc.DismissByVoice(c.DeviceID)
		}
		dispatcher.OnCommand(ctx, c, hardware, mode)
	})
	obs.OnOther = func(id string, r xiaomi.Record) {
		if slices.Contains(r.AnswerTypes, "AUDIO") {
			dispatcher.Forget(id)
		}
		if intent.Volume(r.Query) {
			go engine.Turned(ctx, id)
		}
		stop := intent.Silences(r.Query)
		if alarmSvc.IsRinging(id) && (stop || intent.IsAlarmDismiss(r.Query)) {
			alarmSvc.DismissByVoice(id)
			stop = true
		}
		heard := takeover.Heard{Stop: stop, Audio: slices.Contains(r.AnswerTypes, "AUDIO"), Answer: utf8.RuneCountInString(r.Answer)}
		engine.Hear(id, heard)
		if pair, ok, err := st.StereoPairForDevice(ctx, id); err == nil && ok && pair.Active() && pair.PeerDeviceID == id {
			peer, perr := st.Device(ctx, id)
			lead, lerr := st.Device(ctx, pair.LeadDeviceID)
			if perr == nil && lerr == nil && peer.InAccount && peer.Mode == store.ModeTakeover && dispatcher.Allowed(peer.DeviceID) &&
				lead.InAccount && lead.Mode == store.ModeTakeover && dispatcher.Allowed(lead.DeviceID) {
				if slices.Contains(r.AnswerTypes, "AUDIO") {
					dispatcher.Forget(pair.LeadDeviceID)
				}
				engine.Hear(pair.LeadDeviceID, heard)
			}
		}
	}
	voiceAI, err := aimode.New(filepath.Join(private, "ai-mode.json"), xm, streams, st.Device)
	if err != nil {
		log.Warn("AI 问答　私有配置无法读取")
	} else {
		voiceAI.Idle = engine.WhileIdle
		voiceAI.InterruptVoice = engine.InterruptVoice
		engine.BeforeStart = voiceAI.Stop
		obs.OnDialogue = voiceAI.Accept
		obs.DialogueListening = voiceAI.Listening
	}
	checker := update.New(repo, version, cfg.UpdateCheck, log)
	if err := checker.LoadProxy(filepath.Join(private, "update_proxy")); err != nil {
		log.Warn("更新　保存的代理地址不能用", "原因", "格式不对或读不出来")
	}
	restart := make(chan struct{})
	// The image with ffmpeg is updated by pulling it: its binary is not among the Release files.
	checker.Image = os.Getenv("TRACKFERRY_IMAGE")
	// 由系统包分发时（飞牛的 fpk、以后的 deb），升级归包管理器：这里只负责发现新版本并说出来；
	// 主人在设置页打开「抢先更新」后，才在这里装，装的版本等包管理器追上来再交还。
	checker.Packaged = os.Getenv("TRACKFERRY_PACKAGED") != ""
	if runtime.GOOS == "linux" && checker.Image != "ffmpeg" {
		checker.Installer = &update.Installer{Data: cfg.DataDir, Backup: st.Backup, Restart: func() { close(restart) }}
	}
	checker.SetClientAppDir(filepath.Join(cfg.DataDir, "apps"))
	checker.MigrateLegacyTVCache(filepath.Join(update.Dir(cfg.DataDir), "tv"))
	go checker.Run(ctx)
	fund := &funding.Keeper{Client: checker.Client, Enabled: cfg.UpdateCheck, File: filepath.Join(update.Dir(cfg.DataDir), "funding.json"), Log: log}
	atHome := home.New(home.Source{Hub: hub, Devices: st.Devices, Pending: st.PendingVolumes, Status: xm.PlayStatus,
		Colors: func(ctx context.Context, id string) []string {
			resp, err := lib.ServerCover(ctx, id, "160")
			if err != nil {
				return nil
			}
			defer resp.Body.Close()
			pic, err := io.ReadAll(io.LimitReader(resp.Body, 2<<20))
			if err != nil {
				return nil
			}
			return home.Colors(pic)
		}}, log, home.DefaultCadence)
	go atHome.Run(ctx)
	tvEndpoint := listenTV(cfg.TVListen, private, st, log)
	options := api.Options{
		Config: cfg, DeployURL: deployURL, Store: st, Token: token, SetupCodePath: setupCodePath, Packaged: os.Getenv("TRACKFERRY_PACKAGED") != "", AI: voiceAI,
		Build: api.Build{Version: version, Commit: commit}, Boot: boot,
		Xiaomi: xm, Observer: obs, Engine: engine, Stream: streams, Library: lib, NetCovers: covers, Fill: filler, Cache: kept, Spaces: spaces, Space: budget, TranscodeData: mp3Data, TranscodeCache: mp3Cache, SongsAt: songsAt, CacheDisk: cacheDisk, PackageCache: pkgCache, Router: router, Lists: shelf, Subsonic: servers, Acquire: acq, MediaServers: []api.MediaServer{navidrome, jellyfin, emby}, Feiniu: fn, Netease: netease, Hooks: pushes, Comments: &comments.Service{Client: client}, Live: hub, Home: atHome, Played: played, Dispatcher: dispatcher, Web: webui.Handler(), Log: log, LogRing: logRing, Alarms: alarmSvc, Update: checker, Funding: fund, SetupLog: showCode,
	}
	if tvEndpoint != nil {
		defer tvEndpoint.Close()
		options.TV = tvEndpoint.pairer
		if a, ok := tvEndpoint.Addr().(*net.TCPAddr); ok {
			options.TVPort = a.Port
		}
	}
	if tvEndpoint != nil {
		options.Remote = tvEndpoint.pairer.Remote
	} else {
		options.Remote = tv.NewRemote()
	}
	if cfg.Cast {
		options.Cast = &cast.Manager{Remote: options.Remote, Log: log, Setting: st.Setting, SetSetting: st.SetSetting,
			Progress: func(ctx context.Context, p tv.Playback) {
				_ = shelf.RecordPlaylistProgress(ctx, p.PlaylistID, store.PlaylistProgress{TrackID: p.Current.ID, Online: p.Current.Online, Position: p.Position, Finished: p.Phase == "ended", SessionMS: p.SessionMS, SampleMS: time.Now().UnixMilli()})
			},
			Prepare: func(ctx context.Context, ref tv.Ref) (cast.Media, error) {
				if streams.Ready() != nil {
					return cast.Media{}, errors.New("还没填取歌地址（设置 → 小爱音箱 → 取歌地址），设备取不到歌")
				}
				if ref.ID > 0 {
					t, ok := lib.Track(ref.ID)
					if !ok {
						return cast.Media{}, errors.New("曲库里没有这首歌了")
					}
					d := time.Duration(t.DurationMS) * time.Millisecond
					label := strings.Trim(t.Artist+" - "+t.Title, " -")
					var h *stream.Handle
					var err error
					// Lossless songs as MP3, for a TV that does not play them, when chosen (设置 → 音质).
					// What cannot be converted (no ffmpeg, not 飞牛's, not lossless) goes as it is.
					if v, _ := st.Setting(ctx, api.CastMP3Setting); v == "1" {
						mctx, cancel := context.WithTimeout(ctx, 2*time.Minute)
						h, err = streams.SongMP3(mctx, t.Path, label, d)
						cancel()
						if err != nil && !errors.Is(err, stream.ErrNotLossless) && !errors.Is(err, stream.ErrNoConverter) && ctx.Err() == nil {
							log.Warn("投屏　无损没转成 MP3，投原文件", "歌", label, "原因", err)
						}
					}
					if h == nil || err != nil {
						h, err = streams.Song(t.Path, label, d)
					}
					if err != nil {
						return cast.Media{}, err
					}
					// DLNA 与 Chromecast 固定优先使用在家地址，没填时再回退到在外地址。
					u := h.URLWithBase(streams.PreferredHomeBase())
					return cast.Media{URL: u, Type: stream.TypeOf(u), Title: t.Title, Artist: t.Artist, Album: t.Album, Duration: d}, nil
				}
				rt, err := dispatcher.Online(ctx, ref.Online)
				if err != nil {
					return cast.Media{}, err
				}
				d := time.Duration(rt.DurationMS) * time.Millisecond
				c := rt.Found().Candidate
				format := "mp3"
				open := dispatcher.Open(rt, online.Player{Format: format})
				if servers.CastsOriginal(c.Source) && sources.Quality() != online.Standard && stream.CastFormat(c.Format) {
					original := dispatcher.Open(rt, online.Player{Format: c.Format, Original: true})
					probeCtx, cancel := context.WithTimeout(ctx, 4*time.Second)
					resp, probeErr := original(probeCtx, "bytes=0-0")
					if probeErr == nil {
						if resp.StatusCode == http.StatusOK || resp.StatusCode == http.StatusPartialContent {
							format, open = c.Format, original
						}
						resp.Body.Close()
					}
					cancel()
				}
				h, err := streams.ProxyFormat(open, rt.Label(), d, format)
				if err != nil {
					return cast.Media{}, err
				}
				u := h.URLWithBase(streams.PreferredHomeBase())
				return cast.Media{URL: u, Type: stream.TypeOf(u), Title: c.Title, Artist: c.Artist, Album: c.Album, Duration: d}, nil
			}}
		go options.Cast.Run(ctx)
	}
	if voiceAI != nil {
		voiceAI.EnableMusic(&aimode.MusicTools{
			Store: st, Router: router, Dispatcher: dispatcher, Remote: options.Remote,
			Cast: options.Cast, Streams: streams, TV: options.TV != nil,
		})
	}
	go obs.Run(ctx)
	srv := api.New(options)
	srv.SyncStreamBases(ctx)
	httpSrv := &http.Server{
		Addr:              cfg.Listen,
		Handler:           srv.Handler(),
		ReadHeaderTimeout: 5 * time.Second,
		ReadTimeout:       15 * time.Second,
		WriteTimeout:      30 * time.Second, // /stream/ extends its own deadline
		IdleTimeout:       60 * time.Second,
		MaxHeaderBytes:    16 << 10,
		BaseContext:       func(net.Listener) context.Context { return ctx },
	}
	ln, err := net.Listen("tcp", cfg.Listen)
	if err != nil {
		return err
	}
	if len(cfg.Legacy) > 0 {
		log.Warn("配置　config.yaml 里的 devices 已不使用，音箱在管理页设置")
	}
	or := func(yes bool, a, b string) string {
		if yes {
			return a
		}
		return b
	}
	address := cfg.PublicBaseURL
	if address == "" {
		address = "没有设置，音箱取不到歌"
	}
	logx.Banner(os.Stdout, fmt.Sprintf("TrackFerry %s（%s）已启动", version, commit),
		logx.Row{Name: "地址", Value: address},
		logx.Row{Name: "小米账号", Value: or(xm.Status().Linked, "已关联", "未关联")},
		logx.Row{Name: "飞牛音乐", Value: or(fn.Linked(), "已连接", "未连接")},
		logx.Row{Name: "接管", Value: or(len(cfg.TakeoverSpeakers) == 0, "没有放行", or(slices.Contains(cfg.TakeoverSpeakers, "*"), "所有音箱可选", fmt.Sprintf("放行 %d 项", len(cfg.TakeoverSpeakers))))},
		logx.Row{Name: "数据", Value: cfg.DataDir},
		logx.Row{Name: "检查更新", Value: or(cfg.UpdateCheck, "开", "关")})
	if firstCode != "" {
		showCode(firstCode)
	}
	srv.MarkReady()
	if tvEndpoint != nil {
		serverID, _ := st.ServerID(ctx)
		mainPort := 18561
		if tcpAddr, ok := ln.Addr().(*net.TCPAddr); ok && tcpAddr.Port > 0 {
			mainPort = tcpAddr.Port
		}
		stopTV := tvEndpoint.serve(ctx, srv.TVHandler(), serverID, mainPort, log)
		defer stopTV()
	}
	time.AfterFunc(update.Settle, func() {
		if err := update.Confirm(cfg.DataDir, version); err != nil {
			log.Warn("更新　没能记下这一版运行正常", "原因", err)
		}
	})

	var again error
	errc := make(chan error, 1)
	go func() { errc <- httpSrv.Serve(ln) }()
	select {
	case err := <-errc:
		if !errors.Is(err, http.ErrServerClosed) {
			return err
		}
	case <-ctx.Done():
	case <-restart:
		again = errRestart
		stop() // everything else ends too
	}
	log.Info("停止　正在收尾")
	shutdownCtx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	if err := httpSrv.Shutdown(shutdownCtx); err != nil {
		log.Warn("停止　有连接没有收尾", "原因", err)
	}
	log.Info("停止　完成")
	return again
}

// runRelay is the whole of the relay container (compose.yaml).
func runRelay() error {
	ctx, stop := signal.NotifyContext(context.Background(), syscall.SIGINT, syscall.SIGTERM)
	defer stop()
	target := os.Getenv("TRACKFERRY_RELAY_TARGET")
	if target == "" {
		target = "127.0.0.1:5667"
	}
	return relay.Serve(ctx, relay.Socket, target, newLog())
}

// setupCode shows the code of an install without a password:
// docker exec trackferry /trackferry setup-code
func setupCode() error {
	ctx := context.Background()
	cfg, err := config.Load(configPath())
	if err != nil {
		return err
	}
	st, err := store.Open(ctx, filepath.Join(cfg.DataDir, "trackferry.db"))
	if err != nil {
		return err
	}
	defer st.Close()
	if _, err := st.AdminCredential(ctx); err == nil {
		fmt.Println("管理密码已经设置过，直接登录。忘记密码：docker exec trackferry /trackferry reset-admin")
		return nil
	} else if !errors.Is(err, store.ErrNotFound) {
		return err
	}
	code, err := auth.LoadOrCreateSetupCode(filepath.Join(cfg.DataDir, "private", "setup_code"))
	if err != nil {
		return err
	}
	logx.SetupCode(os.Stdout, code, cfg.PublicBaseURL)
	return nil
}

// resetAdmin clears the admin password so it can be set again with a fresh setup code.
// Run it inside the container: docker exec trackferry /trackferry reset-admin
func resetAdmin() error {
	ctx := context.Background()
	cfg, err := config.Load(configPath())
	if err != nil {
		return err
	}
	st, err := store.Open(ctx, filepath.Join(cfg.DataDir, "trackferry.db"))
	if err != nil {
		return err
	}
	defer st.Close()
	if err := st.ResetAdmin(ctx); err != nil {
		return err
	}
	path := filepath.Join(cfg.DataDir, "private", "setup_code")
	_ = os.Remove(path)
	code, err := auth.LoadOrCreateSetupCode(path)
	if err != nil {
		return err
	}
	fmt.Println("管理密码已清除，所有浏览器已退出登录。")
	fmt.Println("设好新密码后，管理员用户名恢复为 admin，可以再到「家庭成员」里改。")
	logx.SetupCode(os.Stdout, code, cfg.PublicBaseURL)
	return nil
}

// healthcheck is the container probe: liveness of the local HTTP server only.
func healthcheck() error {
	cfg, err := config.Load(configPath())
	if err != nil {
		return err
	}
	local, err := cfg.LocalURL()
	if err != nil {
		return err
	}
	client := http.Client{Timeout: 3 * time.Second}
	resp, err := client.Get(local + "/healthz/live")
	if err != nil {
		return err
	}
	resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		return fmt.Errorf("live check: HTTP %d", resp.StatusCode)
	}
	return nil
}

// cacheSettings is the limit every cache shares, in MB, and whether online songs are kept,
// as set on the settings page.
func cacheSettings(ctx context.Context, st *store.Store) (int, bool) {
	v, _ := st.Setting(ctx, api.SettingCache)
	old, _ := st.Setting(ctx, api.SettingOldCache)
	songs, _ := st.Setting(ctx, api.SettingSongs)
	return api.Limits(v, old, songs)
}

// countWriter counts what went through.
type countWriter struct {
	w io.Writer
	n int64
}

func (c *countWriter) Write(p []byte) (int, error) {
	n, err := c.w.Write(p)
	c.n += int64(n)
	return n, err
}
