// Package cache keeps the online songs that were played, so that asking for one again needs
// no platform. It has no limit of its own: the songs count toward the one every cache shares
// (package space), and go when that is reached and they were not heard for longest.
package cache

import (
	"bufio"
	"bytes"
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"net/http"
	"os"
	"path/filepath"
	"slices"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	mp3 "trackferry/internal/audio"
	"trackferry/internal/online"
	"trackferry/internal/space"
)

// Limits.
const (
	maxSong  = 200 << 20
	minSong  = 100 << 10
	keepFree = 1 << 30 // left on the disk for everything else
	maxAsked = 20
)

// Opener opens a song's audio at its platform.
type Opener = func(ctx context.Context, rng string) (*http.Response, error)

type entry struct {
	Song   online.Saved `json:"song"`
	Asked  []string     `json:"asked"` // requests this song answered
	File   string       `json:"file"`  // its name; before 1.2.1 it was the key
	Size   int64        `json:"size"`
	UsedMS int64        `json:"used_ms"`
	// Form is the file's format (flac, mp3…), Type what it is sent as. Empty before 1.17: MP3.
	Form string `json:"form,omitempty"`
	Type string `json:"type,omitempty"`
}

// form is the format of the file kept.
func (e *entry) form() string {
	if e.Form == "" {
		return "mp3"
	}
	return e.Form
}

// Status is what the settings page shows.
type Status struct {
	Mounted   bool     `json:"mounted"`            // on a disk of its own
	Fallback  string   `json:"fallback,omitempty"` // a disk was mounted but could not be used: why
	Folder    string   `json:"folder"`             // where the audio really is
	Index     string   `json:"index"`              // where the list of songs is
	On        bool     `json:"on"`
	Bytes     int64    `json:"bytes"`
	Songs     int      `json:"songs"`
	FreeBytes int64    `json:"free_bytes,omitempty"` // left on the folder's disk
	DiskBytes int64    `json:"disk_bytes,omitempty"` // the whole disk
	Last      *Outcome `json:"last,omitempty"`       // how the last song went, since the start
	// By is what is kept from each source (netease, subsonic-<id>…): a server's own row says it.
	By map[string]Tally `json:"by"`
}

// Tally is how many songs one source has kept, and their size.
type Tally struct {
	Songs int   `json:"songs"`
	Bytes int64 `json:"bytes"`
}

// Outcome is how keeping one song went.
type Outcome struct {
	AtMS   int64  `json:"at_ms"`
	OK     bool   `json:"ok"`
	Title  string `json:"title"`
	Reason string `json:"reason,omitempty"`
}

// Reason is err in words fit for a log or a page: only this package's own reasons are told,
// other errors may carry the platform's address.
func Reason(err error) string {
	for _, e := range []error{ErrFetch, ErrNotAudio, ErrNotMP3, ErrTooSmall, ErrTooBig, ErrShort, ErrDiskFull, ErrWrite} {
		if errors.Is(err, e) {
			return err.Error()
		}
	}
	return "原因不明"
}

// Cache is safe for concurrent use.
type Cache struct {
	dir   string // the index, kept apart from the audio: a sleeping disk must not slow a request
	audio string
	read  func(f pinned, rng string) (*http.Response, error)
	log   *slog.Logger
	free  func(dir string) (int64, error)

	one sync.Mutex // one download at a time

	// Grew, when set, hears that a song was kept: the shared limit may be passed.
	Grew func()

	mu       sync.Mutex
	on       bool
	songs    map[string]*entry
	gen      int // raised by Clear: what is being downloaded is no longer wanted
	fallback string
	last     *Outcome
	using    map[string]time.Time // files being played, when last read: a replaced one waits
}

// pinned is the file one play reads from start to end: a song kept again in another format
// meanwhile is another file, and a player half through the old one must not get its bytes.
type pinned struct{ path, ctype string }

// pin is the file key is in now. The caller holds the lock.
func (c *Cache) pin(key string) pinned {
	f := pinned{c.file(key), "audio/mpeg"}
	if e := c.songs[key]; e != nil && e.Type != "" {
		f.ctype = e.Type
	}
	return f
}

