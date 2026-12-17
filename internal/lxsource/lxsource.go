// Package lxsource 在进程内运行洛雪（LX Music）自定义源脚本。
//
// 自定义源只做一件事：把平台歌曲（酷我、酷狗、咪咕、网易云）换成可播放的地址，不提供搜索。
// 脚本由用户自备，经配置项指出（本地 .js 文件或在线地址），在 goja 引擎里跑，宿主侧补上
// 脚本要用的 lx.request、lx.utils、事件收发。脚本出错、超时或初始化失败都只影响这一层：
// 平台自己的搜索与取链照旧。
package lxsource

import (
	"context"
	"errors"
	"fmt"
	"log/slog"
	"net/http"
	"sort"
	"strings"
	"sync"
	"time"

	"github.com/dop251/goja"

	"trackferry/internal/online"
)

// Kinds of failure.
var (
	ErrInit     = errors.New("洛雪音源初始化失败")
	ErrNoURL    = errors.New("洛雪音源没有给出可播地址")
	ErrTimeout  = errors.New("洛雪音源超时")
	ErrStopped  = errors.New("洛雪音源已停止")
	ErrTooLarge = errors.New("洛雪音源脚本过大")
)

const (
	// API versions and environment the脚本 sees. LX desktop reports "desktop".
	apiVersion = "2.0.0"
	apiEnv     = "desktop"

	initBudget = 10 * time.Second // for a script that initialises asynchronously
	maxScript  = 4 << 20          // a script is text: 4 MiB is already generous
	maxBody    = 8 << 20          // one lx.request answer
)

// Info is what the script's header says about itself.
type Info struct {
	Name        string `json:"name"`
	Description string `json:"description,omitempty"`
	Version     string `json:"version,omitempty"`
	Author      string `json:"author,omitempty"`
	Homepage    string `json:"homepage,omitempty"`
}

// Platform is one源 the script covers.
type Platform struct {
	Key      string   `json:"key"`      // kuwo / kugou / migu / netease（脚本里是 kw/kg/mg/wy）
	Name     string   `json:"name"`     // 脚本给的名字
	Qualitys []string `json:"qualitys"` // 脚本支持的音质
}

func (p Platform) best(q online.Quality) string {
	want := []string{"320k", "128k"} // 线上只在 MP3 之间选，无损不在这里要
	if q == online.Standard {
		want = []string{"128k", "320k"}
	}
	for _, w := range want {
		if len(p.Qualitys) == 0 || has(p.Qualitys, w) {
			return w
		}
	}
	if len(p.Qualitys) > 0 {
		return p.Qualitys[0]
	}
	return "128k"
}

// Runtime is one loaded script. It is safe for concurrent use: calls are serialised, as the
// engine is single-threaded.
type Runtime struct {
	log    *slog.Logger
	client *http.Client
	info   Info
	raw    string

	mu      sync.Mutex
	vm      *goja.Runtime
	handler goja.Value // the script's request handler, kept as a JS function value
	srcs    map[string]Platform
	inited  bool
	broken  error
	timers  map[int64]*timer
	seq     int64
	call     context.Context // of the call in flight, for lx.request
	u8       goja.Callable   // new Uint8Array(arrayBuffer)
	bytesOf  goja.Callable   // anything → Uint8Array
	resolved goja.Callable   // Promise.resolve(v)
	reject   goja.Callable   // Promise.reject(e)
	closed   bool
}

type timer struct {
	at     time.Time
	repeat time.Duration // set for setInterval
	fn     goja.Callable
}

// Load reads the script (a local file path or an http(s) address), starts it and waits for the
// inited event. cachePath, when not empty, keeps the last fetched copy to fall back on. client
// is what the script's own lx.request calls go through: it should reach the public internet and
// nothing else (online.PublicClient).
func Load(ctx context.Context, spec, cachePath string, client *http.Client, log *slog.Logger) (*Runtime, error) {
	spec = strings.TrimSpace(spec)
	if spec == "" {
		return nil, errors.New("没有配置洛雪音源脚本")
	}
	if client == nil {
		client = online.PublicClient()
	}
	raw, info, err := read(ctx, spec, cachePath)
	if err != nil {
		return nil, err
	}
	r := &Runtime{log: log, client: client, info: info, raw: raw, srcs: map[string]Platform{}, timers: map[int64]*timer{}}
	if err := r.boot(ctx); err != nil {
		return nil, err
	}
	return r, nil
}

