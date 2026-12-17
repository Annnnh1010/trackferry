package aimode

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"slices"
	"strings"
	"sync"
	"time"
	"unicode"
	"unicode/utf8"

	"trackferry/internal/store"
	"trackferry/internal/stream"
	"trackferry/internal/takeover"
	"trackferry/internal/xiaomi"
)

type Speaker interface {
	Speak(context.Context, string, string) error
	Wake(context.Context, string, string) error
	PlaySpeechURL(context.Context, string, string, string, string) error
	PlayerOp(context.Context, string, string) error
	PlayStatus(context.Context, string) (xiaomi.PlayStatus, error)
}

type Event struct {
	At     int64  `json:"at"`
	Device string `json:"device"`
	Stage  string `json:"stage"`
	Note   string `json:"note"`
}

type View struct {
	Config      Config   `json:"config"`
	StreamReady bool     `json:"stream_ready"`
	Events      []Event  `json:"events"`
	Active      []string `json:"active"`
}

type turn struct {
	cancel    context.CancelFunc
	ctx       context.Context
	lifetime  context.Context
	armed     bool
	working   bool
	since     int64
	until     time.Time
	messages  []Message
	music     musicState
	sessionID int64
	sessionAt int64
	number    int
	trace     *TurnDetail
}

type Service struct {
	path    string
	speaker Speaker
	streams *stream.Server
	device  func(context.Context, string) (store.Device, error)
	// Idle guards submission against a concurrent TrackFerry playback start.
	Idle func(string, func() error) error
	// InterruptVoice attempts to suppress native audio on the speaker for an accepted AI turn.
	InterruptVoice func(context.Context, string) (bool, error)
	music          musicBackend
	mu             sync.Mutex
	cfg            Config
	sessions       map[string]*turn
	events         []Event
	workers        chan struct{}
	history        []*TurnDetail
	historyID      int64
	exits          map[string]*exitNotice
}

func New(path string, speaker Speaker, streams *stream.Server, device func(context.Context, string) (store.Device, error)) (*Service, error) {
	s := &Service{path: path, speaker: speaker, streams: streams, device: device, cfg: defaults(), sessions: map[string]*turn{}, workers: make(chan struct{}, 4), exits: map[string]*exitNotice{}, historyID: time.Now().UnixMilli()}
	data, err := os.ReadFile(path)
	if errors.Is(err, os.ErrNotExist) {
		return s, nil
	}
	if err != nil {
		return nil, err
	}
	if err = json.Unmarshal(data, &s.cfg); err != nil {
		return nil, err
	}
	// The offline Kokoro voice pack is gone: whoever chose it hears 小爱's own voice.
	if s.cfg.Speech.Kind == "kokoro" {
		s.cfg.Speech = Voice{Provider: Provider{Kind: "xiaoai"}}
	}
	if s.cfg.Fallback == "kokoro" {
		s.cfg.Fallback = "xiaoai"
	}
	return s, nil
}

func (s *Service) View() View {
	s.mu.Lock()
	defer s.mu.Unlock()
	return View{s.cfg.public(), s.streams != nil && s.streams.Ready() == nil, append([]Event{}, s.events...), s.activeLocked()}
}

func (s *Service) Save(c Config) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	c.Phrase = strings.TrimSpace(c.Phrase)
	c.Chat = c.Chat.withKey(s.cfg.Chat)
	c.Speech.Provider = c.Speech.Provider.withKey(s.cfg.Speech.Provider)
	if err := c.validate(); err != nil {
		return err
	}
	if err := writeConfig(s.path, c); err != nil {
		return errors.New("无法保存 AI 配置")
	}
	s.cfg = c
	for id, t := range s.sessions {
		s.logLocked(id, "结束", "AI 问答配置已更新")
		t.cancel()
		delete(s.sessions, id)
	}
	for id := range s.exits {
		s.cancelExitLocked(id)
	}
	return nil
}

func (s *Service) Chat(p Provider) Provider {
	s.mu.Lock()
	defer s.mu.Unlock()
	return p.withKey(s.cfg.Chat)
}
func (s *Service) Voice(v Voice) Voice {
	s.mu.Lock()
	defer s.mu.Unlock()
	v.Provider = v.Provider.withKey(s.cfg.Speech.Provider)
	return v
}

func phrase(s string) string {
	return strings.Map(func(r rune) rune {
		if unicode.IsSpace(r) || unicode.IsPunct(r) {
			return -1
		}
		return unicode.ToLower(r)
	}, s)
}

