package api

import (
	"bytes"
	"context"
	"encoding/base64"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"testing"
	"time"

	"trackferry/internal/auth"
	"trackferry/internal/library"
	shelf "trackferry/internal/lists"
	"trackferry/internal/live"
	"trackferry/internal/routing"
	"trackferry/internal/store"
	"trackferry/internal/stream"
	"trackferry/internal/tv"
)

// 1x1 像素合法 PNG，用于本地封面测试（完全虚构数据，无外部依赖）。
const tinyPNGBase64 = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII="

func setupClientTestServer(t *testing.T) (*Server, string, string) {
	t.Helper()
	ctx := context.Background()
	s, admin := newServer(t)

	// 设置管理员密码供 /api/client/v1/auth 测试使用
	hash, salt, err := auth.Hash("demo-admin-pass-2026")
	if err != nil {
		t.Fatal(err)
	}
	if err := s.Store.SetAdminCredential(ctx, store.AdminCredential{Hash: hash, Salt: salt, Iterations: auth.Iterations}, true); err != nil {
		t.Fatal(err)
	}

	root := t.TempDir()
	albumDir := filepath.Join(root, "虚构专辑")
	if err := os.MkdirAll(albumDir, 0o755); err != nil {
		t.Fatal(err)
	}
	audioData := []byte("0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ")
	if err := os.WriteFile(filepath.Join(albumDir, "song1.wav"), audioData, 0o600); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(albumDir, "song2.wav"), []byte("second-demo-audio"), 0o600); err != nil {
		t.Fatal(err)
	}
	pngBytes, err := base64.StdEncoding.DecodeString(tinyPNGBase64)
	if err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(albumDir, "cover.png"), pngBytes, 0o600); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(albumDir, "song1.lrc"), []byte("[00:00.00]第一句测试歌词\n[00:05.00]第二句测试歌词\n"), 0o600); err != nil {
		t.Fatal(err)
	}

	if err := s.Store.SaveTracks(ctx, 1, []store.TrackRow{
		{
			Path:       "虚构专辑/song1.wav",
			Size:       int64(len(audioData)),
			MTimeMS:    1700000000000,
			Title:      "晨雾序曲",
			Artist:     "虚拟歌手甲",
			Album:      "晨雾集",
			AlbumID:    "alb-1",
			DurationMS: 180000,
			Format:     "wav",
			Cover:      library.LocalCover + base64.RawURLEncoding.EncodeToString([]byte("虚构专辑/cover.png")),
		},
		{
			Path:       "虚构专辑/song2.wav",
			Size:       17,
			MTimeMS:    1700000001000,
			Title:      "夜渡微光",
			Artist:     "虚拟歌手乙",
			Album:      "夜渡集",
			AlbumID:    "alb-2",
			DurationMS: 210000,
			Format:     "wav",
		},
	}, nil); err != nil {
		t.Fatal(err)
	}

	s.Library = library.New(root, s.Store, s.Log)
	if err := s.Library.Load(ctx); err != nil {
		t.Fatal(err)
	}
	s.Lists = &shelf.Service{St: s.Store, Lib: s.Library, Log: s.Log}
	if err := s.Lists.Start(ctx); err != nil {
		t.Fatal(err)
	}
	s.Router = &routing.Router{Library: s.Library, Lists: s.Lists}
	s.Stream = stream.New("", root)
	s.Live = live.New()
	s.Remote = tv.NewRemote()
	// 明确置空 s.Feiniu，验证无飞牛时本地封面等能力完全正常
	s.Feiniu = nil
	return s, admin, root
}

func clientCall(h http.Handler, method, path, token, body string, headers map[string]string, remoteAddr string) *httptest.ResponseRecorder {
	var r *http.Request
	if body != "" {
		r = httptest.NewRequest(method, path, strings.NewReader(body))
		r.Header.Set("Content-Type", "application/json")
	} else {
		r = httptest.NewRequest(method, path, nil)
	}
	if token != "" {
		r.Header.Set("Authorization", "Bearer "+token)
	}
	for k, v := range headers {
		r.Header.Set(k, v)
	}
	if remoteAddr != "" {
		r.RemoteAddr = remoteAddr
	}
	rec := httptest.NewRecorder()
	h.ServeHTTP(rec, r)
	return rec
}

func TestClientPingAndServerID(t *testing.T) {
	s, _, _ := setupClientTestServer(t)
	h := s.Handler()

	rec1 := clientCall(h, http.MethodGet, clientAPI+"/ping", "", "", nil, "192.168.1.20:51234")
	if rec1.Code != http.StatusOK {
		t.Fatalf("ping = %d: %s", rec1.Code, rec1.Body.String())
	}
	var p1 struct {
		ServerID        string          `json:"server_id"`
		Name            string          `json:"name"`
		Version         string          `json:"version"`
		ProtocolVersion int             `json:"protocol_version"`
		Time            string          `json:"time"`
		Capabilities    map[string]bool `json:"capabilities"`
	}
	if err := json.Unmarshal(rec1.Body.Bytes(), &p1); err != nil {
		t.Fatal(err)
	}
	if p1.ServerID == "" || p1.Name == "" || p1.Version != "test" || p1.ProtocolVersion != 1 || p1.Time == "" {
		t.Fatalf("unexpected ping payload: %+v", p1)
	}
	if !p1.Capabilities["library"] || !p1.Capabilities["live"] || !p1.Capabilities["stream"] {
		t.Fatalf("unexpected capabilities: %+v", p1.Capabilities)
	}

	// 再次 ping 必须返回完全一致的 server_id
	rec2 := clientCall(h, http.MethodGet, clientAPI+"/ping", "", "", nil, "192.168.1.20:51234")
	var p2 struct {
		ServerID string `json:"server_id"`
	}
	_ = json.Unmarshal(rec2.Body.Bytes(), &p2)
	if p2.ServerID != p1.ServerID {
		t.Fatalf("server_id unstable: %q vs %q", p1.ServerID, p2.ServerID)
	}
}

