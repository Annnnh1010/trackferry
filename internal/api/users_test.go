package api

import (
	"bytes"
	"crypto/sha256"
	"encoding/json"
	"io"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"regexp"
	"strconv"
	"strings"
	"testing"
	"time"

	"trackferry/internal/alarm"
	"trackferry/internal/auth"
	"trackferry/internal/library"
	"trackferry/internal/lists"
	"trackferry/internal/routing"
	"trackferry/internal/store"
	"trackferry/internal/tv"
)

func setupAdminUser(t *testing.T, s *Server, password string) {
	t.Helper()
	hash, salt, err := auth.Hash(password)
	if err != nil {
		t.Fatal(err)
	}
	if err := s.Store.SetAdminCredential(t.Context(), store.AdminCredential{
		Hash: hash, Salt: salt, Iterations: auth.Iterations,
	}, false); err != nil {
		t.Fatal(err)
	}
}

func doJSONReq(t *testing.T, h http.Handler, method, path string, body any, ck *http.Cookie, bearer string) (*httptest.ResponseRecorder, map[string]any) {
	t.Helper()
	var buf bytes.Buffer
	if body != nil {
		if err := json.NewEncoder(&buf).Encode(body); err != nil {
			t.Fatal(err)
		}
	}
	req := httptest.NewRequest(method, path, &buf)
	req.RemoteAddr = "127.0.0.1:12345"
	if body != nil {
		req.Header.Set("Content-Type", "application/json")
	}
	req.Header.Set("X-Requested-With", "trackferry")
	if ck != nil {
		req.AddCookie(ck)
	}
	if bearer != "" {
		req.Header.Set("Authorization", "Bearer "+bearer)
	}
	w := httptest.NewRecorder()
	h.ServeHTTP(w, req)
	var out map[string]any
	_ = json.Unmarshal(w.Body.Bytes(), &out)
	return w, out
}

func loginCookie(t *testing.T, h http.Handler, username, password, ua string) *http.Cookie {
	t.Helper()
	payload := map[string]any{"password": password}
	if username != "" {
		payload["username"] = username
	}
	var buf bytes.Buffer
	_ = json.NewEncoder(&buf).Encode(payload)
	req := httptest.NewRequest(http.MethodPost, "/api/login", &buf)
	req.RemoteAddr = "127.0.0.1:22222"
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("X-Requested-With", "trackferry")
	if ua != "" {
		req.Header.Set("User-Agent", ua)
	}
	w := httptest.NewRecorder()
	h.ServeHTTP(w, req)
	if w.Code != http.StatusOK {
		t.Fatalf("login %q failed: %d %s", username, w.Code, w.Body.String())
	}
	cks := w.Result().Cookies()
	if len(cks) == 0 {
		t.Fatalf("login %q returned no cookie", username)
	}
	return cks[0]
}

var pathPlaceholderRe = regexp.MustCompile(`\{[^}]+\}`)

func fillRoutePattern(pattern string) (method, path string) {
	parts := strings.SplitN(strings.TrimSpace(pattern), " ", 2)
	if len(parts) != 2 {
		return http.MethodGet, pattern
	}
	method, path = parts[0], parts[1]
	path = pathPlaceholderRe.ReplaceAllStringFunc(path, func(m string) string {
		switch m {
		case "{id}":
			return "1"
		case "{kind}":
			return "web"
		case "{devId}":
			return "dev1"
		default:
			return "x"
		}
	})
	return method, path
}

func TestRouteRoleTableAndEnforcement(t *testing.T) {
	s, adminTok := newServer(t)
	setupAdminUser(t, s, "AdminPass123!")
	h := s.Handler()

	routes := s.RegisteredRoutes()
	if len(routes) < 50 {
		t.Fatalf("expected full API route table, got only %d entries", len(routes))
	}

	// 创建一个成员账号并获取其网页 Cookie 与原生端设备令牌
	w, body := doJSONReq(t, h, http.MethodPost, "/api/users", map[string]any{
		"username":     "mama",
		"display_name": "妈妈",
		"password":     "MamaPass123!",
	}, nil, adminTok)
	if w.Code != http.StatusCreated {
		t.Fatalf("create member failed: %d %s", w.Code, w.Body.String())
	}
	_ = body
	memberCookie := loginCookie(t, h, "mama", "MamaPass123!", "Mozilla/5.0 (iPhone)")

	w, authResp := doJSONReq(t, h, http.MethodPost, "/api/client/v1/auth", map[string]any{
		"username":    "mama",
		"password":    "MamaPass123!",
		"device_name": "妈妈手机",
		"platform":    "phone",
	}, nil, "")
	if w.Code != http.StatusOK {
		t.Fatalf("client auth failed: %d %s", w.Code, w.Body.String())
	}
	memberToken, _ := authResp["token"].(string)
	if memberToken == "" {
		t.Fatal("empty member client token")
	}

	adminCount := 0
	for pattern, role := range routes {
		if role == "" {
			t.Fatalf("route %q has empty role", pattern)
		}
		if role != RouteAdmin {
			continue
		}
		adminCount++
		method, path := fillRoutePattern(pattern)

		// 1) 成员网页 Cookie 访问所有 admin 路由必须返回 403 forbidden
		rw, rbody := doJSONReq(t, h, method, path, map[string]any{}, memberCookie, "")
		if rw.Code != http.StatusForbidden {
			t.Fatalf("member cookie on admin route %s (%s %s): got %d (%s), want 403", pattern, method, path, rw.Code, rw.Body.String())
		}
		if rbody["error"] != "forbidden" {
			t.Fatalf("member cookie on admin route %s: error=%v", pattern, rbody)
		}

		// 2) 成员原生设备令牌访问所有 admin 路由必须返回 403 forbidden
		tw, tbody := doJSONReq(t, h, method, path, map[string]any{}, nil, memberToken)
		if tw.Code != http.StatusForbidden {
			t.Fatalf("member token on admin route %s (%s %s): got %d (%s), want 403", pattern, method, path, tw.Code, tw.Body.String())
		}
		if tbody["error"] != "forbidden" {
			t.Fatalf("member token on admin route %s: error=%v", pattern, tbody)
		}
	}
	if adminCount < 30 {
		t.Fatalf("expected at least 30 admin routes, got %d", adminCount)
	}

	// 3) 家庭设备（电视令牌）无法访问任意 /api/ 管理路由或普通用户路由
	tvRawTok := "tv-test-token-123456"
	tvSum := sha256.Sum256([]byte(tvRawTok))
	if _, err := s.Store.AddTV(t.Context(), "tv1", "客厅电视", "MiTV", tvSum[:]); err != nil {
		t.Fatal(err)
	}
	for _, check := range []string{"GET /api/users", "GET /api/devices", "PUT /api/me/password"} {
		m, p := fillRoutePattern(check)
		rw, _ := doJSONReq(t, h, m, p, nil, nil, tvRawTok)
		if rw.Code != http.StatusUnauthorized && rw.Code != http.StatusForbidden {
			t.Fatalf("tv token on %s: got %d, want 401/403", check, rw.Code)
		}
	}
}

