package feiniu

import (
	"context"
	crand "crypto/rand"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"io/fs"
	"net"
	"net/http"
	"net/netip"
	"net/url"
	"os"
	"path/filepath"
	"regexp"
	"strconv"
	"strings"
	"sync"
	"time"
)

// Status is what the management page shows. It never contains the token.
type Status struct {
	Linked   bool      `json:"linked"`
	Base     string    `json:"base,omitempty"`
	User     string    `json:"user,omitempty"`
	Server   string    `json:"server,omitempty"`
	Version  string    `json:"version,omitempty"`
	LinkedAt time.Time `json:"linked_at,omitzero"`
	Expired  bool      `json:"expired"`
	Error    string    `json:"error,omitempty"`
	Code     bool      `json:"code"` // the NAS asks for an access code
}

// Manager holds the linked account. It is safe for concurrent use.
type Manager struct {
	path string

	mu      sync.RWMutex
	ses     *Session
	cl      *client
	expired bool
	lastErr string

	lyrMu  sync.Mutex
	lyrics map[string]string
}

// NewManager loads a previous session from path.
func NewManager(path string) (*Manager, error) {
	m := &Manager{path: path, lyrics: map[string]string{}}
	raw, err := os.ReadFile(path)
	if errors.Is(err, fs.ErrNotExist) {
		return m, nil
	}
	if err != nil {
		return nil, err
	}
	var s Session
	if err := json.Unmarshal(raw, &s); err != nil || s.Token == "" {
		return m, nil
	}
	m.ses, m.cl = &s, newClient(s.Base, s.Token, s.Cert)
	m.cl.gate = newGate(s.Code)
	return m, nil
}

// Base normalises the address of the NAS entry point.
func Base(s string) (string, error) {
	s = strings.TrimSpace(s)
	if s == "" {
		return "", errors.New("请填飞牛地址")
	}
	implicitScheme := !strings.Contains(s, "://")
	if implicitScheme {
		if addr, err := netip.ParseAddr(s); err == nil {
			return httpsBase(addr.String(), defaultHTTPSPort), nil
		}
		s = "https://" + s
	}
	u, err := url.Parse(s)
	if err != nil || u.Hostname() == "" || u.User != nil || strings.HasSuffix(u.Host, ":") ||
		strings.Count(u.Host, ":") > 1 && !strings.HasPrefix(u.Host, "[") {
		return "", errors.New("飞牛地址不对，例如 https://192.168.1.10:5667")
	}
	host, port := u.Hostname(), u.Port()
	if implicitScheme && (port == "80" || port == "5666") {
		u.Scheme = "http"
	}
	switch u.Scheme {
	case "https":
		if port == "" {
			port = "443"
			if implicitScheme {
				port = defaultHTTPSPort
			}
		}
	case "http":
		if port == "" {
			port = "80"
		}
	default:
		return "", errors.New("飞牛地址只支持 HTTP 或 HTTPS")
	}
	number, err := strconv.Atoi(port)
	if err != nil || number < 1 || number > 65535 {
		return "", errors.New("飞牛的端口须在 1 到 65535 之间")
	}
	return (&url.URL{Scheme: u.Scheme, Host: net.JoinHostPort(host, port)}).String(), nil
}

func localHTTP(base string) bool {
	u, err := url.Parse(base)
	if err != nil || u.Scheme != "http" {
		return false
	}
	if strings.EqualFold(u.Hostname(), "localhost") {
		return true
	}
	ip, err := netip.ParseAddr(u.Hostname())
	return err == nil && (ip.Unmap().IsPrivate() || ip.Unmap().IsLoopback())
}

