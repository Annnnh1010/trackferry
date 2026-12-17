// Package funding is how far the tips have carried the native apps, and who carried them. The
// author's own service has the numbers the moment a tip arrives, and the list of partners;
// progress.json in the repository is the copy the author edits by hand. Every TrackFerry asks
// the service first, GitHub and its mirrors when the service is slow or down, keeps the last
// answer, and falls back to the copy it was built with.
package funding

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"net/http"
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"sync"
	"time"
	"unicode/utf8"
)

// Goal is one milestone: what opens when the tips reach At yuan.
type Goal struct {
	At     float64 `json:"at"`
	Title  string  `json:"title"`
	Detail string  `json:"detail,omitempty"`
	Was    float64 `json:"was,omitempty"` // the amount first promised, shown struck out, when the goal moved
	Why    string  `json:"why,omitempty"` // why it moved
}

// Progress is the file as the owner writes it.
type Progress struct {
	Raised  float64 `json:"raised"`
	Backers int     `json:"backers,omitempty"`
	Updated string  `json:"updated,omitempty"` // the day the owner last changed it, as written
	Note    string  `json:"note,omitempty"`
	Goals   []Goal  `json:"goals"`
}

// View is what the page gets: the numbers and where they came from.
type View struct {
	Progress
	From      string    `json:"from"`                 // self | github | mirror | saved | builtin
	FetchedMS int64     `json:"fetched_ms,omitempty"` // when they were read from the network
	Error     string    `json:"error,omitempty"`      // why the last read failed, when it did
	Partners  []Partner `json:"partners,omitempty"`   // who tipped, most first; kept when a read fails
}

// Partner is one person on the list. Amounts are in fen, as the service gives them.
type Partner struct {
	ID      int    `json:"id"`
	Name    string `json:"name"`
	Avatar  string `json:"avatar,omitempty"` // a file name for /api/about/partners/avatar/
	Message string `json:"message,omitempty"`
	Amount  int64  `json:"amount"`
	Count   int    `json:"count,omitempty"`
	FirstAt string `json:"first_at,omitempty"`
	LastAt  string `json:"last_at,omitempty"`
}

var avatarName = regexp.MustCompile(`^[A-Za-z0-9_-][A-Za-z0-9._-]{0,79}\.(png|jpe?g|webp|gif)$`)

// ParsePartners reads and checks the service's list. A bad entry fails the whole list, so a
// broken answer never replaces a good one; an odd avatar path only loses the picture. Names
// and pictures are shown as the service gives them: whether one is masked is its call.
func ParsePartners(b []byte) ([]Partner, error) {
	list, _, err := parseList(b)
	return list, err
}

// tally is the sum the service sends with its list, read at the same moment as the names: the
// page's total and head count come from it, so they never disagree with the list below them.
type tally struct {
	Raised  float64 // yuan
	Backers int
	Updated string // the day of the latest tip
}

func parseList(b []byte) ([]Partner, *tally, error) {
	var in struct {
		Items   *[]Partner `json:"items"`
		Total   *int64     `json:"total"` // fen
		Backers *int       `json:"backers"`
		Updated string     `json:"updated"`
	}
	if err := json.Unmarshal(b, &in); err != nil || in.Items == nil {
		return nil, nil, errors.New("名单不是合法的 JSON")
	}
	items := *in.Items
	if len(items) > 2000 { // kept in the service's order, the most first
		items = items[:2000]
	}
	out := make([]Partner, 0, len(items))
	for i, p := range items {
		if p.Amount < 0 || p.Amount > 1e10 || p.Count < 0 || utf8.RuneCountInString(p.Name) > 40 || utf8.RuneCountInString(p.Message) > 200 ||
			len(p.FirstAt) > 40 || len(p.LastAt) > 40 {
			return nil, nil, fmt.Errorf("名单第 %d 位不对", i+1)
		}
		name, ok := strings.CutPrefix(p.Avatar, "/avatars/")
		if !ok || !avatarName.MatchString(name) {
			name = ""
		}
		p.Avatar = name
		out = append(out, p)
	}
	var t *tally
	if in.Total != nil && in.Backers != nil && *in.Total >= 0 && *in.Total <= 1e10 && *in.Backers >= 0 && *in.Backers <= 1e6 {
		t = &tally{Raised: float64(*in.Total) / 100, Backers: *in.Backers}
		if len(in.Updated) >= 10 {
			t.Updated = in.Updated[:10]
		}
	}
	return out, t, nil
}