// inUse is how long after its last read a replaced file is kept for the play reading it.
const inUse = 15 * time.Minute

// retire removes a file that was replaced, once no play has read it for a while. The caller
// holds the lock.
func (c *Cache) retire(path string) {
	if at, ok := c.using[path]; ok && time.Since(at) < inUse {
		time.AfterFunc(inUse-time.Since(at)+time.Second, func() {
			c.mu.Lock()
			defer c.mu.Unlock()
			c.retire(path)
		})
		return
	}
	delete(c.using, path)
	for k := range c.songs {
		if c.file(k) == path { // taken again meanwhile
			return
		}
	}
	os.Remove(path)
}

// Open reads the cache in dir. The audio is in there too, or in mount if there is one; then
// what dir still holds from before is removed.
func Open(dir, mount string, on bool, log *slog.Logger) (*Cache, error) {
	c := &Cache{dir: dir, audio: dir, log: log, free: free, on: on, songs: map[string]*entry{}}
	c.read = c.serve
	if mount != "" {
		c.audio = mount
	}
	for _, d := range []string{dir, c.audio} {
		if err := os.MkdirAll(d, 0o700); err != nil {
			return nil, err
		}
	}
	if c.mounted() { // only then is the other place given up
		f, err := os.CreateTemp(c.audio, "*.part")
		if err != nil {
			return nil, err
		}
		f.Close()
		os.Remove(f.Name())
		c.leave(dir)
	}
	if raw, err := os.ReadFile(c.index()); err == nil {
		if json.Unmarshal(raw, &c.songs) != nil || c.songs == nil {
			c.songs = map[string]*entry{}
		}
	}
	for k, e := range c.songs {
		if e != nil && e.File != "" && !ownName(e.File) {
			delete(c.songs, k)
			continue
		}
		fi, err := os.Stat(c.file(k))
		if e == nil || len(k) != 64 || err != nil || fi.Size() != e.Size {
			delete(c.songs, k)
		}
	}
	c.sweep(c.audio) // what a crash left behind
	c.mu.Lock()
	defer c.mu.Unlock()
	c.rename()
	c.save()
	return c, nil
}

func (c *Cache) mounted() bool { return c.audio != c.dir }

// Unmounted records why a mounted disk is not used.
func (c *Cache) Unmounted(why string) {
	c.mu.Lock()
	c.fallback = why
	c.mu.Unlock()
}

// Skipped records a song that was heard but not kept, and why.
func (c *Cache) Skipped(title, why string) { c.note(title, false, why) }

func (c *Cache) note(title string, ok bool, why string) {
	c.mu.Lock()
	c.last = &Outcome{AtMS: time.Now().UnixMilli(), OK: ok, Title: title, Reason: why}
	c.mu.Unlock()
}

// file is where a song is. The caller holds the lock.
func (c *Cache) file(key string) string {
	name := key + ".mp3"
	if e := c.songs[key]; e != nil && e.File != "" {
		name = e.File
	}
	return filepath.Join(c.audio, name)
}

func (c *Cache) taken(name string) bool {
	for _, e := range c.songs {
		if strings.EqualFold(e.File, name) {
			return true
		}
	}
	return false
}

// rename gives songs kept before 1.2.1 their names. The index goes first: a file it does not
// name under its old key is swept, one it names wrongly is fetched again.
func (c *Cache) rename() {
	old := map[string]string{}
	for k, e := range c.songs {
		if e.File == "" {
			old[k] = c.file(k)
			e.File = freeName(c.audio, e.Song, e.Size, c.taken, ".mp3")
		}
	}
	if len(old) == 0 {
		return
	}
	c.save()
	for k, from := range old {
		if os.Rename(from, c.file(k)) != nil {
			os.Remove(from)
			delete(c.songs, k)
		}
	}
}

// leave removes what dir holds from before the mount.
func (c *Cache) leave(dir string) {
	index := filepath.Join(dir, "index.json")
	var songs map[string]*entry
	if raw, err := os.ReadFile(index); err == nil && json.Unmarshal(raw, &songs) == nil {
		for _, e := range songs {
			if e != nil && ownName(e.File) {
				os.Remove(filepath.Join(dir, e.File))
			}
		}
	}
	c.sweep(dir)
	os.Remove(index)
}

