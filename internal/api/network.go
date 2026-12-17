package api

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/netip"
	"net/url"
	"os"
	"slices"
	"strconv"
	"strings"
	"sync"
	"time"

	"trackferry/internal/store"
)

// 内外网双地址持久化设置键（不进入可移植配置备份，换机器后通常不同）。
const (
	SettingHomeURL      = "network.home_url"
	SettingAwayURL      = "network.away_url"
	SettingAwayClientOK = "network.away_client_ok"
	SettingAwayStreamOK = "network.away_stream_ok"
	SettingAwayVerified = "network.away_verified"
	SettingAwayHTTPOK   = "network.away_http_ok"
	// 新地址还没验证时，各设备继续用的上一个地址及其可用能力（"client,stream"）。
	settingAwayPrevURL = "network.away_prev_url"
	settingAwayPrevOK  = "network.away_prev_ok"
	// 管理员删除过的在外地址，逗号分隔。客户端只清掉列在这里的，用户自己填的不动。
	settingAwayRemoved = "network.away_removed"
)

// NetworkConfig 描述服务端当前的在家/在外地址及各自可用能力。
type NetworkConfig struct {
	HomeURL      string       `json:"home_url"`
	AwayURL      string       `json:"away_url"`
	AwayClientOK bool         `json:"away_client_ok"`
	AwayStreamOK bool         `json:"away_stream_ok"`
	AwayVerified bool         `json:"away_verified"`
	AwayHTTPOK   bool         `json:"away_http_ok,omitempty"`
	Prev         *awayAddress `json:"-"` // 新地址验证通过前继续用的旧地址
	Removed      []string     `json:"-"`
	LegacyOnly   bool         `json:"-"` // 尚未迁移为新双地址键，当前来自旧 public_url / TRACKFERRY_URL
}

type awayAddress struct {
	URL                string
	ClientOK, StreamOK bool
}

// inUse 是各设备现在该用的在外地址：新地址验证通过前仍是旧的。
func (c NetworkConfig) inUse() awayAddress {
	if !c.AwayVerified && c.Prev != nil {
		return *c.Prev
	}
	return awayAddress{c.AwayURL, c.AwayClientOK, c.AwayStreamOK}
}

// HasBoth 报告是否同时配置了在家和在外两个不同地址。
func (c NetworkConfig) HasBoth() bool {
	return c.HomeURL != "" && c.AwayURL != "" && c.HomeURL != c.AwayURL
}

// ClientAwayURL 返回可安全下发给手机和电脑的在外地址（仅在客户端接口可用时下发）。
func (c NetworkConfig) ClientAwayURL() string {
	if a := c.inUse(); a.ClientOK {
		return a.URL
	}
	return ""
}

// StreamAwayURL 返回可供音箱取歌的在外地址（仅在取歌路径可用时提供）。
func (c NetworkConfig) StreamAwayURL() string {
	if a := c.inUse(); a.StreamOK {
		return a.URL
	}
	return ""
}

var cgnatPrefix = netip.MustParsePrefix("100.64.0.0/10")

// IsHomeAddress 按字面归类地址属于「在家」还是「在外」。
// 内网 IP、链路本地、CGNAT 组网地址（Tailscale/ZeroTier 等）、.local/.lan/.ts.net 等视为在家，其余视为在外。
func IsHomeAddress(raw string) bool {
	s := strings.TrimSpace(raw)
	if s == "" {
		return false
	}
	if !strings.Contains(s, "://") {
		s = "http://" + s
	}
	u, err := url.Parse(s)
	if err != nil {
		return false
	}
	host := strings.ToLower(strings.TrimSuffix(strings.TrimSpace(u.Hostname()), "."))
	if host == "" {
		return false
	}
	if addr, err := netip.ParseAddr(host); err == nil {
		addr = addr.Unmap()
		if addr.IsLoopback() || addr.IsPrivate() || addr.IsLinkLocalUnicast() || addr.IsLinkLocalMulticast() {
			return true
		}
		if addr.Is4() && cgnatPrefix.Contains(addr) {
			return true
		}
		return false
	}
	if host == "localhost" || !strings.Contains(host, ".") {
		return true
	}
	for _, suf := range []string{".local", ".lan", ".home", ".home.arpa", ".internal", ".ts.net"} {
		if strings.HasSuffix(host, suf) {
			return true
		}
	}
	return false
}

// MaskAwayURL 将外网域名或公网 IP 打码，防止完整外网地址泄露进运行日志。
func MaskAwayURL(raw string) string {
	s := strings.TrimSpace(raw)
	if s == "" {
		return ""
	}
	u, err := url.Parse(s)
	if err != nil || u.Hostname() == "" {
		return "***"
	}
	host := u.Hostname()
	var masked string
	if addr, err := netip.ParseAddr(host); err == nil {
		if addr.Is4() {
			p := strings.Split(addr.String(), ".")
			if len(p) == 4 {
				masked = p[0] + ".*.*." + p[3]
			}
		}
		if masked == "" {
			masked = "ip***"
		}
	} else {
		parts := strings.Split(host, ".")
		for i, part := range parts {
			if i == len(parts)-1 && len(parts) > 1 {
				continue
			}
			rs := []rune(part)
			if len(rs) <= 2 {
				parts[i] = "*"
			} else {
				parts[i] = string(rs[0]) + "***"
			}
		}
		masked = strings.Join(parts, ".")
	}
	if port := u.Port(); port != "" {
		return u.Scheme + "://" + masked + ":" + port
	}
	return u.Scheme + "://" + masked
}

