package lxsource

import (
	"context"
	"encoding/json"
	"errors"
	"io"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"

	"trackferry/internal/online"
)

// testScript is a源 script that answers with whatever its server says, and nothing else.
const testScript = `/**
 * @name 测试音源
 * @description 只在测试里用
 * @version 0.0.1
 * @author 测试
 */
const { EVENT_NAMES, request, on, send } = globalThis.lx
const SRV = '__SRV__'
const qualitys = { kw: ['128k', '320k'] }

const httpGet = (url) => new Promise((resolve, reject) => {
  request(url, { method: 'GET', headers: { 'X-Test': 'yes' } }, (err, resp) => {
    if (err) return reject(new Error(String(err.message || 'request failed')))
    resolve(resp.body)
  })
})

on(EVENT_NAMES.request, ({ source, action, info }) => {
  if (action !== 'musicUrl') return Promise.reject(new Error('action ' + action + ' not supported'))
  const q = info.type
  return httpGet(SRV + '/play?rid=' + info.musicInfo.rid + '&q=' + q)
    .then((data) => data.url)
})

send(EVENT_NAMES.inited, {
  openDevTools: false,
  sources: {
    kw: { name: '酷我（测试）', type: 'music', actions: ['musicUrl'], qualitys: qualitys.kw },
  },
})
`

// playServer answers the addresses the script asks for.
func playServer(t *testing.T, seen *[]string, mu *sync.Mutex) *httptest.Server {
	t.Helper()
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		mu.Lock()
		*seen = append(*seen, r.URL.Path+"?"+r.URL.RawQuery+"|"+r.Header.Get("X-Test"))
		mu.Unlock()
		w.Header().Set("Content-Type", "application/json")
		_ = json.NewEncoder(w).Encode(map[string]string{"url": "https://example.test/audio.mp3"})
	}))
	t.Cleanup(srv.Close)
	return srv
}

func loadScript(t *testing.T, script string) *Runtime {
	t.Helper()
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		_, _ = io.WriteString(w, script)
	}))
	t.Cleanup(srv.Close)
	r, err := Load(context.Background(), srv.URL+"/source.js", "", srv.Client(), slog.New(slog.DiscardHandler))
	if err != nil {
		t.Fatalf("Load: %v", err)
	}
	t.Cleanup(r.Close)
	return r
}

func TestLoadReadsHeaderAndSources(t *testing.T) {
	r := loadScript(t, testScript)
	if got := r.Label(); got != "测试音源" {
		t.Fatalf("name = %q", got)
	}
	info := r.Info()
	if info.Version != "0.0.1" || info.Author != "测试" {
		t.Fatalf("header = %+v", info)
	}
	if !r.Offers("kuwo") {
		t.Fatal("kuwo not offered")
	}
	if r.Offers("kugou") || r.Offers("netease") || r.Offers("nope") {
		t.Fatal("offers a platform the script does not have")
	}
	list := r.Platforms()
	if len(list) != 1 || list[0].Key != "kw" || len(list[0].Qualitys) != 2 {
		t.Fatalf("platforms = %+v", list)
	}
}

func TestURLAsksTheScript(t *testing.T) {
	var (
		mu   sync.Mutex
		seen []string
	)
	srv := playServer(t, &seen, &mu)
	r := loadScript(t, strings.ReplaceAll(testScript, "__SRV__", srv.URL))
	c := online.Candidate{Source: "kuwo", ID: "228908", Title: "成都", Artist: "赵雷", Duration: 210 * time.Second}
	u, err := r.URL(context.Background(), "kuwo", c, online.High)
	if err != nil {
		t.Fatalf("URL: %v", err)
	}
	if u != "https://example.test/audio.mp3" {
		t.Fatalf("address = %q", u)
	}
	mu.Lock()
	defer mu.Unlock()
	if len(seen) != 1 {
		t.Fatalf("requests = %v", seen)
	}
	if !strings.Contains(seen[0], "rid=228908") {
		t.Fatalf("the song ID did not reach the script: %s", seen[0])
	}
	if !strings.Contains(seen[0], "q=320k") {
		t.Fatalf("quality did not reach the script: %s", seen[0])
	}
	if !strings.HasSuffix(seen[0], "|yes") {
		t.Fatalf("headers did not reach the script: %s", seen[0])
	}
}

// The script keeps its own quality list: asking for one it does not have must not stop it.
func TestURLFallsBackWhenQualityIsMissing(t *testing.T) {
	var (
		mu   sync.Mutex
		seen []string
	)
	srv := playServer(t, &seen, &mu)
	script := strings.ReplaceAll(testScript, "['128k', '320k']", "['128k']")
	r := loadScript(t, strings.ReplaceAll(script, "__SRV__", srv.URL))
	if _, err := r.URL(context.Background(), "kuwo", online.Candidate{Source: "kuwo", ID: "1"}, online.High); err != nil {
		t.Fatalf("URL: %v", err)
	}
	mu.Lock()
	defer mu.Unlock()
	if !strings.Contains(seen[0], "q=128k") {
		t.Fatalf("asked for a quality the script does not have: %s", seen[0])
	}
}

