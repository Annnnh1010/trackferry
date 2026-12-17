package hooks

import (
	"crypto/hmac"
	"crypto/sha256"
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"regexp"
	"strconv"
	"strings"
	"time"
)

type Provider string

const (
	Generic  Provider = "generic"
	DingTalk Provider = "dingtalk"
	Feishu   Provider = "feishu"
	WeCom    Provider = "wecom"
	Slack    Provider = "slack"
	Discord  Provider = "discord"
	Telegram Provider = "telegram"
)

var telegramToken = regexp.MustCompile(`^[0-9]{4,20}:[A-Za-z0-9_-]{8,100}$`)
var telegramChat = regexp.MustCompile(`^(-?[1-9][0-9]{0,18}|@[A-Za-z0-9_]{3,64})$`)

func TelegramURL(token string) (string, error) {
	token = strings.TrimSpace(token)
	if !telegramToken.MatchString(token) {
		return "", errors.New("请输入 BotFather 提供的有效 Bot Token")
	}
	return "https://api.telegram.org/bot" + token + "/sendMessage", nil
}

func (p Provider) label() string {
	switch p {
	case DingTalk:
		return "钉钉"
	case Feishu:
		return "飞书"
	case WeCom:
		return "企业微信"
	case Slack:
		return "Slack"
	case Discord:
		return "Discord"
	case Telegram:
		return "Telegram"
	}
	return "通用 Webhook"
}

func providerForURL(u *url.URL) Provider {
	if u.Scheme != "https" || u.User != nil || u.Fragment != "" || (u.Port() != "" && u.Port() != "443") {
		return Generic
	}
	parts := strings.Split(strings.Trim(u.Path, "/"), "/")
	query := u.Query()
	switch strings.ToLower(u.Hostname()) {
	case "oapi.dingtalk.com":
		if u.Path == "/robot/send" && query.Get("access_token") != "" {
			return DingTalk
		}
	case "open.feishu.cn", "open.larksuite.com":
		if len(parts) == 5 && strings.HasPrefix(u.Path, "/open-apis/bot/v2/hook/") && parts[4] != "" {
			return Feishu
		}
	case "qyapi.weixin.qq.com":
		if u.Path == "/cgi-bin/webhook/send" && query.Get("key") != "" {
			return WeCom
		}
	case "hooks.slack.com", "hooks.slack-gov.com":
		if len(parts) == 4 && parts[0] == "services" && parts[1] != "" && parts[2] != "" && parts[3] != "" {
			return Slack
		}
	case "discord.com", "discordapp.com", "ptb.discord.com", "canary.discord.com":
		if len(parts) == 4 && parts[0] == "api" && parts[1] == "webhooks" && parts[2] != "" && parts[3] != "" {
			return Discord
		}
	}
	return Generic
}

func (h Hook) Kind() Provider {
	if h.Provider != "" {
		return h.Provider
	}
	if u, err := url.Parse(h.URL); err == nil {
		return providerForURL(u)
	}
	return Generic
}

func (h Hook) Target() string {
	if h.Kind() == Telegram {
		return h.ChatID
	}
	if u, err := url.Parse(h.URL); err == nil {
		return u.Host
	}
	return ""
}

func checkProvider(h Hook, u *url.URL) error {
	p := h.Kind()
	if p == Telegram {
		match := strings.EqualFold(u.Host, "api.telegram.org") && u.Scheme == "https" && u.User == nil &&
			u.Fragment == "" && u.RawQuery == "" && strings.HasPrefix(u.Path, "/bot") && strings.HasSuffix(u.Path, "/sendMessage")
		token := strings.TrimSuffix(strings.TrimPrefix(u.Path, "/bot"), "/sendMessage")
		if !match || !telegramToken.MatchString(token) {
			return errors.New("请输入 BotFather 提供的有效 Bot Token")
		}
		if !telegramChat.MatchString(h.ChatID) || h.ThreadID < 0 {
			return errors.New("请输入 Telegram 聊天 ID 或 @频道用户名，话题 ID 须为正整数")
		}
		return nil
	}
	switch p {
	case Generic, DingTalk, Feishu, WeCom, Slack, Discord:
	default:
		return errors.New("请选择有效的推送类型")
	}
	if p != Generic && providerForURL(u) != p {
		return fmt.Errorf("请填写%s群机器人完整的 HTTPS Webhook 地址", p.label())
	}
	if (h.SigningSecret != "" || h.Keyword != "") && p != DingTalk && p != Feishu {
		return errors.New("此推送类型无需填写签名密钥或关键词")
	}
	return nil
}