// LoadNetworkConfig 读取当前双地址配置，并自动兼容升级前的旧 public_url / TRACKFERRY_URL。
func (s *Server) LoadNetworkConfig(ctx context.Context) NetworkConfig {
	var cfg NetworkConfig
	if s.Store != nil {
		if v, err := s.Store.Setting(ctx, SettingHomeURL); err == nil {
			cfg.HomeURL = strings.TrimRight(strings.TrimSpace(v), "/")
		}
		if v, err := s.Store.Setting(ctx, SettingAwayURL); err == nil {
			cfg.AwayURL = strings.TrimRight(strings.TrimSpace(v), "/")
		}
		if v, err := s.Store.Setting(ctx, SettingAwayClientOK); err == nil {
			cfg.AwayClientOK = v == "1"
		}
		if v, err := s.Store.Setting(ctx, SettingAwayStreamOK); err == nil {
			cfg.AwayStreamOK = v == "1"
		}
		if v, err := s.Store.Setting(ctx, SettingAwayVerified); err == nil {
			cfg.AwayVerified = v == "1"
		}
		if v, err := s.Store.Setting(ctx, SettingAwayHTTPOK); err == nil {
			cfg.AwayHTTPOK = v == "1"
		}
		if v, err := s.Store.Setting(ctx, settingAwayPrevURL); err == nil && v != "" {
			ok, _ := s.Store.Setting(ctx, settingAwayPrevOK)
			cfg.Prev = &awayAddress{v, strings.Contains(ok, "client"), strings.Contains(ok, "stream")}
		}
		if v, err := s.Store.Setting(ctx, settingAwayRemoved); err == nil && v != "" {
			cfg.Removed = strings.Split(v, ",")
		}
	}
	if cfg.HomeURL == "" && cfg.AwayURL == "" {
		if legacy := s.publicURL(ctx); legacy != "" {
			if IsHomeAddress(legacy) {
				cfg.LegacyOnly = true
				cfg.HomeURL = legacy
			} else if !slices.Contains(cfg.Removed, legacy) {
				// 旧公网地址可能只开放了取歌路径：先只给音箱用，待客户端检测通过后再下发给手机和电脑。
				cfg.LegacyOnly = true
				cfg.AwayURL = legacy
				cfg.AwayStreamOK = true
				cfg.AwayClientOK = false
				cfg.AwayVerified = true
			}
		}
	}
	return cfg
}

// SyncStreamBases 将最新的在家/在外地址同步到音频流服务。
func (s *Server) SyncStreamBases(ctx context.Context) {
	if s.Stream == nil {
		return
	}
	cfg := s.LoadNetworkConfig(ctx)
	home := cfg.HomeURL
	away := cfg.StreamAwayURL()
	fallback := ""
	if home != "" {
		fallback = home
	} else if away != "" {
		fallback = away
	} else if cfg.LegacyOnly {
		if legacy := s.publicURL(ctx); legacy != "" && !slices.Contains(cfg.Removed, legacy) {
			fallback = legacy
		}
	}
	s.Stream.SetBases(home, away, fallback)
}

// clientNetwork 是登录后下发给手机、电脑和电视的线路信息。
func (s *Server) clientNetwork(cfg NetworkConfig) map[string]any {
	removed := cfg.Removed
	if removed == nil {
		removed = []string{}
	}
	return map[string]any{
		"home_url":       cfg.HomeURL,
		"away_url":       cfg.ClientAwayURL(),
		"away_client_ok": cfg.inUse().ClientOK,
		"away_removed":   removed,
		"can_transcode":  s.canMP3(),
	}
}

func (s *Server) broadcastNetworkChanged(ctx context.Context) {
	if s.Live == nil {
		return
	}
	cfg := s.LoadNetworkConfig(ctx)
	s.Live.Broadcast("network_changed", s.clientNetwork(cfg))
}

// --- 双检逻辑 ---

type networkCheckResult struct {
	URL          string `json:"url"`
	Status       string `json:"status"` // both_ok | stream_only | client_only | other_service | unreachable
	ClientOK     bool   `json:"client_ok"`
	StreamOK     bool   `json:"stream_ok"`
	OtherService bool   `json:"other_service,omitempty"`
	InsecureHTTP bool   `json:"insecure_http,omitempty"`
	CanSave      bool   `json:"can_save"`
	NeedsVerify  bool   `json:"needs_verify,omitempty"`
	Message      string `json:"message"`
	Detail       string `json:"detail,omitempty"`
	MS           int64  `json:"ms"`
}

