// Package online finds songs on online platforms through their own public endpoints.
//
// Songs the platform restricts are never resolved by other means: no paid-content parsers.
// The one account used is the owner's own, on 网易云. What comes back is probed, and trial
// clips are refused.
package online

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"net"
	"net/http"
	"net/netip"
	"net/url"
	"runtime/debug"
	"slices"
	"strings"
	"sync"
	"sync/atomic"
	"syscall"
	"time"

	"trackferry/internal/audio"
	"trackferry/internal/names"
)

// Reading is one way to understand a request. Artist may be empty.
type Reading struct {
	Title  string
	Artist string
}

// Candidate is a song a platform offers.
type Candidate struct {
	Source     string        `json:"source"`
	Origin     string        `json:"origin,omitempty"` // Subsonic 条目的来源分类标识（如 qq、netease、qishui 等）
	ID         string        `json:"-"`
	Key        string        `json:"key,omitempty"` // names it to Take
	ref        string        // second platform ID, when resolving needs one
	Title      string        `json:"title"`
	Artist     string        `json:"artist"`
	Duration   time.Duration `json:"-"`
	DurationMS int64         `json:"duration_ms"`
	Restricted bool          `json:"restricted"` // members only or paid
	Member     bool          `json:"-"`          // played by the rights of the signed-in account
	Note       string        `json:"note,omitempty"`
	Dead       string        `json:"dead,omitempty"` // why it did not play a short while ago
	Why        string        `json:"why,omitempty"`  // not the song asked for
	Album      string        `json:"album,omitempty"`
	Cover      string        `json:"cover,omitempty"` // NetCover ID of the platform's picture
	Format     string        `json:"-"`               // the file as kept, when a Shaper says: flac, mp3, alac…
	File       Tech          `json:"-"`               // and what more the Shaper says of that file, for showing it
	lyric      string        // where the platform keeps the lyrics, when the search says
}

// Stream is a resolved, probed audio address.
type Stream struct {
	URL        string
	Duration   time.Duration
	Type       string
	Kbps       int // read from the audio itself, not what the platform claims
	SampleRate int
}

// Source is one platform.
type Source interface {
	Name() string
	Search(ctx context.Context, query string) ([]Candidate, error)
	// Resolve returns the audio address of a candidate (not probed yet).
	Resolve(ctx context.Context, c Candidate) (string, error)
}

// Labeled is a platform people added and named themselves.
type Labeled interface {
	Label() string
	Kind() string
	Brand() string // the software it runs, lower case: navidrome, gonic… "" when unknown
}

// Badged 是用户为自己添加的音源换上的角标图片（data URL）。
type Badged interface {
	Badge() string
}

// SlowSource 表示异地或实时聚合型音源，可声明比默认平台更宽裕的搜索超时预算。
type SlowSource interface {
	SearchBudget() time.Duration
}

// Kinds of failure.
var (
	ErrRestricted = errors.New("会员或付费歌曲")
	ErrTrial      = errors.New("只有试听片段")
	ErrNoAudio    = errors.New("平台没有给出可播音频")
	ErrLimited    = errors.New("平台限流")
)

// States of a layer.
const (
	StateHit        = "hit"
	StateMiss       = "miss"
	StateAmbiguous  = "ambiguous"
	StateRestricted = "restricted" // found, but no full audio may be played
	StateError      = "error"
	StateTimeout    = "timeout"
	StateDisabled   = "disabled"
	StateOpen       = "open"    // circuit breaker: not asked
	StateSkipped    = "skipped" // not needed
)

// Outcome is one platform's part in a lookup.
type Outcome struct {
	Source     string      `json:"source"`
	State      string      `json:"state"`
	MS         int64       `json:"ms"`
	Detail     string      `json:"detail,omitempty"`
	Candidates []Candidate `json:"candidates"`
	Near       bool        `json:"-"`               // what it has is only like what was said
	Found      int         `json:"found,omitempty"` // how many a search page got from it
}

// Found is a playable song.
type Found struct {
	Candidate Candidate
	Stream    Stream
	Near      bool // only if a character was misheard
}

// Health is a platform's recent record.
type Health struct {
	Source    string `json:"source"`
	Label     string `json:"label,omitempty"` // what people call it, for a platform not built in
	Kind      string `json:"kind,omitempty"`
	Brand     string `json:"brand,omitempty"`
	Badge     string `json:"badge,omitempty"` // 用户自选的角标图片
	Enabled   bool   `json:"enabled"`
	OK        int    `json:"ok"`
	Failed    int    `json:"failed"`
	LastMS    int64  `json:"last_ms"`
	LastAt    int64  `json:"last_at_ms"`
	LastError string `json:"last_error,omitempty"`
	OpenUntil int64  `json:"open_until_ms,omitempty"`
}

type entry struct {
	src     Source
	enabled bool
	h       Health
	fails   int
	open    time.Time
}

// Limits of one lookup.
const (
	searchTimeout  = 2200 * time.Millisecond
	totalBudget    = 5 * time.Second
	breakAfter     = 4
	breakFor       = time.Minute
	minFullShare   = 0.85
	maxPerSource   = 3
	shortestSong   = 45 * time.Second
	shownPerSource = 6
)

// Service asks all platforms. It is safe for concurrent use.
type Service struct {
	log   *slog.Logger
	probe *http.Client
	mu    sync.Mutex
	srcs  []*entry
	sem   chan struct{}

	paceMu  sync.Mutex
	pace    map[string]*pacer
	offMu   sync.Mutex
	offered map[string]Candidate // shown by Search, until picked
	order   []string

	quality atomic.Value // Quality
	techMu  sync.Mutex
	tech    map[string]Tech // what each played song really was
	// as 记下按某个键要的歌实际是哪一份：键所属的平台关着、只知道歌名时，放的是别家找到的同一首。
	as map[string]Candidate

	ahead ahead // songs found not to play, and the next ones got ready

	// Remember keeps the songs a search showed beyond this process; Recall finds one again.
	// Both optional: without them a song can be picked only while it is among the last shown.
	Remember func(map[string]Saved)
	Recall   func(key string) (Saved, bool)
}

// New returns a Service over sources in order of preference, all enabled.
func New(log *slog.Logger, client *http.Client, sources ...Source) *Service {
	s := &Service{log: log, probe: client, sem: make(chan struct{}, 4)}
	for _, x := range sources {
		s.srcs = append(s.srcs, &entry{src: x, enabled: true, h: Health{Source: x.Name()}})
	}
	return s
}

// all is the platforms as they stand: they can be added and removed while it runs.
func (s *Service) all() []*entry {
	s.mu.Lock()
	defer s.mu.Unlock()
	return slices.Clone(s.srcs)
}

