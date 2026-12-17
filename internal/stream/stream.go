// Package stream serves the audio TrackFerry pushes to speakers and records when a speaker
// fetches it. A speaker fetching our URL is the first hard evidence that a takeover
// landed: the play call's receipt and the player status alone do not prove it.
//
// Every stream gets an unguessable token that expires; the speaker needs no login, so the
// token is the only access control. Only files TrackFerry itself chose are served.
package stream

import (
	"bytes"
	"context"
	crand "crypto/rand"
	_ "embed"
	"encoding/binary"
	"encoding/hex"
	"errors"
	"fmt"
	"io"
	"io/fs"
	"log/slog"
	"math"
	"math/rand/v2"
	"mime"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"regexp"
	"strconv"
	"strings"
	"sync"
	"time"

	"trackferry/internal/audio"
)

// ttl is how long a stream URL stays valid after it was handed out.
const ttl = 6 * time.Hour

// Fetch is evidence that a speaker requested a stream.
type Fetch struct {
	At     time.Time
	Remote string // speaker's IP
	Range  string
}

// Handle is one registered stream.
type Handle struct {
	URL      string
	Path     string // "/stream/<token>.<ext>"，可拼接不同线路前缀生成新 URL
	Label    string
	Duration time.Duration // play length when known (the tone), else 0

	it  *item
	srv *Server

	fetched   chan struct{}
	restarted chan struct{}
	hold      chan struct{} // non-nil: a replay from the start waits until it is closed

	mu              sync.Mutex
	first           Fetch
	count           int
	served          Served
	watch           func(Served)
	speechDelivered bool
	speechCovered   int64
	speechEnding    bool
}

// Served is how much of a stream the speaker took so far.
type Served struct {
	Bytes    int64 // of the current request, from its range's start
	Total    int64
	Requests int
	Open     bool
}

// Watch has f called while the speaker fetches, a few times a second at most.
func (h *Handle) Watch(f func(Served)) {
	h.mu.Lock()
	h.watch = f
	h.mu.Unlock()
}

// counter reports what passes through a response.
type counter struct {
	http.ResponseWriter
	h                                    *Handle
	last                                 time.Time
	speechStart, speechSize, speechBytes int64
}

func (c *counter) Unwrap() http.ResponseWriter { return c.ResponseWriter }

func (c *counter) WriteHeader(code int) {
	h := c.h
	h.mu.Lock()
	var from, to, total int64
	if _, err := fmt.Sscanf(c.Header().Get("Content-Range"), "bytes %d-%d/%d", &from, &to, &total); err == nil {
		h.served.Bytes, h.served.Total = from, total
		c.speechStart, c.speechSize = from, total
	} else if n, err := strconv.ParseInt(c.Header().Get("Content-Length"), 10, 64); err == nil && code == http.StatusOK {
		h.served.Bytes, h.served.Total = 0, n
		c.speechSize = n
	}
	h.mu.Unlock()
	c.ResponseWriter.WriteHeader(code)
}

func (c *counter) Write(b []byte) (int, error) {
	n, err := c.ResponseWriter.Write(b)
	c.add(int64(n), false)
	return n, err
}

func (c *counter) add(n int64, done bool) {
	h := c.h
	h.mu.Lock()
	h.served.Bytes += n
	c.speechBytes += n
	if h.it != nil && h.it.speech && c.speechSize > 0 && c.speechStart <= h.speechCovered {
		h.speechCovered = max(h.speechCovered, c.speechStart+c.speechBytes)
		if h.speechCovered >= c.speechSize {
			h.speechDelivered = true
			if h.speechEnding {
				h.it.data = nil
			}
		}
	}
	h.served.Requests, h.served.Open = h.count, !done
	s, f := h.served, h.watch
	h.mu.Unlock()
	if f != nil && (done || time.Since(c.last) > 300*time.Millisecond) {
		c.last = time.Now()
		f(s)
	}
}

// Fetched is closed on the first request for the stream.
func (h *Handle) Fetched() <-chan struct{} { return h.fetched }

// Restarted is closed when the speaker requests the stream from the start again well after
// its first request: it finished the track and is playing it again (a one-item playlist
// on repeat), which is how speakers loop a pushed URL.
func (h *Handle) Restarted() <-chan struct{} { return h.restarted }