func TestClientAuthAllThreeFlowsAndDeviceManagement(t *testing.T) {
	s, admin, _ := setupClientTestServer(t)
	h := s.Handler()

	// 1) 6 位码配对流程
	startRec := clientCall(h, http.MethodPost, clientAPI+"/pair", "", `{"device_name":"我的安卓","platform":"phone","os_version":"Android 15","app_version":"1.0.0"}`, nil, "192.168.1.50:12345")
	if startRec.Code != http.StatusCreated {
		t.Fatalf("pair start = %d: %s", startRec.Code, startRec.Body.String())
	}
	var started struct {
		ID   string `json:"id"`
		Code string `json:"code"`
	}
	_ = json.Unmarshal(startRec.Body.Bytes(), &started)
	if started.ID == "" || len(started.Code) != 6 {
		t.Fatalf("bad pair start: %+v", started)
	}

	// 未确认前轮询应为 pending
	poll1 := clientCall(h, http.MethodGet, clientAPI+"/pair/"+started.ID, "", "", nil, "192.168.1.50:12345")
	if poll1.Code != http.StatusOK || !strings.Contains(poll1.Body.String(), `"pending"`) {
		t.Fatalf("poll pending = %d: %s", poll1.Code, poll1.Body.String())
	}

	// 管理员按 6 位码确认
	approveRec := clientCall(h, http.MethodPost, clientAPI+"/pair/approve", admin, `{"code":"`+started.Code+`"}`, nil, "192.168.1.2:443")
	if approveRec.Code != http.StatusOK {
		t.Fatalf("approve = %d: %s", approveRec.Code, approveRec.Body.String())
	}

	// 客户端领取一次性令牌
	poll2 := clientCall(h, http.MethodGet, clientAPI+"/pair/"+started.ID, "", "", nil, "192.168.1.50:12345")
	var approved struct {
		Status string             `json:"status"`
		Token  string             `json:"token"`
		Device store.ClientDevice `json:"device"`
	}
	_ = json.Unmarshal(poll2.Body.Bytes(), &approved)
	if poll2.Code != http.StatusOK || approved.Status != "approved" || approved.Token == "" || approved.Device.ID == "" {
		t.Fatalf("poll approved = %d: %s", poll2.Code, poll2.Body.String())
	}

	// 再次轮询不可再拿到令牌
	poll3 := clientCall(h, http.MethodGet, clientAPI+"/pair/"+started.ID, "", "", nil, "192.168.1.50:12345")
	if strings.Contains(poll3.Body.String(), approved.Token) || !strings.Contains(poll3.Body.String(), `"consumed"`) {
		t.Fatalf("second poll leaked token or wrong status: %s", poll3.Body.String())
	}

	// 拒绝流程
	rejStart := clientCall(h, http.MethodPost, clientAPI+"/pair", "", `{"device_name":"陌生设备","platform":"desktop"}`, nil, "192.168.1.51:12345")
	var rejP struct {
		ID string `json:"id"`
	}
	_ = json.Unmarshal(rejStart.Body.Bytes(), &rejP)
	if rec := clientCall(h, http.MethodPost, clientAPI+"/pair/"+rejP.ID+"/reject", admin, "", nil, ""); rec.Code != http.StatusOK {
		t.Fatalf("reject = %d: %s", rec.Code, rec.Body.String())
	}
	if rec := clientCall(h, http.MethodGet, clientAPI+"/pair/"+rejP.ID, "", "", nil, ""); !strings.Contains(rec.Body.String(), `"rejected"`) {
		t.Fatalf("poll rejected = %s", rec.Body.String())
	}

	// 2) 二维码配对流程
	qrCreate := clientCall(h, http.MethodPost, clientAPI+"/pair/qr/create", admin, "", nil, "192.168.1.2:443")
	if qrCreate.Code != http.StatusCreated {
		t.Fatalf("qr create = %d: %s", qrCreate.Code, qrCreate.Body.String())
	}
	var qrOut struct {
		QRToken   string `json:"qr_token"`
		QRPayload string `json:"qr_payload"`
	}
	_ = json.Unmarshal(qrCreate.Body.Bytes(), &qrOut)
	if qrOut.QRToken == "" || !strings.HasPrefix(qrOut.QRPayload, "trackferry://pair?") {
		t.Fatalf("bad qr payload: %+v", qrOut)
	}
	qrRedeem := clientCall(h, http.MethodPost, clientAPI+"/pair/qr", "", `{"qr_token":"`+qrOut.QRToken+`","device_name":"iPhone","platform":"phone"}`, nil, "203.0.113.8:55555")
	if qrRedeem.Code != http.StatusOK {
		t.Fatalf("qr redeem = %d: %s", qrRedeem.Code, qrRedeem.Body.String())
	}
	var qrAuth struct {
		Token  string             `json:"token"`
		Device store.ClientDevice `json:"device"`
	}
	_ = json.Unmarshal(qrRedeem.Body.Bytes(), &qrAuth)
	if qrAuth.Token == "" || qrAuth.Device.LastLink != store.LinkWAN {
		t.Fatalf("unexpected qr auth: %+v", qrAuth)
	}
	// 重复使用同一二维码必须失败
	if rec := clientCall(h, http.MethodPost, clientAPI+"/pair/qr", "", `{"qr_token":"`+qrOut.QRToken+`","device_name":"iPhone2","platform":"phone"}`, nil, ""); rec.Code != http.StatusGone {
		t.Fatalf("reuse qr = %d, want 410", rec.Code)
	}

	// 3) 管理员密码直接换取设备 Token
	if rec := clientCall(h, http.MethodPost, clientAPI+"/auth", "", `{"password":"wrong-password","device_name":"Win11","platform":"desktop"}`, nil, "192.168.1.60:12345"); rec.Code != http.StatusUnauthorized {
		t.Fatalf("wrong password = %d, want 401", rec.Code)
	}
	pwdRec := clientCall(h, http.MethodPost, clientAPI+"/auth", "", `{"password":"demo-admin-pass-2026","device_name":"Win11 台式机","platform":"desktop","os_version":"Windows 11"}`, nil, "192.168.1.60:12345")
	if pwdRec.Code != http.StatusOK {
		t.Fatalf("password auth = %d: %s", pwdRec.Code, pwdRec.Body.String())
	}
	if strings.Contains(pwdRec.Body.String(), "demo-admin-pass-2026") {
		t.Fatal("password auth response must never contain admin password")
	}
	var pwdAuth struct {
		Token  string             `json:"token"`
		Device store.ClientDevice `json:"device"`
	}
	_ = json.Unmarshal(pwdRec.Body.Bytes(), &pwdAuth)
	if pwdAuth.Token == "" || pwdAuth.Device.Platform != store.PlatformDesktop || pwdAuth.Device.LastLink != store.LinkLAN {
		t.Fatalf("bad password auth result: %+v", pwdAuth)
	}

	// 4) 设备列表、改名与即时吊销
	devList := clientCall(h, http.MethodGet, clientAPI+"/devices", admin, "", nil, "")
	if devList.Code != http.StatusOK {
		t.Fatalf("devices = %d: %s", devList.Code, devList.Body.String())
	}
	var listed struct {
		Devices []store.ClientDevice `json:"devices"`
	}
	_ = json.Unmarshal(devList.Body.Bytes(), &listed)
	if len(listed.Devices) != 3 {
		t.Fatalf("devices len = %d, want 3", len(listed.Devices))
	}

	renameRec := clientCall(h, http.MethodPatch, clientAPI+"/devices/"+approved.Device.ID, admin, `{"name":"主力安卓机"}`, nil, "")
	if renameRec.Code != http.StatusOK || !strings.Contains(renameRec.Body.String(), "主力安卓机") {
		t.Fatalf("rename = %d: %s", renameRec.Code, renameRec.Body.String())
	}

	// 吊销后即时失效
	revokeRec := clientCall(h, http.MethodDelete, clientAPI+"/devices/"+approved.Device.ID, admin, "", nil, "")
	if revokeRec.Code != http.StatusNoContent {
		t.Fatalf("revoke = %d: %s", revokeRec.Code, revokeRec.Body.String())
	}
	if rec := clientCall(h, http.MethodGet, clientAPI+"/outputs", approved.Token, "", nil, ""); rec.Code != http.StatusUnauthorized {
		t.Fatalf("revoked token should fail immediately, got %d", rec.Code)
	}

	// 自主注销后即时失效
	if rec := clientCall(h, http.MethodPost, clientAPI+"/logout", pwdAuth.Token, "", nil, ""); rec.Code != http.StatusOK {
		t.Fatalf("logout = %d: %s", rec.Code, rec.Body.String())
	}
	if rec := clientCall(h, http.MethodGet, clientAPI+"/outputs", pwdAuth.Token, "", nil, ""); rec.Code != http.StatusUnauthorized {
		t.Fatalf("logged-out token should fail immediately, got %d", rec.Code)
	}
}