// Label implements online.LXResolver.
func (r *Runtime) Label() string {
	if r == nil {
		return ""
	}
	if r.info.Name != "" {
		return r.info.Name
	}
	return "洛雪音源"
}

// Info is the script's own description.
func (r *Runtime) Info() Info { return r.info }

// Platforms lists the sources the script covers, in a fixed order.
func (r *Runtime) Platforms() []Platform {
	r.mu.Lock()
	defer r.mu.Unlock()
	out := make([]Platform, 0, len(r.srcs))
	for _, p := range r.srcs {
		out = append(out, p)
	}
	sort.Slice(out, func(i, j int) bool { return out[i].Key < out[j].Key })
	return out
}

// Offers implements online.LXResolver: which platforms the script covers, in its own keys.
func (r *Runtime) Offers(platform string) bool {
	if r == nil {
		return false
	}
	key, ok := lxKey(platform)
	if !ok {
		return false
	}
	r.mu.Lock()
	defer r.mu.Unlock()
	_, has := r.srcs[key]
	return has
}

// Close stops the script; later calls fail with ErrStopped.
func (r *Runtime) Close() {
	if r == nil {
		return
	}
	r.mu.Lock()
	defer r.mu.Unlock()
	r.closed = true
	r.timers = map[int64]*timer{}
	if r.vm != nil {
		r.vm.Interrupt(ErrStopped)
	}
}

// URL implements online.LXResolver: ask the script for the address of one song.
func (r *Runtime) URL(ctx context.Context, platform string, c online.Candidate, q online.Quality) (string, error) {
	if r == nil {
		return "", ErrNoURL
	}
	key, ok := lxKey(platform)
	if !ok {
		return "", ErrNoURL
	}
	r.mu.Lock()
	defer r.mu.Unlock()
	if r.closed {
		return "", ErrStopped
	}
	if r.broken != nil {
		return "", r.broken
	}
	p, ok := r.srcs[key]
	if !ok {
		return "", ErrNoURL
	}
	if r.handler == nil {
		return "", ErrInit
	}
	if ctx == nil {
		ctx = context.Background()
	}
	deadline, hasDeadline := ctx.Deadline()
	if !hasDeadline {
		deadline = time.Now().Add(initBudget)
	}
	r.call = ctx
	defer func() { r.call = nil }()

	payload := map[string]any{
		"source": key,
		"action": "musicUrl",
		"info": map[string]any{
			"type":      p.best(q),
			"musicInfo": musicInfo(c, key, p),
		},
	}
	u, err := r.invoke(payload, deadline)
	if err != nil {
		return "", err
	}
	if u == "" {
		return "", ErrNoURL
	}
	return u, nil
}

// lxKey maps a platform name to the key scripts use.
func lxKey(platform string) (string, bool) {
	switch strings.ToLower(strings.TrimSpace(platform)) {
	case "kuwo":
		return "kw", true
	case "kugou":
		return "kg", true
	case "migu":
		return "mg", true
	case "netease":
		return "wy", true
	}
	return "", false
}

// musicInfo is the song as scripts expect it. Every platform names its ID differently, so the
// same value is offered under each name; extra fields do no harm.
func musicInfo(c online.Candidate, key string, p Platform) map[string]any {
	secs := int(c.Duration / time.Second)
	m := map[string]any{
		"source":   key,
		"platform": key,
		"name":     c.Title,
		"title":    c.Title,
		"songName": c.Title,
		"singer":   c.Artist,
		"artist":   c.Artist,
		"albumName": c.Album,
		"album":     c.Album,
		"interval":  mmss(secs),
		"duration":  secs,
		"img":       coverURL(c.Cover),
		"pic":       coverURL(c.Cover),
		"qualitys":  p.Qualitys,
		"types":     []any{},
		"_types":    map[string]any{},
	}
	for _, k := range []string{"id", "songmid", "rid", "hash", "contentId", "copyrightId", "songId", "albumId", "strMediaMid"} {
		m[k] = c.ID
	}
	if c.Artist != "" {
		m["singers"] = []map[string]any{{"name": c.Artist}}
	}
	return m
}

// coverURL turns a cached cover ID back into the platform address the script may pass on.
func coverURL(id string) string {
	if strings.HasPrefix(id, "http://") || strings.HasPrefix(id, "https://") {
		return id
	}
	return ""
}

func mmss(secs int) string {
	if secs < 0 {
		secs = 0
	}
	return fmt.Sprintf("%02d:%02d", secs/60, secs%60)
}

func has(list []string, want string) bool {
	for _, x := range list {
		if x == want {
			return true
		}
	}
	return false
}