// replayHold is the longest a replay is kept waiting: by then the next song has long been put on,
// or nothing follows and the speaker may loop as it would have.
var replayHold = 15 * time.Second

// HoldReplays keeps a speaker that finished the song and asks for it from the start again waiting,
// without a byte, until Release or until it gives up on the request: the next song is put on in the
// meantime, so the beginning of the one that ended is not heard first.
func (h *Handle) HoldReplays() {
	h.mu.Lock()
	if h.hold == nil {
		h.hold = make(chan struct{})
	}
	h.mu.Unlock()
}

// Release lets a held replay through: the song really is to start over.
func (h *Handle) Release() {
	h.mu.Lock()
	defer h.mu.Unlock()
	if h.hold == nil {
		return
	}
	select {
	case <-h.hold:
	default:
		close(h.hold)
	}
}

// restartGap is how long after the first fetch a request from byte 0 counts as a replay
// rather than the player probing or reconnecting while it starts.
func (h *Handle) restartGap() time.Duration {
	if h.Duration > 0 {
		return h.Duration * 9 / 10
	}
	return 15 * time.Second
}

// First returns the first fetch, if any.
func (h *Handle) First() (Fetch, int) {
	h.mu.Lock()
	defer h.mu.Unlock()
	return h.first, h.count
}

type item struct {
	h         *Handle
	path      string // file on disk, or
	open      Opener // remote audio, or
	data      []byte // in-memory audio
	ctype     string
	name      string
	fixedType bool
	// The rest of a song: head, then the source from off; total is the length of both.
	head       []byte
	off, total int64
	expires    time.Time
	here       bool // heard in a browser, not on a speaker
	speech     bool // short-lived AI reply
	speechSize int64
}

// Server registers and serves streams.
// URLWithBase 使用指定的基地址拼接该流的取流链接（同一令牌可无缝切换在家/在外线路）。
func (h *Handle) URLWithBase(base string) string {
	if h == nil {
		return ""
	}
	b := strings.TrimRight(strings.TrimSpace(base), "/")
	if b == "" || h.Path == "" {
		return h.URL
	}
	return b + h.Path
}

type Server struct {
	baseMu   sync.RWMutex
	base     string // 兼容旧单地址，或当前默认取歌地址
	homeBase string // 在家（局域网）地址
	awayBase string // 在外（公网）地址（仅当取歌路径可用时非空）
	musicDir string
	Log      *slog.Logger // optional: one line per speaker request (never the token)
	// Remote opens songs that are not files: those whose name starts with one of RemotePrefixes
	// (a music server's). It returns the URL extension (".flac") too; a nil Opener means it
	// has no such song.
	Remote         func(rel string) (Opener, string)
	RemotePrefixes []string
	// MP3 converts lossless songs for speakers that ask for it, and keeps what it converted.
	// Without ffmpeg (MP3.FFmpeg ""), only the music servers' songs convert, by Transcode.
	MP3 *MP3
	// Transcode has a music server convert one of its songs (a Remote name) to MP3 at kbps,
	// written to w.
	Transcode func(ctx context.Context, rel string, kbps int, w io.Writer) error

	mu      sync.Mutex
	items   map[string]*item
	indexes indexes

	toneOnce       sync.Once
	tone           []byte
	stereoToneOnce sync.Once
	stereoTone     []byte
}

// New returns a Server. base must be reachable from the speakers.
func New(base, musicDir string) *Server {
	return &Server{base: strings.TrimRight(base, "/"), musicDir: musicDir, items: map[string]*item{}}
}

// SetBase changes the address speakers are told to fetch from. Links already handed out keep
// working: they carry their own token, only the prefix changes for the next song.
func (s *Server) SetBase(v string) {
	s.baseMu.Lock()
	s.base = strings.TrimRight(strings.TrimSpace(v), "/")
	s.baseMu.Unlock()
}