// index is another file for a mount, so that one start without it forgets nothing.
func (c *Cache) index() string {
	if c.mounted() {
		return filepath.Join(c.dir, "mounted.json")
	}
	return filepath.Join(c.dir, "index.json")
}

// sweep removes half downloads, and audio under a key that no song of ours is in. Anything else there stays.
func (c *Cache) sweep(dir string) {
	files, _ := os.ReadDir(dir)
	for _, f := range files {
		ext := filepath.Ext(f.Name())
		k, song := strings.TrimSuffix(f.Name(), ext), audioExt[ext]
		if song && len(k) == 64 && c.songs[k] == nil || strings.HasSuffix(f.Name(), ".part") {
			os.Remove(filepath.Join(dir, f.Name()))
		}
	}
}

func keyOf(s online.Saved) string {
	sum := sha256.Sum256([]byte(s.Source + "\x00" + s.ID + "\x00" + s.Ref))
	return hex.EncodeToString(sum[:])
}

// Find returns the song that answered this very request before, if it is still here.
func (c *Cache) Find(asked string) *online.Found {
	c.mu.Lock()
	defer c.mu.Unlock()
	if !c.on {
		return nil
	}
	var best *entry
	for _, e := range c.songs {
		if slices.Contains(e.Asked, asked) && (best == nil || e.UsedMS > best.UsedMS) {
			best = e
		}
	}
	if best == nil {
		return nil
	}
	return best.Song.Found()
}

// FindKey returns a retained copy of the precise platform result selected by a player.
func (c *Cache) FindKey(key string) *online.Found {
	c.mu.Lock()
	defer c.mu.Unlock()
	if !c.on {
		return nil
	}
	for _, e := range c.songs {
		if e.Song.Source+":"+e.Song.ID == key {
			return e.Song.Found()
		}
	}
	return nil
}

// Opener opens a song from the cache, or with remote when it is not there. A player that does
// not take the file kept (a lossless one, for a speaker that plays no lossless) has it from
// remote first, and from here only when remote fails.
func (c *Cache) Opener(f *online.Found, p online.Player, remote Opener) Opener {
	key := keyOf(online.Save(f))
	c.mu.Lock()
	e := c.songs[key]
	var pin pinned
	if e != nil && c.on {
		e.UsedMS = time.Now().UnixMilli()
		c.save()
		pin = c.pin(key)
	} else {
		e = nil
	}
	c.mu.Unlock()
	if e == nil {
		return remote
	}
	if p.Format != "" && e.form() != p.Format {
		// Another form was asked for (MP3 to save data): from remote. The file kept here only
		// when remote fails and the player itself takes it; a cast says its type beforehand.
		own := p
		own.Format, own.Original = "", false
		if own.Takes(e.form()) {
			return c.elsewhere(f, pin, remote)
		}
		return remote
	}
	if !p.Takes(e.form()) {
		return c.elsewhere(f, pin, remote)
	}
	// One play takes all its bytes from one place: the platform's may be another file.
	var local, away atomic.Bool
	return func(ctx context.Context, rng string) (*http.Response, error) {
		if away.Load() {
			return remote(ctx, rng)
		}
		wait := wakeLimit
		if local.Load() {
			wait = time.Minute
		}
		resp, err := c.awake(pin, rng, wait)
		if err == nil {
			local.Store(true)
			return resp, nil
		}
		if local.Load() && errors.Is(err, errAsleep) {
			return nil, err
		}
		away.Store(true)
		if errors.Is(err, errAsleep) {
			c.log.Info("缓存　硬盘还没转起来，这次从音源取", "音频", f.Candidate.Title)
		} else {
			c.log.Warn("缓存　文件读不出来，改从音源取", "音频", f.Candidate.Title)
			c.dropFile(key, pin.path)
		}
		return remote(ctx, rng)
	}
}