// Parse reads and checks a progress file: a mistyped edit on GitHub must not break the page.
func Parse(b []byte) (Progress, error) {
	var p Progress
	d := json.NewDecoder(bytes.NewReader(b))
	if err := d.Decode(&p); err != nil {
		return p, errors.New("进度文件不是合法的 JSON")
	}
	switch {
	case p.Raised < 0 || p.Raised > 1e8:
		return p, errors.New("raised 不对")
	case p.Backers < 0 || p.Backers > 1e6:
		return p, errors.New("backers 不对")
	case len(p.Goals) == 0 || len(p.Goals) > 6:
		return p, errors.New("goals 要有 1 到 6 个")
	case utf8.RuneCountInString(p.Note) > 140 || utf8.RuneCountInString(p.Updated) > 20:
		return p, errors.New("note 或 updated 太长")
	}
	last := 0.0
	for i, g := range p.Goals {
		if g.At <= last || g.At > 1e8 || g.Title == "" || utf8.RuneCountInString(g.Title) > 24 || utf8.RuneCountInString(g.Detail) > 80 ||
			g.Was < 0 || g.Was > 1e8 || utf8.RuneCountInString(g.Why) > 80 {
			return p, fmt.Errorf("第 %d 个目标不对：金额要从小到大，标题不能空", i+1)
		}
		last = g.At
	}
	return p, nil
}

// Builtin is the empty fallback when the live service has never been reached.
func Builtin() Progress {
	return Progress{
		Goals: []Goal{
			{At: 500, Title: "安卓 + Windows 原生端", Detail: "原生播放、通知栏和锁屏控制、后台不掉线；Windows 桌面端同步开工"},
			{At: 3000, Title: "iOS + Mac 原生端", Detail: "原生播放、锁屏与灵动岛；Mac 桌面端同步开工", Was: 1000,
				Why: "原定 ¥1,000 是做安卓前拍脑袋定的。真做起来：苹果年费、测试真机、四端一起维护，咖啡和头发都在超支。只好厚着脸皮改一改，见谅～"},
		},
	}
}

// Self is the author's service. It is asked first and waited for up to SelfWait; "" leaves it out.
var Self = "https://tfapi.iuio.de/add55890"

// SelfWait is how long an answer from a fallback mirror waits for the service to answer.
var SelfWait = 3 * time.Second

// Places holds optional fallback mirrors; empty by default so everything reads live from Self.
var Places []struct{ From, URL string }

// Fresh is how long a read is used before the network is asked again. Short: a tip should show
// up within a minute, and the page is only read while someone is looking at it.
const Fresh = time.Minute

// Keeper reads the progress and keeps the last good answer, in memory and in File.
type Keeper struct {
	Client  *http.Client // the update checker's: it goes through the update proxy
	Enabled bool         // false: never asks the network (update checks are off)
	File    string       // where the last good answer is kept; "" keeps none. Pictures go beside it.
	Log     *slog.Logger

	mu     sync.Mutex
	view   *View
	asked  time.Time
	self   bool // the service has answered, now or before a restart
	asking chan struct{}

	avMu     sync.Mutex
	avFlying map[string]*avFlight // 正在取的头像：同一张同时只取一次
	warming  bool                 // 后台正在把名单上的头像一张张取下来存好
}

type avFlight struct {
	done chan struct{}
	b    []byte
	err  error
}

