package online

import (
	"context"
	"fmt"
	"net"
	"net/netip"
	"net/url"
	"sync"
)

// LXResolver is 洛雪（LX Music）自定义源脚本：只把平台歌曲换成播放地址，不做搜索。
// 脚本由用户自己提供，进程内跑，与内建适配器分属两层：搜索与候选仍由平台适配器给出。
type LXResolver interface {
	// Offers reports whether the script covers this platform (kuwo/kugou/migu/netease).
	Offers(platform string) bool
	// URL is the address the script gives, at the quality asked.
	URL(ctx context.Context, platform string, c Candidate, q Quality) (string, error)
	// Label is the script's name, for logs and the settings page.
	Label() string
}

// WrapLX keeps a platform's search and its own address, and has the script asked for the songs
// the platform itself will not give: members-only, paid, or no address at all. A platform the
// script does not cover is returned unchanged.
func WrapLX(src Source, lx LXResolver) Source {
	if lx == nil || !lx.Offers(src.Name()) {
		return src
	}
	return lxSource{Source: src, lx: lx}
}

// lxSource is one platform, with the script behind it for the songs it holds back.
type lxSource struct {
	Source
	lx LXResolver
}

// ResolveFree is the hook Service tries when the platform gave no full audio: the script has
// the last word there, and the platform's own free attempt comes after it. Whichever of the two
// gives a reason, that reason is kept: a restricted song must stay "restricted", not become a
// platform fault.
func (s lxSource) ResolveFree(ctx context.Context, c Candidate) (string, error) {
	var lxErr error
	// Switched off on the settings page: the script is not asked at all, and the platform's own
	// attempt below is what the song gets.
	if LXOn() {
		var u string
		u, lxErr = s.lx.URL(ctx, s.Source.Name(), c, QualityOf(ctx))
		if lxErr == nil && u != "" {
			// What the script hands back may be a host the platforms' client has never heard of;
			// it is let through here, or the probe and the playback would both refuse it.
			if addr, aerr := allowScriptAddress(ctx, u); aerr == nil {
				return addr, nil
			}
			// An unusable address counts as no address: the platform's own attempt still gets a turn.
		}
	}
	if inner, ok := s.Source.(interface {
		ResolveFree(context.Context, Candidate) (string, error)
	}); ok {
		free, ferr := inner.ResolveFree(ctx, c)
		if ferr == nil && free != "" {
			return free, nil
		}
		if ferr != nil {
			return "", ferr
		}
	}
	if lxErr != nil {
		return "", lxErr
	}
	return "", ErrNoAudio
}

// lxAllowed is the host:ports scripts have already been given; each is let through once.
var lxAllowed sync.Map

// allowScriptAddress lets the platforms' client reach an address a script gave. A script answers
// with whatever host its upstream uses: usually a platform's own CDN, sometimes not. An address
// the platforms' list does not know is added to it, but only when every address its name
// resolves to is public — a script must not be able to make the server fetch the LAN.
func allowScriptAddress(ctx context.Context, u string) (string, error) {
	parsed, err := url.Parse(u)
	if err != nil || (parsed.Scheme != "http" && parsed.Scheme != "https") || parsed.Host == "" {
		return "", fmt.Errorf("脚本给的地址读不懂：%.80q", u)
	}
	if allowed(parsed) {
		return u, nil
	}
	host := parsed.Hostname()
	ips, err := net.DefaultResolver.LookupNetIP(ctx, "ip", host)
	if err != nil || len(ips) == 0 {
		return "", fmt.Errorf("脚本给的地址解析不了：%s", host)
	}
	for _, ip := range ips {
		if !publicAddress(ip) {
			return "", fmt.Errorf("脚本给的地址指向内网：%s", host)
		}
	}
	if hp := HostPort(parsed); hp != "" {
		if _, seen := lxAllowed.LoadOrStore(hp, true); !seen {
			AllowServer(hp)
		}
	}
	return u, nil
}

// publicAddress reports whether an address is one the internet can be reached at.
func publicAddress(ip netip.Addr) bool {
	ip = ip.Unmap()
	return ip.IsValid() && !ip.IsPrivate() && !ip.IsLoopback() && !ip.IsLinkLocalUnicast() &&
		!ip.IsUnspecified() && !ip.IsMulticast()
}

// LXStatus is what the settings page says about the script layer: whether a script loaded, what
// it calls itself, and which platforms it answers for.
type LXStatus struct {
	On        bool     `json:"on"`
	Ready     bool     `json:"ready"`
	Name      string   `json:"name,omitempty"`
	Platforms []string `json:"platforms,omitempty"`
	Error     string   `json:"error,omitempty"`
}

// lxState is the switch and the last thing known about the script. It lives at package level, not
// in the service, because the script is wrapped around the platforms before the service is built.
var lxState = struct {
	sync.Mutex
	on        bool
	ready     bool
	name      string
	platforms []string
	err       string
}{on: true}

// NoteLX records a script that loaded, so the settings page can name it.
func NoteLX(name string, platforms []string) {
	lxState.Lock()
	defer lxState.Unlock()
	lxState.ready, lxState.name, lxState.platforms, lxState.err = true, name, platforms, ""
}

// NoteLXFailed records why no script is in play: no config, a script that would not load, a
// platform the script does not cover. A later NoteLX clears it.
func NoteLXFailed(err error) {
	lxState.Lock()
	defer lxState.Unlock()
	lxState.ready, lxState.name, lxState.platforms, lxState.err = false, "", nil, ""
	if err != nil {
		lxState.err = err.Error()
	}
}

// SetLXOn switches the script layer. Off leaves every platform with its own addresses only; the
// script stays loaded, so switching back needs no restart.
func SetLXOn(on bool) {
	lxState.Lock()
	defer lxState.Unlock()
	lxState.on = on
}

// LXOn reports whether the script may be asked for an address.
func LXOn() bool {
	lxState.Lock()
	defer lxState.Unlock()
	return lxState.on
}

// LX is the script layer's state, for the settings page.
func LX() LXStatus {
	lxState.Lock()
	defer lxState.Unlock()
	return LXStatus{On: lxState.on, Ready: lxState.ready, Name: lxState.name,
		Platforms: append([]string(nil), lxState.platforms...), Error: lxState.err}
}
