package takeover

import (
	"context"
	"log/slog"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"

	"trackferry/internal/store"
	"trackferry/internal/stream"
	"trackferry/internal/xiaomi"
)

type routeSwitchSpeaker struct {
	mu          sync.Mutex
	pushedURLs  []string
	acceptSubst string // 只有 URL 包含该子串时才模拟音箱来取流
	fetched     chan struct{}
	playing     bool
}

func (s *routeSwitchSpeaker) PlayStatus(context.Context, string) (xiaomi.PlayStatus, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.playing {
		return xiaomi.PlayStatus{Status: 1, AudioID: xiaomi.OurAudioID}, nil
	}
	return xiaomi.PlayStatus{Status: 0}, nil
}
func (s *routeSwitchSpeaker) Volume(context.Context, string) (int, error)    { return 40, nil }
func (s *routeSwitchSpeaker) SetVolume(context.Context, string, int) error   { return nil }
func (s *routeSwitchSpeaker) Stop(context.Context, string) error             { return nil }
func (s *routeSwitchSpeaker) PlayerOp(context.Context, string, string) error { return nil }
func (s *routeSwitchSpeaker) Speak(context.Context, string, string) error    { return nil }
func (s *routeSwitchSpeaker) PlayURL(_ context.Context, _ string, _ string, u string) error {
	s.mu.Lock()
	s.pushedURLs = append(s.pushedURLs, u)
	hit := s.acceptSubst != "" && strings.Contains(u, s.acceptSubst)
	if hit && !s.playing {
		s.playing = true
		close(s.fetched)
	}
	s.mu.Unlock()
	return nil
}
func (s *routeSwitchSpeaker) PlayMusic(ctx context.Context, dev, hw, u string) error {
	return s.PlayURL(ctx, dev, hw, u)
}

