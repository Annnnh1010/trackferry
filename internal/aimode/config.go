package aimode

import (
	"encoding/json"
	"errors"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"unicode/utf8"
)

type Provider struct {
	Kind   string `json:"kind"`
	URL    string `json:"url"`
	Model  string `json:"model"`
	Key    string `json:"key,omitempty"`
	HasKey bool   `json:"has_key,omitempty"`
}

type Voice struct {
	Provider
	Voice string `json:"voice"`
	Style string `json:"style"`
}

type DevicePrefs struct {
	ID         string `json:"id"`
	Continuous bool   `json:"continuous"`
}

type Config struct {
	Enabled  bool          `json:"enabled"`
	Phrase   string        `json:"phrase"`
	Identity string        `json:"identity"`
	Prompt   string        `json:"prompt"`
	WaitCue  bool          `json:"wait_cue"`
	Music    bool          `json:"music_skill"`
	Chat     Provider      `json:"chat"`
	Speech   Voice         `json:"speech"`
	Fallback string        `json:"fallback"`
	Devices  []DevicePrefs `json:"devices"`
}

func defaults() Config {
	return Config{
		Phrase: "超级变化形态", Identity: "你是 TrackFerry 的家庭语音助手。",
		Prompt: "先给结论，再用一两句自然口语解释。用用户提问时的语言，避免每轮都打招呼。", WaitCue: true, Music: true,
		Chat: Provider{Kind: "responses", URL: "https://api.openai.com/v1"}, Speech: Voice{Provider: Provider{Kind: "xiaoai"}}, Devices: []DevicePrefs{},
	}
}

func (c Config) public() Config {
	for _, p := range []*Provider{&c.Chat, &c.Speech.Provider} {
		p.HasKey = p.Key != ""
		p.Key = ""
	}
	return c
}

// Preserve a saved credential only for the unchanged destination and protocol.
func (p Provider) withKey(old Provider) Provider {
	p.URL = strings.TrimRight(strings.TrimSpace(p.URL), "/")
	p.Model = strings.TrimSpace(p.Model)
	if p.Key == "" && p.HasKey && p.Kind == old.Kind && p.URL == old.URL {
		p.Key = old.Key
	}
	p.Key = strings.TrimSpace(p.Key)
	p.HasKey = false
	return p
}

func (p Provider) endpoint() (*url.URL, error) {
	u, err := url.Parse(p.URL)
	if err != nil || (u.Scheme != "http" && u.Scheme != "https") || u.Hostname() == "" || u.User != nil || u.Fragment != "" || u.RawQuery != "" {
		return nil, errors.New("请输入完整的 HTTP 或 HTTPS 服务地址，地址中不要含账号和查询参数")
	}
	return u, nil
}

func writeConfig(path string, c Config) error {
	data, err := json.MarshalIndent(c, "", "  ")
	if err != nil {
		return err
	}
	f, err := os.CreateTemp(filepath.Dir(path), ".ai-mode-*")
	if err != nil {
		return err
	}
	defer os.Remove(f.Name())
	_, err = f.Write(data)
	closeErr := f.Close()
	if err != nil {
		return err
	}
	if closeErr != nil {
		return closeErr
	}
	return os.Rename(f.Name(), path)
}

func (c Config) validate() error {
	normalized := phrase(c.Phrase)
	if n := utf8.RuneCountInString(normalized); n < 3 || n > 30 || isExit(normalized) {
		return errors.New("进入口令需要 3 至 30 个字，且与退出口令不同")
	}
	if utf8.RuneCountInString(c.Identity) > 200 || len(c.Prompt) > 6000 || len(c.Devices) > 32 {
		return errors.New("提示词或配置的音箱数量超出上限")
	}
	if !validChat(c.Chat.Kind) || !validVoice(c.Speech.Kind) {
		return errors.New("模型或声音服务类型不受支持")
	}
	if c.Fallback != "" && c.Fallback != "xiaoai" {
		return errors.New("备用播报路径不受支持")
	}
	if !c.Enabled {
		return nil
	}
	if len(c.Devices) == 0 {
		return errors.New("请至少选一台音箱")
	}
	if c.Chat.Model == "" {
		return errors.New("请选择或填写语言模型")
	}
	if _, err := c.Chat.endpoint(); err != nil {
		return err
	}
	if c.Speech.Kind != "xiaoai" {
		if _, err := c.Speech.endpoint(); err != nil {
			return err
		}
		if c.Speech.Model == "" && c.Speech.Kind != "azure" {
			return errors.New("请填写语音模型")
		}
	}
	return nil
}
