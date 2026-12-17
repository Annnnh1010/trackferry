package audio

import (
	"bytes"
	"encoding/binary"
	"fmt"
	"io"
	"net/http"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"unicode/utf16"
)

// TagData 描述待内嵌写入音频文件的元数据、同步歌词与封面图像。
type TagData struct {
	Title       string
	Artist      string
	Album       string
	AlbumArtist string
	TrackNo     int
	DiscNo      int
	Year        int
	Lyrics      string
	Cover       []byte
	CoverMIME   string
}

// SniffExt 根据文件头部魔数、HTTP Content-Type 与兜底后缀推断真实音频扩展名（含前导点）。
func SniffExt(head []byte, contentType, fallback string) string {
	if len(head) >= 4 && string(head[:4]) == "fLaC" {
		return ".flac"
	}
	if len(head) >= 10 && string(head[:3]) == "ID3" {
		off := int(10 + syncsafe(head[6:10]))
		if off >= 10 && off+4 <= len(head) && string(head[off:off+4]) == "fLaC" {
			return ".flac"
		}
		return ".mp3"
	}
	if len(head) >= 12 && string(head[:4]) == "RIFF" && string(head[8:12]) == "WAVE" {
		return ".wav"
	}
	if len(head) >= 4 && string(head[:4]) == "OggS" {
		return ".ogg"
	}
	if len(head) >= 8 && string(head[4:8]) == "ftyp" {
		return ".m4a"
	}
	if len(head) >= 2 && head[0] == 0xff && head[1]&0xe0 == 0xe0 {
		if head[1]&0x06 == 0 {
			return ".aac"
		}
		return ".mp3"
	}

	ct := strings.ToLower(contentType)
	if i := strings.IndexByte(ct, ';'); i >= 0 {
		ct = strings.TrimSpace(ct[:i])
	}
	switch ct {
	case "audio/flac", "audio/x-flac", "application/x-flac":
		return ".flac"
	case "audio/mpeg", "audio/mp3":
		return ".mp3"
	case "audio/mp4", "audio/x-m4a", "audio/m4a":
		return ".m4a"
	case "audio/aac", "audio/aacp":
		return ".aac"
	case "audio/ogg", "application/ogg":
		return ".ogg"
	case "audio/wav", "audio/x-wav", "audio/wave":
		return ".wav"
	}

	fb := strings.ToLower(strings.TrimSpace(fallback))
	if fb != "" && !strings.HasPrefix(fb, ".") {
		fb = "." + fb
	}
	switch fb {
	case ".flac", ".mp3", ".m4a", ".aac", ".ogg", ".wav":
		return fb
	}
	return ".mp3"
}

// WriteTags 将歌曲元数据、封面图片与歌词无损写入指定音频文件。
// 支持 .flac（Vorbis Comment + METADATA_BLOCK_PICTURE）与 .mp3（ID3v2.3）；
// 对其他容器格式保持原音频字节不变并返回 nil，避免破坏采样偏移表。
func WriteTags(p, ext string, tag TagData) error {
	switch strings.ToLower(ext) {
	case ".flac":
		return writeFLAC(p, tag)
	case ".mp3":
		return writeMP3(p, tag)
	default:
		return nil
	}
}

func validPicture(data []byte, hinted string) ([]byte, string) {
	if len(data) == 0 || len(data) > maxPicture {
		return nil, ""
	}
	mime := http.DetectContentType(data)
	switch mime {
	case "image/jpeg", "image/png", "image/webp", "image/gif":
		return data, mime
	}
	h := strings.ToLower(strings.TrimSpace(hinted))
	if h == "image/jpg" {
		h = "image/jpeg"
	}
	switch h {
	case "image/jpeg", "image/png", "image/webp", "image/gif":
		return data, h
	}
	return nil, ""
}

// --- FLAC 标签写入 ---

type flacRawBlock struct {
	kind byte
	body []byte
}

