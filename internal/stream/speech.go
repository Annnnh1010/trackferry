package stream

import (
	"bytes"
	"encoding/binary"
	"io"
	"net/http"
	"time"
)

func (s *Server) serveSpeech(w http.ResponseWriter, r *http.Request, it *item) {
	h := it.h
	h.mu.Lock()
	if r.Method == http.MethodGet && it.data != nil && h.speechDelivered && fromStart(r.Header.Get("Range")) && time.Since(h.first.At) >= h.restartGap() {
		it.data = nil
		select {
		case <-h.restarted:
		default:
			close(h.restarted)
		}
	}
	original := *it
	h.mu.Unlock()

	if original.data != nil && r.Method == http.MethodGet {
		s.serve(w, r, &original)
		return
	}
	w.Header().Set("Content-Type", original.ctype)
	w.Header().Set("Cache-Control", "no-store")
	if original.data != nil {
		http.ServeContent(w, r, original.name, time.Time{}, bytes.NewReader(original.data))
		return
	}
	// Preserve the length and media type so a decoder with a cached Range offset never
	// receives a playback error when it follows the original URL after speech has ended.
	quiet := silentSpeech(original.ctype, original.speechSize)
	http.ServeContent(w, r, original.name, time.Time{}, io.NewSectionReader(quiet, 0, original.speechSize))
}

// silentAudio generates a valid audio response without keeping copies of the reply in memory.
type silentAudio struct {
	header []byte
	frame  []byte
	size   int64
}

// MPEG-2 Layer III, 24 kHz mono, 64 kbps. A zeroed side-information and main-data
// section encodes no spectral coefficients, so each frame independently decodes to silence.
var mp3Silence = [192]byte{0xff, 0xf3, 0x84, 0xc4}

func silentSpeech(mediaType string, size int64) silentAudio {
	if mediaType == "audio/mpeg" {
		return silentAudio{frame: mp3Silence[:], size: size}
	}
	const rate = 24000
	header := make([]byte, 44)
	copy(header, "RIFF")
	binary.LittleEndian.PutUint32(header[4:], uint32(max(0, size-8)))
	copy(header[8:], "WAVEfmt ")
	binary.LittleEndian.PutUint32(header[16:], 16)
	binary.LittleEndian.PutUint16(header[20:], 1)
	binary.LittleEndian.PutUint16(header[22:], 1)
	binary.LittleEndian.PutUint32(header[24:], rate)
	binary.LittleEndian.PutUint32(header[28:], rate*2)
	binary.LittleEndian.PutUint16(header[32:], 2)
	binary.LittleEndian.PutUint16(header[34:], 16)
	copy(header[36:], "data")
	binary.LittleEndian.PutUint32(header[40:], uint32(max(0, size-44)/2*2))
	return silentAudio{header: header, size: size}
}

func (s silentAudio) ReadAt(buf []byte, off int64) (int, error) {
	if off >= s.size {
		return 0, io.EOF
	}
	n := int(min(int64(len(buf)), s.size-off))
	out := buf[:n]
	clear(out)
	if off < int64(len(s.header)) {
		copy(out, s.header[off:])
	}
	if frame := s.frame; len(frame) > 0 {
		width := int64(len(frame))
		end := s.size / width * width
		for len(out) > 0 && off < end {
			k := copy(out, frame[off%width:])
			off += int64(k)
			out = out[k:]
		}
	}
	if n < len(buf) {
		return n, io.EOF
	}
	return n, nil
}
