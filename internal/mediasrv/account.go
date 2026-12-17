// Package mediasrv links the music servers that can provide the library besides 飞牛音乐:
// Navidrome (through the Subsonic API), Jellyfin and Emby. Each keeps one account, and never
// its password: Navidrome a token made from it, Jellyfin and Emby the access token they hand
// out at sign-in. The account file lives in the private directory, readable by this program only.
package mediasrv

import (
	"context"
	"encoding/json"
	"errors"
	"io/fs"
	"net"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"sync/atomic"
	"time"
)

// Account is what is kept of a linked server.
type Account struct {
	URL           string `json:"url"`
	User          string `json:"user"`
	UserID        string `json:"user_id,omitempty"` // Jellyfin, Emby
	Salt          string `json:"salt,omitempty"`    // Navidrome
	Token         string `json:"token"`
	Key           bool   `json:"key,omitempty"`       // Jellyfin, Emby: Token is an API key made in the console
	DeviceID      string `json:"device_id,omitempty"` // Jellyfin, Emby: how they know this program
	ServerName    string `json:"server_name,omitempty"`
	ServerVersion string `json:"server_version,omitempty"`
	LinkedMS      int64  `json:"linked_ms"`
}

// View is a server as the pages see it: never a token.
type View struct {
	Kind          string `json:"kind"`
	Name          string `json:"name"`
	Linked        bool   `json:"linked"`
	Ready         bool   `json:"ready"`
	URL           string `json:"url,omitempty"`
	User          string `json:"user,omitempty"`
	Key           bool   `json:"key,omitempty"` // linked with an API key
	ServerName    string `json:"server_name,omitempty"`
	ServerVersion string `json:"server_version,omitempty"`
	LinkedMS      int64  `json:"linked_ms,omitempty"`
	Error         string `json:"error,omitempty"` // the last call that failed, while it does
}

// Step is one stage of signing in.
type Step struct {
	Name   string `json:"name"` // address | connect | signin | library
	OK     bool   `json:"ok"`
	Detail string `json:"detail,omitempty"`
	MS     int64  `json:"ms"`
}

// Report is how signing in went, step by step.
type Report struct {
	OK    bool   `json:"ok"`
	Steps []Step `json:"steps"`
	Error string `json:"error,omitempty"`
	View  *View  `json:"server,omitempty"`
}

// Steps of signing in, in order.
const (
	StepAddress = "address"
	StepConnect = "connect"
	StepSignIn  = "signin"
	StepLibrary = "library"
)

// What goes wrong, for people.
var (
	ErrAddress     = errors.New("地址不对：要以 http:// 或 https:// 开头")
	ErrUnreachable = errors.New("连不上这个地址")
	ErrTimeout     = errors.New("服务器没有及时回答")
	ErrSignIn      = errors.New("用户名或密码不对")
	ErrNoUser      = errors.New("要填用户名")
	ErrNoKey       = errors.New("要填 API 密钥")
	ErrKey         = errors.New("API 密钥不对，或者已经被撤销")
	ErrNotLinked   = errors.New("还没有连接")
	ErrRefused     = errors.New("服务器没有给出音频")
)

// steps collects a report.
type steps struct {
	r     Report
	start time.Time
}

func newSteps() *steps { return &steps{r: Report{Steps: []Step{}}, start: time.Now()} }

func (s *steps) ok(name, detail string) {
	s.r.Steps = append(s.r.Steps, Step{Name: name, OK: true, Detail: detail, MS: time.Since(s.start).Milliseconds()})
	s.start = time.Now()
}

func (s *steps) fail(name string, err error) Report {
	s.r.Steps = append(s.r.Steps, Step{Name: name, Detail: err.Error(), MS: time.Since(s.start).Milliseconds()})
	s.r.Error = err.Error()
	return s.r
}

// base is what every server shares: its account on disk and how it is doing.
type base struct {
	kind, name, prefix string
	path               string

	mu   sync.RWMutex
	acct *Account

	failed atomic.Pointer[failure]
}

type failure struct {
	err error
	at  time.Time
}

func (b *base) Kind() string   { return b.kind }
func (b *base) Name() string   { return b.name }
func (b *base) Prefix() string { return b.prefix }

func (b *base) Linked() bool {
	b.mu.RLock()
	defer b.mu.RUnlock()
	return b.acct != nil
}

// Ready: linked, and the last call did not fail to reach it (or that was a while ago).
func (b *base) Ready() bool {
	if !b.Linked() {
		return false
	}
	f := b.failed.Load()
	return f == nil || time.Since(f.at) > 30*time.Second
}

func (b *base) account() (Account, error) {
	b.mu.RLock()
	defer b.mu.RUnlock()
	if b.acct == nil {
		return Account{}, ErrNotLinked
	}
	return *b.acct, nil
}

// note keeps how a call went: only failing to reach the server makes it not ready.
func (b *base) note(err error) {
	switch {
	case err == nil:
		b.failed.Store(nil)
	case errors.Is(err, ErrUnreachable) || errors.Is(err, ErrTimeout):
		b.failed.Store(&failure{err: err, at: time.Now()})
	}
}