func robotRequest(h Hook, raw []byte, now time.Time) (string, []byte, error) {
	u, err := url.Parse(h.URL)
	if err != nil {
		return "", nil, errors.New("机器人地址无效")
	}
	p := h.Kind()
	if err := checkProvider(h, u); err != nil {
		return "", nil, err
	}
	message := robotMessage(raw, h.Keyword, h.Templates)
	query := u.Query()
	var payload any
	switch p {
	case DingTalk, WeCom:
		payload = map[string]any{"msgtype": "text", "text": map[string]string{"content": message}}
		if p == DingTalk && h.SigningSecret != "" {
			stamp := strconv.FormatInt(now.UnixMilli(), 10)
			query.Set("timestamp", stamp)
			query.Set("sign", robotSign(h.SigningSecret, stamp+"\n"+h.SigningSecret))
		}
	case Feishu:
		fields := map[string]any{"msg_type": "text", "content": map[string]string{"text": message}}
		if h.SigningSecret != "" {
			stamp := strconv.FormatInt(now.Unix(), 10)
			fields["timestamp"] = stamp
			fields["sign"] = robotSign(stamp+"\n"+h.SigningSecret, "")
		}
		payload = fields
	case Slack:
		payload = map[string]any{"text": strings.NewReplacer("&", "&amp;", "<", "&lt;", ">", "&gt;").Replace(message), "mrkdwn": false}
	case Discord:
		query.Set("wait", "true")
		payload = map[string]any{"content": message, "allowed_mentions": map[string][]string{"parse": {}}}
	case Telegram:
		fields := map[string]any{"chat_id": h.ChatID, "text": message, "link_preview_options": map[string]bool{"is_disabled": true}}
		if h.ThreadID > 0 {
			fields["message_thread_id"] = h.ThreadID
		}
		payload = fields
	}
	u.RawQuery = query.Encode()
	data, err := json.Marshal(payload)
	return u.String(), data, err
}

func robotSign(key, message string) string {
	mac := hmac.New(sha256.New, []byte(key))
	mac.Write([]byte(message))
	return base64.StdEncoding.EncodeToString(mac.Sum(nil))
}

func robotMessage(raw []byte, keyword string, templates map[string]string) string {
	var event struct {
		Event string         `json:"event"`
		At    string         `json:"at"`
		Data  map[string]any `json:"data"`
	}
	_ = json.Unmarshal(raw, &event)
	lines := []string{"TrackFerry"}
	if keyword != "" {
		lines[0] = keyword + " · TrackFerry"
	}
	if template := strings.TrimSpace(templates[event.Event]); template != "" {
		if custom := renderTemplate(template, event.Event, event.At, event.Data); custom != "" {
			if keyword != "" && !strings.Contains(custom, keyword) {
				custom = keyword + "\n" + custom
			}
			return limitBytes(custom, 1800)
		}
	}
	lines = append(lines, eventLines(event.Event, event.Data)...)
	if event.Event == Test {
		lines = append(lines, "这是一条事件推送测试消息。")
	}
	return limitBytes(strings.Join(lines, "\n"), 1800)
}

// eventLines says what happened in plain words, a line each: the song, the speaker, and why it
// failed when it did.
func eventLines(kind string, data map[string]any) []string {
	text := func(key string, maxLength int) string {
		value, _ := data[key].(string)
		return limitText(value, maxLength)
	}
	title, artist, device := text("title", 100), text("artist", 70), text("device", 50)
	song := strings.Trim(strings.Join([]string{title, artist}, " · "), " ·")
	var lines []string
	switch kind {
	case SongPlayed:
		lines = append(lines, "已发出点播请求："+song)
	case SongStarted:
		lines = append(lines, "音箱开始播放："+song)
	case SongFinished:
		lines = append(lines, "音箱播完一首："+song)
	case SongFailed:
		lines = append(lines, "音箱播放失败："+song)
	case SongMissing:
		lines = append(lines, "有歌放不了："+song)
	case Command:
		lines = append(lines, "音箱指令："+text("said", 120))
	case ListSynced:
		lines = append(lines, "歌单已刷新："+text("list", 90))
		switch total := data["total"].(type) {
		case float64:
			lines = append(lines, fmt.Sprintf("共 %d 首", int(total)))
		case int:
			lines = append(lines, fmt.Sprintf("共 %d 首", total))
		case json.Number:
			lines = append(lines, "共 "+total.String()+" 首")
		}
	case ListSyncFailed:
		lines = append(lines, "歌单刷新失败："+text("list", 90))
	}
	if device != "" {
		lines = append(lines, "音箱："+device)
	}
	if reason := text("reason", 120); reason != "" && (kind == SongFailed || kind == SongMissing || kind == ListSyncFailed) {
		lines = append(lines, "原因："+reason)
	}
	return lines
}