func writeFLAC(p string, tag TagData) error {
	f, err := os.Open(p)
	if err != nil {
		return err
	}
	defer f.Close()

	fi, err := f.Stat()
	if err != nil {
		return err
	}

	var head [10]byte
	if _, err := io.ReadFull(f, head[:]); err != nil {
		return errFormat
	}
	start := int64(0)
	if string(head[:3]) == "ID3" {
		start = 10 + int64(syncsafe(head[6:10]))
	}
	if _, err := f.Seek(start, io.SeekStart); err != nil {
		return err
	}
	var magic [4]byte
	if _, err := io.ReadFull(f, magic[:]); err != nil || string(magic[:]) != "fLaC" {
		return errFormat
	}

	var streamInfo []byte
	var existingVorbis []byte
	var keptBlocks []flacRawBlock
	var existingPictures [][]byte

	// 只认 128 个元数据块以内；读完还没碰到“最后一块”的标记，说明后面不是音频帧，原样不动。
	lastSeen := false
	for range 128 {
		var h [4]byte
		if _, err := io.ReadFull(f, h[:]); err != nil {
			return errFormat
		}
		n := int64(h[1])<<16 | int64(h[2])<<8 | int64(h[3])
		if n < 0 || n > 16<<20 {
			return errFormat
		}
		kind := h[0] & 0x7f
		body := make([]byte, n)
		if _, err := io.ReadFull(f, body); err != nil {
			return errFormat
		}
		switch kind {
		case 0: // STREAMINFO 必须位于首位
			if streamInfo == nil {
				streamInfo = body
			}
		case 1: // PADDING 旧填充块直接丢弃
		case 4: // VORBIS_COMMENT
			if existingVorbis == nil {
				existingVorbis = body
			}
		case 6: // METADATA_BLOCK_PICTURE
			existingPictures = append(existingPictures, body)
		default: // 保留 SEEKTABLE / APPLICATION / CUESHEET 等其他块
			keptBlocks = append(keptBlocks, flacRawBlock{kind: kind, body: body})
		}
		if h[0]&0x80 != 0 {
			lastSeen = true
			break
		}
	}
	if !lastSeen || len(streamInfo) < 18 {
		return errFormat
	}
	audioOffset, err := f.Seek(0, io.SeekCurrent)
	if err != nil {
		return err
	}

	vorbisBody := buildVorbisComment(existingVorbis, tag)
	if len(vorbisBody) > 0xffffff {
		return fmt.Errorf("FLAC 文本元数据超出块长度上限")
	}

	outBlocks := make([]flacRawBlock, 0, 4+len(keptBlocks))
	outBlocks = append(outBlocks, flacRawBlock{kind: 0, body: streamInfo})
	outBlocks = append(outBlocks, keptBlocks...)
	outBlocks = append(outBlocks, flacRawBlock{kind: 4, body: vorbisBody})

	if coverData, coverMIME := validPicture(tag.Cover, tag.CoverMIME); len(coverData) > 0 {
		picBody := buildFLACPictureBlock(coverMIME, coverData)
		if len(picBody) <= 0xffffff {
			outBlocks = append(outBlocks, flacRawBlock{kind: 6, body: picBody})
		}
	} else {
		for _, pb := range existingPictures {
			if len(pb) <= 0xffffff {
				outBlocks = append(outBlocks, flacRawBlock{kind: 6, body: pb})
			}
		}
	}

	return replaceAudioHeader(p, fi.Mode().Perm(), f, audioOffset, func(w io.Writer) error {
		if _, err := w.Write([]byte("fLaC")); err != nil {
			return err
		}
		for i, blk := range outBlocks {
			hdr := [4]byte{
				blk.kind & 0x7f,
				byte(len(blk.body) >> 16),
				byte(len(blk.body) >> 8),
				byte(len(blk.body)),
			}
			if i == len(outBlocks)-1 {
				hdr[0] |= 0x80
			}
			if _, err := w.Write(hdr[:]); err != nil {
				return err
			}
			if _, err := w.Write(blk.body); err != nil {
				return err
			}
		}
		return nil
	})
}