func normaliseAwayInput(raw string) (explicitScheme bool, clean string, err error) {
	v := strings.TrimSpace(raw)
	if v == "" {
		return false, "", errors.New("填一个在外面能打开 TrackFerry 的网址，例如 https://music.example.com")
	}
	explicitScheme = strings.Contains(v, "://")
	if !explicitScheme {
		v = "https://" + v
	}
	clean, err = normalisePublicURL(v)
	return explicitScheme, clean, err
}

func (s *Server) probeClientPing(ctx context.Context, base, wantServerID string) (ok, other, reached bool, detail string) {
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, base+clientAPI+"/ping", nil)
	if err != nil {
		return false, false, false, err.Error()
	}
	res, err := probeClient.Do(req)
	if err != nil {
		return false, false, false, err.Error()
	}
	defer res.Body.Close()
	body, _ := io.ReadAll(io.LimitReader(res.Body, 4096))
	if res.StatusCode == http.StatusOK {
		var payload struct {
			ServerID string `json:"server_id"`
		}
		if json.Unmarshal(body, &payload) == nil && payload.ServerID != "" {
			if payload.ServerID == wantServerID {
				return true, false, true, ""
			}
			return false, true, true, "返回了另一台 TrackFerry 的标识"
		}
		return false, true, true, "返回的不是 TrackFerry 接口"
	}
	return false, false, true, fmt.Sprintf("HTTP %d", res.StatusCode)
}

func (s *Server) probeStreamPath(ctx context.Context, base string) (ok, other, reached bool, detail string) {
	nonce := newProbe()
	defer dropProbe(nonce)
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, base+"/stream/_probe/"+nonce, nil)
	if err != nil {
		return false, false, false, err.Error()
	}
	res, err := probeClient.Do(req)
	if err != nil {
		return false, false, false, err.Error()
	}
	defer res.Body.Close()
	body, _ := io.ReadAll(io.LimitReader(res.Body, 256))
	if res.StatusCode == http.StatusOK {
		if strings.TrimSpace(string(body)) == "trackferry:"+nonce {
			return true, false, true, ""
		}
		return false, true, true, "取歌路径返回了别的服务内容"
	}
	return false, false, true, fmt.Sprintf("HTTP %d", res.StatusCode)
}

func (s *Server) runDualCheck(ctx context.Context, base, wantServerID string) (networkCheckResult, bool) {
	start := time.Now()
	cctx, cancel := context.WithTimeout(ctx, 6*time.Second)
	defer cancel()

	var (
		clientOK, clientOther, clientReached bool
		streamOK, streamOther, streamReached bool
		clientDetail, streamDetail           string
		wg                                   sync.WaitGroup
	)
	wg.Add(2)
	go func() {
		defer wg.Done()
		clientOK, clientOther, clientReached, clientDetail = s.probeClientPing(cctx, base, wantServerID)
	}()
	go func() {
		defer wg.Done()
		streamOK, streamOther, streamReached, streamDetail = s.probeStreamPath(cctx, base)
	}()
	wg.Wait()

	res := networkCheckResult{
		URL:          base,
		ClientOK:     clientOK,
		StreamOK:     streamOK,
		InsecureHTTP: strings.HasPrefix(base, "http://") && !IsHomeAddress(base),
		MS:           time.Since(start).Milliseconds(),
	}
	reached := clientReached || streamReached
	switch {
	case clientOK && streamOK:
		res.Status = "both_ok"
		res.CanSave = true
		res.Message = "可以用"
		if res.InsecureHTTP {
			res.Message = "能用，但没有加密，密码可能被看到"
		}
	case !clientOK && streamOK:
		res.Status = "stream_only"
		res.CanSave = true
		res.Message = "音箱能用，手机和电脑还不行：这个网址只开放了取歌"
	case clientOK && !streamOK:
		res.Status = "client_only"
		res.CanSave = true
		res.Message = "手机和电脑能用，外地音箱还不行：取歌路径没有开放"
	case clientOther || streamOther:
		res.Status = "other_service"
		res.OtherService = true
		res.CanSave = false
		res.Message = "这个网址打开的不是这台 TrackFerry"
	default:
		res.Status = "unreachable"
		res.CanSave = false
		res.NeedsVerify = true
		res.Message = "从家里连不上。可能是网址不对，也可能是路由器不支持从家里访问自己的外网地址。用手机流量试试就知道"
		if clientDetail != "" {
			res.Detail = clientDetail
		} else {
			res.Detail = streamDetail
		}
	}
	return res, reached
}

func (s *Server) networkCheck(w http.ResponseWriter, r *http.Request) {
	var req struct {
		URL string `json:"url"`
	}
	if !readJSON(w, r, &req) {
		return
	}
	explicitScheme, candidate, err := normaliseAwayInput(req.URL)
	if err != nil {
		writeError(w, http.StatusBadRequest, "bad_url", err.Error())
		return
	}
	serverID, err := s.Store.ServerID(r.Context())
	if err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	res, reached := s.runDualCheck(r.Context(), candidate, serverID)
	// 仅在用户没写协议且 HTTPS 完全连不上时，再尝试 HTTP；显式写 https:// 绝不自动降级。
	if !explicitScheme && !reached && strings.HasPrefix(candidate, "https://") {
		httpCandidate := "http://" + strings.TrimPrefix(candidate, "https://")
		resHTTP, reachedHTTP := s.runDualCheck(r.Context(), httpCandidate, serverID)
		if reachedHTTP || resHTTP.ClientOK || resHTTP.StreamOK || resHTTP.OtherService {
			res = resHTTP
		}
	}
	writeJSON(w, http.StatusOK, res)
}