// PreferRemote uses the server first when a compatible local copy is only an MP3.
func (c *Cache) PreferRemote(f *online.Found, p online.Player, remote Opener) Opener {
	key := keyOf(online.Save(f))
	c.mu.Lock()
	e := c.songs[key]
	mp3 := c.on && e != nil && e.form() == "mp3"
	var pin pinned
	if mp3 {
		e.UsedMS = time.Now().UnixMilli()
		c.save()
		pin = c.pin(key)
	}
	c.mu.Unlock()
	if mp3 {
		return c.elsewhere(f, pin, remote)
	}
	return c.Opener(f, p, remote)
}

// elsewhere opens a song from remote, which converts it, and falls back on the file kept here.
func (c *Cache) elsewhere(f *online.Found, pin pinned, remote Opener) Opener {
	var mu sync.Mutex
	var selected Opener
	local := func(_ context.Context, rng string) (*http.Response, error) {
		return c.awake(pin, rng, time.Minute)
	}
	return func(ctx context.Context, rng string) (*http.Response, error) {
		mu.Lock()
		if selected != nil {
			open := selected
			mu.Unlock()
			return open(ctx, rng)
		}
		defer mu.Unlock()
		resp, err := remote(ctx, rng)
		if err == nil {
			if resp.StatusCode != http.StatusRequestedRangeNotSatisfiable {
				selected = remote
			}
			return resp, nil
		}
		if ctx.Err() != nil {
			return nil, err
		}
		c.log.Info("缓存　没从服务器取到规格，改放存下的文件", "音频", f.Candidate.Title)
		resp, err = local(ctx, rng)
		if err == nil {
			selected = local
		}
		return resp, err
	}
}

// wakeLimit is how long a disk that spun down may keep a song waiting.
const wakeLimit = 2500 * time.Millisecond

var errAsleep = errors.New("the disk does not answer")

// awake serves the file if the disk hands over its first bytes in time.
func (c *Cache) awake(pin pinned, rng string, wait time.Duration) (*http.Response, error) {
	type answer struct {
		resp *http.Response
		err  error
	}
	got := make(chan answer, 1)
	go func() {
		resp, err := c.read(pin, rng)
		if err == nil && resp.Body != http.NoBody {
			b := bufio.NewReaderSize(resp.Body, 64<<10)
			if _, err = b.Peek(1); err != nil {
				resp.Body.Close()
			} else {
				resp.Body = section{b, resp.Body}
			}
		}
		got <- answer{resp, err}
	}()
	t := time.NewTimer(wait)
	defer t.Stop()
	select {
	case a := <-got:
		return a.resp, a.err
	case <-t.C:
		go func() {
			if a := <-got; a.err == nil {
				a.resp.Body.Close()
			}
		}()
		return nil, errAsleep
	}
}

type section struct {
	io.Reader
	io.Closer
}

func (c *Cache) serve(pin pinned, rng string) (*http.Response, error) {
	path, ctype := pin.path, pin.ctype
	c.mu.Lock()
	if c.using == nil {
		c.using = map[string]time.Time{}
	}
	c.using[path] = time.Now()
	c.mu.Unlock()
	f, err := os.Open(path)
	if err != nil {
		return nil, err
	}
	fi, err := f.Stat()
	if err != nil {
		f.Close()
		return nil, err
	}
	size := fi.Size()
	h := http.Header{"Content-Type": {ctype}, "Accept-Ranges": {"bytes"}}
	from, to, ok := span(rng, size)
	if !ok {
		f.Close()
		h.Set("Content-Range", fmt.Sprintf("bytes */%d", size))
		return &http.Response{StatusCode: http.StatusRequestedRangeNotSatisfiable, Header: h, Body: http.NoBody}, nil
	}
	code := http.StatusOK
	if rng != "" {
		code = http.StatusPartialContent
		h.Set("Content-Range", fmt.Sprintf("bytes %d-%d/%d", from, to, size))
	}
	n := to - from + 1
	h.Set("Content-Length", strconv.FormatInt(n, 10))
	return &http.Response{StatusCode: code, Header: h, ContentLength: n, Body: section{io.NewSectionReader(f, from, n), f}}, nil
}

