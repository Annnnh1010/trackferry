package api

import (
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"

	"trackferry/internal/live"
	"trackferry/internal/stream"
)

func TestIsHomeAddressAndMask(t *testing.T) {
	home := []string{
		"http://192.168.1.10:18561",
		"http://10.0.0.5:18561",
		"http://172.16.1.2:18561",
		"http://100.64.0.8:18561",
		"http://nas.local:18561",
		"http://music.lan",
		"https://nas.tail123.ts.net",
		"http://trackferry:18561",
	}
	for _, u := range home {
		if !IsHomeAddress(u) {
			t.Errorf("IsHomeAddress(%q) = false, want true", u)
		}
	}
	away := []string{
		"https://music.example.com",
		"http://203.0.113.10:18561",
		"https://sub.domain.org:8443",
	}
	for _, u := range away {
		if IsHomeAddress(u) {
			t.Errorf("IsHomeAddress(%q) = true, want false", u)
		}
	}
	if m := MaskAwayURL("https://music.example.com:8443"); strings.Contains(m, "music.example") || !strings.HasPrefix(m, "https://") || !strings.HasSuffix(m, ":8443") {
		t.Fatalf("MaskAwayURL did not mask domain: %q", m)
	}
	if m := MaskAwayURL("http://203.0.113.10:18561"); strings.Contains(m, "113") {
		t.Fatalf("MaskAwayURL did not mask IP: %q", m)
	}
}