func issueTestClientToken(t *testing.T, h http.Handler) string {
	t.Helper()
	rec := clientCall(h, http.MethodPost, clientAPI+"/auth", "", `{"password":"demo-admin-pass-2026","device_name":"测试机","platform":"phone"}`, nil, "192.168.1.99:12345")
	if rec.Code != http.StatusOK {
		t.Fatalf("issue token failed: %d %s", rec.Code, rec.Body.String())
	}
	var out struct {
		Token string `json:"token"`
	}
	_ = json.Unmarshal(rec.Body.Bytes(), &out)
	return out.Token
}

func TestClientLibrarySyncFullIncrementalAndStale(t *testing.T) {
	s, _, _ := setupClientTestServer(t)
	h := s.Handler()
	tok := issueTestClientToken(t, h)
	ctx := context.Background()

	// 1) since=0 全量同步（分页 limit=1）
	rec1 := clientCall(h, http.MethodGet, clientAPI+"/library/sync?since=0&limit=1", tok, "", nil, "192.168.1.99:12345")
	if rec1.Code != http.StatusOK {
		t.Fatalf("full sync page1 = %d: %s", rec1.Code, rec1.Body.String())
	}
	var p1 struct {
		Version       int64                 `json:"version"`
		LatestVersion int64                 `json:"latest_version"`
		FullSync      bool                  `json:"full_sync"`
		HasMore       bool                  `json:"has_more"`
		NextCursor    int64                 `json:"next_cursor"`
		Tracks        []clientTrack         `json:"tracks"`
		Albums        []clientAlbumSummary  `json:"albums"`
		Artists       []clientArtistSummary `json:"artists"`
	}
	_ = json.Unmarshal(rec1.Body.Bytes(), &p1)
	if !p1.FullSync || !p1.HasMore || p1.NextCursor == 0 || len(p1.Tracks) != 1 || len(p1.Albums) != 2 || len(p1.Artists) != 2 {
		t.Fatalf("unexpected page1: %+v", p1)
	}
	// 确认绝不暴露服务端磁盘路径
	if strings.Contains(rec1.Body.String(), "虚构专辑/song1.wav") && !strings.Contains(p1.Tracks[0].Cover, library.LocalCover) {
		t.Fatalf("unexpected path leak: %s", rec1.Body.String())
	}

	// 第二页
	rec2 := clientCall(h, http.MethodGet, clientAPI+"/library/sync?since=0&limit=1&cursor=1", tok, "", nil, "")
	var p2 struct {
		FullSync bool          `json:"full_sync"`
		HasMore  bool          `json:"has_more"`
		Tracks   []clientTrack `json:"tracks"`
	}
	_ = json.Unmarshal(rec2.Body.Bytes(), &p2)
	if !p2.FullSync || p2.HasMore || len(p2.Tracks) != 1 || p2.Tracks[0].ID != 2 {
		t.Fatalf("unexpected page2: %+v", p2)
	}

	// 2) 曲库变更：通过收藏接口点亮曲目 1 + 删除曲目 2
	if rec := clientCall(h, http.MethodPost, clientAPI+"/favorites", tok, `{"track_id":1}`, nil, ""); rec.Code != http.StatusOK {
		t.Fatalf("favorite track 1 = %d: %s", rec.Code, rec.Body.String())
	}
	if err := s.Store.DropTracks(ctx, []int64{2}); err != nil {
		t.Fatal(err)
	}
	if err := s.Library.Load(ctx); err != nil {
		t.Fatal(err)
	}

	incRec := clientCall(h, http.MethodGet, clientAPI+"/library/sync?since=2&limit=50", tok, "", nil, "")
	if incRec.Code != http.StatusOK {
		t.Fatalf("incremental sync = %d: %s", incRec.Code, incRec.Body.String())
	}
	var inc struct {
		Version         int64         `json:"version"`
		FullSync        bool          `json:"full_sync"`
		HasMore         bool          `json:"has_more"`
		Tracks          []clientTrack `json:"tracks"`
		DeletedTrackIDs []int64       `json:"deleted_track_ids"`
	}
	_ = json.Unmarshal(incRec.Body.Bytes(), &inc)
	if inc.FullSync || inc.HasMore || len(inc.Tracks) != 1 || inc.Tracks[0].ID != 1 || !inc.Tracks[0].Favorite || len(inc.DeletedTrackIDs) != 1 || inc.DeletedTrackIDs[0] != 2 {
		t.Fatalf("unexpected incremental sync: %+v", inc)
	}

	// 3) 变更日志修剪后，过旧的 since 必须指示 full_sync=true
	if err := s.Store.PruneLibraryChanges(ctx, 1); err != nil {
		t.Fatal(err)
	}
	staleRec := clientCall(h, http.MethodGet, clientAPI+"/library/sync?since=1&limit=50", tok, "", nil, "")
	var stale struct {
		FullSync bool `json:"full_sync"`
	}
	_ = json.Unmarshal(staleRec.Body.Bytes(), &stale)
	if !stale.FullSync {
		t.Fatalf("stale since must require full_sync=true: %s", staleRec.Body.String())
	}
}