// Put adds a platform after the others (a server people added: before the built-in ones), or
// puts it in place of the one of the same name, which keeps its switch and record. A new one
// starts switched on.
func (s *Service) Put(src Source) {
	defer s.forgetDead() // a server added or changed may have what did not play
	s.mu.Lock()
	defer s.mu.Unlock()
	for i, e := range s.srcs {
		if e.src.Name() == src.Name() {
			n := *e
			n.src = src
			s.srcs[i] = &n
			return
		}
	}
	e := &entry{src: src, enabled: true, h: Health{Source: src.Name()}}
	if _, own := src.(Labeled); !own {
		s.srcs = append(s.srcs, e)
		return
	}
	// A server people added holds their own music: it comes before the platforms, after the
	// servers added before it.
	at := 0
	for at < len(s.srcs) {
		if _, own := s.srcs[at].src.(Labeled); !own {
			break
		}
		at++
	}
	s.srcs = append(s.srcs[:at], append([]*entry{e}, s.srcs[at:]...)...)
}

// Drop removes a platform; false when there is none of that name.
func (s *Service) Drop(name string) bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	for i, e := range s.srcs {
		if e.src.Name() == name {
			s.srcs = slices.Delete(s.srcs, i, i+1)
			return true
		}
	}
	return false
}

// SetEnabled switches a platform; false for an unknown name.
func (s *Service) SetEnabled(name string, on bool) bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	for _, e := range s.srcs {
		if e.src.Name() == name {
			e.enabled = on
			if on {
				defer s.forgetDead() // what it has may play now
			}
			return true
		}
	}
	return false
}

// Health lists all platforms.
func (s *Service) Health() []Health {
	s.mu.Lock()
	defer s.mu.Unlock()
	out := []Health{}
	for _, e := range s.srcs {
		h := e.h
		h.Enabled = e.enabled
		if l, ok := e.src.(Labeled); ok {
			h.Label, h.Kind, h.Brand = l.Label(), l.Kind(), l.Brand()
		}
		if b, ok := e.src.(Badged); ok {
			h.Badge = b.Badge()
		}
		if time.Now().Before(e.open) {
			h.OpenUntil = e.open.UnixMilli()
		}
		out = append(out, h)
	}
	return out
}

func (s *Service) record(e *entry, took time.Duration, err error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	e.h.LastMS, e.h.LastAt = took.Milliseconds(), time.Now().UnixMilli()
	if err == nil {
		e.h.OK++
		e.fails, e.h.LastError = 0, ""
		return
	}
	e.h.Failed++
	e.h.LastError = describe(err)
	if e.fails++; e.fails >= breakAfter {
		e.open, e.fails = time.Now().Add(breakFor), 0
	}
}

// Describe is err for people, without addresses.
func Describe(err error) string { return describe(err) }

func describe(err error) string {
	var r refused
	if errors.As(err, &r) {
		return r.Error()
	}
	if errors.Is(err, context.DeadlineExceeded) {
		return "超时"
	}
	for _, k := range []error{ErrRestricted, ErrTrial, ErrNoAudio, ErrLimited} {
		if errors.Is(err, k) {
			return k.Error()
		}
	}
	var he httpError
	if errors.As(err, &he) {
		return he.Error()
	}
	var ne net.Error
	if errors.As(err, &ne) {
		if ne.Timeout() {
			return "超时"
		}
		return "连不上平台"
	}
	if errors.Is(err, context.Canceled) {
		return "没等它回答：别处已经找到了"
	}
	if errors.Is(err, io.ErrUnexpectedEOF) || errors.Is(err, io.EOF) {
		return "平台回到一半断了"
	}
	var se *json.SyntaxError
	var te *json.UnmarshalTypeError
	if errors.As(err, &se) || errors.As(err, &te) {
		return "平台回的不是歌曲数据，可能地址不对、要先登录，或者被拦下了"
	}
	// 自己加的音乐服务器等写好的中文原因（「用户名或密码不对」「服务器说：…」）原样给人看，只要不带地址
	if msg := err.Error(); readableReason(msg) {
		return msg
	}
	return "平台返回了看不懂的内容"
}

// readableReason 是写给人看的原因：有汉字、不长、不带地址。
func readableReason(msg string) bool {
	if msg == "" || len([]rune(msg)) > 60 || strings.Contains(msg, "://") || strings.ContainsAny(msg, "/\\") && strings.Contains(msg, ".") {
		return false
	}
	for _, r := range msg {
		if r >= 0x4e00 && r <= 0x9fff {
			return true
		}
	}
	return false
}

// reason is describe with what the platform's answer looked like, for the log. Other errors
// may carry addresses.
func reason(err error) string {
	for _, k := range []error{ErrRestricted, ErrTrial, ErrNoAudio} {
		if errors.Is(err, k) {
			return err.Error()
		}
	}
	return describe(err)
}

type progressKey struct{}

// WithProgress has f called with every change of a platform's outcome during Find, from
// several goroutines.
func WithProgress(ctx context.Context, f func(Outcome)) context.Context {
	return context.WithValue(ctx, progressKey{}, f)
}

// StateAsking is an outcome still being worked out.
const StateAsking = "asking"

type hit struct {
	c     Candidate
	named bool // the request names the artist
	near  bool // only if a character was misheard
	latin bool // the artist named is only the Latin part of a mixed credit ("Air" for "艾热AIR")
}