// span reads a single byte range.
func span(rng string, size int64) (from, to int64, ok bool) {
	if rng == "" {
		return 0, size - 1, size > 0
	}
	spec, found := strings.CutPrefix(strings.ReplaceAll(rng, " ", ""), "bytes=")
	a, b, dash := strings.Cut(spec, "-")
	if !found || !dash {
		return 0, 0, false
	}
	if a == "" {
		n, err := strconv.ParseInt(b, 10, 64)
		return max(0, size-n), size - 1, err == nil && n > 0 && size > 0
	}
	from, err := strconv.ParseInt(a, 10, 64)
	if err != nil || from < 0 || from >= size {
		return 0, 0, false
	}
	to = size - 1
	if b != "" {
		n, err := strconv.ParseInt(b, 10, 64)
		if err != nil || n < from {
			return 0, 0, false
		}
		to = min(to, n)
	}
	return from, to, true
}

// Keep stores a song that was played, and that it answered asked. form is the format remote
// gives (flac, mp3…): a song kept in another form is kept again in this one. Empty: MP3, and
// whatever is kept already stays.
func (c *Cache) Keep(ctx context.Context, f *online.Found, asked string, remote Opener, form string) error {
	s := online.Save(f)
	if s.ID == "" {
		return nil
	}
	key := keyOf(s)
	c.one.Lock()
	defer c.one.Unlock()
	c.mu.Lock()
	on, gen, e := c.on, c.gen, c.songs[key]
	if e != nil {
		c.answer(e, asked)
		c.save()
	}
	c.mu.Unlock()
	if !on || e != nil && (form == "" || e.form() == form) {
		return nil
	}
	if form == "" {
		form = "mp3"
	}
	tmp := filepath.Join(c.audio, key+".part")
	defer os.Remove(tmp)
	n, ctype, err := c.download(ctx, tmp, maxSong, remote, form)
	if err != nil {
		if ctx.Err() == nil && e == nil {
			c.note(s.Title, false, Reason(err))
		}
		return err
	}
	c.mu.Lock()
	defer c.mu.Unlock()
	if c.gen != gen || !c.on { // cleared or switched off meanwhile
		return nil
	}
	was := c.songs[key]
	old := ""
	if was != nil {
		old = c.file(key)
		delete(c.songs, key) // its name is free for the new file
	}
	ne := &entry{Song: s, File: freeName(c.audio, s, n, c.taken, extOf(form)), Size: n, UsedMS: time.Now().UnixMilli(), Type: ctype}
	if form != "mp3" {
		ne.Form = form
	}
	if e != nil {
		ne.Asked = e.Asked
	}
	c.answer(ne, asked)
	c.songs[key] = ne
	c.save() // first, so that no crash leaves a file nobody knows
	if err := os.Rename(tmp, c.file(key)); err != nil {
		if was != nil {
			c.songs[key] = was
		} else {
			delete(c.songs, key)
		}
		c.save()
		c.last = &Outcome{AtMS: time.Now().UnixMilli(), Title: s.Title, Reason: ErrWrite.Error()}
		return fmt.Errorf("%w：%v", ErrWrite, err)
	}
	if old != "" && old != c.file(key) {
		c.retire(old) // a play half through it keeps reading it
	}
	c.last = &Outcome{AtMS: time.Now().UnixMilli(), OK: true, Title: s.Title}
	if c.Grew != nil {
		c.Grew()
	}
	return nil
}

// Why a song was not kept. None carries the platform's address, so they can be logged.
var (
	ErrFetch    = errors.New("从平台取音频失败")
	ErrNotAudio = errors.New("平台没有给出音频")
	ErrNotMP3   = errors.New("平台给的不是 MP3")
	ErrNotForm  = errors.New("服务器给的文件和它说的格式对不上")
	ErrTooSmall = errors.New("不到 100 KB，不像整首歌")
	ErrTooBig   = errors.New("超过单首能存的大小")
	ErrShort    = errors.New("没有取完整，连接中途断了")
	ErrDiskFull = errors.New("磁盘剩余不到 1 GB")
	ErrWrite    = errors.New("写不进缓存目录")
)

func (c *Cache) download(ctx context.Context, to string, most int64, remote Opener, form string) (int64, string, error) {
	n, ctype, err := c.fetch(ctx, to, most, remote, form)
	if err == nil && !strings.HasPrefix(ctype, "audio/") {
		ctype = typeOf(form)
	}
	return n, ctype, err
}

