package hooks

import (
	"context"
	"encoding/json"
	"io"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func TestJSONTemplatePreservesTypesAndEscapesText(t *testing.T) {
	raw := []byte(`{"event":"list.synced","at":"2026-12-04T10:00:00Z","data":{"list":"歌单\"第一行\n第二行","total":9007199254740993}}`)
	template := `{"total":"{{total}}","message":"刷新 {{list}}","content":"{{data}}","missing":"{{missing}}","flags":[true,null]}`
	rendered, err := renderJSONTemplate(ListSynced, template, raw)
	if err != nil {
		t.Fatal(err)
	}
	var parsed struct {
		Total   json.Number
		Message string
		Content map[string]json.RawMessage
		Missing any
		Flags   []any
	}
	if err := json.Unmarshal(rendered, &parsed); err != nil || parsed.Total != "9007199254740993" ||
		parsed.Message != "刷新 歌单\"第一行\n第二行" || parsed.Content["total"] == nil || parsed.Missing != nil ||
		len(parsed.Flags) != 2 || parsed.Flags[0] != true || parsed.Flags[1] != nil {
		t.Fatalf("rendered = %s, %v", rendered, err)
	}
	missing, err := PreviewJSON(SongMissing, `{"title":"{{event}}","content":"{{message}}"}`)
	if err != nil || !strings.Contains(missing, `"content": "有歌放不了：晴天 · 周杰伦\n音箱：客厅音箱\n原因：音箱没有拉取音频"`) {
		t.Fatalf("message = %s, %v", missing, err)
	}
	for _, bad := range []string{
		`{"total": }`, `{"title":"{{title}}"}`, `{"{{total}}":1}`, `{"total":"{{total"}`, `{} []`, strings.Repeat(" ", MaxJSONTemplateBytes+1),
	} {
		if _, err := PreviewJSON(ListSynced, bad); err == nil {
			t.Errorf("invalid template accepted: %.60q", bad)
		}
	}
}

func TestGenericWebhookCustomJSONDelivery(t *testing.T) {
	type received struct {
		event, signature, test, contentType string
		body                                []byte
	}
	requests := make(chan received, 4)
	receiver := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		raw, err := io.ReadAll(r.Body)
		if err != nil {
			t.Error(err)
		}
		requests <- received{r.Header.Get("X-TrackFerry-Event"), r.Header.Get(Header), r.Header.Get("X-TrackFerry-Test"), r.Header.Get("Content-Type"), raw}
		w.WriteHeader(http.StatusNoContent)
	}))
	defer receiver.Close()

	file := filepath.Join(t.TempDir(), "hooks.json")
	store := &Service{File: file}
	hook, err := store.Put(Hook{URL: receiver.URL, Provider: Generic, On: true, Events: []string{SongStarted, SongFinished},
		Templates: map[string]string{SongStarted: `{"song":"{{title}}","kind":"{{event}}"}`}})
	if err != nil {
		t.Fatal(err)
	}
	service := &Service{File: file}
	if err := service.Load(); err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = service.Delete(hook.ID) })
	check := func(kind, sample string) received {
		t.Helper()
		select {
		case actual := <-requests:
			if actual.event != kind || actual.test != sample || actual.contentType != "application/json" || actual.signature != Sign(hook.Secret, actual.body) {
				t.Fatalf("unexpected wire request: %+v", actual)
			}
			return actual
		case <-time.After(3 * time.Second):
			t.Fatal("no webhook request")
			return received{}
		}
	}
	ctx := context.Background()
	if test, err := service.TryEvent(ctx, hook.ID, SongStarted); err != nil || !test.OK || !test.Sample || len(service.LastResults()) != 0 {
		t.Fatalf("sample = %+v, %v; last = %+v", test, err, service.LastResults())
	}
	sample := check(SongStarted, "true")
	preview, err := PreviewJSON(SongStarted, hook.Templates[SongStarted])
	if err != nil || preview != string(sample.body) {
		t.Fatalf("sample body %s, preview %s, error %v", sample.body, preview, err)
	}
	service.Emit(SongStarted, map[string]any{"title": "夜曲"})
	active := check(SongStarted, "")
	if !strings.Contains(string(active.body), `"song": "夜曲"`) {
		t.Fatalf("event has the wrong body: %s", active.body)
	}
	service.Emit(SongFinished, map[string]any{"title": "夜曲"})
	fallback := check(SongFinished, "")
	if !strings.Contains(string(fallback.body), `"data":{"title":"夜曲"}`) {
		t.Fatalf("default body changed: %s", fallback.body)
	}
	if result, err := service.Try(ctx, hook.ID); err != nil || !result.OK {
		t.Fatalf("connection test: %+v, %v", result, err)
	}
	check(Test, "")
	if _, err := service.TryEvent(ctx, hook.ID, ListSynced); err == nil {
		t.Fatal("test accepted an unsubscribed event")
	}
}