// --- 一次性手机验证二维码页 ---

type awayVerifySession struct {
	id        string
	token     string
	url       string
	createdAt time.Time
	expiresAt time.Time
	verified  bool
	probe     string // 检查页顺带取一次的取歌路径口令
	streamOK  bool   // 手机也取到了
}

const (
	awayVerifyTTL = 10 * time.Minute
	awayVerifyMax = 32
)

var (
	awayVerifyMu      sync.Mutex
	awayVerifyByID    = map[string]*awayVerifySession{}
	awayVerifyByToken = map[string]*awayVerifySession{}
)

func pruneAwayVerifyLocked(now time.Time) {
	for id, v := range awayVerifyByID {
		if now.After(v.expiresAt) {
			delete(awayVerifyByID, id)
			delete(awayVerifyByToken, v.token)
			dropProbe(v.probe)
		}
	}
	for len(awayVerifyByID) >= awayVerifyMax {
		var oldest *awayVerifySession
		for _, v := range awayVerifyByID {
			if oldest == nil || v.createdAt.Before(oldest.createdAt) {
				oldest = v
			}
		}
		if oldest == nil {
			break
		}
		delete(awayVerifyByID, oldest.id)
		delete(awayVerifyByToken, oldest.token)
		dropProbe(oldest.probe)
	}
}

// markVerifyStream 记下手机经在外地址取到了取歌路径。
func markVerifyStream(nonce string) {
	awayVerifyMu.Lock()
	defer awayVerifyMu.Unlock()
	for _, v := range awayVerifyByID {
		if v.probe == nonce {
			v.streamOK = true
		}
	}
}

func (s *Server) networkVerifyStart(w http.ResponseWriter, r *http.Request) {
	var req struct {
		URL string `json:"url"`
	}
	if !readJSON(w, r, &req) {
		return
	}
	_, clean, err := normaliseAwayInput(req.URL)
	if err != nil {
		writeError(w, http.StatusBadRequest, "bad_url", err.Error())
		return
	}
	id, err := randomHex(12)
	if err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	tok, err := randomHex(16)
	if err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	now := time.Now()
	sess := &awayVerifySession{
		id:        id,
		token:     tok,
		url:       clean,
		createdAt: now,
		expiresAt: now.Add(awayVerifyTTL),
		probe:     newProbe(),
	}
	awayVerifyMu.Lock()
	pruneAwayVerifyLocked(now)
	awayVerifyByID[sess.id] = sess
	awayVerifyByToken[sess.token] = sess
	awayVerifyMu.Unlock()

	writeJSON(w, http.StatusOK, map[string]any{
		"id":         sess.id,
		"verify_url": clean + "/api/network/verify/" + sess.token,
		"expires_at": sess.expiresAt.UTC().Format(time.RFC3339),
	})
}

func (s *Server) networkVerifyStatus(w http.ResponseWriter, r *http.Request) {
	id := strings.TrimSpace(r.PathValue("id"))
	now := time.Now()
	awayVerifyMu.Lock()
	pruneAwayVerifyLocked(now)
	sess, ok := awayVerifyByID[id]
	verified := ok && sess.verified
	streamOK := ok && sess.streamOK
	awayVerifyMu.Unlock()

	writeJSON(w, http.StatusOK, map[string]any{
		"verified":  verified,
		"stream_ok": streamOK,
		"expired":   !ok,
	})
}

// networkVerifyPage 是给手机流量扫码访问的一次性检查页（免登录，不泄露地址、账号或版本号）。
func (s *Server) networkVerifyPage(w http.ResponseWriter, r *http.Request) {
	tok := strings.TrimSpace(r.PathValue("token"))
	now := time.Now()
	awayVerifyMu.Lock()
	pruneAwayVerifyLocked(now)
	sess, ok := awayVerifyByToken[tok]
	var id, probe string
	if ok {
		sess.verified = true
		id, probe = sess.id, sess.probe
	}
	awayVerifyMu.Unlock()

	w.Header().Set("Cache-Control", "no-store")
	w.Header().Set("X-Robots-Tag", "noindex, nofollow")
	if !ok {
		w.Header().Set("Content-Type", "text/plain; charset=utf-8")
		w.WriteHeader(http.StatusNotFound)
		_, _ = io.WriteString(w, "这个验证链接已失效或已过期。")
		return
	}
	if s.Live != nil {
		s.Live.Broadcast("network_verify", map[string]any{
			"id":       id,
			"verified": true,
		})
	}
	w.Header().Set("Content-Type", "text/html; charset=utf-8")
	w.WriteHeader(http.StatusOK)
	_, _ = io.WriteString(w, `<!doctype html><html lang="zh-CN"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>连接检查</title><style>body{margin:0;min-height:100vh;display:grid;place-items:center;background:#0e1518;color:#eef3f5;font-family:-apple-system,BlinkMacSystemFont,"PingFang SC",sans-serif;padding:24px;text-align:center}.card{max-width:340px;padding:28px 24px;border-radius:18px;background:rgba(255,255,255,.06);border:1px solid rgba(255,255,255,.1)}.ok{width:44px;height:44px;margin:0 auto 14px;border-radius:50%;display:grid;place-items:center;background:rgba(62,201,134,.18);color:#5be0a1;font-size:22px}h1{margin:0 0 8px;font-size:18px;font-weight:600}p{margin:0;font-size:14px;line-height:1.6;color:rgba(238,243,245,.75)}</style></head><body><div class="card"><div class="ok">✓</div><h1>能打开，可以回去继续了</h1><p>已通知原页面，现在可以关闭此页。</p></div><img src="/stream/_probe/`+probe+`" alt="" width="0" height="0"></body></html>`)
}