func TestUserLifecycleAndImmediateRevocation(t *testing.T) {
	s, adminTok := newServer(t)
	setupAdminUser(t, s, "AdminPass123!")
	h := s.Handler()

	// 1) 单用户时未登录 session 返回 multi_user=false，不泄露用户名
	w, sess := doJSONReq(t, h, http.MethodGet, "/api/session", nil, nil, "")
	if w.Code != http.StatusOK || sess["multi_user"] != false {
		t.Fatalf("single user session: %d %v", w.Code, sess)
	}
	if strings.Contains(w.Body.String(), "admin") {
		t.Fatalf("unauthenticated session leaked username: %s", w.Body.String())
	}

	// 2) 单用户时管理员可以不传 username 直接登录
	adminCk := loginCookie(t, h, "", "AdminPass123!", "Mozilla/5.0 (Macintosh)")
	w, sess = doJSONReq(t, h, http.MethodGet, "/api/session", nil, adminCk, "")
	if w.Code != http.StatusOK || sess["authenticated"] != true {
		t.Fatalf("admin session: %d %v", w.Code, sess)
	}
	if canObj, _ := sess["can"].(map[string]any); canObj["settings"] != true || canObj["alarm_devices"] != "*" {
		t.Fatalf("admin capabilities mismatch: %v", sess)
	}

	// 3) 管理员添加成员「妈妈」
	w, created := doJSONReq(t, h, http.MethodPost, "/api/users", map[string]any{
		"username":     "mama",
		"display_name": "妈妈",
		"password":     "MamaPass123!",
	}, adminCk, "")
	if w.Code != http.StatusCreated {
		t.Fatalf("create user: %d %s", w.Code, w.Body.String())
	}
	mamaID := int64(created["id"].(float64))

	// 重复用户名返回 409
	w, _ = doJSONReq(t, h, http.MethodPost, "/api/users", map[string]any{
		"username": "mama",
		"password": "AnotherPassword!",
	}, adminCk, "")
	if w.Code != http.StatusConflict {
		t.Fatalf("duplicate username got %d, want 409", w.Code)
	}

	// 4) 多用户时未登录 session 返回 multi_user=true，依然不泄露任何用户名
	w, sess = doJSONReq(t, h, http.MethodGet, "/api/session", nil, nil, "")
	if w.Code != http.StatusOK || sess["multi_user"] != true {
		t.Fatalf("multi user session: %d %v", w.Code, sess)
	}
	if strings.Contains(w.Body.String(), "mama") {
		t.Fatalf("unauthenticated session leaked member username: %s", w.Body.String())
	}

	// 5) 妈妈在两台浏览器 + 一台安卓机登录
	mamaCk1 := loginCookie(t, h, "mama", "MamaPass123!", "Mozilla/5.0 (iPhone)")
	mamaCk2 := loginCookie(t, h, "mama", "MamaPass123!", "Mozilla/5.0 (iPad)")
	w, authResp := doJSONReq(t, h, http.MethodPost, "/api/client/v1/auth", map[string]any{
		"username":    "mama",
		"password":    "MamaPass123!",
		"device_name": "妈妈安卓",
		"platform":    "phone",
	}, nil, "")
	if w.Code != http.StatusOK {
		t.Fatalf("mama client auth: %d %s", w.Code, w.Body.String())
	}
	mamaTok := authResp["token"].(string)

	// 检查妈妈的 session 能力
	w, sess = doJSONReq(t, h, http.MethodGet, "/api/session", nil, mamaCk1, "")
	if w.Code != http.StatusOK {
		t.Fatalf("mama session: %d", w.Code)
	}
	if userObj, _ := sess["user"].(map[string]any); userObj["role"] != "member" || userObj["name"] != "妈妈" {
		t.Fatalf("mama session user: %v", sess)
	}
	if canObj, _ := sess["can"].(map[string]any); canObj["settings"] != false {
		t.Fatalf("mama session can: %v", sess)
	}

	// 6) 妈妈查看自己的设备应有 3 台
	w, devList := doJSONReq(t, h, http.MethodGet, "/api/me/devices", nil, mamaCk1, "")
	if w.Code != http.StatusOK {
		t.Fatalf("me devices: %d %s", w.Code, w.Body.String())
	}
	devs, _ := devList["devices"].([]any)
	if len(devs) != 3 {
		t.Fatalf("expected 3 devices for mama, got %d (%v)", len(devs), devs)
	}

	// 7) 妈妈在浏览器 1 改自己密码：保留浏览器 1，踢掉浏览器 2 和安卓端
	w, _ = doJSONReq(t, h, http.MethodPut, "/api/me/password", map[string]any{
		"current": "MamaPass123!",
		"new":     "MamaNewPass456!",
	}, mamaCk1, "")
	if w.Code != http.StatusOK {
		t.Fatalf("mama change password: %d %s", w.Code, w.Body.String())
	}
	if w, _ := doJSONReq(t, h, http.MethodGet, "/api/me", nil, mamaCk1, ""); w.Code != http.StatusOK {
		t.Fatalf("current browser should survive password change, got %d", w.Code)
	}
	if w, _ := doJSONReq(t, h, http.MethodGet, "/api/me", nil, mamaCk2, ""); w.Code != http.StatusUnauthorized {
		t.Fatalf("other browser should be kicked, got %d", w.Code)
	}
	if w, _ := doJSONReq(t, h, http.MethodGet, "/api/client/v1/me", nil, nil, mamaTok); w.Code != http.StatusUnauthorized {
		t.Fatalf("client device should be revoked on password change, got %d", w.Code)
	}

	// 8) 管理员停用妈妈：现有浏览器 1 立刻 401，无法再登录
	w, _ = doJSONReq(t, h, http.MethodPatch, "/api/users/"+strconv.FormatInt(mamaID, 10), map[string]any{
		"disabled": true,
	}, nil, adminTok)
	if w.Code != http.StatusOK {
		t.Fatalf("disable mama: %d %s", w.Code, w.Body.String())
	}
	if w, _ := doJSONReq(t, h, http.MethodGet, "/api/me", nil, mamaCk1, ""); w.Code != http.StatusUnauthorized {
		t.Fatalf("disabled user session should be 401, got %d", w.Code)
	}
	if w, _ := doJSONReq(t, h, http.MethodPost, "/api/login", map[string]any{
		"username": "mama",
		"password": "MamaNewPass456!",
	}, nil, ""); w.Code != http.StatusUnauthorized {
		t.Fatalf("disabled user login should be 401, got %d", w.Code)
	}

	// 9) 管理员重新启用并重置密码，重新登录后的旧设备会被踢
	w, _ = doJSONReq(t, h, http.MethodPatch, "/api/users/"+strconv.FormatInt(mamaID, 10), map[string]any{
		"disabled": false,
	}, nil, adminTok)
	if w.Code != http.StatusOK {
		t.Fatalf("re-enable mama: %d", w.Code)
	}
	mamaCk3 := loginCookie(t, h, "mama", "MamaNewPass456!", "Mozilla/5.0 (iPhone)")
	w, _ = doJSONReq(t, h, http.MethodPut, "/api/users/"+strconv.FormatInt(mamaID, 10)+"/password", map[string]any{
		"password": "ResetPass789!",
	}, nil, adminTok)
	if w.Code != http.StatusOK {
		t.Fatalf("reset password: %d %s", w.Code, w.Body.String())
	}
	if w, _ := doJSONReq(t, h, http.MethodGet, "/api/me", nil, mamaCk3, ""); w.Code != http.StatusUnauthorized {
		t.Fatalf("session after admin reset password should be 401, got %d", w.Code)
	}

	// 10) 管理员不能停用或删除自己
	if w, _ := doJSONReq(t, h, http.MethodPatch, "/api/users/1", map[string]any{"disabled": true}, nil, adminTok); w.Code != http.StatusBadRequest {
		t.Fatalf("disable admin got %d, want 400", w.Code)
	}
	if w, _ := doJSONReq(t, h, http.MethodDelete, "/api/users/1", nil, nil, adminTok); w.Code != http.StatusBadRequest {
		t.Fatalf("delete admin got %d, want 400", w.Code)
	}

	// 11) 删除妈妈成功
	if w, _ := doJSONReq(t, h, http.MethodDelete, "/api/users/"+strconv.FormatInt(mamaID, 10), nil, nil, adminTok); w.Code != http.StatusNoContent {
		t.Fatalf("delete mama got %d, want 204", w.Code)
	}
}

