package api

import (
	"bufio"
	"context"
	"crypto/sha256"
	"encoding/json"
	"io"
	"net/http"
	"net/http/httptest"
	"strconv"
	"strings"
	"testing"
	"time"

	"trackferry/internal/store"
	"trackferry/internal/takeover"
)

func TestPhoneSpeakerControlsAcrossModes(t *testing.T) {
	server, _, _ := setupClientTestServer(t)
	speaker := &quietSpeaker{}
	server.Engine = takeover.New(speaker, server.Store, server.Log, takeover.DefaultTiming)
	if _, err := server.Store.SetDeviceMode(t.Context(), "d1", store.ModeObserve); err != nil {
		t.Fatal(err)
	}
	handler := server.Handler()
	device := issueTestClientToken(t, handler)
	headers := map[string]string{experienceHeader: "1"}
	for _, mode := range []string{store.HomeControl, store.LocalPlayer, store.HomeControl} {
		result := clientCall(handler, "PUT", clientAPI+"/me/experience", device, `{"mode":"`+mode+`"}`, headers, "")
		if result.Code != 200 {
			t.Fatal(result.Code, result.Body.String())
		}
		want := 204
		if mode == store.LocalPlayer {
			want = 403
		}
		for _, body := range []string{`{"action":"play"}`, `{"action":"pause"}`, `{"action":"volume","volume":42}`} {
			response := clientCall(handler, "POST", "/api/devices/d1/control", device, body, nil, "")
			if response.Code != want {
				t.Fatalf("%s %s: %d %s", mode, body, response.Code, response.Body.String())
			}
		}
	}
	if strings.Join(speaker.ops, ",") != "play,pause,play,pause" || speaker.volume != 42 {
		t.Fatal(speaker.ops, speaker.volume)
	}
}