func TestNetworkDualCheckVerifyAndClientSync(t *testing.T) {
	s, tok, _ := setupClientTestServer(t)
	s.Live = live.New()
	s.Stream = stream.New("", t.TempDir())
	h := s.Handler()

	// 1. 模拟“客户端 + 取歌都通”的本机地址
	tsBoth := httptest.NewServer(h)
	defer tsBoth.Close()

	// 改写 normalisePublicURL 对 127.0.0.1 的限制？这里直接测试 runDualCheck 和完整流程
	serverID, err := s.Store.ServerID(t.Context())
	if err != nil {
		t.Fatal(err)
	}
	resBoth, reached := s.runDualCheck(t.Context(), tsBoth.URL, serverID)
	if !reached || resBoth.Status != "both_ok" || !resBoth.ClientOK || !resBoth.StreamOK || !resBoth.CanSave {
		t.Fatalf("both_ok check failed: %+v reached=%v", resBoth, reached)
	}

	// 2. 模拟“只开放取歌路径”（客户端接口 404，/stream/_probe 通）
	tsStreamOnly := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if strings.HasPrefix(r.URL.Path, "/stream/_probe/") {
			h.ServeHTTP(w, r)
			return
		}
		http.NotFound(w, r)
	}))
	defer tsStreamOnly.Close()
	resStream, _ := s.runDualCheck(t.Context(), tsStreamOnly.URL, serverID)
	if resStream.Status != "stream_only" || resStream.ClientOK || !resStream.StreamOK || !resStream.CanSave {
		t.Fatalf("stream_only check failed: %+v", resStream)
	}

	// 3. 模拟“只开放客户端接口”（取歌 403）
	tsClientOnly := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path == clientAPI+"/ping" {
			h.ServeHTTP(w, r)
			return
		}
		w.WriteHeader(http.StatusForbidden)
	}))
	defer tsClientOnly.Close()
	resClient, _ := s.runDualCheck(t.Context(), tsClientOnly.URL, serverID)
	if resClient.Status != "client_only" || !resClient.ClientOK || resClient.StreamOK || !resClient.CanSave {
		t.Fatalf("client_only check failed: %+v", resClient)
	}

	// 4. 模拟“串到另一台 TrackFerry”（server_id 不符）
	tsOther := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path == clientAPI+"/ping" {
			writeJSON(w, http.StatusOK, map[string]any{"server_id": "another-server-id"})
			return
		}
		http.NotFound(w, r)
	}))
	defer tsOther.Close()
	resOther, _ := s.runDualCheck(t.Context(), tsOther.URL, serverID)
	if resOther.Status != "other_service" || resOther.CanSave {
		t.Fatalf("other_service check failed: %+v", resOther)
	}

	// 5. 一次性手机验证页：有效口令返回极简成功页且不暴露 server_id/地址/版本，无效口令 404
	vStart := call(h, "POST", "/api/network/verify/start", tok, `{"url":"https://music.example.com"}`)
	if vStart.Code != 200 {
		t.Fatalf("verify start = %d %s", vStart.Code, vStart.Body)
	}
	var started struct {
		ID        string `json:"id"`
		VerifyURL string `json:"verify_url"`
	}
	_ = json.Unmarshal(vStart.Body.Bytes(), &started)
	verifyPath := strings.TrimPrefix(started.VerifyURL, "https://music.example.com")
	badPage := call(h, "GET", "/api/network/verify/nonexistent", "", "")
	if badPage.Code != 404 {
		t.Fatalf("bad verify token code = %d, want 404", badPage.Code)
	}
	goodPage := call(h, "GET", verifyPath, "", "")
	if goodPage.Code != 200 || !strings.Contains(goodPage.Body.String(), "能打开，可以回去继续了") {
		t.Fatalf("good verify page = %d %s", goodPage.Code, goodPage.Body)
	}
	// 检查页带的图片让手机顺便取一次取歌路径
	_, rest, _ := strings.Cut(goodPage.Body.String(), `src="`)
	probe, _, _ := strings.Cut(rest, `"`)
	if rec := call(h, "GET", probe, "", ""); rec.Code != 200 {
		t.Fatalf("probe %q = %d", probe, rec.Code)
	}
	if strings.Contains(goodPage.Body.String(), serverID) || strings.Contains(goodPage.Body.String(), "music.example.com") {
		t.Fatalf("verify page leaked sensitive data: %s", goodPage.Body.String())
	}
	vStat := call(h, "GET", "/api/network/verify-status/"+started.ID, tok, "")
	if vStat.Code != 200 || !strings.Contains(vStat.Body.String(), `"verified": true`) {
		t.Fatalf("verify status = %d %s", vStat.Code, vStat.Body)
	}

	// 6. 保存 home + away（公网 HTTP 未确认应拒绝；通过 verify_id 的 HTTPS 应成功）
	if r := call(h, "PUT", "/api/network/home", tok, `{"url":"http://192.168.1.10:18561"}`); r.Code != 200 {
		t.Fatalf("save home = %d %s", r.Code, r.Body)
	}
	if r := call(h, "PUT", "/api/network/away", tok, `{"url":"http://music.example.com","verified":true,"client_ok":true,"stream_ok":true}`); r.Code != 400 {
		t.Fatalf("public http without allow_http should fail, got %d", r.Code)
	}
	if r := call(h, "PUT", "/api/network/away", tok, `{"url":"https://music.example.com","verify_id":"`+started.ID+`"}`); r.Code != 200 {
		t.Fatalf("save away with verify_id = %d %s", r.Code, r.Body)
	}

	// 7. Stream 双基地址与投放 PreferredHomeBase
	if s.Stream.HomeBase() != "http://192.168.1.10:18561" || s.Stream.AwayBase() != "https://music.example.com" {
		t.Fatalf("stream bases = home:%q away:%q", s.Stream.HomeBase(), s.Stream.AwayBase())
	}
	if s.Stream.PreferredHomeBase() != "http://192.168.1.10:18561" {
		t.Fatalf("PreferredHomeBase = %q", s.Stream.PreferredHomeBase())
	}
	tone, err := s.Stream.Tone()
	if err != nil {
		t.Fatal(err)
	}
	if got := tone.URLWithBase(s.Stream.AwayBase()); !strings.HasPrefix(got, "https://music.example.com/stream/") {
		t.Fatalf("URLWithBase = %q", got)
	}

	// 8. 客户端 /me 下发双地址，/network/ack 更新设备为 ready
	devToken := issueTestClientToken(t, h)
	me := clientCall(h, "GET", clientAPI+"/me", devToken, "", nil, "")
	if me.Code != 200 || !strings.Contains(me.Body.String(), `"away_url": "https://music.example.com"`) {
		t.Fatalf("/me missing network info: %d %s", me.Code, me.Body)
	}
	if ack := clientCall(h, "POST", clientAPI+"/network/ack", devToken, `{"away_url":"https://music.example.com"}`, nil, ""); ack.Code != 204 {
		t.Fatalf("network ack = %d %s", ack.Code, ack.Body)
	}
	state := call(h, "GET", "/api/network", tok, "")
	if state.Code != 200 || !strings.Contains(state.Body.String(), `"status": "ready"`) {
		t.Fatalf("GET /api/network expected device ready: %d %s", state.Code, state.Body)
	}

	// 9. 免登录 /ping 绝不返回地址
	ping := call(h, "GET", clientAPI+"/ping", "", "")
	if strings.Contains(ping.Body.String(), "192.168.1.10") || strings.Contains(ping.Body.String(), "music.example.com") {
		t.Fatalf("ping leaked address: %s", ping.Body.String())
	}

	// 10. 删除在外地址后回到单地址状态
	if del := call(h, "DELETE", "/api/network/away", tok, ""); del.Code != 200 || !strings.Contains(del.Body.String(), `"away_url": ""`) {
		t.Fatalf("delete away = %d %s", del.Code, del.Body)
	}
	if s.Stream.AwayBase() != "" {
		t.Fatalf("stream away base not cleared: %q", s.Stream.AwayBase())
	}
}