func TestSpeakerAutoRouteFallbackAndLearning(t *testing.T) {
	ctx := context.Background()
	st, err := store.Open(ctx, filepath.Join(t.TempDir(), "route.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer st.Close()
	if _, err := st.SyncDevices(ctx, []store.DiscoveredDevice{{DeviceID: "d1", Name: "外地小爱", Hardware: "LX06", Presence: "online"}}, time.Now()); err != nil {
		t.Fatal(err)
	}
	streams := stream.New("", t.TempDir())
	streams.SetBases("http://192.168.1.10:18561", "https://music.example.com", "http://192.168.1.10:18561")

	fast := Timing{
		Settle:      5 * time.Millisecond,
		Guard:       120 * time.Millisecond,
		Poll:        20 * time.Millisecond,
		UnmuteAfter: 30 * time.Millisecond,
		MaxReplays:  2,
	}

	runOnce := func(accept string) []string {
		sp := &routeSwitchSpeaker{acceptSubst: accept, fetched: make(chan struct{})}
		eng := New(sp, st, slog.New(slog.DiscardHandler), fast)
		dev, err := st.Device(ctx, "d1")
		if err != nil {
			t.Fatal(err)
		}
		h, err := streams.Tone()
		if err != nil {
			t.Fatal(err)
		}
		tr := Track{URL: h.URL, Label: "提示音", Fetched: sp.fetched}
		ApplyTrackRoute(&tr, h, dev, streams)
		if _, err := eng.Start(ctx, Request{DeviceID: "d1", Hardware: "LX06", Kind: "test", Follows: true, Track: tr}); err != nil {
			t.Fatal(err)
		}
		select {
		case <-sp.fetched:
		case <-time.After(2 * time.Second):
			sp.mu.Lock()
			got := append([]string{}, sp.pushedURLs...)
			sp.mu.Unlock()
			t.Fatalf("speaker never fetched with accept=%q, pushed=%v", accept, got)
		}
		time.Sleep(40 * time.Millisecond) // 等异步落库
		eng.Release("d1")
		sp.mu.Lock()
		defer sp.mu.Unlock()
		return append([]string{}, sp.pushedURLs...)
	}

	// 第 1 次：先试在家地址，超时后换在外地址成功；偶然 1 次不记住在外
	urls1 := runOnce("music.example.com")
	if len(urls1) < 2 || !strings.HasPrefix(urls1[0], "http://192.168.1.10:18561/") || !strings.HasPrefix(urls1[1], "https://music.example.com/") {
		t.Fatalf("1st run urls = %v, want home then away", urls1)
	}
	dev, _ := st.Device(ctx, "d1")
	if dev.RouteLearned != "" || dev.RouteStreak != 1 {
		t.Fatalf("after 1st switch: learned=%q streak=%d, want '' / 1", dev.RouteLearned, dev.RouteStreak)
	}

	// 第 2 次：再次换到在外地址才成功 → 连续两次，记住在外！
	urls2 := runOnce("music.example.com")
	if len(urls2) < 2 || !strings.HasPrefix(urls2[1], "https://music.example.com/") {
		t.Fatalf("2nd run urls = %v, want home then away", urls2)
	}
	dev, _ = st.Device(ctx, "d1")
	if dev.RouteLearned != store.RouteAway || dev.RouteStreak != 0 {
		t.Fatalf("after 2nd switch: learned=%q streak=%d, want away / 0", dev.RouteLearned, dev.RouteStreak)
	}

	// 第 3 次：直接首推在外地址，一次成功！
	urls3 := runOnce("music.example.com")
	if len(urls3) != 1 || !strings.HasPrefix(urls3[0], "https://music.example.com/") {
		t.Fatalf("3rd run urls = %v, want single away push", urls3)
	}

	// 第 4、5 次：音箱搬回家了，在外不通，自动换回在家，连续两次后重新记住在家！
	urls4 := runOnce("192.168.1.10")
	if len(urls4) < 2 || !strings.HasPrefix(urls4[0], "https://music.example.com/") || !strings.HasPrefix(urls4[1], "http://192.168.1.10:18561/") {
		t.Fatalf("4th run urls = %v, want away then home", urls4)
	}
	_ = runOnce("192.168.1.10")
	dev, _ = st.Device(ctx, "d1")
	if dev.RouteLearned != store.RouteHome {
		t.Fatalf("after moving back home: learned=%q, want home", dev.RouteLearned)
	}

	// 固定为在外时，只推在外，不设备选
	_ = st.SetDeviceRoutePin(ctx, "d1", store.RouteAway)
	dev, _ = st.Device(ctx, "d1")
	route, base, altRoute, altBase := ResolveSpeakerRoute(dev, streams)
	if route != store.RouteAway || base != "https://music.example.com" || altRoute != "" || altBase != "" {
		t.Fatalf("pinned away resolved = (%q, %q, %q, %q)", route, base, altRoute, altBase)
	}
}

func TestTrackStartWithKeepsRoutesTogether(t *testing.T) {
	whole := Track{URL: "http://home/stream/whole.mp3", Route: "home", AltURL: "https://away/stream/whole.mp3", AltRoute: "away"}
	whole.startWith(Track{URL: "http://home/stream/cut.mp3", Route: "home", AltURL: "https://away/stream/cut.mp3", AltRoute: "away"})
	if whole.AltURL != "https://away/stream/cut.mp3" {
		t.Fatalf("换线路会回到整首开头: %q", whole.AltURL)
	}
	if got := whole.via("away"); got.URL != "https://away/stream/cut.mp3" || got.Route != "away" || got.AltURL != "http://home/stream/cut.mp3" {
		t.Fatalf("via(away) = %+v", got)
	}
	if got := whole.via(""); got.URL != whole.URL {
		t.Fatalf("via(\"\") = %+v", got)
	}
}

// 在家没取到、改走另备的在外流时，歌放完的信号来自那条新流，要能接下一首；
// 音箱迟来取了原来那条时，仍看原来那条。
func TestEndFollowsTheStreamTheSpeakerFetched(t *testing.T) {
	for _, c := range []struct {
		name, accept string
		late         bool
	}{{"取了另备的流", "away.example.com", false}, {"迟来取了原来的流", "away.example.com", true}} {
		t.Run(c.name, func(t *testing.T) {
			ctx := context.Background()
			st, err := store.Open(ctx, filepath.Join(t.TempDir(), "alt.db"))
			if err != nil {
				t.Fatal(err)
			}
			defer st.Close()
			if _, err := st.SyncDevices(ctx, []store.DiscoveredDevice{{DeviceID: "d1", Name: "外地小爱", Hardware: "LX06", Presence: "online"}}, time.Now()); err != nil {
				t.Fatal(err)
			}
			sp := &routeSwitchSpeaker{acceptSubst: c.accept, fetched: make(chan struct{})}
			eng := New(sp, st, slog.New(slog.DiscardHandler), Timing{Settle: 5 * time.Millisecond, Guard: 120 * time.Millisecond, Poll: 20 * time.Millisecond,
				UnmuteAfter: 30 * time.Millisecond, MaxReplays: 2, EndSlack: 10 * time.Millisecond, MaxWatch: 10 * time.Second})
			never, again := make(chan struct{}), make(chan struct{})
			track := Track{URL: "http://home.example.com/a.flac", Route: store.RouteHome, Fetched: never, Restarted: never,
				AltURL: "https://away.example.com/a.flac", AltRoute: store.RouteAway}
			alt := Track{URL: "https://away.example.com/b.mp3", Route: store.RouteAway, Fetched: sp.fetched, Restarted: again, MP3: true}
			if c.late {
				track.Fetched, track.Restarted = sp.fetched, again
				alt.Fetched, alt.Restarted = never, never
			}
			track.AltPrepare = func(context.Context) (Track, bool) { return alt, true }
			ended := make(chan End, 1)
			if _, err := eng.Start(ctx, Request{DeviceID: "d1", Hardware: "LX06", Kind: "test", Follows: true, Track: track,
				Ended: func(e End) { ended <- e }}); err != nil {
				t.Fatal(err)
			}
			<-sp.fetched
			time.AfterFunc(200*time.Millisecond, func() { close(again) })
			select {
			case e := <-ended:
				if e != EndPlayed {
					t.Fatalf("ended = %v, want EndPlayed", e)
				}
			case <-time.After(5 * time.Second):
				t.Fatal("歌放完后没有结束，下一首接不上")
			}
		})
	}
}

func TestPlayingTrackPicksTheFetchedStream(t *testing.T) {
	done, never := make(chan struct{}), make(chan struct{})
	close(done)
	main := Track{URL: "home", Route: store.RouteHome, AltURL: "away", AltRoute: store.RouteAway, Fetched: done}
	alt := &Track{URL: "away", Route: store.RouteAway, Fetched: done, MP3: true}
	if got, route := playingTrack(main, alt, "away", store.RouteAway); !got.MP3 || route != store.RouteAway {
		t.Fatalf("都取过、最后推在外: %+v %q", got, route)
	}
	if got, route := playingTrack(main, alt, "home", store.RouteHome); got.MP3 || route != store.RouteHome {
		t.Fatalf("都取过、最后推在家: %+v %q", got, route)
	}
	alt.Fetched = never
	if got, route := playingTrack(main, alt, "away", store.RouteAway); got.MP3 || route != store.RouteHome {
		t.Fatalf("只取了在家: %+v %q", got, route)
	}
	if got, route := playingTrack(main, nil, "away", store.RouteAway); got.URL != "home" || route != store.RouteAway {
		t.Fatalf("没有另备的流: %+v %q", got, route)
	}
}
