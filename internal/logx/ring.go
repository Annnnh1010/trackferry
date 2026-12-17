package logx

import (
	"bufio"
	"encoding/json"
	"log/slog"
	"os"
	"path/filepath"
	"regexp"
	"sort"
	"strings"
	"sync"
	"time"
)

// Entry 是一条供管理页查看及脱敏诊断包导出的结构化日志。
type Entry struct {
	Seq     uint64            `json:"seq"`
	Time    time.Time         `json:"time"`
	Level   string            `json:"level"` // debug | info | warn | error
	Topic   string            `json:"topic,omitempty"`
	Message string            `json:"message"`
	Attrs   map[string]string `json:"attrs,omitempty"`
}

const (
	defaultRingCap  = 1000
	maxLogFileBytes = 2 << 20 // 2 MiB 单文件上限，保留一份 .1 轮转备份
)

// Ring 保存最近的结构化日志，支持实时订阅与可选的 JSONL 轮转持久化。
type Ring struct {
	mu       sync.RWMutex
	cap      int
	buf      []Entry
	head     int
	size     int
	seq      uint64
	filePath string
	fileMu   sync.Mutex
	subs     map[chan Entry]struct{}
}

// NewRing 创建一个环形日志缓冲；filePath 非空时会从已有 JSONL 恢复并在写入时追加轮转。
func NewRing(capacity int, filePath string) *Ring {
	if capacity <= 0 {
		capacity = defaultRingCap
	}
	r := &Ring{
		cap:      capacity,
		buf:      make([]Entry, capacity),
		filePath: filePath,
		subs:     make(map[chan Entry]struct{}),
	}
	if filePath != "" {
		r.loadFile(filePath)
	}
	return r
}

func (r *Ring) loadFile(path string) {
	f, err := os.Open(path)
	if err != nil {
		return
	}
	defer f.Close()
	sc := bufio.NewScanner(f)
	sc.Buffer(make([]byte, 0, 64<<10), 256<<10)
	for sc.Scan() {
		var e Entry
		if json.Unmarshal(sc.Bytes(), &e) == nil && e.Message != "" {
			r.pushLocked(e)
		}
	}
}

func (r *Ring) pushLocked(e Entry) Entry {
	r.seq++
	e.Seq = r.seq
	idx := (r.head + r.size) % r.cap
	if r.size < r.cap {
		r.size++
	} else {
		r.head = (r.head + 1) % r.cap
	}
	r.buf[idx] = e
	return e
}

// Add 记录一条 slog 事件，自动脱敏并通知订阅者。
func (r *Ring) Add(rec slog.Record, extra []slog.Attr) {
	if r == nil {
		return
	}
	msg := SanitizeText(clean(rec.Message))
	topic := extractTopic(msg)
	var attrs map[string]string
	put := func(a slog.Attr) bool {
		v := text(a.Value)
		if v == "" {
			return true
		}
		if attrs == nil {
			attrs = make(map[string]string)
		}
		attrs[a.Key] = SanitizeAttr(a.Key, v)
		return true
	}
	for _, a := range extra {
		put(a)
	}
	rec.Attrs(put)

	e := Entry{
		Time:    rec.Time,
		Level:   levelName(rec.Level),
		Topic:   topic,
		Message: msg,
		Attrs:   attrs,
	}
	if e.Time.IsZero() {
		e.Time = time.Now()
	}

	r.mu.Lock()
	e = r.pushLocked(e)
	subs := make([]chan Entry, 0, len(r.subs))
	for ch := range r.subs {
		subs = append(subs, ch)
	}
	r.mu.Unlock()

	for _, ch := range subs {
		select {
		case ch <- e:
		default:
		}
	}
	if r.filePath != "" {
		r.appendFile(e)
	}
}

func (r *Ring) appendFile(e Entry) {
	b, err := json.Marshal(e)
	if err != nil {
		return
	}
	b = append(b, '\n')
	r.fileMu.Lock()
	defer r.fileMu.Unlock()
	if err := os.MkdirAll(filepath.Dir(r.filePath), 0o755); err != nil {
		return
	}
	if fi, err := os.Stat(r.filePath); err == nil && fi.Size()+int64(len(b)) > maxLogFileBytes {
		_ = os.Rename(r.filePath, r.filePath+".1")
	}
	f, err := os.OpenFile(r.filePath, os.O_CREATE|os.O_WRONLY|os.O_APPEND, 0o600)
	if err != nil {
		return
	}
	_, _ = f.Write(b)
	_ = f.Close()
}