func TestExperienceRoutesAndIdentity(t *testing.T) {
	server, script, _ := setupClientTestServer(t)
	server.Dispatcher = &takeover.Dispatcher{}
	server.Engine = &takeover.Engine{}
	handler := server.Handler()
	headers := map[string]string{experienceHeader: "1", csrfHeader: csrfValue}
	device := issueTestClientToken(t, handler)
	call := func(method, path, token, payload string, extra map[string]string, want int) map[string]any {
		t.Helper()
		response := clientCall(handler, method, path, token, payload, extra, "")
		if response.Code != want {
			t.Fatalf("%s %s: got %d want %d (%s)", method, path, response.Code, want, response.Body.String())
		}
		var body map[string]any
		_ = json.Unmarshal(response.Body.Bytes(), &body)
		return body
	}
	const local = `{"mode":"local_player"}`
	const full = `{"mode":"home_control"}`
	const native = clientAPI + "/me/experience"
	const web = "/api/me/experience"
	if call("GET", "/api/session", script, "", headers, 200)["experience"] != nil ||
		call("GET", clientAPI+"/me", device, "", nil, 200)["experience"] != nil ||
		call("GET", "/api/session", "", "", headers, 200)["experience"] != nil {
		t.Fatal("unexpected experience field")
	}
	identity := call("GET", clientAPI+"/me", device, "", headers, 200)
	if identity["server_id"] == nil || identity["experience"].(map[string]any)["mode"] != store.HomeControl {
		t.Fatal("unexpected initial mode")
	}
	if err := server.Store.CreateSession(t.Context(), "web-login", time.Now().Add(time.Hour), "网页"); err != nil {
		t.Fatal(err)
	}
	browser := map[string]string{"Cookie": sessionCookie + "=web-login", experienceHeader: "1", csrfHeader: csrfValue}
	call("PUT", web, "", local, map[string]string{"Cookie": browser["Cookie"]}, 403)
	call("PUT", web, device, local, headers, 403)
	call("PUT", web, script, local, headers, 403)
	call("PUT", native, device, local, browser, 403)
	call("PUT", native, "", local, browser, 401)
	call("PUT", native, device, `{"mode":"local_player","user_id":2}`, nil, 400)
	for _, data := range []string{`{}`, `{"mode":null}`, `{"mode":"typo"}`, `{"mode":3}`} {
		if call("PUT", native, device, data, nil, 400)["error"] != "bad_experience_mode" {
			t.Fatal(data)
		}
	}
	call("PUT", web, "", local, browser, 200)
	if call("GET", "/api/session", "", "", browser, 200)["server_id"] != identity["server_id"] {
		t.Fatal("different identities")
	}
	if len(call("GET", "/api/devices", device, "", nil, 200)["devices"].([]any)) == 0 {
		t.Fatal("web mode changed phone")
	}
	call("PUT", native, device, local, nil, 200)
	for pattern, role := range server.RegisteredRoutes() {
		if role == RoutePublic || role == RouteHA {
			continue
		}
		if localRoute(pattern) {
			if remoteRoute(pattern) {
				t.Fatalf("conflicting playback classification for %s", pattern)
			}
			continue
		}
		method, path := fillRoutePattern(pattern)
		if call(method, path, device, `{}`, nil, 403)["error"] != "local_only" {
			t.Fatal(pattern)
		}
		if role != RouteClient && call(method, path, "", `{}`, browser, 403)["error"] != "local_only" {
			t.Fatal(pattern)
		}
	}
	for _, pattern := range []string{"GET /api/live", "POST /api/devices/{id}/play", "GET /api/devices/{id}/control",
		"POST /api/alarms/{id}/test", "PUT /api/listening", "POST " + clientAPI + "/handoff"} {
		if server.RegisteredRoutes()[pattern] == "" || !remoteRoute(pattern) {
			t.Fatal(pattern)
		}
	}
	call("GET", clientAPI+"/live?token="+device, "", "", nil, 403)
	for _, pattern := range []string{"GET /api/status", "GET /api/users", "GET /api/config/export",
		"GET /api/library/missing", "GET /api/intent", "POST /api/lists/playlist-writes", "GET /api/sources",
		"GET /api/acquire", "POST " + clientAPI + "/update/server/check", "POST " + clientAPI + "/update/server/install"} {
		if server.RegisteredRoutes()[pattern] == "" || localRoute(pattern) {
			t.Fatal(pattern)
		}
	}
	call("POST", clientAPI+"/pair/approve", device, `{"user_id":2}`, nil, 403)
	if len(call("GET", "/api/devices", "", "", browser, 200)["devices"].([]any)) != 0 {
		t.Fatal("leaked speakers")
	}
	outputs := call("GET", clientAPI+"/outputs", device, "", nil, 200)
	if len(outputs["speakers"].([]any))+len(outputs["tvs"].([]any)) != 0 || outputs["now_ms"] == nil {
		t.Fatal(outputs)
	}
	if library := call("GET", "/api/library", device, "", nil, 200); library["folder"] != nil || library["cast_mp3"] != nil || library["sources"] != nil {
		t.Fatal("library leaked admin data")
	}
	call("GET", "/api/here/audio?track=1", "", "", browser, 200)
	call("GET", clientAPI+"/library/sync", device, "", nil, 200)
	for _, path := range []string{"/stream/1", "/download/1"} {
		call("GET", clientAPI+path, device, "", map[string]string{"Range": "bytes=0-1"}, 206)
	}
	call("PUT", web, "", full, browser, 200)
	call("PUT", native, device, full, nil, 200)
	if len(call("GET", "/api/devices", "", "", browser, 200)["devices"].([]any)) == 0 {
		t.Fatal("device list not restored")
	}
}