// SetBases 同步设置在家、在外与默认基地址。
func (s *Server) SetBases(home, away, fallback string) {
	clean := func(v string) string { return strings.TrimRight(strings.TrimSpace(v), "/") }
	h, a, fb := clean(home), clean(away), clean(fallback)
	if fb == "" {
		if h != "" {
			fb = h
		} else {
			fb = a
		}
	}
	s.baseMu.Lock()
	s.homeBase, s.awayBase, s.base = h, a, fb
	s.baseMu.Unlock()
}

// Base reports the address currently handed to speakers.
func (s *Server) Base() string {
	s.baseMu.RLock()
	defer s.baseMu.RUnlock()
	if s.base != "" {
		return s.base
	}
	if s.homeBase != "" {
		return s.homeBase
	}
	return s.awayBase
}

// HomeBase 返回在家地址（未配置时为空）。
func (s *Server) HomeBase() string {
	s.baseMu.RLock()
	defer s.baseMu.RUnlock()
	return s.homeBase
}

// AwayBase 返回可供音箱取歌的在外地址（未配置或取歌路径不可用时为空）。
func (s *Server) AwayBase() string {
	s.baseMu.RLock()
	defer s.baseMu.RUnlock()
	return s.awayBase
}

// PreferredHomeBase 优先返回在家地址，供局域网投放（DLNA / Chromecast）使用；未设在家地址时回退到默认或在外地址。
func (s *Server) PreferredHomeBase() string {
	s.baseMu.RLock()
	defer s.baseMu.RUnlock()
	if s.homeBase != "" {
		return s.homeBase
	}
	if s.base != "" {
		return s.base
	}
	return s.awayBase
}

// HasBothBases 报告是否同时配置了可用的在家与在外取歌地址。
func (s *Server) HasBothBases() bool {
	s.baseMu.RLock()
	defer s.baseMu.RUnlock()
	return s.homeBase != "" && s.awayBase != "" && s.homeBase != s.awayBase
}

// BaseFor 按线路名返回取流基地址："home" / "away" / ""。
func (s *Server) BaseFor(route string) string {
	s.baseMu.RLock()
	defer s.baseMu.RUnlock()
	switch route {
	case "home":
		if s.homeBase != "" {
			return s.homeBase
		}
	case "away":
		if s.awayBase != "" {
			return s.awayBase
		}
	}
	if s.homeBase != "" {
		return s.homeBase
	}
	if s.base != "" {
		return s.base
	}
	return s.awayBase
}

// ErrNoBaseURL means public_base_url is not configured, so speakers cannot reach us.
var ErrNoBaseURL = errors.New("public_base_url is not set")

// FFmpeg reports whether ffmpeg is there to convert any lossless song.
func (s *Server) FFmpeg() bool { return s.MP3 != nil && s.MP3.FFmpeg != "" }

// Ready reports whether streams can be handed out.
func (s *Server) Ready() error {
	if s.Base() == "" {
		return ErrNoBaseURL
	}
	return nil
}

func (s *Server) register(it *item, ext string) (*Handle, error) {
	if err := s.Ready(); err != nil {
		return nil, err
	}
	b := make([]byte, 16)
	crand.Read(b)
	tok := hex.EncodeToString(b)
	// Some firmware picks the decoder from the URL's extension.
	it.h.Path = "/stream/" + tok + ext
	it.h.URL = s.Base() + it.h.Path
	it.h.it, it.h.srv = it, s
	it.h.fetched = make(chan struct{})
	it.h.restarted = make(chan struct{})
	it.expires = time.Now().Add(ttl)
	s.mu.Lock()
	defer s.mu.Unlock()
	now := time.Now()
	for k, v := range s.items {
		if now.After(v.expires) {
			delete(s.items, k)
		}
	}
	s.items[tok] = it
	return it.h, nil
}

// ToneLength is the built-in tone's play length.
const ToneLength = 20 * time.Second

//go:embed tone.m4a
var toneM4A []byte

//go:embed stereo_tone.m4a
var stereoToneM4A []byte

// Tone registers the built-in test tone: a gentle chime, ToneLength long, as WAV.
func (s *Server) Tone() (*Handle, error) {
	s.toneOnce.Do(func() { s.tone = chime() })
	return s.register(&item{h: &Handle{Label: "提示音", Duration: ToneLength}, data: s.tone, ctype: "audio/wav", name: "trackferry-tone.wav"}, ".wav")
}