// avatarWait 是取一张头像最多等多久：头像不急，网慢时多等一会儿，取到就存盘，以后不再取。
const avatarWait = 30 * time.Second

type saved struct {
	Progress  Progress  `json:"progress"`
	From      string    `json:"from"`
	FetchedMS int64     `json:"fetched_ms"`
	Partners  []Partner `json:"partners,omitempty"`
	Self      bool      `json:"self,omitempty"` // the service has answered at least once
}

// Get returns the progress, reading it again when the last read is older than Fresh. A read
// that fails returns the last good answer, or the built-in copy.
func (k *Keeper) Get(ctx context.Context) View {
	return k.getView(ctx, false)
}

// ForceRefresh skips the 1-minute Fresh cooldown (with a 3s anti-spam floor) when the user opens
// the Partners page so merges or self-service updates show up immediately.
func (k *Keeper) ForceRefresh(ctx context.Context) View {
	return k.getView(ctx, true)
}

func (k *Keeper) getView(ctx context.Context, force bool) View {
	k.mu.Lock()
	if k.asking == nil {
		k.asking = make(chan struct{}, 1)
	}
	if k.view == nil {
		k.view = k.load()
		if k.File != "" && len(k.view.Partners) > 0 {
			go k.warmAvatars(k.view.Partners, Self) // 上次名单上还没存下的头像，开机后在后台补齐
		}
	}
	v := *k.view
	cooldown := Fresh
	if force {
		cooldown = 3 * time.Second
	}
	due := k.Enabled && k.Client != nil && time.Since(k.asked) >= cooldown
	k.mu.Unlock()
	if !due {
		return v
	}
	select {
	case k.asking <- struct{}{}:
	default:
		return v // another request is reading it now
	}
	defer func() { <-k.asking }()
	var partners []Partner
	var sum *tally
	var listed error
	done := make(chan struct{})
	go func() {
		defer close(done)
		partners, sum, listed = k.partners(ctx)
	}()
	got, from, err := k.read(ctx)
	<-done
	k.mu.Lock()
	defer k.mu.Unlock()
	k.asked = time.Now()
	if err == nil && from != "self" && k.self {
		// The service has answered before and the copies on GitHub are no longer kept by
		// hand, so what it last said is newer than they are: keep that until it is back.
		err = errors.New("实时服务暂时连不上")
	}
	if listed == nil {
		k.view.Partners = partners
		if k.File != "" && len(partners) > 0 {
			go k.warmAvatars(partners, Self)
		}
		if sum != nil && err != nil {
			k.view.Raised, k.view.Backers = sum.Raised, sum.Backers
			if sum.Updated != "" {
				k.view.Updated = sum.Updated
			}
		}
	} else if k.Log != nil && Self != "" {
		k.Log.Warn("同路人名单　读不到，用上次的", "原因", listed.Error())
	}
	if err != nil {
		if k.Log != nil {
			k.Log.Warn("赞赏进度　读不到，用上次的", "原因", err.Error())
		}
		k.view.Error = err.Error()
		if listed == nil {
			k.save()
		}
		return *k.view
	}
	k.self = k.self || from == "self"
	if listed == nil && sum != nil {
		// The list and its sum are one answer; progress.json is another, read a moment apart
		// (or from a copy on GitHub). Where they differ, the numbers go with the names shown.
		got.Raised, got.Backers = sum.Raised, sum.Backers
		if sum.Updated != "" {
			got.Updated = sum.Updated
		}
	}
	k.view = &View{Progress: got, From: from, FetchedMS: time.Now().UnixMilli(), Partners: k.view.Partners}
	k.save()
	return *k.view
}

