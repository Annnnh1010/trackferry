package aimode

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"slices"
	"strings"
	"time"
)

type Message struct {
	Role    string `json:"role"`
	Content string `json:"content"`
}

type providerHTTPError struct{ code int }

func (e *providerHTTPError) Error() string { return fmt.Sprintf("服务返回 HTTP %d", e.code) }

var providerClient = &http.Client{Timeout: 45 * time.Second, CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }}

func validChat(kind string) bool {
	return slices.Contains([]string{"chat", "responses", "claude", "gemini", "ollama", "mimo-chat"}, kind)
}

func call(ctx context.Context, p Provider, method, path string, data any) (*http.Response, error) {
	u, err := p.endpoint()
	if err != nil {
		return nil, err
	}
	var body io.Reader
	if data != nil {
		raw, err := json.Marshal(data)
		if err != nil {
			return nil, err
		}
		body = bytes.NewReader(raw)
	}
	req, err := http.NewRequestWithContext(ctx, method, u.String()+path, body)
	if err != nil {
		return nil, errors.New("服务请求地址无效")
	}
	req.Header.Set("Content-Type", "application/json")
	switch p.Kind {
	case "claude":
		req.Header.Set("x-api-key", p.Key)
		req.Header.Set("anthropic-version", "2023-06-01")
	case "gemini":
		req.Header.Set("x-goog-api-key", p.Key)
	case "mimo", "mimo-chat":
		req.Header.Set("api-key", p.Key)
	case "volc":
		req.Header.Set("X-Api-Key", p.Key)
	case "azure":
		req.Header.Set("Ocp-Apim-Subscription-Key", p.Key)
		req.Header.Set("X-Microsoft-OutputFormat", "audio-24khz-96kbitrate-mono-mp3")
		req.Header.Set("Content-Type", "application/ssml+xml")
		if text, ok := data.(string); ok {
			req.Body = io.NopCloser(strings.NewReader(text))
			req.ContentLength = int64(len(text))
		}
	default:
		if p.Key != "" {
			req.Header.Set("Authorization", "Bearer "+p.Key)
		}
	}
	resp, err := providerClient.Do(req)
	if err != nil {
		if ctx.Err() != nil {
			return nil, ctx.Err()
		}
		return nil, errors.New("无法连接服务，请确认地址和 NAS 网络")
	}
	if resp.StatusCode >= 200 && resp.StatusCode < 300 {
		return resp, nil
	}
	resp.Body.Close()
	switch resp.StatusCode {
	case 401, 403:
		return nil, errors.New("服务拒绝访问，请检查 API 密钥和权限")
	case 404:
		return nil, errors.New("服务接口或模型不存在，请核对地址、协议和模型 ID")
	case 429:
		return nil, errors.New("服务达到调用频率或额度限制")
	default:
		return nil, &providerHTTPError{code: resp.StatusCode}
	}
}

func decode(resp *http.Response, limit int64, value any) error {
	defer resp.Body.Close()
	if err := json.NewDecoder(io.LimitReader(resp.Body, limit)).Decode(value); err != nil {
		return errors.New("服务返回了无法读取的数据")
	}
	return nil
}

func Models(ctx context.Context, p Provider) ([]string, error) {
	if !validChat(p.Kind) {
		return nil, errors.New("不支持此模型协议")
	}
	path := "/models"
	if p.Kind == "ollama" {
		path = "/api/tags"
	}
	var ids []string
	for range 8 {
		resp, err := call(ctx, p, http.MethodGet, path, nil)
		if err != nil {
			return nil, err
		}
		var list struct {
			Data   []struct{ ID string } `json:"data"`
			Models []struct {
				Name      string
				Supported []string `json:"supportedGenerationMethods"`
			} `json:"models"`
			Next string `json:"nextPageToken"`
			More bool   `json:"has_more"`
			Last string `json:"last_id"`
		}
		if err := decode(resp, 4<<20, &list); err != nil {
			return nil, err
		}
		for _, m := range list.Data {
			if m.ID != "" {
				ids = append(ids, m.ID)
			}
		}
		for _, m := range list.Models {
			if m.Name != "" && (p.Kind != "gemini" || slices.Contains(m.Supported, "generateContent")) {
				ids = append(ids, strings.TrimPrefix(m.Name, "models/"))
			}
		}
		switch {
		case p.Kind == "gemini" && list.Next != "":
			path = "/models?pageToken=" + url.QueryEscape(list.Next)
		case p.Kind == "claude" && list.More && list.Last != "":
			path = "/models?after_id=" + url.QueryEscape(list.Last)
		default:
			goto listed
		}
	}
listed:
	if len(ids) == 0 {
		return nil, errors.New("服务没有返回可选模型，可以手填模型 ID")
	}
	slices.Sort(ids)
	return slices.Compact(ids), nil
}

func Reply(ctx context.Context, p Provider, prompt string, messages []Message) (string, error) {
	answer, err := askModel(ctx, p, prompt, messages, false)
	if err != nil {
		return "", err
	}
	return SpokenAnswer(answer.text), nil
}

type modelAnswer struct {
	text  string
	calls []musicCall
}