// Find looks a song up on every enabled platform. request is the whole utterance.
func (s *Service) Find(ctx context.Context, readings []Reading, request string) (*Found, []Outcome) {
	tell, _ := ctx.Value(progressKey{}).(func(Outcome))
	if tell == nil {
		tell = func(Outcome) {}
	}
	ctx, cancel := context.WithTimeout(ctx, s.findBudget())
	defer cancel()
	srcs := s.all()
	outs := make([]Outcome, len(srcs))
	hits := make([][]hit, len(srcs))
	query := strings.TrimSpace(readings[0].Title + " " + readings[0].Artist)
	if len(readings) > 1 {
		query = readings[len(readings)-1].Title // the whole phrase
	}
	var wg sync.WaitGroup
	for i, e := range srcs {
		outs[i] = Outcome{Source: e.src.Name(), Candidates: []Candidate{}}
		s.mu.Lock()
		on, open := e.enabled, time.Now().Before(e.open)
		s.mu.Unlock()
		if !on {
			outs[i].State = StateDisabled
			continue
		}
		if open {
			outs[i].State, outs[i].Detail = StateOpen, "连续失败，暂停询问一会儿"
			continue
		}
		wg.Go(func() {
			start := time.Now()
			tell(Outcome{Source: e.src.Name(), State: StateAsking, Detail: "正在搜", Candidates: []Candidate{}})
			budget := searchTimeout
			if slow, ok := e.src.(SlowSource); ok && slow.SearchBudget() > budget {
				budget = slow.SearchBudget()
			}
			sctx, done := context.WithTimeout(ctx, budget)
			defer done()
			s.sem <- struct{}{}
			cands, err := s.search(sctx, e.src, query)
			<-s.sem
			if ctx.Err() == nil || errors.Is(ctx.Err(), context.DeadlineExceeded) {
				s.record(e, time.Since(start), err)
			}
			outs[i].MS = time.Since(start).Milliseconds()
			if err != nil {
				outs[i].State, outs[i].Detail = StateError, describe(err)
				if outs[i].Detail == "超时" {
					outs[i].State = StateTimeout
				}
				tell(outs[i])
				return
			}
			outs[i].Candidates = slices.Clone(cands[:min(shownPerSource, len(cands))])
			hits[i] = choose(cands, readings, request)
			explain(outs[i].Candidates, hits[i], readings, request)
			if len(hits[i]) == 0 {
				outs[i].State = StateMiss
				if n := len(cands); n > 0 {
					outs[i].Detail = fmt.Sprintf("搜到 %d 首，没有一首对得上", n)
				}
				tell(outs[i])
			} else {
				o := outs[i]
				o.State, o.Detail = StateAsking, "正在核对能不能放"
				tell(o)
			}
		})
	}
	wg.Wait()

	// A platform that has what was said outweighs those that only have something like it.
	exact := slices.ContainsFunc(hits, func(hs []hit) bool { return len(hs) > 0 && !hs[0].near })
	for i := range hits {
		if len(hits[i]) == 0 || !hits[i][0].near {
			continue
		}
		outs[i].Near = true
		if exact {
			hits[i] = nil
			outs[i].State, outs[i].Detail = StateMiss, "只有差一个字的，另一家有完全对得上的"
			tell(outs[i])
		}
	}

	onlyFullNames(hits, func(i int) {
		outs[i].State, outs[i].Detail = StateMiss, "只对上歌手的英文简称，另一家有全名对得上的"
		tell(outs[i])
	})

	// Nobody named the singer: the platforms' first choices should agree whose song it is.
	// When they do not, the more preferred platform's choice is tried first.
	split := false
	var first *hit
	for i := range hits {
		if len(hits[i]) == 0 || hits[i][0].named {
			continue
		}
		h := &hits[i][0]
		if first == nil {
			first = h
			continue
		}
		if !shareArtist(first.c.Artist, h.c.Artist) {
			split = true
			break
		}
	}

	type result struct {
		i int
		f *Found
	}
	rctx, stop := context.WithCancel(ctx)
	defer stop()
	ch := make(chan result, len(srcs))
	turn := make(chan struct{}) // closed when the next platform may go, if they take turns
	close(turn)
	n := 0
	for i, e := range srcs {
		if len(hits[i]) == 0 {
			continue
		}
		n++
		mine, next := turn, make(chan struct{})
		if split {
			turn = next
		}
		go func() {
			defer close(next)
			<-mine
			start := time.Now()
			f, state, detail := s.resolve(rctx, e, hits[i])
			outs[i].State, outs[i].Detail = state, detail
			outs[i].MS += time.Since(start).Milliseconds()
			if f != nil && f.Near {
				outs[i].Detail = "按听错一个字找到《" + f.Candidate.Title + "》"
			}
			if split && f != nil {
				outs[i].Detail = "没说歌手，原唱说法不一，先放这家的首选"
				stop()
			}
			if f != nil || rctx.Err() == nil {
				tell(outs[i])
			}
			ch <- result{i, f}
		}()
	}
	var found *Found
	for range n {
		r := <-ch // every worker ends by the budget
		if r.f != nil && found == nil {
			found = r.f
			stop()
		} else if found != nil && outs[r.i].State != StateRestricted {
			outs[r.i].State, outs[r.i].Detail = StateSkipped, "另一家先给出了完整音频"
			tell(outs[r.i])
		}
	}
	if found != nil {
		selected := []Candidate{found.Candidate}
		s.offer(selected)
		found.Candidate = selected[0]
	}
	return found, outs
}

func shareArtist(a, b string) bool {
	return names.SameArtist(a, b)
}

// choose keeps the candidates that are the requested song, in the platform's order.
func choose(cands []Candidate, readings []Reading, request string) []hit {
	var named, latinNamed, plain, nearNamed, nearPlain []hit
	canon, nearCanon := "", ""
	for _, c := range cands {
		if names.VersionPenalty(c.Title, request) > 0 || strings.Contains(c.Title, "免费试听") {
			continue
		}
		t, _ := names.SplitTitle(c.Title)
		titles := []string{names.Norm(c.Title), names.Norm(t)}
		ok, withArtist, withLatin, near, nearArtist := false, false, false, false, false
		for _, r := range readings {
			want := names.Norm(r.Title)
			for _, title := range titles {
				if title == "" {
					continue
				}
				if r.Artist != "" {
					tier := names.ArtistMatchTier(c.Artist, r.Artist)
					switch {
					case tier >= names.MatchHanAlias:
						withArtist = withArtist || title == want
						nearArtist = nearArtist || names.NearTitle(title, want, true)
					case tier == names.MatchLatinAlias:
						withLatin = withLatin || title == want
						nearArtist = nearArtist || names.NearTitle(title, want, true)
					case title == want:
						nearArtist = nearArtist || names.CreditNear(c.Artist, r.Artist)
					}
					continue
				}
				ok = ok || title == want
				near = near || names.NearTitle(title, want, false)
				for _, a := range names.Artists(c.Artist) {
					withArtist = withArtist || a+title == want || title+a == want
					if rest, cut := strings.CutPrefix(want, a); cut {
						nearArtist = nearArtist || names.NearTitle(title, rest, true)
					}
				}
				for _, a := range names.ArtistAliases(c.Artist) {
					switch a.Kind {
					case names.AliasHan:
						withArtist = withArtist || a.Name+title == want || title+a.Name == want
						if rest, cut := strings.CutPrefix(want, a.Name); cut {
							nearArtist = nearArtist || names.NearTitle(title, rest, true)
						}
					case names.AliasLatin:
						withLatin = withLatin || a.Name+title == want || title+a.Name == want
					}
				}
			}
		}
		switch {
		case withArtist:
			named = append(named, hit{c: c, named: true})
		case withLatin:
			latinNamed = append(latinNamed, hit{c: c, named: true, latin: true})
		case ok && (canon == "" || shareArtist(canon, c.Artist)):
			canon = c.Artist
			plain = append(plain, hit{c: c})
		case nearArtist:
			nearNamed = append(nearNamed, hit{c: c, named: true, near: true})
		case near && (nearCanon == "" || shareArtist(nearCanon, c.Artist)):
			nearCanon = c.Artist
			nearPlain = append(nearPlain, hit{c: c, near: true})
		}
	}
	// What was misheard only counts when nothing is as it was said.
	for _, hs := range [][]hit{named, latinNamed, plain, nearNamed, nearPlain} {
		if len(hs) > 0 {
			return hs
		}
	}
	return nil
}