func TestLoginRateLimitPerUsername(t *testing.T) {
	s, adminTok := newServer(t)
	setupAdminUser(t, s, "AdminPass123!")
	h := s.Handler()

	for _, name := range []string{"alice", "bob"} {
		w, _ := doJSONReq(t, h, http.MethodPost, "/api/users", map[string]any{
			"username": name, "display_name": name, "password": "Password123!",
		}, nil, adminTok)
		if w.Code != http.StatusCreated {
			t.Fatalf("create %s: %d", name, w.Code)
		}
	}

	// alice 连续输错触发限流
	got429 := false
	for range 12 {
		w, _ := doJSONReq(t, h, http.MethodPost, "/api/login", map[string]any{
			"username": "alice", "password": "wrong-password",
		}, nil, "")
		if w.Code == http.StatusTooManyRequests {
			got429 = true
			break
		}
	}
	if !got429 {
		t.Fatal("expected alice to hit 429 rate limit")
	}

	// 同一 IP 下 bob 使用正确密码仍应登录成功
	w, _ := doJSONReq(t, h, http.MethodPost, "/api/login", map[string]any{
		"username": "bob", "password": "Password123!",
	}, nil, "")
	if w.Code != http.StatusOK {
		t.Fatalf("bob login should not be blocked by alice rate limit, got %d %s", w.Code, w.Body.String())
	}
}