// StereoToneLength 是立体声左右声道测试音的时长（两轮 6 秒：先左、再右、后合奏）。
const StereoToneLength = 12 * time.Second

// StereoTone 注册双声道立体声测试音（WAV）：前 2 秒左声道、中 2 秒右声道、后 2 秒双声道合奏，循环两轮。
func (s *Server) StereoTone() (*Handle, error) {
	s.stereoToneOnce.Do(func() { s.stereoTone = stereoChime() })
	return s.register(&item{h: &Handle{Label: "立体声测试音（左→右→双声道）", Duration: StereoToneLength}, data: s.stereoTone, ctype: "audio/wav", name: "trackferry-stereo-test.wav"}, ".wav")
}

// StereoToneFor 根据机型返回立体声测试音；不支持 WAV 的型号使用同源 12 秒双声道 AAC（.m4a）。
func (s *Server) StereoToneFor(noWAV bool) (*Handle, error) {
	if noWAV && len(stereoToneM4A) > 0 {
		return s.register(&item{h: &Handle{Label: "立体声测试音（左→右→双声道）", Duration: StereoToneLength}, data: stereoToneM4A, ctype: "audio/mp4", name: "trackferry-stereo-test.m4a"}, ".m4a")
	}
	return s.StereoTone()
}

// ToneFor 根据机型返回合适的内置提示音：不支持 WAV 的带屏型号返回轻量化 AAC（.m4a），其余返回 WAV。
func (s *Server) ToneFor(noWAV bool) (*Handle, error) {
	if noWAV && len(toneM4A) > 0 {
		return s.register(&item{h: &Handle{Label: "提示音", Duration: 10 * time.Second}, data: toneM4A, ctype: "audio/mp4", name: "trackferry-tone.m4a"}, ".m4a")
	}
	return s.Tone()
}

// Speech registers a short reply using the same range-capable transport as a test tone.
func (s *Server) Speech(data []byte, format string) (*Handle, error) {
	if len(data) == 0 || len(data) > 8<<20 || format != "mp3" && format != "wav" {
		return nil, errors.New("语音音频不受支持")
	}
	ext := "." + format
	meta, _ := audio.ReadMeta(bytes.NewReader(data), ext, int64(len(data)))
	h, err := s.register(&item{h: &Handle{Label: "AI 语音", Duration: meta.Duration}, speech: true, speechSize: int64(len(data)), data: data, ctype: audioTypes[ext], name: "speech" + ext}, ext)
	if err == nil {
		time.AfterFunc(max(2*time.Minute, meta.Duration+30*time.Second), h.SilenceSpeech)
	}
	return h, err
}

// CompleteSpeech retires the clip after a complete transfer, allowing an interrupted
// first download to continue with the original data.
func (h *Handle) CompleteSpeech() {
	h.mu.Lock()
	defer h.mu.Unlock()
	if h.it.speech {
		h.speechEnding = true
		if h.speechDelivered {
			h.it.data = nil
		}
	}
}

// SilenceSpeech leaves a playable response for firmware that follows or repeats the URL
// after the announcement. Any in-flight download keeps its original bytes.
func (h *Handle) SilenceSpeech() {
	h.mu.Lock()
	defer h.mu.Unlock()
	if h.it.speech {
		h.it.data = nil
	}
}

func (h *Handle) SpeechDelivered() bool {
	h.mu.Lock()
	defer h.mu.Unlock()
	return h.speechDelivered
}

// Opener opens remote audio; rng is the speaker's Range header ("" = everything).
type Opener func(ctx context.Context, rng string) (*http.Response, error)

// Proxy registers remote MP3 audio, fetched on demand. The speaker never sees its address.
func (s *Server) Proxy(open Opener, label string, d time.Duration) (*Handle, error) {
	return s.register(proxied(open, label, d), ".mp3")
}

// CastFormat reports whether a media URL and its advertised content type can be formed.
func CastFormat(format string) bool { return audioTypes["."+format] != "" }

