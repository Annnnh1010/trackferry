package comments

import (
	"regexp"
	"slices"
	"strings"
	"unicode"
	"unicode/utf8"

	"trackferry/internal/names"
)

// Kinds of match.
const (
	KindID       = "id"       // the song is on 网易云 itself
	KindOriginal = "original" // found by title and singer
	KindCover    = "cover"    // the same song sung by someone else
)

// Cand is a song on 网易云.
type Cand struct {
	ID            int64
	Title, Artist string
	ArtistIDs     []int64
}

// Match is the song whose comments are shown.
type Match struct {
	ID            int64
	Kind          string
	Title, Artist string
}

// TitleKey is a title as compared: its plain part, folded.
func TitleKey(t string) string {
	plain, _ := names.SplitTitle(t)
	return names.Norm(plain)
}

func normArtist(a string) string { return names.Norm(a) }

func firstArtist(a string) string {
	for _, x := range strings.FieldsFunc(a, func(r rune) bool { return strings.ContainsRune("/&、,，;；|", r) }) {
		if x = strings.TrimSpace(x); x != "" {
			return x
		}
	}
	return strings.TrimSpace(a)
}

// Versions whose comments say little about the song.
var bare = []string{"伴奏", "instrumental", "纯音乐", "karaoke", "卡拉ok", "消音", "铃声", "inst", "off vocal", "offvocal", "钢琴", "piano", "八音盒", "music box", "吉他版", "古筝", "二胡", "口琴"}

func isBare(t string) bool {
	l := strings.ToLower(t)
	for _, b := range bare {
		if strings.Contains(l, b) {
			return true
		}
	}
	return false
}

// Pick is the first of Rank.
func Pick(title, artist string, singer int64, found []Cand, covers, hinted bool) Match {
	if r := Rank(title, artist, singer, found, covers, hinted); len(r) > 0 {
		return r[0]
	}
	return Match{}
}

// Rank orders whose comments may be shown, best first. It never takes a song of another title.
// The singer's own comes first: by the singer's id on 网易云 when known, as others upload under
// the same name, else by name. Without covers nothing else will do. Covers come in this order:
// the plain song before other versions, piano and karaoke ones last, one naming the singer as
// the original before one that does not, then as 网易云 found them. Hinted is found by a search
// that named the singer too, so its covers are covers of this song; otherwise a short title is
// shared by too many songs to take a stranger's.
func Rank(title, artist string, singer int64, found []Cand, covers, hinted bool) []Match {
	want := TitleKey(title)
	if want == "" {
		return nil
	}
	_, asked := names.SplitTitle(title)
	singers := names.Artists(artist)
	type scored struct {
		m     Match
		score int
	}
	var out []scored
	seen := map[int64]bool{}
	for i, c := range found {
		if c.ID == 0 || seen[c.ID] || TitleKey(c.Title) != want {
			continue
		}
		own := false
		if singer != 0 {
			own = slices.Contains(c.ArtistIDs, singer)
		} else {
			own = artist != "" && names.SameArtist(c.Artist, artist)
		}
		if !own && !covers {
			continue
		}
		credited := !own && namesOriginal(c.Title, singers)
		if !own && !credited && !hinted && utf8.RuneCountInString(want) <= 2 {
			continue
		}
		seen[c.ID] = true
		bare := uncredit(c.Title)
		off := names.VersionPenalty(bare, title) + names.VersionPenalty(title, bare)
		if _, extra := names.SplitTitle(c.Title); extra != "" && asked == "" && !credited {
			off++ // "稻香(治愈版)": some other take
		}
		score := off*10_000 + i
		if isBare(c.Title) && !isBare(title) {
			score += 500_000
		}
		if !own {
			score += 1_000_000
			if !credited {
				score += 1_000
			}
		}
		kind := KindOriginal
		if !own {
			kind = KindCover
		}
		out = append(out, scored{Match{ID: c.ID, Kind: kind, Title: c.Title, Artist: c.Artist}, score})
	}
	slices.SortStableFunc(out, func(a, b scored) int { return a.score - b.score })
	ms := make([]Match, len(out))
	for i, x := range out {
		ms[i] = x.m
	}
	return ms
}

var credit = regexp.MustCompile(`(?i)原唱|翻自|翻唱|cover`)

// uncredit drops the words that name the original, which say nothing about the version.
func uncredit(t string) string { return credit.ReplaceAllString(t, "") }

// namesOriginal reports whether a cover's title credits one of the singers ("晴天 (原唱：周杰伦)").
func namesOriginal(title string, singers []string) bool {
	_, extra := names.SplitTitle(title)
	e := names.Norm(extra)
	if e == "" {
		return false
	}
	for _, s := range singers {
		if s != "" && strings.Contains(e, s) {
			return true
		}
	}
	return false
}

var (
	emojiTag = regexp.MustCompile(`\[[^\[\]\s]{1,5}\]`)
	blank    = regexp.MustCompile(`\n[ \t\r]*(\n[ \t\r]*)+`)
	spaces   = regexp.MustCompile(`[ \t\r\x{3000}]+\n`)
	chatter  = regexp.MustCompile(`打卡|来了|第一|前排|有人吗|沙发|签到|报道|报到|路过|考古|还有人|\d{4}年?.{0,3}还在听|.{0,3}还在听`)
)

// letters counts what is not punctuation, space or picture.
func letters(s string) int {
	n := 0
	for _, r := range s {
		if unicode.IsLetter(r) || unicode.IsDigit(r) {
			n++
		}
	}
	return n
}

// Clean tidies comments and drops the ones not worth reading.
func Clean(in []Item, tab string) []Item {
	out := make([]Item, 0, len(in))
	seen := map[string]bool{}
	for _, c := range in {
		t := emojiTag.ReplaceAllString(c.Text, "")
		t = strings.ReplaceAll(t, "\r\n", "\n")
		t = spaces.ReplaceAllString(t, "\n")
		t = blank.ReplaceAllString(t, "\n\n")
		t = strings.TrimSpace(t)
		n := letters(t)
		if n == 0 {
			continue
		}
		if tab == Hot {
			if n < 8 {
				continue
			}
			if n < 14 && chatter.MatchString(t) {
				continue
			}
		}
		k := names.Norm(t)
		if seen[k] {
			continue
		}
		seen[k] = true
		c.Text = t
		c.User = strings.TrimSpace(c.User)
		out = append(out, c)
	}
	return out
}