func limitText(raw string, maxLength int) string {
	value := []rune(strings.Join(strings.Fields(raw), " "))
	if len(value) > maxLength {
		value = append(value[:maxLength], '…')
	}
	return string(value)
}

func limitBytes(value string, maxLength int) string {
	if len(value) <= maxLength {
		return value
	}
	last := 0
	for i := range value {
		if i > maxLength-3 {
			break
		}
		last = i
	}
	return value[:last] + "…"
}

const maxRobotReply = 64 << 10

func robotReceipt(h Hook, response *http.Response) (string, bool) {
	p := h.Kind()
	data, err := io.ReadAll(io.LimitReader(response.Body, maxRobotReply+1))
	if err != nil {
		return p.label() + "的响应未读完", true
	}
	var reply struct {
		ErrCode     *json.Number `json:"errcode"`
		ErrMsg      string       `json:"errmsg"`
		Code        *json.Number `json:"code"`
		Msg         string       `json:"msg"`
		ID          string       `json:"id"`
		Message     string       `json:"message"`
		OK          *bool        `json:"ok"`
		ErrorCode   *json.Number `json:"error_code"`
		Description string       `json:"description"`
	}
	if len(data) <= maxRobotReply {
		if p == Slack && strings.TrimSpace(string(data)) == "ok" && response.StatusCode == http.StatusOK {
			return "", false
		}
		if p != Slack && json.Unmarshal(data, &reply) == nil {
			code, message := reply.ErrCode, reply.ErrMsg
			switch p {
			case Feishu:
				code, message = reply.Code, reply.Msg
			case Discord:
				if reply.ID != "" && response.StatusCode == http.StatusOK {
					return "", false
				}
				code, message = reply.Code, reply.Message
			case Telegram:
				if reply.OK != nil && *reply.OK && response.StatusCode == http.StatusOK {
					return "", false
				}
				code, message = reply.ErrorCode, reply.Description
			}
			if code != nil {
				if number, err := code.Int64(); err == nil {
					if number != 0 {
						reason := strings.TrimSpace(fmt.Sprintf("%s 返回 %d %s", p.label(), number, safeRobotError(h, message)))
						return reason, retryRobotCode(p, number)
					}
					if p != Discord && p != Telegram && response.StatusCode >= 200 && response.StatusCode < 300 {
						return "", false
					}
				}
			}
		}
	}
	if response.StatusCode < 200 || response.StatusCode >= 300 {
		if p == Slack && len(data) <= maxRobotReply {
			switch strings.TrimSpace(string(data)) {
			case "invalid_payload", "invalid_token", "no_active_hooks", "no_service", "action_prohibited", "channel_not_found", "channel_is_archived", "posting_to_general_channel_denied", "too_many_requests", "rollup_error", "user_not_found":
				return fmt.Sprintf("Slack 返回 HTTP %d（%s）", response.StatusCode, strings.TrimSpace(string(data))), false
			}
		}
		return fmt.Sprintf("%s返回 HTTP %d", p.label(), response.StatusCode), false
	}
	return p.label() + "没有确认收到消息", false
}

func retryRobotCode(p Provider, code int64) bool {
	switch p {
	case DingTalk:
		return code == -1 || code == 410100
	case Feishu:
		return code == 11232
	case WeCom:
		return code == -1 || code == 45009
	}
	return false
}

func safeRobotError(h Hook, message string) string {
	redact := func(value string) {
		if value != "" {
			message = strings.ReplaceAll(message, value, "[已隐藏]")
		}
	}
	redact(h.URL)
	redact(h.SigningSecret)
	if u, err := url.Parse(h.URL); err == nil {
		for _, key := range []string{"key", "access_token", "sign"} {
			redact(u.Query().Get(key))
		}
		if h.Kind() == Telegram {
			token := strings.TrimSuffix(strings.TrimPrefix(u.Path, "/bot"), "/sendMessage")
			redact(token)
		} else if h.Kind() != DingTalk && h.Kind() != WeCom {
			_, token, _ := strings.Cut(strings.TrimSuffix(u.Path, "/"), "/hook/")
			if token == "" {
				parts := strings.Split(strings.Trim(u.Path, "/"), "/")
				token = parts[len(parts)-1]
			}
			redact(token)
			redact(url.PathEscape(token))
		}
	}
	return limitText(message, 180)
}
