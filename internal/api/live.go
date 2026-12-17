package api

import (
	"context"
	"errors"
	"net/http"
	"time"

	"trackferry/internal/store"
)

// liveFor bounds one connection; the browser reconnects, and its session is checked again.
const liveFor = 10 * time.Minute

// liveEvents streams what is happening on the speakers (server-sent events).
func (s *Server) liveEvents(w http.ResponseWriter, r *http.Request) {
	s.liveEventsWithUpdates(w, r, nil)
}

func (s *Server) liveEventsWithUpdates(w http.ResponseWriter, r *http.Request, update func() []byte) {
	rc := http.NewResponseController(w)
	rc.SetWriteDeadline(time.Now().Add(liveFor + time.Minute))
	ch, stop := s.Live.Subscribe()
	defer stop()
	h := w.Header()
	h.Set("Content-Type", "text/event-stream; charset=utf-8")
	h.Set("Cache-Control", "no-store")
	h.Set("X-Accel-Buffering", "no")
	defer func() {
		if errors.Is(context.Cause(r.Context()), store.ErrLocalOnly) {
			_, _ = w.Write([]byte("event: experience_changed\ndata: {}\n\n"))
			_ = rc.Flush()
		}
	}()
	end := time.NewTimer(liveFor)
	defer end.Stop()
	beat := time.NewTicker(20 * time.Second)
	defer beat.Stop()
	var updateTick <-chan time.Time
	if update != nil {
		tick := time.NewTicker(2 * time.Second)
		defer tick.Stop()
		updateTick = tick.C
	}
	for {
		var msg []byte
		select {
		case <-r.Context().Done():
			return
		case <-end.C:
			return
		case <-beat.C:
			msg = []byte(": \n\n")
		case <-updateTick:
			msg = update()
		case m, ok := <-ch:
			if !ok {
				return
			}
			msg = m
		}
		if r.Context().Err() != nil {
			return
		}
		if len(msg) == 0 {
			continue
		}
		if _, err := w.Write(msg); err != nil || rc.Flush() != nil {
			return
		}
	}
}