// ProxyFormat registers a known representation for receivers that require it before fetching.
func (s *Server) ProxyFormat(open Opener, label string, d time.Duration, format string) (*Handle, error) {
	ext := "." + format
	it := proxied(open, label, d)
	it.ctype = audioTypes[ext]
	it.fixedType = true
	return s.register(it, ext)
}

func proxied(open Opener, label string, d time.Duration) *item {
	return &item{h: &Handle{Label: label, Duration: d}, open: open, ctype: "audio/mpeg"}
}

// remote reports whether a song is a music server's rather than a file.
func (s *Server) remote(rel string) bool {
	if s.Remote == nil {
		return false
	}
	for _, p := range s.RemotePrefixes {
		if p != "" && strings.HasPrefix(rel, p) {
			return true
		}
	}
	return false
}

// Song registers a library file whose play length is known (0 = unknown).
func (s *Server) Song(rel, label string, d time.Duration) (*Handle, error) {
	it, ext, err := s.song(rel, label, d)
	if err != nil {
		return nil, err
	}
	return s.register(it, ext)
}

func (s *Server) song(rel, label string, d time.Duration) (*item, string, error) {
	if s.remote(rel) {
		open, ext := s.Remote(rel)
		if open == nil {
			return nil, "", errors.New("song is no longer in the library")
		}
		ctype := audioTypes[ext]
		if ctype == "" {
			ctype = "application/octet-stream"
		}
		return &item{h: &Handle{Label: label, Duration: d}, open: open, ctype: ctype}, ext, nil
	}
	it, ext, err := s.file(rel, label)
	if err == nil {
		it.h.Duration = d
	}
	return it, ext, err
}

// ProxyHere answers a browser's request for remote MP3 audio.
func (s *Server) ProxyHere(w http.ResponseWriter, r *http.Request, open Opener, label string) {
	s.heard(w, r, proxied(open, label, 0))
}

func (s *Server) heard(w http.ResponseWriter, r *http.Request, it *item) {
	it.here, it.h.fetched, it.h.restarted = true, make(chan struct{}), make(chan struct{})
	s.serve(w, r, it)
}

// Openable reports whether a song can be opened right now.
func (s *Server) Openable(rel string) bool {
	if s.remote(rel) {
		open, _ := s.Remote(rel)
		if open == nil {
			return false
		}
		ctx, cancel := context.WithTimeout(context.Background(), 4*time.Second)
		defer cancel()
		resp, err := open(ctx, "bytes=0-0")
		if err != nil {
			return false
		}
		resp.Body.Close()
		return true
	}
	f, err := os.Open(filepath.Join(s.musicDir, filepath.FromSlash(rel)))
	if err != nil {
		return false
	}
	f.Close()
	return true
}

// File registers a file below the music directory. rel must stay inside it.
func (s *Server) File(rel, label string) (*Handle, error) {
	it, ext, err := s.file(rel, label)
	if err != nil {
		return nil, err
	}
	return s.register(it, ext)
}

func (s *Server) file(rel, label string) (*item, string, error) {
	root, err := filepath.Abs(s.musicDir)
	if err != nil {
		return nil, "", err
	}
	p := filepath.Join(root, filepath.FromSlash(rel))
	if p != root && !strings.HasPrefix(p, root+string(filepath.Separator)) {
		return nil, "", errors.New("path escapes the music directory")
	}
	if fi, err := os.Stat(p); err != nil || !fi.Mode().IsRegular() {
		return nil, "", errors.New("not a readable file")
	}
	ext := strings.ToLower(filepath.Ext(p))
	ctype := mime.TypeByExtension(ext)
	if ctype == "" {
		ctype = audioTypes[ext]
	}
	if label == "" {
		label = filepath.Base(p)
	}
	return &item{h: &Handle{Label: label}, path: p, ctype: ctype, name: filepath.Base(p)}, ext, nil
}

// TypeOf is the media type of a stream address, by its extension.
func TypeOf(url string) string {
	if t := audioTypes[strings.ToLower(filepath.Ext(url))]; t != "" {
		return t
	}
	return "audio/mpeg"
}

var audioTypes = map[string]string{".mp3": "audio/mpeg", ".flac": "audio/flac", ".m4a": "audio/mp4", ".aac": "audio/aac", ".ogg": "audio/ogg", ".wav": "audio/wav"}