// Login links an account. The password is used once and not kept; the access code, where
// 飞牛 asks for one, is.
func (m *Manager) Login(ctx context.Context, base, user, password, code string) error {
	rawBase := strings.TrimSpace(base)
	base, err := Base(base)
	if err != nil {
		return err
	}
	user = strings.TrimSpace(user)
	if user == "" || password == "" {
		return errors.New("请填飞牛音乐的用户名和密码")
	}
	inspect := func(at string, timeout time.Duration) (string, systemConfig, string, error) {
		requestCtx := ctx
		if timeout > 0 {
			bounded, cancel := context.WithTimeout(ctx, timeout)
			defer cancel()
			requestCtx = bounded
		}
		probe := newClient(at, "", "")
		defer probe.http.CloseIdleConnections()
		probe.seen = new(string)
		info, _, err := probe.inspectSystem(requestCtx, true)
		return probe.base, info, *probe.seen, err
	}
	var fallback string
	var timeout time.Duration
	if u, err := url.Parse(rawBase); err == nil && u.Scheme == "https" && u.Port() == "" {
		fallback = httpsBase(u.Hostname(), defaultHTTPSPort)
		timeout = 5 * time.Second
	} else if !strings.Contains(rawBase, "://") {
		bare, parseErr := url.Parse("//" + rawBase)
		if _, ipErr := netip.ParseAddr(rawBase); ipErr == nil || parseErr == nil && bare.Port() == "" {
			entry, _ := url.Parse(base)
			fallback = (&url.URL{Scheme: "http", Host: net.JoinHostPort(entry.Hostname(), "80")}).String()
			timeout = 5 * time.Second
		}
	}
	base, info, pin, err := inspect(base, timeout)
	if fallback != "" && err != nil && !errors.Is(err, ErrGate) && ctx.Err() == nil {
		otherBase, otherInfo, otherPin, otherErr := inspect(fallback, timeout)
		if otherErr == nil || errors.Is(otherErr, ErrGate) {
			base, info, pin, err = otherBase, otherInfo, otherPin, otherErr
		} else if strings.HasPrefix(fallback, "http://") {
			return fmt.Errorf("默认 HTTPS 和 HTTP 80 都没连上。请填写浏览器打开飞牛音乐时使用的完整地址（HTTP 入口：%v）", otherErr)
		}
	}
	if strings.HasPrefix(base, "http://") {
		if ctx.Err() != nil {
			return ctx.Err()
		}
		if err != nil && !errors.Is(err, ErrGate) && !errors.Is(err, ErrAuth) &&
			!errors.Is(err, errHTMLReply) && !errors.Is(err, errForbidden) {
			return err
		}
		if !localHTTP(base) {
			return errors.New("这个地址只提供 HTTP。请使用飞牛的 HTTPS 地址，或用局域网 IP 填写 HTTP 地址")
		}
		if err == nil && !info.identified() {
			return errors.New("这个 HTTP 地址没有返回可识别的飞牛音乐信息，请核对端口")
		}
		if !strings.HasPrefix(strings.ToLower(rawBase), "http://") {
			return errors.New("这个端口提供的是 HTTP。确认在可信局域网后，请在地址开头明确填写 http:// 再连接")
		}
	}
	m.mu.RLock()
	if code == "" && m.ses != nil {
		if saved, err := Base(m.ses.Base); err == nil && saved == base {
			code = m.ses.Code
		}
	}
	m.mu.RUnlock()
	if err != nil {
		switch {
		case strings.TrimSpace(code) != "" && (errors.Is(err, ErrGate) || errors.Is(err, ErrAuth) ||
			errors.Is(err, errHTMLReply) || errors.Is(err, errForbidden)):
		case errors.Is(err, ErrAuth):
			return errors.New("这个地址要求验证。请核对飞牛的地址和端口，开启了访问码就填上再连接")
		default:
			return err
		}
	}
	// From here on only the certificate just seen is accepted.
	c := newClient(base, "", pin)
	defer c.http.CloseIdleConnections()
	c.gate = newGate(code)
	name, version := info.Name, info.Version
	if name == "" && version == "" {
		if name, version, err = c.system(ctx); err != nil {
			return err
		}
	}
	b := make([]byte, 16)
	crand.Read(b)
	s := Session{Base: base, User: user, DeviceID: hex.EncodeToString(b), Cert: pin, LinkedAt: time.Now().UTC(), Server: name, Version: version}
	if s.Token, err = c.login(ctx, user, password, s.DeviceID); err != nil {
		return err
	}
	cl := newClient(base, s.Token, pin)
	cl.gate = c.gate
	if _, err := cl.songs(ctx, 1, 1); err != nil {
		return err
	}
	if c.gate.n > 0 {
		s.Code = c.gate.code
	}
	raw, _ := json.Marshal(s)
	if err := os.MkdirAll(filepath.Dir(m.path), 0o700); err != nil {
		return err
	}
	tmp := m.path + ".tmp"
	if err := os.WriteFile(tmp, raw, 0o600); err != nil {
		return err
	}
	if err := os.Rename(tmp, m.path); err != nil {
		return err
	}
	m.mu.Lock()
	m.ses, m.cl, m.expired, m.lastErr = &s, cl, false, ""
	m.mu.Unlock()
	return nil
}

// Logout forgets the session.
func (m *Manager) Logout(ctx context.Context) error {
	m.mu.Lock()
	cl := m.cl
	m.ses, m.cl, m.expired, m.lastErr = nil, nil, false, ""
	m.mu.Unlock()
	if cl != nil {
		ctx, cancel := context.WithTimeout(ctx, 5*time.Second)
		defer cancel()
		_ = cl.call(ctx, http.MethodPost, "/user/logout", nil, map[string]string{}, nil)
	}
	if err := os.Remove(m.path); err != nil && !errors.Is(err, fs.ErrNotExist) {
		return err
	}
	return nil
}

// Status reports the link.
func (m *Manager) Status() Status {
	m.mu.RLock()
	defer m.mu.RUnlock()
	if m.ses == nil {
		return Status{}
	}
	s := m.ses
	return Status{Linked: true, Base: s.Base, User: s.User, Server: s.Server, Version: s.Version, LinkedAt: s.LinkedAt, Expired: m.expired, Error: m.lastErr, Code: s.Code != ""}
}

// Linked reports whether an account is linked (it may have expired).
func (m *Manager) Linked() bool {
	m.mu.RLock()
	defer m.mu.RUnlock()
	return m.ses != nil
}

