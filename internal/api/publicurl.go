package api

import (
	"bytes"
	"context"
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"errors"
	"io"
	"net/http"
	"net/url"
	"strings"
	"sync"
	"time"
)

// SettingPublicURL is where speakers are told to fetch audio. It is kept as a setting rather
// than only in the config file so it can be corrected from the page the listener is already
// looking at — which is also the only place that knows the address they actually reached us by.
const SettingPublicURL = "public_url"

// publicURL is the address speakers must be able to reach: the setting first, then whatever the
// deployment put in the config file.
func (s *Server) publicURL(ctx context.Context) string {
	if v, err := s.Store.Setting(ctx, SettingPublicURL); err == nil {
		if v = strings.TrimSpace(v); v != "" {
			return strings.TrimRight(v, "/")
		}
	}
	return s.deployURL()
}

// deployURL is the address the deployment wrote (TRACKFERRY_URL), not the page's.
func (s *Server) deployURL() string {
	// Only what main kept aside: Config.PublicBaseURL already holds the page's value when
	// one was saved, and going back to it would undo the reset.
	return strings.TrimRight(s.DeployURL, "/")
}

// normalisePublicURL accepts what a person would type in an address bar and returns the form the
// speakers need, or an error explaining what is wrong.
func normalisePublicURL(raw string) (string, error) {
	v := strings.TrimSpace(raw)
	if v == "" {
		return "", errors.New("填一个音箱能打开的地址，例如 http://192.168.1.10:18561")
	}
	if !strings.Contains(v, "://") {
		v = "http://" + v
	}
	u, err := url.Parse(v)
	if err != nil {
		return "", errors.New("这个地址读不出来：" + raw)
	}
	if u.Scheme != "http" && u.Scheme != "https" {
		return "", errors.New("只支持 http:// 或 https:// 开头的地址")
	}
	if u.Host == "" || u.Hostname() == "" {
		return "", errors.New("地址里缺少主机名：" + raw)
	}
	if h := u.Hostname(); h == "127.0.0.1" || h == "localhost" || h == "::1" {
		return "", errors.New("不能是 127.0.0.1 或 localhost——音箱会去连它自己，要填这台 NAS 在局域网里的地址")
	}
	u.Path = strings.TrimRight(u.Path, "/")
	u.RawQuery, u.Fragment = "", ""
	return u.String(), nil
}

// The page asks what address the speakers are using, and offers the one the browser reached us
// by as the default: the browser is the only party that knows it for certain.
func (s *Server) publicURLState(w http.ResponseWriter, r *http.Request) {
	writeJSON(w, http.StatusOK, s.publicURLBody(r.Context()))
}

// publicURLBody says the address and where it comes from: "page" (set here), "config" (the
// deployment's TRACKFERRY_URL) or "" (nothing yet).
func (s *Server) publicURLBody(ctx context.Context) map[string]any {
	cur := s.publicURL(ctx)
	from := ""
	if v, _ := s.Store.Setting(ctx, SettingPublicURL); strings.TrimSpace(v) != "" {
		from = "page"
	} else if cur != "" {
		from = "config"
	}
	return map[string]any{"url": cur, "ok": cur != "", "from": from, "config": s.deployURL()}
}

// publicURLCheck opens an address the way a speaker would — under /stream/ — and sees whether
// this very TrackFerry answers. It proves the address and any proxy in front of it carry the
// audio path, not only the page. From the NAS itself a public address can fail where a speaker
// would not (routers that do not loop back), so the page words a failure as a doubt.
func (s *Server) publicURLCheck(w http.ResponseWriter, r *http.Request) {
	var req struct {
		URL string `json:"url"`
	}
	if !readJSON(w, r, &req) {
		return
	}
	clean, err := normalisePublicURL(req.URL)
	if err != nil {
		writeError(w, http.StatusBadRequest, "bad_url", err.Error())
		return
	}
	nonce := newProbe()
	defer dropProbe(nonce)
	ctx, cancel := context.WithTimeout(r.Context(), 6*time.Second)
	defer cancel()
	start := time.Now()
	out := map[string]any{"url": clean}
	hr, _ := http.NewRequestWithContext(ctx, http.MethodGet, clean+"/stream/_probe/"+nonce, nil)
	res, err := probeClient.Do(hr)
	switch {
	case err != nil:
		out["ok"], out["why"] = false, "unreachable"
		out["detail"] = err.Error()
	default:
		body, _ := io.ReadAll(io.LimitReader(res.Body, 256))
		res.Body.Close()
		switch {
		case res.StatusCode == http.StatusOK && strings.TrimSpace(string(body)) == "trackferry:"+nonce:
			out["ok"] = true
		case res.StatusCode == http.StatusOK:
			out["ok"], out["why"] = false, "other" // something answers, but not this TrackFerry
		default:
			out["ok"], out["why"] = false, "status"
			out["status"] = res.StatusCode // the page goes through, /stream/ does not
		}
	}
	out["ms"] = time.Since(start).Milliseconds()
	writeJSON(w, http.StatusOK, out)
}

