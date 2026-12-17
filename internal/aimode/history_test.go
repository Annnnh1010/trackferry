package aimode

import (
	"context"
	"fmt"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"trackferry/internal/store"
)

func TestAIHistoryPagesUseStableTurnIDsAndKeepRawReply(t *testing.T) {
	s, err := New(filepath.Join(t.TempDir(), "ai.json"), nil, nil, nil)
	if err != nil {
		t.Fatal(err)
	}
	for range 11 {
		s.newTurnLocked(&turn{}, "study", "")
	}
	active := &turn{}
	s.sessions["study"] = active
	s.newTurnLocked(active, "study", "")
	first := s.History(1, 0)
	s.newTurnLocked(&turn{}, "other", "另一台音箱")
	s.newTurnLocked(active, "study", "另一轮")
	second := s.History(2, first.Anchor)
	refreshed := s.History(1, first.Anchor)
	if first.Total != 12 || first.Pages != 2 || len(first.Items) != 10 || len(second.Items) != 2 ||
		len(refreshed.Items[0].Turns) != 2 || refreshed.Items[0].ID != first.Items[0].ID ||
		second.Items[0].ID >= first.Items[9].ID || refreshed.Items[0].Title != "另一轮" {
		t.Fatalf("page 1=%+v page 2=%+v", first, second)
	}
	upstream := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		fmt.Fprint(w, `{"choices":[{"message":{"content":"<think>私有</think>**完整答复** https://example.com/"}}]}`)
	}))
	defer upstream.Close()
	ctx := s.traceContext(t.Context(), active, "study")
	r, err := Reply(ctx, Provider{Kind: "chat", URL: upstream.URL, Model: "test", Key: "secret-key"}, "不入记录", []Message{{Role: "user", Content: "提问"}})
	if err != nil || strings.Contains(r, "https://") {
		t.Fatalf("%q %v", r, err)
	}
	recordSpeech(ctx, Voice{Provider: Provider{Kind: "xiaoai"}}, r, time.Now())
	detail, ok := s.Turn(active.trace.ID)
	if !ok || len(detail.Models) != 1 || !strings.Contains(detail.Models[0].Text, "**完整答复** https://example.com/") || strings.Contains(detail.Models[0].Text, "私有") || detail.Speech[0].Text != r {
		t.Fatalf("%+v", detail)
	}
}

func TestAIExitAndIdleTimeoutGiveSpokenFeedback(t *testing.T) {
	sp := &fakeSpeaker{speak: make(chan string, 2)}
	s, err := New(filepath.Join(t.TempDir(), "ai.json"), sp, nil, func(context.Context, string) (store.Device, error) {
		return store.Device{DeviceID: "study", InAccount: true, Mode: store.ModeObserve}, nil
	})
	if err != nil {
		t.Fatal(err)
	}
	ctx, cancel := context.WithTimeout(t.Context(), 3*time.Second)
	defer cancel()
	for _, timeout := range []bool{false, true} {
		t.Run(fmt.Sprint("timeout=", timeout), func(t *testing.T) {
			turnCtx, stop := context.WithCancel(ctx)
			active := &turn{ctx: turnCtx, cancel: stop, lifetime: ctx}
			s.mu.Lock()
			s.sessions["study"] = active
			s.newTurnLocked(active, "study", "")
			s.mu.Unlock()
			if timeout {
				s.listen(active, "study", time.Now(), 15*time.Millisecond, true, "等待首问", "")
			} else {
				if s.End("study", active.sessionID-1) || !s.End("study", active.sessionID) {
					t.Fatal("exit was not scoped to the confirmed AI session")
				}
			}
			select {
			case text := <-sp.speak:
				if !strings.Contains(text, "已退出 AI 模式") || timeout != strings.Contains(text, "没听到") {
					t.Fatal(text)
				}
			case <-ctx.Done():
				t.Fatal("exit did not speak")
			}
			if len(s.History(1, 0).Active) != 0 {
				t.Fatal("exited session still active")
			}
		})
	}
}