// View is the server as the pages see it.
func (b *base) View() View {
	v := View{Kind: b.kind, Name: b.name, Ready: b.Ready()}
	b.mu.RLock()
	if a := b.acct; a != nil {
		v.Linked, v.URL, v.User, v.Key, v.ServerName, v.ServerVersion, v.LinkedMS = true, a.URL, a.User, a.Key, a.ServerName, a.ServerVersion, a.LinkedMS
	}
	b.mu.RUnlock()
	if f := b.failed.Load(); f != nil && v.Linked {
		v.Error = f.err.Error()
	}
	return v
}

// load reads the account kept on disk; none is fine.
func (b *base) load() error {
	raw, err := os.ReadFile(b.path)
	if errors.Is(err, fs.ErrNotExist) {
		return nil
	}
	if err != nil {
		return err
	}
	var a Account
	if err := json.Unmarshal(raw, &a); err != nil {
		return err
	}
	if a.URL == "" || a.Token == "" {
		return nil
	}
	b.mu.Lock()
	b.acct = &a
	b.mu.Unlock()
	return nil
}

// keep writes the account, readable by this program only, and uses it from now on.
func (b *base) keep(a Account) error {
	raw, err := json.MarshalIndent(a, "", "  ")
	if err != nil {
		return err
	}
	if err := os.MkdirAll(filepath.Dir(b.path), 0o700); err != nil {
		return err
	}
	tmp := b.path + ".tmp"
	if err := os.WriteFile(tmp, raw, 0o600); err != nil {
		return err
	}
	if err := os.Rename(tmp, b.path); err != nil {
		return err
	}
	b.mu.Lock()
	b.acct = &a
	b.mu.Unlock()
	b.failed.Store(nil)
	return nil
}

// forget drops the account.
func (b *base) forget() error {
	b.mu.Lock()
	b.acct = nil
	b.mu.Unlock()
	b.failed.Store(nil)
	if err := os.Remove(b.path); err != nil && !errors.Is(err, fs.ErrNotExist) {
		return err
	}
	return nil
}

// Base cleans what was typed into the root of the server: a scheme, no query, no slash at the end.
func Base(raw string) (*url.URL, error) {
	raw = strings.TrimSpace(raw)
	if raw != "" && !strings.Contains(raw, "://") {
		raw = "http://" + raw
	}
	u, err := url.Parse(raw)
	if err != nil || u.Scheme != "http" && u.Scheme != "https" || u.Hostname() == "" || u.User != nil {
		return nil, ErrAddress
	}
	u.RawQuery, u.Fragment = "", ""
	u.Path, u.RawPath = strings.TrimRight(u.Path, "/"), ""
	return u, nil
}

// httpClient reaches the user's own server. No overall timeout: songs stream for minutes.
func httpClient() *http.Client {
	tr := &http.Transport{DialContext: (&net.Dialer{Timeout: 5 * time.Second}).DialContext, TLSHandshakeTimeout: 5 * time.Second,
		ResponseHeaderTimeout: 30 * time.Second, MaxIdleConnsPerHost: 4, IdleConnTimeout: time.Minute, ForceAttemptHTTP2: true}
	return &http.Client{Transport: tr, CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }}
}

// reach turns a transport error into words that carry no address.
func reach(err error) error {
	var ue *url.Error
	if errors.As(err, &ue) && ue.Timeout() || errors.Is(err, context.DeadlineExceeded) {
		return ErrTimeout
	}
	return ErrUnreachable
}

// audio checks that a response is audio, not an error in words.
func audio(resp *http.Response) (*http.Response, error) {
	ct := strings.ToLower(resp.Header.Get("Content-Type"))
	if resp.StatusCode >= 300 || strings.Contains(ct, "json") || strings.Contains(ct, "xml") || strings.HasPrefix(ct, "text/") {
		resp.Body.Close()
		return nil, ErrRefused
	}
	return resp, nil
}

// image checks that a response is a picture.
func image(resp *http.Response) (*http.Response, error) {
	if resp.StatusCode != http.StatusOK || !strings.HasPrefix(strings.ToLower(resp.Header.Get("Content-Type")), "image/") {
		resp.Body.Close()
		return nil, errors.New("没有这张封面")
	}
	return resp, nil
}

// formats are the files speakers decode, by suffix or container.
var formats = map[string]string{"mp3": "mp3", "flac": "flac", "m4a": "m4a", "mp4": "m4a", "aac": "aac", "ogg": "ogg", "oga": "ogg", "wav": "wav"}

// format names a song's format the way the library does; "" when speakers cannot play it.
func format(suffix, codec string) string {
	f := formats[strings.ToLower(strings.TrimPrefix(suffix, "."))]
	if f == "m4a" && strings.EqualFold(codec, "alac") {
		return "alac"
	}
	if f == "ogg" && codec != "" && !strings.EqualFold(codec, "vorbis") {
		return "" // Opus and FLAC in Ogg: not every speaker plays them
	}
	return f
}

// added reads a time as the servers write it.
func added(s string) int64 {
	if s == "" {
		return 0
	}
	t, err := time.Parse(time.RFC3339Nano, s)
	if err != nil {
		return 0
	}
	return t.UnixMilli()
}