// --- 状态查询与保存 ---

type networkDeviceStatus struct {
	ID            string `json:"id"`
	Name          string `json:"name"`
	Platform      string `json:"platform"`
	AppVersion    string `json:"app_version,omitempty"`
	Status        string `json:"status"` // ready | need_open | need_update
	SyncedAwayURL string `json:"synced_away_url,omitempty"`
	LastSeenAt    string `json:"last_seen_at,omitempty"`
}

func requestOriginURL(r *http.Request) string {
	host := strings.TrimSpace(r.Header.Get("X-Forwarded-Host"))
	if i := strings.Index(host, ","); i >= 0 {
		host = strings.TrimSpace(host[:i])
	}
	if host == "" {
		host = strings.TrimSpace(r.Host)
	}
	if host == "" {
		return ""
	}
	scheme := strings.TrimSpace(r.Header.Get("X-Forwarded-Proto"))
	if i := strings.Index(scheme, ","); i >= 0 {
		scheme = strings.TrimSpace(scheme[:i])
	}
	if scheme != "http" && scheme != "https" {
		if r.TLS != nil {
			scheme = "https"
		} else {
			scheme = "http"
		}
	}
	return scheme + "://" + host
}

func sameHost(a, b string) bool {
	ua, errA := url.Parse(a)
	ub, errB := url.Parse(b)
	if errA != nil || errB != nil {
		return false
	}
	ha, hb := strings.ToLower(ua.Hostname()), strings.ToLower(ub.Hostname())
	return ha != "" && ha == hb
}

// normalizedPort 返回 URL 的规范化端口（http 默认 80，https 默认 443）。
func normalizedPort(u *url.URL) string {
	if p := u.Port(); p != "" {
		return p
	}
	switch strings.ToLower(u.Scheme) {
	case "http":
		return "80"
	case "https":
		return "443"
	default:
		return ""
	}
}

// sameOriginURL 严格比对两个地址的协议、主机与规范化端口，用于验证新保存的在外地址确实被连入。
func sameOriginURL(a, b string) bool {
	ua, errA := url.Parse(strings.TrimSpace(a))
	ub, errB := url.Parse(strings.TrimSpace(b))
	if errA != nil || errB != nil {
		return false
	}
	sa, sb := strings.ToLower(ua.Scheme), strings.ToLower(ub.Scheme)
	ha, hb := strings.ToLower(ua.Hostname()), strings.ToLower(ub.Hostname())
	if sa == "" || ha == "" || sa != sb || ha != hb {
		return false
	}
	return normalizedPort(ua) == normalizedPort(ub)
}

// openedBy 报告 origin 是不是 base 这条线路（用于区分在家/在外）。在家、在外用同一个域名时再比端口。
func openedBy(origin, base, other string) bool {
	if !sameHost(origin, base) {
		return false
	}
	if !sameHost(base, other) {
		return true
	}
	a, _ := url.Parse(origin)
	b, _ := url.Parse(base)
	return normalizedPort(a) == normalizedPort(b)
}

func (s *Server) currentRouteOf(r *http.Request, cfg NetworkConfig) string {
	origin := requestOriginURL(r)
	if origin != "" {
		if openedBy(origin, cfg.AwayURL, cfg.HomeURL) || cfg.Prev != nil && openedBy(origin, cfg.Prev.URL, cfg.HomeURL) {
			return "away"
		}
		if sameHost(origin, cfg.HomeURL) {
			return "home"
		}
		if IsHomeAddress(origin) {
			return "home"
		}
		return "away"
	}
	if cfg.HomeURL != "" {
		return "home"
	}
	if cfg.AwayURL != "" {
		return "away"
	}
	return "home"
}

