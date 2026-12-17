package online

import (
	"context"
	"errors"
	"testing"
	"time"
)

func TestDeadSongsAreRemembered(t *testing.T) {
	p := platform{kuwo: kuwo(kitem("1", "晴天", "周杰伦", 1)), migu: `[]`, size: full}
	s := p.start(t)
	key := NameKey("晴天", "周杰伦")
	if _, err := s.TakeOr(context.Background(), key, "", ""); !errors.Is(err, ErrUnplayable) {
		t.Fatalf("members only, nowhere else: %v", err)
	}
	if why, dead := s.Dead("kuwo:9", "晴天 ", "周杰伦"); !dead || why == "" {
		t.Fatal("the same title and singer is known not to play")
	}
	p.kuwo = kuwo(kitem("1", "晴天", "周杰伦", 0))
	if _, err := s.TakeOr(context.Background(), key, "", ""); !errors.Is(err, ErrUnplayable) {
		t.Fatalf("not asked again for half a day: %v", err)
	}
	if f, err := s.TakeOr(Fresh(context.Background()), key, "", ""); err != nil || f == nil {
		t.Fatalf("picked by hand it is asked again: %v", err)
	}
	if _, dead := s.Dead(key, "", ""); dead {
		t.Fatal("played: no longer marked")
	}
	s.markDead(key, "", "", "x")
	s.SetEnabled("migu", true)
	if _, dead := s.Dead(key, "", ""); dead {
		t.Fatal("a platform switched on: forgotten")
	}
}

func TestUnsureFailuresAreNotRemembered(t *testing.T) {
	p := platform{kuwo: "500", migu: `[]`}
	s := p.start(t)
	key := NameKey("晴天", "周杰伦")
	if _, err := s.TakeOr(context.Background(), key, "", ""); err == nil || errors.Is(err, ErrUnplayable) {
		t.Fatalf("a platform down says nothing of the song: %v", err)
	}
	if _, dead := s.Dead(key, "", ""); dead {
		t.Fatal("marked")
	}
}

func TestNextSongIsGotReady(t *testing.T) {
	p := platform{kuwo: kuwo(kitem("1", "晴天", "周杰伦", 0)), migu: `[]`, size: full}
	s := p.start(t)
	now, next := NameKey("七里香", "周杰伦"), NameKey("晴天", "周杰伦")
	s.Follow([]Want{{Key: now}, {Key: next}})
	s.Ahead(now)
	deadline := time.Now().Add(5 * time.Second)
	for {
		s.ahead.mu.Lock()
		_, ok := s.ahead.ready[next]
		s.ahead.mu.Unlock()
		if ok {
			break
		}
		if time.Now().After(deadline) {
			t.Fatal("not got ready")
		}
		time.Sleep(20 * time.Millisecond)
	}
	if got := s.Prepared(next, "", ""); got.State != "ready" || got.As == nil || got.As.Source != "kuwo" {
		t.Fatalf("prepared %+v", got)
	}
	p.kuwo = "500" // what is ready is used without asking
	if f, err := s.TakeOr(context.Background(), next, "", ""); err != nil || f == nil {
		t.Fatalf("%v", err)
	}
	if s.readyOne(next) != nil {
		t.Fatal("used once")
	}
}

func TestDeadNextIsSteppedOver(t *testing.T) {
	p := platform{kuwo: kuwo(kitem("1", "晴天", "周杰伦", 1)), migu: `[]`, size: full}
	s := p.start(t)
	a, b, c := NameKey("a", ""), NameKey("晴天", "周杰伦"), NameKey("稻香", "周杰伦")
	s.Follow([]Want{{Key: a}, {Key: b}, {Key: c}})
	s.Ahead(a)
	deadline := time.Now().Add(5 * time.Second)
	for {
		_, deadB := s.Dead(b, "", "")
		_, deadC := s.Dead(c, "", "")
		if deadB && deadC { // b found not to play, and so c asked next (the fake has only a members' song)
			return
		}
		if time.Now().After(deadline) {
			t.Fatalf("b %v c %v", deadB, deadC)
		}
		time.Sleep(20 * time.Millisecond)
	}
}

func TestTwoSongsAreGotReady(t *testing.T) {
	p := platform{kuwo: kuwo(kitem("1", "晴天", "周杰伦", 0), kitem("2", "稻香", "周杰伦", 0)), migu: `[]`, size: full}
	s := p.start(t)
	a, b, c := NameKey("七里香", "周杰伦"), NameKey("晴天", "周杰伦"), NameKey("稻香", "周杰伦")
	s.Follow([]Want{{Key: a}, {Key: b}, {Key: c}})
	s.Ahead(a)
	deadline := time.Now().Add(5 * time.Second)
	for s.Prepared(b, "", "").State != "ready" || s.Prepared(c, "", "").State != "ready" {
		if time.Now().After(deadline) {
			t.Fatalf("b %+v c %+v", s.Prepared(b, "", ""), s.Prepared(c, "", ""))
		}
		time.Sleep(20 * time.Millisecond)
	}
}
