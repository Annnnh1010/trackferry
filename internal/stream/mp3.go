package stream

import (
	"bytes"
	"context"
	"crypto/sha256"
	"encoding/hex"
	"errors"
	"fmt"
	"io"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"slices"
	"sort"
	"strings"
	"sync"
	"sync/atomic"
	"time"
)

// Lossless is whether a file of this extension is converted for speakers that ask for MP3.
// Not .m4a: it is AAC as often as ALAC, and AAC to MP3 only loses.
func Lossless(ext string) bool {
	switch strings.ToLower(ext) {
	case ".flac", ".wav", ".ape", ".aiff", ".aif", ".wv", ".dsf", ".dff":
		return true
	}
	return false
}

// Lossless reports whether the handle serves a lossless original.
func (h *Handle) Lossless() bool {
	it := h.it
	return it != nil && it.ctype != "audio/mpeg" && (strings.Contains(it.ctype, "flac") || strings.Contains(it.ctype, "wav") || Lossless(filepath.Ext(it.path)))
}

// ErrNotLossless means the song is played as it is: there is nothing to convert.
var ErrNotLossless = errors.New("not a lossless file")

// FindFFmpeg returns the ffmpeg to use: the configured one, else the one on PATH, else "".
func FindFFmpeg(configured string) string {
	if configured != "" {
		if p, err := exec.LookPath(configured); err == nil {
			return p
		}
		return ""
	}
	p, _ := exec.LookPath("ffmpeg")
	return p
}

// MP3 converts lossless songs to 320 kbps MP3 with ffmpeg, whole, and keeps the results in
// a directory of bounded size. A conversion that fails leaves nothing behind.
type MP3 struct {
	FFmpeg string        // path of the ffmpeg binary
	Dir    string        // where the copies go, unless moved by SetDir
	Cap    int64         // bytes the directory may hold when no Grew is set; the least recently used go first
	Grew   func()        // set: the shared limit of every cache holds the directory, not Cap
	Limit  time.Duration // longest a conversion may take

	mu      sync.Mutex
	moved   atomic.Pointer[string]
	running map[string]*conversion
	slot    chan struct{} // one ffmpeg at a time: a small NAS is not to be swamped
}

type conversion struct {
	done chan struct{}
	path string
	err  error
}

// NewMP3 prepares the converter; dir is created when needed.
func NewMP3(ffmpeg, dir string, capBytes int64) *MP3 {
	return &MP3{FFmpeg: ffmpeg, Dir: dir, Cap: capBytes, Limit: 3 * time.Minute, running: map[string]*conversion{}, slot: make(chan struct{}, 1)}
}

// Where is the folder the copies go to now.
func (m *MP3) Where() string {
	if d := m.moved.Load(); d != nil {
		return *d
	}
	return m.Dir
}

// SetDir moves where new copies go (#55): the data folder, or a disk mounted for the cache.
// The copies kept at the old place are removed, as nothing finds them any more; one being
// played still plays to its end.
func (m *MP3) SetDir(dir string) {
	old := m.Where()
	if dir == old {
		return
	}
	m.moved.Store(&dir)
	go func() {
		entries, _ := os.ReadDir(old)
		for _, e := range entries {
			if !e.IsDir() && (Converted(e.Name()) || strings.HasSuffix(e.Name(), ".part")) {
				os.Remove(filepath.Join(old, e.Name()))
			}
		}
	}()
}

// Cached returns the converted file of key when there is one.
func (m *MP3) Cached(key string) (string, bool) {
	p := m.pathOf(key)
	if fi, err := os.Stat(p); err == nil && fi.Size() > 0 {
		now := time.Now()
		os.Chtimes(p, now, now) // recently used: kept longest
		return p, true
	}
	return "", false
}

func (m *MP3) pathOf(key string) string {
	sum := sha256.Sum256([]byte(key))
	ext := ".mp3"
	if strings.HasSuffix(key, aacMark) {
		ext = ".m4a"
	}
	return filepath.Join(m.Where(), hex.EncodeToString(sum[:16])+ext)
}

// aacMark ends the key of a copy made as AAC (#55) rather than MP3: a browser may ask for it,
// as it sounds better than MP3 at the same rate. Speakers always get MP3.
const aacMark = "#aac"

// Converted is whether a file of the directory is a converted copy: MP3, or AAC in .m4a.
func Converted(name string) bool {
	return strings.HasSuffix(name, ".mp3") || strings.HasSuffix(name, ".m4a")
}

// variantAs is variant, as AAC when aac.
func variantAs(key string, kbps int, aac bool) string {
	if aac {
		return variant(key, kbps) + aacMark
	}
	return variant(key, kbps)
}