// probeServe answers publicURLCheck's request, and only for a nonce it handed out.
func (s *Server) probeServe(w http.ResponseWriter, r *http.Request) {
	n := r.PathValue("nonce")
	probeMu.Lock()
	_, ok := probes[n]
	probeMu.Unlock()
	if !ok {
		http.NotFound(w, r)
		return
	}
	w.Header().Set("Cache-Control", "no-store")
	_, _ = io.WriteString(w, "trackferry:"+n)
	markVerifyStream(n)
}

var (
	probeMu     sync.Mutex
	probes      = map[string]time.Time{}
	probeClient = &http.Client{Timeout: 6 * time.Second, CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }}
)

func newProbe() string {
	b := make([]byte, 12)
	_, _ = rand.Read(b)
	n := hex.EncodeToString(b)
	probeMu.Lock()
	probes[n] = time.Now()
	probeMu.Unlock()
	return n
}

func dropProbe(n string) {
	probeMu.Lock()
	delete(probes, n)
	probeMu.Unlock()
}

func (s *Server) publicURLSave(w http.ResponseWriter, r *http.Request) {
	var req struct {
		URL   string `json:"url"`
		Empty bool   `json:"empty"` // 清空，回到配置文件里的值
	}
	if !readJSON(w, r, &req) {
		return
	}
	if req.Empty {
		if err := s.Store.SetSetting(r.Context(), SettingPublicURL, ""); err != nil {
			writeError(w, http.StatusInternalServerError, "internal", err.Error())
			return
		}
		_ = s.Store.SetSetting(r.Context(), SettingHomeURL, "")
		s.clearPublicURL()
		s.SyncStreamBases(r.Context())
		s.broadcastNetworkChanged(r.Context())
		writeJSON(w, http.StatusOK, s.publicURLBody(r.Context()))
		return
	}
	clean, err := normalisePublicURL(req.URL)
	if err != nil {
		writeError(w, http.StatusBadRequest, "bad_url", err.Error())
		return
	}
	if err := s.Store.SetSetting(r.Context(), SettingPublicURL, clean); err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	// 与新双地址配置保持同步：按字面归类更新对应地址。
	if IsHomeAddress(clean) {
		_ = s.Store.SetSetting(r.Context(), SettingHomeURL, clean)
	} else {
		cur := s.LoadNetworkConfig(r.Context())
		_ = s.Store.SetSettings(r.Context(), map[string]string{
			SettingAwayURL:      clean,
			SettingAwayClientOK: flag(cur.AwayClientOK && cur.AwayURL == clean), // 换了网址，客户端能不能用要重新检测
			SettingAwayStreamOK: "1",
			SettingAwayVerified: "1",
			settingAwayPrevURL:  "",
			settingAwayPrevOK:   "",
		})
	}
	// 换地址后新的取歌链接立刻生效，不用重启。
	s.applyPublicURL(clean)
	s.SyncStreamBases(r.Context())
	s.broadcastNetworkChanged(r.Context())
	writeJSON(w, http.StatusOK, s.publicURLBody(r.Context()))
}

// applyPublicURL hands the address to whoever builds speaker URLs.
func (s *Server) applyPublicURL(v string) {
	if s.Stream != nil {
		s.Stream.SetBase(v)
	}
}

func (s *Server) clearPublicURL() {
	if s.Stream != nil {
		s.Stream.SetBase(s.deployURL())
	}
}

// 供其它包构造 JSON 时复用，避免各写一遍。
var _ = json.Marshal
var _ = bytes.MinRead