func TestExperienceLockAndLiveRevocation(t *testing.T) {
	server, script, _ := setupClientTestServer(t)
	handler := server.Handler()
	headers := map[string]string{experienceHeader: "1"}
	fixture := strings.Repeat("demo", 3)
	payload, err := json.Marshal(map[string]string{"username": "listener", "display_name": "听众", "password": fixture, "experience_policy": store.LocalOnly})
	if err != nil {
		t.Fatal(err)
	}
	create := clientCall(handler, "POST", "/api/users", script, string(payload), headers, "")
	var created struct {
		ID     int64  `json:"id"`
		Policy string `json:"experience_policy"`
	}
	if json.Unmarshal(create.Body.Bytes(), &created) != nil || create.Code != 201 || created.Policy != store.LocalOnly {
		t.Fatal(create.Body.String())
	}
	path := "/api/users/" + strconv.FormatInt(created.ID, 10)
	if err := server.Store.SetAlarmGrants(t.Context(), created.ID, []string{"d1"}); err != nil {
		t.Fatal(err)
	}
	for _, value := range []string{`null`, `""`, `"other"`, `5`} {
		if response := clientCall(handler, "PATCH", path, script, `{"experience_policy":`+value+`}`, headers, ""); response.Code != 400 {
			t.Fatal(response.Code)
		}
	}
	if response := clientCall(handler, "PATCH", "/api/users/1", script, `{"experience_policy":"local_only"}`, headers, ""); response.Code != 409 {
		t.Fatal(response.Code)
	}
	cookie := loginCookie(t, handler, "listener", fixture, "browser")
	token := "native-listener"
	digest := sha256.Sum256([]byte(token))
	if err := server.Store.CreateClientDevice(t.Context(), store.ClientDevice{ID: "native", UserID: created.ID, Platform: store.PlatformTV}, digest[:]); err != nil {
		t.Fatal(err)
	}
	for _, mode := range []string{store.LocalPlayer, store.HomeControl} {
		status := 200
		if mode == store.HomeControl {
			status = 403
		}
		if response, _ := doJSONReq(t, handler, "PUT", "/api/me/experience", map[string]string{"mode": mode}, cookie, ""); response.Code != status {
			t.Fatal(response.Code)
		}
	}
	for _, path := range []string{"/api/session", clientAPI + "/me"} {
		resp := clientCall(handler, "GET", path, token, "", headers, "")
		var info struct {
			Experience experienceView `json:"experience"`
			Can        struct {
				Alarms []string `json:"alarm_devices"`
			} `json:"can"`
		}
		if json.Unmarshal(resp.Body.Bytes(), &info) != nil || info.Experience != (experienceView{ExperienceLocalOnly, ExperienceLocalPlayer, false}) || len(info.Can.Alarms) != 0 {
			t.Fatal(info)
		}
	}
	setPolicy := func(policy string) {
		t.Helper()
		resp := clientCall(handler, "PATCH", path, script, `{"experience_policy":"`+policy+`"}`, headers, "")
		if resp.Code != 200 || !strings.Contains(resp.Body.String(), policy) {
			t.Fatal(resp.Body.String())
		}
	}
	setPolicy(store.Switchable)
	if response := clientCall(handler, "GET", "/api/alarms", token, "", nil, ""); response.Code != 403 {
		t.Fatal("unlock switched mode")
	}
	change := func(target string, session *http.Cookie, bearer, mode string) {
		t.Helper()
		if response, _ := doJSONReq(t, handler, "PUT", target, map[string]string{"mode": mode}, session, bearer); response.Code != 200 {
			t.Fatal(response.Body.String())
		}
	}
	change("/api/me/experience", cookie, "", store.HomeControl)
	change(clientAPI+"/me/experience", nil, token, store.HomeControl)
	httpServer := httptest.NewServer(handler)
	defer httpServer.Close()
	ctx, cancel := context.WithTimeout(t.Context(), 4*time.Second)
	defer cancel()
	connect := func(path string, session *http.Cookie, bearer string) *bufio.Reader {
		t.Helper()
		req, err := http.NewRequestWithContext(ctx, "GET", httpServer.URL+path, nil)
		if err != nil {
			t.Fatal(err)
		}
		if session != nil {
			req.AddCookie(session)
		} else {
			req.Header.Set("Authorization", "Bearer "+bearer)
		}
		res, err := httpServer.Client().Do(req)
		if err != nil {
			t.Fatal(err)
		}
		t.Cleanup(func() { res.Body.Close() })
		reader := bufio.NewReader(res.Body)
		if line, err := reader.ReadString('\n'); err != nil || !strings.Contains(line, "hello") {
			t.Fatal(line, err)
		}
		return reader
	}
	web := connect("/api/live", cookie, "")
	phone := connect(clientAPI+"/live", nil, token)
	closed := func(reader *bufio.Reader) {
		t.Helper()
		body, err := io.ReadAll(reader)
		if err != nil || !strings.HasSuffix(string(body), "event: experience_changed\ndata: {}\n\n") {
			t.Fatalf("missing mode event: %v", err)
		}
	}
	change("/api/me/experience", cookie, "", store.LocalPlayer)
	closed(web)
	server.experience.Lock()
	remaining := len(server.experience.active)
	server.experience.Unlock()
	if remaining != 1 {
		t.Fatalf("expected one unaffected connection, got %d", remaining)
	}
	setPolicy(store.LocalOnly)
	closed(phone)
	setPolicy(store.Switchable)
	if resp := clientCall(handler, "GET", clientAPI+"/outputs", token, "", nil, ""); strings.Contains(resp.Body.String(), "d1") {
		t.Fatal("unexpected restored output")
	}
}
