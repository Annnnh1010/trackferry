package aimode

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"trackferry/internal/store"
	"trackferry/internal/xiaomi"
)

func TestProvidersUseExpectedProtocol(t *testing.T) {
	for _, test := range []struct{ kind, path, response string }{
		{"chat", "/chat/completions", `{"choices":[{"message":{"content":"回答"}}]}`},
		{"responses", "/responses", `{"output":[{"type":"reasoning","content":[{"type":"output_text","text":"私有"}]},{"type":"message","content":[{"type":"output_text","text":"回答"}]}]}`},
		{"claude", "/messages", `{"content":[{"type":"thinking","text":"私有"},{"type":"text","text":"回答"}]}`},
		{"gemini", "/models/fixture:generateContent", `{"candidates":[{"content":{"parts":[{"thought":true,"text":"私有"},{"text":"回答"}]}}]}`},
		{"ollama", "/api/chat", `{"message":{"content":"回答"}}`},
	} {
		t.Run(test.kind, func(t *testing.T) {
			srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
				if r.Method != "POST" || r.URL.Path != test.path {
					t.Errorf("unexpected request: %s %s", r.Method, r.URL.Path)
				}
				if test.kind == "gemini" && r.Header.Get("x-goog-api-key") != "key" {
					t.Error("Gemini key missing")
				}
				if test.kind == "claude" && r.Header.Get("anthropic-version") == "" {
					t.Error("Anthropic version missing")
				}
				fmt.Fprint(w, test.response)
			}))
			defer srv.Close()
			got, err := Reply(t.Context(), Provider{Kind: test.kind, URL: srv.URL, Model: "fixture", Key: "key"}, "", []Message{{"user", "测试"}})
			if err != nil || got != "回答" {
				t.Fatalf("got %q, %v", got, err)
			}
		})
	}
}

func TestModelsContinuation(t *testing.T) {
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Query().Get("pageToken") == "next" {
			fmt.Fprint(w, `{"models":[{"name":"models/second","supportedGenerationMethods":["generateContent"]}]}`)
			return
		}
		fmt.Fprint(w, `{"models":[{"name":"models/first","supportedGenerationMethods":["generateContent"]},{"name":"models/embed","supportedGenerationMethods":["embedContent"]}],"nextPageToken":"next"}`)
	}))
	defer srv.Close()
	ids, err := Models(t.Context(), Provider{Kind: "gemini", URL: srv.URL})
	if err != nil || strings.Join(ids, ",") != "first,second" {
		t.Fatalf("%v %v", ids, err)
	}
}

func TestMiMoTTS(t *testing.T) {
	data := []byte("ID3TestSoundData")
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path != "/v1/chat/completions" || r.Header.Get("api-key") != "key" {
			t.Errorf("wrong MiMo request %s", r.URL.Path)
		}
		var body struct {
			Model    string
			Messages []Message
			Audio    map[string]string
		}
		if err := json.NewDecoder(r.Body).Decode(&body); err != nil || body.Model != "mimo-v2.5-tts" || len(body.Messages) != 2 || body.Messages[1] != (Message{"assistant", "晚上好"}) || body.Audio["voice"] != "茉莉" {
			t.Errorf("wrong body %+v (%v)", body, err)
		}
		fmt.Fprintf(w, `{"choices":[{"message":{"audio":{"data":%s}}}]}`, mustJSON(data))
	}))
	defer srv.Close()
	a, err := Synthesize(t.Context(), Voice{Provider: Provider{Kind: "mimo", URL: srv.URL + "/v1", Model: "mimo-v2.5-tts", Key: "key"}, Voice: "茉莉", Style: "温和"}, "晚上好")
	if err != nil || a.Format != "mp3" || !bytes.Equal(a.Data, data) {
		t.Fatalf("%+v %v", a, err)
	}
}

func mustJSON(data []byte) []byte { raw, _ := json.Marshal(data); return raw }

func TestSecretOnlyRetainedForSameDestination(t *testing.T) {
	p := filepath.Join(t.TempDir(), "voice.json")
	s, err := New(p, nil, nil, nil)
	if err != nil {
		t.Fatal(err)
	}
	cfg := s.View().Config
	cfg.Chat.Key = "only-on-nas"
	if err := s.Save(cfg); err != nil {
		t.Fatal(err)
	}
	cfg = s.View().Config
	if !cfg.Chat.HasKey || cfg.Chat.Key != "" {
		t.Fatal("export leaked the key or lost its indicator")
	}
	if got := s.Chat(cfg.Chat).Key; got != "only-on-nas" {
		t.Fatal("saved key was not reused")
	}
	cfg.Chat.URL = "https://other.invalid/v1"
	if got := s.Chat(cfg.Chat).Key; got != "" {
		t.Fatal("saved key escaped to another provider")
	}
	f, err := os.Stat(p)
	if err != nil || f.Mode().Perm() != 0600 {
		t.Fatalf("credentials permissions: %v %v", f, err)
	}
}

