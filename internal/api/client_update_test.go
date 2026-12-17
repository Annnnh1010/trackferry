package api

import (
	"bytes"
	"context"
	"crypto/sha256"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"testing"

	"trackferry/internal/store"
	"trackferry/internal/update"
)

func TestClientUpdateMemberCannotInstallServer(t *testing.T) {
	s, _, _ := setupClientTestServer(t)
	s.Update = update.New("owner/repo", "1.20.0", false, nil)
	s.Update.SetClientAppDir(t.TempDir())
	ctx := context.Background()
	member, err := s.Store.CreateMember(ctx, "update-fixture", "更新测试成员", store.AdminCredential{Hash: []byte{1}, Salt: []byte{1}, Iterations: 1})
	if err != nil {
		t.Fatal(err)
	}
	const token = "mock-member-client-token"
	hash := sha256.Sum256([]byte(token))
	if err := s.Store.CreateClientDevice(ctx, store.ClientDevice{ID: "update-device", UserID: member.ID, Name: "测试客户端"}, hash[:]); err != nil {
		t.Fatal(err)
	}
	handler := s.Handler()
	route := clientAPI + "/update"
	rec := clientCall(handler, http.MethodGet, route+"?platform=android&arch=universal", token, "", nil, "")
	if rec.Code != http.StatusOK {
		t.Fatalf("member app update status: %d %s", rec.Code, rec.Body.String())
	}
	var state struct {
		Server map[string]json.RawMessage `json:"server"`
		App    update.AppStatus           `json:"app"`
	}
	if err := json.Unmarshal(rec.Body.Bytes(), &state); err != nil {
		t.Fatal(err)
	}
	if len(state.Server) != 2 || string(state.Server["current"]) != `"1.20.0"` || state.App.Version != "1.20.0" {
		t.Fatalf("incorrect member view: %+v", state)
	}
	for _, path := range []string{"/server/check", "/server/install"} {
		rec = clientCall(handler, http.MethodPost, route+path, token, "", nil, "")
		if rec.Code != http.StatusForbidden {
			t.Fatalf("member called %s: %d", path, rec.Code)
		}
	}
	rec = clientCall(handler, http.MethodGet, route+"/app/file?platform=windows&arch=x64", token, "", nil, "")
	if rec.Code != http.StatusConflict {
		t.Fatalf("unstaged app delivered: %d", rec.Code)
	}
}

func TestClientUpdateFileRespondsWithRangeAndEntityTag(t *testing.T) {
	request := httptest.NewRequest(http.MethodGet, "/", nil)
	request.Header.Set("Range", "bytes=4-")
	request.Header.Set("If-Range", `"test-sha"`)
	reply := httptest.NewRecorder()
	serveClientUpdateFile(reply, request, "trackferry-test.exe", bytes.NewReader([]byte("01234567")),
		update.AppStatus{Version: "1.2.3", SHA256: "test-sha"})
	if reply.Code != http.StatusPartialContent || reply.Body.String() != "4567" ||
		reply.Header().Get("Content-Range") != "bytes 4-7/8" ||
		reply.Header().Get("Content-Length") != "4" ||
		reply.Header().Get("ETag") != `"test-sha"` {
		t.Fatalf("unexpected resumable response: %d, %v, %q", reply.Code, reply.Header(), reply.Body.String())
	}
}

func TestClientUpdateEventUsesTheSameMemberViewAsPolling(t *testing.T) {
	server := &Server{Update: update.New("owner/repo", "1.20.0", false, nil)}
	server.Update.SetClientAppDir(t.TempDir())
	for _, platform := range []string{"android&arch=universal", "windows&arch=x64"} {
		request := httptest.NewRequest(http.MethodGet, clientAPI+"/update?platform="+platform, nil)
		ctx := withPrincipal(request.Context(), Principal{Kind: PrincipalUser, Role: store.RoleMember})
		request = request.WithContext(ctx)
		reply := httptest.NewRecorder()
		server.clientUpdateStatus(reply, request)
		if reply.Code != http.StatusOK {
			t.Fatalf("poll: %d %s", reply.Code, reply.Body.String())
		}
		events := server.clientUpdateEvents(request)
		event := string(events())
		var compact bytes.Buffer
		if err := json.Compact(&compact, reply.Body.Bytes()); err != nil {
			t.Fatal(err)
		}
		if event != "event: update\ndata: "+compact.String()+"\n\n" {
			t.Fatalf("event and poll differ: %q != %q", event, reply.Body.String())
		}
		if duplicate := events(); len(duplicate) != 0 {
			t.Fatalf("unchanged status generated a duplicate event: %q", duplicate)
		}
	}
}