// localLANIPs 返回本机网卡上的私网 IPv4，不含 Docker 自己的网桥。
// 容器桥接网络下看不到 NAS 的地址，返回 nil，不误报换了 IP。
func localLANIPs() []string {
	ifaces, err := net.Interfaces()
	if err != nil {
		return nil
	}
	bridge := func(name string) bool {
		return strings.HasPrefix(name, "docker") || strings.HasPrefix(name, "br-") || strings.HasPrefix(name, "veth")
	}
	if _, err := os.Stat("/.dockerenv"); err == nil {
		// 容器里能看到 Docker 的网桥，才说明用的是 host 网络。
		if !slices.ContainsFunc(ifaces, func(i net.Interface) bool { return bridge(i.Name) }) {
			return nil
		}
	}
	var out []string
	for _, iface := range ifaces {
		if iface.Flags&net.FlagUp == 0 || iface.Flags&net.FlagLoopback != 0 || bridge(iface.Name) {
			continue
		}
		addrs, err := iface.Addrs()
		if err != nil {
			continue
		}
		for _, a := range addrs {
			if ipNet, ok := a.(*net.IPNet); ok {
				if ip4 := ipNet.IP.To4(); ip4 != nil && ip4.IsPrivate() {
					out = append(out, ip4.String())
				}
			}
		}
	}
	return out
}

func suggestNewHomeIP(homeURL string) string {
	if homeURL == "" {
		return ""
	}
	u, err := url.Parse(homeURL)
	if err != nil {
		return ""
	}
	addr, err := netip.ParseAddr(u.Hostname())
	if err != nil || !addr.Is4() || !addr.IsPrivate() {
		return ""
	}
	ips := localLANIPs()
	if len(ips) == 0 {
		return ""
	}
	cur := addr.String()
	for _, ip := range ips {
		if ip == cur {
			return ""
		}
	}
	newHost := ips[0]
	if port := u.Port(); port != "" {
		newHost += ":" + port
	}
	u.Host = newHost
	return strings.TrimRight(u.String(), "/")
}

func clientSupportsNetworkSync(d store.ClientDevice) bool {
	if d.SyncedAwayAt != "" {
		return true
	}
	v := strings.TrimPrefix(strings.TrimSpace(d.AppVersion), "v")
	if v == "" {
		return true
	}
	parts := strings.Split(v, ".")
	if len(parts) < 2 {
		return true
	}
	maj, err1 := strconv.Atoi(parts[0])
	minV, err2 := strconv.Atoi(strings.Split(parts[1], "-")[0])
	if err1 != nil || err2 != nil {
		return true
	}
	return maj > 1 || (maj == 1 && minV >= 25)
}

func (s *Server) networkDeviceStatuses(ctx context.Context, cfg NetworkConfig) []networkDeviceStatus {
	out := []networkDeviceStatus{}
	if s.Store == nil {
		return out
	}
	devs, err := s.Store.ClientDevices(ctx)
	if err != nil {
		return out
	}
	wantAway := cfg.ClientAwayURL()
	for _, d := range devs {
		if d.Platform == store.PlatformTV {
			continue
		}
		st := "need_open"
		if wantAway != "" && d.SyncedAwayURL == wantAway {
			st = "ready"
		} else if !clientSupportsNetworkSync(d) {
			st = "need_update"
		}
		out = append(out, networkDeviceStatus{
			ID:            d.ID,
			Name:          d.Name,
			Platform:      d.Platform,
			AppVersion:    d.AppVersion,
			Status:        st,
			SyncedAwayURL: d.SyncedAwayURL,
			LastSeenAt:    d.LastSeenAt,
		})
	}
	return out
}

func (s *Server) networkState(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	cfg := s.LoadNetworkConfig(ctx)
	s.maybeVerifyAwayFromRequest(r, &cfg)
	curRoute := s.currentRouteOf(r, cfg)
	p, _ := principalFromContext(ctx)
	canEdit := p.Role == store.RoleAdmin

	origin := requestOriginURL(r)
	suggestHome := ""
	ipChangedURL := ""
	if canEdit {
		// 4.5：只有公网地址而当前正通过局域网打开页面时，建议补上在家地址。
		if cfg.HomeURL == "" && cfg.AwayURL != "" && origin != "" && IsHomeAddress(origin) {
			if clean, err := normalisePublicURL(origin); err == nil {
				suggestHome = clean
			}
		}
		// 4.5：服务端发现在家地址已不是本机 IP 时，在连接里提示并给出新地址。
		if cfg.HomeURL != "" {
			ipChangedURL = suggestNewHomeIP(cfg.HomeURL)
		}
	}

	resp := map[string]any{
		"home_url":       cfg.HomeURL,
		"away_url":       cfg.AwayURL,
		"away_client_ok": cfg.AwayClientOK,
		"away_stream_ok": cfg.AwayStreamOK,
		"away_verified":  cfg.AwayVerified,
		"has_both":       cfg.HasBoth(),
		"current_route":  curRoute,
		"can_transcode":  s.canMP3(),
		"can_edit":       canEdit,
		"using_away":     curRoute == "away" && cfg.AwayURL != "",
		"prefill_away":   s.prefillAwayCandidate(r, cfg),
	}
	if cfg.Prev != nil && !cfg.AwayVerified {
		resp["away_in_use"] = cfg.Prev.URL
	}
	if suggestHome != "" {
		resp["suggest_home_url"] = suggestHome
	}
	if ipChangedURL != "" {
		resp["ip_changed_url"] = ipChangedURL
	}
	if canEdit {
		resp["devices"] = s.networkDeviceStatuses(ctx, cfg)
	}
	writeJSON(w, http.StatusOK, resp)
}

