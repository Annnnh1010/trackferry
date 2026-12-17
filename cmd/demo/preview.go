package main

import (
	"context"
	"crypto/pbkdf2"
	"crypto/rand"
	"crypto/sha256"
	"encoding/json"
	"fmt"
	"log/slog"
	"net/http"
	"os"
	"os/signal"
	"path/filepath"
	"strings"
	"syscall"
	"time"

	"trackferry/internal/alarm"
	"trackferry/internal/api"
	"trackferry/internal/auth"
	"trackferry/internal/config"
	"trackferry/internal/feiniu"
	"trackferry/internal/library"
	"trackferry/internal/lists"
	"trackferry/internal/live"
	"trackferry/internal/logx"
	"trackferry/internal/online"
	"trackferry/internal/routing"
	"trackferry/internal/store"
	"trackferry/internal/stream"
	"trackferry/internal/takeover"
	"trackferry/internal/tv"
	"trackferry/internal/webui"
	"trackferry/internal/xiaomi"
)

// runPreview 启动一个使用全虚构数据的本地预览服务（:18561），方便无需真实小米账号直接测试全部 UI 与交互。
func runPreview() error {
	ctx, stop := signal.NotifyContext(context.Background(), syscall.SIGINT, syscall.SIGTERM)
	defer stop()

	tmp, err := os.MkdirTemp("", "trackferry-preview-*")
	if err != nil {
		return err
	}
	defer os.RemoveAll(tmp)

	musicDir := filepath.Join(tmp, "music")
	if err := writeMusic(musicDir); err != nil {
		return fmt.Errorf("生成虚构曲库失败：%w", err)
	}

	ring := logx.NewRing(1000, filepath.Join(tmp, "events.jsonl"))
	log := logx.NewWithRing(os.Stdout, "", true, ring)

	st, err := store.Open(ctx, filepath.Join(tmp, "preview.db"))
	if err != nil {
		return err
	}
	defer st.Close()

	// 预置演示管理员密码，默认 123456，可用 TRACKFERRY_PREVIEW_PASSWORD 覆盖
	// 端口默认 18561；设计比对脚本会另开一个端口，免得和开着的预览服抢
	port := os.Getenv("TRACKFERRY_PREVIEW_PORT")
	if port == "" {
		port = "18561"
	}
	base := "http://127.0.0.1:" + port
	password := os.Getenv("TRACKFERRY_PREVIEW_PASSWORD")
	if password == "" {
		password = "123456"
	}
	// 演示服绕过正式环境的 8 位下限，直接派生哈希；正式程序仍走 auth.Hash 的长度检查。
	salt := make([]byte, 16)
	rand.Read(salt)
	hash, err := pbkdf2.Key(sha256.New, password, salt, auth.Iterations, 32)
	if err != nil {
		return err
	}
	if err := st.SetAdminCredential(ctx, store.AdminCredential{Hash: hash, Salt: salt, Iterations: auth.Iterations}, true); err != nil {
		return err
	}
	boot, _ := st.RecordBoot(ctx, "preview", "demo", time.Now())

	// 预置 3 台不同型号的虚构小爱音箱
	now := time.Now()
	_, _ = st.SyncDevices(ctx, []store.DiscoveredDevice{
		{DeviceID: "demo-x08c", Name: "客厅触屏音箱", Alias: "客厅小爱", Model: "xiaomi.wifispeaker.x08c", Hardware: "X08C", MiotDID: "100001", Presence: "online"},
		{DeviceID: "demo-lx06", Name: "卧室音箱 Pro", Alias: "卧室小爱", Model: "xiaomi.wifispeaker.lx06", Hardware: "LX06", MiotDID: "100002", Presence: "online"},
		{DeviceID: "demo-l05b", Name: "书房小爱 Play", Alias: "书房音箱", Model: "xiaomi.wifispeaker.l05b", Hardware: "L05B", MiotDID: "100003", Presence: "online"},
	}, now)
	_, _ = st.SetDeviceMode(ctx, "demo-x08c", store.ModeTakeover)
	_, _ = st.SetDeviceMode(ctx, "demo-lx06", store.ModeTakeover)
	_, _ = st.SetDeviceMode(ctx, "demo-l05b", store.ModeObserve)
	_ = st.SetDeviceCoverAudioID(ctx, "demo-x08c", "1582971365183456177")

	// 加载虚构本地曲库与歌单
	lib := library.New(musicDir, st, log)
	_ = lib.Scan(ctx)
	shelf := &lists.Service{St: st, Lib: lib, Log: log, DefaultCover: webui.DefaultPlaylistCover()}
	_ = shelf.Start(ctx)
	if pl, err := shelf.CreateLocal(ctx, "晨间轻音乐"); err == nil {
		if m, n := lib.Random(); n > 0 {
			_, _ = shelf.Add(ctx, pl.ID, []lists.Song{{Track: m.ID}})
		}
	}

	privDir := filepath.Join(tmp, "private")
	_ = os.MkdirAll(privDir, 0o700)
	xm, err := xiaomi.NewManager(xiaomi.NewClient(xiaomi.DefaultEndpoints), filepath.Join(privDir, "xiaomi.json"), nil, log)
	if err != nil {
		return err
	}
	sources := online.New(log, online.Client())
	router := &routing.Router{Library: lib, Lists: shelf, Online: sources}
	streams := stream.New(base, musicDir)
	hub := live.New()

	// 预置音乐闹钟服务（模拟响铃 30 秒，支持真实点「试听 / 延后 5 分钟 / 立即停止」）
	// 先放一份简化的元旦安排让闹钟页立刻有日历可查；「立即更新」与定时更新照常去公开来源拉真实放假安排
	// TRACKFERRY_PREVIEW_OFFLINE=1 时完全不联网（设计比对脚本用，结果不随网络变）
	cal := alarm.NewCalendar("")
	if os.Getenv("TRACKFERRY_PREVIEW_OFFLINE") == "1" {
		cal.Sources = nil
	} else {
		go cal.Run(ctx, log)
	}
	for _, y := range []int{time.Now().Year(), time.Now().Year() + 1} {
		_ = cal.Load(y, []byte(fmt.Sprintf(`{"year":%d,"days":[{"name":"元旦","date":"%d-01-01","isOffDay":true}]}`, y, y)))
	}
	alSvc := alarm.NewService(st, cal, log)
	alSvc.StopDevice = func(_ context.Context, devID string) {
		log.Info("闹钟　模拟停止音箱播放", "设备", devID)
	}
	alSvc.Play = func(pctx context.Context, a store.Alarm, d store.Device, round int, _ time.Duration, onEnd func(takeover.End)) (string, error) {
		label := a.SourceLabel
		if label == "" {
			label = "虚构演示曲目"
		}
		go func() {
			t := time.NewTimer(30 * time.Second)
			defer t.Stop()
			select {
			case <-pctx.Done():
				onEnd(takeover.EndOther)
			case <-t.C:
				onEnd(takeover.EndPlayed)
			}
		}()
		return fmt.Sprintf("%s（模拟播放 第 %d 轮）", label, round), nil
	}

	// 预置 3 条典型闹钟规则
	_, _ = st.CreateAlarm(ctx, store.Alarm{
		Name: "工作日早安", Enabled: true, DeviceID: "demo-x08c",
		Hour: 7, Minute: 30, RepeatKind: alarm.RepeatCNWorkday,
		SourceKind: "favorites", SourceRef: "{}", SourceLabel: "我的收藏",
		Shuffle: true, EndMode: "once", EndValue: 1, Volume: 35,
		RestoreVolume: true, ConflictMode: "interrupt", FallbackTone: true,
	}, now)
	_, _ = st.CreateAlarm(ctx, store.Alarm{
		Name: "周末懒觉歌单", Enabled: true, DeviceID: "demo-lx06",
		Hour: 9, Minute: 15, RepeatKind: alarm.RepeatCNRestday,
		SourceKind: "chart", SourceRef: `{"platform":"netease","chart_key":"hot"}`, SourceLabel: "网易云 · 热歌榜",
		Shuffle: true, EndMode: "duration", EndValue: 15, Volume: 28,
		RestoreVolume: true, ConflictMode: "skip", FallbackTone: true,
	}, now)
	_, _ = st.CreateAlarm(ctx, store.Alarm{
		Name: "睡前轻音乐", Enabled: false, DeviceID: "demo-l05b",
		Hour: 22, Minute: 30, RepeatKind: alarm.RepeatWeekdays, WeekdaysMask: 0b0111110,
		SourceKind: "favorites", SourceRef: "{}", SourceLabel: "我的收藏",
		Shuffle: false, EndMode: "repeat_count", EndValue: 2, Volume: 20,
		RestoreVolume: true, ConflictMode: "skip", FallbackTone: true,
	}, now)

	// 写入几条初始脱敏日志样例（含 Subsonic 脱敏演示）
	log.Info("系统　预览模式已启动", "曲库数", lib.Size())
	log.Info("音源　Subsonic 查询演示", "请求", "http://sub.demo.local:4533/rest/stream?id=101&u=demo&t=deadbeef&s=salt888")
	log.Warn("接管　演示警告样例", "音箱", "客厅小爱", "流", "http://127.0.0.1:18561/stream/sampletoken123456.mp3")

	// 定时产出模拟日志，方便直观测试设置页 SSE 实时跟随与暂停
	go func() {
		tick := time.NewTicker(8 * time.Second)
		defer tick.Stop()
		n := 0
		for {
			select {
			case <-ctx.Done():
				return
			case <-tick.C:
				n++
				log.Info("预览　心跳事件", "序号", n, "状态", "正常")
			}
		}
	}()

	// 没登录的飞牛：不联网，只为挂上曲库页要的状态和封面接口，否则曲库页显示「没有这个接口」
	fn, err := feiniu.NewManager(filepath.Join(privDir, "feiniu.json"))
	if err != nil {
		return err
	}

	srv := api.New(api.Options{
		Config:  config.Config{Listen: ":" + port, DataDir: tmp, PublicBaseURL: base, TakeoverSpeakers: []string{"客厅触屏音箱", "卧室音箱 Pro", "书房小爱 Play"}},
		Store:   st,
		Token:   "preview-token",
		Build:   api.Build{Version: "preview", Commit: "demo"},
		Boot:    boot,
		Xiaomi:  xm,
		Remote:  tv.NewRemote(),
		Stream:  streams,
		Library: lib,
		Feiniu:  fn,
		Router:  router,
		Lists:   shelf,
		Live:    hub,
		Web:     webui.Handler(),
		Log:     log,
		LogRing: ring,
		Alarms:  alSvc,
	})

	httpSrv := &http.Server{Addr: ":" + port, Handler: wrapPreviewMotion(srv.Handler(), lib, log)}
	go func() {
		<-ctx.Done()
		_ = httpSrv.Close()
	}()

	fmt.Println("────────────────────────────────────────────────────")
	fmt.Println("  TrackFerry 虚构数据预览服务已启动")
	fmt.Println("  地址：" + base)
	fmt.Println("  登录密码：" + password)
	fmt.Println("  已预置：3 台虚构音箱、3 条闹钟、虚构曲库与实时日志")
	fmt.Println("  动效演示：本机取流模拟 3.4s 慢加载；推歌/切输出模拟 1.8s 摆渡")
	fmt.Println("────────────────────────────────────────────────────")

	if err := httpSrv.ListenAndServe(); err != nil && err != http.ErrServerClosed {
		return err
	}
	return nil
}

