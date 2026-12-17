package feiniu

import (
	"bytes"
	"context"
	"encoding/binary"
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync"
	"testing"
	"time"
)

// frame is one MPEG-1 layer III frame of silence-ish bytes at rate and kbps.
func frame(rate, kbps int) []byte {
	h := []byte{0xff, 0xfb, byte(map[int]int{128: 9, 192: 11, 320: 14}[kbps] << 4), 0x64}
	if rate == 48000 {
		h[2] |= 0x04
	}
	b := make([]byte, 144*kbps*1000/rate)
	copy(b, h)
	return b
}

func box(typ string, body []byte) []byte {
	b := binary.BigEndian.AppendUint32(nil, uint32(8+len(body)))
	return append(append(b, typ...), body...)
}

// converter is a fake 飞牛 conversion of pieces of n frames each.
type converter struct {
	rate   int
	pieces []int
	hang   map[int]bool // pieces it never answers
	lost   map[int]bool // pieces it does not have
	lie    float64      // added to every piece's stated length
	junk   bool
	kbps   int // the rate it converts to; 0: the one asked for

	mu      sync.Mutex
	asked   []string
	quit    bool
	started map[string]any
	audio   bytes.Buffer
}

func (f *converter) serve(t *testing.T) *Manager {
	reply := func(w http.ResponseWriter, data any) {
		w.Header().Set("Content-Type", "application/json")
		json.NewEncoder(w).Encode(map[string]any{"code": 0, "msg": "", "data": data})
	}
	sec := 1152 / float64(f.rate)
	mux := http.NewServeMux()
	mux.HandleFunc("POST /music/api/v1/track/transcode", func(w http.ResponseWriter, r *http.Request) {
		f.mu.Lock()
		json.NewDecoder(r.Body).Decode(&f.started)
		f.mu.Unlock()
		reply(w, map[string]any{"status": "success", "url": "/music/api/v1/track/hls/g1/preset.m3u8", "hlsTime": 2})
	})
	mux.HandleFunc("POST /music/api/v1/track/transcode/quit", func(w http.ResponseWriter, r *http.Request) {
		f.mu.Lock()
		f.quit = true
		f.mu.Unlock()
		reply(w, nil)
	})
	mux.HandleFunc("POST /music/api/v1/track/transcode/heartbeat", func(w http.ResponseWriter, r *http.Request) { reply(w, nil) })
	mux.HandleFunc("GET /music/api/v1/track/hls/g1/{name}", func(w http.ResponseWriter, r *http.Request) {
		name := r.PathValue("name")
		f.mu.Lock()
		f.asked = append(f.asked, name)
		f.mu.Unlock()
		if name == "preset.m3u8" {
			var b strings.Builder
			b.WriteString("#EXTM3U\n#EXT-X-VERSION:7\n#EXT-X-PLAYLIST-TYPE:VOD\n#EXT-X-MAP:URI=\"init.mp4\"\n")
			for i, n := range f.pieces {
				fmt.Fprintf(&b, "#EXTINF:%f,\n%05d.m4s\n", float64(n)*sec+f.lie, i)
			}
			b.WriteString("#EXT-X-ENDLIST\n")
			w.Header().Set("Content-Type", "application/vnd.apple.mpegurl")
			w.Write([]byte(b.String()))
			return
		}
		var i int
		fmt.Sscanf(name, "%05d.m4s", &i)
		if f.hang[i] {
			<-r.Context().Done()
			return
		}
		if f.lost[i] || i >= len(f.pieces) {
			http.Error(w, "gone", http.StatusGatewayTimeout)
			return
		}
		f.mu.Lock()
		kbps := f.kbps
		if kbps == 0 {
			out, _ := f.started["output"].(map[string]any)
			b, _ := out["bitrate"].(float64)
			kbps = int(b)
		}
		f.mu.Unlock()
		var audio []byte
		for range f.pieces[i] {
			audio = append(audio, frame(f.rate, kbps)...)
		}
		if f.junk && i == 1 {
			audio = append(audio, 1, 2, 3)
		}
		f.mu.Lock()
		f.audio.Write(audio)
		f.mu.Unlock()
		w.Header().Set("Content-Type", "video/iso.segment")
		w.Write(append(append(box("styp", []byte("msdh")), box("moof", make([]byte, 16))...), box("mdat", audio)...))
	})
	s := httptest.NewTLSServer(mux)
	t.Cleanup(s.Close)
	return &Manager{cl: newClient(s.URL, "tok", "")}
}

