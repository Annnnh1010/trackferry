package online

import (
	"context"
	"errors"
	"net/url"
	"testing"
)

// platformOnly is a platform that holds the song back, as 咪咕 does for members.
type platformOnly struct {
	free int
}

func (*platformOnly) Name() string                                        { return "kuwo" }
func (*platformOnly) Search(context.Context, string) ([]Candidate, error) { return nil, nil }
func (*platformOnly) Resolve(context.Context, Candidate) (string, error) { return "", ErrRestricted }
func (p *platformOnly) ResolveFree(context.Context, Candidate) (string, error) {
	p.free++
	return "", ErrNoAudio
}

// script is a 洛雪 source: no search, only an address.
type script struct {
	offers bool
	url    string
	err    error
	asked  []string
}

func (s *script) Offers(string) bool { return s.offers }
func (s *script) Label() string      { return "测试音源" }
func (s *script) URL(_ context.Context, platform string, _ Candidate, _ Quality) (string, error) {
	s.asked = append(s.asked, platform)
	return s.url, s.err
}

func TestWrapLXLeavesUncoveredPlatformsAlone(t *testing.T) {
	src := &platformOnly{}
	lx := &script{offers: false, url: "https://example.test/a.mp3"}
	wrapped := WrapLX(src, lx)
	if wrapped != Source(src) {
		t.Fatal("a platform the script does not cover was wrapped anyway")
	}
}

func TestWrapLXAsksTheScriptFirst(t *testing.T) {
	src := &platformOnly{}
	// 公网地址字面量：脚本交回的地址要能进平台客户端的允许列表，见 allowScriptAddress。
	lx := &script{offers: true, url: "https://203.0.113.7/a.mp3"}
	wrapped := WrapLX(src, lx)
	u, err := wrapped.(interface {
		ResolveFree(context.Context, Candidate) (string, error)
	}).ResolveFree(context.Background(), Candidate{Source: "kuwo", ID: "1"})
	if err != nil {
		t.Fatalf("ResolveFree: %v", err)
	}
	if u != "https://203.0.113.7/a.mp3" {
		t.Fatalf("address = %q", u)
	}
	if len(lx.asked) != 1 || lx.asked[0] != "kuwo" {
		t.Fatalf("asked %v", lx.asked)
	}
	if src.free != 0 {
		t.Fatal("the platform's own free attempt should not be asked when the script answered")
	}
}

// A script's answer on a host the platforms never heard of is let through, once.
func TestScriptAddressIsAllowed(t *testing.T) {
	const u = "https://203.0.113.9/b.mp3"
	if _, err := allowScriptAddress(context.Background(), u); err != nil {
		t.Fatalf("allowScriptAddress: %v", err)
	}
	parsed, _ := url.Parse(u)
	if !allowed(parsed) {
		t.Fatal("the platforms' client still cannot reach the script's answer")
	}
	ForgetServer(HostPort(parsed)) // leave the allowlist as it was found
}

// A script must not be able to make the server fetch the LAN.
func TestScriptAddressRefusesTheLan(t *testing.T) {
	for _, u := range []string{"http://192.168.1.9/a.mp3", "http://127.0.0.1/a.mp3", "http://10.0.0.2:8080/a.mp3"} {
		if _, err := allowScriptAddress(context.Background(), u); err == nil {
			t.Fatalf("%s was let through", u)
		}
		parsed, _ := url.Parse(u)
		if allowed(parsed) {
			t.Fatalf("%s got into the allowlist", u)
		}
	}
}

func TestScriptAddressRefusesWhatIsNotAnAddress(t *testing.T) {
	for _, u := range []string{"", "not a url", "file:///etc/passwd", "ftp://example.test/a.mp3"} {
		if _, err := allowScriptAddress(context.Background(), u); err == nil {
			t.Fatalf("%q was let through", u)
		}
	}
}

func TestWrapLXFallsBackToThePlatform(t *testing.T) {
	src := &platformOnly{}
	lx := &script{offers: true, err: errors.New("没有版权")}
	wrapped := WrapLX(src, lx)
	_, err := wrapped.(interface {
		ResolveFree(context.Context, Candidate) (string, error)
	}).ResolveFree(context.Background(), Candidate{Source: "kuwo", ID: "1"})
	if !errors.Is(err, ErrNoAudio) {
		t.Fatalf("err = %v, want the platform's own ErrNoAudio", err)
	}
	if src.free != 1 {
		t.Fatalf("the platform was asked %d times", src.free)
	}
}

func TestWrapLXKeepsName(t *testing.T) {
	wrapped := WrapLX(&platformOnly{}, &script{offers: true})
	if wrapped.Name() != "kuwo" {
		t.Fatalf("name = %q: a wrapped platform must keep its place and switch", wrapped.Name())
	}
}

// 设置页关掉洛雪：脚本一次都不该被问，平台自己的兜底照旧。
func TestSwitchedOffScriptIsNotAsked(t *testing.T) {
	defer SetLXOn(true)
	SetLXOn(false)
	src := &platformOnly{}
	lx := &script{offers: true, url: "https://203.0.113.7/a.mp3"}
	wrapped := WrapLX(src, lx)
	_, err := wrapped.(interface {
		ResolveFree(context.Context, Candidate) (string, error)
	}).ResolveFree(context.Background(), Candidate{Source: "kuwo", ID: "1"})
	if !errors.Is(err, ErrNoAudio) {
		t.Fatalf("err = %v, want ErrNoAudio from the platform", err)
	}
	if len(lx.asked) != 0 {
		t.Fatalf("the script was asked %v after being switched off", lx.asked)
	}
	if src.free != 1 {
		t.Fatalf("the platform was asked %d times, want its own attempt once", src.free)
	}
}

// 设置页那一行说的事：脚本叫什么、认哪些平台、开关；没起来时带着原因。
func TestLXStatusSaysWhatThePageShows(t *testing.T) {
	defer func() { SetLXOn(true); NoteLXFailed(errors.New("没配置")) }()
	NoteLX("测试音源", []string{"kw", "kg"})
	SetLXOn(false)
	st := LX()
	if !st.Ready || st.Name != "测试音源" || len(st.Platforms) != 2 || st.On || st.Error != "" {
		t.Fatalf("status = %+v", st)
	}
	NoteLXFailed(errors.New("地址返回 404 Not Found"))
	if st = LX(); st.Ready || st.Error != "地址返回 404 Not Found" || st.Name != "" {
		t.Fatalf("status after a failure = %+v", st)
	}
}