func (c *Cache) fetch(ctx context.Context, to string, most int64, remote Opener, form string) (int64, string, error) {
	resp, err := remote(ctx, "")
	if err != nil {
		return 0, "", ErrFetch
	}
	defer resp.Body.Close()
	ctype := strings.ToLower(resp.Header.Get("Content-Type"))
	size := resp.ContentLength // -1: not said (chunked); then a clean end is what counts
	switch {
	case resp.StatusCode != http.StatusOK || strings.HasPrefix(ctype, "text/") || strings.Contains(ctype, "json"):
		return 0, "", ErrNotAudio
	case size > most:
		return 0, "", ErrTooBig
	case size >= 0 && size < minSong:
		return 0, "", ErrTooSmall
	}
	need := size
	if need < 0 {
		need = 20 << 20
	}
	if left, err := c.free(c.audio); err == nil && left < need+keepFree {
		return 0, "", ErrDiskFull
	}
	var head [12]byte
	if _, err := io.ReadFull(resp.Body, head[:]); err != nil {
		return 0, "", ErrShort
	}
	if !looksLike(head[:], form) {
		if form != "mp3" {
			return 0, "", ErrNotForm
		}
		return 0, "", ErrNotMP3
	}
	f, err := os.OpenFile(to, os.O_CREATE|os.O_TRUNC|os.O_WRONLY, 0o600)
	if err != nil {
		return 0, "", fmt.Errorf("%w：%v", ErrWrite, err)
	}
	rest := io.LimitReader(resp.Body, most) // one byte past most: too big
	if size >= 0 {
		rest = io.LimitReader(resp.Body, size-int64(len(head)))
	}
	w := &writeErr{w: f}
	n, err := io.Copy(w, io.MultiReader(bytes.NewReader(head[:]), rest))
	if e := f.Close(); err == nil && e != nil {
		w.err, err = e, e
	}
	switch {
	case w.err != nil:
		return n, "", fmt.Errorf("%w：%v", ErrWrite, w.err)
	case err != nil || size >= 0 && n != size:
		return n, "", ErrShort
	case n > most:
		return n, "", ErrTooBig
	case n < minSong:
		return n, "", ErrTooSmall
	}
	if t, _, _ := strings.Cut(ctype, ";"); strings.HasPrefix(t, "audio/") && form != "mp3" {
		return n, strings.TrimSpace(t), nil
	}
	return n, "", nil
}

// writeErr tells a full disk from a broken connection.
type writeErr struct {
	w   io.Writer
	err error
}

func (w *writeErr) Write(p []byte) (int, error) {
	n, err := w.w.Write(p)
	if err != nil {
		w.err = err
	}
	return n, err
}

func (c *Cache) answer(e *entry, asked string) {
	for k, o := range c.songs { // the newest answer to a request is the one that counts
		if o != e {
			c.songs[k].Asked = slices.DeleteFunc(o.Asked, func(a string) bool { return a == asked })
		}
	}
	if asked != "" && !slices.Contains(e.Asked, asked) {
		e.Asked = append(e.Asked, asked)
		e.Asked = e.Asked[max(0, len(e.Asked)-maxAsked):]
	}
}

// dropFile drops key when path is still its file: one replaced meanwhile is a newer one.
func (c *Cache) dropFile(key, path string) {
	c.mu.Lock()
	now := c.file(key)
	c.mu.Unlock()
	if now == path {
		c.drop(key)
	}
}

func (c *Cache) drop(key string) {
	c.mu.Lock()
	defer c.mu.Unlock()
	os.Remove(c.file(key))
	delete(c.songs, key)
	c.save()
}

func (c *Cache) save() {
	raw, err := json.Marshal(c.songs)
	if err == nil {
		tmp := c.index() + ".tmp"
		if err = os.WriteFile(tmp, raw, 0o600); err == nil {
			err = os.Rename(tmp, c.index())
		}
	}
	if err != nil {
		c.log.Warn("缓存　目录没有存上", "原因", err)
	}
}

