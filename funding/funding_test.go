package funding

import (
	"context"
	"fmt"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"strings"
	"sync/atomic"
	"testing"
	"time"
)

func TestBuiltinParses(t *testing.T) {
	if p := Builtin(); len(p.Goals) == 0 {
		t.Fatal("built-in progress has no goals")
	}
}

func TestParseRejectsBadEdits(t *testing.T) {
	for _, s := range []string{
		`{"raised": 1, "goals": []}`,
		`{"raised": -1, "goals": [{"at": 500, "title": "a"}]}`,
		`{"raised": 1, "goals": [{"at": 500, "title": "a"}, {"at": 400, "title": "b"}]}`,
		`{"raised": 1, "goals": [{"at": 500, "title": ""}]}`,
		`{"raised": 1, goals: []`,
	} {
		if _, err := Parse([]byte(s)); err == nil {
			t.Errorf("accepted %s", s)
		}
	}
}

func TestKeeperFallsBackAndRemembers(t *testing.T) {
	ok := true
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if !ok {
			w.WriteHeader(http.StatusBadGateway)
			return
		}
		_, _ = w.Write([]byte(`{"raised": 320, "backers": 9, "goals": [{"at": 500, "title": "安卓"}, {"at": 1000, "title": "iOS"}]}`))
	}))
	defer srv.Close()
	was, self := Places, Self
	Places, Self = []struct{ From, URL string }{{"github", srv.URL}}, ""
	defer func() { Places, Self = was, self }()

	file := filepath.Join(t.TempDir(), "funding.json")
	k := &Keeper{Client: srv.Client(), Enabled: true, File: file}
	if v := k.Get(context.Background()); v.From != "github" || v.Raised != 320 {
		t.Fatalf("first read: %+v", v)
	}
	// A new start with the network down keeps the last answer.
	ok = false
	k2 := &Keeper{Client: srv.Client(), Enabled: true, File: file}
	if v := k2.Get(context.Background()); v.From != "saved" || v.Raised != 320 || v.Error == "" {
		t.Fatalf("offline read: %+v", v)
	}
	// With nothing saved and checks off, the built-in copy.
	k3 := &Keeper{Enabled: false, File: filepath.Join(t.TempDir(), "none.json")}
	if v := k3.Get(context.Background()); v.From != "builtin" {
		t.Fatalf("builtin read: %+v", v)
	}
}

const progressJSON = `{"raised": %d, "backers": 3, "goals": [{"at": 500, "title": "安卓"}, {"at": 1000, "title": "iOS"}]}`

// service stands in for the author's service and GitHub: each answers with its own amount,
// after its own delay, or fails.
type service struct {
	selfRaised, hubRaised int
	selfDelay             time.Duration
	selfDown, hubDown     atomic.Bool
	avatarHits            atomic.Int32
}

func (s *service) start(t *testing.T) *httptest.Server {
	t.Helper()
	png := []byte("\x89PNG\r\n\x1a\n0000000000000000")
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch {
		case strings.HasPrefix(r.URL.Path, "/hub"):
			if s.hubDown.Load() {
				w.WriteHeader(http.StatusBadGateway)
				return
			}
			_, _ = w.Write([]byte(fmt.Sprintf(progressJSON, s.hubRaised)))
		case s.selfDown.Load():
			w.WriteHeader(http.StatusBadGateway)
		case r.URL.Path == "/self/progress.json":
			time.Sleep(s.selfDelay)
			_, _ = w.Write([]byte(fmt.Sprintf(progressJSON, s.selfRaised)))
		case r.URL.Path == "/self/partners":
			_, _ = w.Write([]byte(`{"items":[{"id":1,"name":"*皮","avatar":"/avatars/1-ab.png","amount":1888},` +
				`{"id":2,"name":"A*d","avatar":"/avatars/../x.png","message":"YYDS","amount":500},{"id":3,"name":"匿名同路人","avatar":"/avatars/3-cd.blur.png","amount":100}]}`))
		case r.URL.Path == "/self/avatars/1-ab.png":
			s.avatarHits.Add(1)
			_, _ = w.Write(png)
		default:
			w.WriteHeader(http.StatusNotFound)
		}
	}))
	t.Cleanup(srv.Close)
	was, self, wait := Places, Self, SelfWait
	Places, Self, SelfWait = []struct{ From, URL string }{{"github", srv.URL + "/hub"}}, srv.URL+"/self", 300*time.Millisecond
	t.Cleanup(func() { Places, Self, SelfWait = was, self, wait })
	return srv
}

func TestSelfComesFirst(t *testing.T) {
	s := &service{selfRaised: 68, hubRaised: 45, selfDelay: 100 * time.Millisecond}
	srv := s.start(t)
	k := &Keeper{Client: srv.Client(), Enabled: true, File: filepath.Join(t.TempDir(), "funding.json")}
	if v := k.Get(context.Background()); v.From != "self" || v.Raised != 68 {
		t.Fatalf("a slower service still wins within the wait: %+v", v.Progress)
	}
	// 等后台预热头像收尾，避免和 TempDir 清理撞车
	for range 20 {
		k.avMu.Lock()
		busy := k.warming
		k.avMu.Unlock()
		if !busy {
			break
		}
		time.Sleep(10 * time.Millisecond)
	}
}