func TestLegacyPublicURLCompatibility(t *testing.T) {
	s, _ := newServer(t)
	ctx := context.Background()
	// 旧公网取歌地址：自动归类为 away 且只给音箱用，不下发给手机和电脑
	if err := s.Store.SetSetting(ctx, SettingPublicURL, "https://old-music.example.com"); err != nil {
		t.Fatal(err)
	}
	cfg := s.LoadNetworkConfig(ctx)
	if cfg.HomeURL != "" || cfg.AwayURL != "https://old-music.example.com" || cfg.AwayClientOK || !cfg.AwayStreamOK {
		t.Fatalf("legacy public url classified wrongly: %+v", cfg)
	}
	if cfg.ClientAwayURL() != "" || cfg.StreamAwayURL() != "https://old-music.example.com" {
		t.Fatalf("legacy public url client/stream split wrong: client=%q stream=%q", cfg.ClientAwayURL(), cfg.StreamAwayURL())
	}

}

func awayPut(t *testing.T, h http.Handler, tok, body string, want int) {
	t.Helper()
	if r := call(h, "PUT", "/api/network/away", tok, body); r.Code != want {
		t.Fatalf("PUT away %s = %d %s, want %d", body, r.Code, r.Body, want)
	}
}

// 点「改用在家地址」后，旧的公网取歌地址仍留给外地音箱。
func TestSaveHomeKeepsLegacyAway(t *testing.T) {
	s, tok, _ := setupClientTestServer(t)
	s.Stream = stream.New("", t.TempDir())
	h := s.Handler()
	if err := s.Store.SetSetting(t.Context(), SettingPublicURL, "https://old.example.com"); err != nil {
		t.Fatal(err)
	}
	if r := call(h, "PUT", "/api/network/home", tok, `{"url":"http://192.168.1.10:18561"}`); r.Code != 200 {
		t.Fatal(r.Code, r.Body)
	}
	if s.Stream.HomeBase() != "http://192.168.1.10:18561" || s.Stream.AwayBase() != "https://old.example.com" {
		t.Fatalf("bases = %q %q", s.Stream.HomeBase(), s.Stream.AwayBase())
	}
	if c := s.LoadNetworkConfig(t.Context()); c.ClientAwayURL() != "" {
		t.Fatalf("未检测过的旧地址不该给客户端: %+v", c)
	}
}