func (k *Keeper) load() *View {
	if k.File != "" {
		if b, err := os.ReadFile(k.File); err == nil {
			var s saved
			if json.Unmarshal(b, &s) == nil {
				k.self = s.Self || s.From == "self"
				if s.From == "builtin" { // only the list was ever read: this build's numbers
					return &View{Progress: Builtin(), From: "builtin", Partners: s.Partners}
				}
				if p, err := Parse(mustJSON(s.Progress)); err == nil {
					return &View{Progress: p, From: "saved", FetchedMS: s.FetchedMS, Partners: s.Partners}
				}
			}
		}
	}
	return &View{Progress: Builtin(), From: "builtin"}
}

func (k *Keeper) save() {
	if k.File == "" {
		return
	}
	b := mustJSON(saved{Progress: k.view.Progress, From: k.view.From, FetchedMS: k.view.FetchedMS, Partners: k.view.Partners, Self: k.self})
	_ = os.MkdirAll(filepath.Dir(k.File), 0o700)
	tmp := k.File + ".tmp"
	if os.WriteFile(tmp, b, 0o600) == nil {
		_ = os.Rename(tmp, k.File)
	}
}

func (k *Keeper) read(ctx context.Context) (Progress, string, error) {
	// Asked all at once. The service's answer is the one wanted; a good answer from GitHub or a
	// mirror is used when the service has failed or has not answered within SelfWait.
	ctx, cancel := context.WithCancel(ctx)
	defer cancel()
	type answer struct {
		p    Progress
		from string
		err  error
	}
	asked := len(Places)
	got := make(chan answer, asked+1)
	ask := func(from, u string) {
		x, err := k.fetch(ctx, u)
		got <- answer{x, from, err}
	}
	for _, p := range Places {
		go ask(p.From, p.URL)
	}
	selfPending := Self != ""
	var wait <-chan time.Time
	if selfPending {
		asked++
		go ask("self", Self+"/progress.json")
		t := time.NewTimer(SelfWait)
		defer t.Stop()
		wait = t.C
	}
	var spare *answer
	var last error
	for asked > 0 {
		select {
		case a := <-got:
			asked--
			switch {
			case a.from == "self" && a.err == nil:
				return a.p, a.from, nil
			case a.from == "self":
				selfPending, last = false, a.err
			case a.err != nil:
				last = a.err
			case spare == nil:
				spare = &a
			}
		case <-wait:
			selfPending, wait = false, nil
		}
		if spare != nil && !selfPending {
			return spare.p, spare.from, nil
		}
	}
	if spare != nil {
		return spare.p, spare.from, nil
	}
	return Progress{}, "", last
}

func (k *Keeper) fetch(ctx context.Context, u string) (Progress, error) {
	b, err := k.get(ctx, u, 64<<10)
	if err != nil {
		return Progress{}, err
	}
	return Parse(b)
}

// partners reads the list from the service. Only the service has one.
func (k *Keeper) partners(ctx context.Context) ([]Partner, *tally, error) {
	if Self == "" {
		return nil, nil, errors.New("没有名单服务")
	}
	b, err := k.get(ctx, Self+"/partners", 1<<20)
	if err != nil {
		return nil, nil, err
	}
	return parseList(b)
}

func (k *Keeper) get(ctx context.Context, u string, limit int64) ([]byte, error) {
	return k.getFor(ctx, u, limit, 5*time.Second)
}

func (k *Keeper) getFor(ctx context.Context, u string, limit int64, wait time.Duration) ([]byte, error) {
	ctx, cancel := context.WithTimeout(ctx, wait)
	defer cancel()
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, u, nil)
	if err != nil {
		return nil, err
	}
	req.Header.Set("User-Agent", "trackferry")
	req.Header.Set("Cache-Control", "no-cache")
	res, err := k.Client.Do(req)
	if err != nil {
		return nil, errors.New("连不上")
	}
	defer res.Body.Close()
	if res.StatusCode != http.StatusOK {
		return nil, fmt.Errorf("返回 %d", res.StatusCode)
	}
	b, err := io.ReadAll(io.LimitReader(res.Body, limit+1))
	if err != nil {
		return nil, errors.New("没读完")
	}
	if int64(len(b)) > limit {
		return nil, errors.New("太大")
	}
	return b, nil
}