func buildVorbisComment(existing []byte, tag TagData) []byte {
	vendor := "TrackFerry"
	var preserved []string

	replaced := map[string]bool{}
	markReplaced := func(keys ...string) {
		for _, k := range keys {
			replaced[k] = true
		}
	}
	if clean(tag.Title) != "" {
		markReplaced("TITLE")
	}
	if clean(tag.Artist) != "" {
		markReplaced("ARTIST")
	}
	if clean(tag.Album) != "" {
		markReplaced("ALBUM")
	}
	if clean(tag.AlbumArtist) != "" {
		markReplaced("ALBUMARTIST", "ALBUM ARTIST")
	}
	if tag.TrackNo > 0 {
		markReplaced("TRACKNUMBER")
	}
	if tag.DiscNo > 0 {
		markReplaced("DISCNUMBER")
	}
	if tag.Year > 0 {
		markReplaced("DATE", "YEAR")
	}
	if strings.TrimSpace(tag.Lyrics) != "" {
		markReplaced("LYRICS", "UNSYNCEDLYRICS")
	}

	if len(existing) >= 8 {
		le := binary.LittleEndian
		b := existing
		next := func() ([]byte, bool) {
			if len(b) < 4 {
				return nil, false
			}
			n := uint64(le.Uint32(b))
			if n > uint64(len(b)-4) {
				return nil, false
			}
			v := b[4 : 4+n]
			b = b[4+n:]
			return v, true
		}
		if v, ok := next(); ok && len(b) >= 4 {
			if len(v) > 0 && len(v) <= 256 {
				vendor = string(v)
			}
			count := le.Uint32(b)
			b = b[4:]
			for range min(count, 1000) {
				c, ok := next()
				if !ok {
					break
				}
				s := string(c)
				k, _, hasEq := strings.Cut(s, "=")
				if !hasEq {
					continue
				}
				if replaced[strings.ToUpper(strings.TrimSpace(k))] {
					continue
				}
				preserved = append(preserved, s)
			}
		}
	}

	var entries []string
	add := func(k, v string) {
		if v != "" {
			entries = append(entries, k+"="+v)
		}
	}
	add("TITLE", clean(tag.Title))
	if artist := clean(tag.Artist); artist != "" {
		if strings.Contains(artist, "/") && !strings.EqualFold(artist, "AC/DC") {
			for part := range strings.SplitSeq(artist, "/") {
				add("ARTIST", clean(part))
			}
		} else {
			add("ARTIST", artist)
		}
	}
	add("ALBUM", clean(tag.Album))
	add("ALBUMARTIST", clean(tag.AlbumArtist))
	if tag.TrackNo > 0 {
		add("TRACKNUMBER", strconv.Itoa(tag.TrackNo))
	}
	if tag.DiscNo > 0 {
		add("DISCNUMBER", strconv.Itoa(tag.DiscNo))
	}
	if tag.Year > 0 {
		add("DATE", strconv.Itoa(tag.Year))
	}
	if lyr := strings.TrimSpace(tag.Lyrics); lyr != "" {
		add("LYRICS", lyr)
	}
	entries = append(entries, preserved...)

	var buf bytes.Buffer
	var u4 [4]byte
	putLE := func(v uint32) {
		binary.LittleEndian.PutUint32(u4[:], v)
		buf.Write(u4[:])
	}
	putLE(uint32(len(vendor)))
	buf.WriteString(vendor)
	putLE(uint32(len(entries)))
	for _, e := range entries {
		putLE(uint32(len(e)))
		buf.WriteString(e)
	}
	return buf.Bytes()
}

