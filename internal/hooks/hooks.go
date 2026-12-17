// Package hooks sends what happens (a song played, a song not found, a voice command, a list
// read again) to addresses people give: a JSON POST signed with the address's own secret. It
// never holds up playing: events wait in a queue, and one that cannot be sent is dropped after
// three more tries.
package hooks

import (
	"bytes"
	"context"
	"crypto/hmac"
	"crypto/rand"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"maps"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"slices"
	"strconv"
	"strings"
	"sync"
	"time"
)

// Events there are.
const (
	SongPlayed     = "song.played"
	SongStarted    = "song.started"
	SongFinished   = "song.finished"
	SongFailed     = "song.failed"
	SongMissing    = "song.missing"
	Command        = "command"
	ListSynced     = "list.synced"
	ListSyncFailed = "list.sync_failed"
	Test           = "test" // sent by hand from the settings page
)

// Kinds are the events people can choose, in the order shown.
var Kinds = []string{SongStarted, SongFinished, SongFailed, SongMissing, SongPlayed, Command, ListSynced, ListSyncFailed}

// Header names the signature: "sha256=" and the HMAC-SHA256 of the body, in hex.
const Header = "X-TrackFerry-Signature"

// Hook is an address events go to.
type Hook struct {
	ID            string            `json:"id"`
	URL           string            `json:"url"`
	Secret        string            `json:"secret"`
	Events        []string          `json:"events"`
	On            bool              `json:"on"`
	Provider      Provider          `json:"provider,omitempty"`
	Name          string            `json:"name,omitempty"`
	Keyword       string            `json:"keyword,omitempty"`
	SigningSecret string            `json:"signing_secret,omitempty"`
	ChatID        string            `json:"chat_id,omitempty"`
	ThreadID      int               `json:"thread_id,omitempty"`
	Templates     map[string]string `json:"templates,omitempty"`
}

// Result is how one sending went.
type Result struct {
	AtMS      int64  `json:"at_ms"`
	Hook      string `json:"hook"`
	URL       string `json:"url"`
	Event     string `json:"event"`
	OK        bool   `json:"ok"`
	Status    int    `json:"status,omitempty"`
	Error     string `json:"error,omitempty"`
	Tries     int    `json:"tries"`
	Cancelled bool   `json:"cancelled,omitempty"`
	Sample    bool   `json:"sample,omitempty"`
}

// MaxHooks bounds the addresses.
const MaxHooks = 10

// keep is how many results are kept.
const keep = 20

// retries are the waits before the tries after the first.
var retries = []time.Duration{2 * time.Second, 10 * time.Second, 30 * time.Second}

// Service is safe for concurrent use.
type Service struct {
	File   string // where the addresses are kept, 0600
	Client *http.Client
	Log    *slog.Logger

	mu      sync.Mutex
	hooks   []Hook
	results []Result // newest first
	last    map[string]Result
	queues  map[string]*deliveryQueue
}

type deliveryQueue struct {
	jobs   chan job
	cancel context.CancelFunc
}

type job struct {
	hook Hook
	body []byte
	kind string
}

// Load reads the addresses kept.
func (s *Service) Load() error {
	b, err := os.ReadFile(s.File)
	if errors.Is(err, os.ErrNotExist) {
		return nil
	}
	if err != nil {
		return err
	}
	var hs []Hook
	if err := json.Unmarshal(b, &hs); err != nil {
		return err
	}
	s.mu.Lock()
	s.hooks = hs
	s.mu.Unlock()
	return nil
}

func (s *Service) save(next []Hook) error {
	b, err := json.MarshalIndent(next, "", "  ")
	if err != nil {
		return err
	}
	if err := os.MkdirAll(filepath.Dir(s.File), 0o700); err != nil {
		return err
	}
	tmp := s.File + ".tmp"
	if err := os.WriteFile(tmp, b, 0o600); err != nil {
		return err
	}
	return os.Rename(tmp, s.File)
}

// Hooks are the addresses.
func (s *Service) Hooks() []Hook {
	s.mu.Lock()
	defer s.mu.Unlock()
	return slices.Clone(s.hooks)
}

// Results are how the last 20 sendings went, the newest first.
func (s *Service) Results() []Result {
	s.mu.Lock()
	defer s.mu.Unlock()
	return slices.Clone(s.results)
}