func (s *Service) logLocked(id, stage, note string) {
	var entry *TurnDetail
	if t := s.sessions[id]; t != nil {
		entry = t.trace
	}
	s.recordEventLocked(entry, id, stage, note)
}

func (s *Service) recordEventLocked(entry *TurnDetail, id, stage, note string) {
	event := Event{time.Now().UnixMilli(), id, stage, note}
	s.events = append(s.events, event)
	if len(s.events) > 30 {
		s.events = append([]Event(nil), s.events[len(s.events)-30:]...)
	}
	if entry != nil {
		entry.Events = append(entry.Events, event)
		entry.Stage, entry.Note, entry.Elapsed = stage, note, event.At-entry.At
	}
}

func (s *Service) Stop(id string) {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.cancelExitLocked(id)
	if t := s.sessions[id]; t != nil {
		s.logLocked(id, "结束", "会话已关闭")
		t.cancel()
		delete(s.sessions, id)
	}
}

// Listening reports whether a speaker is waiting for an AI question.
func (s *Service) Listening(id string) bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	t := s.sessions[id]
	return t != nil && t.armed && !t.working && time.Now().Before(t.until)
}

// Accept runs in the existing observer and schedules work only for a selected speaker.
// Ordinary records continue through the normal music/voice handler.
func (s *Service) Accept(ctx context.Context, id string, r xiaomi.Record) bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	c := s.cfg
	if !c.Enabled {
		return false
	}
	i := slices.IndexFunc(c.Devices, func(d DevicePrefs) bool { return d.ID == id })
	if i < 0 || r.Time < time.Now().Add(-18*time.Second).UnixMilli() {
		return false
	}
	key := phrase(r.Query)
	t := s.sessions[id]
	if t != nil && !t.working && time.Now().After(t.until) {
		s.endSpeakingLocked(id, t, "等待问题超时", "没听到新的问题，已退出 AI 模式。", false)
		t = nil
	}
	if isExit(key) && t != nil && r.Time >= t.since {
		s.endSpeakingLocked(id, t, "收到退出口令", "已退出 AI 模式。", true)
		return true
	}
	if t != nil && c.Music && s.music != nil && noMusic(r.Query) && r.Time >= t.since {
		s.logLocked(id, "结束", "已取消当前问答和待播放请求")
		t.cancel()
		delete(s.sessions, id)
		return true
	}
	said := strings.TrimSpace(r.Query)
	question, entry := questionAfter(said, c.Phrase)
	if entry {
		s.cancelExitLocked(id)
		if t != nil && !t.working && (t.music.task || t.armed) && question != "" && r.Time >= t.since {
			t.working, t.armed, t.since = true, false, r.Time
			s.newTurnLocked(t, id, question)
			s.logLocked(id, "收到问题", "带进入口令继续会话")
			go s.run(t, id, c, c.Devices[i].Continuous, question)
			return true
		}
		if t != nil {
			s.logLocked(id, "结束", "被新的进入口令替代")
			t.cancel()
		}
		turnCtx, cancel := context.WithCancel(ctx)
		t = &turn{ctx: turnCtx, lifetime: ctx, cancel: cancel, working: true, since: r.Time}
		s.sessions[id] = t
		s.newTurnLocked(t, id, question)
		s.logLocked(id, "进入", fmt.Sprintf("口令已命中（小米识别记录延迟 %d 毫秒）", max(0, time.Now().UnixMilli()-r.Time)))
		go s.run(t, id, c, c.Devices[i].Continuous, question)
		return true
	}
	if key == "" || t == nil || !t.armed || t.working || r.Time < t.since || time.Now().After(t.until) {
		return false
	}
	t.working, t.armed = true, false
	t.since = r.Time
	s.newTurnLocked(t, id, said)
	s.logLocked(id, "收到问题", fmt.Sprintf("小米识别记录已到达（%d 毫秒）", max(0, time.Now().UnixMilli()-r.Time)))
	go s.run(t, id, c, c.Devices[i].Continuous, said)
	return true
}

func questionAfter(s, trigger string) (string, bool) {
	s = strings.TrimPrefix(s, "小爱同学")
	s = strings.TrimLeftFunc(s, separators)
	want := phrase(trigger)
	if want == "" {
		return "", false
	}
	for i, r := range s {
		if !separators(r) && phrase(s[:i]) == want {
			return s[i:], true
		}
	}
	return "", phrase(s) == want
}