func TestClientV1MultiUserAuthAndPairing(t *testing.T) {
	s, adminTok := newServer(t)
	setupAdminUser(t, s, "AdminPass123!")
	h := s.Handler()

	// 创建成员并检查 /ping 能力位
	w, created := doJSONReq(t, h, http.MethodPost, "/api/users", map[string]any{
		"username": "kid", "display_name": "孩子", "password": "KidPass123!",
	}, nil, adminTok)
	if w.Code != http.StatusCreated {
		t.Fatalf("create kid: %d", w.Code)
	}
	kidID := int64(created["id"].(float64))

	w, ping := doJSONReq(t, h, http.MethodGet, "/api/client/v1/ping", nil, nil, "")
	if w.Code != http.StatusOK || ping["multi_user"] != true {
		t.Fatalf("ping: %d %v", w.Code, ping)
	}
	if caps, _ := ping["capabilities"].(map[string]any); caps["users"] != true {
		t.Fatalf("ping capabilities missing users=true: %v", ping)
	}

	// 成员密码换令牌 + /me
	w, authResp := doJSONReq(t, h, http.MethodPost, "/api/client/v1/auth", map[string]any{
		"username": "kid", "password": "KidPass123!", "device_name": "孩子手机", "platform": "phone",
	}, nil, "")
	if w.Code != http.StatusOK {
		t.Fatalf("kid auth: %d %s", w.Code, w.Body.String())
	}
	kidTok := authResp["token"].(string)

	w, me := doJSONReq(t, h, http.MethodGet, "/api/client/v1/me", nil, nil, kidTok)
	if w.Code != http.StatusOK {
		t.Fatalf("client me: %d %s", w.Code, w.Body.String())
	}
	if u, _ := me["user"].(map[string]any); u["role"] != "member" || u["name"] != "孩子" {
		t.Fatalf("client me user mismatch: %v", me)
	}
	s.Remote = tv.NewRemote()
	s.Remote.Sync("tv-member-1", tv.Heartbeat{Epoch: "member-test", Sequence: 1, Playback: tv.Playback{Phase: "idle"}})
	if w, _ := doJSONReq(t, h, http.MethodGet, "/api/client/v1/outputs/tv-member-1/snapshot", nil, nil, kidTok); w.Code != http.StatusOK {
		t.Fatalf("member client TV snapshot: %d %s", w.Code, w.Body.String())
	}
	if w, _ := doJSONReq(t, h, http.MethodPost, "/api/client/v1/outputs/tv-member-1/commands",
		map[string]any{"action": "pause"}, nil, kidTok); w.Code != http.StatusAccepted {
		t.Fatalf("member client TV command: %d %s", w.Code, w.Body.String())
	}

	// 管理员也有一台设备
	w, adminAuth := doJSONReq(t, h, http.MethodPost, "/api/client/v1/auth", map[string]any{
		"username": "admin", "password": "AdminPass123!", "device_name": "爸电脑", "platform": "desktop",
	}, nil, "")
	if w.Code != http.StatusOK {
		t.Fatalf("admin auth: %d %s", w.Code, w.Body.String())
	}
	adminDevObj, _ := adminAuth["device"].(map[string]any)
	adminDevID, _ := adminDevObj["id"].(string)
	if adminDevID == "" {
		t.Fatalf("missing admin device id: %v", adminAuth)
	}

	// 成员列表设备只看到自己的 1 台，不能改名或删除管理员设备
	kidCk := loginCookie(t, h, "kid", "KidPass123!", "Mozilla/5.0 (iPhone)")
	w, devResp := doJSONReq(t, h, http.MethodGet, "/api/client/v1/devices", nil, kidCk, "")
	if w.Code != http.StatusOK {
		t.Fatalf("kid list devices: %d", w.Code)
	}
	if list, _ := devResp["devices"].([]any); len(list) != 1 {
		t.Fatalf("kid should only see own 1 device, got %d", len(list))
	}
	if w, _ := doJSONReq(t, h, http.MethodPatch, "/api/client/v1/devices/"+adminDevID, map[string]any{"name": "偷改"}, kidCk, ""); w.Code != http.StatusForbidden {
		t.Fatalf("kid rename admin device got %d, want 403", w.Code)
	}
	if w, _ := doJSONReq(t, h, http.MethodDelete, "/api/client/v1/devices/"+adminDevID, nil, kidCk, ""); w.Code != http.StatusForbidden {
		t.Fatalf("kid delete admin device got %d, want 403", w.Code)
	}

	// 成员批准配对只能归自己：指定 admin (user_id=1) 被 403 拦截，不指定则自动归 kid
	w, pairReq := doJSONReq(t, h, http.MethodPost, "/api/client/v1/pair", map[string]any{
		"device_name": "新平板", "platform": "phone",
	}, nil, "")
	if w.Code != http.StatusCreated {
		t.Fatalf("pair create: %d", w.Code)
	}
	pid := pairReq["id"].(string)
	if w, _ := doJSONReq(t, h, http.MethodPost, "/api/client/v1/pair/"+pid+"/approve", map[string]any{
		"user_id": 1,
	}, kidCk, ""); w.Code != http.StatusForbidden {
		t.Fatalf("kid approving pair for admin got %d, want 403", w.Code)
	}
	if w, _ := doJSONReq(t, h, http.MethodPost, "/api/client/v1/pair/"+pid+"/approve", map[string]any{}, kidCk, ""); w.Code != http.StatusOK {
		t.Fatalf("kid approving pair for self got %d %s", w.Code, w.Body.String())
	}

	// 管理员批准配对可以指定归属 kid
	w, pairReq2 := doJSONReq(t, h, http.MethodPost, "/api/client/v1/pair", map[string]any{
		"device_name": "管理员代批平板", "platform": "desktop",
	}, nil, "")
	if w.Code != http.StatusCreated {
		t.Fatalf("pair2 create: %d", w.Code)
	}
	pid2 := pairReq2["id"].(string)
	if w, _ := doJSONReq(t, h, http.MethodPost, "/api/client/v1/pair/"+pid2+"/approve", map[string]any{
		"user_id": kidID,
	}, nil, adminTok); w.Code != http.StatusOK {
		t.Fatalf("admin approving pair for kid got %d %s", w.Code, w.Body.String())
	}
}

