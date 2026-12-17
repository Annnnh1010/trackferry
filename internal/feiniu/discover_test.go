package feiniu

import (
	"context"
	"net"
	"net/http"
	"net/http/httptest"
	"net/url"
	"sync/atomic"
	"testing"
	"time"
)

func TestParseGateway(t *testing.T) {
	table := "Iface Destination Gateway Flags\neth0 000018AC 00000000 0001\neth0 00000000 010018AC 0003\n"
	if g := parseGateway(table); g != "172.24.0.1" {
		t.Fatalf("got %q", g)
	}
	if g := parseGateway("nonsense"); g != "" {
		t.Fatalf("got %q", g)
	}
}

func TestSubnetOnlyPrivate(t *testing.T) {
	if n := len(subnet("192.168.1.10")); n != 253 {
		t.Fatalf("private: %d", n)
	}
	for _, h := range []string{"8.8.8.8", "nas.local", "127.0.0.1", "fd00::1"} {
		if subnet(h) != nil {
			t.Errorf("%s must not be scanned", h)
		}
	}
}

func TestDiscoverFindsThisMachine(t *testing.T) {
	ts := httptest.NewTLSServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path != "/music/api/v1/sys/config" || len(r.Cookies()) != 0 {
			http.NotFound(w, r)
			return
		}
		w.Write([]byte(`{"code":0,"data":{"serverGUID":"g1","serverName":"NAS","serverVersion":"1.1.19"}}`))
	}))
	defer ts.Close()
	u, _ := url.Parse(ts.URL)
	old := discoverPort
	discoverPort = u.Port()
	defer func() { discoverPort = old }()
	d := Discover(context.Background(), []string{"localhost"})
	if len(d.Servers) != 1 || d.Servers[0].Name != "NAS" || d.Servers[0].Base != "https://127.0.0.1:"+u.Port() {
		t.Fatalf("one server, reached on loopback, even when two names lead to it: %+v", d)
	}
}

func TestProbeTellsSilenceFromRefusal(t *testing.T) {
	// Accepts and never answers, as good as a dropped packet.
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	_, port, _ := net.SplitHostPort(ln.Addr().String())
	if got := probe(context.Background(), httpsBase("127.0.0.1", port), 150*time.Millisecond, true); got.server != nil || !got.timedOut {
		t.Fatalf("silence: %+v", got)
	}
	ln.Close()
	if got := probe(context.Background(), httpsBase("127.0.0.1", port), time.Second, true); got.server != nil || got.timedOut {
		t.Fatalf("refusal: %+v", got)
	}
}

func TestDiscoverUsesRememberedHTTPSPort(t *testing.T) {
	nas := httptest.NewTLSServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path != apiPath+systemPath || len(r.Cookies()) != 0 || r.Header.Get("x-access-code") != "" {
			t.Errorf("unexpected probe %s", r.URL.Path)
		}
		w.Write([]byte(`{"code":0,"data":{"serverName":"Test NAS"}}`))
	}))
	defer nas.Close()
	d := Discover(context.Background(), nil, nas.URL+"/music")
	if len(d.Servers) != 1 || d.Servers[0].Base != nas.URL || d.Servers[0].Name != "Test NAS" || d.Reason != "" {
		t.Fatalf("custom port: %+v", d)
	}
}

func TestProbeFollowsSameHostToCustomHTTPSPort(t *testing.T) {
	tlsNAS := httptest.NewTLSServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path != apiPath+systemPath || r.URL.RawQuery != "" {
			t.Errorf("expected a fresh music probe, got %s", r.URL)
		}
		w.Write([]byte(`{"code":0,"data":{"serverGUID":"custom-port"}}`))
	}))
	defer tlsNAS.Close()
	httpNAS := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		http.Redirect(w, r, tlsNAS.URL+"/other-path?key=ignored", http.StatusMovedPermanently)
	}))
	defer httpNAS.Close()
	got := probe(context.Background(), httpNAS.URL, time.Second, true)
	if got.server == nil || got.server.Base != tlsNAS.URL {
		t.Fatalf("custom redirect: %+v", got)
	}
}

func TestProbeRejectsCrossHostRedirect(t *testing.T) {
	var contacted atomic.Bool
	tlsNAS := httptest.NewTLSServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		contacted.Store(true)
		w.Write([]byte(`{"code":0,"data":{"serverGUID":"other"}}`))
	}))
	defer tlsNAS.Close()
	u, _ := url.Parse(tlsNAS.URL)
	httpNAS := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		http.Redirect(w, r, "https://localhost:"+u.Port(), http.StatusFound)
	}))
	defer httpNAS.Close()
	if got := probe(context.Background(), httpNAS.URL, time.Second, true); got.server != nil || contacted.Load() {
		t.Fatalf("cross-host redirect followed: %+v", got)
	}
}

func TestProbeDistinguishesGateAndWrongResponse(t *testing.T) {
	for _, test := range []struct {
		name, body, reason string
		status             int
		gate               bool
	}{
		{"502 HTML", "<html>Bad Gateway</html>", "unavailable", http.StatusBadGateway, false},
		{"404 HTML", "<html>Not Found</html>", "unexpected", http.StatusNotFound, false},
		{"desktop HTML", "<title>飞牛 fnOS</title>", "unexpected", http.StatusOK, false},
		{"access code HTML", `<form action="/access_code_verify"></form>`, "", http.StatusOK, true},
	} {
		t.Run(test.name, func(t *testing.T) {
			nas := httptest.NewTLSServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
				w.Header().Set("Content-Type", "text/html; charset=utf-8")
				w.WriteHeader(test.status)
				w.Write([]byte(test.body))
			}))
			defer nas.Close()
			got := probe(context.Background(), nas.URL, time.Second, true)
			if (got.server != nil) != test.gate || got.server != nil && !got.server.Gate || got.reason != test.reason {
				t.Fatalf("HTTP %d: %+v", test.status, got)
			}
		})
	}
}