func TestTranscodedPiecesBecomeOneMP3(t *testing.T) {
	f := &converter{rate: 44100, pieces: []int{77, 76, 20}}
	m := f.serve(t)
	var out bytes.Buffer
	short, err := m.MP3(context.Background(), "g1", 320, 44100, &out)
	if err != nil || short != 0 {
		t.Fatalf("short %v err %v", short, err)
	}
	if !bytes.Equal(out.Bytes(), f.audio.Bytes()) || out.Len() != 173*len(frame(44100, 320)) {
		t.Errorf("got %d bytes", out.Len())
	}
	output, _ := f.started["output"].(map[string]any)
	if !f.quit || output["codec"] != "mp3" || output["bitrate"] != float64(320) {
		t.Errorf("quit %v, asked for %v", f.quit, f.started)
	}
}

// 飞牛 never makes the last piece of a song at 48 kHz: it is not waited for.
func TestNoWaitForTheLastPieceAt48k(t *testing.T) {
	f := &converter{rate: 48000, pieces: []int{84, 84, 30}, hang: map[int]bool{2: true}}
	m := f.serve(t)
	var out bytes.Buffer
	start := time.Now()
	short, err := m.MP3(context.Background(), "g1", 320, 48000, &out)
	if err != nil || time.Since(start) > 2*time.Second {
		t.Fatalf("err %v after %v", err, time.Since(start))
	}
	if want := time.Duration(30 * 0.024 * float64(time.Second)); short < want-time.Millisecond || short > want+time.Millisecond {
		t.Errorf("short %v", short)
	}
	for _, a := range f.asked {
		if a == "00002.m4s" {
			t.Error("asked for the last piece")
		}
	}
	if out.Len() != 168*len(frame(48000, 320)) {
		t.Errorf("got %d bytes", out.Len())
	}
}

// Some other song whose last piece does not come: the rest is kept, a little short.
// A smaller copy, for a slow connection: asked for at its rate, and that rate checked.
func TestTranscodedAtALowerRate(t *testing.T) {
	f := &converter{rate: 44100, pieces: []int{77, 20}}
	var out bytes.Buffer
	if _, err := f.serve(t).MP3(context.Background(), "g1", 128, 44100, &out); err != nil {
		t.Fatal(err)
	}
	output, _ := f.started["output"].(map[string]any)
	if output["bitrate"] != float64(128) || out.Len() != 97*len(frame(44100, 128)) {
		t.Errorf("asked %v, got %d bytes", f.started, out.Len())
	}
}

func TestLastPieceThatDoesNotCome(t *testing.T) {
	old := lastWait
	lastWait = 200 * time.Millisecond
	t.Cleanup(func() { lastWait = old })
	f := &converter{rate: 44100, pieces: []int{77, 40}, hang: map[int]bool{1: true}}
	short, err := f.serve(t).MP3(context.Background(), "g1", 320, 44100, &bytes.Buffer{})
	if err != nil || short < time.Second || short > 1100*time.Millisecond {
		t.Fatalf("short %v err %v", short, err)
	}
}

func TestBrokenConversionsAreRefused(t *testing.T) {
	for name, f := range map[string]*converter{
		"a piece in the middle is missing": {rate: 44100, pieces: []int{77, 77, 20}, lost: map[int]bool{1: true}},
		"shorter than the list says":       {rate: 44100, pieces: []int{77, 77, 20}, lie: 0.2},
		"not only MP3 frames":              {rate: 44100, pieces: []int{77, 77, 20}, junk: true},
		"another bit rate than asked":      {rate: 44100, pieces: []int{77, 77, 20}, kbps: 320},
	} {
		if _, err := f.serve(t).MP3(context.Background(), "g1", 128, 44100, &bytes.Buffer{}); err == nil {
			t.Errorf("%s: accepted", name)
		} else if !f.quit {
			t.Errorf("%s: not quit", name)
		}
	}
}
