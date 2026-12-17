package aimode

import (
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"slices"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"trackferry/internal/intent"
	"trackferry/internal/library"
	"trackferry/internal/online"
	"trackferry/internal/routing"
	"trackferry/internal/store"
	"trackferry/internal/tv"
	"trackferry/internal/xiaomi"
)

func TestMusicToolRequestsAcrossProviderProtocols(t *testing.T) {
	args := `{"intent":"find","candidates":[{"title":"遇见","artist":"孙燕姿"}]}`
	str, _ := json.Marshal(args)
	for _, tc := range []struct {
		kind, path string
		toolKey    string
		body       string
	}{
		{"chat", "/chat/completions", "function", fmt.Sprintf(`{"choices":[{"message":{"tool_calls":[{"function":{"name":"lookup_tracks","arguments":%s}}]}}]}`, str)},
		{"responses", "/responses", "parameters", fmt.Sprintf(`{"output":[{"type":"function_call","name":"lookup_tracks","arguments":%s}]}`, str)},
		{"claude", "/messages", "input_schema", fmt.Sprintf(`{"content":[{"type":"tool_use","name":"lookup_tracks","input":%s}]}`, args)},
		{"gemini", "/models/test:generateContent", "functionDeclarations", fmt.Sprintf(`{"candidates":[{"content":{"parts":[{"functionCall":{"name":"lookup_tracks","args":%s}}]}}]}`, args)},
		{"ollama", "/api/chat", "function", fmt.Sprintf(`{"message":{"tool_calls":[{"function":{"name":"lookup_tracks","arguments":%s}}]}}`, args)},
		{"mimo-chat", "/chat/completions", "function", fmt.Sprintf(`{"choices":[{"message":{"tool_calls":[{"function":{"name":"lookup_tracks","arguments":%s}}]}}]}`, str)},
	} {
		t.Run(tc.kind, func(t *testing.T) {
			srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
				var req struct{ Tools json.RawMessage }
				if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
					t.Error(err)
				}
				if r.URL.Path != tc.path || !strings.Contains(string(req.Tools), `"`+tc.toolKey+`"`) || !strings.Contains(string(req.Tools), lookupName) {
					t.Errorf("wrong tool schema: %s %s", r.URL.Path, req.Tools)
				}
				fmt.Fprint(w, tc.body)
			}))
			defer srv.Close()
			answer, err := requestMusic(t.Context(), Provider{Kind: tc.kind, URL: srv.URL, Model: "test"}, "", []Message{{"user", "帮我找歌"}}, true)
			if err != nil || len(answer.calls) != 1 {
				t.Fatalf("%+v %v", answer, err)
			}
			q, err := parseMusicCall(answer.calls[0])
			if err != nil || q.Candidates[0].Title != "遇见" {
				t.Fatalf("%+v %v", q, err)
			}
		})
	}
}

func TestMusicTextCompatibilityAndArgumentValidation(t *testing.T) {
	var attempts atomic.Int32
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		body, _ := io.ReadAll(r.Body)
		if attempts.Add(1) == 1 {
			w.WriteHeader(http.StatusBadRequest)
			return
		}
		if strings.Contains(string(body), `"tools":`) || !strings.Contains(string(body), "当前模型使用文本工具格式") {
			t.Error("compatibility request did not switch format")
		}
		text, _ := json.Marshal(`{"name":"lookup_tracks","arguments":{"intent":"find","candidates":[]}}`)
		fmt.Fprintf(w, `{"choices":[{"message":{"content":%s}}]}`, text)
	}))
	defer srv.Close()
	answer, err := requestMusic(t.Context(), Provider{Kind: "chat", URL: srv.URL, Model: "test"}, "", []Message{{"user", "帮我找歌"}}, true)
	if err != nil || len(answer.calls) != 1 || attempts.Load() != 2 {
		t.Fatalf("%+v %v", answer, err)
	}
	for _, raw := range []string{`{"intent":"play","candidates":null}`, `{"intent":"play","candidates":[],"device_id":"x"}`, `{"intent":"delete","candidates":[]}`} {
		if _, err := parseMusicCall(musicCall{lookupName, json.RawMessage(raw)}); err == nil {
			t.Fatalf("accepted %s", raw)
		}
	}
}