type fakeSpeaker struct {
	speak   chan string
	wake    chan struct{}
	playing atomic.Int64
}

func (f *fakeSpeaker) Speak(_ context.Context, _ string, text string) error {
	f.playing.Store(1)
	f.speak <- text
	return nil
}
func (f *fakeSpeaker) Wake(context.Context, string, string) error { f.wake <- struct{}{}; return nil }
func (*fakeSpeaker) PlaySpeechURL(context.Context, string, string, string, string) error {
	panic("unexpected URL")
}
func (*fakeSpeaker) PlayerOp(context.Context, string, string) error { return nil }
func (f *fakeSpeaker) PlayStatus(context.Context, string) (xiaomi.PlayStatus, error) {
	if f.playing.Swap(0) == 1 {
		return xiaomi.PlayStatus{Status: xiaomi.PlayPlaying}, nil
	}
	return xiaomi.PlayStatus{}, nil
}

func TestConversationReopensOnlyAfterPlaybackAndCanExit(t *testing.T) {
	sp := &fakeSpeaker{speak: make(chan string, 2), wake: make(chan struct{}, 2)}
	inputs := make(chan string, 2)
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		body, _ := io.ReadAll(r.Body)
		inputs <- string(body)
		fmt.Fprint(w, `{"choices":[{"message":{"content":"模型回答"}}]}`)
	}))
	defer srv.Close()
	s, err := New(filepath.Join(t.TempDir(), "voice.json"), sp, nil, func(context.Context, string) (store.Device, error) {
		return store.Device{DeviceID: "lx", Hardware: "LX06", MiotDID: "1", InAccount: true, Mode: store.ModeObserve}, nil
	})
	if err != nil {
		t.Fatal(err)
	}
	cfg := s.View().Config
	cfg.Enabled = true
	cfg.Chat = Provider{Kind: "chat", URL: srv.URL, Model: "test"}
	cfg.Devices = []DevicePrefs{{"lx", true}}
	if err := s.Save(cfg); err != nil {
		t.Fatal(err)
	}
	ctx, cancel := context.WithTimeout(t.Context(), 8*time.Second)
	defer cancel()
	record := func(text string) xiaomi.Record { return xiaomi.Record{Query: text, Time: time.Now().UnixMilli()} }
	if s.Accept(ctx, "other", record(cfg.Phrase)) || s.Accept(ctx, "lx", record("打开客厅灯")) {
		t.Fatal("ordinary audio or unselected speaker captured")
	}
	if !s.Accept(ctx, "lx", record("小爱同学，超级变化形态为什么？")) {
		t.Fatal("prefix without punctuation failed")
	}
	select {
	case text := <-sp.speak:
		if text != "模型回答" {
			t.Fatal(text)
		}
	case <-ctx.Done():
		t.Fatal("no response")
	}
	if s.Accept(ctx, "lx", record("还在播报")) {
		t.Fatal("captured while speaking")
	}
	select {
	case <-sp.wake:
	case <-ctx.Done():
		t.Fatal("no wake")
	}
	for {
		view := s.View()
		if view.Events[len(view.Events)-1].Stage == "续听" {
			break
		}
		select {
		case <-ctx.Done():
			t.Fatal("no follow-up window")
		case <-time.After(5 * time.Millisecond):
		}
	}
	if !s.Accept(ctx, "lx", record("为什么呢")) {
		t.Fatal("follow-up not accepted")
	}
	<-inputs
	select {
	case in := <-inputs:
		if !strings.Contains(in, "模型回答") || !strings.Contains(in, "为什么呢") {
			t.Fatal("follow-up lost context")
		}
	case <-ctx.Done():
		t.Fatal("no follow-up request")
	}
	if !s.Accept(ctx, "lx", record("退出 AI 模式")) || len(s.View().Active) != 0 {
		t.Fatal("exit did not stop the session")
	}
}

func TestSpokenAnswerRemovesUnsafeSpeechFormats(t *testing.T) {
	raw := "# 先清洁唱片\n**用柔软的刷子。** [说明](https://example.com/docs)\n" +
		"```python\nprint(\"do not speak\")\n```\n打印语句 `print(1)` 无需朗读。\n" +
		"| 型号 | 转速 |\n$ curl https://private.example.com\nprint(\"plain code\")\nwww.example.com\n"
	got := SpokenAnswer(raw)
	for _, fragment := range []string{"https", "example", "print(", "```", "**", "转速", "$"} {
		if strings.Contains(got, fragment) {
			t.Errorf("unexpected %q in %q", fragment, got)
		}
	}
	if !strings.Contains(got, "先清洁唱片") || !strings.Contains(got, "用柔软的刷子") {
		t.Fatal(got)
	}
	if got := SpokenAnswer("```js\nalert(1)\n```"); !strings.Contains(got, "换个问法") {
		t.Fatal(got)
	}
}

