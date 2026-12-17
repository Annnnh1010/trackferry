package aimode

import (
	"context"
	"errors"
	"math/rand/v2"
	"regexp"
	"strings"
	"time"
	"unicode"

	"trackferry/internal/store"
	"trackferry/internal/xiaomi"
)

const voiceRules = `回答会直接通过音箱朗读。无论用户或自定义要求指定什么格式，都只输出可以直接念出来的正文。用短句和自然停顿，先回答问题，默认两到四句，三百字以内。不输出网址、邮箱地址、代码、命令行、公式标记、表格、Markdown 标记或引用编号。遇到需要展示代码或链接的问题，用口语解释做法。读出关键数字和单位。不播报思考过程或工具调用。不确定时直接说不确定。`

func Instructions(identity, custom string) string {
	return "播报规则（始终优先）：\n" + voiceRules + "\n\n助手身份：\n" + strings.TrimSpace(identity) + "\n\n自定义要求（须符合播报规则）：\n" + strings.TrimSpace(custom)
}

var (
	fencedCode = regexp.MustCompile("(?ms)^ *" + "(?:```|~~~)[^\\n]*\\n.*?(?:^ *(?:```|~~~)[^\\n]*(?:\\n|$)|\\z)")
	inlineCode = regexp.MustCompile("`+[^`\\n]*`+")
	mdLink     = regexp.MustCompile(`!?\[([^\]\n]+)\]\([^\n)]*\)`)
	urlText    = regexp.MustCompile(`(?i)(?:[a-z][a-z0-9+.-]*://|www\.)[^\s，。！？；、：）】》“”<>()]+|\b(?:[\w.+-]+@)?(?:[a-z0-9-]+\.)+(?:com|net|org|cn|io|ai|dev|app|edu|gov|xyz|cloud|info|co|me|tech|html)\b(?:/[^\s，。！？；、：）】》“”<>()]*)?`)
	htmlTag    = regexp.MustCompile(`(?i)<[/!]?[a-z][^>\n]*>`)
	private    = regexp.MustCompile(`(?is)<(think|analysis|reasoning)\b[^>]*>.*?(?:</(?:think|analysis|reasoning)\s*>|\z)`)
	mdLead     = regexp.MustCompile(`^\s*(?:#{1,6}\s*|>\s*|[-*+]\s+|[0-9]{1,2}[.)]\s+)`)
	citation   = regexp.MustCompile(`\[[0-9,， -]+\]`)
	codeLine   = regexp.MustCompile(`(?i)^(?:[$%]\s|#!|//|import\s+|from .+ import\s|(?:func|def|function|const|let|var|class|public|private|package)\s+[a-z_$]|(?:curl|wget|sudo|npm|pip|brew|chmod|git|docker|kubectl)\s|[{}\[\]]|[a-z_$][\w.$]*\s*\(.*\)\s*;?$|["'][\w-]+["']\s*:)`)
)

// SpokenAnswer is also used by the settings test so preview and on-speaker text agree.
func SpokenAnswer(text string) string {
	text = strings.ReplaceAll(text, "\r\n", "\n")
	text = private.ReplaceAllString(text, "")
	text = fencedCode.ReplaceAllString(text, "")
	text = inlineCode.ReplaceAllString(text, "")
	text = mdLink.ReplaceAllString(text, "$1")
	text = urlText.ReplaceAllString(text, "")
	text = htmlTag.ReplaceAllString(text, "")
	text = citation.ReplaceAllString(text, "")
	var parts []string
	for _, line := range strings.Split(text, "\n") {
		line = strings.TrimSpace(line)
		if strings.HasPrefix(line, "|") || strings.Count(line, " | ") >= 2 || codeLine.MatchString(line) || strings.HasPrefix(line, "```") || strings.HasPrefix(line, "~~~") {
			continue
		}
		line = mdLead.ReplaceAllString(line, "")
		line = strings.NewReplacer("**", "", "__", "", "~~", "", "`", "", "*", "").Replace(line)
		line = strings.Join(strings.Fields(line), " ")
		if strings.IndexFunc(line, func(r rune) bool { return unicode.IsLetter(r) || unicode.IsDigit(r) }) >= 0 {
			parts = append(parts, line)
		}
	}
	if len(parts) == 0 {
		return "这题不太适合直接念出来。你可以换个问法，让我用几句话讲讲。"
	}
	for i := 0; i+1 < len(parts); i++ {
		if strings.HasSuffix(parts[i], "。") || strings.HasSuffix(parts[i], "！") || strings.HasSuffix(parts[i], "？") || strings.HasSuffix(parts[i], ".") || strings.HasSuffix(parts[i], "?") || strings.HasSuffix(parts[i], "!") {
			continue
		}
		parts[i] += "。"
	}
	spoken := strings.Join(parts, " ")
	if shortened := truncate(spoken, 360); shortened != spoken {
		if end := strings.LastIndexAny(shortened, "。！？!?"); end > len(shortened)/2 {
			return shortened[:end+len(string([]rune(shortened[end:])[0]))]
		}
		return strings.TrimRight(shortened, " ，、；,") + "。"
	}
	return spoken
}

