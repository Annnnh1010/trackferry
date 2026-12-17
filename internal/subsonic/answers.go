package subsonic

import (
	"container/list"
	"errors"
	"net/url"
	"strings"
	"sync"
	"time"
)

// 服务器回答的缓存：只读的接口按“服务器 + 账号 + 方法 + 参数”记下原始回答，
// 记住的时间按内容多久会变来定；同一刻问同一件事的只真正问一次，其余等它的结果；
// 每台服务器同时在问的数目有上限，一页里几十首歌一起查也不会一下子压过去。
// 记下的是原始字节，每次照常解析，拿到的结果彼此独立，谁改了都不影响缓存里的。
// 搜索条数、偏移这些参数原样进键，不为少问而少要结果。

// keepFor 是只读接口的回答记多久；不在这里的接口（写操作、扫描状态、ping）每次都真问。
var keepFor = map[string]time.Duration{
	"search3":           30 * time.Minute,
	"getAlbum":          6 * time.Hour,
	"getArtist":         6 * time.Hour,
	"getSong":           6 * time.Hour,
	"getLyricsBySongId": 24 * time.Hour,
	"getLyrics":         24 * time.Hour,
	"getStarred2":       2 * time.Minute,
	"getPlaylists":      2 * time.Minute,
	"getPlaylist":       2 * time.Minute,
}

// changes 是写操作做完后哪些记下的回答作废。
var changes = map[string][]string{
	"star":           {"getStarred2"},
	"unstar":         {"getStarred2"},
	"createPlaylist": {"getPlaylists", "getPlaylist"},
	"updatePlaylist": {"getPlaylists", "getPlaylist"},
	"deletePlaylist": {"getPlaylists", "getPlaylist"},
	"startScan":      {""}, // 曲库要变了：这台服务器记下的全部作废
}

// missFor 是服务器明说“没有”（错误码 70）时记多久，免得同一首没有的歌反复去问。
const missFor = 10 * time.Minute

// perServer 是每台服务器同时在问的上限。
const perServer = 6

// answerBytes 是记下的回答总大小上限，超了先丢最久没用的。
const answerBytes = 48 << 20

// answerItems 是记下的回答条数上限：“没有”的回答不占字节，也不能无限多。
const answerItems = 4096

type answer struct {
	key   string
	body  []byte
	err   error // 只有服务器明说没有的才记
	until time.Time
}

type flight struct {
	done chan struct{}
	body []byte
	err  error
}

type answerCache struct {
	mu       sync.Mutex
	items    map[string]*list.Element
	order    *list.List // 前面是最近用过的
	bytes    int
	inflight map[string]*flight
	gates    map[string]chan struct{}
	// gens 是每台服务器作废过几次：问之前记下，回来时变了就不记这份回答，
	// 免得作废前发出、作废后才回来的旧回答又被记上。
	gens map[string]uint64
}

var answers = &answerCache{items: map[string]*list.Element{}, order: list.New(), inflight: map[string]*flight{}, gates: map[string]chan struct{}{}, gens: map[string]uint64{}}

// gen 是这台服务器眼下的作废次数。
func (a *answerCache) gen(scope string) uint64 {
	a.mu.Lock()
	defer a.mu.Unlock()
	return a.gens[scope]
}

// scope 是一台服务器上一个账号：同一台服务器各处临时建的 Client 共用记下的回答。
func (c *Client) scope() string { return c.base.String() + "\x00" + c.user + "\x00" }

// answerKey 不带登录参数：q 此时还没签名，Encode 按参数名排好序，同样的问法得到同样的键。
func answerKey(scope, method string, q url.Values) string {
	return scope + method + "?" + q.Encode()
}

func (a *answerCache) get(key string) (*answer, bool) {
	a.mu.Lock()
	defer a.mu.Unlock()
	el, ok := a.items[key]
	if !ok {
		return nil, false
	}
	v := el.Value.(*answer)
	if time.Now().After(v.until) {
		a.remove(el)
		return nil, false
	}
	a.order.MoveToFront(el)
	return v, true
}

// put 记下一份回答；scope 在问之后作废过（gen 变了）就不记。
func (a *answerCache) put(scope string, gen uint64, key string, body []byte, err error, ttl time.Duration) {
	a.mu.Lock()
	defer a.mu.Unlock()
	if a.gens[scope] != gen {
		return
	}
	if el, ok := a.items[key]; ok {
		a.remove(el)
	}
	if len(body) > answerBytes/8 {
		return // 太大的一份不记，免得一份挤掉一大片
	}
	a.items[key] = a.order.PushFront(&answer{key: key, body: body, err: err, until: time.Now().Add(ttl)})
	a.bytes += len(body)
	for a.bytes > answerBytes || len(a.items) > answerItems {
		a.remove(a.order.Back())
	}
}

func (a *answerCache) remove(el *list.Element) {
	v := a.order.Remove(el).(*answer)
	delete(a.items, v.key)
	a.bytes -= len(v.body)
}

// forget 丢掉一台服务器上某些接口记下的回答；method 为空是这台服务器的全部。
func (a *answerCache) forget(scope string, methods []string) {
	a.mu.Lock()
	defer a.mu.Unlock()
	a.gens[scope]++
	for key, el := range a.items {
		if !strings.HasPrefix(key, scope) {
			continue
		}
		for _, m := range methods {
			if m == "" || strings.HasPrefix(key[len(scope):], m+"?") {
				a.remove(el)
				break
			}
		}
	}
}

// gate 是一台服务器的并发闸。
func (a *answerCache) gate(scope string) chan struct{} {
	a.mu.Lock()
	defer a.mu.Unlock()
	g, ok := a.gates[scope]
	if !ok {
		g = make(chan struct{}, perServer)
		a.gates[scope] = g
	}
	return g
}

// share 让同一刻同样的问法只问一次：第一个去问，其余等它；等的人自己的期限到了就不等了。
// 带头的那次被取消时，等的人各自再问，不把别人的取消当成自己的结果。
func (a *answerCache) share(key string, wait <-chan struct{}, ask func() ([]byte, error)) ([]byte, error, bool) {
	a.mu.Lock()
	if f, ok := a.inflight[key]; ok {
		a.mu.Unlock()
		select {
		case <-f.done:
			if f.err != nil && !isAnswer(f.err) {
				return nil, nil, false
			}
			return f.body, f.err, true
		case <-wait:
			return nil, nil, false
		}
	}
	f := &flight{done: make(chan struct{}), err: errAborted}
	a.inflight[key] = f
	a.mu.Unlock()
	// ask 中途出意外也要放开等的人，不然同样的问法以后都卡住
	defer func() {
		a.mu.Lock()
		delete(a.inflight, key)
		a.mu.Unlock()
		close(f.done)
	}()
	f.body, f.err = ask()
	return f.body, f.err, true
}

// errAborted 是带头的那次没正常问完：等的人自己再问。
var errAborted = errors.New("subsonic: 请求中断")

// isAnswer 说一个错误是不是服务器给出的确定回答（而不是连不上、超时、被取消）。
func isAnswer(err error) bool {
	var se ServerError
	return errors.As(err, &se) || errors.Is(err, ErrSignIn) || errors.Is(err, ErrNotSubsonic) || errors.Is(err, ErrTooOld)
}

// isMiss 是服务器明说没有这一项。
func isMiss(err error) bool {
	var se ServerError
	return errors.As(err, &se) && se.Code == 70
}