func TestClientStreamDownloadRangeETagAndLocalCoverWithoutFeiniu(t *testing.T) {
	s, _, _ := setupClientTestServer(t)
	h := s.Handler()
	tok := issueTestClientToken(t, h)

	// 1) Range 断点续传 + ETag
	rangeRec := clientCall(h, http.MethodGet, clientAPI+"/stream/1?quality=original", tok, "", map[string]string{"Range": "bytes=0-9"}, "192.168.1.99:12345")
	if rangeRec.Code != http.StatusPartialContent {
		t.Fatalf("stream range = %d, want 206: %s", rangeRec.Code, rangeRec.Body.String())
	}
	if rangeRec.Body.String() != "0123456789" {
		t.Fatalf("range body = %q, want 0123456789", rangeRec.Body.String())
	}
	etag := rangeRec.Header().Get("ETag")
	if etag == "" || !strings.HasPrefix(rangeRec.Header().Get("Content-Range"), "bytes 0-9/") {
		t.Fatalf("missing ETag or Content-Range: etag=%q cr=%q", etag, rangeRec.Header().Get("Content-Range"))
	}

	// 2) If-None-Match 命中 ETag 返回 304
	notMod := clientCall(h, http.MethodGet, clientAPI+"/stream/1?quality=original", tok, "", map[string]string{"If-None-Match": etag}, "")
	if notMod.Code != http.StatusNotModified {
		t.Fatalf("If-None-Match = %d, want 304", notMod.Code)
	}

	// 3) 非法 quality 返回 400
	if badQ := clientCall(h, http.MethodGet, clientAPI+"/stream/1?quality=999", tok, "", nil, ""); badQ.Code != http.StatusBadRequest {
		t.Fatalf("bad quality = %d, want 400", badQ.Code)
	}

	// 4) download/{ref} 附带 Content-Disposition 且支持 Range
	dlRec := clientCall(h, http.MethodGet, clientAPI+"/download/track:1", tok, "", map[string]string{"Range": "bytes=10-15"}, "")
	if dlRec.Code != http.StatusPartialContent || dlRec.Body.String() != "ABCDEF" {
		t.Fatalf("download range = %d body=%q", dlRec.Code, dlRec.Body.String())
	}
	if cd := dlRec.Header().Get("Content-Disposition"); !strings.HasPrefix(cd, "attachment;") {
		t.Fatalf("missing attachment Content-Disposition: %q", cd)
	}

	// 5) s.Feiniu == nil 时也能正常返回本地封面
	if s.Feiniu != nil {
		t.Fatal("expected s.Feiniu == nil in this test")
	}
	coverID := library.LocalCover + base64.RawURLEncoding.EncodeToString([]byte("虚构专辑/cover.png"))
	covRec := clientCall(h, http.MethodGet, clientAPI+"/cover/"+coverID, tok, "", nil, "")
	if covRec.Code != http.StatusOK || !strings.HasPrefix(covRec.Header().Get("Content-Type"), "image/") || len(covRec.Body.Bytes()) == 0 {
		t.Fatalf("local cover without Feiniu failed: code=%d ct=%q len=%d body=%s", covRec.Code, covRec.Header().Get("Content-Type"), len(covRec.Body.Bytes()), covRec.Body.String())
	}
}