func musicCatalog(t *testing.T) (*MusicTools, int64) {
	t.Helper()
	st, err := store.Open(t.Context(), filepath.Join(t.TempDir(), "music.sqlite"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { st.Close() })
	tracks := []store.TrackRow{
		{Path: "meet.mp3", Title: "遇见", Artist: "孙燕姿", Album: "The Moment", Format: "mp3", Tagged: true},
		{Path: "meet.flac", Title: "遇见", Artist: "孙燕姿", Album: "The Moment", Format: "flac", Tagged: true},
		{Path: "live.mp3", Title: "遇见 (Live)", Artist: "孙燕姿", Album: "现场", Format: "mp3", Tagged: true},
		{Path: "other.mp3", Title: "遇见", Artist: "另一位歌手", Format: "mp3", Tagged: true},
	}
	if err := st.SaveTracks(t.Context(), 1, tracks, nil); err != nil {
		t.Fatal(err)
	}
	catalog := library.New(t.TempDir(), st, nil)
	if err := catalog.Load(t.Context()); err != nil {
		t.Fatal(err)
	}
	id := catalog.Song("遇见", "孙燕姿", "原唱").Matches[0].ID
	return &MusicTools{Store: st, Router: &routing.Router{Library: catalog}, Remote: tv.NewRemote(), TV: true}, id
}

func TestMusicCatalogValidatesArtistVersionAndFormatDuplicates(t *testing.T) {
	m, _ := musicCatalog(t)
	for _, tc := range []struct {
		guess    songGuess
		expected int
	}{
		{songGuess{"遇见", "孙燕姿", "原唱"}, 1},
		{songGuess{"遇见", "孙燕姿", "现场"}, 1},
		{songGuess{"遇见", "孙燕姿", ""}, 2},
		{songGuess{"遇见", "错的歌手", ""}, 0},
		{songGuess{"并没有的歌", "孙燕姿", ""}, 0},
	} {
		got := m.lookup(t.Context(), []songGuess{tc.guess}, false)
		if len(got.tracks) != tc.expected {
			t.Errorf("%+v -> %+v", tc.guess, got.tracks)
		}
	}
}

func TestTargetedTVUsesRealRemoteQueue(t *testing.T) {
	m, id := musicCatalog(t)
	tv1 := "living-tv"
	if _, err := m.Store.AddTV(t.Context(), tv1, "客厅电视", time.Now().Format(time.RFC3339), []byte("hash")); err != nil {
		t.Fatal(err)
	}
	if _, err := m.Store.RenameTV(t.Context(), tv1, "客厅电视"); err != nil {
		t.Fatal(err)
	}
	m.Remote.Sync(tv1, tv.Heartbeat{Epoch: "tv-run", Sequence: 1})
	s := &Service{music: m}
	out, _ := s.destination(t.Context(), "source", "客厅电视")
	if out.id != tv1 || !out.ready {
		t.Fatalf("wrong output: %+v", out)
	}
	a := musicAction{track: MusicTrack{id: id, Title: "遇见", Artist: "孙燕姿"}, output: out}
	if err := m.submit(t.Context(), a); err != nil {
		t.Fatal(err)
	}
	update := m.Remote.Sync(tv1, tv.Heartbeat{Epoch: "tv-run", Sequence: 2})
	if update.Command == nil || update.Command.Action != "load" || update.Command.Items[0].ID != id {
		t.Fatalf("wrong queue: %+v", update.Command)
	}
	m.Remote.Gone(tv1)
	if err := m.submit(t.Context(), a); err != errMusicOutput {
		t.Fatalf("offline tv: %v", err)
	}
}

type musicFixture struct {
	lookupCount atomic.Int32
	applied     chan musicAction
	targets     []musicOutput
}

func (m *musicFixture) lookup(_ context.Context, guesses []songGuess, _ bool) searchResult {
	m.lookupCount.Add(1)
	if len(guesses) > 0 && guesses[0].Title == "遇见" && (guesses[0].Artist == "孙燕姿" || guesses[0].Artist == "") {
		return searchResult{tracks: []MusicTrack{{Title: "遇见", Artist: "孙燕姿", Source: "library", id: 42}}}
	}
	return searchResult{}
}
func (m *musicFixture) outputs(context.Context) ([]musicOutput, error) { return m.targets, nil }
func (m *musicFixture) submit(_ context.Context, a musicAction) error  { m.applied <- a; return nil }

func musicFixtureProvider(t *testing.T, destination string) Provider {
	t.Helper()
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		params, _ := json.Marshal(musicRequest{Intent: "find", Candidates: []songGuess{{"遇见", "孙燕姿", ""}}, Destination: destination})
		encoded, _ := json.Marshal(string(params))
		fmt.Fprintf(w, `{"choices":[{"message":{"tool_calls":[{"function":{"name":"lookup_tracks","arguments":%s}}]}}]}`, encoded)
	}))
	t.Cleanup(srv.Close)
	return Provider{Kind: "chat", URL: srv.URL, Model: "fixture"}
}