func TestSlowOrDeadSelfFallsToGitHub(t *testing.T) {
	s := &service{selfRaised: 68, hubRaised: 45, selfDelay: 2 * time.Second}
	srv := s.start(t)
	k := &Keeper{Client: srv.Client(), Enabled: true}
	start := time.Now()
	if v := k.Get(context.Background()); v.From != "github" || v.Raised != 45 {
		t.Fatalf("slow service: %+v", v.Progress)
	}
	if took := time.Since(start); took > time.Second {
		t.Fatalf("waited %v for a slow service", took)
	}
	s.selfDown.Store(true)
	k = &Keeper{Client: srv.Client(), Enabled: true}
	start = time.Now()
	if v := k.Get(context.Background()); v.From != "github" || v.Raised != 45 {
		t.Fatalf("dead service: %+v", v.Progress)
	}
	if took := time.Since(start); took > 250*time.Millisecond {
		t.Fatalf("a failed service should not be waited for: %v", took)
	}
}

func TestPartnersAndAvatarsSurviveOutage(t *testing.T) {
	s := &service{selfRaised: 68, hubRaised: 45}
	srv := s.start(t)
	file := filepath.Join(t.TempDir(), "funding.json")
	k := &Keeper{Client: srv.Client(), Enabled: true, File: file}
	v := k.Get(context.Background())
	if len(v.Partners) != 3 || v.Partners[0].Avatar != "1-ab.png" || v.Partners[1].Avatar != "" || v.Partners[2].Avatar != "3-cd.blur.png" {
		t.Fatalf("partners: %+v", v.Partners)
	}
	if _, kind, err := k.Avatar(context.Background(), "1-ab.png"); err != nil || kind != "image/png" {
		t.Fatalf("avatar: %v %q", err, kind)
	}
	if _, _, err := k.Avatar(context.Background(), "9-zz.png"); err == nil {
		t.Fatal("served a picture that is not on the list")
	}
	if _, _, err := k.Avatar(context.Background(), "../funding.json"); err == nil {
		t.Fatal("served a path outside the folder")
	}

	// The service down after it has answered: GitHub's copy is no longer kept by hand, so it
	// must not replace what the service last said, not even after a restart.
	s.selfDown.Store(true)
	k1 := &Keeper{Client: srv.Client(), Enabled: true, File: file}
	if v := k1.Get(context.Background()); v.From != "saved" || v.Raised != 68 || v.Error == "" {
		t.Fatalf("stale GitHub copy won: %s %v %q", v.From, v.Raised, v.Error)
	}

	// Everything down, a fresh start: the list and the picture are still there.
	s.hubDown.Store(true)
	k2 := &Keeper{Client: srv.Client(), Enabled: true, File: file}
	v = k2.Get(context.Background())
	if v.From != "saved" || v.Raised != 68 || len(v.Partners) != 3 {
		t.Fatalf("offline: %s %v %d", v.From, v.Raised, len(v.Partners))
	}
	if _, _, err := k2.Avatar(context.Background(), "1-ab.png"); err != nil || s.avatarHits.Load() != 1 {
		t.Fatalf("saved avatar: %v, fetched %d times", err, s.avatarHits.Load())
	}
}

func TestParsePartnersRejectsBadLists(t *testing.T) {
	for _, s := range []string{`{}`, `[]`, `{"items":[{"id":1,"name":"a","amount":-1}]}`, `{"items":[{"id":1,"name":"` + strings.Repeat("长", 41) + `","amount":1}]}`} {
		if _, err := ParsePartners([]byte(s)); err == nil {
			t.Errorf("accepted %s", s)
		}
	}
	if ps, err := ParsePartners([]byte(`{"items":[]}`)); err != nil || len(ps) != 0 {
		t.Fatalf("an empty list is a list: %v", err)
	}
}

func TestListSumGoesWithTheNames(t *testing.T) {
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch r.URL.Path {
		case "/self/progress.json": // read a moment before the latest tip
			_, _ = w.Write([]byte(`{"raised": 200, "backers": 16, "updated": "2026-12-06", "goals": [{"at": 500, "title": "安卓"}]}`))
		case "/self/partners":
			_, _ = w.Write([]byte(`{"items":[{"id":1,"name":"a","amount":22390}],"total":22390,"backers":19,"updated":"2026-12-07T23:03:00+08:00"}`))
		default:
			w.WriteHeader(http.StatusNotFound)
		}
	}))
	t.Cleanup(srv.Close)
	was, self := Places, Self
	Places, Self = nil, srv.URL+"/self"
	t.Cleanup(func() { Places, Self = was, self })
	v := (&Keeper{Client: srv.Client(), Enabled: true}).Get(context.Background())
	if v.From != "self" || v.Raised != 223.9 || v.Backers != 19 || v.Updated != "2026-12-07" || len(v.Partners) != 1 {
		t.Fatalf("numbers and names disagree: %+v", v)
	}
	if _, sum, err := parseList([]byte(`{"items":[],"total":-5,"backers":2}`)); err != nil || sum != nil {
		t.Fatalf("a bad sum must be left out, not used: %+v %v", sum, err)
	}
}
