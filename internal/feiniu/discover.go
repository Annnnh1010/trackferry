package feiniu

import (
	"context"
	"encoding/binary"
	"encoding/hex"
	"errors"
	"net"
	"net/http"
	"net/netip"
	"net/url"
	"os"
	"strconv"
	"strings"
	"sync"
	"time"
)

// Server is a 飞牛音乐 that answered.
type Server struct {
	Base    string `json:"base"`
	Name    string `json:"name"`
	Version string `json:"version"`
	Gate    bool   `json:"gate"` // asks for an access code
	guid    string
}

// Discovery is what looking around found. Blocked lists addresses that should be this NAS
// but gave no answer at all, the way a firewall drops packets.
type Discovery struct {
	Servers []Server `json:"servers"`
	Blocked []string `json:"blocked"`
	Relay   bool     `json:"relay"` // the relay container is there
	Reason  string   `json:"reason,omitempty"`
	HTTP    string   `json:"http_base,omitempty"`
}

// Discover looks for 飞牛音乐: on this machine, at the hosts it is known by, at the container's
// gateway, and only when none of those answer, on the known hosts' own private /24 networks.
// It reads one public page and sends no credentials.
func Discover(ctx context.Context, hosts []string, remembered ...string) Discovery {
	ctx, cancel := context.WithTimeout(ctx, 9*time.Second)
	defer cancel()
	known := append([]string{"127.0.0.1", "::1"}, hosts...)
	known = append(known, localHosts()...)
	if gw := gateway(); gw != "" {
		known = append(known, gw)
	}
	known = uniq(known)
	d := Discovery{Servers: []Server{}, Blocked: []string{}, Relay: relayed()}
	var direct, fallback []string
	for _, raw := range remembered {
		if base, err := Base(raw); err == nil {
			direct = append(direct, base)
		}
	}
	for _, host := range known {
		direct = append(direct, httpsBase(host, discoverPort))
		fallback = append(fallback, httpsBase(host, "443"),
			"http://"+net.JoinHostPort(host, "5666"), "http://"+net.JoinHostPort(host, "80"))
	}
	fallback = uniq(fallback)
	tried := map[string]bool{}
	guids := map[string]bool{}
	addresses := map[string]bool{}
	result := func(results []probeResult, rememberFailures bool) {
		for _, attempt := range results {
			if d.HTTP == "" && attempt.httpBase != "" {
				d.HTTP = attempt.httpBase
			}
			if server := attempt.server; server != nil {
				if addresses[server.Base] || (server.guid != "" && guids[server.guid]) {
					continue
				}
				addresses[server.Base], guids[server.guid] = true, true
				d.Servers = append(d.Servers, *server)
			} else if rememberFailures && attempt.reason != "" {
				if d.Reason == "" || d.Reason == "unreachable" || attempt.reason == "unavailable" {
					d.Reason = attempt.reason
				}
				if attempt.timedOut {
					d.Blocked = append(d.Blocked, attempt.host)
				}
			}
		}
	}
	run := func(bases []string, limit time.Duration, workers int, knownHosts bool) {
		var pending []string
		for _, base := range bases {
			if !tried[base] {
				tried[base] = true
				pending = append(pending, base)
			}
		}
		result(probeAll(ctx, pending, limit, workers, knownHosts), knownHosts)
	}
	run(direct, 2500*time.Millisecond, len(direct), true)
	if len(d.Servers) == 0 {
		run(fallback, 2500*time.Millisecond, len(fallback), true)
	}
	if len(d.Servers) == 0 && d.HTTP == "" && ctx.Err() == nil {
		var near []string
		for _, h := range hosts {
			for _, ip := range subnet(h) {
				near = append(near, httpsBase(ip, discoverPort))
			}
		}
		near = uniq(near)
		if len(near) <= 1024 {
			run(near, 1200*time.Millisecond, 64, false)
		}
	}
	if len(d.Servers) > 0 {
		d.Reason, d.HTTP = "", ""
	}
	d.Blocked = uniq(d.Blocked)
	return d
}

type probeResult struct {
	server   *Server
	host     string
	reason   string
	timedOut bool
	httpBase string
}

// probeAll keeps the order of the candidates.
func probeAll(ctx context.Context, bases []string, each time.Duration, workers int, followRedirect bool) []probeResult {
	results := make([]probeResult, len(bases))
	var wg sync.WaitGroup
	sem := make(chan struct{}, max(1, workers))
	for i, base := range bases {
		wg.Add(1)
		go func() {
			defer wg.Done()
			select {
			case sem <- struct{}{}:
				defer func() { <-sem }()
			case <-ctx.Done():
				return
			}
			results[i] = probe(ctx, base, each, followRedirect)
		}()
	}
	wg.Wait()
	return results
}

const defaultHTTPSPort = "5667"

var discoverPort = defaultHTTPSPort