func attachListsService(t *testing.T, s *Server) int64 {
	t.Helper()
	ctx := t.Context()
	if err := os.WriteFile(filepath.Join(s.Config.MusicDir, "song.flac"), []byte("x"), 0o600); err != nil {
		t.Fatal(err)
	}
	if err := s.Store.SaveTracks(ctx, 1, []store.TrackRow{
		{Path: "song.flac", GUID: "g1", Title: "晴天", Artist: "周杰伦"},
	}, nil); err != nil {
		t.Fatal(err)
	}
	log := slog.New(slog.NewTextHandler(io.Discard, nil))
	lib := library.New(s.Config.MusicDir, s.Store, log)
	if err := lib.Load(ctx); err != nil {
		t.Fatal(err)
	}
	ls := &lists.Service{St: s.Store, Lib: lib, Log: log}
	if err := ls.Start(ctx); err != nil {
		t.Fatal(err)
	}
	s.Library = lib
	s.Lists = ls
	s.Router = &routing.Router{}
	return lib.Find("晴天", 1)[0].ID
}

func TestListManagersPermissions(t *testing.T) {
	s, adminTok := newServer(t)
	setupAdminUser(t, s, "AdminPass123!")
	trackID := attachListsService(t, s)
	h := s.Handler()

	// 创建两个成员：mama 和 dad
	w, mBody := doJSONReq(t, h, http.MethodPost, "/api/users", map[string]any{
		"username": "mama", "display_name": "妈妈", "password": "MamaPass123!",
	}, nil, adminTok)
	if w.Code != http.StatusCreated {
		t.Fatalf("create mama: %d", w.Code)
	}
	mamaID := int64(mBody["id"].(float64))

	w, dBody := doJSONReq(t, h, http.MethodPost, "/api/users", map[string]any{
		"username": "dad", "display_name": "爸爸", "password": "DadPass123!",
	}, nil, adminTok)
	if w.Code != http.StatusCreated {
		t.Fatalf("create dad: %d", w.Code)
	}
	dadID := int64(dBody["id"].(float64))

	mamaCk := loginCookie(t, h, "mama", "MamaPass123!", "Mozilla/5.0 (iPhone)")
	dadCk := loginCookie(t, h, "dad", "DadPass123!", "Mozilla/5.0 (iPad)")

	// 1. 妈妈新建歌单 → 自动成为管理者
	w, created := doJSONReq(t, h, http.MethodPost, "/api/lists", map[string]any{"name": "跑步歌单"}, mamaCk, "")
	if w.Code != http.StatusOK {
		t.Fatalf("mama create list: %d %s", w.Code, w.Body.String())
	}
	listID, _ := created["guid"].(string)
	if listID == "" || created["can_manage"] != true {
		t.Fatalf("unexpected created list: %v", created)
	}

	// 2. 爸爸查看详情看到 can_manage=false，但往里面加歌允许
	w, detail := doJSONReq(t, h, http.MethodGet, "/api/lists/"+listID, nil, dadCk, "")
	if w.Code != http.StatusOK || detail["can_manage"] != false {
		t.Fatalf("dad detail: %d %v", w.Code, detail)
	}
	w, _ = doJSONReq(t, h, http.MethodPost, "/api/lists/"+listID+"/items", map[string]any{
		"songs": []map[string]any{{"track_id": trackID}},
	}, dadCk, "")
	if w.Code != http.StatusOK {
		t.Fatalf("dad add song should succeed, got %d %s", w.Code, w.Body.String())
	}

	// 3. 爸爸（非管理者）删歌、改名、改随机排除、删封面、删整个歌单 → 全部 403 list_locked
	for _, tc := range []struct {
		method string
		path   string
		body   any
	}{
		{http.MethodDelete, "/api/lists/" + listID + "/items", map[string]any{"title": "晴天"}},
		{http.MethodPatch, "/api/lists/" + listID, map[string]any{"name": "改名"}},
		{http.MethodPut, "/api/lists/" + listID + "/random-exclusion", map[string]any{"exclude": true}},
		{http.MethodDelete, "/api/lists/" + listID + "/cover", nil},
		{http.MethodDelete, "/api/lists/" + listID, nil},
	} {
		rw, rbody := doJSONReq(t, h, tc.method, tc.path, tc.body, dadCk, "")
		if rw.Code != http.StatusForbidden || rbody["error"] != "list_locked" {
			t.Fatalf("dad %s %s: got %d %v, want 403 list_locked", tc.method, tc.path, rw.Code, rbody)
		}
	}

	// 4. 妈妈（管理者）改名和删歌成功
	if rw, _ := doJSONReq(t, h, http.MethodPatch, "/api/lists/"+listID, map[string]any{"name": "晨跑歌单"}, mamaCk, ""); rw.Code != http.StatusOK {
		t.Fatalf("mama rename got %d %s", rw.Code, rw.Body.String())
	}
	if rw, _ := doJSONReq(t, h, http.MethodDelete, "/api/lists/"+listID+"/items", map[string]any{"title": "晴天"}, mamaCk, ""); rw.Code != http.StatusOK {
		t.Fatalf("mama remove song got %d %s", rw.Code, rw.Body.String())
	}

	// 5. 管理员调整管理者加入爸爸，爸爸现在可以改随机排除并删除歌单，删后清理 list_managers
	if rw, _ := doJSONReq(t, h, http.MethodPut, "/api/lists/"+listID+"/managers", map[string]any{
		"user_ids": []int64{mamaID, dadID},
	}, nil, adminTok); rw.Code != http.StatusOK {
		t.Fatalf("admin set managers got %d %s", rw.Code, rw.Body.String())
	}
	if rw, _ := doJSONReq(t, h, http.MethodPut, "/api/lists/"+listID+"/random-exclusion", map[string]any{"exclude": true}, dadCk, ""); rw.Code != http.StatusOK {
		t.Fatalf("dad random-exclusion after grant got %d %s", rw.Code, rw.Body.String())
	}
	if rw, _ := doJSONReq(t, h, http.MethodDelete, "/api/lists/"+listID, nil, dadCk, ""); rw.Code != http.StatusNoContent {
		t.Fatalf("dad delete list after grant got %d %s", rw.Code, rw.Body.String())
	}
	if ms, _ := s.Store.ListManagers(t.Context(), listID); len(ms) != 0 {
		t.Fatalf("list managers should be cleaned after list deletion, got %v", ms)
	}
	// 已删除或不存在的歌单不能设管理者，否则会留下孤儿记录
	if rw, _ := doJSONReq(t, h, http.MethodPut, "/api/lists/"+listID+"/managers", map[string]any{"user_ids": []int64{mamaID}}, nil, adminTok); rw.Code != http.StatusNotFound {
		t.Fatalf("set managers on deleted list got %d %s, want 404", rw.Code, rw.Body.String())
	}
	if ms, _ := s.Store.ListManagers(t.Context(), listID); len(ms) != 0 {
		t.Fatalf("no managers may be stored for a missing list, got %v", ms)
	}

	// 6. 管理员新建歌单无管理者 → 爸爸可以直接改名和删除
	w, adminList := doJSONReq(t, h, http.MethodPost, "/api/lists", map[string]any{"name": "公共歌单"}, nil, adminTok)
	if w.Code != http.StatusOK {
		t.Fatalf("admin create list: %d", w.Code)
	}
	pubID := adminList["guid"].(string)
	if rw, _ := doJSONReq(t, h, http.MethodPatch, "/api/lists/"+pubID, map[string]any{"name": "全家歌单"}, dadCk, ""); rw.Code != http.StatusOK {
		t.Fatalf("dad should manage unmanaged list, got %d %s", rw.Code, rw.Body.String())
	}
}