// RandomFile picks an audio file from the music directory for a playback test, preferring
// MP3 (the format every speaker decodes). It looks at a bounded number of entries so a
// large library does not stall the request.
func (s *Server) RandomFile() (string, error) {
	root := s.musicDir
	var mp3, other []string
	seen := 0
	deadline := time.Now().Add(3 * time.Second)
	stop := errors.New("enough")
	err := filepath.WalkDir(root, func(p string, d fs.DirEntry, err error) error {
		if err != nil {
			return nil // unreadable folder: skip it
		}
		if seen++; seen > 20000 || time.Now().After(deadline) || len(mp3) >= 500 {
			return stop
		}
		if d.IsDir() {
			if strings.HasPrefix(d.Name(), ".") || strings.HasPrefix(d.Name(), "@") {
				return filepath.SkipDir // hidden and NAS system folders
			}
			return nil
		}
		ext := strings.ToLower(filepath.Ext(p))
		if _, ok := audioTypes[ext]; !ok {
			return nil
		}
		rel, _ := filepath.Rel(root, p)
		if ext == ".mp3" {
			mp3 = append(mp3, filepath.ToSlash(rel))
		} else {
			other = append(other, filepath.ToSlash(rel))
		}
		return nil
	})
	if err != nil && err != stop {
		return "", err
	}
	pool := mp3
	if len(pool) == 0 {
		pool = other
	}
	if len(pool) == 0 {
		return "", errors.New("no audio files found in the music directory")
	}
	return pool[rand.IntN(len(pool))], nil
}

// ServeHTTP serves GET/HEAD /stream/{token}[.ext].
func (s *Server) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet && r.Method != http.MethodHead {
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
		return
	}
	tok := strings.TrimPrefix(r.URL.Path, "/stream/")
	if i := strings.IndexByte(tok, '.'); i >= 0 {
		tok = tok[:i]
	}
	s.mu.Lock()
	it := s.items[tok]
	s.mu.Unlock()
	if it == nil || time.Now().After(it.expires) {
		http.NotFound(w, r)
		return
	}
	if it.speech {
		s.serveSpeech(w, r, it)
		return
	}
	s.serve(w, r, it)
}

func (s *Server) serve(w http.ResponseWriter, r *http.Request, it *item) {
	h := it.h
	rng := r.Header.Get("Range")
	now := time.Now()
	var replay chan struct{}
	h.mu.Lock()
	if h.count == 0 {
		h.first = Fetch{At: now, Remote: remoteIP(r), Range: rng}
		close(h.fetched)
	} else if fromStart(rng) && now.Sub(h.first.At) >= h.restartGap() && (!it.speech || h.speechDelivered) {
		select {
		case <-h.restarted:
		default:
			close(h.restarted)
		}
		if !it.speech {
			replay = h.hold
		}
	}
	h.count++
	n, since := h.count, now.Sub(h.first.At)
	h.mu.Unlock()
	if s.Log != nil && !it.here {
		s.Log.Info("音频　音箱来取", "音频", h.Label, "第几次", n, "投放后ms", since.Milliseconds(), "方式", r.Method, "范围", rng, "来自", remoteIP(r))
	}
	if replay != nil {
		wait := time.NewTimer(replayHold)
		select {
		case <-replay:
			wait.Stop()
		case <-r.Context().Done():
			wait.Stop()
			return
		case <-wait.C:
			if s.Log != nil {
				s.Log.Info("音频　放完后又来取，没等到下一首，照常给", "音频", h.Label)
			}
		}
	}

	// Audio outlives the server's general write timeout.
	http.NewResponseController(w).SetWriteDeadline(time.Now().Add(3 * time.Hour))
	if it.ctype != "" {
		w.Header().Set("Content-Type", it.ctype)
	}
	w.Header().Set("Cache-Control", "no-store")
	c := &counter{ResponseWriter: w, h: h}
	defer c.add(0, true)
	w = c
	if it.head != nil {
		s.middle(w, r, it)
		return
	}
	if it.data != nil {
		http.ServeContent(w, r, it.name, time.Time{}, bytes.NewReader(it.data))
		return
	}
	if it.open != nil {
		s.proxy(w, r, it)
		return
	}
	f, err := os.Open(it.path)
	if err != nil {
		http.Error(w, "unavailable", http.StatusNotFound)
		return
	}
	defer f.Close()
	fi, err := f.Stat()
	if err != nil {
		http.Error(w, "unavailable", http.StatusNotFound)
		return
	}
	http.ServeContent(w, r, it.name, fi.ModTime(), f)
}