func TestClientLiveSSEAuth(t *testing.T) {
	s, _, _ := setupClientTestServer(t)
	h := s.Handler()
	tok := issueTestClientToken(t, h)

	// 无令牌被拒
	if rec := clientCall(h, http.MethodGet, clientAPI+"/live", "", "", nil, ""); rec.Code != http.StatusUnauthorized {
		t.Fatalf("live without token = %d, want 401", rec.Code)
	}

	// 使用 query token 订阅 SSE，收到初始 hello 事件后主动取消
	for _, tc := range []struct {
		name  string
		path  string
		token string
	}{
		{"bearer", clientAPI + "/live", tok},
		{"query", clientAPI + "/live?token=" + tok, ""},
	} {
		t.Run(tc.name, func(t *testing.T) {
			ctx, cancel := context.WithTimeout(context.Background(), 200*time.Millisecond)
			defer cancel()
			req := httptest.NewRequest(http.MethodGet, tc.path, nil).WithContext(ctx)
			if tc.token != "" {
				req.Header.Set("Authorization", "Bearer "+tc.token)
			}
			rec := httptest.NewRecorder()
			h.ServeHTTP(rec, req)
			if rec.Code != http.StatusOK {
				t.Fatalf("live %s = %d: %s", tc.name, rec.Code, rec.Body.String())
			}
			if !strings.HasPrefix(rec.Header().Get("Content-Type"), "text/event-stream") {
				t.Fatalf("live %s Content-Type = %q", tc.name, rec.Header().Get("Content-Type"))
			}
			if !bytes.Contains(rec.Body.Bytes(), []byte("event: hello")) {
				t.Fatalf("live %s missing hello event: %q", tc.name, rec.Body.String())
			}
		})
	}
}