// onlyFullNames drops the platforms that matched the singer by a Latin alias alone once another
// has the singer by full name: whichever answers first plays, and it must not be the wrong one.
func onlyFullNames(hits [][]hit, dropped func(i int)) {
	if !slices.ContainsFunc(hits, func(hs []hit) bool { return len(hs) > 0 && hs[0].named && !hs[0].near && !hs[0].latin }) {
		return
	}
	for i, hs := range hits {
		if len(hs) > 0 && hs[0].latin {
			hits[i] = nil
			dropped(i)
		}
	}
}

// explain notes why shown candidates are not the song asked for.
func explain(shown []Candidate, hs []hit, readings []Reading, request string) {
next:
	for i := range shown {
		c := &shown[i]
		for _, h := range hs {
			if h.c.ID == c.ID {
				continue next
			}
		}
		t, _ := names.SplitTitle(c.Title)
		same := false
		for _, r := range readings {
			same = same || names.Norm(r.Title) == names.Norm(c.Title) || names.Norm(r.Title) == names.Norm(t)
		}
		switch {
		case names.VersionPenalty(c.Title, request) > 0 || strings.Contains(c.Title, "免费试听"):
			c.Why = "现场、翻唱、试听这类版本"
		case !same:
			c.Why = "歌名对不上"
		default:
			c.Why = "歌手对不上"
		}
	}
}

func (s *Service) resolve(ctx context.Context, e *entry, hs []hit) (*Found, string, string) {
	state, detail := StateRestricted, ErrRestricted.Error()
	for i, h := range hs {
		if i == maxPerSource {
			break
		}
		if ctx.Err() != nil {
			return nil, StateSkipped, ""
		}
		if h.c.Restricted {
			continue
		}
		st, err := s.resolveOne(ctx, e.src, h.c)
		if err == nil {
			return &Found{Candidate: h.c, Stream: st, Near: h.near}, StateHit, ""
		}
		state, detail = StateError, describe(err)
		switch {
		case errors.Is(err, ErrRestricted), errors.Is(err, ErrTrial), errors.Is(err, ErrNoAudio):
			state = StateRestricted
			s.log.Info("音源　跳过一首", "音源", e.src.Name(), "原因", reason(err))
		case detail == "超时":
			state = StateTimeout
			s.record(e, searchTimeout, err)
		default:
			s.log.Warn("音源　取不到音频", "音源", e.src.Name(), "类型", detail)
		}
	}
	return nil, state, detail
}

// search and address ask a source. What it answers is not ours to trust: a fault while
// reading it is that source's error.
func (s *Service) search(ctx context.Context, src Source, q string) (c []Candidate, err error) {
	defer s.fault(&err)
	return src.Search(ctx, q)
}

func (s *Service) address(ctx context.Context, src Source, c Candidate) (u string, err error) {
	defer s.fault(&err)
	if _, set := ctx.Value(qualityKey{}).(Quality); !set {
		ctx = context.WithValue(ctx, qualityKey{}, s.Quality())
	}
	return src.Resolve(ctx, c)
}

// Quality is how good the online audio asked for is. Both are MP3: every speaker plays it.
type Quality string

const (
	Standard Quality = "standard" // about 128 kbps
	High     Quality = "high"     // 320 kbps where the platform has it
)

type qualityKey struct{}

// A page of search results. A spoken request takes the first 15 a platform offers, as it
// always has; the search page asks for longer pages and the ones after.
type pageKey struct{}

type page struct{ n, size int }

// WithPage asks Search for page n (from 1) of size songs per platform.
func WithPage(ctx context.Context, n, size int) context.Context {
	return context.WithValue(ctx, pageKey{}, page{max(n, 1), min(max(size, 1), 50)})
}

// pageOf is the page a Search is asked for: the first 15 when nobody said.
func pageOf(ctx context.Context) (n, size int) {
	if p, ok := ctx.Value(pageKey{}).(page); ok {
		return p.n, p.size
	}
	return 1, 15
}

// QualityOf is the quality a Resolve is asked for.
func QualityOf(ctx context.Context) Quality {
	if q, ok := ctx.Value(qualityKey{}).(Quality); ok {
		return q
	}
	return High
}

// Quality is the quality asked for first; a song that does not have it comes in the standard one.
func (s *Service) Quality() Quality {
	if q, ok := s.quality.Load().(Quality); ok {
		return q
	}
	return High
}

// SetQuality changes it; false for a value that is not one.
func (s *Service) SetQuality(q Quality) bool {
	if q != Standard && q != High {
		return false
	}
	s.quality.Store(q)
	return true
}

func (s *Service) fault(err *error) {
	if p := recover(); p != nil {
		s.log.Error("在线　程序出错", "原因", fmt.Sprint(p), "位置", string(debug.Stack()))
		*err = errors.New("返回的内容读不懂")
	}
}

func (s *Service) resolveOne(ctx context.Context, src Source, c Candidate) (st Stream, err error) {
	defer func() {
		if err == nil {
			s.noteTech(c.Source+":"+c.ID, Tech{Format: "mp3", Kbps: st.Kbps, SampleRate: st.SampleRate, Bits: 16})
		}
	}()
	st, err = s.tryOne(ctx, src, c)
	free, ok := src.(interface {
		ResolveFree(context.Context, Candidate) (string, error)
	})
	var he httpError
	if !ok || ctx.Err() != nil || !errors.Is(err, ErrNoAudio) && !errors.Is(err, ErrRestricted) && !errors.As(err, &he) {
		return st, err
	}
	again, aerr := s.tryOne(ctx, freely{src, free.ResolveFree}, c)
	if aerr != nil {
		return Stream{}, err
	}
	return again, nil
}

// Tech is what a stream really is, read from its audio.
type Tech struct {
	Format     string `json:"format"`
	Kbps       int    `json:"kbps,omitempty"`
	SampleRate int    `json:"sample_rate,omitempty"`
	Bits       int    `json:"bits,omitempty"`
}

const maxTech = 5000

func (s *Service) noteTech(key string, t Tech) {
	if t.Kbps == 0 && (t.Format == "" || t.Format == "mp3") {
		return
	}
	s.techMu.Lock()
	defer s.techMu.Unlock()
	if s.tech == nil {
		s.tech = map[string]Tech{}
	}
	if len(s.tech) >= maxTech {
		clear(s.tech) // rebuilt as songs play; a song not played lately is probed again when asked
	}
	s.tech[key] = t
}

// noteForm notes which form of a song from a Shaper went out: the file as the server keeps it,
// or the MP3 it converts to. What the song shows as follows what was sent last.
func (s *Service) noteForm(f *Found, original bool) {
	c := f.Candidate
	t := Tech{Format: "mp3", Kbps: f.Stream.Kbps, SampleRate: f.Stream.SampleRate, Bits: 16}
	if original && c.Format != "" {
		t = c.File
		t.Format = c.Format
	}
	s.noteTech(c.Source+":"+c.ID, t)
}

// TechOf is what the song last played as, when it was played since the start.
func (s *Service) TechOf(key string) (Tech, bool) {
	s.techMu.Lock()
	defer s.techMu.Unlock()
	t, ok := s.tech[key]
	return t, ok
}