func (s *Service) LastResults() map[string]Result {
	s.mu.Lock()
	defer s.mu.Unlock()
	last := make(map[string]Result, len(s.last))
	for id, result := range s.last {
		last[id] = result
	}
	return last
}

func newID(n int) string {
	b := make([]byte, n)
	rand.Read(b)
	return hex.EncodeToString(b)
}

// Check says what is wrong with an address and its events.
func Check(h Hook) error {
	u, err := url.Parse(strings.TrimSpace(h.URL))
	if err != nil || (u.Scheme != "http" && u.Scheme != "https") || u.Hostname() == "" {
		return errors.New("地址要以 http:// 或 https:// 开头")
	}
	if u.User != nil {
		return errors.New("地址里不要带用户名和密码；用签名验证请求")
	}
	if len(h.URL) > 500 {
		return errors.New("地址太长")
	}
	for _, e := range h.Events {
		if !slices.Contains(Kinds, e) {
			return fmt.Errorf("没有“%s”这种事件", e)
		}
	}
	if len([]rune(h.Name)) > 40 || len([]rune(h.Keyword)) > 40 || len(h.SigningSecret) > 512 {
		return errors.New("名称或关键词最多 40 字，签名密钥最多 512 字节")
	}
	if h.Kind() == Generic {
		for event, template := range h.Templates {
			if _, err := PreviewJSON(event, template); err != nil {
				return fmt.Errorf("%s：%w", event, err)
			}
		}
	} else if err := checkTemplates(h.Templates); err != nil {
		return err
	}
	return checkProvider(h, u)
}

// ErrNoHook is an address that is not there.
var ErrNoHook = errors.New("没有这个推送地址了")

// Put adds an address (no ID) with a secret of its own, or changes one; the secret stays.
func (s *Service) Put(h Hook) (Hook, error) {
	return s.Save(h, false)
}

func (s *Service) Save(h Hook, clearSigningSecret bool) (Hook, error) {
	h.URL = strings.TrimSpace(h.URL)
	h.Name = strings.TrimSpace(h.Name)
	h.Keyword = strings.TrimSpace(h.Keyword)
	h.SigningSecret = strings.TrimSpace(h.SigningSecret)
	h.ChatID = strings.TrimSpace(h.ChatID)
	h.Events = slices.Clone(h.Events)
	h.Templates = maps.Clone(h.Templates)
	s.mu.Lock()
	defer s.mu.Unlock()
	next := slices.Clone(s.hooks)
	var previous Hook
	if h.ID == "" {
		if len(s.hooks) >= MaxHooks {
			return Hook{}, fmt.Errorf("最多 %d 个地址", MaxHooks)
		}
		h.ID, h.Secret = newID(6), newID(32)
		next = append(next, h)
	} else {
		i := slices.IndexFunc(s.hooks, func(x Hook) bool { return x.ID == h.ID })
		if i < 0 {
			return Hook{}, ErrNoHook
		}
		previous = s.hooks[i]
		h.Secret = previous.Secret
		if h.Provider == "" {
			h.Provider = previous.Provider
		}
		if h.URL == "" {
			h.URL = previous.URL
			if h.Kind() != previous.Kind() {
				return Hook{}, errors.New("更换推送类型时，请填写新的 Webhook 地址")
			}
		}
		if h.Kind() == previous.Kind() && h.SigningSecret == "" && !clearSigningSecret {
			h.SigningSecret = previous.SigningSecret
		}
		if h.Kind() == previous.Kind() && h.Templates == nil {
			h.Templates = previous.Templates
		}
		next[i] = h
	}
	if err := Check(h); err != nil {
		return Hook{}, err
	}
	if err := s.save(next); err != nil {
		return Hook{}, err
	}
	s.hooks = next
	changedDestination := previous.ID != "" && (previous.URL != h.URL || previous.Kind() != h.Kind() || previous.ChatID != h.ChatID || previous.ThreadID != h.ThreadID)
	if previous.ID != "" && (!h.On || changedDestination) {
		s.stopQueue(h.ID)
	}
	if changedDestination {
		delete(s.last, h.ID)
		s.results = slices.DeleteFunc(s.results, func(result Result) bool { return result.Hook == h.ID })
	}
	return h, nil
}

