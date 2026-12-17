package hooks

import (
	"context"
	"encoding/json"
	"io"
	"net/http"
	"net/url"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

type robotTestTransport func(*http.Request) (*http.Response, error)

func (transport robotTestTransport) RoundTrip(request *http.Request) (*http.Response, error) {
	return transport(request)
}

func TestRobotRequests(t *testing.T) {
	now := time.Unix(1796349600, 0)
	event := body(Command, map[string]any{"device": "客厅音箱", "said": "<!everyone> 放歌"})
	cases := []struct {
		provider Provider
		address  string
		secret   string
		bodyKeys []string
	}{
		{DingTalk, "https://oapi.dingtalk.com/robot/send?access_token=example", "robot-secret", []string{"msgtype", "text"}},
		{Feishu, "https://open.feishu.cn/open-apis/bot/v2/hook/example", "robot-secret", []string{"msg_type", "content", "timestamp", "sign"}},
		{WeCom, "https://qyapi.weixin.qq.com/cgi-bin/webhook/send?key=example", "", []string{"msgtype", "text"}},
		{Slack, "https://hooks.slack.com/services/team/channel/example", "", []string{"text", "mrkdwn"}},
		{Discord, "https://discord.com/api/webhooks/123/example?thread_id=42", "", []string{"content", "allowed_mentions"}},
	}
	for _, test := range cases {
		t.Run(string(test.provider), func(t *testing.T) {
			hook := Hook{URL: test.address, SigningSecret: test.secret}
			if hook.Kind() != test.provider {
				t.Fatalf("detected %q", hook.Kind())
			}
			if test.secret != "" {
				hook.Keyword = "音乐"
			}
			address, raw, err := robotRequest(hook, event, now)
			if err != nil {
				t.Fatal(err)
			}
			parsed, err := url.Parse(address)
			if err != nil {
				t.Fatal(err)
			}
			var payload map[string]json.RawMessage
			if err := json.Unmarshal(raw, &payload); err != nil {
				t.Fatal(err)
			}
			for _, key := range test.bodyKeys {
				if _, ok := payload[key]; !ok {
					t.Errorf("no %s in %s", key, raw)
				}
			}
			if !strings.Contains(string(raw), "客厅音箱") || (hook.Keyword != "" && !strings.Contains(string(raw), "音乐")) {
				t.Fatalf("message = %s", raw)
			}
			query := parsed.Query()
			switch test.provider {
			case DingTalk:
				if query.Get("access_token") != "example" || query.Get("timestamp") != "1796349600000" || query.Get("sign") != "RcLefcXO6Wc5ksTidSSZ07pEIYlV0YMncjZZGy9yL9Y=" {
					t.Fatalf("invalid DingTalk query: %v", query)
				}
			case Feishu:
				if string(payload["timestamp"]) != `"1796349600"` || string(payload["sign"]) != `"XrmpJnyU9hdrQYoU2pWCphz7erwnhJyBGWLHZ1rp7Bw="` {
					t.Fatalf("invalid Feishu signature: %s", raw)
				}
			case Slack:
				if string(payload["mrkdwn"]) != "false" || strings.Contains(string(raw), "<!everyone>") {
					t.Fatalf("mentions are not escaped: %s", raw)
				}
			case Discord:
				if query.Get("wait") != "true" || query.Get("thread_id") != "42" || string(payload["allowed_mentions"]) != `{"parse":[]}` {
					t.Fatalf("invalid Discord request: %s %s", address, raw)
				}
			}
		})
	}
}

func TestRobotDeliveryUsesBusinessReceipt(t *testing.T) {
	cases := []struct {
		name     string
		address  string
		reply    string
		status   int
		wantOK   bool
		wantText string
	}{
		{"DingTalk accepts", "https://oapi.dingtalk.com/robot/send?access_token=sample-token", `{"errcode":"0","errmsg":"ok"}`, 200, true, ""},
		{"DingTalk rejects HTTP 200", "https://oapi.dingtalk.com/robot/send?access_token=sample-token", `{"errcode":310000,"errmsg":"sign not match sample-token"}`, 200, false, "310000"},
		{"Feishu accepts", "https://open.feishu.cn/open-apis/bot/v2/hook/sample-token", `{"code":0,"msg":"success"}`, 200, true, ""},
		{"Feishu rejects HTTP 200", "https://open.feishu.cn/open-apis/bot/v2/hook/sample-token", `{"code":19021,"msg":"sign match fail"}`, 200, false, "19021"},
		{"WeCom accepts", "https://qyapi.weixin.qq.com/cgi-bin/webhook/send?key=sample-token", `{"errcode":0,"errmsg":"ok"}`, 200, true, ""},
		{"WeCom malformed receipt", "https://qyapi.weixin.qq.com/cgi-bin/webhook/send?key=sample-token", `{}`, 200, false, "没有确认收到"},
		{"Slack accepts", "https://hooks.slack.com/services/team/channel/sample-token", "ok", 200, true, ""},
		{"Slack rejects", "https://hooks.slack.com/services/team/channel/sample-token", "channel_is_archived", 410, false, "channel_is_archived"},
		{"Discord accepts", "https://discord.com/api/webhooks/123/sample-token", `{"id":"123"}`, 200, true, ""},
		{"Discord rejects", "https://discord.com/api/webhooks/123/sample-token", `{"code":10015,"message":"Unknown Webhook"}`, 404, false, "10015"},
	}
	for _, test := range cases {
		t.Run(test.name, func(t *testing.T) {
			calls := 0
			service := &Service{File: filepath.Join(t.TempDir(), "hooks.json"), Client: &http.Client{Transport: robotTestTransport(func(request *http.Request) (*http.Response, error) {
				calls++
				if request.Method != http.MethodPost || request.Header.Get(Header) != "" {
					t.Errorf("unexpected request: %s %v", request.Method, request.Header)
				}
				raw, err := io.ReadAll(request.Body)
				if err != nil || !strings.Contains(string(raw), "测试消息") {
					t.Errorf("test body = %s, %v", raw, err)
				}
				return &http.Response{StatusCode: test.status, Body: io.NopCloser(strings.NewReader(test.reply))}, nil
			})}}
			hook, err := service.Put(Hook{URL: test.address, Events: []string{Test}})
			if err == nil {
				t.Fatal("accepted test as subscription")
			}
			hook, err = service.Put(Hook{URL: test.address, Events: []string{SongPlayed}, On: true})
			if err != nil {
				t.Fatal(err)
			}
			result, err := service.Try(context.Background(), hook.ID)
			if err != nil || result.OK != test.wantOK || result.Status != test.status || !strings.Contains(result.Error, test.wantText) || calls != 1 {
				t.Fatalf("Try = %+v, %v, calls %d", result, err, calls)
			}
			if strings.Contains(result.Error+result.URL, "sample-token") {
				t.Fatalf("token exposed: %+v", result)
			}
		})
	}
}

func TestRobotAddressAndSettingsEdit(t *testing.T) {
	service := &Service{File: filepath.Join(t.TempDir(), "hooks.json")}
	address := "https://open.feishu.cn/open-apis/bot/v2/hook/example"
	hook, err := service.Put(Hook{URL: address})
	if err != nil || hook.Kind() != Feishu {
		t.Fatalf("legacy hook = %+v, %v", hook, err)
	}
	if _, err := service.Save(Hook{ID: hook.ID, Provider: Feishu, URL: "https://open.feishu.cn.example.com/open-apis/bot/v2/hook/example"}, false); err == nil {
		t.Fatal("accepted non-platform address for Feishu")
	}
	if _, err := service.Save(Hook{ID: hook.ID, Provider: Feishu, Name: "家庭群", SigningSecret: "saved-signature"}, false); err != nil {
		t.Fatal(err)
	}
	reloaded := &Service{File: service.File}
	if err := reloaded.Load(); err != nil {
		t.Fatal(err)
	}
	saved, err := reloaded.Save(Hook{ID: hook.ID, Provider: Feishu, On: true}, false)
	if err != nil || saved.URL != address || saved.SigningSecret != "saved-signature" || !saved.On {
		t.Fatalf("update = %+v, %v", saved, err)
	}
	saved, err = reloaded.Save(Hook{ID: hook.ID, Provider: Feishu, On: false}, true)
	if err != nil || saved.SigningSecret != "" || saved.On {
		t.Fatalf("clear = %+v, %v", saved, err)
	}
	override, err := reloaded.Save(Hook{ID: hook.ID, Provider: Generic, URL: address}, false)
	if err != nil || override.Kind() != Generic {
		t.Fatalf("explicit generic = %+v, %v", override, err)
	}
}

func TestTelegramDeliversTemplateToTopic(t *testing.T) {
	address, err := TelegramURL("123456:example-token")
	if err != nil {
		t.Fatal(err)
	}
	calls := 0
	service := &Service{File: filepath.Join(t.TempDir(), "hooks.json"), Client: &http.Client{Transport: robotTestTransport(func(request *http.Request) (*http.Response, error) {
		calls++
		var payload struct {
			Chat   string `json:"chat_id"`
			Thread int    `json:"message_thread_id"`
			Text   string `json:"text"`
		}
		err := json.NewDecoder(request.Body).Decode(&payload)
		if err != nil || request.URL.String() != address || payload.Chat != "-1001234567" || payload.Thread != 42 {
			t.Errorf("Telegram request fields not correct: %+v %v", payload, err)
		}
		if calls == 1 && payload.Text != "客厅音箱正在听《晴天》" {
			t.Errorf("Telegram text = %q", payload.Text)
		}
		if calls == 1 {
			return &http.Response{StatusCode: 200, Body: io.NopCloser(strings.NewReader(`{"ok":true,"result":{"message_id":12}}`))}, nil
		}
		return &http.Response{StatusCode: 400, Body: io.NopCloser(strings.NewReader(`{"ok":false,"error_code":400,"description":"chat not found 123456:example-token"}`))}, nil
	})}}
	template := "{{device}}正在听《{{title}}》"
	hook, err := service.Put(Hook{Provider: Telegram, URL: address, ChatID: "-1001234567", ThreadID: 42,
		Events: []string{SongStarted}, On: true, Templates: map[string]string{SongStarted: template}})
	if err != nil {
		t.Fatal(err)
	}
	result := service.deliver(context.Background(), job{hook, body(SongStarted, sampleEvent(SongStarted)), SongStarted}, []time.Duration{})
	if !result.OK {
		t.Fatalf("delivery = %+v", result)
	}
	text, err := Preview(SongStarted, "", template)
	if err != nil || text != "客厅音箱正在听《晴天》" {
		t.Fatalf("preview = %q, %v", text, err)
	}
	rejected, err := service.Try(context.Background(), hook.ID)
	if err != nil || rejected.OK || !strings.Contains(rejected.Error, "chat not found") || strings.Contains(rejected.Error+rejected.URL, "example-token") {
		t.Fatalf("rejection = %+v, %v", rejected, err)
	}
	if _, err := Preview(ListSynced, "", "{{title}}"); err == nil {
		t.Fatal("accepted a variable unavailable to list events")
	}
}

func TestQueuedDeliveryUsesCurrentSecret(t *testing.T) {
	const address = "http://example.invalid/webhook"
	received := make(chan string, 2)
	release := make(chan struct{})
	service := &Service{File: filepath.Join(t.TempDir(), "hooks.json"), Client: &http.Client{Transport: robotTestTransport(func(request *http.Request) (*http.Response, error) {
		raw, err := io.ReadAll(request.Body)
		if err != nil {
			return nil, err
		}
		received <- request.Header.Get(Header) + "\n" + string(raw)
		<-release
		return &http.Response{StatusCode: http.StatusNoContent, Body: http.NoBody}, nil
	})}}
	hook, err := service.Put(Hook{URL: address, On: true, Events: []string{SongPlayed}})
	if err != nil {
		t.Fatal(err)
	}
	defer service.Delete(hook.ID)
	service.Emit(SongPlayed, nil)
	defer func() {
		select {
		case <-release:
		default:
			close(release)
		}
	}()
	select {
	case <-received:
	case <-time.After(time.Second):
		t.Fatal("first event not sent")
	}
	service.Emit(SongPlayed, nil)
	updated, err := service.NewSecret(hook.ID)
	if err != nil {
		t.Fatal(err)
	}
	close(release)
	select {
	case wire := <-received:
		signature, raw, _ := strings.Cut(wire, "\n")
		if signature != Sign(updated.Secret, []byte(raw)) {
			t.Fatal("queued event used the old signature")
		}
	case <-time.After(time.Second):
		t.Fatal("second event not sent")
	}
}