// prefillAwayCandidate 按 4.1 规则猜测可预填的在外地址：当前正用公网地址打开的填当前地址，原取歌地址是公网地址的填那个。
func (s *Server) prefillAwayCandidate(r *http.Request, cfg NetworkConfig) string {
	if cfg.AwayURL != "" {
		return cfg.AwayURL
	}
	if origin := requestOriginURL(r); origin != "" && !IsHomeAddress(origin) {
		if clean, err := normalisePublicURL(origin); err == nil {
			return clean
		}
	}
	if legacy := s.publicURL(r.Context()); legacy != "" && !IsHomeAddress(legacy) {
		return legacy
	}
	return ""
}

func flag(b bool) string {
	if b {
		return "1"
	}
	return ""
}

// keepLegacyAway 把只存在旧取歌地址里的公网地址写成正式的在外地址。
func keepLegacyAway(cur NetworkConfig) map[string]string {
	if !cur.LegacyOnly || cur.AwayURL == "" {
		return map[string]string{}
	}
	return map[string]string{
		SettingAwayURL:      cur.AwayURL,
		SettingAwayClientOK: flag(cur.AwayClientOK),
		SettingAwayStreamOK: flag(cur.AwayStreamOK),
		SettingAwayVerified: flag(cur.AwayVerified),
	}
}

func (s *Server) networkSaveHome(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	var req struct {
		URL   string `json:"url"`
		Empty bool   `json:"empty"`
	}
	if !readJSON(w, r, &req) {
		return
	}
	if req.Empty {
		cur := s.LoadNetworkConfig(ctx)
		updates := keepLegacyAway(cur)
		updates[SettingHomeURL] = ""
		if legacy, _ := s.Store.Setting(ctx, SettingPublicURL); IsHomeAddress(legacy) {
			updates[SettingPublicURL] = cur.StreamAwayURL()
		}
		if err := s.Store.SetSettings(ctx, updates); err != nil {
			writeError(w, http.StatusInternalServerError, "internal", err.Error())
			return
		}
		s.SyncStreamBases(ctx)
		s.broadcastNetworkChanged(ctx)
		s.networkState(w, r)
		return
	}
	clean, err := normalisePublicURL(req.URL)
	if err != nil {
		writeError(w, http.StatusBadRequest, "bad_url", err.Error())
		return
	}
	// public_url 一并改成在家地址，其中原来的公网地址先存成在外地址，外地音箱还要用。
	updates := keepLegacyAway(s.LoadNetworkConfig(ctx))
	updates[SettingHomeURL], updates[SettingPublicURL] = clean, clean
	if err := s.Store.SetSettings(ctx, updates); err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	s.SyncStreamBases(ctx)
	s.broadcastNetworkChanged(ctx)
	if s.Log != nil {
		s.Log.Info("连接　已更新在家地址")
	}
	s.networkState(w, r)
}

func (s *Server) networkSaveAway(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	var req struct {
		URL             string `json:"url"`
		ClientOK        bool   `json:"client_ok"`
		StreamOK        bool   `json:"stream_ok"`
		Verified        bool   `json:"verified"`
		VerifyID        string `json:"verify_id"`
		AllowHTTP       bool   `json:"allow_http"`
		ForceUnverified bool   `json:"force_unverified"`
	}
	if !readJSON(w, r, &req) {
		return
	}
	_, clean, err := normaliseAwayInput(req.URL)
	if err != nil {
		writeError(w, http.StatusBadRequest, "bad_url", err.Error())
		return
	}
	isPublicHTTP := strings.HasPrefix(clean, "http://") && !IsHomeAddress(clean)
	if isPublicHTTP && !req.AllowHTTP {
		writeError(w, http.StatusBadRequest, "insecure_http", "公网 HTTP 没有加密，密码可能被看到，请确认后再保存")
		return
	}
	clientOK, streamOK := req.ClientOK, req.StreamOK
	verified := req.Verified && (clientOK || streamOK)
	if req.VerifyID != "" {
		now := time.Now()
		awayVerifyMu.Lock()
		pruneAwayVerifyLocked(now)
		if sess, ok := awayVerifyByID[req.VerifyID]; ok && sess.verified && sess.url == clean {
			verified, clientOK = true, true
			streamOK = streamOK || sess.streamOK
		}
		awayVerifyMu.Unlock()
	}
	if !verified && !req.ForceUnverified {
		writeError(w, http.StatusBadRequest, "not_verified", "请先检测或通过手机流量验证，或选择仍然保存")
		return
	}
	if req.ForceUnverified && !clientOK && !streamOK {
		// 用户强行保存未验证地址：先标记为未验证，但允许客户端尝试连接以完成首次真实连入验证。
		clientOK = true
		streamOK = true
	}

	cur := s.LoadNetworkConfig(ctx)
	// 换成还没验证的地址时，各设备先继续用原来那个，免得填错后全部掉线。
	var prev awayAddress
	if a := cur.inUse(); !verified && a.URL != clean {
		if cur.AwayVerified || cur.Prev != nil {
			prev = a
		}
	}
	var prevOK []string
	if prev.ClientOK {
		prevOK = append(prevOK, "client")
	}
	if prev.StreamOK {
		prevOK = append(prevOK, "stream")
	}
	removed := slices.DeleteFunc(slices.Clone(cur.Removed), func(u string) bool { return u == clean })
	updates := map[string]string{
		SettingAwayURL:      clean,
		SettingAwayClientOK: flag(clientOK),
		SettingAwayStreamOK: flag(streamOK),
		SettingAwayVerified: flag(verified),
		SettingAwayHTTPOK:   flag(isPublicHTTP && req.AllowHTTP),
		settingAwayPrevURL:  prev.URL,
		settingAwayPrevOK:   strings.Join(prevOK, ","),
		settingAwayRemoved:  strings.Join(removed, ","),
	}
	// 如果之前只有旧公网地址在 public_url，避免被兼容逻辑重复读取
	if cur.HomeURL != "" {
		updates[SettingHomeURL] = cur.HomeURL
	}
	if err := s.Store.SetSettings(ctx, updates); err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	s.SyncStreamBases(ctx)
	s.broadcastNetworkChanged(ctx)
	if s.Log != nil {
		s.Log.Info("连接　已保存在外地址", "地址", MaskAwayURL(clean), "客户端可用", clientOK, "取歌可用", streamOK, "已验证", verified)
	}
	s.networkState(w, r)
}