// 还没验证的新地址不会顶掉正在用的旧地址；从新地址连上后才换过去。
func TestUnverifiedAwayKeepsOldInUse(t *testing.T) {
	s, tok, _ := setupClientTestServer(t)
	s.Stream = stream.New("", t.TempDir())
	h := s.Handler()
	dev := issueTestClientToken(t, h)
	call(h, "PUT", "/api/network/home", tok, `{"url":"http://192.168.1.10:18561"}`)
	awayPut(t, h, tok, `{"url":"https://a.example.com","client_ok":true,"stream_ok":true,"verified":true}`, 200)
	for _, u := range []string{"https://typo.example.com", "https://b.example.com"} {
		awayPut(t, h, tok, `{"url":"`+u+`","force_unverified":true}`, 200)
		c := s.LoadNetworkConfig(t.Context())
		if c.AwayURL != u || c.ClientAwayURL() != "https://a.example.com" || s.Stream.AwayBase() != "https://a.example.com" {
			t.Fatalf("%s: %+v client=%q stream=%q", u, c, c.ClientAwayURL(), s.Stream.AwayBase())
		}
	}
	me := clientCall(h, "GET", clientAPI+"/me", dev, "", map[string]string{"X-Forwarded-Host": "b.example.com", "X-Forwarded-Proto": "https"}, "")
	if me.Code != 200 || !strings.Contains(me.Body.String(), `"away_url": "https://b.example.com"`) {
		t.Fatalf("/me = %d %s", me.Code, me.Body)
	}
	if c := s.LoadNetworkConfig(t.Context()); !c.AwayVerified || c.Prev != nil || s.Stream.AwayBase() != "https://b.example.com" {
		t.Fatalf("没有换过去: %+v", c)
	}
}

// 一个网址的手机验证不能拿去给另一个网址用。
func TestVerifyBoundToURL(t *testing.T) {
	s, tok, _ := setupClientTestServer(t)
	s.Stream = stream.New("", t.TempDir())
	h := s.Handler()
	var v struct {
		ID  string `json:"id"`
		URL string `json:"verify_url"`
	}
	_ = json.Unmarshal(call(h, "POST", "/api/network/verify/start", tok, `{"url":"https://a.example.com"}`).Body.Bytes(), &v)
	call(h, "GET", strings.TrimPrefix(v.URL, "https://a.example.com"), "", "")
	awayPut(t, h, tok, `{"url":"https://b.example.com","verify_id":"`+v.ID+`"}`, 400)
	awayPut(t, h, tok, `{"url":"https://b.example.com","verified":true}`, 400)
	// 手机只打开了页面、没取到取歌路径：手机电脑能用，音箱不用它
	awayPut(t, h, tok, `{"url":"https://a.example.com","verify_id":"`+v.ID+`"}`, 200)
	if c := s.LoadNetworkConfig(t.Context()); !c.AwayVerified || !c.AwayClientOK || c.AwayStreamOK {
		t.Fatalf("%+v", c)
	}
}

// 客户端只按「删除过的地址」清除，没设置过时不会清掉用户自己填的。
func TestAwayRemovedIsExplicit(t *testing.T) {
	s, tok, _ := setupClientTestServer(t)
	s.Stream = stream.New("", t.TempDir())
	h := s.Handler()
	removed := func() any { return s.clientNetwork(s.LoadNetworkConfig(t.Context()))["away_removed"] }
	if got := removed().([]string); len(got) != 0 {
		t.Fatalf("没设置过就有删除记录: %v", got)
	}
	awayPut(t, h, tok, `{"url":"https://a.example.com","client_ok":true,"stream_ok":true,"verified":true}`, 200)
	call(h, "DELETE", "/api/network/away", tok, "")
	if got := removed().([]string); len(got) != 1 || got[0] != "https://a.example.com" {
		t.Fatalf("removed = %v", got)
	}
	awayPut(t, h, tok, `{"url":"https://a.example.com","client_ok":true,"stream_ok":true,"verified":true}`, 200)
	if got := removed().([]string); len(got) != 0 {
		t.Fatalf("重新填回后还在删除记录里: %v", got)
	}
}