func TestMusicSessionUsesLookupThenConfirmationAcrossSpokenTurns(t *testing.T) {
	sp := &fakeSpeaker{speak: make(chan string, 4), wake: make(chan struct{}, 4)}
	fixture := &musicFixture{applied: make(chan musicAction, 4), targets: []musicOutput{{id: "study", name: "书房音箱", kind: "speaker", ready: true}, {id: "living", name: "客厅电视", kind: "tv", ready: true}}}
	s, err := New(filepath.Join(t.TempDir(), "ai.json"), sp, nil, func(context.Context, string) (store.Device, error) {
		return store.Device{DeviceID: "study", Hardware: "LX06", MiotDID: "1", InAccount: true, Mode: store.ModeObserve}, nil
	})
	if err != nil {
		t.Fatal(err)
	}
	s.music = fixture
	cfg := s.View().Config
	cfg.Enabled = true
	cfg.WaitCue = false
	cfg.Chat = musicFixtureProvider(t, "客厅电视")
	cfg.Devices = []DevicePrefs{{"study", false}}
	if err := s.Save(cfg); err != nil {
		t.Fatal(err)
	}
	ctx, cancel := context.WithTimeout(t.Context(), 5*time.Second)
	defer cancel()
	voice := func(text string) bool {
		return s.Accept(ctx, "study", xiaomi.Record{Query: text, Time: time.Now().UnixMilli()})
	}
	if !voice(cfg.Phrase + "，帮我找一首歌，是孙燕姿唱的，想在客厅电视上听。") {
		t.Fatal("entry ignored")
	}
	select {
	case text := <-sp.speak:
		if !strings.Contains(text, "你的曲库里有这首") || !strings.Contains(text, "客厅电视放吗") {
			t.Fatal(text)
		}
	case <-ctx.Done():
		t.Fatal("missing voice response")
	}
	select {
	case <-fixture.applied:
		t.Fatal("played before confirmation")
	default:
	}
	for {
		events := s.View().Events
		if events[len(events)-1].Stage == "等待追问" {
			break
		}
		select {
		case <-ctx.Done():
			t.Fatal("manual follow-up unavailable")
		case <-time.After(time.Millisecond):
		}
	}
	if !voice(cfg.Phrase + "，就是这个") {
		t.Fatal("confirmation ignored")
	}
	select {
	case a := <-fixture.applied:
		if a.track.id != 42 || a.output.id != "living" {
			t.Fatalf("wrong action: %+v", a)
		}
	case <-ctx.Done():
		t.Fatal("song not submitted")
	}
	if fixture.lookupCount.Load() != 1 {
		t.Fatal("did not use the verified song")
	}
}

func TestMusicDefaultNamedAndOfflineTargets(t *testing.T) {
	fixture := &musicFixture{targets: []musicOutput{{id: "study", name: "书房音箱", kind: "speaker", ready: true}, {id: "living", name: "客厅电视", kind: "tv", ready: false}, {id: "bed", name: "卧室电视", kind: "tv", ready: true}}}
	s := &Service{music: fixture}
	step := func(string, string) {}
	run := func(p Provider, text string, state *musicState) musicTurn {
		got, err := s.musicTurn(t.Context(), p, "", []Message{{"user", text}}, "study", state, step)
		if err != nil {
			simple, ok := clearSong(text)
			t.Fatalf("%q: %v, intent %+v, direct=%t %+v", text, err, intent.Parse(text), ok, simple)
		}
		return got
	}
	got := run(Provider{}, "放孙燕姿原唱的《遇见》", &musicState{})
	if got.action == nil || got.action.output.id != "study" {
		t.Fatalf("wrong default target: %+v", got)
	}
	state := &musicState{}
	got = run(musicFixtureProvider(t, "客厅电视"), "帮我找孙燕姿的遇见，想在客厅电视上听", state)
	if got.action != nil || !strings.Contains(got.Text, "客厅电视现在不可用") {
		t.Fatalf("silently replaced named TV: %+v", got)
	}
	got = run(Provider{}, "好", state)
	if got.action == nil || got.action.output.id != "study" {
		t.Fatalf("confirmed fallback did not play here: %+v", got)
	}
	got = run(musicFixtureProvider(t, "卧室电视"), "帮我找一首歌，孙燕姿唱的", &musicState{})
	if got.action != nil || got.Destination != "书房音箱" {
		t.Fatalf("model invented another device: %+v", got)
	}
	got = run(musicFixtureProvider(t, ""), "在影音室放孙燕姿的遇见", &musicState{})
	if got.action != nil || got.Destination != "" || !strings.Contains(got.Text, "指定的设备") {
		t.Fatalf("model dropped a spoken destination: %+v", got)
	}
}