func buildFLACPictureBlock(mime string, data []byte) []byte {
	var buf bytes.Buffer
	var u4 [4]byte
	putBE := func(v uint32) {
		binary.BigEndian.PutUint32(u4[:], v)
		buf.Write(u4[:])
	}
	putBE(3) // 3 = 专辑正封 (Front Cover)
	putBE(uint32(len(mime)))
	buf.WriteString(mime)
	putBE(0) // 空描述
	putBE(0) // 宽度（0 表示由解码器按图像头读取）
	putBE(0) // 高度
	putBE(0) // 色深
	putBE(0) // 调色板颜色数
	putBE(uint32(len(data)))
	buf.Write(data)
	return buf.Bytes()
}

// --- MP3 标签写入 (ID3v2.3) ---

func writeMP3(p string, tag TagData) error {
	// 先读取旧文件中的元数据、封面和歌词作为兜底，避免覆盖未提供字段
	oldMeta, _ := ReadFile(p, ".mp3")
	if clean(tag.Title) == "" {
		tag.Title = oldMeta.Title
	}
	if clean(tag.Artist) == "" {
		tag.Artist = oldMeta.Artist
	}
	if clean(tag.Album) == "" {
		tag.Album = oldMeta.Album
	}
	if clean(tag.AlbumArtist) == "" {
		tag.AlbumArtist = oldMeta.AlbumArtist
	}
	if strings.TrimSpace(tag.Lyrics) == "" {
		tag.Lyrics, _ = Lyrics(p, ".mp3")
	}
	if len(tag.Cover) == 0 {
		if oldMIME, oldPic, err := Picture(p, ".mp3"); err == nil {
			tag.Cover, tag.CoverMIME = oldPic, oldMIME
		}
	}

	f, err := os.Open(p)
	if err != nil {
		return err
	}
	defer f.Close()

	fi, err := f.Stat()
	if err != nil {
		return err
	}

	audioOffset := int64(0)
	var head [10]byte
	// 旧标签里的音轨号、碟号、年份：这次没给的就照旧写回去，不清掉
	keep := map[string]string{}
	if _, err := io.ReadFull(f, head[:]); err == nil && string(head[:3]) == "ID3" {
		body := int64(syncsafe(head[6:10]))
		audioOffset = 10 + body
		if head[3] == 4 && head[5]&0x10 != 0 { // ID3v2.4 末尾还有 10 字节的页脚
			audioOffset += 10
		}
		if audioOffset > fi.Size() {
			audioOffset = 0
		} else if body > 0 && body <= maxTag {
			raw := make([]byte, body)
			if _, err := io.ReadFull(f, raw); err == nil {
				id3frames(head[3], head[5], raw, func(id string, b []byte) bool {
					switch id {
					case "TRCK", "TPOS", "TYER":
						keep[id] = id3text(b)
					case "TDRC":
						if v := id3text(b); len(v) >= 4 && keep["TYER"] == "" {
							keep["TYER"] = v[:4]
						}
					}
					return true
				})
			}
		}
	}

	var frames bytes.Buffer
	writeFrame := func(id string, body []byte) {
		if len(id) != 4 || len(body) == 0 {
			return
		}
		frames.WriteString(id)
		var sz [4]byte
		binary.BigEndian.PutUint32(sz[:], uint32(len(body)))
		frames.Write(sz[:])
		frames.Write([]byte{0, 0})
		frames.Write(body)
	}

	writeText := func(id, val string) {
		val = clean(val)
		if val == "" {
			return
		}
		writeFrame(id, encodeID3UTF16Text(val))
	}

	writeText("TIT2", tag.Title)
	writeText("TPE1", tag.Artist)
	writeText("TALB", tag.Album)
	writeText("TPE2", tag.AlbumArtist)
	number := func(id string, n int) {
		if n > 0 {
			writeText(id, strconv.Itoa(n))
		} else {
			writeText(id, keep[id])
		}
	}
	number("TRCK", tag.TrackNo)
	number("TPOS", tag.DiscNo)
	number("TYER", tag.Year)
	if lyr := strings.TrimSpace(tag.Lyrics); lyr != "" {
		writeFrame("USLT", encodeID3USLT(lyr))
	}
	if coverData, coverMIME := validPicture(tag.Cover, tag.CoverMIME); len(coverData) > 0 {
		writeFrame("APIC", encodeID3APIC(coverMIME, coverData))
	}

	bodyBytes := frames.Bytes()
	if len(bodyBytes) > 0x0fffffff {
		return fmt.Errorf("ID3v2 标签体积超出上限")
	}

	return replaceAudioHeader(p, fi.Mode().Perm(), f, audioOffset, func(w io.Writer) error {
		if len(bodyBytes) == 0 {
			return nil
		}
		hdr := [10]byte{'I', 'D', '3', 3, 0, 0}
		putSyncsafe(hdr[6:10], len(bodyBytes))
		if _, err := w.Write(hdr[:]); err != nil {
			return err
		}
		_, err := w.Write(bodyBytes)
		return err
	})
}