// Query 返回符合筛选条件的日志列表（最新在前）。
func (r *Ring) Query(level, topic, q string, limit int) []Entry {
	if r == nil {
		return []Entry{}
	}
	if limit <= 0 || limit > r.cap {
		limit = 200
	}
	level = strings.ToLower(strings.TrimSpace(level))
	topic = strings.TrimSpace(topic)
	q = strings.ToLower(strings.TrimSpace(q))

	r.mu.RLock()
	defer r.mu.RUnlock()
	out := make([]Entry, 0, min(limit, r.size))
	for i := r.size - 1; i >= 0 && len(out) < limit; i-- {
		e := r.buf[(r.head+i)%r.cap]
		if level != "" && e.Level != level {
			continue
		}
		if topic != "" && e.Topic != topic {
			continue
		}
		if q != "" && !matchesQuery(e, q) {
			continue
		}
		out = append(out, e)
	}
	return out
}

// Topics 返回当前缓冲中出现过的所有主题名，按字母序排序。
func (r *Ring) Topics() []string {
	if r == nil {
		return []string{}
	}
	r.mu.RLock()
	defer r.mu.RUnlock()
	set := make(map[string]struct{})
	for i := 0; i < r.size; i++ {
		if t := r.buf[(r.head+i)%r.cap].Topic; t != "" {
			set[t] = struct{}{}
		}
	}
	out := make([]string, 0, len(set))
	for t := range set {
		out = append(out, t)
	}
	sort.Strings(out)
	return out
}

// Subscribe 订阅实时日志推送，返回事件通道与取消函数。
func (r *Ring) Subscribe() (<-chan Entry, func()) {
	ch := make(chan Entry, 64)
	if r == nil {
		close(ch)
		return ch, func() {}
	}
	r.mu.Lock()
	r.subs[ch] = struct{}{}
	r.mu.Unlock()
	var once sync.Once
	return ch, func() {
		once.Do(func() {
			r.mu.Lock()
			delete(r.subs, ch)
			r.mu.Unlock()
		})
	}
}

func matchesQuery(e Entry, q string) bool {
	if strings.Contains(strings.ToLower(e.Message), q) || strings.Contains(strings.ToLower(e.Topic), q) {
		return true
	}
	for k, v := range e.Attrs {
		if strings.Contains(strings.ToLower(k), q) || strings.Contains(strings.ToLower(v), q) {
			return true
		}
	}
	return false
}

func levelName(l slog.Level) string {
	switch {
	case l >= slog.LevelError:
		return "error"
	case l >= slog.LevelWarn:
		return "warn"
	case l >= slog.LevelInfo:
		return "info"
	default:
		return "debug"
	}
}

func extractTopic(msg string) string {
	if t, _, ok := strings.Cut(msg, "　"); ok {
		t = strings.TrimSpace(t)
		if len([]rune(t)) <= 12 {
			return t
		}
	}
	return ""
}

var (
	reStreamToken = regexp.MustCompile(`/stream/[A-Za-z0-9_-]{8,}`)
	// 覆盖 Subsonic (u/t/s/p)、Jellyfin/Emby (api_key)、小米 (serviceToken/passToken)、网易云 (MUSIC_U) 等敏感查询参数。
	reQuerySecret = regexp.MustCompile(`(?i)([?&])(u|t|s|p|token|password|passwd|secret|salt|api_key|apikey|servicetoken|passtoken|music_u|cookie)=[^&\s"']+`)
	reBearer      = regexp.MustCompile(`(?i)Bearer\s+[A-Za-z0-9._-]+`)
)

// SanitizeText 对任意日志或诊断文本执行凭据与取流令牌脱敏。
func SanitizeText(s string) string {
	if s == "" {
		return ""
	}
	s = reStreamToken.ReplaceAllString(s, "/stream/<redacted>")
	s = reQuerySecret.ReplaceAllString(s, "${1}${2}=<redacted>")
	s = reBearer.ReplaceAllString(s, "Bearer <redacted>")
	return s
}

// SanitizeAttr 对日志属性键值执行脱敏。
func SanitizeAttr(key, value string) string {
	kl := strings.ToLower(strings.TrimSpace(key))
	for _, kw := range []string{"password", "passwd", "secret", "token", "cookie", "authorization", "salt", "api_key", "apikey", "music_u", "密码", "凭据", "令牌"} {
		if strings.Contains(kl, kw) {
			return "<redacted>"
		}
	}
	return SanitizeText(value)
}