func (s *Server) networkDeleteAway(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	cur := s.LoadNetworkConfig(ctx)
	removed := cur.Removed
	for _, u := range []string{cur.AwayURL, cur.inUse().URL, s.publicURL(ctx), s.deployURL()} {
		if u != "" && !IsHomeAddress(u) && !slices.Contains(removed, u) {
			removed = append(removed, u)
		}
	}
	removed = removed[max(0, len(removed)-8):]
	updates := map[string]string{
		settingAwayPrevURL:  "",
		settingAwayPrevOK:   "",
		settingAwayRemoved:  strings.Join(removed, ","),
		SettingAwayURL:      "",
		SettingAwayClientOK: "",
		SettingAwayStreamOK: "",
		SettingAwayVerified: "",
		SettingAwayHTTPOK:   "",
	}
	// 如果旧 public_url 存的就是这个在外地址，一并清空，免得回退兼容逻辑又把它读回来。
	if legacy, _ := s.Store.Setting(ctx, SettingPublicURL); strings.TrimRight(strings.TrimSpace(legacy), "/") == cur.AwayURL && cur.AwayURL != "" {
		updates[SettingPublicURL] = cur.HomeURL
	}
	if err := s.Store.SetSettings(ctx, updates); err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	s.SyncStreamBases(ctx)
	s.broadcastNetworkChanged(ctx)
	if s.Log != nil {
		s.Log.Info("连接　已删除在外地址")
	}
	s.networkState(w, r)
}

// clientNetworkAck 接收手机/电脑回报已收到并落盘的在外地址。
func (s *Server) clientNetworkAck(w http.ResponseWriter, r *http.Request) {
	dev, ok := clientDeviceFromContext(r.Context())
	if !ok {
		writeError(w, http.StatusUnauthorized, "client_unauthorized", "未识别的设备")
		return
	}
	var req struct {
		AwayURL string `json:"away_url"`
	}
	if !readJSON(w, r, &req) {
		return
	}
	clean := strings.TrimRight(strings.TrimSpace(req.AwayURL), "/")
	if err := s.Store.SetClientDeviceSyncedAway(r.Context(), dev.ID, clean, time.Now()); err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	if s.Live != nil {
		s.Live.Broadcast("network_device_synced", map[string]any{
			"device_id":       dev.ID,
			"synced_away_url": clean,
		})
	}
	w.WriteHeader(http.StatusNoContent)
}

// maybeVerifyAwayFromRequest 当设备真正通过已保存的在外地址连上来时，自动把「还没验证」标记为已验证。
func (s *Server) maybeVerifyAwayFromRequest(r *http.Request, cfg *NetworkConfig) {
	if cfg.AwayURL == "" || cfg.AwayVerified || s.Store == nil {
		return
	}
	origin := requestOriginURL(r)
	if sameOriginURL(origin, cfg.AwayURL) {
		if err := s.Store.SetSettings(r.Context(), map[string]string{SettingAwayVerified: "1", SettingAwayClientOK: "1",
			settingAwayPrevURL: "", settingAwayPrevOK: ""}); err != nil {
			return
		}
		cfg.AwayVerified, cfg.AwayClientOK, cfg.Prev = true, true, nil
		s.SyncStreamBases(r.Context())
		s.broadcastNetworkChanged(r.Context())
	}
}
