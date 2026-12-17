package hooks

import (
	"errors"
	"fmt"
	"regexp"
	"slices"
	"strconv"
	"strings"
)

var templateToken = regexp.MustCompile(`\{\{\s*([a-z_]+)\s*\}\}`)

var songFields = []string{"title", "artist", "album", "device", "list", "source"}

func TemplateFields(event string) []string {
	common := []string{"event", "at"}
	switch event {
	case SongStarted, SongFinished, SongPlayed:
		return append(common, songFields...)
	case SongFailed:
		return append(append(common, songFields...), "reason")
	case SongMissing:
		return append(common, "title", "artist", "list", "device", "said", "reason")
	case Command:
		return append(common, "device", "said", "title", "artist", "list", "source", "decision", "reason")
	case ListSynced:
		return append(common, "list", "source", "total", "library", "online", "missing")
	case ListSyncFailed:
		return append(common, "list", "source", "reason")
	}
	return nil
}

func checkTemplates(templates map[string]string) error {
	total := 0
	for event, value := range templates {
		if err := checkTemplate(event, value); err != nil {
			return err
		}
		total += len(value)
	}
	if total > 9000 {
		return errors.New("自定义消息总长度超过限制")
	}
	return nil
}

func checkTemplate(event, value string) error {
	fields := TemplateFields(event)
	if fields == nil {
		return errors.New("请选择可用的事件")
	}
	if len([]rune(value)) > 500 {
		return errors.New("每条自定义消息最多 500 字")
	}
	for _, match := range templateToken.FindAllStringSubmatch(value, -1) {
		if !slices.Contains(fields, match[1]) {
			return fmt.Errorf("%s 不支持变量 %s", event, match[1])
		}
	}
	remaining := templateToken.ReplaceAllString(value, "")
	if strings.Contains(remaining, "{{") || strings.Contains(remaining, "}}") {
		return errors.New("变量格式为 {{变量名}}，可以点击下方变量插入")
	}
	return nil
}

func renderTemplate(template, event, at string, data map[string]any) string {
	return strings.TrimSpace(templateToken.ReplaceAllStringFunc(template, func(token string) string {
		name := templateToken.FindStringSubmatch(token)[1]
		switch name {
		case "event":
			return event
		case "at":
			return at
		}
		switch value := data[name].(type) {
		case string:
			return limitText(value, 150)
		case float64:
			return strconv.FormatFloat(value, 'f', -1, 64)
		}
		return ""
	}))
}

func Preview(event, keyword, template string) (string, error) {
	if err := checkTemplate(event, template); err != nil {
		return "", err
	}
	return robotMessage(body(event, sampleEvent(event)), limitText(keyword, 40), map[string]string{event: template}), nil
}

func sampleEvent(event string) map[string]any {
	data := map[string]any{
		"title": "晴天", "artist": "周杰伦", "album": "叶惠美", "device": "客厅音箱", "list": "周末歌单",
		"source": "library", "said": "放一首晴天", "reason": "音箱没有拉取音频", "decision": "takeover",
	}
	if event == ListSynced || event == ListSyncFailed {
		data = map[string]any{"list": "周末歌单", "source": "netease", "total": 24, "library": 16, "online": 6, "missing": 2, "reason": "网易云暂时连接不上"}
	}
	return data
}