// ErrNoAvatar is a picture that is not on the list, not saved and cannot be fetched.
var ErrNoAvatar = errors.New("没有这张头像")

// Avatar returns a partner's picture and its type. A picture is saved beside File once
// fetched; its name carries a hash of it, so a saved one is never stale and is served
// whether or not the service can be reached.
func (k *Keeper) Avatar(ctx context.Context, name string) ([]byte, string, error) {
	if !avatarName.MatchString(name) {
		return nil, "", ErrNoAvatar
	}
	var file string
	if k.File != "" {
		file = filepath.Join(filepath.Dir(k.File), "partners", name)
		if b, err := os.ReadFile(file); err == nil {
			return b, http.DetectContentType(b), nil
		}
	}
	k.mu.Lock()
	listed := false
	if k.view != nil {
		for _, p := range k.view.Partners {
			listed = listed || p.Avatar == name
		}
	}
	k.mu.Unlock()
	if !listed || !k.Enabled || k.Client == nil || Self == "" {
		return nil, "", ErrNoAvatar
	}
	b, err := k.fetchAvatar(ctx, name, file, Self)
	if err != nil {
		return nil, "", err
	}
	return b, http.DetectContentType(b), nil
}

// fetchAvatar 从服务取一张头像并存盘；同一张正在取时等那一次的结果，不重复去取。
func (k *Keeper) fetchAvatar(ctx context.Context, name, file, selfURL string) ([]byte, error) {
	k.avMu.Lock()
	if k.avFlying == nil {
		k.avFlying = map[string]*avFlight{}
	}
	if f, ok := k.avFlying[name]; ok {
		k.avMu.Unlock()
		select {
		case <-f.done:
			return f.b, f.err
		case <-ctx.Done():
			return nil, ctx.Err()
		}
	}
	f := &avFlight{done: make(chan struct{})}
	k.avFlying[name] = f
	k.avMu.Unlock()
	defer func() {
		k.avMu.Lock()
		delete(k.avFlying, name)
		k.avMu.Unlock()
		close(f.done)
	}()
	// 带头去取的不跟着某一个页面请求的期限走：页面先关了，图照样取完存好
	b, err := k.getFor(context.WithoutCancel(ctx), selfURL+"/avatars/"+name, 1<<20, avatarWait)
	if err == nil && !strings.HasPrefix(http.DetectContentType(b), "image/") {
		b, err = nil, ErrNoAvatar
	}
	if err == nil && file != "" && os.MkdirAll(filepath.Dir(file), 0o700) == nil {
		tmp := file + ".tmp"
		if os.WriteFile(tmp, b, 0o600) == nil {
			_ = os.Rename(tmp, file)
		}
	}
	f.b, f.err = b, err
	return b, err
}

// warmAvatars 在后台把名单上还没存下的头像一张张取下来存盘，打开同路人页时直接从本地给。
func (k *Keeper) warmAvatars(ps []Partner, selfURL string) {
	if !k.Enabled || k.Client == nil || selfURL == "" || k.File == "" {
		return
	}
	k.avMu.Lock()
	if k.warming {
		k.avMu.Unlock()
		return
	}
	k.warming = true
	k.avMu.Unlock()
	defer func() {
		k.avMu.Lock()
		k.warming = false
		k.avMu.Unlock()
	}()
	for _, p := range ps {
		if p.Avatar == "" || !avatarName.MatchString(p.Avatar) {
			continue
		}
		file := filepath.Join(filepath.Dir(k.File), "partners", p.Avatar)
		if _, err := os.Stat(file); err == nil {
			continue
		}
		_, _ = k.fetchAvatar(context.Background(), p.Avatar, file, selfURL)
	}
}

func mustJSON(v any) []byte {
	b, _ := json.Marshal(v)
	return b
}
