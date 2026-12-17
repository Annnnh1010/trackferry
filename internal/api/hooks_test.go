package api

import (
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"strings"
	"testing"

	"trackferry/internal/hooks"
	"trackferry/internal/library"
	"trackferry/internal/routing"
)

func TestHookTelegramSettingsAndPreview(t *testing.T) {
	server, token := newServer(t)
	server.Hooks = &hooks.Service{File: filepath.Join(t.TempDir(), "hooks.json")}
	server.Library, server.Router = &library.Library{}, &routing.Router{}
	handler := server.Handler()
	send := func(method, path, body string, status int) *httptest.ResponseRecorder {
		t.Helper()
		request := httptest.NewRequest(method, path, strings.NewReader(body))
		request.Header.Set("Authorization", "Bearer "+token)
		response := httptest.NewRecorder()
		handler.ServeHTTP(response, request)
		if response.Code != status {
			t.Fatalf("%s %s: HTTP %d, %s", method, path, response.Code, response.Body)
		}
		if strings.Contains(response.Body.String(), "private-bot-token") {
			t.Fatalf("Bot Token read back through %s %s", method, path)
		}
		return response
	}
	added := send(http.MethodPost, "/api/hooks", `{"provider":"telegram","bot_token":"123456:private-bot-token","chat_id":"-1001234567","thread_id":18,
		"on":true,"events":["song.started"],"templates":{"song.started":"正在播放 {{title}}"}}`, http.StatusOK)
	var hook hookView
	if err := json.Unmarshal(added.Body.Bytes(), &hook); err != nil || hook.Provider != hooks.Telegram || hook.ThreadID != 18 || hook.URL != "" {
		t.Fatalf("created hook = %+v, %v", hook, err)
	}
	view := send(http.MethodGet, "/api/hooks", "", http.StatusOK)
	if !strings.Contains(view.Body.String(), "正在播放") {
		t.Fatal("saved template is missing")
	}
	send(http.MethodPut, "/api/hooks/"+hook.ID, `{"provider":"telegram","chat_id":"-1001234567","thread_id":19,"events":["song.started"]}`, http.StatusOK)
	if saved := server.Hooks.Hooks()[0]; !strings.Contains(saved.URL, "private-bot-token") || saved.ThreadID != 19 || saved.On {
		t.Fatal("update did not retain Token and apply new settings")
	}
	preview := send(http.MethodPost, "/api/hooks/preview", `{"event":"song.started","template":"正在播放 {{title}}"}`, http.StatusOK)
	if !strings.Contains(preview.Body.String(), "正在播放 晴天") {
		t.Fatal("preview did not render sample data")
	}
	send(http.MethodPost, "/api/hooks/preview", `{"event":"list.synced","template":"{{title}}"}`, http.StatusBadRequest)
}