// SetOn switches keeping songs on or off; off drops what was kept.
func (c *Cache) SetOn(on bool) {
	c.mu.Lock()
	c.on = on
	c.mu.Unlock()
	if !on {
		c.Clear()
	}
}

// Items are the songs kept, for the shared limit.
func (c *Cache) Items() []space.Item {
	c.mu.Lock()
	defer c.mu.Unlock()
	out := make([]space.Item, 0, len(c.songs))
	for k, e := range c.songs {
		out = append(out, space.Item{Size: e.Size, Used: time.UnixMilli(e.UsedMS), Drop: func() bool { c.drop(k); return true }})
	}
	return out
}

// Move puts the audio in another folder: mount, or the data folder when mount is "". What was
// kept is dropped, as a song kept again is fetched once more; the songs are kept anew as they
// are heard.
func (c *Cache) Move(mount string) error {
	to := c.dir
	if mount != "" {
		to = mount
	}
	if err := os.MkdirAll(to, 0o700); err != nil {
		return fmt.Errorf("%w：%v", ErrWrite, err)
	}
	f, err := os.CreateTemp(to, "*.part")
	if err != nil {
		return fmt.Errorf("%w：%v", ErrWrite, err)
	}
	f.Close()
	os.Remove(f.Name())
	c.Clear()
	c.mu.Lock()
	defer c.mu.Unlock()
	os.Remove(c.index())
	c.audio, c.fallback = to, ""
	c.save()
	return nil
}

// Clear drops every song.
func (c *Cache) Clear() {
	c.mu.Lock()
	defer c.mu.Unlock()
	c.gen++
	for k := range c.songs {
		os.Remove(c.file(k))
	}
	c.songs = map[string]*entry{}
	c.save()
}

// Status reports how full the cache is.
func (c *Cache) Status() Status {
	c.mu.Lock()
	defer c.mu.Unlock()
	s := Status{Mounted: c.mounted(), Fallback: c.fallback, Folder: real(c.audio), Index: c.index(), On: c.on, Songs: len(c.songs), Last: c.last, By: map[string]Tally{}}
	for _, e := range c.songs {
		s.Bytes += e.Size
		t := s.By[e.Song.Source]
		t.Songs++
		t.Bytes += e.Size
		s.By[e.Song.Source] = t
	}
	s.FreeBytes, s.DiskBytes, _ = Space(c.audio)
	return s
}

// Tech is what a kept song really is, read from its file: an old entry does not record it.
func (c *Cache) Tech(source, id string) (online.Tech, bool) {
	c.mu.Lock()
	var key, form string
	var song online.Saved
	for k, e := range c.songs {
		if e.Song.Source == source && e.Song.ID == id {
			key, song, form = k, e.Song, e.form()
			break
		}
	}
	p := ""
	if key != "" {
		p = c.file(key)
	}
	c.mu.Unlock()
	if key == "" {
		return online.Tech{}, false
	}
	if form != "mp3" { // the file the server has, as it said when found
		t := online.Tech{Format: form}
		if song.File != nil {
			t = *song.File
			t.Format = form
		}
		return t, true
	}
	if song.Kbps > 0 {
		return online.Tech{Format: "mp3", Kbps: song.Kbps, SampleRate: song.SampleRate, Bits: 16}, true
	}
	f, err := os.Open(p)
	if err != nil {
		return online.Tech{}, false
	}
	defer f.Close()
	fi, err := f.Stat()
	if err != nil {
		return online.Tech{}, false
	}
	head := make([]byte, 256<<10)
	n, _ := io.ReadFull(f, head)
	head = head[:n]
	off := mp3.ID3Size(head)
	if off >= int64(n) {
		return online.Tech{}, false
	}
	m := mp3.MP3Info(head[off:], fi.Size()-off)
	if m.Kbps == 0 {
		return online.Tech{}, false
	}
	return online.Tech{Format: "mp3", Kbps: m.Kbps, SampleRate: m.SampleRate, Bits: 16}, true
}

// real is where a folder really is: the 飞牛 app links it to a cache folder of the user's.
func real(dir string) string {
	if r, err := filepath.EvalSymlinks(dir); err == nil {
		return r
	}
	return dir
}