func TestSlowReplyWaitsForCue(t *testing.T) {
	sp := &fakeSpeaker{speak: make(chan string, 1)}
	allow := make(chan struct{})
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		select {
		case <-r.Context().Done():
			return
		case <-allow:
		}
		fmt.Fprint(w, `{"choices":[{"message":{"content":"模型正式回答"}}]}`)
	}))
	defer srv.Close()
	s := &Service{speaker: sp}
	c := defaults()
	c.Chat = Provider{Kind: "chat", URL: srv.URL, Model: "slow"}
	ctx, cancel := context.WithTimeout(t.Context(), 10*time.Second)
	defer cancel()
	done := make(chan completion, 1)
	go func() {
		text, err := s.answer(ctx, store.Device{DeviceID: "lx"}, c, []Message{{"user", "问题"}}, func() {}, func(string, string) {})
		done <- completion{text, err}
	}()
	select {
	case <-sp.speak:
	case <-ctx.Done():
		t.Fatal("no waiting cue")
	}
	start := time.Now()
	close(allow)
	select {
	case answer := <-done:
		if answer.err != nil || answer.text != "模型正式回答" || time.Since(start) < 2*time.Second {
			t.Fatalf("answer raced cue: %+v", answer)
		}
	case <-ctx.Done():
		t.Fatal("no answer")
	}
	select {
	case text := <-sp.speak:
		t.Fatalf("repeated cue: %s", text)
	default:
	}
}

// The offline Kokoro voice is no longer offered: a saved choice of it turns into 小爱's own voice.
func TestSavedKokoroBecomesXiaoai(t *testing.T) {
	p := filepath.Join(t.TempDir(), "ai.json")
	os.WriteFile(p, []byte(`{"phrase":"超级变化形态","speech":{"kind":"kokoro","voice":"3"},"fallback":"kokoro"}`), 0o600)
	s, err := New(p, nil, nil, nil)
	if err != nil {
		t.Fatal(err)
	}
	if v := s.View().Config; v.Speech.Kind != "xiaoai" || v.Fallback != "xiaoai" || v.validate() != nil {
		t.Fatalf("%+v %v", v.Speech, v.validate())
	}
}

// The model is asked while 小爱's own reply is being stopped; the answer is spoken only after.
func TestModelIsAskedWhileTheNativeReplyStops(t *testing.T) {
	sp := &fakeSpeaker{speak: make(chan string, 2), wake: make(chan struct{}, 2)}
	asked := make(chan struct{}, 1)
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		asked <- struct{}{}
		fmt.Fprint(w, `{"choices":[{"message":{"content":"模型回答"}}]}`)
	}))
	defer srv.Close()
	s, err := New(filepath.Join(t.TempDir(), "voice.json"), sp, nil, func(context.Context, string) (store.Device, error) {
		return store.Device{DeviceID: "lx", Hardware: "LX06", MiotDID: "1", InAccount: true, Mode: store.ModeObserve}, nil
	})
	if err != nil {
		t.Fatal(err)
	}
	stopped := make(chan struct{})
	s.InterruptVoice = func(ctx context.Context, _ string) (bool, error) {
		select {
		case <-stopped:
		case <-ctx.Done():
		}
		return true, nil
	}
	cfg := s.View().Config
	cfg.Enabled, cfg.WaitCue = true, false
	cfg.Chat = Provider{Kind: "chat", URL: srv.URL, Model: "test"}
	cfg.Devices = []DevicePrefs{{"lx", false}}
	if err := s.Save(cfg); err != nil {
		t.Fatal(err)
	}
	ctx, cancel := context.WithTimeout(t.Context(), 5*time.Second)
	defer cancel()
	s.Accept(ctx, "lx", xiaomi.Record{Query: "超级变化形态为什么天是蓝的", Time: time.Now().UnixMilli()})
	select {
	case <-asked:
	case <-ctx.Done():
		t.Fatal("the model waited for the stop")
	}
	select {
	case text := <-sp.speak:
		t.Fatalf("spoke %q before 小爱 stopped", text)
	case <-time.After(200 * time.Millisecond):
	}
	close(stopped)
	select {
	case <-sp.speak:
	case <-ctx.Done():
		t.Fatal("no answer")
	}
}