// addressLike is a URL or a host:port, which may carry a token or the home address.
var addressLike = regexp.MustCompile(`[a-zA-Z][a-zA-Z0-9+.-]*://[^\s"']+|\b[\w.-]+:\d{2,5}\b`)

// withoutAddress says why a source failed with every address in it blanked out.
func withoutAddress(err error) string {
	var ue *url.Error
	if errors.As(err, &ue) {
		err = ue.Err
	}
	return addressLike.ReplaceAllString(err.Error(), "…")
}

func (s *Server) proxy(w http.ResponseWriter, r *http.Request, it *item) {
	ctx, cancel := context.WithCancel(r.Context())
	defer cancel()
	resp, err := openAgain(ctx, it.open, r.Header.Get("Range"))
	if err != nil {
		if s.Log != nil && r.Context().Err() == nil {
			s.Log.Warn("音频　来源中断", "音频", it.h.Label, "原因", withoutAddress(err))
		}
		http.Error(w, "source unavailable", http.StatusBadGateway)
		return
	}
	defer resp.Body.Close()
	if ct := resp.Header.Get("Content-Type"); !it.fixedType && strings.HasPrefix(strings.ToLower(ct), "audio/") {
		w.Header().Set("Content-Type", ct)
	}
	for _, k := range []string{"Content-Length", "Content-Range", "Accept-Ranges"} {
		if v := resp.Header.Get(k); v != "" {
			w.Header().Set(k, v)
		}
	}
	w.WriteHeader(resp.StatusCode)
	if r.Method != http.MethodHead {
		body := io.Reader(resp.Body)
		if st := s.steady(r.Context(), it, resp, cancel); st != nil {
			defer st.Close()
			body = st
		}
		n, err := io.Copy(w, body)
		if s.Log != nil && !it.here {
			s.Log.Info("音频　传完", "音频", it.h.Label, "字节", n, "完整", err == nil)
		}
	}
}

// steady wraps a response so it survives its source breaking off; nil when the response does
// not say which bytes it holds.
func (s *Server) steady(ctx context.Context, it *item, resp *http.Response, cancel context.CancelFunc) *steady {
	st := &steady{ctx: ctx, open: it.open, body: resp.Body, cancel: cancel, note: s.reopened(it)}
	switch resp.StatusCode {
	case http.StatusOK:
		if resp.ContentLength <= 0 {
			return nil
		}
		st.end, st.total = resp.ContentLength, resp.ContentLength
	case http.StatusPartialContent:
		var last int64
		if _, err := fmt.Sscanf(resp.Header.Get("Content-Range"), "bytes %d-%d/%d", &st.off, &last, &st.total); err != nil {
			return nil
		}
		st.end = last + 1
	default:
		return nil
	}
	return st
}

func (s *Server) reopened(it *item) func(int64) {
	return func(off int64) {
		if s.Log != nil {
			s.Log.Warn("音频　来源断了，已接着读", "音频", it.h.Label, "从字节", off)
		}
	}
}

// fromStart reports whether a request reads the stream from its first byte.
func fromStart(rng string) bool {
	return rng == "" || strings.HasPrefix(strings.ReplaceAll(rng, " ", ""), "bytes=0-")
}

func remoteIP(r *http.Request) string {
	host := r.RemoteAddr
	if i := strings.LastIndexByte(host, ':'); i > 0 {
		host = host[:i]
	}
	return strings.Trim(host, "[]")
}