// #02：从仅旧 public_url / TRACKFERRY_URL 升级后，换新地址、仅客户端可用、或删除后，音箱默认取流地址不应残留旧地址。
func TestLegacyPublicURLDoesNotLeakAfterChangeOrDelete(t *testing.T) {
	s, tok, _ := setupClientTestServer(t)
	s.Stream = stream.New("", t.TempDir())
	s.DeployURL = "https://old.example.com"
	s.SyncStreamBases(t.Context())
	if s.Stream.Base() != "https://old.example.com" {
		t.Fatalf("legacy base = %q, want old", s.Stream.Base())
	}
	h := s.Handler()

	// 1. 换成新的公网地址后，Stream.Base() 必须同步为新地址
	awayPut(t, h, tok, `{"url":"https://new.example.com","client_ok":true,"stream_ok":true,"verified":true}`, 200)
	if s.Stream.Base() != "https://new.example.com" || s.Stream.AwayBase() != "https://new.example.com" {
		t.Fatalf("after change: base=%q away=%q", s.Stream.Base(), s.Stream.AwayBase())
	}

	// 2. 新地址仅 client_ok（stream_ok=false）时，音箱取流地址应为空而非回退到旧地址
	awayPut(t, h, tok, `{"url":"https://client-only.example.com","client_ok":true,"stream_ok":false,"verified":true}`, 200)
	if s.Stream.Base() != "" || s.Stream.AwayBase() != "" {
		t.Fatalf("client-only should not fallback to legacy: base=%q away=%q", s.Stream.Base(), s.Stream.AwayBase())
	}

	// 3. 删除后，即便配置里有 TRACKFERRY_URL（Config.PublicURL），也不应残留旧地址
	call(h, "DELETE", "/api/network/away", tok, "")
	if s.Stream.Base() != "" || s.Stream.AwayBase() != "" {
		t.Fatalf("after delete: base=%q away=%q", s.Stream.Base(), s.Stream.AwayBase())
	}
}

// #03：同域名更换端口强制保存时，旧端口发来的请求不能误把新端口标为已验证，也必须保留旧地址用于回退。
func TestPortChangeNotFalselyVerifiedByOldPort(t *testing.T) {
	s, tok, _ := setupClientTestServer(t)
	s.Stream = stream.New("", t.TempDir())
	h := s.Handler()
	_ = s.Store.SetSetting(t.Context(), SettingHomeURL, "http://192.168.1.10:18561")
	awayPut(t, h, tok, `{"url":"https://nas.example.com","client_ok":true,"stream_ok":true,"verified":true}`, 200)

	// 从默认 443 端口发起保存新端口 8888（force_unverified=true）
	req := httptest.NewRequest(http.MethodPut, "/api/network/away", strings.NewReader(`{"url":"https://nas.example.com:8888","force_unverified":true}`))
	req.Header.Set("Authorization", "Bearer "+tok)
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("X-Forwarded-Proto", "https")
	req.Header.Set("X-Forwarded-Host", "nas.example.com")
	rec := httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	if rec.Code != 200 {
		t.Fatalf("code=%d body=%s", rec.Code, rec.Body)
	}
	cfg := s.LoadNetworkConfig(t.Context())
	if cfg.AwayVerified {
		t.Fatalf("old port request falsely marked :8888 as verified: %+v", cfg)
	}
	if cfg.Prev == nil || cfg.Prev.URL != "https://nas.example.com" {
		t.Fatalf("expected Prev to keep old URL until :8888 is actually reached, got %+v", cfg.Prev)
	}

	// 真正从 8888 端口连入后，才自动验证通过并清掉 Prev
	req2 := httptest.NewRequest(http.MethodGet, "/api/network", nil)
	req2.Header.Set("Authorization", "Bearer "+tok)
	req2.Header.Set("X-Forwarded-Proto", "https")
	req2.Header.Set("X-Forwarded-Host", "nas.example.com:8888")
	rec2 := httptest.NewRecorder()
	h.ServeHTTP(rec2, req2)
	cfg2 := s.LoadNetworkConfig(t.Context())
	if !cfg2.AwayVerified || cfg2.Prev != nil {
		t.Fatalf("expected real :8888 request to verify and clear Prev, got %+v", cfg2)
	}
}