// CandidateMeta 返回搜索或列表缓存过的候选曲目原始技术规格及其原始来源平台。
func (s *Service) CandidateMeta(key string) (Tech, string, bool) {
	c, ok := s.candidate(key)
	if !ok {
		return Tech{}, "", false
	}
	t := c.File
	if c.Format != "" {
		t.Format = c.Format
	}
	return t, c.Origin, true
}

// freely is a source asked without its session.
type freely struct {
	Source
	resolve func(context.Context, Candidate) (string, error)
}

func (f freely) Resolve(ctx context.Context, c Candidate) (string, error) { return f.resolve(ctx, c) }

func (s *Service) tryOne(ctx context.Context, src Source, c Candidate) (Stream, error) {
	st, err := s.tryAt(ctx, src, c, s.Quality())
	var he httpError
	if err == nil || s.Quality() == Standard || ctx.Err() != nil || errors.Is(err, ErrTrial) ||
		!errors.Is(err, ErrNoAudio) && !errors.Is(err, ErrRestricted) && !errors.As(err, &he) {
		return st, err
	}
	// The better one is not there for everybody: the standard one is.
	if again, aerr := s.tryAt(ctx, src, c, Standard); aerr == nil {
		return again, nil
	}
	return st, err
}

func (s *Service) tryAt(ctx context.Context, src Source, c Candidate, q Quality) (Stream, error) {
	qctx := context.WithValue(ctx, qualityKey{}, q)
	u, err := s.address(qctx, src, c)
	if err != nil {
		return Stream{}, err
	}
	if t, ok := src.(Trusted); ok {
		if st, ok := t.Trust(qctx, u, c); ok {
			return st, nil
		}
	}
	return s.check(ctx, u, c.Duration)
}

// Trusted is a platform that can vouch for an address without it being probed: a music server
// of the user's own, which says how long its songs are. Probing its MP3 address would have it
// convert a stretch of the song for nothing. When Trust says no, the address is probed.
type Trusted interface {
	Trust(ctx context.Context, u string, c Candidate) (Stream, bool)
}

// check probes an address: it must answer with audio about as long as the song.
func (s *Service) check(ctx context.Context, u string, want time.Duration) (Stream, error) {
	body, total, ctype, err := s.fetch(ctx, u, 0)
	if err != nil {
		return Stream{}, err
	}
	off := int64(0)
	if n := audio.ID3Size(body); n > 0 {
		off = n
		if n+4096 > int64(len(body)) { // a big cover picture before the audio
			if n >= total {
				return Stream{}, ErrNoAudio
			}
			if body, _, _, err = s.fetch(ctx, u, n); err != nil {
				return Stream{}, err
			}
		} else {
			body = body[n:]
		}
	}
	info := audio.MP3Info(body, total-off)
	d := info.Duration
	if d == 0 {
		return Stream{}, fmt.Errorf("%w（不是 MP3，类型 %.24q，%d 字节）", ErrNoAudio, ctype, total)
	}
	if d < shortestSong && (want == 0 || want >= shortestSong) || want > 0 && float64(d) < minFullShare*float64(want) {
		return Stream{}, ErrTrial
	}
	return Stream{URL: u, Duration: d, Type: ctype, Kbps: info.Kbps, SampleRate: info.SampleRate}, nil
}

func (s *Service) fetch(ctx context.Context, u string, from int64) (b []byte, total int64, ctype string, err error) {
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, u, nil)
	if err != nil {
		return nil, 0, "", ErrNoAudio
	}
	req.Header.Set("User-Agent", userAgent)
	req.Header.Set("Range", fmt.Sprintf("bytes=%d-%d", from, from+32<<10-1))
	resp, err := s.probe.Do(req)
	if err != nil {
		return nil, 0, "", unaddressed(err)
	}
	defer resp.Body.Close()
	ctype = resp.Header.Get("Content-Type")
	if resp.StatusCode >= 400 {
		return nil, 0, "", httpError(resp.StatusCode)
	}
	if strings.HasPrefix(ctype, "text/") || strings.Contains(ctype, "json") {
		return nil, 0, "", fmt.Errorf("%w（给的是网页，HTTP %d）", ErrNoAudio, resp.StatusCode)
	}
	switch resp.StatusCode {
	case http.StatusPartialContent:
		_, t, _ := strings.Cut(resp.Header.Get("Content-Range"), "/")
		if _, err := fmt.Sscan(t, &total); err != nil {
			return nil, 0, "", ErrNoAudio
		}
	case http.StatusOK:
		if from > 0 {
			return nil, 0, "", ErrNoAudio
		}
		total = resp.ContentLength
	default:
		return nil, 0, "", httpError(resp.StatusCode)
	}
	b, err = io.ReadAll(io.LimitReader(resp.Body, 32<<10))
	return b, total, ctype, err
}

// Player is what a song is opened for. The zero Player takes MP3 only, which every player does.
type Player struct {
	Browser  bool   // a browser: takes FLAC, WAV and AAC as they are
	Lossless bool   // a speaker that takes lossless files as they are
	Format   string // when set, requests exactly this representation
	Original bool   // request the raw file, even when it is already an MP3
}

// Formats every speaker and browser takes as they are, and the lossless ones each takes when it
// takes lossless at all. Anything else, a music server converts to MP3.
var (
	everywhere      = map[string]bool{"mp3": true, "m4a": true, "aac": true}
	speakerLossless = map[string]bool{"flac": true, "wav": true}
	browserLossless = map[string]bool{"flac": true, "wav": true}
)

// Takes reports whether p plays a file of format f (flac, mp3…) as it is.
func (p Player) Takes(f string) bool {
	switch {
	case p.Format != "":
		return f == p.Format
	case everywhere[f]:
		return true
	case p.Browser:
		return browserLossless[f]
	case p.Lossless:
		return speakerLossless[f]
	}
	return false
}

// Shaper is a platform that has a song in more than one form, like a music server that sends
// the original file or converts it. Addresses gives the addresses to try for p, best first,
// starting from the one Resolve gave; the last one is always one every player takes.
type Shaper interface {
	Addresses(u string, c Candidate, p Player) []string
}

// Shapes reports whether the platform has its songs in more than one form. Keeping a copy of
// such a song would keep one form for every player.
func (s *Service) Shapes(name string) bool {
	for _, e := range s.all() {
		if e.src.Name() == name {
			_, ok := e.src.(Shaper)
			return ok
		}
	}
	return false
}

// Opener returns a function that opens the song's bytes, asking the platform for a fresh
// address when the current one has expired. It opens the form every player takes.
func (s *Service) Opener(f *Found) func(ctx context.Context, rng string) (*http.Response, error) {
	return s.OpenerFor(f, Player{})
}