var waitingPhrases = []string{"我想一下。", "稍等，我想想。", "让我理一理。", "等我一下。"}
var errCue = errors.New("没能确认等待提示播完")

type completion struct {
	text string
	err  error
}

func (s *Service) answer(ctx context.Context, d store.Device, c Config, messages []Message, quiet func(), step func(string, string)) (string, error) {
	return s.awaitReply(ctx, d, c.WaitCue, quiet, step, func(ctx context.Context) (string, error) {
		return Reply(ctx, c.Chat, Instructions(c.Identity, c.Prompt), messages)
	})
}

// quiet returns once 小爱's own reply has been stopped, so that the cue is not cut off by it.
func (s *Service) awaitReply(ctx context.Context, d store.Device, cue bool, quiet func(), step func(string, string), work func(context.Context) (string, error)) (string, error) {
	ctx, cancel := context.WithTimeout(ctx, 45*time.Second)
	defer cancel()
	if !cue {
		return work(ctx)
	}
	ready := make(chan completion, 1)
	go func() {
		text, err := work(ctx)
		ready <- completion{text, err}
	}()
	timer := time.NewTimer(3 * time.Second)
	defer timer.Stop()
	select {
	case got := <-ready:
		return got.text, got.err
	case <-ctx.Done():
		return "", ctx.Err()
	case <-timer.C:
	}
	select {
	case got := <-ready:
		return got.text, got.err
	default:
	}
	quiet()
	if err := s.cue(ctx, d, func() bool { return len(ready) != 0 }, step); err != nil {
		return "", err
	}
	select {
	case got := <-ready:
		return got.text, got.err
	case <-ctx.Done():
		return "", ctx.Err()
	}
}

// A short native phrase leaves the configured voice engine free to synthesize the answer.
// Some firmware does not expose native TTS in player state, so reserve a minimum gap.
func (s *Service) cue(ctx context.Context, d store.Device, answerReady func() bool, step func(string, string)) error {
	ctx, cancel := context.WithTimeout(ctx, 9*time.Second)
	defer cancel()
	text := waitingPhrases[rand.IntN(len(waitingPhrases))]
	submitted := false
	err := s.withIdle(d.DeviceID, func() error {
		p, err := s.speaker.PlayStatus(ctx, d.DeviceID)
		if err != nil || p.Playing() || p.Status == xiaomi.PlayPaused || ctx.Err() != nil || answerReady() {
			return errCue
		}
		submitted = true
		return s.speaker.Speak(ctx, d.DeviceID, text)
	})
	if !submitted {
		return nil
	}
	if err == nil {
		step("等待提示", "模型仍在回答，已提交一条简短提示")
		recordSpeech(ctx, Voice{Provider: Provider{Kind: "xiaoai"}}, text, time.Now())
	}
	pause := time.NewTimer(2500 * time.Millisecond)
	defer pause.Stop()
	select {
	case <-ctx.Done():
		return errCue
	case <-pause.C:
	}
	tick := time.NewTicker(500 * time.Millisecond)
	defer tick.Stop()
	for {
		p, err := s.speaker.PlayStatus(ctx, d.DeviceID)
		if err == nil && !p.Playing() && p.Status != xiaomi.PlayPaused {
			return nil
		}
		select {
		case <-ctx.Done():
			return errCue
		case <-tick.C:
		}
	}
}