func TestClientMusicEndpointsAndOutputsHandoff(t *testing.T) {
	s, _, _ := setupClientTestServer(t)
	h := s.Handler()
	tok := issueTestClientToken(t, h)

	// 搜索
	if rec := clientCall(h, http.MethodGet, clientAPI+"/search?q=晨雾", tok, "", nil, ""); rec.Code != http.StatusOK || !strings.Contains(rec.Body.String(), "晨雾序曲") {
		t.Fatalf("search = %d: %s", rec.Code, rec.Body.String())
	}

	// 歌词 & 偏移
	if rec := clientCall(h, http.MethodGet, clientAPI+"/lyrics?track=1", tok, "", nil, ""); rec.Code != http.StatusOK || !strings.Contains(rec.Body.String(), "第一句测试歌词") {
		t.Fatalf("lyrics = %d: %s", rec.Code, rec.Body.String())
	}
	if rec := clientCall(h, http.MethodPut, clientAPI+"/lyrics/offset", tok, `{"track_id":1,"offset_ms":350}`, nil, ""); rec.Code != http.StatusOK {
		t.Fatalf("lyrics offset = %d: %s", rec.Code, rec.Body.String())
	}
	if rec := clientCall(h, http.MethodGet, clientAPI+"/lyrics?track=1", tok, "", nil, ""); !strings.Contains(rec.Body.String(), `"offset_ms": 350`) {
		t.Fatalf("lyrics offset not persisted: %s", rec.Body.String())
	}

	// 收藏增查删
	if rec := clientCall(h, http.MethodPost, clientAPI+"/favorites", tok, `{"track_id":1}`, nil, ""); rec.Code != http.StatusOK {
		t.Fatalf("favorite add = %d: %s", rec.Code, rec.Body.String())
	}
	if rec := clientCall(h, http.MethodGet, clientAPI+"/favorites", tok, "", nil, ""); rec.Code != http.StatusOK || !strings.Contains(rec.Body.String(), "晨雾序曲") {
		t.Fatalf("favorites list = %d: %s", rec.Code, rec.Body.String())
	}
	if rec := clientCall(h, http.MethodDelete, clientAPI+"/favorites?track_id=1", tok, "", nil, ""); rec.Code != http.StatusOK {
		t.Fatalf("favorite delete = %d: %s", rec.Code, rec.Body.String())
	}

	// 歌单、榜单、热评（无外部访问）
	if rec := clientCall(h, http.MethodGet, clientAPI+"/playlists", tok, "", nil, ""); rec.Code != http.StatusOK {
		t.Fatalf("playlists = %d: %s", rec.Code, rec.Body.String())
	}
	if _, err := s.Store.CreateMirror(t.Context(), "netease", "demo", "", "虚构只读歌单", ""); err != nil {
		t.Fatal(err)
	}
	inventory := clientCall(h, http.MethodGet, clientAPI+"/playlists?source=all", tok, "", nil, "")
	if inventory.Code != http.StatusOK || !strings.Contains(inventory.Body.String(), "虚构只读歌单") || !strings.Contains(inventory.Body.String(), `"can_create": true`) {
		t.Fatalf("playlist inventory = %d: %s", inventory.Code, inventory.Body.String())
	}
	if rec := clientCall(h, http.MethodGet, clientAPI+"/charts", tok, "", nil, ""); rec.Code != http.StatusOK {
		t.Fatalf("charts = %d: %s", rec.Code, rec.Body.String())
	}
	if rec := clientCall(h, http.MethodGet, clientAPI+"/comments?title=晨雾序曲&artist=虚拟歌手甲", tok, "", nil, ""); rec.Code != http.StatusOK {
		t.Fatalf("comments = %d: %s", rec.Code, rec.Body.String())
	}

	// 输出设备列表（包含测试音箱 d1）
	outRec := clientCall(h, http.MethodGet, clientAPI+"/outputs", tok, "", nil, "")
	if outRec.Code != http.StatusOK || !strings.Contains(outRec.Body.String(), `"书房"`) {
		t.Fatalf("outputs = %d: %s", outRec.Code, outRec.Body.String())
	}

	// TV 接力：让一台模拟电视先上报心跳上线，再发起 handoff
	s.Remote.Sync("tv-demo-1", tv.Heartbeat{Epoch: "e1", Sequence: 1, Playback: tv.Playback{Phase: "idle"}})
	if rec := clientCall(h, http.MethodGet, clientAPI+"/outputs/tv-demo-1/snapshot", tok, "", nil, ""); rec.Code != http.StatusOK {
		t.Fatalf("client tv snapshot = %d: %s", rec.Code, rec.Body.String())
	}
	if rec := clientCall(h, http.MethodPost, clientAPI+"/outputs/tv-demo-1/commands", tok, `{"action":"pause"}`, nil, ""); rec.Code != http.StatusAccepted {
		t.Fatalf("client tv command = %d: %s", rec.Code, rec.Body.String())
	}
	handoffRec := clientCall(h, http.MethodPost, clientAPI+"/handoff", tok, `{"target_type":"tv","target_id":"tv-demo-1","track_ids":[1],"index":0,"position_ms":12000}`, nil, "")
	if handoffRec.Code != http.StatusAccepted {
		t.Fatalf("tv handoff = %d: %s", handoffRec.Code, handoffRec.Body.String())
	}
	if rec := clientCall(h, http.MethodPost, clientAPI+"/handoff", tok,
		`{"target_type":"tv","target_id":"tv-demo-1","items":[{"id":-1,"online":"demo:1"}],"index":0}`,
		nil, ""); rec.Code != http.StatusBadRequest {
		t.Fatalf("negative handoff id = %d: %s", rec.Code, rec.Body.String())
	}
	for index, state := range []string{"failed", "done"} {
		device := "confirmation-" + state
		s.Remote.Sync(device, tv.Heartbeat{Epoch: "test", Sequence: 1})
		completed := make(chan *httptest.ResponseRecorder, 1)
		go func() {
			completed <- clientCall(h, http.MethodPost, clientAPI+"/handoff", tok, `{"target_type":"tv","target_id":"`+device+`","track_ids":[1],"wait_for_confirmation":true}`, nil, "")
		}()
		deadline := time.Now().Add(3 * time.Second)
		for sequence := int64(2); ; sequence++ {
			update := s.Remote.Sync(device, tv.Heartbeat{Epoch: "test", Sequence: sequence})
			if update.Command != nil {
				select {
				case <-completed:
					t.Fatal("接力在设备确认之前就返回")
				default:
				}
				s.Remote.Sync(device, tv.Heartbeat{Epoch: "test", Sequence: sequence + 1, Result: &tv.Result{ID: update.Command.ID, State: state}})
				break
			}
			if time.Now().After(deadline) {
				t.Fatal("未收到接力命令")
			}
			time.Sleep(5 * time.Millisecond)
		}
		record := <-completed
		var result struct{ Confirmed bool }
		if json.Unmarshal(record.Body.Bytes(), &result) != nil || record.Code != []int{409, 200}[index] || result.Confirmed != (state == "done") {
			t.Fatalf("接力结果 %s = %d %s", state, record.Code, record.Body.String())
		}
	}

	// 已授权设备令牌可直接访问 /api/* 管理接口，登出吊销后立刻失效
	if rec := clientCall(h, http.MethodGet, "/api/status", tok, "", nil, ""); rec.Code != http.StatusOK {
		t.Fatalf("device token /api/status = %d: %s", rec.Code, rec.Body.String())
	}
	if rec := clientCall(h, http.MethodGet, "/api/devices", tok, "", nil, ""); rec.Code != http.StatusOK {
		t.Fatalf("device token /api/devices = %d: %s", rec.Code, rec.Body.String())
	}
	if rec := clientCall(h, http.MethodGet, "/api/session", tok, "", nil, ""); rec.Code != http.StatusOK || !strings.Contains(rec.Body.String(), `"authenticated": true`) {
		t.Fatalf("device token /api/session = %d: %s", rec.Code, rec.Body.String())
	}
	// 已授权设备令牌可直接读写 /api/me 设备名
	if rec := clientCall(h, http.MethodPut, "/api/me", tok, `{"name":"随身安卓机"}`, nil, ""); rec.Code != http.StatusOK || !strings.Contains(rec.Body.String(), `"随身安卓机"`) {
		t.Fatalf("device token PUT /api/me = %d: %s", rec.Code, rec.Body.String())
	}
	if rec := clientCall(h, http.MethodGet, "/api/me", tok, "", nil, ""); rec.Code != http.StatusOK || !strings.Contains(rec.Body.String(), `"随身安卓机"`) {
		t.Fatalf("device token GET /api/me = %d: %s", rec.Code, rec.Body.String())
	}
	if rec := clientCall(h, http.MethodPost, clientAPI+"/logout", tok, "", nil, ""); rec.Code != http.StatusOK {
		t.Fatalf("device logout = %d: %s", rec.Code, rec.Body.String())
	}
	if rec := clientCall(h, http.MethodGet, "/api/status", tok, "", nil, ""); rec.Code != http.StatusUnauthorized {
		t.Fatalf("revoked device token /api/status = %d, want 401", rec.Code)
	}
}