func TestOnlineConfirmationConsumesShortAnswer(t *testing.T) {
	for _, reply := range []string{"要", "查吧", "搜一下"} {
		t.Run(reply, func(t *testing.T) {
			m, _ := musicCatalog(t)
			s := &Service{music: m}
			state := &musicState{task: true, offerOnline: true, request: musicRequest{Intent: "find", Candidates: []songGuess{{Title: "曲库没有这首"}}}}
			var stages []string
			got, err := s.musicTurn(t.Context(), Provider{}, "", []Message{{Role: "user", Content: reply}}, "study", state, func(stage, _ string) { stages = append(stages, stage) })
			if err != nil || state.offerOnline || !state.online || !strings.Contains(got.Text, "没有启用的在线音源") || !slices.Contains(stages, "确认在线查询") || !slices.Contains(stages, "在线音源") {
				t.Fatalf("%+v %+v %v %v", got, state, stages, err)
			}
		})
	}
}

type onlineQuerySpy struct{ asked chan string }

func (onlineQuerySpy) Name() string { return "fixture" }
func (s onlineQuerySpy) Search(_ context.Context, query string) ([]online.Candidate, error) {
	s.asked <- query
	return nil, nil
}
func (onlineQuerySpy) Resolve(context.Context, online.Candidate) (string, error) {
	panic("a search with no results should not resolve audio")
}

func TestOnlineConfirmationSearchesEnabledSourcesOnce(t *testing.T) {
	m, _ := musicCatalog(t)
	spy := onlineQuerySpy{asked: make(chan string, 2)}
	m.Router.Online = online.New(nil, http.DefaultClient, spy)
	s := &Service{music: m}
	state := &musicState{task: true, offerOnline: true, request: musicRequest{Intent: "find", Candidates: []songGuess{{Title: "曲库没有的歌", Artist: "原来的歌手"}}}}
	got, err := s.musicTurn(t.Context(), Provider{}, "", []Message{{Role: "user", Content: "要"}}, "study", state, func(string, string) {})
	if err != nil || len(spy.asked) != 1 || !strings.Contains(<-spy.asked, "原来的歌手") || strings.Contains(got.Text, "要我查在线音源吗") || state.offerOnline {
		t.Fatalf("did not finish the confirmed search: %+v %v", got, err)
	}
}

func TestPendingSongAcceptsCommonConfirmations(t *testing.T) {
	for _, reply := range []string{"要播放", "播放", "放", "播吧", "放一下", "好的放吧", "可以放了", "嗯", "行", "没错", "开始放吧", "要播放。"} {
		if !confirmMusic(reply) {
			t.Errorf("%q not taken as confirmation", reply)
		}
	}
	for _, reply := range []string{"不要", "别放", "要听晴天", "放到客厅电视", "这是哪首", "换一首", "不是这首", "要放吗", "放下一首", "放《晴天》"} {
		if confirmMusic(reply) {
			t.Errorf("%q wrongly taken as confirmation", reply)
		}
	}
	fixture := &musicFixture{targets: []musicOutput{{id: "study", name: "书房音箱", kind: "speaker", ready: true}}}
	s := &Service{music: fixture}
	for _, reply := range []string{"要播放", "播放"} {
		state := &musicState{}
		got, err := s.musicTurn(t.Context(), musicFixtureProvider(t, ""), "", []Message{{"user", "帮我找一首歌，是孙燕姿唱的"}}, "study", state, func(string, string) {})
		if err != nil || got.action != nil || state.pending == nil {
			t.Fatalf("no pending candidate: %+v %v", got, err)
		}
		// An empty provider fails if the reply goes back to the model.
		got, err = s.musicTurn(t.Context(), Provider{}, "", []Message{{"user", reply}}, "study", state, func(string, string) {})
		if err != nil || got.action == nil || got.action.output.id != "study" {
			t.Fatalf("%q did not play the pending song: %+v %v", reply, got, err)
		}
	}
}
