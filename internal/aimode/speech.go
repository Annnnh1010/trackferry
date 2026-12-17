package aimode

import (
	"bufio"
	"bytes"
	"context"
	"encoding/hex"
	"encoding/json"
	"encoding/xml"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
)

const audioLimit = 8 << 20

type Audio struct {
	Data   []byte
	Format string
}

func validVoice(kind string) bool {
	switch kind {
	case "xiaoai", "speech", "mimo", "azure", "volc", "minimax":
		return true
	}
	return false
}

func Synthesize(ctx context.Context, v Voice, text string) (Audio, error) {
	if !validVoice(v.Kind) || v.Kind == "xiaoai" {
		return Audio{}, errors.New("请在音箱上试听小爱原声")
	}
	if v.Model == "" && v.Kind != "azure" {
		return Audio{}, errors.New("请填入语音模型")
	}
	if v.Voice == "" {
		return Audio{}, errors.New("请先指定音色")
	}
	path := "/audio/speech"
	var data any = map[string]string{"model": v.Model, "voice": v.Voice, "input": text, "response_format": "mp3"}
	switch v.Kind {
	case "mimo":
		path = "/chat/completions"
		messages := []Message{}
		if v.Style != "" {
			messages = append(messages, Message{"user", v.Style})
		}
		messages = append(messages, Message{"assistant", text})
		data = map[string]any{"model": v.Model, "messages": messages, "audio": map[string]string{"voice": v.Voice, "format": "mp3"}, "stream": false}
	case "azure":
		path = ""
		var ssml bytes.Buffer
		ssml.WriteString(`<speak version="1.0" xmlns="http://www.w3.org/2001/10/synthesis" xml:lang="zh-CN"><voice name="`)
		xml.EscapeText(&ssml, []byte(v.Voice))
		ssml.WriteString(`">`)
		xml.EscapeText(&ssml, []byte(text))
		ssml.WriteString(`</voice></speak>`)
		data = ssml.String()
	case "volc":
		path = "/text-to-speech/" + url.PathEscape(v.Voice) + "/streaming"
		data = map[string]any{"model_id": v.Model, "text": text, "output_format": map[string]any{"format": "mp3", "sample_rate": 24000, "bit_rate": 64000}}
	case "minimax":
		path = "/t2a_v2"
		data = map[string]any{"model": v.Model, "text": text, "stream": false, "output_format": "hex", "voice_setting": map[string]string{"voice_id": v.Voice}, "audio_setting": map[string]any{"format": "mp3", "sample_rate": 24000, "channel": 1}}
	}
	resp, err := call(ctx, v.Provider, http.MethodPost, path, data)
	if err != nil {
		return Audio{}, err
	}
	var raw []byte
	switch v.Kind {
	case "mimo":
		var answer struct {
			Choices []struct {
				Message struct{ Audio struct{ Data []byte } }
			}
		}
		if err = decode(resp, 12<<20, &answer); err == nil && len(answer.Choices) > 0 {
			raw = answer.Choices[0].Message.Audio.Data
		}
	case "volc":
		raw, err = volcAudio(resp.Body)
	case "minimax":
		var answer struct {
			Data struct{ Audio string }
			Base struct {
				Code int `json:"status_code"`
			} `json:"base_resp"`
		}
		if err = decode(resp, 18<<20, &answer); err == nil {
			if answer.Base.Code != 0 {
				return Audio{}, fmt.Errorf("MiniMax 合成失败（%d）", answer.Base.Code)
			}
			raw, err = hex.DecodeString(answer.Data.Audio)
		}
	default:
		defer resp.Body.Close()
		raw, err = io.ReadAll(io.LimitReader(resp.Body, audioLimit+1))
	}
	if err != nil {
		return Audio{}, errors.New("没有完整收到语音音频")
	}
	return audio(raw)
}

func audio(data []byte) (Audio, error) {
	if len(data) < 12 || len(data) > audioLimit {
		return Audio{}, errors.New("语音服务没有返回有效音频，或音频过长")
	}
	switch {
	case string(data[:4]) == "RIFF" && string(data[8:12]) == "WAVE":
		return Audio{data, "wav"}, nil
	case string(data[:3]) == "ID3" || data[0] == 0xff && data[1]&0xe0 == 0xe0:
		return Audio{data, "mp3"}, nil
	default:
		return Audio{}, errors.New("语音服务没有返回 MP3 或 WAV 音频")
	}
}

func volcAudio(body io.ReadCloser) ([]byte, error) {
	defer body.Close()
	scan := bufio.NewScanner(io.LimitReader(body, 16<<20))
	scan.Buffer(make([]byte, 4096), 2<<20)
	var data []byte
	for scan.Scan() {
		if len(bytes.TrimSpace(scan.Bytes())) == 0 {
			continue
		}
		var event struct {
			Event string
			Audio []byte
		}
		if err := json.Unmarshal(scan.Bytes(), &event); err != nil {
			return nil, err
		}
		switch event.Event {
		case "error":
			return nil, errors.New("豆包语音合成失败")
		case "final":
			return data, nil
		case "audio":
			data = append(data, event.Audio...)
			if len(data) > audioLimit {
				return nil, errors.New("音频过长")
			}
		}
	}
	return nil, errors.New("豆包语音响应提前结束")
}
