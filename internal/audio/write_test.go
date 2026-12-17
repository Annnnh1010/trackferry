package audio

import (
	"bytes"
	"encoding/binary"
	"os"
	"path/filepath"
	"testing"
)

// minimalJPEG 构造一段可通过 http.DetectContentType 识别为 image/jpeg 的最小合法图像头。
func minimalJPEG() []byte {
	return []byte{0xff, 0xd8, 0xff, 0xe0, 0x00, 0x10, 'J', 'F', 'I', 'F', 0x00, 0x01, 0x01, 0x00, 0x00, 0x01, 0x00, 0x01, 0x00, 0x00, 0xff, 0xd9}
}

// minimalFLAC 构造带 44.1kHz/16bit STREAMINFO（总采样数 441000 = 10s）和假音频帧的最小 FLAC 文件。
func minimalFLAC(withPrependedID3 bool) []byte {
	var buf bytes.Buffer
	if withPrependedID3 {
		hdr := [10]byte{'I', 'D', '3', 3, 0, 0, 0, 0, 0, 4}
		buf.Write(hdr[:])
		buf.Write([]byte{0, 0, 0, 0})
	}
	buf.WriteString("fLaC")
	// STREAMINFO: 34 字节，最后一块标志置位
	si := make([]byte, 34)
	// sampleRate = 44100 (20 bits), channels-1 = 1 (3 bits), bits-1 = 15 (5 bits), samples = 441000 (36 bits)
	v := uint64(44100)<<44 | uint64(1)<<41 | uint64(15)<<36 | uint64(441000)
	binary.BigEndian.PutUint64(si[10:18], v)
	buf.Write([]byte{0x80 | 0, 0, 0, 34})
	buf.Write(si)
	buf.Write([]byte{0xff, 0xf8, 0x69, 0x18, 0x00, 0x01, 0x02, 0x03})
	return buf.Bytes()
}

// minimalMP3 构造带两帧 128kbps 44.1kHz MPEG1 Layer3 音频数据的测试文件。
func minimalMP3() []byte {
	frame := make([]byte, 417)
	copy(frame, []byte{0xff, 0xfb, 0x90, 0x00})
	out := make([]byte, 0, len(frame)*4)
	for range 4 {
		out = append(out, frame...)
	}
	return out
}

func TestWriteTagsFLACRoundTrip(t *testing.T) {
	dir := t.TempDir()
	p := filepath.Join(dir, "test.flac")
	if err := os.WriteFile(p, minimalFLAC(true), 0o644); err != nil {
		t.Fatal(err)
	}

	cover := minimalJPEG()
	lyrics := "[00:01.00]第一句原文\n[00:01.00]第一句中文翻译\n[00:05.50]第二句"
	err := WriteTags(p, ".flac", TagData{
		Title:       "晴天",
		Artist:      "周杰伦/费玉清",
		Album:       "叶惠美",
		AlbumArtist: "周杰伦",
		TrackNo:     3,
		DiscNo:      1,
		Year:        2003,
		Lyrics:      lyrics,
		Cover:       cover,
	})
	if err != nil {
		t.Fatalf("WriteTags FLAC failed: %v", err)
	}

	meta, err := ReadFile(p, ".flac")
	if err != nil {
		t.Fatalf("ReadFile FLAC failed: %v", err)
	}
	if meta.Title != "晴天" || meta.Artist != "周杰伦/费玉清" || meta.Album != "叶惠美" || meta.AlbumArtist != "周杰伦" {
		t.Fatalf("unexpected meta: %+v", meta)
	}
	if meta.SampleRate != 44100 || meta.Bits != 16 || meta.Duration.Seconds() != 10 || !meta.Picture {
		t.Fatalf("unexpected audio props: %+v", meta)
	}

	mime, gotCover, err := Picture(p, ".flac")
	if err != nil || mime != "image/jpeg" || !bytes.Equal(gotCover, cover) {
		t.Fatalf("Picture mismatch: mime=%q err=%v", mime, err)
	}

	gotLyrics, err := Lyrics(p, ".flac")
	if err != nil || gotLyrics != lyrics {
		t.Fatalf("Lyrics mismatch: got=%q want=%q err=%v", gotLyrics, lyrics, err)
	}

	// 二次更新单个字段时应保留已有封面与歌词
	if err := WriteTags(p, ".flac", TagData{Title: "晴天 (重制版)"}); err != nil {
		t.Fatalf("second WriteTags FLAC failed: %v", err)
	}
	meta2, err := ReadFile(p, ".flac")
	if err != nil || meta2.Title != "晴天 (重制版)" || meta2.Artist != "周杰伦/费玉清" || !meta2.Picture {
		t.Fatalf("second ReadFile mismatch: %+v err=%v", meta2, err)
	}
	if gotLyrics2, _ := Lyrics(p, ".flac"); gotLyrics2 != lyrics {
		t.Fatalf("expected lyrics preserved, got %q", gotLyrics2)
	}
}

func TestWriteTagsMP3RoundTrip(t *testing.T) {
	dir := t.TempDir()
	p := filepath.Join(dir, "test.mp3")
	if err := os.WriteFile(p, minimalMP3(), 0o644); err != nil {
		t.Fatal(err)
	}

	cover := minimalJPEG()
	lyrics := "[00:00.00]Stay with me\n[00:00.00]请留在我身边"
	err := WriteTags(p, ".mp3", TagData{
		Title:       "真夜中のドア",
		Artist:      "松原みき",
		Album:       "POCKET PARK",
		AlbumArtist: "松原みき",
		TrackNo:     1,
		Year:        1980,
		Lyrics:      lyrics,
		Cover:       cover,
	})
	if err != nil {
		t.Fatalf("WriteTags MP3 failed: %v", err)
	}

	meta, err := ReadFile(p, ".mp3")
	if err != nil {
		t.Fatalf("ReadFile MP3 failed: %v", err)
	}
	if meta.Title != "真夜中のドア" || meta.Artist != "松原みき" || meta.Album != "POCKET PARK" || !meta.Picture {
		t.Fatalf("unexpected MP3 meta: %+v", meta)
	}
	if meta.Kbps != 128 || meta.SampleRate != 44100 {
		t.Fatalf("unexpected MP3 frame props: %+v", meta)
	}

	mime, gotCover, err := Picture(p, ".mp3")
	if err != nil || mime != "image/jpeg" || !bytes.Equal(gotCover, cover) {
		t.Fatalf("MP3 Picture mismatch: mime=%q err=%v", mime, err)
	}

	gotLyrics, err := Lyrics(p, ".mp3")
	if err != nil || gotLyrics != lyrics {
		t.Fatalf("MP3 Lyrics mismatch: got=%q want=%q err=%v", gotLyrics, lyrics, err)
	}
}

func TestSniffExt(t *testing.T) {
	if got := SniffExt([]byte("fLaC\x00\x00\x00\x22"), "application/octet-stream", "mp3"); got != ".flac" {
		t.Fatalf("flac magic got %q", got)
	}
	if got := SniffExt([]byte{0x00, 0x00, 0x00, 0x18, 'f', 't', 'y', 'p', 'M', '4', 'A', ' '}, "", ""); got != ".m4a" {
		t.Fatalf("m4a magic got %q", got)
	}
	if got := SniffExt([]byte("ID3\x03\x00\x00\x00\x00\x00\x00"), "", "flac"); got != ".mp3" {
		t.Fatalf("mp3 id3 got %q", got)
	}
	if got := SniffExt(nil, "audio/flac; charset=binary", "mp3"); got != ".flac" {
		t.Fatalf("content-type fallback got %q", got)
	}
}