// chime renders a soft two-note chime repeated over ~20 s: 16-bit mono PCM WAV, 22.05 kHz.
func chime() []byte {
	const rate, secs = 22050, 20
	n := rate * secs
	pcm := make([]int16, n)
	notes := []float64{659.25, 523.25} // E5, C5
	for start := 0; start < n; start += rate * 2 {
		for k, f := range notes {
			off := start + k*rate/2
			for i := 0; i < rate*3/2 && off+i < n; i++ {
				t := float64(i) / rate
				v := math.Sin(2*math.Pi*f*t) * math.Exp(-3*t) * 0.3
				s := float64(pcm[off+i]) + v*math.MaxInt16
				pcm[off+i] = int16(max(-math.MaxInt16, min(math.MaxInt16, s)))
			}
		}
	}
	var b bytes.Buffer
	le := binary.LittleEndian
	b.WriteString("RIFF")
	binary.Write(&b, le, uint32(36+n*2))
	b.WriteString("WAVEfmt ")
	binary.Write(&b, le, uint32(16))
	binary.Write(&b, le, uint16(1)) // PCM
	binary.Write(&b, le, uint16(1)) // mono
	binary.Write(&b, le, uint32(rate))
	binary.Write(&b, le, uint32(rate*2))
	binary.Write(&b, le, uint16(2))
	binary.Write(&b, le, uint16(16))
	b.WriteString("data")
	binary.Write(&b, le, uint32(n*2))
	binary.Write(&b, le, pcm)
	return b.Bytes()
}

// stereoChime 生成 12 秒 16-bit 双声道立体声测试 WAV（22.05 kHz）：
// 每轮 6 秒：0-2s 仅左声道（C5→E5→G5）、2-4s 仅右声道（D5→F#5→A5）、4-6s 左右合奏，重复两轮，方便辨听双边出声与声道分离。
func stereoChime() []byte {
	const rate, secs, channels = 22050, 12, 2
	frames := rate * secs
	pcm := make([]int16, frames*channels)
	addNote := func(frameStart int, freq float64, durFrames int, leftGain, rightGain float64) {
		for i := 0; i < durFrames && frameStart+i < frames; i++ {
			t := float64(i) / rate
			env := math.Min(1, t/0.015) * math.Exp(-3.2*t) * 0.34
			val := math.Sin(2*math.Pi*freq*t) * env * math.MaxInt16
			idx := (frameStart + i) * channels
			if leftGain > 0 {
				s := float64(pcm[idx]) + val*leftGain
				pcm[idx] = int16(max(-math.MaxInt16, min(math.MaxInt16, s)))
			}
			if rightGain > 0 {
				s := float64(pcm[idx+1]) + val*rightGain
				pcm[idx+1] = int16(max(-math.MaxInt16, min(math.MaxInt16, s)))
			}
		}
	}
	leftNotes := []float64{523.25, 659.25, 783.99}  // C5, E5, G5
	rightNotes := []float64{587.33, 739.99, 880.00} // D5, F#5, A5
	bothNotes := []float64{523.25, 659.25, 783.99}
	for cycle := 0; cycle < secs; cycle += 6 {
		base := cycle * rate
		// 0-2s：仅左声道
		for k, f := range leftNotes {
			addNote(base+k*rate/2, f, rate*3/4, 1, 0)
		}
		// 2-4s：仅右声道
		for k, f := range rightNotes {
			addNote(base+2*rate+k*rate/2, f, rate*3/4, 0, 1)
		}
		// 4-6s：左右双声道合奏
		for _, f := range bothNotes {
			addNote(base+4*rate, f, rate*3/2, 0.75, 0.75)
		}
	}
	dataBytes := uint32(len(pcm) * 2)
	var b bytes.Buffer
	le := binary.LittleEndian
	b.WriteString("RIFF")
	binary.Write(&b, le, uint32(36)+dataBytes)
	b.WriteString("WAVEfmt ")
	binary.Write(&b, le, uint32(16))
	binary.Write(&b, le, uint16(1))               // PCM
	binary.Write(&b, le, uint16(channels))        // stereo
	binary.Write(&b, le, uint32(rate))            // sample rate
	binary.Write(&b, le, uint32(rate*channels*2)) // byte rate
	binary.Write(&b, le, uint16(channels*2))      // block align
	binary.Write(&b, le, uint16(16))              // bits per sample
	b.WriteString("data")
	binary.Write(&b, le, dataBytes)
	binary.Write(&b, le, pcm)
	return b.Bytes()
}
