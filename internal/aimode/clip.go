package aimode

import (
	"context"
	"strconv"
	"sync/atomic"
	"time"
	"unicode/utf8"

	"trackferry/internal/store"
	"trackferry/internal/stream"
)

var speechSequence atomic.Int64

func speechID() string {
	speechSequence.CompareAndSwap(0, time.Now().UnixNano())
	return strconv.FormatInt(speechSequence.Add(1), 10)
}

// A clip can loop in the speaker's playlist even when the HTTP request has ended.
// The URL has a bounded lifetime. A stop is sent only if the player identifies this clip.
func (s *Service) finishClip(d store.Device, h *stream.Handle, id, text string) <-chan bool {
	done := make(chan bool, 1)
	length := h.Duration
	if length <= 0 {
		length = 2*time.Second + time.Duration(utf8.RuneCountInString(text))*300*time.Millisecond
	}
	first, _ := h.First()
	go func() {
		timer := time.NewTimer(time.Until(first.At.Add(length + 300*time.Millisecond)))
		defer timer.Stop()
		select {
		case <-timer.C:
		case <-h.Restarted():
		}
		h.CompleteSpeech()
		if !h.SpeechDelivered() {
			done <- false
			return
		}
		ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
		defer cancel()
		stopped := false
		_ = s.withIdle(d.DeviceID, func() error {
			status, err := s.speaker.PlayStatus(ctx, d.DeviceID)
			if err != nil || !status.Playing() || status.AudioID != id || ctx.Err() != nil {
				return err
			}
			err = s.speaker.PlayerOp(ctx, d.DeviceID, "stop")
			stopped = err == nil
			return err
		})
		done <- stopped
	}()
	return done
}