type musicCall struct {
	Name string          `json:"name"`
	Args json.RawMessage `json:"arguments"`
}

type modelFunction struct {
	Name      string
	Arguments json.RawMessage
}

func askModel(ctx context.Context, p Provider, prompt string, messages []Message, music bool) (answer modelAnswer, failure error) {
	if sink, ok := ctx.Value(traceKey{}).(traceSink); ok && sink.model != nil {
		start := time.Now()
		defer func() {
			trace := ModelTrace{Protocol: p.Kind, Model: p.Model, ToolMode: music, MS: time.Since(start).Milliseconds(), Text: truncate(private.ReplaceAllString(answer.text, ""), 24000)}
			for _, call := range answer.calls[:min(len(answer.calls), 5)] {
				if parsed, err := parseMusicCall(call); err == nil {
					trace.Calls = append(trace.Calls, parsed)
				}
			}
			if failure != nil {
				trace.Error = truncate(failure.Error(), 400)
			}
			sink.model(trace)
		}()
	}
	if !validChat(p.Kind) || p.Model == "" {
		return modelAnswer{}, errors.New("请先选择语言模型")
	}
	all := append([]Message{{Role: "system", Content: prompt}}, messages...)
	path := "/chat/completions"
	payload := map[string]any{"model": p.Model, "messages": all, "stream": false}
	switch p.Kind {
	case "responses":
		path, payload = "/responses", map[string]any{"model": p.Model, "instructions": prompt, "input": messages, "max_output_tokens": 1800, "store": false}
	case "claude":
		path, payload = "/messages", map[string]any{"model": p.Model, "system": prompt, "messages": messages, "max_tokens": 600}
	case "gemini":
		path = "/models/" + url.PathEscape(strings.TrimPrefix(p.Model, "models/")) + ":generateContent"
		type part struct {
			Text string `json:"text"`
		}
		type content struct {
			Role  string `json:"role,omitempty"`
			Parts []part `json:"parts"`
		}
		contents := make([]content, 0, len(messages))
		for _, m := range messages {
			role := m.Role
			if role == "assistant" {
				role = "model"
			}
			contents = append(contents, content{role, []part{{m.Content}}})
		}
		payload = map[string]any{"contents": contents, "systemInstruction": content{Parts: []part{{prompt}}}, "generationConfig": map[string]int{"maxOutputTokens": 1800}}
	case "ollama":
		path = "/api/chat"
	}
	if music {
		payload["tools"] = musicTools(p.Kind)
	}
	resp, err := call(ctx, p, http.MethodPost, path, payload)
	if err != nil {
		return modelAnswer{}, err
	}
	type message struct {
		Content string
		Tools   []struct{ Function modelFunction } `json:"tool_calls"`
	}
	var result struct {
		Choices []struct{ Message message }
		Message message
		Content []struct {
			Type, Text, Name string
			Input            json.RawMessage
		}
		Output []struct {
			Type, Name string
			Arguments  json.RawMessage
			Content    []struct{ Type, Text string }
		}
		Candidates []struct {
			Content struct {
				Parts []struct {
					Text         string
					Thought      bool
					FunctionCall struct {
						Name string
						Args json.RawMessage
					} `json:"functionCall"`
				}
			}
		}
	}
	if err := decode(resp, 4<<20, &result); err != nil {
		return modelAnswer{}, err
	}
	var found modelAnswer
	var text strings.Builder
	add := func(name string, args json.RawMessage) {
		if music && name != "" {
			found.calls = append(found.calls, musicCall{name, args})
		}
	}
	switch p.Kind {
	case "chat", "mimo-chat":
		if len(result.Choices) > 0 {
			m := result.Choices[0].Message
			text.WriteString(m.Content)
			for _, t := range m.Tools {
				add(t.Function.Name, t.Function.Arguments)
			}
		}
	case "ollama":
		text.WriteString(result.Message.Content)
		for _, t := range result.Message.Tools {
			add(t.Function.Name, t.Function.Arguments)
		}
	case "claude":
		for _, block := range result.Content {
			if block.Type == "text" {
				text.WriteString(block.Text)
			} else if block.Type == "tool_use" {
				add(block.Name, block.Input)
			}
		}
	case "responses":
		for _, item := range result.Output {
			if item.Type == "function_call" {
				add(item.Name, item.Arguments)
			}
			if item.Type == "message" {
				for _, block := range item.Content {
					if block.Type == "output_text" {
						text.WriteString(block.Text)
					}
				}
			}
		}
	case "gemini":
		if len(result.Candidates) > 0 {
			for _, part := range result.Candidates[0].Content.Parts {
				if !part.Thought {
					text.WriteString(part.Text)
					add(part.FunctionCall.Name, part.FunctionCall.Args)
				}
			}
		}
	}
	found.text = strings.TrimSpace(text.String())
	if found.text == "" && len(found.calls) == 0 {
		return modelAnswer{}, errors.New("模型没有返回可用的内容")
	}
	return found, nil
}

func truncate(s string, n int) string {
	for i := range s {
		if n == 0 {
			return strings.TrimSpace(s[:i])
		}
		n--
	}
	return s
}