func separators(r rune) bool { return unicode.IsPunct(r) || unicode.IsSpace(r) }

func (s *Service) run(t *turn, id string, c Config, continuous bool, question string) {
	ctx, cancel := context.WithTimeout(t.ctx, 100*time.Second)
	defer cancel()
	ctx = s.traceContext(ctx, t, id)
	step := func(stage, note string) {
		s.mu.Lock()
		defer s.mu.Unlock()
		if s.sessions[id] == t {
			s.logLocked(id, stage, note)
		}
	}
	finish := func(note string) {
		s.mu.Lock()
		defer s.mu.Unlock()
		if s.sessions[id] == t {
			s.logLocked(id, "结束", note)
			delete(s.sessions, id)
			t.cancel()
		}
	}
	select {
	case s.workers <- struct{}{}:
		defer func() { <-s.workers }()
	default:
		finish("问答任务忙，请稍后再试")
		return
	}
	d, err := s.device(ctx, id)
	if err != nil || !d.InAccount || d.Mode == store.ModeOff {
		finish("音箱未启用听歌识别")
		return
	}
	entering := question == ""
	canWake := xiaomi.CanWake(d.Hardware, d.MiotDID)
	wakeAfter := canWake && (entering || continuous)
	text := "已进入。"
	// 小爱's own reply is stopped while the model thinks; nothing is said or played before it is.
	interrupted := make(chan bool, 1)
	go func() { interrupted <- s.interruptReply(ctx, id, step) }()
	quiet := sync.OnceValue(func() bool { return <-interrupted })
	replaceNative := false
	var current musicTurn
	if question != "" {
		step("模型", "正在生成回答")
		t.messages = append(t.messages, Message{"user", truncate(question, 1000)})
		if c.Music && s.music != nil {
			text, err = s.awaitReply(ctx, d, c.WaitCue, func() { quiet() }, step, func(ctx context.Context) (string, error) {
				planned, err := s.musicTurn(ctx, c.Chat, Instructions(c.Identity, c.Prompt), t.messages, id, &t.music, step)
				current = planned
				return planned.Text, err
			})
		} else {
			text, err = s.answer(ctx, d, c, t.messages, func() { quiet() }, step)
		}
		replaceNative = quiet()
		if errors.Is(err, errCue) {
			finish("没能确认等待提示结束，请重新问一次")
			return
		}
		if err != nil {
			step("模型失败", err.Error())
			_, _ = s.say(ctx, d, Voice{Provider: Provider{Kind: "xiaoai"}}, "刚才没能连上问答服务。", false, replaceNative, step)
			finish("本轮未完成")
			return
		}
		step("回答就绪", "已完成本轮问答处理")
		if a := current.action; a != nil {
			step("投放音乐", "正在提交到 "+a.output.name)
			if err = s.music.submit(ctx, *a); err == nil {
				if !a.next && a.output.id == id {
					finish("已让音箱播放，等它确认")
					return
				}
				if a.next && a.output.kind == "speaker" {
					text = "已排到" + a.output.name + "的下一首。"
				} else if a.next {
					text = "已向" + a.output.name + "提交排队请求。"
				} else {
					text = "已向" + a.output.name + "提交播放。"
				}
				_, _ = s.say(ctx, d, c.Speech, SpokenAnswer(text), false, replaceNative, step)
				finish("已提交到目标设备")
				return
			}
			if errors.Is(err, errMusicQueue) {
				text = a.output.name + "当前没有播放队列。要直接放这首吗？"
				startNow := *a
				startNow.next = false
				t.music.pending = &startNow
			} else if errors.Is(err, errMusicOutput) && a.output.id != id {
				text = a.output.name + "现在不可用。要改在这里放吗？"
				t.music.useHere = true
			} else {
				text = a.output.name + "没能接收这首歌。请检查设备和音源后再试。"
				t.music = musicState{}
			}
		}
		t.messages = append(t.messages, Message{"assistant", text})
		if len(t.messages) > 12 {
			t.messages = t.messages[len(t.messages)-12:]
		}
	}
	replaceNative = quiet()
	voice := c.Speech
	if entering {
		voice = Voice{Provider: Provider{Kind: "xiaoai"}}
		step("进入播报", "用小爱原声回复「已进入」")
	}
	played, err := s.say(ctx, d, voice, text, wakeAfter, replaceNative, step)
	if errors.Is(err, errSynthesis) && c.Fallback != "" && c.Fallback != voice.Kind && ctx.Err() == nil {
		step("备用声音", "主声音未开始播放，切换备用声音")
		played, err = s.say(ctx, d, Voice{Provider: Provider{Kind: c.Fallback}}, text, wakeAfter, replaceNative, step)
	}
	if err != nil {
		if entering && errors.Is(err, errSpeechEnd) {
			s.listen(t, id, time.Now(), 25*time.Second, true, "等待首问", "已发送进入播报，未能确认播完；请手动唤醒后提问")
			return
		}
		if errors.Is(err, errSpeechEnd) && wakeAfter && ctx.Err() == nil {
			s.listen(t, id, time.Now(), 25*time.Second, true, "等待手动续听", "已提交播报，播放器未确认结束；手动唤醒可继续")
			return
		}
		step("播报失败", err.Error())
		finish("这一轮未能完成音箱播报")
		return
	}
	if !wakeAfter || !played {
		if entering {
			s.listen(t, id, time.Now(), 25*time.Second, true, "等待首问", "已发送进入播报，请手动唤醒后直接提问")
			return
		}
		if t.music.task {
			s.keepMusic(t, id, "已提交找歌回复，可重喊暗号继续")
			return
		}
		finish("本轮已提交播报")
		return
	}
	if ctx.Err() != nil {
		finish("本轮已取消")
		return
	}
	start := time.Now()
	if err := s.withIdle(id, func() error {
		if ctx.Err() != nil {
			return ctx.Err()
		}
		state, err := s.speaker.PlayStatus(ctx, id)
		if err != nil {
			return errors.New("开麦前读不到播放器状态")
		}
		if !speakerIdle(state) {
			return fmt.Errorf("开麦前播放器未空闲（状态 %d）", state.Status)
		}
		start = time.Now()
		if err := s.speaker.Wake(ctx, d.Hardware, d.MiotDID); err != nil {
			return fmt.Errorf("小米唤醒指令失败：%w", err)
		}
		return nil
	}); err != nil {
		step("开麦失败", err.Error())
		if entering && ctx.Err() == nil {
			s.listen(t, id, time.Now(), 25*time.Second, true, "等待首问", "请手动唤醒后直接提问")
			return
		}
		if t.music.task && ctx.Err() == nil {
			s.keepMusic(t, id, "无法自动续听，可重喊暗号继续")
			return
		}
		finish("音箱未能重新开麦：" + err.Error())
		return
	}
	stage := "续听"
	if entering {
		stage = "等待首问"
	}
	s.listen(t, id, start, 20*time.Second, true, stage, "已唤醒音箱，等你开口")
}

