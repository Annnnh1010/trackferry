package online

import (
	"strings"
	"time"
)

// Saved is a found song in a form that can be stored.
type Saved struct {
	Source     string `json:"source"`
	Origin     string `json:"origin,omitempty"` // Subsonic 条目的来源分类标识
	ID         string `json:"id"`
	Ref        string `json:"ref,omitempty"`
	Title      string `json:"title"`
	Artist     string `json:"artist"`
	DurationMS int64  `json:"duration_ms"` // of the audio
	ListedMS   int64  `json:"listed_ms"`   // as the platform lists it
	Kbps       int    `json:"kbps,omitempty"`
	SampleRate int    `json:"sample_rate,omitempty"`
	Album      string `json:"album,omitempty"`
	Cover      string `json:"cover,omitempty"`
	Lyric      string `json:"lyric,omitempty"`
	Format     string `json:"format,omitempty"`
	File       *Tech  `json:"file,omitempty"` // what a Shaper said of the file as kept
}

// Save returns what identifies f. Its address is left out: addresses expire.
func Save(f *Found) Saved {
	c := f.Candidate
	saved := Saved{Source: c.Source, Origin: c.Origin, ID: c.ID, Ref: c.ref, Title: c.Title, Artist: c.Artist,
		DurationMS: f.Stream.Duration.Milliseconds(), ListedMS: c.Duration.Milliseconds(), Kbps: f.Stream.Kbps, SampleRate: f.Stream.SampleRate,
		Album: c.Album, Cover: c.Cover, Lyric: c.lyric, Format: c.Format}
	if c.File != (Tech{}) {
		file := c.File
		saved.File = &file
	}
	return saved
}

// Found is the saved song; its Opener asks the platform for an address first.
func (s Saved) Found() *Found {
	var file Tech
	if s.File != nil {
		file = *s.File
	}
	return &Found{Candidate: Candidate{Source: s.Source, Origin: s.Origin, ID: s.ID, Key: s.Source + ":" + s.ID, ref: s.Ref, Title: s.Title, Artist: s.Artist,
		Duration: time.Duration(s.ListedMS) * time.Millisecond, DurationMS: s.ListedMS, Album: s.Album, Cover: s.Cover, Format: s.Format, File: file, lyric: s.Lyric},
		Stream: Stream{Duration: time.Duration(s.DurationMS) * time.Millisecond, Type: "audio/mpeg", Kbps: s.Kbps, SampleRate: s.SampleRate}}
}

// Enabled reports whether a platform is switched on.
func (s *Service) Enabled(name string) bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	for _, e := range s.srcs {
		if e.src.Name() == name {
			return e.enabled
		}
	}
	return false
}

// Order names the platforms switched on, in the order songs are looked for.
func (s *Service) Order() []string {
	s.mu.Lock()
	defer s.mu.Unlock()
	var out []string
	for _, e := range s.srcs {
		if e.enabled {
			out = append(out, e.src.Name())
		}
	}
	return out
}

// namePrefix marks a key that names a song by its title and artist, not by a platform's ID: a
// song of a chart or a playlist whose own platform cannot play it. It is looked for when its
// turn comes, the way a song asked for aloud is.
const namePrefix = "name:"

// NameKey is the key of a song to be looked for by name.
func NameKey(title, artist string) string { return namePrefix + title + "\t" + artist }

// ByName reports a key made by NameKey, and what it names.
func ByName(key string) (title, artist string, ok bool) {
	rest, ok := strings.CutPrefix(key, namePrefix)
	if !ok {
		return "", "", false
	}
	title, artist, _ = strings.Cut(rest, "\t")
	return title, artist, title != ""
}
