package aimode

import (
	"context"
	"strings"
	"time"

	"trackferry/internal/store"
)

func isExit(text string) bool {
	text = strings.TrimPrefix(strings.TrimPrefix(text, "小爱同学"), "小爱")
	switch text {
	case "退出ai模式", "退出问答", "结束ai问答":
		return true
	}
	return false
}

type exitNotice struct {
	cancel context.CancelFunc
}

func (s *Service) cancelExitLocked(id string) {
	if notice := s.exits[id]; notice != nil {
		notice.cancel()
		delete(s.exits, id)
	}
}

// End is the administrator's explicit exit. Stop is reserved for playback taking over.
func (s *Service) End(id string, session int64) bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	if t := s.sessions[id]; t != nil && session > 0 && t.sessionID == session {
		s.endSpeakingLocked(id, t, "在管理页结束问答", "已退出 AI 模式。", false)
		return true
	}
	return false
}

func (s *Service) endSpeakingLocked(id string, t *turn, reason, text string, interrupt bool) {
	s.logLocked(id, "退出 AI 模式", reason)
	delete(s.sessions, id)
	t.cancel()
	s.cancelExitLocked(id)
	ctx, cancel := context.WithTimeout(t.lifetime, 12*time.Second)
	notice := &exitNotice{cancel: cancel}
	s.exits[id] = notice
	entry := t.trace
	go func() {
		defer cancel()
		defer func() {
			s.mu.Lock()
			defer s.mu.Unlock()
			if s.exits[id] == notice {
				delete(s.exits, id)
			}
		}()
		step := func(stage, note string) {
			s.mu.Lock()
			defer s.mu.Unlock()
			if s.exits[id] == notice {
				s.recordEventLocked(entry, id, stage, note)
			}
		}
		d, err := s.device(ctx, id)
		if ctx.Err() != nil {
			return
		}
		if err != nil || !d.InAccount || d.Mode == store.ModeOff {
			step("退出播报未送达", "音箱已不接入 TrackFerry")
			return
		}
		ctx = context.WithValue(ctx, traceKey{}, traceSink{speech: func(speech SpeechTrace) {
			s.mu.Lock()
			defer s.mu.Unlock()
			if s.exits[id] == notice && entry != nil {
				entry.Speech = append(entry.Speech, speech)
			}
		}})
		replace := interrupt && s.interruptReply(ctx, id, step)
		if _, err = s.say(ctx, d, Voice{Provider: Provider{Kind: "xiaoai"}}, text, false, replace, func(stage, note string) {
			if stage == "投放" {
				stage = "音箱已收到退出播报"
			}
			step(stage, note)
		}); err != nil {
			step("退出播报未送达", err.Error())
		}
	}()
}