func putSyncsafe(dst []byte, n int) {
	dst[0] = byte((n >> 21) & 0x7f)
	dst[1] = byte((n >> 14) & 0x7f)
	dst[2] = byte((n >> 7) & 0x7f)
	dst[3] = byte(n & 0x7f)
}

func encodeUTF16LEWithBOM(s string) []byte {
	u := utf16.Encode([]rune(s))
	out := make([]byte, 2+len(u)*2)
	out[0], out[1] = 0xff, 0xfe
	for i, v := range u {
		binary.LittleEndian.PutUint16(out[2+i*2:], v)
	}
	return out
}

func encodeID3UTF16Text(s string) []byte {
	txt := encodeUTF16LEWithBOM(s)
	out := make([]byte, 1+len(txt))
	out[0] = 1 // UTF-16 with BOM
	copy(out[1:], txt)
	return out
}

func encodeID3USLT(lyrics string) []byte {
	txt := encodeUTF16LEWithBOM(lyrics)
	var buf bytes.Buffer
	buf.WriteByte(1)                          // UTF-16 with BOM
	buf.WriteString("und")                    // 通用多语种标识（兼容原文与中英双语歌词）
	buf.Write([]byte{0xff, 0xfe, 0x00, 0x00}) // 带 BOM 的空 UTF-16 描述及双零结尾
	buf.Write(txt)
	return buf.Bytes()
}

func encodeID3APIC(mime string, data []byte) []byte {
	var buf bytes.Buffer
	buf.WriteByte(0) // ISO-8859-1 描述编码
	buf.WriteString(mime)
	buf.WriteByte(0)
	buf.WriteByte(3) // 3 = Front Cover
	buf.WriteByte(0) // 空描述结尾
	buf.Write(data)
	return buf.Bytes()
}

// replaceAudioHeader 将新元数据头与原文件从 audioOffset 开始的音频帧原子写入同目录临时文件后替换原路径。
func replaceAudioHeader(target string, perm os.FileMode, src io.ReadSeeker, audioOffset int64, writeHeader func(io.Writer) error) error {
	if _, err := src.Seek(audioOffset, io.SeekStart); err != nil {
		return err
	}
	dir := filepath.Dir(target)
	tmp, err := os.CreateTemp(dir, ".tf-tag-*")
	if err != nil {
		return err
	}
	tmpPath := tmp.Name()
	ok := false
	defer func() {
		if !ok {
			tmp.Close()
			_ = os.Remove(tmpPath)
		}
	}()

	if err := writeHeader(tmp); err != nil {
		return err
	}
	if _, err := io.Copy(tmp, src); err != nil {
		return err
	}
	if perm != 0 {
		_ = tmp.Chmod(perm)
	}
	if err := tmp.Sync(); err != nil {
		return err
	}
	if err := tmp.Close(); err != nil {
		return err
	}
	if err := os.Rename(tmpPath, target); err != nil {
		return err
	}
	ok = true
	return nil
}