var errSynthesis = errors.New("语音合成失败")
var errSpeechEnd = errors.New("无法确认播报结束，请重新喊暗号")
var errSpeakerBusy = errors.New("播放器未空闲")

func (s *Service) interruptReply(ctx context.Context, id string, step func(string, string)) bool {
	if s.InterruptVoice == nil {
		return false
	}
	// The history's answer labels describe the native response, not the current player.
	// InterruptVoice checks for real track playback immediately before touching the speaker.
	ctx, cancel := context.WithTimeout(ctx, 6*time.Second)
	defer cancel()
	step("打断原生回复", "正在请求暂停和停止")
	sent, err := s.InterruptVoice(ctx, id)
	switch {
	case err != nil:
		step("原生回复", "打断或恢复音量失败，继续检查播放器："+err.Error())
	case sent:
		step("打断", "音箱已停下，接着播报回答")
	default:
		step("原生回复", "已有曲目或播放器状态不足，保留当前播放")
	}
	return sent && err == nil
}

func (s *Service) keepMusic(t *turn, id, note string) {
	s.listen(t, id, time.Now(), 45*time.Second, false, "等待追问", note)
}

func (s *Service) listen(t *turn, id string, since time.Time, window time.Duration, acceptUnprefixed bool, stage, note string) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.sessions[id] != t {
		return
	}
	t.working, t.armed = false, acceptUnprefixed
	t.since, t.until = since.UnixMilli(), time.Now().Add(window)
	s.logLocked(id, stage, note)
	until := t.until
	time.AfterFunc(time.Until(until), func() {
		s.mu.Lock()
		defer s.mu.Unlock()
		if s.sessions[id] == t && t.until == until && !t.working {
			s.endSpeakingLocked(id, t, "等待问题超时", "没听到新的问题，已退出 AI 模式。", false)
		}
	})
}

