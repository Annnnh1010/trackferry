package takeover

import (
	"context"
	"io"
	"log/slog"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"trackferry/internal/intent"
	"trackferry/internal/online"
	"trackferry/internal/routing"
	"trackferry/internal/store"
	"trackferry/internal/stream"
	"trackferry/internal/xiaomi"
)

// 验证：
// 1. 专项测试 ForcePlayAPI 严格使用指定路线（如 url / music_type），不自动改道也不改写单机学习记录；
// 2. 已确认（verified=true）的立体声主箱始终优先使用组合锁定的推流路线，且不被自动学习覆写；
// 3. 对副箱说点歌口令时，自动压住副箱小爱并无缝归并到主推音箱执行，绝不双机同时推流。
func TestStereoPairLockedRouteAndPeerRelay(t *testing.T) {
	ctx := context.Background()
	st, err := store.Open(ctx, filepath.Join(t.TempDir(), "stereo.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer st.Close()
	_, err = st.SyncDevices(ctx, []store.DiscoveredDevice{
		{DeviceID: "left", Name: "客厅左", Hardware: "LX06", Presence: "online"},
		{DeviceID: "right", Name: "客厅右", Hardware: "LX06", Presence: "online"},
	}, time.Now())
	if err != nil {
		t.Fatal(err)
	}
	if _, err := st.SetDeviceMode(ctx, "left", store.ModeTakeover); err != nil {
		t.Fatal(err)
	}
	if _, err := st.SetDeviceMode(ctx, "right", store.ModeTakeover); err != nil {
		t.Fatal(err)
	}

	// 1. 专项测试：指定 music_type，LX06 默认走 music，但本次必须严格走 music_type 且不污染 PlayAPILearned
	sp := &apiSwitchSpeaker{
		acceptAPI: xiaomi.PlayAPIMusicType,
		fetched:   make(chan struct{}),
	}
	tm := Timing{
		Settle: 5 * time.Millisecond, Guard: 300 * time.Millisecond, Poll: 15 * time.Millisecond,
		UnmuteAfter: 40 * time.Millisecond, MaxReplays: 1, EndSlack: 20 * time.Millisecond, MaxWatch: time.Minute,
	}
	e := New(sp, st, slog.New(slog.NewTextHandler(io.Discard, nil)), tm)
	tr := Track{URL: "http://nas/stream/stereo.wav", Fetched: sp.fetched, Duration: 60 * time.Millisecond}
	run, err := e.Start(ctx, Request{
		DeviceID:     "left",
		Hardware:     "LX06",
		Kind:         "test",
		Track:        tr,
		ForcePlayAPI: xiaomi.PlayAPIMusicType,
	})
	if err != nil {
		t.Fatal(err)
	}
	for deadline := time.Now().Add(3 * time.Second); time.Now().Before(deadline); time.Sleep(10 * time.Millisecond) {
		r, _ := st.Run(ctx, run.ID)
		if r.Outcome != store.OutcomeRunning {
			break
		}
	}
	sp.mu.Lock()
	calls := append([]string(nil), sp.calls...)
	sp.mu.Unlock()
	if len(calls) != 1 || !strings.HasPrefix(calls[0], xiaomi.PlayAPIMusicType+":") {
		t.Fatalf("forced stereo test calls = %v, want single music_type", calls)
	}
	if d, _ := st.Device(ctx, "left"); d.PlayAPILearned != "" {
		t.Fatalf("forced test should not mutate PlayAPILearned, got %q", d.PlayAPILearned)
	}

	// 2. 保存并确认立体声组合（主推=left，副箱=right，锁定 url）
	if _, err := st.SaveStereoPair(ctx, store.StereoPair{
		Name:         "客厅立体声",
		LeadDeviceID: "left",
		PeerDeviceID: "right",
		PlayAPI:      xiaomi.PlayAPIURL,
		Verified:     true,
	}, time.Now()); err != nil {
		t.Fatal(err)
	}

	// 3. 验证已确认组合下，向主推箱 left 发起普通播放会锁定走组合实测路线 url，不会改写单机学习记录
	sp2 := &apiSwitchSpeaker{
		acceptAPI: xiaomi.PlayAPIURL,
		fetched:   make(chan struct{}),
	}
	e2 := New(sp2, st, slog.New(slog.NewTextHandler(io.Discard, nil)), tm)
	run2, err := e2.Start(ctx, Request{
		DeviceID: "left",
		Hardware: "LX06",
		Kind:     "manual",
		Track:    Track{URL: "http://nas/stream/song.mp3", Fetched: sp2.fetched, Duration: 60 * time.Millisecond},
	})
	if err != nil {
		t.Fatal(err)
	}
	for deadline := time.Now().Add(3 * time.Second); time.Now().Before(deadline); time.Sleep(10 * time.Millisecond) {
		r, _ := st.Run(ctx, run2.ID)
		if r.Outcome != store.OutcomeRunning {
			break
		}
	}
	sp2.mu.Lock()
	calls2 := append([]string(nil), sp2.calls...)
	sp2.mu.Unlock()
	if len(calls2) != 1 || !strings.HasPrefix(calls2[0], xiaomi.PlayAPIURL+":") {
		t.Fatalf("stereo pair lead calls = %v, want single locked url call", calls2)
	}
	if d, _ := st.Device(ctx, "left"); d.PlayAPILearned != "" {
		t.Fatalf("stereo pair run should not overwrite PlayAPILearned, got %q", d.PlayAPILearned)
	}

	// 4. 验证副箱说话时，Dispatcher 将点歌归并到主箱 left，只向 left 启动单条推流，并写入立体声流转说明
	fs := &fakeStarter{}
	startedCh := make(chan string, 1)
	srv := stream.New("http://127.0.0.1:18561", t.TempDir())
	d := &Dispatcher{
		Engine:  fs,
		Store:   st,
		Router:  &fakeDecider{found: true},
		Streams: srv,
		Open:    func(*routing.Route, online.Player) stream.Opener { return nil },
		Allowed: func(string) bool { return true },
		Log:     slog.New(slog.NewTextHandler(io.Discard, nil)),
		Name: func(id string) string {
			if id == "left" {
				return "客厅左"
			}
			return "客厅右"
		},
		Started: func(deviceID string, _ *routing.Route, _ string) {
			startedCh <- deviceID
		},
	}
	cmd := store.Command{
		DeviceID:    "right",
		DeviceName:  "客厅右",
		RequestKey:  "stereo-peer-1",
		Query:       "播放晴天",
		IntentKind:  intent.KindSong,
		IntentTitle: "晴天",
		UpstreamMS:  time.Now().UnixMilli(),
		PrevPollMS:  time.Now().UnixMilli(),
		SeenMS:      time.Now().UnixMilli(),
		Stage:       store.StageObserved,
	}
	if _, err := st.AddCommand(ctx, &cmd); err != nil {
		t.Fatal(err)
	}
	d.OnCommand(ctx, cmd, "LX06", store.ModeTakeover)
	select {
	case got := <-startedCh:
		if got != "left" {
			t.Fatalf("peer command should relay to lead device 'left', got %q", got)
		}
	case <-time.After(2 * time.Second):
		t.Fatal("timed out waiting for Started callback")
	}
	if len(fs.started) != 1 || fs.started[0].DeviceID != "left" {
		t.Fatalf("expected single takeover on lead device 'left', got %+v", fs.started)
	}
	cmds, err := st.Commands(ctx, "", 0, 10)
	if err != nil {
		t.Fatal(err)
	}
	if len(cmds) == 0 || !strings.Contains(string(cmds[0].Route), "转到主推音箱") {
		t.Fatalf("expected stereo relay note in command route, got %q", string(cmds[0].Route))
	}
	// 5. #08：副箱点歌后，主箱记住了上下文，从副箱说「换个版本」时 Follows 应返回 true
	if !d.Follows("right") {
		t.Fatal("expected Follows('right') to read lead device context for stereo peer")
	}

	// 6. #01：副箱改为观察模式时，向副箱喊点歌绝不能转发到主箱播放，也不能静音副箱
	if _, err := st.SetDeviceMode(ctx, "right", store.ModeObserve); err != nil {
		t.Fatal(err)
	}
	fsObs := &fakeStarter{}
	dObs := &Dispatcher{
		Engine:  fsObs,
		Store:   st,
		Router:  &fakeDecider{found: true},
		Streams: srv,
		Open:    func(*routing.Route, online.Player) stream.Opener { return nil },
		Allowed: func(string) bool { return true },
		Log:     slog.New(slog.NewTextHandler(io.Discard, nil)),
	}
	dObs.Remember("left", "晴天", "周杰伦", 1, "")
	if dObs.Follows("right") {
		t.Fatal("observe-mode stereo peer must NOT inherit lead follow context")
	}
	cmdObs := store.Command{
		DeviceID:    "right",
		DeviceName:  "客厅右",
		RequestKey:  "stereo-peer-observe",
		Query:       "播放稻香",
		IntentKind:  intent.KindSong,
		IntentTitle: "稻香",
		UpstreamMS:  time.Now().UnixMilli(),
		PrevPollMS:  time.Now().UnixMilli(),
		SeenMS:      time.Now().UnixMilli(),
		Stage:       store.StageObserved,
	}
	if _, err := st.AddCommand(ctx, &cmdObs); err != nil {
		t.Fatal(err)
	}
	dObs.OnCommand(ctx, cmdObs, "LX06", store.ModeObserve)
	if len(fsObs.started) != 0 {
		t.Fatalf("observe-mode stereo peer must NOT trigger playback on lead, got %+v", fsObs.started)
	}

	// 7. #09：已确认立体声组合锁定 url，即使主箱拒收/未取流也绝不自动回退到 music
	spStrict := &apiSwitchSpeaker{
		acceptAPI: xiaomi.PlayAPIMusic,
		fetched:   make(chan struct{}),
	}
	eStrict := New(spStrict, st, slog.New(slog.NewTextHandler(io.Discard, nil)), tm)
	runStrict, err := eStrict.Start(ctx, Request{
		DeviceID: "left",
		Hardware: "LX06",
		Kind:     "manual",
		Track:    Track{URL: "http://nas/stream/song2.mp3", Fetched: spStrict.fetched, Duration: 60 * time.Millisecond},
	})
	if err != nil {
		t.Fatal(err)
	}
	for deadline := time.Now().Add(3 * time.Second); time.Now().Before(deadline); time.Sleep(10 * time.Millisecond) {
		r, _ := st.Run(ctx, runStrict.ID)
		if r.Outcome != store.OutcomeRunning {
			break
		}
	}
	spStrict.mu.Lock()
	strictCalls := append([]string(nil), spStrict.calls...)
	spStrict.mu.Unlock()
	for _, c := range strictCalls {
		if !strings.HasPrefix(c, xiaomi.PlayAPIURL+":") {
			t.Fatalf("locked stereo pair must not fallback to another API, got calls %v", strictCalls)
		}
	}
}

// #04：双线路 × 双播放接口共 4 种组合，模拟只接受 (away, music) 的 S12，确认第 4 种组合能成功取流。
func TestDualRouteAndDualAPITriesAllFourCombinations(t *testing.T) {
	ctx := context.Background()
	st, err := store.Open(ctx, filepath.Join(t.TempDir(), "combo4.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer st.Close()
	if _, err := st.SyncDevices(ctx, []store.DiscoveredDevice{{DeviceID: "s12", Name: "外地音箱", Hardware: "S12", Presence: "online"}}, time.Now()); err != nil {
		t.Fatal(err)
	}
	sp := &comboSpeaker{
		wantAPI: xiaomi.PlayAPIMusic,
		wantURL: "https://away.example/stream/1.mp3",
		fetched: make(chan struct{}),
	}
	tm := Timing{
		Settle: 5 * time.Millisecond, Guard: 180 * time.Millisecond, Poll: 15 * time.Millisecond,
		UnmuteAfter: 30 * time.Millisecond, MaxReplays: 1, EndSlack: 20 * time.Millisecond, MaxWatch: time.Minute,
	}
	e := New(sp, st, slog.New(slog.NewTextHandler(io.Discard, nil)), tm)
	run, err := e.Start(ctx, Request{
		DeviceID: "s12",
		Hardware: "S12",
		Kind:     "manual",
		Track: Track{
			URL:      "http://192.168.1.10/stream/1.mp3",
			Route:    store.RouteHome,
			AltURL:   "https://away.example/stream/1.mp3",
			AltRoute: store.RouteAway,
			Fetched:  sp.fetched,
			Duration: 60 * time.Millisecond,
		},
	})
	if err != nil {
		t.Fatal(err)
	}
	var finalRun store.TakeoverRun
	for deadline := time.Now().Add(4 * time.Second); time.Now().Before(deadline); time.Sleep(15 * time.Millisecond) {
		finalRun, _ = st.Run(ctx, run.ID)
		if finalRun.Outcome != store.OutcomeRunning {
			break
		}
	}
	if finalRun.Outcome != store.OutcomeConfirmed && finalRun.Outcome != store.OutcomeFetched {
		t.Fatalf("expected 4th combination to succeed, got outcome=%s calls=%v", finalRun.Outcome, sp.calls)
	}
	if len(sp.calls) != 4 {
		t.Fatalf("expected 4 combinations tried, got %d: %v", len(sp.calls), sp.calls)
	}
}

type comboSpeaker struct {
	fakeSpeaker
	wantAPI string
	wantURL string
	fetched chan struct{}
	closed  bool
	calls   []string
}

func (s *comboSpeaker) PlayURLWithAPI(_ context.Context, _, playAPI, rawURL, _ string) error {
	s.mu.Lock()
	s.calls = append(s.calls, playAPI+":"+rawURL)
	hit := playAPI == s.wantAPI && rawURL == s.wantURL
	if hit {
		s.playing = xiaomi.OurAudioID
		if !s.closed {
			s.closed = true
			close(s.fetched)
		}
	}
	s.mu.Unlock()
	return nil
}
