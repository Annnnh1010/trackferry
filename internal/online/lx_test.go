package online

import (
	"context"
	"errors"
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
	lx := &script{offers: true, url: "https://example.test/a.mp3"}
	wrapped := WrapLX(src, lx)
	u, err := wrapped.(interface {
		ResolveFree(context.Context, Candidate) (string, error)
	}).ResolveFree(context.Background(), Candidate{Source: "kuwo", ID: "1"})
	if err != nil {
		t.Fatalf("ResolveFree: %v", err)
	}
	if u != "https://example.test/a.mp3" {
		t.Fatalf("address = %q", u)
	}
	if len(lx.asked) != 1 || lx.asked[0] != "kuwo" {
		t.Fatalf("asked %v", lx.asked)
	}
	if src.free != 0 {
		t.Fatal("the platform's own free attempt should not be asked when the script answered")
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