// wrapPreviewMotion 仅用于虚构演示服：为本机取流与音箱推送/切输出注入可肉眼验收的延迟与演示响应。
func wrapPreviewMotion(next http.Handler, lib *library.Library, log *slog.Logger) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		p := r.URL.Path
		// 0. 虚构赞赏进度与同路人演示数据（全部为虚构内容，便于本地验收 Funding 与同路人页）
		if r.Method == http.MethodGet && p == "/api/about/funding" {
			w.Header().Set("Content-Type", "application/json")
			_, _ = w.Write([]byte(`{"raised":1280,"backers":18,"from":"self","goals":[{"at":2000,"title":"Android 原生客户端","detail":"原生播放内核、锁屏控制、后台保活与离线缓存"},{"at":4000,"title":"iOS 原生客户端","detail":"SwiftUI + AVPlayer 原生体验，CarPlay 与灵动岛"}],"partners":[{"id":1,"name":"渡口听风","amount":20000,"count":2,"message":"小爱终于能听本地无损了","first_at":"2026-01-08","last_at":"2026-03-15"},{"id":2,"name":"青岚","amount":12800,"count":1,"message":"期待原生端","first_at":"2026-01-19","last_at":"2026-01-19"},{"id":3,"name":"灯塔守夜人","amount":10000,"count":1,"message":"界面很舒服","first_at":"2026-02-02","last_at":"2026-02-02"},{"id":4,"name":"山海远客","amount":6600,"count":1,"message":"加油","first_at":"2026-02-14","last_at":"2026-02-14"},{"id":5,"name":"晚潮","amount":5000,"count":1,"first_at":"2026-03-01","last_at":"2026-03-01"},{"id":6,"name":"松风","amount":5000,"count":1,"message":"祝越来越好","first_at":"2026-03-10","last_at":"2026-03-10"}]}`))
			return
		}
		// 1. 本机慢取流模拟（仅延迟首包，便于验收双弧流光环、进度条流光轨与 0.6s/3.0s 阶梯提示）
		if r.Method == http.MethodGet && p == "/api/here/audio" {
			rng := r.Header.Get("Range")
			if rng == "" || strings.HasPrefix(rng, "bytes=0-") {
				select {
				case <-time.After(3400 * time.Millisecond):
				case <-r.Context().Done():
					return
				}
			}
			next.ServeHTTP(w, r)
			return
		}

		// 2. 虚构音箱推歌与切换输出模拟（1.8s 摆渡过场，便于验收 PWA 顶边扫线、渡船胶囊与航道渡河）
		if strings.HasPrefix(p, "/api/devices/") {
			rest := strings.TrimPrefix(p, "/api/devices/")
			parts := strings.Split(rest, "/")
			if len(parts) >= 2 && strings.HasPrefix(parts[0], "demo-") {
				devID, action := parts[0], parts[1]
				if r.Method == http.MethodPost && (action == "play" || (action == "handoff" && len(parts) == 2)) {
					log.Info("预览　模拟摆渡到虚构音箱", "音箱", devID, "动作", action)
					select {
					case <-time.After(1800 * time.Millisecond):
					case <-r.Context().Done():
						return
					}
					w.Header().Set("Content-Type", "application/json")
					_ = json.NewEncoder(w).Encode(map[string]any{
						"id":        time.Now().Unix(),
						"run_id":    time.Now().Unix(),
						"device_id": devID,
						"status":    "played",
						"took":      "1.8s",
					})
					return
				}
				if r.Method == http.MethodPost && action == "handoff" && len(parts) == 3 && parts[2] == "pause" {
					w.WriteHeader(http.StatusNoContent)
					return
				}
				if r.Method == http.MethodGet && action == "handoff" && len(parts) == 2 {
					if m, n := lib.Random(); n > 0 {
						w.Header().Set("Content-Type", "application/json")
						_ = json.NewEncoder(w).Encode(map[string]any{
							"run_id":      1,
							"items":       []map[string]any{{"id": m.ID}},
							"tracks":      []map[string]any{{"id": m.ID, "title": m.Title, "artist": m.Artist, "album": m.Album, "duration_ms": m.DurationMS}},
							"index":       0,
							"position_ms": 12000,
							"mode":        "loop",
						})
						return
					}
				}
			}
		}

		next.ServeHTTP(w, r)
	})
}