func (s *Service) withIdle(id string, f func() error) error {
	if s.Idle != nil {
		return s.Idle(id, f)
	}
	return f()
}

func (s *Service) say(ctx context.Context, d store.Device, v Voice, text string, wait, replaceNative bool, step func(string, string)) (bool, error) {
	var h *stream.Handle
	var clipID string
	var clipDone <-chan bool
	clipEstimated := false
	if v.Kind != "xiaoai" {
		if s.streams == nil || s.streams.Ready() != nil {
			return false, errors.Join(errSynthesis, errors.New("NAS 未配置音箱可访问的地址"))
		}
		step("合成", "正在生成语音")
		a, err := Synthesize(ctx, v, text)
		if err != nil {
			return false, errors.Join(errSynthesis, err)
		}
		h, err = s.streams.Speech(a.Data, a.Format)
		clipID = speechID()
		if err != nil {
			return false, err
		}
	}
	err := s.submitSpeech(ctx, d, text, h, clipID, replaceNative, step)
	if err != nil {
		if h != nil {
			h.SilenceSpeech()
		}
		return false, err
	}
	sent := time.Now()
	recordSpeech(ctx, v, text, sent)
	step("投放", "音箱已收到播报")
	if h != nil {
		select {
		case <-h.Fetched():
			step("取流", "音箱已请求语音音频")
			clipDone = s.finishClip(d, h, clipID, text)
		case <-ctx.Done():
			h.SilenceSpeech()
			return false, ctx.Err()
		case <-time.After(5 * time.Second):
			h.SilenceSpeech()
			return false, errors.New("播报已提交，但音箱没有请求语音音频")
		}
	}
	if !wait {
		return false, nil
	}
	seen := false
	// Some firmware does not expose native TTS in playback status. For bounded replies
	// give it a conservative speech interval, then require consecutive idle reads.
	nativeEnd := sent.Add(2*time.Second + time.Duration(utf8.RuneCountInString(text))*300*time.Millisecond)
	idleReads := 0
	maxWait := 32 * time.Second
	if h != nil {
		maxWait = max(maxWait, h.Duration+6*time.Second)
	}
	deadline := time.NewTimer(maxWait)
	defer deadline.Stop()
	tick := time.NewTicker(650 * time.Millisecond)
	defer tick.Stop()
	for {
		select {
		case <-ctx.Done():
			return false, ctx.Err()
		case <-deadline.C:
			return false, errSpeechEnd
		case stopped := <-clipDone:
			clipDone = nil
			if stopped {
				step("停止语音循环", "只停了这段语音")
				return true, nil
			}
			if h.SpeechDelivered() {
				clipEstimated = true
				step("预计播完", "语音数据已传完，后续重播只返回静音")
			}
		case <-tick.C:
			p, err := s.speaker.PlayStatus(ctx, d.DeviceID)
			if err != nil {
				idleReads = 0
				continue
			}
			if p.Playing() {
				idleReads = 0
				if clipEstimated && p.AudioID == "" {
					step("续听未确认", "语音已送出，但没法确认音箱放的是它，等你手动唤醒")
					return false, errSpeechEnd
				}
				if p.AudioID != "" && p.AudioID != clipID {
					if h != nil && !seen && time.Since(sent) < 3*time.Second {
						continue
					}
					step("续听未确认", "音箱在放别的，不打断")
					return false, errSpeechEnd
				}
				if h != nil && !seen {
					if p.AudioID == clipID {
						step("播放确认", "音箱正在放这段语音")
					} else {
						step("播放器活动", "音箱在放东西，但没法确认是这段语音")
					}
				}
				seen = true
			} else if speakerIdle(p) {
				if seen {
					step("播报结束", "播放器由播放回到空闲")
					return true, nil
				}
				if h == nil && !time.Now().Before(nativeEnd) {
					idleReads++
					if idleReads == 2 {
						step("预计播完", "原声未回报播放过程，已等过估算时长并连续两次读到空闲")
						return true, nil
					}
				}
			} else {
				idleReads = 0
			}
		}
	}
}

func speakerIdle(p xiaomi.PlayStatus) bool {
	// Idle firmware can leave a paused flag after native speech without any track detail.
	return !p.Playing() && (p.Status != xiaomi.PlayPaused || p.AudioID == "" && p.Duration <= 0 && p.Position <= 0)
}