func TestAlarmGrantsPermissions(t *testing.T) {
	s, adminTok := newServer(t)
	setupAdminUser(t, s, "AdminPass123!")
	if _, err := s.Store.SyncDevices(t.Context(), []store.DiscoveredDevice{
		{DeviceID: "d1", Name: "书房", Hardware: "LX06"},
		{DeviceID: "d2", Name: "卧室", Hardware: "LX06"},
	}, time.Now()); err != nil {
		t.Fatal(err)
	}
	s.Alarms = alarm.NewService(s.Store, alarm.NewCalendar(""), nil)
	h := s.Handler()

	// 创建成员 mama 并仅授权 d2（卧室）
	w, mBody := doJSONReq(t, h, http.MethodPost, "/api/users", map[string]any{
		"username": "mama", "display_name": "妈妈", "password": "MamaPass123!",
	}, nil, adminTok)
	if w.Code != http.StatusCreated {
		t.Fatalf("create mama: %d", w.Code)
	}
	mamaID := int64(mBody["id"].(float64))
	if rw, _ := doJSONReq(t, h, http.MethodPut, "/api/users/"+strconv.FormatInt(mamaID, 10)+"/alarm-devices", map[string]any{
		"device_ids": []string{"d2"},
	}, nil, adminTok); rw.Code != http.StatusOK {
		t.Fatalf("set alarm grants: %d %s", rw.Code, rw.Body.String())
	}

	mamaCk := loginCookie(t, h, "mama", "MamaPass123!", "Mozilla/5.0 (iPhone)")

	// 检查 session 返回的 can.alarm_devices
	w, sess := doJSONReq(t, h, http.MethodGet, "/api/session", nil, mamaCk, "")
	if w.Code != http.StatusOK {
		t.Fatalf("session: %d", w.Code)
	}
	canObj, _ := sess["can"].(map[string]any)
	granted, _ := canObj["alarm_devices"].([]any)
	if len(granted) != 1 || granted[0] != "d2" {
		t.Fatalf("expected can.alarm_devices=[d2], got %v", canObj)
	}

	alarmPayload := func(devID, name string) map[string]any {
		return map[string]any{
			"name":          name,
			"enabled":       true,
			"device_id":     devID,
			"hour":          7,
			"minute":        30,
			"repeat_kind":   "once",
			"source_kind":   "favorites",
			"source_ref":    "{}",
			"end_mode":      "once",
			"end_value":     1,
			"volume":        40,
			"conflict_mode": "interrupt",
		}
	}

	// 1. 妈妈在未授权的 d1 新建闹钟 → 403
	if rw, _ := doJSONReq(t, h, http.MethodPost, "/api/alarms", alarmPayload("d1", "书房闹钟"), mamaCk, ""); rw.Code != http.StatusForbidden {
		t.Fatalf("mama create alarm on d1 got %d, want 403", rw.Code)
	}

	// 2. 妈妈在已授权的 d2 新建闹钟 → 201
	w, d2Alarm := doJSONReq(t, h, http.MethodPost, "/api/alarms", alarmPayload("d2", "卧室早安"), mamaCk, "")
	if w.Code != http.StatusCreated {
		t.Fatalf("mama create alarm on d2 got %d %s", w.Code, w.Body.String())
	}
	d2ID := strconv.FormatInt(int64(d2Alarm["id"].(float64)), 10)

	// 3. 管理员在 d1 新建闹钟 → 201
	w, d1Alarm := doJSONReq(t, h, http.MethodPost, "/api/alarms", alarmPayload("d1", "书房提醒"), nil, adminTok)
	if w.Code != http.StatusCreated {
		t.Fatalf("admin create alarm on d1 got %d %s", w.Code, w.Body.String())
	}
	d1ID := strconv.FormatInt(int64(d1Alarm["id"].(float64)), 10)

	// 4. 妈妈看闹钟列表：两条都可见，d2 can_edit=true (妈妈建的)，d1 can_edit=false (管理员建的)
	w, listResp := doJSONReq(t, h, http.MethodGet, "/api/alarms", nil, mamaCk, "")
	if w.Code != http.StatusOK {
		t.Fatalf("mama list alarms: %d", w.Code)
	}
	items, _ := listResp["alarms"].([]any)
	if len(items) != 2 {
		t.Fatalf("expected 2 alarms, got %d", len(items))
	}
	seen := map[string]map[string]any{}
	for _, it := range items {
		m := it.(map[string]any)
		seen[m["device_id"].(string)] = m
	}
	if seen["d2"]["can_edit"] != true || seen["d2"]["created_by_name"] != "妈妈" {
		t.Fatalf("d2 alarm view mismatch: %v", seen["d2"])
	}
	if seen["d1"]["can_edit"] != false || seen["d1"]["created_by_name"] != "管理员" {
		t.Fatalf("d1 alarm view mismatch: %v", seen["d1"])
	}

	// 5. 妈妈修改/删除/试响未授权的 d1 闹钟，或把 d2 闹钟挪到 d1 → 全部 403
	if rw, _ := doJSONReq(t, h, http.MethodPut, "/api/alarms/"+d1ID, alarmPayload("d1", "偷改"), mamaCk, ""); rw.Code != http.StatusForbidden {
		t.Fatalf("mama update d1 alarm got %d, want 403", rw.Code)
	}
	if rw, _ := doJSONReq(t, h, http.MethodPut, "/api/alarms/"+d2ID, alarmPayload("d1", "偷挪到书房"), mamaCk, ""); rw.Code != http.StatusForbidden {
		t.Fatalf("mama move d2 alarm to d1 got %d, want 403", rw.Code)
	}
	if rw, _ := doJSONReq(t, h, http.MethodDelete, "/api/alarms/"+d1ID, nil, mamaCk, ""); rw.Code != http.StatusForbidden {
		t.Fatalf("mama delete d1 alarm got %d, want 403", rw.Code)
	}
	if rw, _ := doJSONReq(t, h, http.MethodPost, "/api/alarms/"+d1ID+"/test", nil, mamaCk, ""); rw.Code != http.StatusForbidden {
		t.Fatalf("mama test d1 alarm got %d, want 403", rw.Code)
	}

	// 6. 停止和稍后提醒对所有成员放行（d1 未授权也能调用，不返回 403）
	if rw, _ := doJSONReq(t, h, http.MethodPost, "/api/alarms/"+d1ID+"/stop", nil, mamaCk, ""); rw.Code != http.StatusOK {
		t.Fatalf("mama stop d1 alarm got %d, want 200", rw.Code)
	}
	if rw, _ := doJSONReq(t, h, http.MethodPost, "/api/alarms/"+d1ID+"/snooze", nil, mamaCk, ""); rw.Code == http.StatusForbidden {
		t.Fatalf("mama snooze d1 alarm should not be forbidden, got 403")
	}

	// 7. 音箱 d2 从小米账号移除后，自动清除对应 alarm_grants
	if _, err := s.Store.SyncDevices(t.Context(), []store.DiscoveredDevice{
		{DeviceID: "d1", Name: "书房", Hardware: "LX06"},
	}, time.Now()); err != nil {
		t.Fatal(err)
	}
	if left, err := s.Store.AlarmGrantDevices(t.Context(), mamaID); err != nil || len(left) != 0 {
		t.Fatalf("alarm grants for removed speaker d2 should be cleaned, got %v err=%v", left, err)
	}
}

