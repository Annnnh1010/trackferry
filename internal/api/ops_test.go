package api

import (
	"bufio"
	"bytes"
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"trackferry/internal/alarm"
	"trackferry/internal/config"
	"trackferry/internal/logx"
	"trackferry/internal/store"
)

func newOpsTestServer(t *testing.T) (*Server, http.Handler, *store.Store) {
	t.Helper()
	ctx := context.Background()
	st, err := store.Open(ctx, filepath.Join(t.TempDir(), "t.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = st.Close() })
	_, _ = st.SyncDevices(ctx, []store.DiscoveredDevice{{DeviceID: "d1", Name: "客厅", Hardware: "X08C"}}, time.Now())
	ring := logx.NewRing(100, "")
	var buf bytes.Buffer
	log := logx.NewWithRing(&buf, "", false, ring)
	log.Info("音源　测试", "url", "http://sub.local:4533/rest/stream?id=1&u=bob&t=tok123&s=salt999")
	al := alarm.NewService(st, alarm.NewCalendar(""), log)
	srv := New(Options{
		Config:  config.Config{TakeoverSpeakers: []string{"客厅"}},
		Store:   st,
		Token:   "test-admin-token",
		Build:   Build{Version: "1.0.0-test", Commit: "abc"},
		Boot:    store.Boot{StartedAt: time.Now()},
		Log:     log,
		LogRing: ring,
		Alarms:  al,
	})
	return srv, srv.Handler(), st
}

func doAuthReq(h http.Handler, method, path string, body []byte) *httptest.ResponseRecorder {
	var r *http.Request
	if body != nil {
		r = httptest.NewRequest(method, path, bytes.NewReader(body))
		r.Header.Set("Content-Type", "application/json")
	} else {
		r = httptest.NewRequest(method, path, nil)
	}
	r.Header.Set("Authorization", "Bearer test-admin-token")
	r.Header.Set("X-Requested-With", "trackferry")
	w := httptest.NewRecorder()
	h.ServeHTTP(w, r)
	return w
}

func TestDiagnosticsSanitizesLogsAndSubsonic(t *testing.T) {
	_, h, _ := newOpsTestServer(t)
	w := doAuthReq(h, http.MethodGet, "/api/diagnostics", nil)
	if w.Code != http.StatusOK {
		t.Fatalf("diagnostics status = %d: %s", w.Code, w.Body.String())
	}
	body := w.Body.String()
	for _, leak := range []string{"bob", "tok123", "salt999", "test-admin-token"} {
		if strings.Contains(body, leak) {
			t.Fatalf("诊断报告泄露敏感信息 %q", leak)
		}
	}
}

func TestConfigExportImportAndAlarmSafety(t *testing.T) {
	_, h, st := newOpsTestServer(t)
	ctx := context.Background()
	_ = st.SetSetting(ctx, "demo_pref", "on")
	_ = st.SetDeviceCoverAudioID(ctx, "d1", "123456789")
	_, err := st.CreateAlarm(ctx, store.Alarm{
		Name: "早安", Enabled: true, DeviceID: "d1", Hour: 7, Minute: 30,
		RepeatKind: alarm.RepeatCNWorkday, SourceKind: "favorites", SourceRef: "{}", EndMode: "once", EndValue: 1, ConflictMode: "interrupt",
	}, time.Now())
	if err != nil {
		t.Fatal(err)
	}

	exp := doAuthReq(h, http.MethodGet, "/api/config/export", nil)
	if exp.Code != http.StatusOK {
		t.Fatalf("export status = %d", exp.Code)
	}
	// 注入一条目标环境不存在的 Subsonic 偏好，验证导入能给出 pending_subsonic 提示而不报错
	var backup map[string]any
	if err := json.Unmarshal(exp.Body.Bytes(), &backup); err != nil {
		t.Fatal(err)
	}
	backup["subsonic"] = []map[string]any{
		{"id": "sub-missing", "name": "远端Navidrome", "keep": true, "keep_mp3": false, "cast_mp3": true},
	}
	raw, _ := json.Marshal(backup)

	// 先 dry_run 预检
	dry := doAuthReq(h, http.MethodPost, "/api/config/import?dry_run=1", raw)
	if dry.Code != http.StatusOK {
		t.Fatalf("dry_run status = %d: %s", dry.Code, dry.Body.String())
	}
	var rep struct {
		DryRun          bool     `json:"dry_run"`
		PendingSubsonic []string `json:"pending_subsonic"`
		ImportedAlarms  []string `json:"imported_alarms"`
	}
	if err := json.Unmarshal(dry.Body.Bytes(), &rep); err != nil {
		t.Fatal(err)
	}
	if !rep.DryRun || len(rep.PendingSubsonic) != 1 || rep.PendingSubsonic[0] != "远端Navidrome" {
		t.Fatalf("dry_run 报告异常：%+v", rep)
	}

	// 正式导入，验证按(音箱+名称+时间)去重覆盖且安全默认关闭
	imp := doAuthReq(h, http.MethodPost, "/api/config/import", raw)
	if imp.Code != http.StatusOK {
		t.Fatalf("import status = %d: %s", imp.Code, imp.Body.String())
	}
	alarms, _ := st.Alarms(ctx)
	if len(alarms) != 1 {
		t.Fatalf("重复导入同一闹钟应去重覆盖而非复制，实际 %d 条", len(alarms))
	}
	if alarms[0].Enabled {
		t.Fatalf("导入的闹钟安全起见必须默认关闭")
	}
}

// 导出不带本机路径和服务器地址；导入只收白名单里取值合法的设置，闹钟走与新建相同的校验。
func TestConfigBackupPortableSettingsAndAlarmChecks(t *testing.T) {
	_, h, st := newOpsTestServer(t)
	ctx := context.Background()
	_ = st.SetSetting(ctx, "play.hours", "6")
	_ = st.SetSetting(ctx, "cast.on", `["d1"]`)
	_ = st.SetSetting(ctx, "lists.seeded", "1")

	exp := doAuthReq(h, http.MethodGet, "/api/config/export", nil)
	if exp.Code != http.StatusOK {
		t.Fatalf("export status = %d", exp.Code)
	}
	var backup map[string]any
	if err := json.Unmarshal(exp.Body.Bytes(), &backup); err != nil {
		t.Fatal(err)
	}
	if _, ok := backup["env_hints"]; ok {
		t.Fatal("不含凭据的导出不应带本机路径与服务器地址")
	}
	settings, _ := backup["settings"].(map[string]any)
	if settings["play.hours"] != "6" || settings["cast.on"] != nil || settings["lists.seeded"] != nil {
		t.Fatalf("导出的设置不对：%v", settings)
	}

	backup["settings"] = map[string]any{
		"play.hours":          "99", // 超出范围
		"play.pool":           "favorites",
		"source.demo":         "off",
		"play.mode.d1":        "one", // 按本机音箱记的
		"library.empty_since": "x",
	}
	good := map[string]any{"name": "合法", "device_name": "客厅", "hour": 7, "minute": 0, "repeat_kind": "cn_workday",
		"source_kind": "favorites", "end_mode": "once", "volume": 30}
	badVol := map[string]any{"name": "音量超了", "device_name": "客厅", "hour": 7, "minute": 5, "repeat_kind": "cn_workday",
		"source_kind": "favorites", "end_mode": "once", "volume": 300}
	badWeek := map[string]any{"name": "没选星期", "device_name": "客厅", "hour": 7, "minute": 10, "repeat_kind": "weekdays",
		"weekdays_mask": 0, "source_kind": "favorites", "end_mode": "once"}
	badEnd := map[string]any{"name": "循环太多", "device_name": "客厅", "hour": 7, "minute": 15, "repeat_kind": "once",
		"source_kind": "favorites", "end_mode": "repeat_count", "end_value": 99}
	backup["alarms"] = []any{good, badVol, badWeek, badEnd}
	raw, _ := json.Marshal(backup)

	imp := doAuthReq(h, http.MethodPost, "/api/config/import", raw)
	if imp.Code != http.StatusOK {
		t.Fatalf("import status = %d: %s", imp.Code, imp.Body.String())
	}
	var rep struct {
		Applied        int      `json:"applied_settings"`
		Skipped        []string `json:"skipped_settings"`
		ImportedAlarms []string `json:"imported_alarms"`
		SkippedAlarms  []string `json:"skipped_alarms"`
	}
	if err := json.Unmarshal(imp.Body.Bytes(), &rep); err != nil {
		t.Fatal(err)
	}
	if rep.Applied != 2 || len(rep.Skipped) != 3 {
		t.Fatalf("设置应收 2 项、跳过 3 项：%+v", rep)
	}
	if v, _ := st.Setting(ctx, "play.hours"); v != "6" {
		t.Fatalf("超范围的值不应写入，play.hours = %q", v)
	}
	if v, _ := st.Setting(ctx, "play.mode.d1"); v != "" {
		t.Fatalf("按本机音箱记的设置不应导入")
	}
	if len(rep.ImportedAlarms) != 1 || len(rep.SkippedAlarms) != 3 {
		t.Fatalf("应只导入 1 个合法闹钟：%+v", rep)
	}
	alarms, _ := st.Alarms(ctx)
	if len(alarms) != 1 || alarms[0].Name != "合法" || alarms[0].Volume != 30 {
		t.Fatalf("导入的闹钟不对：%+v", alarms)
	}
}

func TestAlarmCalendarRefreshEndpoint(t *testing.T) {
	srv, h, _ := newOpsTestServer(t)
	fake := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path == "/2026.json" {
			_, _ = w.Write([]byte(`{"year":2026,"days":[{"name":"元旦","date":"2026-01-01","isOffDay":true}]}`))
			return
		}
		http.NotFound(w, r)
	}))
	defer fake.Close()
	cal := srv.Alarms.Calendar
	cal.Sources = []string{fake.URL + "/{year}.json"}
	cal.Now = func() time.Time { return time.Date(2026, 6, 1, 0, 0, 0, 0, time.UTC) }

	w := doAuthReq(h, http.MethodPost, "/api/alarms/calendar/refresh", []byte(`{}`))
	if w.Code != http.StatusOK {
		t.Fatalf("refresh status = %d: %s", w.Code, w.Body.String())
	}
	var st alarm.CalendarStatus
	if err := json.Unmarshal(w.Body.Bytes(), &st); err != nil {
		t.Fatal(err)
	}
	if len(st.Years) != 1 || st.Years[0] != 2026 || st.Error != "" || st.CheckedAt.IsZero() {
		t.Fatalf("刷新后的状态不对：%+v", st)
	}
	list := doAuthReq(h, http.MethodGet, "/api/alarms", nil)
	if !strings.Contains(list.Body.String(), `"calendar"`) {
		t.Fatalf("闹钟列表应带日历状态：%s", list.Body.String())
	}
}

// 日志流要经过完整的中间件，并且活得比服务器写超时久。
func TestLogsStreamThroughMiddleware(t *testing.T) {
	srv, h, _ := newOpsTestServer(t)
	ts := httptest.NewUnstartedServer(h)
	ts.Config.WriteTimeout = 200 * time.Millisecond
	ts.Start()
	defer ts.Close()
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	req, _ := http.NewRequestWithContext(ctx, http.MethodGet, ts.URL+"/api/logs/stream", nil)
	req.Header.Set("Authorization", "Bearer test-admin-token")
	resp, err := ts.Client().Do(req)
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("logs stream = %d, want 200", resp.StatusCode)
	}
	time.AfterFunc(400*time.Millisecond, func() { srv.Log.Info("音源　流测试") })
	sc := bufio.NewScanner(resp.Body)
	for sc.Scan() {
		if strings.HasPrefix(sc.Text(), "data: ") && strings.Contains(sc.Text(), "流测试") {
			return
		}
	}
	t.Fatalf("没有收到日志：%v", sc.Err())
}