func (s *Service) submitSpeech(ctx context.Context, d store.Device, text string, h *stream.Handle, clipID string, replaceNative bool, step func(string, string)) error {
	wait := time.Now().Add(7 * time.Second)
	var busy, last xiaomi.PlayStatus
	var readErr error
	steady, failures := 0, 0
	toldBusy := false
	for attempt := 0; ; attempt++ {
		err := s.withIdle(d.DeviceID, func() error {
			if ctx.Err() != nil {
				return ctx.Err()
			}
			readCtx, cancel := context.WithTimeout(ctx, 3*time.Second)
			p, err := s.speaker.PlayStatus(readCtx, d.DeviceID)
			cancel()
			if err != nil {
				readErr = err
				return errStatusUnread
			}
			// Some firmware (L05C) stays "paused" with the last track's detail long after it went
			// quiet. A pause that does not move is nothing playing: announce over it rather than
			// wait for a change that never comes. Only a speaker that says it is playing is waited for.
			if p.Status == xiaomi.PlayPaused && attempt > 0 && p == last {
				steady++
			} else {
				steady = 0
			}
			last = p
			stale := steady >= 2
			if !speakerIdle(p) && !stale && !(replaceNative && !p.HasMedia()) {
				busy = p
				return errSpeakerBusy
			}
			switch {
			case stale:
				step("接管播报", fmt.Sprintf("播放器一直停在暂停没变化（%s），按空闲处理，直接播报", describeStatus(p)))
			case !speakerIdle(p):
				step("接管播报", "已打断，没法确认音箱在放什么，直接播报回答")
			}
			if h != nil {
				_, base, _, _ := takeover.ResolveSpeakerRoute(d, s.streams)
				audioURL := h.URLWithBase(base)
				if d.PlayAPILearned != "" {
					if apiSp, ok := s.speaker.(interface {
						PlayURLWithAPI(context.Context, string, string, string, string) error
					}); ok {
						primaryAPI, _ := takeover.ResolvePlayAPI(d.Hardware, d.PlayAPILearned)
						return apiSp.PlayURLWithAPI(ctx, d.DeviceID, primaryAPI, audioURL, clipID)
					}
				}
				return s.speaker.PlaySpeechURL(ctx, d.DeviceID, d.Hardware, audioURL, clipID)
			}
			return s.speaker.Speak(ctx, d.DeviceID, text)
		})
		switch {
		case errors.Is(err, errStatusUnread):
			failures++
			if failures == 1 {
				step("等待音箱", fmt.Sprintf("读取播放状态失败（%v），稍后重试", readErr))
			}
			if time.Now().After(wait) {
				return fmt.Errorf("读取音箱播放状态失败（连续 %d 次）：%v", failures, readErr)
			}
		case errors.Is(err, errSpeakerBusy):
			if !toldBusy {
				toldBusy = true
				step("等待音箱", fmt.Sprintf("播放器暂未空闲（%s），短暂等待回空闲", describeStatus(busy)))
			}
			if time.Now().After(wait) {
				return fmt.Errorf("等待后播放器仍有音频任务，本轮已停止（%s）", describeStatus(busy))
			}
		default:
			return err
		}
		select {
		case <-ctx.Done():
			return ctx.Err()
		case <-time.After(450 * time.Millisecond):
		}
	}
}

var errStatusUnread = errors.New("status unread")

// describeStatus spells out a player reading for the diagnostic record.
func describeStatus(p xiaomi.PlayStatus) string {
	name := map[int]string{0: "空闲", xiaomi.PlayPlaying: "播放中", xiaomi.PlayPaused: "暂停", xiaomi.PlayIdle3: "被打断"}[p.Status]
	if name == "" {
		name = "未知"
	}
	parts := []string{fmt.Sprintf("状态 %d %s", p.Status, name)}
	if p.AudioID != "" {
		parts = append(parts, "曲目 "+p.AudioID)
	} else {
		parts = append(parts, "无曲目编号")
	}
	if p.Position >= 0 {
		parts = append(parts, fmt.Sprintf("进度 %.1f 秒", float64(p.Position)/1000))
	}
	if p.Duration > 0 {
		parts = append(parts, fmt.Sprintf("时长 %.1f 秒", float64(p.Duration)/1000))
	}
	return strings.Join(parts, "，")
}

func (s *Service) Preview(ctx context.Context, id string, v Voice, text string) error {
	d, err := s.device(ctx, id)
	if err != nil || !d.InAccount {
		return errors.New("找不到这台音箱")
	}
	_, err = s.say(ctx, d, s.Voice(v), text, false, false, func(string, string) {})
	return err
}
