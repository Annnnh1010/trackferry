package api

import (
	"bytes"
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"testing"
	"time"

	"trackferry/internal/store"
	"trackferry/internal/stream"
	"trackferry/internal/takeover"
)

func doJSON(t *testing.T, h http.Handler, method, path, token string, payload any) (*httptest.ResponseRecorder, map[string]any) {
	t.Helper()
	var buf bytes.Buffer
	if payload != nil {
		if err := json.NewEncoder(&buf).Encode(payload); err != nil {
			t.Fatal(err)
		}
	}
	req := httptest.NewRequest(method, path, &buf)
	if token != "" {
		req.Header.Set("Authorization", "Bearer "+token)
	}
	req.Header.Set("Content-Type", "application/json")
	rec := httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	var body map[string]any
	if err := json.Unmarshal(rec.Body.Bytes(), &body); err != nil {
		t.Fatalf("%s %s: invalid json %q", method, path, rec.Body.String())
	}
	return rec, body
}

func TestStereoPairsAPIValidationAndCRUD(t *testing.T) {
	s, tok := newServer(t)
	s.Config.TakeoverSpeakers = []string{"*"}
	h := s.Handler()
	if _, err := s.Store.SyncDevices(context.Background(), []store.DiscoveredDevice{
		{DeviceID: "d1", Name: "客厅左", Hardware: "LX06", Presence: "online"},
		{DeviceID: "d2", Name: "客厅右", Hardware: "LX06", Presence: "online"},
		{DeviceID: "d3", Name: "卧室", Hardware: "L15A", Presence: "online"},
	}, time.Now()); err != nil {
		t.Fatal(err)
	}

	// 初始列表为空
	rec, body := do(t, h, "/api/stereo", tok)
	if rec.Code != http.StatusOK {
		t.Fatalf("GET /api/stereo: code %d body %v", rec.Code, body)
	}
	if pairs := body["pairs"].([]any); len(pairs) != 0 {
		t.Fatalf("expected empty pairs, got %v", pairs)
	}

	// 非法参数：同一台音箱不能自组立体声
	rec, _ = doJSON(t, h, http.MethodPost, "/api/stereo", tok, map[string]any{
		"name":           "客厅",
		"lead_device_id": "d1",
		"peer_device_id": "d1",
		"play_api":       "url",
		"verified":       true,
	})
	if rec.Code != http.StatusBadRequest {
		t.Fatalf("same speaker: got %d, want 400", rec.Code)
	}

	// 非法参数：启用必须同时带有效路线
	rec, _ = doJSON(t, h, http.MethodPost, "/api/stereo", tok, map[string]any{
		"name":           "客厅",
		"lead_device_id": "d1",
		"peer_device_id": "d2",
		"play_api":       "",
		"verified":       true,
	})
	if rec.Code != http.StatusBadRequest {
		t.Fatalf("verified without play_api: got %d, want 400", rec.Code)
	}

	// 正常保存已实测确认的立体声组合
	rec, body = doJSON(t, h, http.MethodPost, "/api/stereo", tok, map[string]any{
		"name":           "客厅立体声",
		"lead_device_id": "d1",
		"peer_device_id": "d2",
		"play_api":       "url",
		"verified":       true,
	})
	if rec.Code != http.StatusOK {
		t.Fatalf("create stereo pair: code %d body %v", rec.Code, body)
	}
	pair := body["pair"].(map[string]any)
	id := pair["id"].(string)
	if id == "" || pair["lead_name"] != "客厅左" || pair["peer_name"] != "客厅右" || pair["play_api"] != "url" || pair["verified"] != true {
		t.Fatalf("unexpected pair view: %v", pair)
	}
	// 方案 A：确认启用立体声组合后，已放行接管的音箱自动切至接管模式
	if pair["lead_mode"] != store.ModeTakeover || pair["peer_mode"] != store.ModeTakeover {
		t.Fatalf("expected verified stereo pair to auto-enable takeover on allowed speakers, got lead=%v peer=%v", pair["lead_mode"], pair["peer_mode"])
	}

	// 冲突校验：d2 已在客厅立体声里，不能再和 d3 组合
	rec, _ = doJSON(t, h, http.MethodPost, "/api/stereo", tok, map[string]any{
		"name":           "冲突组合",
		"lead_device_id": "d3",
		"peer_device_id": "d2",
		"play_api":       "music_type",
		"verified":       true,
	})
	if rec.Code != http.StatusConflict {
		t.Fatalf("overlapping speaker: got %d, want 409", rec.Code)
	}

	// 更新同一组合：对调主副箱并切换为 music_type
	rec, body = doJSON(t, h, http.MethodPost, "/api/stereo", tok, map[string]any{
		"id":             id,
		"name":           "客厅立体声",
		"lead_device_id": "d2",
		"peer_device_id": "d1",
		"play_api":       "music_type",
		"verified":       true,
	})
	if rec.Code != http.StatusOK {
		t.Fatalf("update stereo pair: code %d body %v", rec.Code, body)
	}
	pair = body["pair"].(map[string]any)
	if pair["lead_device_id"] != "d2" || pair["play_api"] != "music_type" {
		t.Fatalf("updated pair mismatch: %v", pair)
	}

	// 测试接口：非法路线返回 400
	s.Engine = takeover.New(nil, s.Store, s.Log, takeover.Timing{})
	s.Stream = stream.New("http://127.0.0.1:18561", t.TempDir())
	rec, _ = doJSON(t, h, http.MethodPost, "/api/stereo/test", tok, map[string]any{
		"device_id": "d2",
		"play_api":  "invalid",
	})
	if rec.Code != http.StatusBadRequest {
		t.Fatalf("invalid test play_api: got %d, want 400", rec.Code)
	}

	// 解散组合
	rec, _ = doJSON(t, h, http.MethodDelete, "/api/stereo/"+id, tok, nil)
	if rec.Code != http.StatusOK {
		t.Fatalf("delete stereo pair: code %d", rec.Code)
	}
	rec, body = do(t, h, "/api/stereo", tok)
	if pairs := body["pairs"].([]any); len(pairs) != 0 {
		t.Fatalf("expected empty pairs after delete, got %v", pairs)
	}
}
