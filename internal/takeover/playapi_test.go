package takeover

import (
	"context"
	"io"
	"log/slog"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"

	"trackferry/internal/logx"
	"trackferry/internal/store"
	"trackferry/internal/xiaomi"
)

type apiSwitchSpeaker struct {
	mu           sync.Mutex
	calls        []string // 形如 "music:http://..."
	acceptAPI    string   // 仅当接口匹配（且 URL 满足 acceptSub）时才模拟取流
	acceptSub    string
	refuseAPI    string // 返回 DeviceError{-32768}
	fetched      chan struct{}
	playing      bool
	playingAudio string
	statusErr    error
}

func (s *apiSwitchSpeaker) PlayStatus(context.Context, string) (xiaomi.PlayStatus, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.statusErr != nil {
		return xiaomi.PlayStatus{}, s.statusErr
	}
	if s.playing {
		return xiaomi.PlayStatus{Status: 1, Volume: 40, AudioID: s.playingAudio}, nil
	}
	return xiaomi.PlayStatus{Status: 2, Volume: 40}, nil
}

func (s *apiSwitchSpeaker) PlayerOp(context.Context, string, string) error { return nil }
func (s *apiSwitchSpeaker) SetVolume(context.Context, string, int) error   { return nil }
func (s *apiSwitchSpeaker) Speak(context.Context, string, string) error    { return nil }
func (s *apiSwitchSpeaker) PlayURL(_ context.Context, dev, hw, u string) error {
	return s.PlayURLWithAPI(context.Background(), dev, xiaomi.DefaultPlayAPI(hw), u, xiaomi.OurAudioID)
}

func (s *apiSwitchSpeaker) PlayURLWithAPI(_ context.Context, _ string, api, u, audioID string) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.calls = append(s.calls, api+":"+u)
	if s.refuseAPI != "" && api == s.refuseAPI {
		return &xiaomi.DeviceError{Code: -32768}
	}
	okAPI := s.acceptAPI != "" && api == s.acceptAPI
	okSub := s.acceptSub == "" || strings.Contains(u, s.acceptSub)
	if okAPI && okSub && !s.playing {
		s.playing = true
		if api == xiaomi.PlayAPIMusic {
			s.playingAudio = xiaomi.EffectiveAudioID(audioID)
		} else {
			s.playingAudio = ""
		}
		close(s.fetched)
	}
	return nil
}