// OpenerFor is Opener for player p: from a platform that has the song in more than one form,
// the best one p takes, and the next when that one is refused.
func (s *Service) OpenerFor(f *Found, p Player) func(ctx context.Context, rng string) (*http.Response, error) {
	var mu sync.Mutex
	var chosen atomic.Int32
	u := f.Stream.URL
	var src Source
	for _, e := range s.all() {
		if e.src.Name() == f.Candidate.Source {
			src = e.src
		}
	}
	forms := func(u string) []string {
		if sh, ok := src.(Shaper); ok {
			return sh.Addresses(u, f.Candidate, p)
		}
		return []string{u}
	}
	return func(ctx context.Context, rng string) (*http.Response, error) {
		for try := 0; ; try++ {
			mu.Lock()
			cur := u
			mu.Unlock()
			err := ErrNoAudio
			all := forms(cur)
			for i, addr := range all {
				index := int32(i + 1)
				if prior := chosen.Load(); prior != 0 && prior != index {
					continue
				}
				var resp *http.Response
				if resp, err = s.open(ctx, addr, rng); err == nil {
					if resp.StatusCode != http.StatusRequestedRangeNotSatisfiable && !chosen.CompareAndSwap(0, index) && chosen.Load() != index {
						resp.Body.Close()
						err = ErrNoAudio
						continue
					}
					if _, shaped := src.(Shaper); shaped && (rng == "" || strings.HasPrefix(rng, "bytes=0-")) { // the start of a play, not a seek
						s.noteForm(f, p.Original || p.Format != "" && p.Format != "mp3" || i < len(all)-1)
					}
					return resp, nil
				}
				if ctx.Err() != nil {
					return nil, err
				}
			}
			if try > 0 || ctx.Err() != nil || src == nil {
				return nil, err
			}
			rctx, cancel := context.WithTimeout(ctx, totalBudget)
			st, rerr := s.resolveOne(rctx, src, f.Candidate)
			cancel()
			if rerr != nil {
				return nil, rerr
			}
			mu.Lock()
			u = st.URL
			mu.Unlock()
		}
	}
}

// open asks for the bytes at addr. A refusal comes back as an error.
func (s *Service) open(ctx context.Context, addr, rng string) (*http.Response, error) {
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, addr, nil)
	if err != nil {
		return nil, err
	}
	req.Header.Set("User-Agent", userAgent)
	if rng != "" {
		req.Header.Set("Range", rng)
	}
	resp, err := s.probe.Do(req)
	if err != nil {
		return nil, unaddressed(err)
	}
	if (resp.StatusCode < 400 && !answer(resp.Header.Get("Content-Type"))) || resp.StatusCode == http.StatusRequestedRangeNotSatisfiable {
		return resp, nil
	}
	resp.Body.Close()
	if resp.StatusCode < 400 {
		return nil, errNotAudio
	}
	return nil, httpError(resp.StatusCode)
}

// errNotAudio is a platform answering with words where audio was asked for: music servers say
// "not allowed" that way, with 200 OK.
var errNotAudio = errors.New("平台没有给音频")

// answer reports whether a content type is a reply rather than audio.
func answer(ctype string) bool {
	t, _, _ := strings.Cut(strings.ToLower(ctype), ";")
	t = strings.TrimSpace(t)
	return t == "application/json" || t == "application/xml" || t == "text/xml" || t == "text/html"
}

// unaddressed is err without the address it was about: an address may carry a server's credentials.
func unaddressed(err error) error {
	var ue *url.Error
	if errors.As(err, &ue) {
		return ue.Err
	}
	return err
}

type httpError int

// Error says what the platform's answer means for the one who asked; the code itself stays
// in the value for logs and tests.
func (e httpError) Error() string {
	switch c := int(e); {
	case c == 401 || c == 403:
		return "平台这次不让读，可能是限制了访问，过一会儿再试"
	case c == 404:
		return "平台上已经没有这一项了"
	case c == 429:
		return "问平台问得太勤了，过一会儿再试"
	case c >= 500:
		return "平台那边暂时出错了，过一会儿再试"
	default:
		return fmt.Sprintf("平台没有给出内容（%d）", c)
	}
}

const userAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

// hosts are the only domains TrackFerry talks to, directly or through redirects.
// 163cn.tv and 163.cn are where the 网易云 app's share links point: they only send on to
// music.163.com, and PlaylistLink reads that one answer without following it.
var hosts = []string{"kuwo.cn", "kugou.com", "migu.cn", "music.163.com", "music.126.net", "y.qq.com", "y.gtimg.cn", "163cn.tv", "163.cn"}

func allowedHost(h string) bool {
	for _, d := range hosts {
		if h == d || strings.HasSuffix(h, "."+d) {
			return true
		}
	}
	return false
}

// Client returns the HTTP client for the platforms: it only reaches their own domains and
// never a private address, whatever an answer or redirect says. The music servers people
// added (AllowServer) are the one exception: exactly their host and port, private or not.
func Client() *http.Client {
	tr := &http.Transport{DialContext: dial(), TLSHandshakeTimeout: 3 * time.Second, ResponseHeaderTimeout: 4 * time.Second,
		MaxIdleConnsPerHost: 4, IdleConnTimeout: time.Minute, ForceAttemptHTTP2: true}
	return &http.Client{Transport: guard{tr, allowed}, CheckRedirect: redirects}
}

// ServerClient reaches one music server and nothing else: hostport, private or not. For
// trying a server before it is added.
func ServerClient(hostport string) *http.Client {
	only := func(hp string) bool { return strings.EqualFold(hp, hostport) }
	d := &net.Dialer{Timeout: 3 * time.Second}
	tr := &http.Transport{DialContext: func(ctx context.Context, network, addr string) (net.Conn, error) {
		if !only(addr) {
			return nil, errors.New("host not allowed")
		}
		return d.DialContext(ctx, network, addr)
	}, TLSHandshakeTimeout: 3 * time.Second, ResponseHeaderTimeout: 5 * time.Second, MaxIdleConnsPerHost: 2, IdleConnTimeout: time.Minute}
	return &http.Client{Transport: guard{tr, func(u *url.URL) bool { return only(HostPort(u)) }}, CheckRedirect: redirects}
}

type serverRedirectKey struct{}

// PublicClient 返回仅允许连接公网单播地址（拒绝任何私网/回环地址）的通用媒体拉取客户端，
// 用于拉取授信音源返回的外部公开封面图床等静态资源。
func PublicClient() *http.Client {
	tr := &http.Transport{DialContext: dialPublicOnly(), TLSHandshakeTimeout: 4 * time.Second, ResponseHeaderTimeout: 6 * time.Second,
		MaxIdleConnsPerHost: 4, IdleConnTimeout: time.Minute, ForceAttemptHTTP2: true}
	return &http.Client{Transport: guard{tr, func(u *url.URL) bool { return u.Scheme == "http" || u.Scheme == "https" }}, CheckRedirect: func(req *http.Request, via []*http.Request) error {
		if len(via) > 4 {
			return errors.New("too many redirects")
		}
		req.Header.Del("Authorization")
		req.Header.Del("Cookie")
		return nil
	}}
}