// 管理员能改自己和成员的用户名；有了成员以后，登录不能再省略用户名。
func TestUsernameRenameAndRequiredWithMembers(t *testing.T) {
	s, adminTok := newServer(t)
	setupAdminUser(t, s, "AdminPass123!")
	h := s.Handler()

	w, created := doJSONReq(t, h, http.MethodPost, "/api/users", map[string]any{
		"username": "kid", "display_name": "孩子", "password": "KidPass123!",
	}, nil, adminTok)
	if w.Code != http.StatusCreated {
		t.Fatalf("create kid: %d %s", w.Code, w.Body.String())
	}
	kidID := int64(created["id"].(float64))

	// 有成员后，网页和原生端都不接受空用户名
	if w, resp := doJSONReq(t, h, http.MethodPost, "/api/login", map[string]any{"password": "AdminPass123!"}, nil, ""); w.Code != http.StatusBadRequest || resp["error"] != "username_required" {
		t.Fatalf("web login without username: %d %v", w.Code, resp)
	}
	if w, resp := doJSONReq(t, h, http.MethodPost, "/api/client/v1/auth", map[string]any{
		"password": "AdminPass123!", "device_name": "电脑", "platform": "desktop",
	}, nil, ""); w.Code != http.StatusBadRequest || resp["error"] != "username_required" {
		t.Fatalf("client auth without username: %d %v", w.Code, resp)
	}

	// 改管理员用户名：旧名不能再登录，新名可以；改名不影响已有令牌
	if w, _ := doJSONReq(t, h, http.MethodPatch, "/api/users/1", map[string]any{"username": "Kid"}, nil, adminTok); w.Code != http.StatusConflict {
		t.Fatalf("duplicate username (case-insensitive) should conflict: %d %s", w.Code, w.Body.String())
	}
	if w, _ := doJSONReq(t, h, http.MethodPatch, "/api/users/1", map[string]any{"username": "a b"}, nil, adminTok); w.Code != http.StatusBadRequest {
		t.Fatalf("username with space should be rejected: %d", w.Code)
	}
	w, renamed := doJSONReq(t, h, http.MethodPatch, "/api/users/1", map[string]any{"username": "laoba"}, nil, adminTok)
	if w.Code != http.StatusOK || renamed["username"] != "laoba" || renamed["role"] != "admin" {
		t.Fatalf("rename admin: %d %v", w.Code, renamed)
	}
	if w, _ := doJSONReq(t, h, http.MethodPost, "/api/login", map[string]any{"username": "admin", "password": "AdminPass123!"}, nil, ""); w.Code != http.StatusUnauthorized {
		t.Fatalf("old admin username should fail: %d", w.Code)
	}
	ck := loginCookie(t, h, "LaoBa", "AdminPass123!", "Mozilla/5.0 (Macintosh)")
	if w, sess := doJSONReq(t, h, http.MethodGet, "/api/session", nil, ck, ""); w.Code != http.StatusOK || sess["authenticated"] != true {
		t.Fatalf("session after rename: %d %v", w.Code, sess)
	}

	// 成员也能改名
	if w, resp := doJSONReq(t, h, http.MethodPatch, "/api/users/"+strconv.FormatInt(kidID, 10), map[string]any{"username": "xiaobao"}, nil, adminTok); w.Code != http.StatusOK || resp["username"] != "xiaobao" {
		t.Fatalf("rename member: %d %v", w.Code, resp)
	}
	loginCookie(t, h, "xiaobao", "KidPass123!", "Mozilla/5.0 (iPhone)")

	// 删掉所有成员后，又可以只填密码
	if w, _ := doJSONReq(t, h, http.MethodDelete, "/api/users/"+strconv.FormatInt(kidID, 10), nil, nil, adminTok); w.Code != http.StatusNoContent && w.Code != http.StatusOK {
		t.Fatalf("delete kid: %d %s", w.Code, w.Body.String())
	}
	loginCookie(t, h, "", "AdminPass123!", "Mozilla/5.0 (Macintosh)")
}

