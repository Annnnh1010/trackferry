package feiniu

import (
	"bufio"
	"context"
	"encoding/binary"
	"errors"
	"fmt"
	"io"
	"math"
	"net/http"
	"strconv"
	"strings"
	"time"
)

// 飞牛音乐 converts a song when asked (/track/transcode) and hands it out as HLS: a playlist of
// two-second fMP4 pieces whose samples are whole MP3 frames. Laid end to end, those frames are
// a plain MP3 file, which every speaker plays; the pieces themselves only a browser would.

// Timeouts of a conversion. Tests shorten them.
var (
	pieceWait = 20 * time.Second // one piece; 飞牛 answers in well under a second
	lastWait  = 8 * time.Second  // the last piece, which 飞牛 sometimes never makes
	beatEvery = 5 * time.Second
)

// Shortest is how much of the end a conversion may lack at most: the last piece, which 飞牛
// does not make for songs at 48 kHz. It is never more than one piece.
const shortest = 2100 * time.Millisecond

// MP3 has 飞牛 convert a song to MP3 at kbps and writes it to w as one file. rate is the
// song's sample rate. short is how much of the end is missing: 飞牛 never makes the last piece
// of a song at 48 kHz, so such songs end up to two seconds early.
func (m *Manager) MP3(ctx context.Context, guid string, kbps, rate int, w io.Writer) (short time.Duration, err error) {
	c, err := m.client()
	if err != nil {
		return 0, err
	}
	defer func() {
		// Only what says something about the link itself: a song that does not convert is not.
		if err == nil || errors.Is(err, ErrAuth) || errors.Is(err, ErrCert) || errors.Is(err, ErrGate) || errors.Is(err, ErrGateCode) {
			m.note(c, err)
		}
	}()
	var started struct {
		Status string `json:"status"`
		URL    string `json:"url"`
		Errno  string `json:"errno"`
		Errmsg string `json:"errmsg"`
	}
	body := map[string]any{"guid": guid, "output": map[string]any{"codec": "mp3", "bitrate": kbps, "channel": 2, "start": 0}}
	if err := c.call(ctx, http.MethodPost, "/track/transcode", nil, body, &started); err != nil {
		return 0, fmt.Errorf("飞牛没有开始转码：%w", err)
	}
	if started.Status != "success" {
		return 0, fmt.Errorf("飞牛没有开始转码：%s %s", started.Errno, started.Errmsg)
	}
	// 飞牛 keeps converting as long as it hears from us; quit frees it at once.
	done := make(chan struct{})
	defer func() {
		close(done)
		qctx, cancel := context.WithTimeout(context.WithoutCancel(ctx), 5*time.Second)
		defer cancel()
		c.call(qctx, http.MethodPost, "/track/transcode/quit", nil, map[string]string{"guid": guid}, nil)
	}()
	go func() {
		t := time.NewTicker(beatEvery)
		defer t.Stop()
		for {
			select {
			case <-done:
				return
			case <-t.C:
				// It says "not found" once the conversion is finished; that is fine.
				c.call(ctx, http.MethodPost, "/track/transcode/heartbeat", nil, map[string]any{"guid": guid, "timestamp": time.Now().UnixMilli()}, nil)
			}
		}
	}()
	dir, ok := strings.CutPrefix(started.URL, apiPath)
	if !ok || !strings.HasSuffix(dir, ".m3u8") {
		return 0, fmt.Errorf("飞牛给了看不懂的转码地址")
	}
	text, err := c.fetch(ctx, dir, pieceWait, 1<<20)
	if err != nil {
		return 0, fmt.Errorf("读不到转码清单：%w", err)
	}
	list, err := parseList(string(text))
	if err != nil {
		return 0, err
	}
	dir = dir[:strings.LastIndex(dir, "/")+1]
	got := frames{kbps: kbps}
	for i, p := range list {
		last := i == len(list)-1
		if last && rate == 48000 {
			// It never comes, however long one waits.
			return list[i].length, got.check(list[:i])
		}
		wait := pieceWait
		if last {
			wait = lastWait
		}
		b, err := c.fetch(ctx, dir+p.name, wait, 16<<20)
		if err != nil {
			if last && ctx.Err() == nil {
				return p.length, got.check(list[:i])
			}
			return 0, fmt.Errorf("转码第 %d 段读不到：%w", i+1, err)
		}
		audio, err := mdat(b)
		if err != nil {
			return 0, fmt.Errorf("转码第 %d 段：%w", i+1, err)
		}
		if err := got.add(audio); err != nil {
			return 0, fmt.Errorf("转码第 %d 段：%w", i+1, err)
		}
		if _, err := w.Write(audio); err != nil {
			return 0, err
		}
	}
	return 0, got.check(list)
}

