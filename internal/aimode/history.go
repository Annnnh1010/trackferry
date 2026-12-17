package aimode

import (
	"cmp"
	"context"
	"slices"
	"time"
)

const historyLimit = 256
const historyPageSize = 10

type TurnSummary struct {
	ID        int64  `json:"id"`
	Session   int64  `json:"session"`
	SessionAt int64  `json:"-"`
	Turn      int    `json:"turn"`
	At        int64  `json:"at"`
	Device    string `json:"device"`
	Title     string `json:"title"`
	Stage     string `json:"stage"`
	Note      string `json:"note"`
	Elapsed   int64  `json:"elapsed_ms"`
}

type ModelTrace struct {
	Protocol string         `json:"protocol"`
	Model    string         `json:"model"`
	ToolMode bool           `json:"tool_mode"`
	MS       int64          `json:"ms"`
	Text     string         `json:"text,omitempty"`
	Calls    []musicRequest `json:"calls,omitempty"`
	Error    string         `json:"error,omitempty"`
}

type SpeechTrace struct {
	Kind  string `json:"kind"`
	Voice string `json:"voice,omitempty"`
	Text  string `json:"text"`
	At    int64  `json:"at"`
}

type TurnDetail struct {
	TurnSummary
	Question string        `json:"question,omitempty"`
	Models   []ModelTrace  `json:"models,omitempty"`
	Speech   []SpeechTrace `json:"speech,omitempty"`
	Events   []Event       `json:"events"`
}

type SessionSummary struct {
	ID     int64         `json:"id"`
	At     int64         `json:"at"`
	Device string        `json:"device"`
	Title  string        `json:"title"`
	Active bool          `json:"active"`
	Turns  []TurnSummary `json:"turns"`
}

type HistoryPage struct {
	Items          []SessionSummary `json:"items"`
	Active         []string         `json:"active"`
	ActiveSessions []ActiveSession  `json:"active_sessions"`
	Anchor         int64            `json:"anchor"`
	Page           int              `json:"page"`
	Pages          int              `json:"pages"`
	Total          int              `json:"total"`
}

type ActiveSession struct {
	Device  string `json:"device"`
	Session int64  `json:"session"`
}

// newTurnLocked marks the start of a voice turn, including its speaker and the trusted
// upstream timestamp. History retains recent turns in memory, independently of live sessions.
func (s *Service) newTurnLocked(t *turn, device, question string) {
	s.historyID++
	if t.sessionID == 0 {
		t.sessionID = s.historyID
		t.sessionAt = time.Now().UnixMilli()
	}
	t.number++
	title := truncate(question, 120)
	if title == "" {
		title = "进入 AI 模式"
	}
	entry := &TurnDetail{TurnSummary: TurnSummary{
		ID: s.historyID, Session: t.sessionID, SessionAt: t.sessionAt, Turn: t.number, At: time.Now().UnixMilli(),
		Device: device, Title: title,
	}, Question: truncate(question, 2000), Events: []Event{}}
	t.trace = entry
	s.history = append(s.history, entry)
	if len(s.history) > historyLimit {
		s.history = slices.Delete(s.history, 0, len(s.history)-historyLimit)
	}
}

func (s *Service) activeLocked() []string {
	active := []string{}
	for id, t := range s.sessions {
		if t.working || time.Now().Before(t.until) {
			active = append(active, id)
		}
	}
	slices.Sort(active)
	return active
}

func (s *Service) History(page int, anchor int64) HistoryPage {
	s.mu.Lock()
	defer s.mu.Unlock()
	groups := map[int64]*SessionSummary{}
	active := map[int64]bool{}
	for _, t := range s.sessions {
		if t.working || time.Now().Before(t.until) {
			active[t.sessionID] = true
		}
	}
	for _, entry := range s.history {
		g := groups[entry.Session]
		if g == nil {
			g = &SessionSummary{ID: entry.Session, At: entry.SessionAt, Device: entry.Device, Title: entry.Title, Active: active[entry.Session]}
			groups[entry.Session] = g
		}
		if g.Title == "进入 AI 模式" && entry.Question != "" {
			g.Title = entry.Title
		}
		g.Turns = append(g.Turns, entry.TurnSummary)
	}
	ids := make([]int64, 0, len(groups))
	for id := range groups {
		if anchor == 0 || id <= anchor {
			ids = append(ids, id)
		}
	}
	slices.SortFunc(ids, func(a, b int64) int { return cmp.Compare(b, a) })
	if anchor == 0 && len(ids) > 0 {
		anchor = ids[0]
	}
	n := len(ids)
	pages := max(1, (n+historyPageSize-1)/historyPageSize)
	page = min(pages, max(1, page))
	start := (page - 1) * historyPageSize
	items := make([]SessionSummary, 0, min(n-start, historyPageSize))
	for _, id := range ids[start:min(n, start+historyPageSize)] {
		items = append(items, *groups[id])
	}
	devices := s.activeLocked()
	activeSessions := make([]ActiveSession, 0, len(devices))
	for _, device := range devices {
		activeSessions = append(activeSessions, ActiveSession{Device: device, Session: s.sessions[device].sessionID})
	}
	return HistoryPage{Items: items, Active: devices, ActiveSessions: activeSessions, Anchor: anchor, Page: page, Pages: pages, Total: n}
}

func (s *Service) Turn(id int64) (TurnDetail, bool) {
	s.mu.Lock()
	defer s.mu.Unlock()
	for _, entry := range s.history {
		if entry.ID == id {
			copy := *entry
			copy.Events, copy.Models, copy.Speech = slices.Clone(entry.Events), slices.Clone(entry.Models), slices.Clone(entry.Speech)
			return copy, true
		}
	}
	return TurnDetail{}, false
}

type traceKey struct{}

type traceSink struct {
	model  func(ModelTrace)
	speech func(SpeechTrace)
}

func recordSpeech(ctx context.Context, v Voice, text string, at time.Time) {
	if sink, ok := ctx.Value(traceKey{}).(traceSink); ok && sink.speech != nil {
		sink.speech(SpeechTrace{Kind: v.Kind, Voice: v.Voice, Text: text, At: at.UnixMilli()})
	}
}

func (s *Service) traceContext(ctx context.Context, t *turn, id string) context.Context {
	entry := t.trace
	return context.WithValue(ctx, traceKey{}, traceSink{
		model: func(call ModelTrace) {
			s.mu.Lock()
			defer s.mu.Unlock()
			if s.sessions[id] == t && entry != nil {
				entry.Models = append(entry.Models, call)
			}
		},
		speech: func(speech SpeechTrace) {
			s.mu.Lock()
			defer s.mu.Unlock()
			if s.sessions[id] == t && entry != nil {
				entry.Speech = append(entry.Speech, speech)
			}
		},
	})
}