func httpsBase(host, port string) string {
	return (&url.URL{Scheme: "https", Host: net.JoinHostPort(host, port)}).String()
}

func localHosts() []string {
	addresses, _ := net.InterfaceAddrs()
	var hosts []string
	for _, raw := range addresses {
		prefix, err := netip.ParsePrefix(raw.String())
		if err == nil && prefix.Addr().IsGlobalUnicast() {
			hosts = append(hosts, prefix.Addr().String())
		}
		if len(hosts) == 8 {
			break
		}
	}
	return hosts
}

func probe(ctx context.Context, base string, limit time.Duration, followRedirect bool) probeResult {
	ctx, cancel := context.WithTimeout(ctx, limit)
	defer cancel()
	c := newClient(base, "", "")
	defer c.http.CloseIdleConnections()
	origin, err := url.Parse(base)
	if err != nil {
		return probeResult{reason: "unexpected"}
	}
	failure := probeResult{host: origin.Hostname(), reason: "unreachable"}
	config, status, err := c.inspectSystem(ctx, followRedirect)
	identified := errors.Is(err, ErrGate) || err == nil && config.identified()
	if identified {
		if strings.HasPrefix(c.base, "https://") {
			return probeResult{server: &Server{Base: c.base, Name: config.Name, Version: config.Version, guid: config.GUID, Gate: errors.Is(err, ErrGate)}}
		}
		if localHTTP(c.base) {
			return probeResult{httpBase: c.base}
		}
	}
	switch {
	case status >= 500:
		failure.reason = "unavailable"
	case status != 0:
		failure.reason = "unexpected"
	}
	failure.timedOut = errors.Is(ctx.Err(), context.DeadlineExceeded)
	return failure
}

func (c *client) inspectSystem(ctx context.Context, followRedirect bool) (systemConfig, int, error) {
	for range 3 {
		resp, err := c.do(c.http, func() (*http.Request, error) {
			return c.request(ctx, http.MethodGet, systemPath, nil, nil)
		})
		if err != nil {
			return systemConfig{}, 0, err
		}
		if followRedirect {
			if next := discoveryRedirect(resp); next != "" {
				resp.Body.Close()
				c.base = next
				continue
			}
		}
		var out systemConfig
		err = readAPIResponse(resp, &out)
		resp.Body.Close()
		return out, resp.StatusCode, err
	}
	return systemConfig{}, http.StatusFound, errors.New("飞牛地址多次跳转，请填写浏览器最终打开的地址")
}

func discoveryRedirect(resp *http.Response) string {
	if resp.StatusCode/100 != 3 {
		return ""
	}
	from := resp.Request.URL
	next, err := resp.Location()
	if err != nil || next.User != nil || !strings.EqualFold(next.Hostname(), from.Hostname()) {
		return ""
	}
	port := next.Port()
	switch next.Scheme {
	case "https":
		if port == "" {
			port = "443"
		}
	case "http":
		if from.Scheme != "http" {
			return ""
		}
		if port == "" {
			port = "80"
		}
	default:
		return ""
	}
	if number, err := strconv.Atoi(port); err != nil || number < 1 || number > 65535 {
		return ""
	}
	base := (&url.URL{Scheme: next.Scheme, Host: net.JoinHostPort(from.Hostname(), port)}).String()
	if base == from.Scheme+"://"+from.Host {
		return ""
	}
	return base
}

// subnet lists the other hosts of a private IPv4 address's /24.
func subnet(host string) []string {
	a, err := netip.ParseAddr(host)
	if err != nil || !a.Is4() || !a.IsPrivate() {
		return nil
	}
	b := a.As4()
	out := make([]string, 0, 253)
	for i := 1; i < 255; i++ {
		if byte(i) != b[3] {
			out = append(out, netip.AddrFrom4([4]byte{b[0], b[1], b[2], byte(i)}).String())
		}
	}
	return out
}

// gateway is the default route's next hop: the NAS itself when running in a bridged container.
func gateway() string {
	raw, err := os.ReadFile("/proc/net/route")
	if err != nil {
		return ""
	}
	return parseGateway(string(raw))
}

func parseGateway(table string) string {
	for _, line := range strings.Split(table, "\n") {
		f := strings.Fields(line)
		if len(f) < 3 || f[1] != "00000000" {
			continue
		}
		b, err := hex.DecodeString(f[2])
		if err != nil || len(b) != 4 {
			continue
		}
		v := binary.LittleEndian.Uint32(b)
		ip := netip.AddrFrom4([4]byte{byte(v >> 24), byte(v >> 16), byte(v >> 8), byte(v)})
		if !ip.IsUnspecified() {
			return ip.String()
		}
	}
	return ""
}

func uniq(in []string) []string {
	seen := map[string]bool{}
	out := []string{}
	for _, s := range in {
		if s != "" && !seen[s] {
			seen[s] = true
			out = append(out, s)
		}
	}
	return out
}