// fetch reads a file of the conversion whole, within wait.
func (c *client) fetch(ctx context.Context, path string, wait time.Duration, limit int64) ([]byte, error) {
	ctx, cancel := context.WithTimeout(ctx, wait)
	defer cancel()
	resp, err := c.media(ctx, c.audio, path, nil, "")
	if err != nil {
		return nil, err
	}
	defer resp.Body.Close()
	b, err := io.ReadAll(io.LimitReader(resp.Body, limit+1))
	if err != nil {
		return nil, err
	}
	if int64(len(b)) > limit {
		return nil, errors.New("太大")
	}
	return b, nil
}

type piece struct {
	name   string
	length time.Duration
}

// parseList reads a finished HLS playlist: every piece and how long it lasts.
func parseList(text string) ([]piece, error) {
	sc := bufio.NewScanner(strings.NewReader(text))
	var out []piece
	var length time.Duration
	head, end := false, false
	for sc.Scan() {
		l := strings.TrimSpace(sc.Text())
		switch {
		case l == "#EXTM3U":
			head = true
		case l == "#EXT-X-ENDLIST":
			end = true
		case strings.HasPrefix(l, "#EXTINF:"):
			s, _, _ := strings.Cut(strings.TrimPrefix(l, "#EXTINF:"), ",")
			f, err := strconv.ParseFloat(s, 64)
			if err != nil || f <= 0 || f > 30 {
				return nil, fmt.Errorf("转码清单的时长看不懂：%q", l)
			}
			length = time.Duration(f * float64(time.Second))
		case l == "" || strings.HasPrefix(l, "#"):
		default:
			if length == 0 || strings.ContainsAny(l, "/?\\") || strings.Contains(l, "..") {
				return nil, fmt.Errorf("转码清单里有看不懂的一行：%q", l)
			}
			out = append(out, piece{l, length})
			length = 0
		}
	}
	if !head || !end || len(out) == 0 {
		return nil, errors.New("转码清单不完整")
	}
	return out, nil
}

// mdat is the media of an fMP4 piece.
func mdat(b []byte) ([]byte, error) {
	var out []byte
	for len(b) >= 8 {
		size, typ, hdr := uint64(binary.BigEndian.Uint32(b)), string(b[4:8]), uint64(8)
		switch size {
		case 0:
			size = uint64(len(b))
		case 1:
			if len(b) < 16 {
				return nil, errors.New("文件格式不对")
			}
			size, hdr = binary.BigEndian.Uint64(b[8:]), 16
		}
		if size < hdr || size > uint64(len(b)) {
			return nil, errors.New("文件格式不对")
		}
		if typ == "mdat" {
			out = append(out, b[hdr:size]...)
		}
		b = b[size:]
	}
	if len(b) != 0 || len(out) == 0 {
		return nil, errors.New("没有音频")
	}
	return out, nil
}

// frames checks MP3 frames as they come and adds up how long they play.
type frames struct {
	seconds float64
	rate    int
	n       int
	kbps    int // what every frame must be: what was asked for
}

var (
	kbps1 = [16]int{0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, -1}
	kbps2 = [16]int{0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160, -1}
)

// add takes audio that must be whole MP3 frames (MPEG layer III) at one sample rate.
func (f *frames) add(b []byte) error {
	for len(b) > 0 {
		if len(b) < 4 {
			return errors.New("MP3 帧不完整")
		}
		h := binary.BigEndian.Uint32(b)
		version, layer := (h>>19)&3, (h>>17)&3
		if h>>21 != 0x7ff || version == 1 || layer != 1 {
			return errors.New("不是 MP3")
		}
		ri, bi, pad := (h>>10)&3, (h>>12)&15, int((h>>9)&1)
		if ri == 3 {
			return errors.New("不是 MP3")
		}
		rate := [3]int{44100, 48000, 32000}[ri]
		kbps, samples, scale := kbps1[bi], 1152, 144
		if version != 3 { // MPEG-2 and 2.5
			rate, kbps, samples, scale = rate/2, kbps2[bi], 576, 72
			if version == 0 {
				rate /= 2
			}
		}
		if kbps <= 0 {
			return errors.New("MP3 码率看不懂")
		}
		if f.kbps != 0 && kbps != f.kbps {
			return fmt.Errorf("要的是 %dk，转出来是 %dk", f.kbps, kbps)
		}
		if f.rate != 0 && rate != f.rate {
			return errors.New("MP3 采样率中途变了")
		}
		size := scale*kbps*1000/rate + pad
		if size > len(b) {
			return errors.New("MP3 帧不完整")
		}
		f.rate, f.n = rate, f.n+1
		f.seconds += float64(samples) / float64(rate)
		b = b[size:]
	}
	return nil
}

// check compares what came with how long the playlist says those pieces are.
func (f *frames) check(list []piece) error {
	var want time.Duration
	for _, p := range list {
		want += p.length
	}
	got := time.Duration(f.seconds * float64(time.Second))
	if f.n == 0 || math.Abs((got-want).Seconds()) > 0.15 {
		return fmt.Errorf("转出来 %.2f 秒，应有 %.2f 秒", got.Seconds(), want.Seconds())
	}
	return nil
}