// admin 这个用户名只留给管理员，reset-admin 重建时才不会撞名。
func TestAdminUsernameReservedForAdmin(t *testing.T) {
	s, adminTok := newServer(t)
	setupAdminUser(t, s, "AdminPass123!")
	h := s.Handler()

	if w, _ := doJSONReq(t, h, http.MethodPatch, "/api/users/1", map[string]any{"username": "laoba"}, nil, adminTok); w.Code != http.StatusOK {
		t.Fatalf("rename admin: %d %s", w.Code, w.Body.String())
	}
	if w, _ := doJSONReq(t, h, http.MethodPost, "/api/users", map[string]any{
		"username": "Admin", "display_name": "孩子", "password": "KidPass123!",
	}, nil, adminTok); w.Code != http.StatusBadRequest {
		t.Fatalf("member must not take admin on create: %d", w.Code)
	}
	w, created := doJSONReq(t, h, http.MethodPost, "/api/users", map[string]any{
		"username": "kid", "display_name": "孩子", "password": "KidPass123!",
	}, nil, adminTok)
	if w.Code != http.StatusCreated {
		t.Fatalf("create kid: %d %s", w.Code, w.Body.String())
	}
	kidPath := "/api/users/" + strconv.FormatInt(int64(created["id"].(float64)), 10)
	if w, _ := doJSONReq(t, h, http.MethodPatch, kidPath, map[string]any{"username": "ADMIN"}, nil, adminTok); w.Code != http.StatusBadRequest {
		t.Fatalf("member must not take admin on rename: %d", w.Code)
	}
	if w, _ := doJSONReq(t, h, http.MethodPatch, "/api/users/1", map[string]any{"username": "admin"}, nil, adminTok); w.Code != http.StatusOK {
		t.Fatalf("admin may take admin back: %d %s", w.Code, w.Body.String())
	}
}