// ErrNoConverter means nothing here can convert the song: no ffmpeg, and no library server
// has it to convert. It is played as it is.
var ErrNoConverter = errors.New("没有能转这首歌的：没有 ffmpeg")

// Rates are the bit rates a song can be converted to. Speakers get the first; a browser on a
// slow connection may ask for less.
var Rates = []int{320, 192, 128}

// Rate reports whether kbps is one of Rates.
func Rate(kbps int) bool { return slices.Contains(Rates, kbps) }

// variant is the cache key of a song's copy at kbps; 320 keeps the key it always had.
func variant(key string, kbps int) string {
	if kbps == Rates[0] {
		return key
	}
	return fmt.Sprintf("%s@%dk", key, kbps)
}

// Convert returns the MP3 of key, converting it with ffmpeg first. in is a file path, or "-"
// with body carrying the source (it is closed). Callers asking for the same key share one
// conversion.
func (m *MP3) Convert(ctx context.Context, key, in string, body io.ReadCloser) (string, error) {
	return m.ConvertAt(ctx, key, in, body, Rates[0])
}

// ConvertAt is Convert at kbps, one of Rates; key names the copy at that rate.
func (m *MP3) ConvertAt(ctx context.Context, key, in string, body io.ReadCloser, kbps int) (string, error) {
	if m.FFmpeg == "" {
		if body != nil {
			body.Close()
		}
		return "", ErrNoConverter
	}
	return m.Make(ctx, key, func(ctx context.Context, tmp string) error {
		b := body
		if b != nil {
			defer b.Close()
		}
		return m.ffmpeg(ctx, in, cmdStdin(in, b), tmp, kbps, strings.HasSuffix(key, aacMark))
	}, func() {
		if body != nil {
			body.Close()
		}
	})
}

func cmdStdin(in string, body io.ReadCloser) io.Reader {
	if in == "-" && body != nil {
		return body
	}
	return nil
}

// Make returns the MP3 of key, made by fill first: fill writes the whole file to tmp within
// the time it is given. unused, when set, runs when fill will not: the file was there, or
// another caller is making it. Callers asking for the same key share one making.
func (m *MP3) Make(ctx context.Context, key string, fill func(ctx context.Context, tmp string) error, unused func()) (string, error) {
	if unused == nil {
		unused = func() {}
	}
	if p, ok := m.Cached(key); ok {
		unused()
		return p, nil
	}
	m.mu.Lock()
	c, ok := m.running[key]
	if !ok {
		c = &conversion{done: make(chan struct{})}
		m.running[key] = c
		go func() {
			c.path, c.err = m.make(key, fill)
			m.mu.Lock()
			delete(m.running, key)
			m.mu.Unlock()
			close(c.done)
		}()
	} else {
		unused()
	}
	m.mu.Unlock()
	select {
	case <-c.done:
		return c.path, c.err
	case <-ctx.Done():
		return "", ctx.Err() // the conversion goes on and is kept for the next time
	}
}

func (m *MP3) make(key string, fill func(ctx context.Context, tmp string) error) (string, error) {
	ctx, cancel := context.WithTimeout(context.Background(), m.Limit)
	defer cancel()
	if err := os.MkdirAll(m.Where(), 0o755); err != nil {
		return "", err
	}
	out := m.pathOf(key)
	tmp := out + ".part"
	os.Remove(tmp)
	if err := fill(ctx, tmp); err != nil {
		os.Remove(tmp)
		if ctx.Err() != nil {
			return "", fmt.Errorf("转码超过 %d 秒", int(m.Limit.Seconds()))
		}
		return "", err
	}
	if fi, err := os.Stat(tmp); err != nil || fi.Size() == 0 {
		os.Remove(tmp)
		return "", errors.New("转码没有输出")
	}
	if err := os.Rename(tmp, out); err != nil {
		os.Remove(tmp)
		return "", err
	}
	if m.Grew != nil {
		m.Grew()
	} else {
		m.trim(out)
	}
	return out, nil
}