func TestClientLibrarySyncCatalogTagChorusAndFallbackAlbum(t *testing.T) {
	s, _, root := setupClientTestServer(t)
	h := s.Handler()
	tok := issueTestClientToken(t, h)
	ctx := context.Background()

	// 写入额外虚构曲目：含合唱曲目（/ 和 feat.）以及没有 album_id 但有 album 名的两首曲目
	albumDir := filepath.Join(root, "虚构专辑")
	for _, fn := range []string{"duet.wav", "no_alb_1.wav", "no_alb_2.wav"} {
		if err := os.WriteFile(filepath.Join(albumDir, fn), []byte("demo-audio"), 0o600); err != nil {
			t.Fatal(err)
		}
	}
	if err := s.Store.SaveTracks(ctx, 1, []store.TrackRow{
		{
			Path:       "虚构专辑/duet.wav",
			Size:       10,
			MTimeMS:    1700000002000,
			Title:      "双声合鸣",
			Artist:     "虚拟歌手甲 / 虚拟歌手乙",
			Album:      "合唱精选",
			AlbumID:    "alb-duet",
			DurationMS: 195000,
			Format:     "wav",
		},
		{
			Path:       "虚构专辑/no_alb_1.wav",
			Size:       10,
			MTimeMS:    1700000003000,
			Title:      "散落页一",
			Artist:     "虚拟歌手甲",
			Album:      "无标识合集",
			AlbumID:    "",
			DurationMS: 160000,
			Format:     "wav",
		},
		{
			Path:       "虚构专辑/no_alb_2.wav",
			Size:       10,
			MTimeMS:    1700000004000,
			Title:      "散落页二",
			Artist:     "虚拟歌手甲",
			Album:      "无标识合集",
			AlbumID:    "",
			DurationMS: 170000,
			Format:     "wav",
		},
	}, nil); err != nil {
		t.Fatal(err)
	}
	if err := s.Library.Load(ctx); err != nil {
		t.Fatal(err)
	}

	type syncResp struct {
		Version    int64                 `json:"version"`
		FullSync   bool                  `json:"full_sync"`
		HasMore    bool                  `json:"has_more"`
		Tracks     []clientTrack         `json:"tracks"`
		Albums     []clientAlbumSummary  `json:"albums"`
		Artists    []clientArtistSummary `json:"artists"`
		CatalogTag string                `json:"catalog_tag"`
	}

	// 1) 全量同步第一页：返回完整 catalog 和非空 catalog_tag
	rec := clientCall(h, http.MethodGet, clientAPI+"/library/sync?since=0&limit=100", tok, "", nil, "192.168.1.99:12345")
	if rec.Code != http.StatusOK {
		t.Fatalf("full sync = %d: %s", rec.Code, rec.Body.String())
	}
	var full syncResp
	if err := json.Unmarshal(rec.Body.Bytes(), &full); err != nil {
		t.Fatal(err)
	}
	if !full.FullSync || full.CatalogTag == "" {
		t.Fatalf("expected full_sync and non-empty catalog_tag, got: %+v", full)
	}

	// 校验合唱拆分：歌手列表里应是独立歌手而非「虚拟歌手甲 / 虚拟歌手乙」，且曲目数均包含合唱
	artistMap := map[string]clientArtistSummary{}
	for _, a := range full.Artists {
		artistMap[a.Name] = a
	}
	if _, hasCombined := artistMap["虚拟歌手甲 / 虚拟歌手乙"]; hasCombined {
		t.Fatalf("chorus artist should be split, got: %+v", full.Artists)
	}
	if artistMap["虚拟歌手甲"].Tracks != 4 {
		t.Fatalf("虚拟歌手甲 tracks = %d, want 4 (1 solo + 1 duet + 2 fallback album)", artistMap["虚拟歌手甲"].Tracks)
	}
	if artistMap["虚拟歌手乙"].Tracks != 2 {
		t.Fatalf("虚拟歌手乙 tracks = %d, want 2 (1 solo + 1 duet)", artistMap["虚拟歌手乙"].Tracks)
	}
	if artistMap["虚拟歌手甲"].Albums != 3 {
		t.Fatalf("虚拟歌手甲 albums = %d, want 3 (alb-1 + alb-duet + 无标识合集)", artistMap["虚拟歌手甲"].Albums)
	}
	if artistMap["虚拟歌手乙"].Albums != 2 {
		t.Fatalf("虚拟歌手乙 albums = %d, want 2 (alb-2 + alb-duet)", artistMap["虚拟歌手乙"].Albums)
	}

	// 校验没有 album_id 的歌：服务端生成一致的 name-* album_id 并归到同一张专辑
	var noAlbIDs []string
	for _, tr := range full.Tracks {
		if tr.Album == "无标识合集" {
			if !strings.HasPrefix(tr.AlbumID, "name-") {
				t.Fatalf("fallback album_id = %q, want name-* prefix", tr.AlbumID)
			}
			noAlbIDs = append(noAlbIDs, tr.AlbumID)
		}
	}
	if len(noAlbIDs) != 2 || noAlbIDs[0] != noAlbIDs[1] {
		t.Fatalf("fallback album tracks should share same generated album_id, got: %v", noAlbIDs)
	}
	var fallbackAlb *clientAlbumSummary
	for i := range full.Albums {
		if full.Albums[i].ID == noAlbIDs[0] {
			fallbackAlb = &full.Albums[i]
			break
		}
	}
	if fallbackAlb == nil || fallbackAlb.Name != "无标识合集" || fallbackAlb.Tracks != 2 {
		t.Fatalf("fallback album summary mismatch: %+v", fallbackAlb)
	}

	// 2) 增量同步携带相同的 catalog_tag：catalog 未变时不重发 albums 和 artists
	sameTagRec := clientCall(h, http.MethodGet, clientAPI+"/library/sync?since="+strconv.FormatInt(full.Version, 10)+"&limit=100&catalog="+full.CatalogTag, tok, "", nil, "")
	if sameTagRec.Code != http.StatusOK {
		t.Fatalf("incremental sync same tag = %d: %s", sameTagRec.Code, sameTagRec.Body.String())
	}
	var sameTag syncResp
	if err := json.Unmarshal(sameTagRec.Body.Bytes(), &sameTag); err != nil {
		t.Fatal(err)
	}
	if sameTag.FullSync || sameTag.CatalogTag != full.CatalogTag {
		t.Fatalf("expected same catalog_tag %q, got: %+v", full.CatalogTag, sameTag)
	}
	if len(sameTag.Albums) != 0 || len(sameTag.Artists) != 0 {
		t.Fatalf("unchanged catalog_tag must omit albums/artists, got albums=%d artists=%d", len(sameTag.Albums), len(sameTag.Artists))
	}

	// 3) 增量同步不带 catalog（或 tag 过期）：应重发完整 albums 和 artists
	staleTagRec := clientCall(h, http.MethodGet, clientAPI+"/library/sync?since="+strconv.FormatInt(full.Version, 10)+"&limit=100&catalog=outdated", tok, "", nil, "")
	var staleTag syncResp
	if err := json.Unmarshal(staleTagRec.Body.Bytes(), &staleTag); err != nil {
		t.Fatal(err)
	}
	if staleTag.CatalogTag != full.CatalogTag || len(staleTag.Albums) != len(full.Albums) || len(staleTag.Artists) != len(full.Artists) {
		t.Fatalf("outdated catalog_tag should resend full catalog, got albums=%d artists=%d tag=%q", len(staleTag.Albums), len(staleTag.Artists), staleTag.CatalogTag)
	}

	// 4) 曲库发生影响 catalog 的变更（新增一首新专辑的歌）：携带旧 catalog_tag 时返回新 tag 与新清单
	if err := os.WriteFile(filepath.Join(albumDir, "song_new.wav"), []byte("new-audio"), 0o600); err != nil {
		t.Fatal(err)
	}
	if err := s.Store.SaveTracks(ctx, 1, []store.TrackRow{
		{
			Path:       "虚构专辑/song_new.wav",
			Size:       9,
			MTimeMS:    1700000005000,
			Title:      "新章启航",
			Artist:     "虚拟歌手乙",
			Album:      "新航程",
			AlbumID:    "alb-new",
			DurationMS: 200000,
			Format:     "wav",
		},
	}, nil); err != nil {
		t.Fatal(err)
	}
	if err := s.Library.Load(ctx); err != nil {
		t.Fatal(err)
	}
	changedRec := clientCall(h, http.MethodGet, clientAPI+"/library/sync?since="+strconv.FormatInt(full.Version, 10)+"&limit=100&catalog="+full.CatalogTag, tok, "", nil, "")
	var changed syncResp
	if err := json.Unmarshal(changedRec.Body.Bytes(), &changed); err != nil {
		t.Fatal(err)
	}
	if changed.CatalogTag == "" || changed.CatalogTag == full.CatalogTag {
		t.Fatalf("expected new catalog_tag after catalog change, old=%q new=%q", full.CatalogTag, changed.CatalogTag)
	}
	if len(changed.Albums) != len(full.Albums)+1 || len(changed.Artists) != len(full.Artists) {
		t.Fatalf("changed catalog should resend updated albums/artists, got albums=%d artists=%d", len(changed.Albums), len(changed.Artists))
	}
}