func redirects(req *http.Request, via []*http.Request) error {
	if len(via) > 4 {
		return errors.New("too many redirects")
	}
	// 当首跳目标是用户显式授信添加的音乐服务器（如 Subsonic）时，允许其 302 重定向到外部公网音频/图片 CDN；
	// 同时剥离潜在的认证头，且底层 dial 仍强制走公网 IP 校验，杜绝私网 SSRF。
	if len(via) > 0 && servers.has(HostPort(via[0].URL)) {
		req.Header.Del("Authorization")
		req.Header.Del("Cookie")
		*req = *req.WithContext(context.WithValue(req.Context(), serverRedirectKey{}, true))
	}
	return nil
}

func dialPublicOnly() func(ctx context.Context, network, addr string) (net.Conn, error) {
	public := &net.Dialer{Timeout: 4 * time.Second, Control: func(_, addr string, _ syscall.RawConn) error {
		ap, err := netip.ParseAddrPort(addr)
		if err != nil {
			return err
		}
		if ip := ap.Addr().Unmap(); ip.IsPrivate() || ip.IsLoopback() || ip.IsLinkLocalUnicast() || ip.IsUnspecified() || ip.IsMulticast() {
			return errors.New("refusing a private address")
		}
		return nil
	}}
	return public.DialContext
}

// dial refuses private addresses, except for the servers people added.
func dial() func(ctx context.Context, network, addr string) (net.Conn, error) {
	open := &net.Dialer{Timeout: 3 * time.Second}
	public := &net.Dialer{Timeout: 3 * time.Second, Control: func(_, addr string, _ syscall.RawConn) error {
		ap, err := netip.ParseAddrPort(addr)
		if err != nil {
			return err
		}
		if ip := ap.Addr().Unmap(); ip.IsPrivate() || ip.IsLoopback() || ip.IsLinkLocalUnicast() || ip.IsUnspecified() || ip.IsMulticast() {
			return errors.New("refusing a private address")
		}
		return nil
	}}
	return func(ctx context.Context, network, addr string) (net.Conn, error) {
		if servers.has(addr) {
			return open.DialContext(ctx, network, addr)
		}
		return public.DialContext(ctx, network, addr)
	}
}

// HostPort is a URL's host and port, the port spelled out.
func HostPort(u *url.URL) string {
	port := u.Port()
	if port == "" {
		port = "80"
		if u.Scheme == "https" {
			port = "443"
		}
	}
	return strings.ToLower(net.JoinHostPort(u.Hostname(), port))
}

// servers are the host:ports of the music servers people added.
var servers = &serverSet{m: map[string]int{}}

type serverSet struct {
	mu sync.RWMutex
	m  map[string]int
}

func (s *serverSet) has(hostport string) bool {
	s.mu.RLock()
	defer s.mu.RUnlock()
	return s.m[strings.ToLower(hostport)] > 0
}

// AllowServer lets the platforms' client reach a music server people added; ForgetServer
// takes that back. Several servers may share one host and port.
func AllowServer(hostport string) {
	servers.mu.Lock()
	servers.m[strings.ToLower(hostport)]++
	servers.mu.Unlock()
}

// ForgetServer undoes one AllowServer.
func ForgetServer(hostport string) {
	servers.mu.Lock()
	defer servers.mu.Unlock()
	k := strings.ToLower(hostport)
	if servers.m[k]--; servers.m[k] <= 0 {
		delete(servers.m, k)
	}
}

func allowed(u *url.URL) bool { return allowedHost(u.Hostname()) || servers.has(HostPort(u)) }

type guard struct {
	next http.RoundTripper
	ok   func(*url.URL) bool
}

func (g guard) RoundTrip(r *http.Request) (*http.Response, error) {
	relayed, _ := r.Context().Value(serverRedirectKey{}).(bool)
	if r.URL.Scheme != "http" && r.URL.Scheme != "https" || (!relayed && !g.ok(r.URL)) {
		return nil, errors.New("host not allowed")
	}
	return g.next.RoundTrip(r)
}

func (s *Service) findBudget() time.Duration {
	for _, e := range s.all() {
		s.mu.Lock()
		on := e.enabled && !time.Now().Before(e.open)
		s.mu.Unlock()
		if !on {
			continue
		}
		if slow, ok := e.src.(SlowSource); ok && slow.SearchBudget()+1500*time.Millisecond > totalBudget {
			return slow.SearchBudget() + 1500*time.Millisecond
		}
	}
	return totalBudget
}

// maxOffered bounds the songs shown that can still be picked.
const maxOffered = 600

// Search lists what the enabled platforms offer for a free text, interleaved, and the
// platforms that did not answer.
func (s *Service) Search(ctx context.Context, q string) ([]Candidate, []Outcome) {
	srcs := s.all()
	lists := make([][]Candidate, len(srcs))
	outs := make([]Outcome, len(srcs))
	var wg sync.WaitGroup
	for i, e := range srcs {
		outs[i] = Outcome{Source: e.src.Name(), Candidates: []Candidate{}}
		s.mu.Lock()
		on, open := e.enabled, time.Now().Before(e.open)
		s.mu.Unlock()
		switch {
		case !on:
			outs[i].State = StateDisabled
			continue
		case open:
			outs[i].State, outs[i].Detail = StateOpen, "连续失败，暂停询问一会儿"
			continue
		}
		wg.Go(func() {
			start := time.Now()
			wait := 4 * time.Second
			if slow, ok := e.src.(SlowSource); ok && slow.SearchBudget() >= wait {
				wait = slow.SearchBudget() + 1500*time.Millisecond
			}
			c, done := context.WithTimeout(ctx, wait)
			defer done()
			cands, err := s.search(c, e.src, q)
			if ctx.Err() == nil {
				s.record(e, time.Since(start), err)
			}
			outs[i].MS = time.Since(start).Milliseconds()
			switch {
			case err != nil:
				outs[i].State, outs[i].Detail = StateError, describe(err)
			case len(cands) == 0:
				outs[i].State = StateMiss
			default:
				outs[i].State, outs[i].Found, lists[i] = StateHit, len(cands), cands
			}
		})
	}
	wg.Wait()
	out := []Candidate{}
	for n := 0; ; n++ {
		more := false
		for _, l := range lists {
			if n < len(l) {
				out, more = append(out, l[n]), true
			}
		}
		if !more || len(out) >= 200 {
			break
		}
	}
	s.offer(out)
	return out, outs
}