// NewSecret gives an address a new secret.
func (s *Service) NewSecret(id string) (Hook, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	i := slices.IndexFunc(s.hooks, func(x Hook) bool { return x.ID == id })
	if i < 0 {
		return Hook{}, ErrNoHook
	}
	if s.hooks[i].Kind() != Generic {
		return Hook{}, errors.New("请在机器人设置中更换平台的签名密钥")
	}
	next := slices.Clone(s.hooks)
	next[i].Secret = newID(32)
	if err := s.save(next); err != nil {
		return Hook{}, err
	}
	s.hooks = next
	return next[i], nil
}

// Delete removes an address.
func (s *Service) Delete(id string) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	n := len(s.hooks)
	next := slices.DeleteFunc(slices.Clone(s.hooks), func(x Hook) bool { return x.ID == id })
	if len(next) == n {
		return ErrNoHook
	}
	if err := s.save(next); err != nil {
		return err
	}
	s.hooks = next
	s.stopQueue(id)
	delete(s.last, id)
	return nil
}

func (s *Service) stopQueue(id string) {
	if queue := s.queues[id]; queue != nil {
		queue.cancel()
		delete(s.queues, id)
	}
}

// Sign is the signature of a body.
func Sign(secret string, body []byte) string {
	m := hmac.New(sha256.New, []byte(secret))
	m.Write(body)
	return "sha256=" + hex.EncodeToString(m.Sum(nil))
}

func body(kind string, data map[string]any) []byte {
	b, _ := json.Marshal(map[string]any{"event": kind, "at": time.Now().Format(time.RFC3339), "data": data})
	return b
}

// Emit sends an event to every address that asked for it, later. It never waits.
func (s *Service) Emit(kind string, data map[string]any) {
	if s == nil {
		return
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	var b []byte
	for _, h := range s.hooks {
		if !h.On || !slices.Contains(h.Events, kind) {
			continue
		}
		if b == nil {
			b = body(kind, data)
		}
		select {
		case s.queueOf(h.ID) <- job{h, b, kind}:
		default: // the queue is full: drop rather than wait
			s.noteLocked(Result{AtMS: time.Now().UnixMilli(), Hook: h.ID, URL: h.Target(), Event: kind, Error: "推送队列已满，事件未发出"})
		}
	}
}

// queueOf is the queue of one address, with its own sender, made when first needed.
func (s *Service) queueOf(id string) chan job {
	if q, ok := s.queues[id]; ok {
		return q.jobs
	}
	if s.queues == nil {
		s.queues = map[string]*deliveryQueue{}
	}
	ctx, cancel := context.WithCancel(context.Background())
	q := &deliveryQueue{jobs: make(chan job, 256), cancel: cancel}
	s.queues[id] = q
	go func() {
		for ctx.Err() == nil {
			select {
			case <-ctx.Done():
				return
			case job := <-q.jobs:
				s.deliver(ctx, job, retries)
			}
		}
	}()
	return q.jobs
}

// Try sends a test event to an address now and says how it went.
func (s *Service) Try(ctx context.Context, id string) (Result, error) {
	return s.TryEvent(ctx, id, "")
}

func (s *Service) TryEvent(ctx context.Context, id, event string) (Result, error) {
	h, ok := s.get(id)
	if !ok {
		return Result{}, ErrNoHook
	}
	if event != "" {
		if h.Kind() != Generic || !slices.Contains(h.Events, event) || !slices.Contains(Kinds, event) {
			return Result{}, errors.New("请选择此通用 Webhook 已订阅的事件")
		}
		return s.deliver(ctx, job{h, sampleJSONBody(event), event}, nil), nil
	}
	return s.deliver(ctx, job{h, body(Test, map[string]any{"message": "TrackFerry 事件推送测试"}), Test}, nil), nil
}

func (s *Service) get(id string) (Hook, bool) {
	s.mu.Lock()
	defer s.mu.Unlock()
	i := slices.IndexFunc(s.hooks, func(x Hook) bool { return x.ID == id })
	if i < 0 {
		return Hook{}, false
	}
	return s.hooks[i], true
}

// deliver sends one event, trying again after each of waits.
func (s *Service) deliver(ctx context.Context, j job, waits []time.Duration) Result {
	r := Result{Hook: j.hook.ID, URL: j.hook.Target(), Event: j.kind, Sample: waits == nil && j.kind != Test}
	for {
		if waits != nil {
			current, ok := s.get(j.hook.ID)
			if ctx.Err() != nil || !ok || !current.On || !slices.Contains(current.Events, j.kind) {
				r.Error, r.Cancelled = "推送设置已变更，已取消", true
				break
			}
			j.hook = current
		}
		r.Tries++
		status, reason, retry, after := s.post(ctx, j, r.Sample)
		r.Status, r.Error = status, reason
		r.OK = r.Error == ""
		if waits != nil && ctx.Err() != nil && !r.OK {
			r.Error, r.Cancelled = "推送已取消", true
			break
		}
		if r.OK || !retry || r.Tries > len(waits) {
			break
		}
		select {
		case <-ctx.Done():
			r.Error, r.Cancelled = "推送已取消", true
		case <-time.After(max(waits[r.Tries-1], after)):
			continue
		}
		break
	}
	r.AtMS = time.Now().UnixMilli()
	s.note(r, j.hook)
	if !r.OK && !r.Cancelled && s.Log != nil {
		s.Log.Warn("推送　事件没送到", "事件", j.kind, "原因", r.Error, "次数", r.Tries)
	}
	return r
}

func (s *Service) note(r Result, hook Hook) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if !slices.ContainsFunc(s.hooks, func(current Hook) bool {
		return current.ID == hook.ID && current.URL == hook.URL && current.Kind() == hook.Kind() &&
			current.ChatID == hook.ChatID && current.ThreadID == hook.ThreadID
	}) {
		return
	}
	s.noteLocked(r)
}

