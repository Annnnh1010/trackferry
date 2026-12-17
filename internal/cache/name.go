package cache

import (
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"unicode"
	"unicode/utf8"

	"trackferry/internal/online"
)

// baseName is the file name of a song without its ending: title-artist.
func baseName(s online.Saved) string {
	title, artist := clean(s.Title, 120), clean(s.Artist, 90)
	if title == "" {
		title = "未知歌曲"
	}
	if artist == "" {
		return title
	}
	return title + "-" + artist
}

// clean makes s fit for a file name of at most most bytes, on any file system.
func clean(s string, most int) string {
	s = strings.ToValidUTF8(s, "")
	s = strings.Map(func(r rune) rune {
		switch {
		case r == '/' || r == '\\' || r == '|':
			return '&' // between artists
		case strings.ContainsRune(`:*?"<>`, r):
			return ' '
		case unicode.IsControl(r) || unicode.Is(unicode.Cf, r):
			return -1
		}
		return r
	}, s)
	s = strings.Join(strings.Fields(s), " ")
	if len(s) > most {
		for most > 0 && !utf8.RuneStart(s[most]) {
			most--
		}
		s = s[:most]
	}
	return strings.Trim(s, " .")
}

// freeName is a name no other file in dir has. A file of the same name and size is the same
// song, left there when the index was lost.
func freeName(dir string, s online.Saved, size int64, taken func(string) bool, ext string) string {
	base := baseName(s)
	for i := 1; ; i++ {
		name := base + ext
		if i > 1 {
			name = fmt.Sprintf("%s (%d)%s", base, i, ext)
		}
		fi, err := os.Lstat(filepath.Join(dir, name))
		if !taken(name) && (os.IsNotExist(err) || err == nil && fi.Mode().IsRegular() && fi.Size() == size) {
			return name
		}
		if err != nil && !os.IsNotExist(err) { // the disk is in trouble: the rename will say so
			return name
		}
	}
}

// ownName reports whether a name read from the index stays inside the folder.
func ownName(name string) bool {
	ext := filepath.Ext(name)
	return name == filepath.Base(name) && audioExt[ext] && len(name) > len(ext)
}

// The forms a song is kept in: its file's extension, what it is sent as, how it begins.
var (
	audioExt = map[string]bool{".mp3": true, ".flac": true, ".wav": true, ".m4a": true, ".aac": true}
	formType = map[string]string{"mp3": "audio/mpeg", "flac": "audio/flac", "wav": "audio/wav", "m4a": "audio/mp4", "aac": "audio/aac"}
)

// extOf is the extension of a file in form; one not listed is kept as what it most likely is.
func extOf(form string) string {
	if audioExt["."+form] {
		return "." + form
	}
	return ".mp3"
}

// typeOf is what a file in form is sent as.
func typeOf(form string) string {
	if t := formType[form]; t != "" {
		return t
	}
	return "audio/mpeg"
}

// looksLike reports whether a file beginning with head is in form, as far as its first bytes
// tell: a platform that answers with a page is not kept as a song.
func looksLike(head []byte, form string) bool {
	id3 := len(head) >= 3 && string(head[:3]) == "ID3"
	switch form {
	case "flac":
		return string(head[:4]) == "fLaC" || id3
	case "wav":
		return string(head[:4]) == "RIFF"
	case "m4a":
		return len(head) >= 8 && string(head[4:8]) == "ftyp"
	case "aac":
		return head[0] == 0xFF || id3
	}
	return head[0] == 'I' || head[0] == 0xFF // ID3 or an MP3 frame
}

// Keeps reports whether a song in form can be kept as it is: one it does not know is kept as MP3.
func Keeps(form string) bool { return formType[form] != "" }