// ffmpeg converts in (a path, or "-" for stdin) to tmp at kbps, as AAC when aac.
func (m *MP3) ffmpeg(ctx context.Context, in string, stdin io.Reader, tmp string, kbps int, aac bool) error {
	select {
	case m.slot <- struct{}{}:
		defer func() { <-m.slot }()
	case <-ctx.Done():
		return errors.New("转码排队超时")
	}
	// 44.1 kHz stereo at a constant rate: every speaker plays it and a start in the middle
	// is exact. No tags and no cover: some firmware chokes on a large ID3 block.
	out := []string{"-c:a", "libmp3lame", "-b:a", fmt.Sprintf("%dk", kbps), "-id3v2_version", "0", "-write_id3v1", "0", "-f", "mp3"}
	if aac { // ffmpeg's own encoder, in every build; the index first, so a browser seeks at once
		out = []string{"-c:a", "aac", "-b:a", fmt.Sprintf("%dk", kbps), "-movflags", "+faststart", "-f", "ipod"}
	}
	args := append([]string{"-nostdin", "-hide_banner", "-loglevel", "error", "-y",
		"-i", in, "-map", "0:a:0", "-vn", "-map_metadata", "-1", "-ac", "2", "-ar", "44100"}, out...)
	cmd := exec.CommandContext(ctx, m.FFmpeg, append(args, tmp)...)
	if stdin != nil {
		cmd.Stdin = stdin
	}
	var stderr bytes.Buffer
	cmd.Stderr = &stderr
	if err := cmd.Run(); err != nil {
		msg := strings.TrimSpace(stderr.String())
		if len(msg) > 200 {
			msg = msg[len(msg)-200:]
		}
		if ctx.Err() != nil {
			return ctx.Err()
		}
		return fmt.Errorf("ffmpeg 失败：%v %s", err, msg)
	}
	return nil
}

// trim deletes the least recently used files until the directory fits its cap, never keep.
func (m *MP3) trim(keep string) {
	dir := m.Where()
	entries, err := os.ReadDir(dir)
	if err != nil {
		return
	}
	type file struct {
		path string
		size int64
		at   time.Time
	}
	var files []file
	var total int64
	for _, e := range entries {
		if e.IsDir() || !Converted(e.Name()) {
			continue
		}
		fi, err := e.Info()
		if err != nil {
			continue
		}
		files = append(files, file{filepath.Join(dir, e.Name()), fi.Size(), fi.ModTime()})
		total += fi.Size()
	}
	sort.Slice(files, func(i, j int) bool { return files[i].at.Before(files[j].at) })
	for _, f := range files {
		if total <= m.Cap {
			break
		}
		if f.path == keep {
			continue
		}
		if os.Remove(f.path) == nil {
			total -= f.size
		}
	}
}

// SongMP3 registers a lossless library song as MP3, converting it first (or taking the
// converted file from before). ErrNotLossless: the song needs no converting.
func (s *Server) SongMP3(ctx context.Context, rel, label string, d time.Duration) (*Handle, error) {
	if err := s.Ready(); err != nil {
		return nil, err
	}
	out, err := s.mp3Of(ctx, rel)
	if err != nil {
		return nil, err
	}
	if label == "" {
		label = filepath.Base(rel)
	}
	return s.register(&item{h: &Handle{Label: label, Duration: d}, path: out, ctype: "audio/mpeg", name: strings.TrimSuffix(filepath.Base(rel), filepath.Ext(rel)) + ".mp3"}, ".mp3")
}

// WarmMP3 converts a song ahead of its turn, so that it starts at once; errors are dropped.
func (s *Server) WarmMP3(rel string) {
	if s.MP3 == nil {
		return
	}
	go func() {
		ctx, cancel := context.WithTimeout(context.Background(), s.MP3.Limit)
		defer cancel()
		if _, err := s.mp3Of(ctx, rel); err != nil && !errors.Is(err, ErrNotLossless) && !errors.Is(err, ErrNoConverter) && s.Log != nil {
			s.Log.Warn("转码　提前转下一首失败", "原因", err)
		}
	}()
}

func (s *Server) mp3Of(ctx context.Context, rel string) (string, error) {
	return s.mp3At(ctx, rel, Rates[0], false, false)
}

// AAC reports whether a copy for the browser can be made as AAC: only ffmpeg makes one, as
// the library servers hand back MP3. Without it the browser gets MP3.
func (s *Server) AAC() bool { return s.MP3 != nil && s.MP3.FFmpeg != "" }

// SongHereAt serves a library song to the browser as MP3 at kbps, one of Rates, or as AAC when
// aac and AAC() allows, converting it first (or taking the copy from before). Any song
// converts, not only lossless ones: the caller asks only when the original is larger. On an
// error nothing is written.
func (s *Server) SongHereAt(w http.ResponseWriter, r *http.Request, rel, label string, kbps int, aac bool) error {
	if !Rate(kbps) {
		return fmt.Errorf("码率只能是 %v", Rates)
	}
	aac = aac && s.AAC()
	out, err := s.mp3At(r.Context(), rel, kbps, true, aac)
	if err != nil {
		return err
	}
	if label == "" {
		label = filepath.Base(rel)
	}
	ctype, ext := "audio/mpeg", ".mp3"
	if aac {
		ctype, ext = "audio/mp4", ".m4a"
	}
	s.heard(w, r, &item{h: &Handle{Label: label}, path: out, ctype: ctype, name: strings.TrimSuffix(filepath.Base(rel), filepath.Ext(rel)) + ext})
	return nil
}

