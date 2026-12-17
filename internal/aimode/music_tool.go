package aimode

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"strings"
)

const lookupName = "lookup_tracks"
const lookupDescription = "根据用户的线索推断实际歌名和歌手，交给 TrackFerry 查询曲库和可播性。此工具只查歌，不会播放。"
const musicInstructions = `
TrackFerry.skill：听者要找歌、放歌、推荐、排下一首，或在补充找歌线索时，调用 lookup_tracks。直接根据记得的歌词、发音错误、场景、歌手或 MV 主动推断最多三首歌；参数给真实的候选歌名和歌手。不要把歌词或描述原样当成歌名。用户明确说了特定版本才在 version 里填该要求，例如 原唱 或 现场。没有可信猜测可以给空候选，并在 question 写一句能缩小范围的问题。听者说把已找到的歌改到另一个设备时，沿用上轮曲目。destination 只能摘录本轮说出的设备名，例如 客厅电视；没提则留空。搜索、播放、推荐的判断只是一种意图建议。应用会根据用户原话和实际曲库结果决定后续行为。普通知识问答直接回答。不要宣称已经找到、排队或播放，只有应用能报告结果。`

func musicTools(protocol string) any {
	stringField := func(description string) map[string]any {
		return map[string]any{"type": "string", "description": description}
	}
	candidate := map[string]any{"type": "object", "properties": map[string]any{
		"title": stringField("可能的实际歌名"), "artist": stringField("可能的歌手；不知道可以不写"), "version": stringField("用户明确要的版本；没有可以不写"),
	}, "required": []string{"title"}}
	params := map[string]any{"type": "object", "properties": map[string]any{
		"intent":      map[string]any{"type": "string", "enum": []string{"find", "play", "next", "recommend"}},
		"candidates":  map[string]any{"type": "array", "items": candidate, "maxItems": 3},
		"destination": stringField("用户这轮说出的设备别名或设备类型"), "question": stringField("没有足够线索时的一句追问"),
	}, "required": []string{"intent", "candidates"}}
	function := map[string]any{"name": lookupName, "description": lookupDescription, "parameters": params}
	switch protocol {
	case "responses":
		function["type"] = "function"
		function["strict"] = false
		return []any{function}
	case "claude":
		return []any{map[string]any{"name": lookupName, "description": lookupDescription, "input_schema": params}}
	case "gemini":
		return []any{map[string]any{"functionDeclarations": []any{function}}}
	default:
		return []any{map[string]any{"type": "function", "function": function}}
	}
}

type songGuess struct {
	Title   string `json:"title"`
	Artist  string `json:"artist,omitempty"`
	Version string `json:"version,omitempty"`
}

type musicRequest struct {
	Intent      string      `json:"intent"`
	Candidates  []songGuess `json:"candidates"`
	Destination string      `json:"destination,omitempty"`
	Question    string      `json:"question,omitempty"`
}

func parseMusicCall(call musicCall) (musicRequest, error) {
	var q musicRequest
	if call.Name != lookupName || len(call.Args) > 8000 {
		return q, errors.New("不支持该音乐工具")
	}
	raw := call.Args
	if len(raw) > 0 && raw[0] == '"' {
		var text string
		if err := json.Unmarshal(raw, &text); err != nil {
			return q, err
		}
		raw = []byte(text)
	}
	reader := json.NewDecoder(bytes.NewReader(raw))
	reader.DisallowUnknownFields()
	if err := reader.Decode(&q); err != nil || reader.Decode(new(any)) != io.EOF {
		return q, errors.New("模型返回了无效的找歌参数")
	}
	switch q.Intent {
	case "find", "play", "next", "recommend":
	default:
		return q, errors.New("模型返回了未知的找歌意图")
	}
	if q.Candidates == nil || len(q.Candidates) > 3 || len(q.Destination) > 180 || len(q.Question) > 300 {
		return q, errors.New("模型返回的找歌参数超出限制")
	}
	for i := range q.Candidates {
		g := &q.Candidates[i]
		g.Title, g.Artist, g.Version = strings.TrimSpace(g.Title), strings.TrimSpace(g.Artist), strings.TrimSpace(g.Version)
		if g.Title == "" || len(g.Title) > 300 || len(g.Artist) > 240 || len(g.Version) > 120 {
			return q, errors.New("模型返回了无效的歌曲身份")
		}
	}
	return q, nil
}

const textTool = `
当前模型使用文本工具格式。遇到音乐任务时只返回一个 JSON 对象，格式为 {"name":"lookup_tracks","arguments":{"intent":"find","candidates":[{"title":"实际歌名","artist":"歌手","version":""}],"destination":"","question":""}}。意图可为 find、play、next、recommend；允许 candidates 为空数组。其它问答返回口语正文。`

func requestMusic(ctx context.Context, p Provider, prompt string, messages []Message, expectTool bool) (modelAnswer, error) {
	prompt += musicInstructions
	got, err := askModel(ctx, p, prompt, messages, true)
	var status *providerHTTPError
	notSupported := errors.As(err, &status) && (status.code == 400 || status.code == 422 || status.code == 501)
	ignored := err == nil && expectTool && len(got.calls) == 0 && !strings.HasPrefix(got.text, "{") && !strings.HasPrefix(got.text, "```")
	if (notSupported || ignored) && ctx.Err() == nil {
		got, err = askModel(ctx, p, prompt+textTool, messages, false)
	}
	if err != nil || len(got.calls) > 0 {
		return got, err
	}
	// Compatible gateways may serialize a tool call in the text channel.
	text := strings.TrimSpace(got.text)
	if strings.HasPrefix(text, "```") {
		_, text, _ = strings.Cut(text, "\n")
		text = strings.TrimSpace(strings.TrimSuffix(strings.TrimSpace(text), "```"))
	}
	if strings.HasPrefix(text, "{") {
		var call musicCall
		if err := json.Unmarshal([]byte(text), &call); err != nil || call.Name == "" {
			return modelAnswer{}, fmt.Errorf("模型未返回可用的找歌调用")
		}
		return modelAnswer{calls: []musicCall{call}}, nil
	}
	return got, nil
}