func TestURLReportsAFailedPromise(t *testing.T) {
	script := `/**
 * @name 失败音源
 */
const { EVENT_NAMES, on, send } = globalThis.lx
on(EVENT_NAMES.request, () => Promise.reject(new Error('没有版权')))
send(EVENT_NAMES.inited, { sources: { kw: { name: '酷我', type: 'music', actions: ['musicUrl'], qualitys: ['128k'] } } })
`
	r := loadScript(t, script)
	_, err := r.URL(context.Background(), "kuwo", online.Candidate{Source: "kuwo", ID: "1"}, online.High)
	if !errors.Is(err, ErrNoURL) {
		t.Fatalf("err = %v, want ErrNoURL", err)
	}
	if !strings.Contains(err.Error(), "没有版权") {
		t.Fatalf("the script's reason was lost: %v", err)
	}
}

func TestLoadFailsWithoutInited(t *testing.T) {
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		_, _ = io.WriteString(w, `console.log('no inited here')`)
	}))
	defer srv.Close()
	ctx, cancel := context.WithTimeout(context.Background(), 300*time.Millisecond)
	defer cancel()
	_, err := Load(ctx, srv.URL+"/source.js", "", srv.Client(), slog.New(slog.DiscardHandler))
	if !errors.Is(err, ErrInit) {
		t.Fatalf("err = %v, want ErrInit", err)
	}
}

func TestLoadFailsOnBrokenScript(t *testing.T) {
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		_, _ = io.WriteString(w, `const x = ;`)
	}))
	defer srv.Close()
	_, err := Load(context.Background(), srv.URL+"/source.js", "", srv.Client(), slog.New(slog.DiscardHandler))
	if !errors.Is(err, ErrInit) {
		t.Fatalf("err = %v, want ErrInit", err)
	}
}

// lx.utils is what the more elaborate scripts lean on.
func TestUtils(t *testing.T) {
	script := `/**
 * @name 工具音源
 */
const { EVENT_NAMES, on, send, utils } = globalThis.lx
const md5sum = utils.crypto.md5('abc')
const hex = utils.buffer.bufToString(utils.buffer.from('你好'), 'hex')
const roundtrip = utils.buffer.bufToString(utils.buffer.from('6869', 'hex'), 'utf8')
on(EVENT_NAMES.request, ({ info }) => Promise.resolve([md5sum, hex, roundtrip, String(info.musicInfo.name)].join('|')))
send(EVENT_NAMES.inited, { sources: { kw: { name: '酷我', type: 'music', actions: ['musicUrl'], qualitys: ['128k'] } } })
`
	r := loadScript(t, script)
	u, err := r.URL(context.Background(), "kuwo", online.Candidate{Source: "kuwo", ID: "1", Title: "成都"}, online.High)
	if err != nil {
		t.Fatalf("URL: %v", err)
	}
	want := "900150983cd24fb0d6963f7d28e17f72|e4bda0e5a5bd|hi|成都"
	if u != want {
		t.Fatalf("utils = %q, want %q", u, want)
	}
}

func TestZlibRoundTrip(t *testing.T) {
	script := `/**
 * @name 压缩音源
 */
const { EVENT_NAMES, on, send, utils } = globalThis.lx
on(EVENT_NAMES.request, () => utils.zlib.deflate(utils.buffer.from('成都')).then((packed) => utils.zlib.inflate(packed)).then((back) => utils.buffer.bufToString(back, 'utf8')))
send(EVENT_NAMES.inited, { sources: { kw: { name: '酷我', type: 'music', actions: ['musicUrl'], qualitys: ['128k'] } } })
`
	r := loadScript(t, script)
	u, err := r.URL(context.Background(), "kuwo", online.Candidate{Source: "kuwo", ID: "1"}, online.High)
	if err != nil {
		t.Fatalf("URL: %v", err)
	}
	if u != "成都" {
		t.Fatalf("zlib round trip = %q", u)
	}
}

// The template people copy must start as it is.
func TestTemplateScriptLoads(t *testing.T) {
	path := filepath.Join("..", "..", "docs", "samples", "lx-source-example.js")
	r, err := Load(context.Background(), path, "", nil, slog.New(slog.DiscardHandler))
	if err != nil {
		t.Fatalf("Load: %v", err)
	}
	defer r.Close()
	if r.Label() != "我的洛雪音源（模板）" {
		t.Fatalf("name = %q", r.Label())
	}
	for _, p := range []string{"kuwo", "kugou", "migu"} {
		if !r.Offers(p) {
			t.Fatalf("%s not offered", p)
		}
	}
	if r.Offers("netease") {
		t.Fatal("the template must not claim 网易云: it has no way to answer")
	}
}

// setInterval-driven scripts are unusual but legal: the timer must fire while we wait.
func TestTimerRuns(t *testing.T) {
	script := `/**
 * @name 定时音源
 */
const { EVENT_NAMES, on, send } = globalThis.lx
on(EVENT_NAMES.request, () => new Promise((resolve) => {
  setTimeout(() => resolve('https://example.test/late.mp3'), 5)
}))
send(EVENT_NAMES.inited, { sources: { kw: { name: '酷我', type: 'music', actions: ['musicUrl'], qualitys: ['128k'] } } })
`
	r := loadScript(t, script)
	u, err := r.URL(context.Background(), "kuwo", online.Candidate{Source: "kuwo", ID: "1"}, online.High)
	if err != nil {
		t.Fatalf("URL: %v", err)
	}
	if u != "https://example.test/late.mp3" {
		t.Fatalf("address = %q", u)
	}
}
