package hooks

import (
	"bytes"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"slices"
	"strings"
)

const MaxJSONTemplateBytes = 4096

const maxJSONDeliveryBytes = 64 << 10

func JSONTemplateFields(event string) []string {
	fields := TemplateFields(event)
	if fields == nil {
		return nil
	}
	fields = append(fields, "message", "data")
	switch event {
	case SongStarted, SongFinished, SongFailed, SongPlayed:
		fields = append(fields, "from")
	case Command:
		fields = append(fields, "intent", "note")
	case ListSynced, ListSyncFailed:
		fields = append(fields, "id")
	}
	return fields
}

func sampleJSONBody(event string) []byte {
	data := sampleEvent(event)
	switch event {
	case SongStarted, SongFinished, SongFailed, SongPlayed:
		data["from"] = "library"
	case Command:
		data["intent"] = map[string]any{"kind": "song", "title": "晴天"}
		data["note"] = ""
	case ListSynced, ListSyncFailed:
		data["id"] = "mirror:123"
	}
	fields := JSONTemplateFields(event)
	for name := range data {
		if !slices.Contains(fields, name) {
			delete(data, name)
		}
	}
	return body(event, data)
}

func PreviewJSON(event, template string) (string, error) {
	if JSONTemplateFields(event) == nil {
		return "", errors.New("请选择可用的事件")
	}
	if len(template) > MaxJSONTemplateBytes {
		return "", jsonTemplateTooLong()
	}
	raw := sampleJSONBody(event)
	if strings.TrimSpace(template) != "" {
		rendered, err := renderJSONTemplate(event, template, raw)
		return string(rendered), err
	}
	var pretty bytes.Buffer
	if err := json.Indent(&pretty, raw, "", "  "); err != nil {
		return "", err
	}
	return pretty.String(), nil
}

func renderJSONTemplate(event, template string, raw []byte) ([]byte, error) {
	if len(template) > MaxJSONTemplateBytes {
		return nil, jsonTemplateTooLong()
	}
	var value any
	if err := decodeJSONValue(strings.NewReader(template), &value); err != nil {
		return nil, fmt.Errorf("JSON 格式有误：%v", err)
	}
	var eventBody struct {
		Event string         `json:"event"`
		At    string         `json:"at"`
		Data  map[string]any `json:"data"`
	}
	if err := decodeJSONValue(bytes.NewReader(raw), &eventBody); err != nil {
		return nil, errors.New("事件数据无效，无法生成 JSON")
	}
	fields := JSONTemplateFields(event)
	resolve := func(name string) (any, error) {
		if !slices.Contains(fields, name) {
			return nil, fmt.Errorf("%s 不支持变量 %s", event, name)
		}
		switch name {
		case "event":
			return eventBody.Event, nil
		case "at":
			return eventBody.At, nil
		case "message":
			return strings.Join(eventLines(eventBody.Event, eventBody.Data), "\n"), nil
		case "data":
			return eventBody.Data, nil
		}
		return eventBody.Data[name], nil
	}
	value, err := expandJSONValue(value, resolve)
	if err != nil {
		return nil, err
	}
	data, err := json.MarshalIndent(value, "", "  ")
	if err != nil {
		return nil, err
	}
	if len(data) > maxJSONDeliveryBytes {
		return nil, errors.New("渲染后的 JSON 超过 64 KiB")
	}
	return data, nil
}

func jsonTemplateTooLong() error {
	return fmt.Errorf("每个 JSON 模板最多 %d 字节", MaxJSONTemplateBytes)
}

func decodeJSONValue(reader io.Reader, target any) error {
	decoder := json.NewDecoder(reader)
	decoder.UseNumber()
	if err := decoder.Decode(target); err != nil {
		return err
	}
	if err := decoder.Decode(new(any)); err != io.EOF {
		return errors.New("只允许一个 JSON 值")
	}
	return nil
}

func expandJSONValue(value any, resolve func(string) (any, error)) (any, error) {
	switch node := value.(type) {
	case map[string]any:
		for key, item := range node {
			if templateToken.MatchString(key) {
				return nil, errors.New("请把变量放在 JSON 字段值中")
			}
			expanded, err := expandJSONValue(item, resolve)
			if err != nil {
				return nil, err
			}
			node[key] = expanded
		}
	case []any:
		for index, item := range node {
			expanded, err := expandJSONValue(item, resolve)
			if err != nil {
				return nil, err
			}
			node[index] = expanded
		}
	case string:
		match := templateToken.FindStringSubmatch(node)
		if match != nil && match[0] == node {
			return resolve(match[1])
		}
		if strings.Contains(templateToken.ReplaceAllString(node, ""), "{{") {
			return nil, errors.New("变量格式为 {{变量名}}，可以从编辑器下方插入")
		}
		var substitutionError error
		expanded := templateToken.ReplaceAllStringFunc(node, func(token string) string {
			replacement, err := resolve(templateToken.FindStringSubmatch(token)[1])
			if err != nil {
				substitutionError = err
				return ""
			}
			switch item := replacement.(type) {
			case nil:
				return ""
			case string:
				return item
			}
			data, err := json.Marshal(replacement)
			if err != nil {
				substitutionError = err
			}
			return string(data)
		})
		return expanded, substitutionError
	}
	return value, nil
}