func TestPlayAPIAutoFallbackAndBestFirstLearning(t *testing.T) {
	ctx := context.Background()
	st, err := store.Open(ctx, filepath.Join(t.TempDir(), "playapi.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer st.Close()
	if _, err := st.SyncDevices(ctx, []store.DiscoveredDevice{
		{DeviceID: "l05c", Name: "卧室小爱", Hardware: "L05C", Presence: "online"},
		{DeviceID: "s12", Name: "书房小爱", Hardware: "S12", Presence: "online"},
	}, time.Now()); err != nil {
		t.Fatal(err)
	}

	fast := Timing{
		Settle:      5 * time.Millisecond,
		Guard:       140 * time.Millisecond,
		Poll:        20 * time.Millisecond,
		UnmuteAfter: 30 * time.Millisecond,
		MaxReplays:  2,
	}

	runOnce := func(devID, hw, acceptAPI, refuseAPI string) (store.TakeoverRun, []string) {
		sp := &apiSwitchSpeaker{acceptAPI: acceptAPI, refuseAPI: refuseAPI, fetched: make(chan struct{})}
		eng := New(sp, st, slog.New(slog.DiscardHandler), fast)
		tr := Track{URL: "http://192.168.1.10:18561/stream/test.m4a", Label: "提示音", Fetched: sp.fetched}
		if _, err := eng.Start(ctx, Request{DeviceID: devID, Hardware: hw, Kind: "test", Follows: true, Track: tr}); err != nil {
			t.Fatal(err)
		}
		select {
		case <-sp.fetched:
		case <-time.After(2 * time.Second):
			sp.mu.Lock()
			got := append([]string{}, sp.calls...)
			sp.mu.Unlock()
			t.Fatalf("device %s never fetched (accept=%s refuse=%s), calls=%v", devID, acceptAPI, refuseAPI, got)
		}
		time.Sleep(50 * time.Millisecond)
		eng.Release(devID)
		runs, _ := st.Runs(ctx, 1)
		sp.mu.Lock()
		defer sp.mu.Unlock()
		return runs[0], append([]string{}, sp.calls...)
	}

	// 1. S12 默认走 url，遇到音箱硬拒收（-32768）立刻改走 music 并 1 次记住。
	_, calls := runOnce("s12", "S12", xiaomi.PlayAPIMusic, xiaomi.PlayAPIURL)
	if len(calls) != 2 || !strings.HasPrefix(calls[0], "url:") || !strings.HasPrefix(calls[1], "music:") {
		t.Fatalf("hard refusal calls = %v, want url then music", calls)
	}
	devS12, _ := st.Device(ctx, "s12")
	if devS12.PlayAPILearned != xiaomi.PlayAPIMusic || devS12.PlayAPIStreak != 0 {
		t.Fatalf("after hard refusal: learned=%q streak=%d, want music / 0", devS12.PlayAPILearned, devS12.PlayAPIStreak)
	}
	_, calls = runOnce("s12", "S12", xiaomi.PlayAPIMusic, xiaomi.PlayAPIURL)
	if len(calls) != 1 || !strings.HasPrefix(calls[0], "music:") {
		t.Fatalf("after learning music: calls = %v, want single music push", calls)
	}

	// 2. L05C 默认走 music：第 1 次静默未取流后自动切 url 成功，但偶发 1 次不降级。
	_, calls = runOnce("l05c", "L05C", xiaomi.PlayAPIURL, "")
	if len(calls) < 2 || !strings.HasPrefix(calls[0], "music:") || !strings.HasPrefix(calls[1], "url:") {
		t.Fatalf("1st L05C fallback calls = %v, want music then url", calls)
	}
	devL05C, _ := st.Device(ctx, "l05c")
	if devL05C.PlayAPILearned != "" || devL05C.PlayAPIStreak != 1 {
		t.Fatalf("after 1st downgrade: learned=%q streak=%d, want '' / 1", devL05C.PlayAPILearned, devL05C.PlayAPIStreak)
	}

	// 3. 第 2 次仍需切 url 才取流 → 连续两次，落盘记住 url！
	_, calls = runOnce("l05c", "L05C", xiaomi.PlayAPIURL, "")
	if len(calls) < 2 || !strings.HasPrefix(calls[1], "url:") {
		t.Fatalf("2nd L05C fallback calls = %v, want music then url", calls)
	}
	devL05C, _ = st.Device(ctx, "l05c")
	if devL05C.PlayAPILearned != xiaomi.PlayAPIURL || devL05C.PlayAPIStreak != 0 {
		t.Fatalf("after 2nd downgrade: learned=%q streak=%d, want url / 0", devL05C.PlayAPILearned, devL05C.PlayAPIStreak)
	}

	// 4. 第 3 次直接首推 url，一次即成功，零等待！
	_, calls = runOnce("l05c", "L05C", xiaomi.PlayAPIURL, "")
	if len(calls) != 1 || !strings.HasPrefix(calls[0], "url:") {
		t.Fatalf("3rd L05C calls = %v, want single url push", calls)
	}

	// 5. 优中选优回迁：固件修复后 url 不通、music 通，自动切回 music 后 1 次即恢复默认！
	_, calls = runOnce("l05c", "L05C", xiaomi.PlayAPIMusic, "")
	if len(calls) < 2 || !strings.HasPrefix(calls[0], "url:") || !strings.HasPrefix(calls[1], "music:") {
		t.Fatalf("upgrade back calls = %v, want url then music", calls)
	}
	devL05C, _ = st.Device(ctx, "l05c")
	if devL05C.PlayAPILearned != "" || devL05C.PlayAPIStreak != 0 {
		t.Fatalf("after upgrading back to default music: learned=%q streak=%d, want '' / 0", devL05C.PlayAPILearned, devL05C.PlayAPIStreak)
	}
}

func TestPlayAPIDualRouteThenSwitchAPIToHome(t *testing.T) {
	ctx := context.Background()
	st, err := store.Open(ctx, filepath.Join(t.TempDir(), "dual.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer st.Close()
	if _, err := st.SyncDevices(ctx, []store.DiscoveredDevice{{DeviceID: "d1", Name: "小爱", Hardware: "L05C", Presence: "online"}}, time.Now()); err != nil {
		t.Fatal(err)
	}
	sp := &apiSwitchSpeaker{acceptAPI: xiaomi.PlayAPIURL, acceptSub: "192.168.1.10", fetched: make(chan struct{})}
	fast := Timing{
		Settle:      5 * time.Millisecond,
		Guard:       140 * time.Millisecond,
		Poll:        20 * time.Millisecond,
		UnmuteAfter: 30 * time.Millisecond,
		MaxReplays:  2,
	}
	eng := New(sp, st, slog.New(slog.DiscardHandler), fast)
	tr := Track{
		URL:      "http://192.168.1.10:18561/stream/a.mp3",
		Route:    store.RouteHome,
		AltURL:   "https://music.example.com/stream/a.mp3",
		AltRoute: store.RouteAway,
		Label:    "测试曲",
		Fetched:  sp.fetched,
	}
	if _, err := eng.Start(ctx, Request{DeviceID: "d1", Hardware: "L05C", Kind: "test", Follows: true, Track: tr}); err != nil {
		t.Fatal(err)
	}
	select {
	case <-sp.fetched:
	case <-time.After(3 * time.Second):
		sp.mu.Lock()
		got := append([]string{}, sp.calls...)
		sp.mu.Unlock()
		t.Fatalf("never fetched via home+url, calls=%v", got)
	}
	eng.Release("d1")
	sp.mu.Lock()
	got := append([]string{}, sp.calls...)
	sp.mu.Unlock()
	if len(got) < 3 ||
		!strings.HasPrefix(got[0], "music:http://192.168.1.10") ||
		!strings.HasPrefix(got[1], "music:https://music.example.com") ||
		!strings.HasPrefix(got[2], "url:http://192.168.1.10") {
		t.Fatalf("dual-route + api fallback order = %v", got)
	}
}

func TestDiagnoseNoFetchAndStructuredLog(t *testing.T) {
	cases := []struct {
		name      string
		url       string
		hw        string
		wantSub   string
		wantKind  string
		statusErr error
	}{
		{"loopback", "http://127.0.0.1:18561/stream/tok123456.m4a", "L05C", "本机回环地址", "loopback", nil},
		{"docker", "http://172.17.0.2:18561/stream/tok123456.mp3", "L05C", "容器内网", "docker_bridge", nil},
		{"ipv6", "http://[2001:db8::1]:18561/stream/tok123456.mp3", "L05C", "IPv6", "ipv6", nil},
		{"https_domain", "https://home.example.com/stream/tok123456.m4a", "L05C", "HTTPS 证书链", "domain", nil},
		{"lan_ip", "http://192.168.31.10:18561/stream/tok123456.m4a", "L05C", "2.4GHz", "private_ipv4", xiaomi.ErrNotLinked},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			prof := InspectStreamURL(tc.url)
			if prof.HostKind != tc.wantKind {
				t.Fatalf("HostKind = %q, want %q", prof.HostKind, tc.wantKind)
			}
			diag := DiagnoseNoFetch(NoFetchInput{
				Hardware:       tc.hw,
				Kind:           "test",
				PrimaryProfile: prof,
				Attempts: []PushAttempt{
					{API: xiaomi.PlayAPIMusic, Profile: prof, OK: true},
					{API: xiaomi.PlayAPIURL, Profile: prof, OK: true},
				},
				PollCount:     3,
				LastStatusErr: tc.statusErr,
			})
			if !strings.Contains(diag.Detail, tc.wantSub) {
				t.Fatalf("Detail missing %q:\n%s", tc.wantSub, diag.Detail)
			}
			if strings.Contains(diag.Detail, "tok123456") || strings.Contains(diag.Detail, "home.example.com") || strings.Contains(diag.Detail, "192.168.31.10") {
				t.Fatalf("Detail leaked sensitive URL info:\n%s", diag.Detail)
			}
			if diag.TriedAPIs != "player_play_music→player_play_url" {
				t.Fatalf("TriedAPIs = %q", diag.TriedAPIs)
			}
		})
	}

	// 端到端验证未取流时会同时试两种接口并写出脱敏 Warn 诊断日志。
	ctx := context.Background()
	st, err := store.Open(ctx, filepath.Join(t.TempDir(), "diag.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer st.Close()
	_, _ = st.SyncDevices(ctx, []store.DiscoveredDevice{{DeviceID: "d1", Name: "卧室小爱", Hardware: "L05C", Presence: "online"}}, time.Now())

	ring := logx.NewRing(50, "")
	logger := logx.NewWithRing(io.Discard, "", true, ring)
	sp := &apiSwitchSpeaker{fetched: make(chan struct{})} // 永远不取流
	fast := Timing{
		Settle:      5 * time.Millisecond,
		Guard:       120 * time.Millisecond,
		Poll:        20 * time.Millisecond,
		UnmuteAfter: 30 * time.Millisecond,
		MaxReplays:  2,
	}
	eng := New(sp, st, logger, fast)
	run, err := eng.Run(ctx, Request{
		DeviceID: "d1",
		Hardware: "L05C",
		Kind:     "test",
		Follows:  true,
		Track:    Track{URL: "https://secret-home.example.com:8443/stream/supersecrettoken12345.m4a", Label: "提示音", Fetched: sp.fetched},
	})
	if err != nil {
		t.Fatal(err)
	}
	if run.Outcome != store.OutcomeDispatched {
		t.Fatalf("outcome = %q, want dispatched", run.Outcome)
	}
	if !strings.Contains(run.Detail, "player_play_music→player_play_url") || !strings.Contains(run.Detail, "HTTPS 证书链") {
		t.Fatalf("unexpected run.Detail:\n%s", run.Detail)
	}
	entries := ring.Query("warn", "接管", "未取流诊断", 10)
	if len(entries) == 0 {
		t.Fatalf("expected warn diagnostic log in ring, got entries=%+v", ring.Query("", "", "", 20))
	}
	attrs := entries[0].Attrs
	if attrs["音箱型号"] != "L05C" || attrs["尝试接口"] != "player_play_music→player_play_url" || attrs["地址类型"] != "domain" || attrs["端口"] != "8443" {
		t.Fatalf("unexpected diag log attrs: %+v", attrs)
	}
	for k, v := range attrs {
		if strings.Contains(v, "secret-home.example.com") || strings.Contains(v, "supersecrettoken12345") {
			t.Fatalf("diag log leaked sensitive value in %s=%q", k, v)
		}
	}
}