func (s *Service) offer(out []Candidate) {
	s.offMu.Lock()
	defer s.offMu.Unlock()
	if s.offered == nil {
		s.offered = map[string]Candidate{}
	}
	for i := range out {
		c := &out[i]
		c.Key = c.Source + ":" + c.ID
		if _, ok := s.offered[c.Key]; !ok {
			s.order = append(s.order, c.Key)
		}
		s.offered[c.Key] = *c
	}
	for len(s.order) > maxOffered {
		delete(s.offered, s.order[0])
		s.order = s.order[1:]
	}
	if s.Remember != nil && len(out) > 0 {
		keep := make(map[string]Saved, len(out))
		for _, c := range out {
			keep[c.Key] = savedOf(c)
		}
		go s.Remember(keep)
	}
}

func savedOf(c Candidate) Saved {
	f := Found{Candidate: c}
	return Save(&f)
}

// Song is a song a search or list showed, by its key: among the last shown, or remembered.
func (s *Service) Song(key string) (Candidate, bool) { return s.candidate(key) }

// candidate is a song a search showed: among the last shown, or remembered.
func (s *Service) candidate(key string) (Candidate, bool) {
	s.offMu.Lock()
	c, ok := s.offered[key]
	s.offMu.Unlock()
	if ok || s.Recall == nil {
		return c, ok
	}
	saved, ok := s.Recall(key)
	if !ok || saved.Source+":"+saved.ID != key {
		return Candidate{}, false
	}
	c = saved.Found().Candidate
	c.Key = key
	s.offMu.Lock()
	if s.offered == nil {
		s.offered = map[string]Candidate{}
	}
	if _, had := s.offered[key]; !had {
		s.order = append(s.order, key)
	}
	s.offered[key] = c
	s.offMu.Unlock()
	return c, true
}

// ErrGone is a song that was not shown, or too long ago.
var ErrGone = errors.New("找不到这首在线歌了，请重新搜索")

// Take gets a song ready that Search has shown. The error is for people.
func (s *Service) Take(ctx context.Context, key string) (*Found, error) {
	f, _, err := s.take(ctx, key)
	return f, err
}

// take is Take with what each platform said of a song looked for by name.
func (s *Service) take(ctx context.Context, key string) (*Found, []Outcome, error) {
	if title, artist, ok := ByName(key); ok {
		f, outs := s.Find(ctx, []Reading{{Title: title, Artist: artist}}, strings.TrimSpace(title+" "+artist))
		if f == nil {
			return nil, outs, errors.New("在线没找到《" + title + "》")
		}
		return f, outs, nil
	}
	c, ok := s.candidate(key)
	if !ok {
		return nil, nil, ErrGone
	}
	for _, e := range s.all() {
		if e.src.Name() != c.Source {
			continue
		}
		s.mu.Lock()
		on := e.enabled
		s.mu.Unlock()
		if !on {
			return nil, nil, ErrSourceOff
		}
		ctx, cancel := context.WithTimeout(ctx, 2*totalBudget)
		defer cancel()
		st, err := s.resolveOne(ctx, e.src, c)
		if err != nil {
			s.log.Warn("音源　点的歌放不了", "音源", c.Source, "原因", reason(err))
			return nil, nil, takeError{describe(err), err}
		}
		return &Found{Candidate: c, Stream: st}, nil, nil
	}
	return nil, nil, ErrGone
}

// TakeOr is Take for a song a list holds or a page showed: when its own copy cannot be had — its
// platform switched off, a song for members, one no longer known — the same title and singer
// is looked for on the platforms switched on. title and artist name it when it is not known.
//
// A song found not to play a short while ago fails at once with ErrUnplayable (unless ctx is
// Fresh), and one got ready ahead of time is used as it is. Once it is had, or not, the song a
// list plays after it is got ready in the background.
func (s *Service) TakeOr(ctx context.Context, key, title, artist string) (*Found, error) {
	f, err := s.takeOr(ctx, key, title, artist, true)
	if f != nil {
		s.noteAs(key, f.Candidate)
	}
	return f, err
}

// noteAs 记下 key 这次实际放的是哪一份；就是它自己时清掉旧记录。
func (s *Service) noteAs(key string, c Candidate) {
	s.techMu.Lock()
	defer s.techMu.Unlock()
	if c.Source+":"+c.ID == key {
		delete(s.as, key)
		return
	}
	if s.as == nil {
		s.as = map[string]Candidate{}
	}
	if len(s.as) >= maxTech {
		clear(s.as)
	}
	s.as[key] = c
}

// PlayedAs 是按 key 要的歌最近一次实际放的那一份：别家找来代放时才有。
func (s *Service) PlayedAs(key string) (Candidate, bool) {
	s.techMu.Lock()
	defer s.techMu.Unlock()
	c, ok := s.as[key]
	return c, ok
}

func (s *Service) takeOr(ctx context.Context, key, title, artist string, now bool) (*Found, error) {
	if c, ok := s.candidate(key); ok {
		title, artist = c.Title, c.Artist
	}
	if now {
		defer s.Ahead(key)
	}
	if !fresh(ctx) {
		if why, dead := s.Dead(key, title, artist); dead {
			return nil, deadError{why}
		}
	}
	if now {
		if f := s.readyOne(key); f != nil {
			return f, nil
		}
	}
	f, outs, err := s.take(ctx, key)
	if err == nil {
		s.clearDead(key, title, artist)
		return f, nil
	}
	if ctx.Err() != nil {
		return nil, err
	}
	if said(err) != err.Error() {
		s.log.Info("音源　取不到这首", "歌", key, "细节", err)
	}
	if _, _, byName := ByName(key); byName {
		if settled(outs) {
			why := said(err)
			s.markDead(key, "", "", why)
			return nil, deadError{why}
		}
		return nil, err
	}
	if strings.TrimSpace(title) == "" {
		if definite(err) && !errors.Is(err, ErrGone) {
			why := said(err)
			s.markDead(key, "", "", why)
			return nil, deadError{why}
		}
		return nil, err
	}
	g, outs := s.Find(ctx, []Reading{{Title: title, Artist: artist}}, strings.TrimSpace(title+" "+artist))
	if g == nil {
		if definite(err) && settled(outs) && ctx.Err() == nil {
			why := said(err) + "，别家也没有"
			if errors.Is(err, ErrGone) || errors.Is(err, ErrSourceOff) {
				why = "在线没找到能放的《" + title + "》"
			}
			s.markDead(key, title, artist, why)
			return nil, deadError{why}
		}
		return nil, err
	}
	s.clearDead(key, title, artist)
	s.log.Info("音源　换了一家放", "歌名", title, "原来", key, "换成", g.Candidate.Key)
	return g, nil
}

// PageOf is the page of search results a Search is asked for, from 1: the first 15 when
// nobody said.
func PageOf(ctx context.Context) (n, size int) { return pageOf(ctx) }

// said 是放不了的原因给人看的那一句：认得的只说是哪一种，类型、字节数、平台代码这些细节留在日志里。
func said(err error) string {
	for _, e := range []error{ErrTrial, ErrRestricted, ErrNoAudio} {
		if errors.Is(err, e) {
			return e.Error()
		}
	}
	return err.Error()
}