func (s *Service) noteLocked(r Result) {
	s.results = append([]Result{r}, s.results...)
	if len(s.results) > keep {
		s.results = s.results[:keep]
	}
	if r.Event != Test && !r.Sample && !r.Cancelled && slices.ContainsFunc(s.hooks, func(h Hook) bool { return h.ID == r.Hook && h.On }) {
		if s.last == nil {
			s.last = map[string]Result{}
		}
		s.last[r.Hook] = r
	}
}

func (s *Service) post(ctx context.Context, j job, sample bool) (int, string, bool, time.Duration) {
	ctx, cancel := context.WithTimeout(ctx, 10*time.Second)
	defer cancel()
	address, data := j.hook.URL, j.body
	robot := j.hook.Kind() != Generic
	if robot {
		var err error
		address, data, err = robotRequest(j.hook, j.body, time.Now())
		if err != nil {
			return 0, err.Error(), false, 0
		}
	} else if template := j.hook.Templates[j.kind]; strings.TrimSpace(template) != "" {
		var err error
		data, err = renderJSONTemplate(j.kind, template, data)
		if err != nil {
			return 0, err.Error(), false, 0
		}
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, address, bytes.NewReader(data))
	if err != nil {
		return 0, "地址不对", false, 0
	}
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("User-Agent", "TrackFerry")
	if !robot {
		req.Header.Set("X-TrackFerry-Event", j.kind)
		req.Header.Set(Header, Sign(j.hook.Secret, data))
		if sample {
			req.Header.Set("X-TrackFerry-Test", "true")
		}
	}
	c := s.Client
	if c == nil {
		c = &http.Client{CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }}
	} else if robot {
		copy := *c
		copy.CheckRedirect = func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }
		c = &copy
	}
	resp, err := c.Do(req)
	if err != nil {
		if robot {
			if errors.Is(err, context.DeadlineExceeded) {
				return 0, "连接机器人超时", true, 0
			}
			return 0, "连不上机器人", true, 0
		}
		var ue *url.Error
		if errors.As(err, &ue) {
			err = ue.Err // not the address again: it may hold a token
		}
		return 0, "连不上：" + err.Error(), true, 0
	}
	defer resp.Body.Close()
	if robot {
		reason, retry := robotReceipt(j.hook, resp)
		status := resp.StatusCode
		return status, reason, retry || status == 408 || status == 429 || status >= 500, retryAfter(resp.Header.Get("Retry-After"), time.Now())
	}
	io.Copy(io.Discard, io.LimitReader(resp.Body, 64<<10))
	if resp.StatusCode < 200 || resp.StatusCode > 299 {
		return resp.StatusCode, fmt.Sprintf("对方回了 HTTP %d", resp.StatusCode), true, 0
	}
	return resp.StatusCode, "", false, 0
}

func retryAfter(value string, now time.Time) time.Duration {
	const maximum = 5 * time.Minute
	if seconds, err := strconv.Atoi(value); err == nil {
		return time.Duration(min(max(seconds, 0), int(maximum/time.Second))) * time.Second
	}
	if at, err := http.ParseTime(value); err == nil {
		return min(max(at.Sub(now), 0), maximum)
	}
	return 0
}