// HasAt reports whether a converted copy of a song at kbps (AAC when aac and AAC() allows) is
// kept: what a browser that asked for that rate is playing.
func (s *Server) HasAt(rel string, kbps int, aac bool) bool {
	if s.MP3 == nil || !Rate(kbps) {
		return false
	}
	aac = aac && s.AAC()
	if s.remote(rel) {
		_, ok := s.MP3.Cached(variantAs(rel, kbps, aac))
		return ok
	}
	key, err := s.localKey(rel)
	if err != nil {
		return false
	}
	_, ok := s.MP3.Cached(variantAs(key, kbps, aac))
	return ok
}

// localKey names a music folder file by its path, size and time, so an edited file converts anew.
func (s *Server) localKey(rel string) (string, error) {
	it, _, err := s.file(rel, "")
	if err != nil {
		return "", err
	}
	fi, err := os.Stat(it.path)
	if err != nil {
		return "", err
	}
	return fmt.Sprintf("%s|%d|%d", it.path, fi.Size(), fi.ModTime().UnixNano()), nil
}

// mp3At converts a song to MP3 at kbps, or to AAC when aac. any: whatever its format (a smaller
// copy for a slow connection); otherwise only lossless songs convert and the rest are
// ErrNotLossless.
func (s *Server) mp3At(ctx context.Context, rel string, kbps int, any, aac bool) (string, error) {
	if s.MP3 == nil {
		return "", errors.New("没有 ffmpeg")
	}
	if s.remote(rel) {
		open, ext := s.Remote(rel)
		if open == nil {
			return "", errors.New("song is no longer in the library")
		}
		if !any && !Lossless(ext) {
			return "", ErrNotLossless
		}
		key := variantAs(rel, kbps, aac)
		if p, ok := s.MP3.Cached(key); ok {
			return p, nil
		}
		if s.Transcode != nil && !aac {
			// The library server converts its own songs: no ffmpeg needed, and nothing to pull through here.
			p, err := s.MP3.Make(ctx, key, func(ctx context.Context, tmp string) error {
				f, err := os.Create(tmp)
				if err != nil {
					return err
				}
				err = s.Transcode(ctx, rel, kbps, f)
				if cerr := f.Close(); err == nil {
					err = cerr
				}
				if err == nil && !isMP3(tmp) {
					// A server that cannot convert may hand back the file as it is: that is not kept as MP3.
					err = errors.New("曲库服务器给回来的不是 MP3，它可能没装转码工具")
				}
				return err
			}, nil)
			if err == nil || ctx.Err() != nil || s.MP3.FFmpeg == "" {
				return p, err
			}
			if s.Log != nil {
				s.Log.Warn("转码　曲库服务器没转成，改用 ffmpeg", "原因", err)
			}
		}
		if s.MP3.FFmpeg == "" {
			return "", ErrNoConverter
		}
		// Opened apart from the caller: a conversion it gave up on still finishes and is kept.
		resp, err := open(context.WithoutCancel(ctx), "")
		if err != nil {
			return "", err
		}
		if resp.StatusCode/100 != 2 {
			resp.Body.Close()
			return "", fmt.Errorf("source answered %d", resp.StatusCode)
		}
		return s.MP3.ConvertAt(ctx, key, "-", resp.Body, kbps)
	}
	it, ext, err := s.file(rel, "")
	if err != nil {
		return "", err
	}
	if !any && !Lossless(ext) {
		return "", ErrNotLossless
	}
	key, err := s.localKey(rel)
	if err != nil {
		return "", err
	}
	return s.MP3.ConvertAt(ctx, variantAs(key, kbps, aac), it.path, nil, kbps)
}

// isMP3 is whether a file starts as an MP3 does: an ID3 tag or an MPEG audio frame.
func isMP3(path string) bool {
	f, err := os.Open(path)
	if err != nil {
		return false
	}
	defer f.Close()
	head := make([]byte, 3)
	if _, err := io.ReadFull(f, head); err != nil {
		return false
	}
	return string(head) == "ID3" || head[0] == 0xFF && head[1]&0xE0 == 0xE0
}
