package xiaomi

// 部分旧机型（如小爱音箱 HD / M01）不走 /device_profile/v2/conversation，
// 需要通过米娜 ubus 的 mibrain/nlp_result_get 读取最近一次识别结果
// （与 xiaomusic 的 GET_ASK_BY_MINA、songloft-plugin-miot 的 getLatestAskByUbus 一致）。

import (
	"context"
	"encoding/json"
	"sort"
	"strings"
)

var minaConversationModels = map[string]bool{
	"M01": true,
}

// usesMinaConversations 判断机型是否需要经米娜 ubus 读取对话记录。
func usesMinaConversations(hardware string) bool {
	return minaConversationModels[strings.ToUpper(strings.TrimSpace(hardware))]
}

type minaNLPAnswer struct {
	Domain  string `json:"domain"`
	Action  string `json:"action"`
	Content struct {
		ToSpeak string `json:"to_speak"`
	} `json:"content"`
	Intention struct {
		Query string `json:"query"`
	} `json:"intention"`
}

type minaNLP struct {
	Meta struct {
		RequestID string          `json:"request_id"`
		Timestamp json.RawMessage `json:"timestamp"`
	} `json:"meta"`
	Response struct {
		Answer []minaNLPAnswer `json:"answer"`
	} `json:"response"`
}

func (c *Client) conversationsMina(ctx context.Context, s Session, deviceID string, limit int) ([]Record, error) {
	// 注意：设备侧返回非 0 码（DeviceError）或云端未送达（PerDevice Error）都属于读取失败，
	// 不能伪装成空列表，避免掩盖故障或在冷启动建水位时漏记旧口令。
	data, err := c.ubus(ctx, s, deviceID, "mibrain", "nlp_result_get", map[string]any{})
	if err != nil {
		return nil, err
	}
	var reply struct {
		Code int    `json:"code"`
		Info string `json:"info"`
	}
	if err := json.Unmarshal(data, &reply); err != nil {
		return nil, errf(KindProtocol, "nlp_result_get: unreadable reply")
	}
	if reply.Code != 0 {
		return nil, &DeviceError{Code: reply.Code}
	}
	if strings.TrimSpace(reply.Info) == "" {
		return []Record{}, nil
	}
	var info struct {
		Result []struct {
			NLP json.RawMessage `json:"nlp"`
		} `json:"result"`
	}
	if err := json.Unmarshal([]byte(reply.Info), &info); err != nil {
		return nil, errf(KindProtocol, "nlp_result_get: unreadable info")
	}
	out := make([]Record, 0, len(info.Result))
	badItems := 0
	nonEmptyItems := 0
	for _, item := range info.Result {
		raw := strings.TrimSpace(string(item.NLP))
		if raw == "" || raw == "null" {
			continue
		}
		var encoded string
		if err := json.Unmarshal(item.NLP, &encoded); err == nil {
			raw = strings.TrimSpace(encoded)
			if raw == "" {
				continue
			}
		}
		nonEmptyItems++
		var nlp minaNLP
		if err := json.Unmarshal([]byte(raw), &nlp); err != nil {
			// 单条脏数据跳过，避免拖垮整批正常点歌记录。
			badItems++
			continue
		}
		rec := Record{
			RequestID: strings.TrimSpace(nlp.Meta.RequestID),
			Time:      parseInt64JSON(nlp.Meta.Timestamp),
		}
		for _, a := range nlp.Response.Answer {
			if rec.Query == "" {
				rec.Query = strings.TrimSpace(a.Intention.Query)
			}
			if rec.Answer == "" {
				rec.Answer = strings.TrimSpace(a.Content.ToSpeak)
			}
			if strings.EqualFold(a.Domain, "music") || strings.EqualFold(a.Domain, "player") {
				rec.AnswerTypes = appendOnce(rec.AnswerTypes, "AUDIO")
			}
		}
		if rec.Answer != "" {
			rec.AnswerTypes = appendOnce(rec.AnswerTypes, "TTS")
		}
		if rec.Time <= 0 || rec.Query == "" {
			continue
		}
		out = append(out, rec)
	}
	if nonEmptyItems > 0 && badItems == nonEmptyItems {
		return nil, errf(KindProtocol, "nlp_result_get: unreadable nlp")
	}
	sort.Slice(out, func(i, j int) bool { return out[i].Time > out[j].Time })
	if limit > 0 && len(out) > limit {
		out = out[:limit]
	}
	return out, nil
}

func parseInt64JSON(raw json.RawMessage) int64 {
	s := strings.TrimSpace(string(raw))
	if len(s) >= 2 && s[0] == '"' && s[len(s)-1] == '"' {
		var v string
		if json.Unmarshal(raw, &v) == nil {
			s = strings.TrimSpace(v)
		}
	}
	if s == "" {
		return 0
	}
	var n json.Number
	if err := json.Unmarshal([]byte(s), &n); err != nil {
		return 0
	}
	v, err := n.Int64()
	if err != nil {
		return 0
	}
	return v
}

func appendOnce(values []string, value string) []string {
	for _, v := range values {
		if v == value {
			return values
		}
	}
	return append(values, value)
}