// Ready reports whether audio can be expected to open.
func (m *Manager) Ready() bool {
	m.mu.RLock()
	defer m.mu.RUnlock()
	return m.cl != nil && !m.expired
}

func (m *Manager) client() (*client, error) {
	m.mu.RLock()
	defer m.mu.RUnlock()
	if m.cl == nil {
		return nil, ErrNotLinked
	}
	return m.cl, nil
}

// note keeps the link's state up to date with the outcome of a call made on c.
func (m *Manager) note(c *client, err error) {
	if errors.Is(err, context.Canceled) {
		return
	}
	m.mu.Lock()
	defer m.mu.Unlock()
	if m.cl != c {
		return
	}
	if err == nil {
		m.expired, m.lastErr = false, ""
		return
	}
	m.lastErr = err.Error()
	if errors.Is(err, ErrAuth) || errors.Is(err, ErrCert) || errors.Is(err, ErrGate) || errors.Is(err, ErrGateCode) {
		m.expired = true
	}
}

// Run looks again whether a login that was refused works after all: 飞牛音乐 also refuses
// while it starts.
func (m *Manager) Run(ctx context.Context) {
	t := time.NewTicker(time.Minute)
	defer t.Stop()
	for {
		select {
		case <-ctx.Done():
			return
		case <-t.C:
		}
		if st := m.Status(); st.Linked && st.Expired {
			c, cancel := context.WithTimeout(ctx, 15*time.Second)
			m.Songs(c, 1, 1)
			cancel()
		}
	}
}

// Songs reads one page of the library.
func (m *Manager) Songs(ctx context.Context, page, size int) ([]Song, int, error) {
	c, err := m.client()
	if err != nil {
		return nil, 0, err
	}
	p, err := c.songs(ctx, page, size)
	m.note(c, err)
	return p.List, p.Total, err
}

// RecentSongs 按入库时间倒序拉取最新曲目。
func (m *Manager) RecentSongs(ctx context.Context, size int) ([]Song, error) {
	c, err := m.client()
	if err != nil {
		return nil, err
	}
	p, err := c.recentSongs(ctx, max(size, 1))
	m.note(c, err)
	return p.List, err
}

// TriggerScan 通知飞牛音乐立即对所有共享曲库执行增量扫描。
func (m *Manager) TriggerScan(ctx context.Context) error {
	c, err := m.client()
	if err != nil {
		return err
	}
	err = c.call(ctx, http.MethodPost, "/shared-library/scan-all", nil, map[string]any{}, nil)
	var refused *APIError
	if errors.As(err, &refused) {
		return err
	}
	m.note(c, err)
	return err
}

// Favorite adds a track to the account's favourites, or takes it out.
func (m *Manager) Favorite(ctx context.Context, guid string, on bool) error {
	c, err := m.client()
	if err != nil {
		return err
	}
	path := "/favorite-track/delete"
	if on {
		path = "/favorite-track/create"
	}
	err = c.call(ctx, http.MethodPost, path, nil, map[string]string{"trackGUID": guid}, nil)
	var refused *APIError
	if errors.As(err, &refused) {
		return err // about this song, not the link
	}
	m.note(c, err)
	return err
}

var idRe = regexp.MustCompile(`^[A-Za-z0-9_-]{1,64}$`)

// Cover opens a cover image.
func (m *Manager) Cover(ctx context.Context, id string, size string) (*http.Response, error) {
	c, err := m.client()
	if err != nil {
		return nil, err
	}
	if !idRe.MatchString(id) {
		return nil, errors.New("bad cover id")
	}
	q := url.Values{"coverId": {id}}
	if size != "" {
		q.Set("size", size)
	}
	return c.media(ctx, c.http, "/static/cover", q, "")
}

// Lyrics returns a track's lyrics, usually LRC ("" = none).
func (m *Manager) Lyrics(ctx context.Context, guid string) (string, error) {
	m.lyrMu.Lock()
	if l, ok := m.lyrics[guid]; ok {
		m.lyrMu.Unlock()
		return l, nil
	}
	m.lyrMu.Unlock()
	c, err := m.client()
	if err != nil {
		return "", err
	}
	l, err := c.lyrics(ctx, guid)
	m.note(c, err)
	if err != nil {
		return "", err
	}
	m.lyrMu.Lock()
	if len(m.lyrics) > 200 {
		clear(m.lyrics)
	}
	m.lyrics[guid] = l
	m.lyrMu.Unlock()
	return l, nil
}

// Open opens a track's audio.
func (m *Manager) Open(ctx context.Context, guid, rng string) (*http.Response, error) {
	c, err := m.client()
	if err != nil {
		return nil, err
	}
	resp, err := c.media(ctx, c.audio, "/track/stream", url.Values{"guid": {guid}}, rng)
	m.note(c, err)
	return resp, err
}

// Playable checks that a track's audio opens, by its first byte.
func (m *Manager) Playable(ctx context.Context, guid string) bool {
	resp, err := m.Open(ctx, guid, "bytes=0-0")
	if err != nil {
		return false
	}
	defer resp.Body.Close()
	n, _ := io.CopyN(io.Discard, resp.Body, 1)
	return n == 1
}
