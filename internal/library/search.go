package library

import (
	"math/rand/v2"
	"slices"
	"sort"
	"strings"

	"trackferry/internal/names"
	"trackferry/internal/store"
)

// index is immutable once built.
type index struct {
	rows          []store.TrackRow
	stored        map[int]store.TrackRow // rows as saved, where the index reads them otherwise
	loose         map[string][]int       // songs titled "A - B" whose singer nobody names, under both halves
	byTitle       map[string][]int       // normalised full and plain titles
	byArtist      map[string][]int
	byArtistHan   map[string][]int // 高信任中文简称索引（如 "邓紫棋" → G.E.M.邓紫棋），不影响歌手页分组
	hanClash      map[string]bool  // 中文简称分属几位歌手（"小鱼" → DJ小鱼、MC小鱼）：只说简称时不替人挑
	byArtistLatin map[string][]int // 低信任拉丁简称索引（如 "gem"、"eric"），仅在受限场景兜底
	byPath        map[string]int
	byID          map[int64]int
	hay           []string // normalised title, artist and album, for Find
	albums        []Album  // newest first
	artists       []Artist // most songs first
	catalog       func() catalog
	tracks        func() trackOrder
	covers        map[string]bool            // local cover IDs some song uses
	twins         map[int64][]store.TrackRow // by the ID of a song shown, its copies in other sources (see twin)
}

func newIndex(rows []store.TrackRow) *index {
	x := &index{rows: rows, byTitle: map[string][]int{}, byArtist: map[string][]int{},
		byArtistHan: map[string][]int{}, byArtistLatin: map[string][]int{},
		byPath: make(map[string]int, len(rows)), byID: make(map[int64]int, len(rows)), hay: make([]string, len(rows)), covers: map[string]bool{}}
	// Singers are what tags credit; a file name's guess does not count.
	singers := map[string]bool{}
	for _, t := range rows {
		if t.Tagged {
			for _, a := range names.Artists(t.Artist) {
				singers[a] = true
			}
			for _, a := range names.ArtistHanAliases(t.Artist) {
				singers[a] = true
			}
		}
	}
	for i, t := range rows {
		if a, b, ok := credited(t, singers); ok {
			// The singer sits in the title (#44), or a file is named "歌名 - 歌手": show and find it
			// as it is meant, and keep the row as saved for the scan to compare with.
			if x.stored == nil {
				x.stored = map[int]store.TrackRow{}
			}
			x.stored[i] = t
			rows[i].Title, rows[i].Artist = b, a
			t = rows[i]
		}
		x.byPath[t.Path], x.byID[t.ID] = i, i
		if strings.HasPrefix(t.Cover, LocalCover) {
			x.covers[t.Cover] = true
		}
		x.hay[i] = names.Norm(t.Title) + "\x00" + names.Norm(t.Artist) + "\x00" + names.Norm(t.Album)
		keys := map[string]bool{names.Norm(t.Title): true}
		plain, _ := names.SplitTitle(t.Title)
		keys[names.Norm(plain)] = true
		if a, b, ok := halves(t); ok {
			// Nobody else names either half as a singer: either may be the song, either the singer.
			keys[names.Norm(a)], keys[names.Norm(b)] = true, true
			if x.loose == nil {
				x.loose = map[string][]int{}
			}
			for _, n := range []string{names.Norm(a), names.Norm(b)} {
				x.loose[n] = append(x.loose[n], i)
			}
		}
		if _, read := x.stored[i]; !t.Tagged && !read {
			// "歌名 - 歌手" naming is common too: find the file by either half.
			keys[names.Norm(t.Artist)] = true
		}
		for k := range keys {
			if k != "" {
				x.byTitle[k] = append(x.byTitle[k], i)
			}
		}
		seen := map[string]bool{}
		for _, a := range names.Artists(t.Artist) {
			if !seen[a] {
				seen[a] = true
				x.byArtist[a] = append(x.byArtist[a], i)
			}
		}
		seenHan, seenLatin := map[string]bool{}, map[string]bool{}
		for _, a := range names.ArtistAliases(t.Artist) {
			switch a.Kind {
			case names.AliasHan:
				if !seenHan[a.Name] {
					seenHan[a.Name] = true
					x.byArtistHan[a.Name] = append(x.byArtistHan[a.Name], i)
				}
			case names.AliasLatin:
				if !seenLatin[a.Name] {
					seenLatin[a.Name] = true
					x.byArtistLatin[a.Name] = append(x.byArtistLatin[a.Name], i)
				}
			}
		}
	}
	x.hanClash = map[string]bool{}
	for a, ids := range x.byArtistHan {
		if !x.oneSinger(ids, a) {
			x.hanClash[a] = true
		}
	}
	x.group()
	x.catalog = catalogFor(x.albums, x.artists, rows, x.byArtist)
	x.tracks = trackOrderFor(x.rows)
	return x
}

// Match is one file that fits a request. Lower Score is better.
type Match struct {
	store.TrackRow
	Score             int  `json:"score"`
	FitRank           int  `json:"-"`              // 歌名、歌手与版本匹配度，越小越贴近
	RecordingFavorite bool `json:"-"`              // 自身或同一录音其他格式已收藏
	FormatRank        int  `json:"-"`              // 按当前点歌格式顺序算出的排位，越小越优先
	Near              bool `json:"near,omitempty"` // found by one misheard character: nothing matched as typed
}

// CompareMatch 按规则比较两条候选：1.歌名/歌手/版本符合度 2.是否收藏（含同录音） 3.格式顺序。
func CompareMatch(a, b Match) int {
	if a.FitRank != b.FitRank {
		return a.FitRank - b.FitRank
	}
	if a.RecordingFavorite != b.RecordingFavorite {
		if a.RecordingFavorite {
			return -1
		}
		return 1
	}
	if a.FormatRank != b.FormatRank {
		return a.FormatRank - b.FormatRank
	}
	return a.Score - b.Score
}

// Result of looking a song up.
type Result struct {
	Matches   []Match // best first
	Ambiguous bool    // several artists sing it and the request names none
	Artists   []string
}

// formatRank prefers what every speaker decodes.
func formatRank(t store.TrackRow) int {
	r := map[string]int{"mp3": 0, "flac": 1, "wav": 2, "m4a": 3, "aac": 3, "ogg": 4, "alac": 8}[t.Format]
	if t.SampleRate > 48000 || t.Bits > 16 {
		r += 4 // hi-res: some models refuse it
	}
	return r
}

// Song looks a song up. request is the whole utterance (versions it mentions are allowed).
func (l *Library) Song(title, artist, request string) Result {
	return l.SongWithPrefs(title, artist, request, l.FormatPrefs())
}

// SongWithPrefs 按指定的点歌格式顺序查找歌曲。
func (l *Library) SongWithPrefs(title, artist, request string, prefs FormatPrefs) Result {
	l.mu.RLock()
	x := l.idx
	l.mu.RUnlock()
	return x.songWithPrefs(title, artist, request, prefs)
}

func (x *index) song(title, artist, request string) Result {
	return x.songWithPrefs(title, artist, request, DefaultFormatPrefs())
}

func (x *index) songWithPrefs(title, artist, request string, prefs FormatPrefs) Result {
	want := names.Norm(title)
	if want == "" {
		return Result{}
	}
	type ranked struct {
		m    Match
		tier names.MatchTier
	}
	var hits []ranked
	bestTier := names.MatchNone
	for _, i := range x.byTitle[want] {
		t := x.rows[i]
		if !t.Tagged && names.Norm(t.Artist) == want && names.Norm(t.Title) != want {
			if p, _ := names.SplitTitle(t.Title); names.Norm(p) != want {
				// The file is named "歌名 - 歌手". Only trust the swap when an artist confirms it.
				if artist == "" || !names.ArtistMatch(t.Title, artist) {
					continue
				}
				t.Title, t.Artist = t.Artist, t.Title
			}
		}
		if a, b, ok := halves(t); ok && names.Norm(t.Title) != want {
			// No artist and the library cannot tell which half is the singer: the half asked
			// for is the song, the other half its singer.
			if names.Norm(a) == want {
				t.Title, t.Artist = a, b
			} else {
				t.Title, t.Artist = b, a
			}
		}
		tier := names.MatchExact
		if artist != "" {
			tier = names.ArtistMatchTier(t.Artist, artist)
			if tier == names.MatchNone {
				continue
			}
			if tier > bestTier {
				bestTier = tier
			}
		}
		fit := 100 * names.VersionPenalty(t.Title+" "+t.Album, request)
		if names.Norm(t.Title) != want {
			fit += 20
		}
		if artist != "" && tier < names.MatchExact {
			fit += 5
		}
		fmtRank := formatRankWithPrefs(t, prefs)
		score := fit + fmtRank
		if t.Favorite {
			score -= 10
		}
		hits = append(hits, ranked{
			m: Match{
				TrackRow:          t,
				Score:             score,
				FitRank:           fit,
				RecordingFavorite: t.Favorite,
				FormatRank:        fmtRank,
			},
			tier: tier,
		})
	}
	// 有全称命中时，分属几人的中文简称也不算（说 "小鱼" 就放小鱼的，不放 DJ小鱼、MC小鱼 的）。
	clash := bestTier == names.MatchExact && x.hanClash[names.Norm(artist)]
	var ms []Match
	for _, h := range hits {
		if clash && h.tier == names.MatchHanAlias {
			continue
		}
		// 存在精确或中文简称命中时，丢弃低信任拉丁简称候选，避免同名歌撞车（如 Air 与 艾热AIR）。
		if artist != "" && bestTier >= names.MatchHanAlias && h.tier == names.MatchLatinAlias {
			continue
		}
		ms = append(ms, h.m)
	}
	propagateRecordingFavorites(ms)
	sort.SliceStable(ms, func(i, j int) bool { return CompareMatch(ms[i], ms[j]) < 0 })
	res := Result{Matches: ms}
	if artist == "" {
		// A cover that says so in its title ("晴天 (女声治愈版)") does not rival the plain song.
		plain := []Match{}
		for _, m := range ms {
			if names.Norm(m.Title) == want && names.VersionPenalty(m.Title+" "+m.Album, request) == 0 {
				plain = append(plain, m)
			}
		}
		if len(plain) == 0 {
			plain = ms
		}
		res.Artists, res.Ambiguous = groupArtists(plain)
	} else if bestTier < names.MatchExact {
		// 只靠简称对上，又是几位歌手的（"Eric" → 周兴哲、周传雄）：当同名歌处理，不按格式随便挑一个。
		owners := make([]string, len(ms))
		for i, m := range ms {
			owners[i] = names.AliasOwner(m.Artist, artist)
		}
		if artists := names.GroupSingers(owners); len(artists) > 1 {
			res.Artists, res.Ambiguous = artists, true
		}
	}
	return res
}

// propagateRecordingFavorites 将收藏标记在“同一录音”的不同格式间共享。
// 预先为候选计算规范化歌名与版本并按桶索引，避免同名候选多时 O(N*F) 重复规范化分配。
func propagateRecordingFavorites(ms []Match) {
	type recKey struct {
		title    string
		versions string
	}
	type favEntry struct {
		artist     string
		durationMS int64
	}
	keyOf := func(t store.TrackRow) (recKey, bool) {
		title := names.Norm(t.Title)
		if title == "" {
			return recKey{}, false
		}
		return recKey{
			title:    title,
			versions: strings.Join(names.Versions(t.Title+" "+t.Album), "\x00"),
		}, true
	}
	byKey := make(map[recKey][]favEntry)
	for _, m := range ms {
		if !m.Favorite {
			continue
		}
		if k, ok := keyOf(m.TrackRow); ok {
			byKey[k] = append(byKey[k], favEntry{artist: m.Artist, durationMS: m.DurationMS})
		}
	}
	if len(byKey) == 0 {
		return
	}
	for i := range ms {
		if ms[i].RecordingFavorite {
			continue
		}
		k, ok := keyOf(ms[i].TrackRow)
		if !ok {
			continue
		}
		for _, fav := range byKey[k] {
			if names.SameArtist(ms[i].Artist, fav.artist) && sameLength(ms[i].DurationMS, fav.durationMS) {
				ms[i].RecordingFavorite = true
				break
			}
		}
	}
}

// groupArtists merges credits that share a name ("周杰伦" and "周杰伦/费玉清", or "邓紫棋" and
// "G.E.M.邓紫棋" are one singer's song) and reports whether more than one group is left.
func groupArtists(ms []Match) ([]string, bool) {
	credits := make([]string, len(ms))
	for i, m := range ms {
		credits[i] = m.Artist
	}
	artists := names.GroupSingers(credits)
	return artists, len(artists) > 1
}

// Split tries to read text as artist and title in either order, with or without a space
// ("周杰伦晴天", "晴天 周杰伦"), and returns the first reading the library confirms.
func (l *Library) Split(text, request string) (Result, string, string) {
	return l.SplitWithPrefs(text, request, l.FormatPrefs())
}

// SplitWithPrefs 按指定的点歌格式顺序尝试拆分歌手与歌名并检索。
func (l *Library) SplitWithPrefs(text, request string, prefs FormatPrefs) (Result, string, string) {
	l.mu.RLock()
	x := l.idx
	l.mu.RUnlock()
	try := func(artist, title string) (Result, bool) {
		if !x.hasArtistForSong(artist) {
			return Result{}, false
		}
		r := x.songWithPrefs(title, artist, request, prefs)
		return r, len(r.Matches) > 0
	}
	if f := strings.Fields(text); len(f) > 1 {
		for i := 1; i < len(f); i++ {
			a, b := strings.Join(f[:i], " "), strings.Join(f[i:], " ")
			if r, ok := try(a, b); ok {
				return r, b, a
			}
			if r, ok := try(b, a); ok {
				return r, a, b
			}
		}
	}
	rs := []rune(strings.ReplaceAll(text, " ", ""))
	for i := len(rs) - 1; i > 0; i-- {
		a, b := string(rs[:i]), string(rs[i:])
		if len([]rune(a)) >= 2 {
			if r, ok := try(a, b); ok {
				return r, b, a
			}
		}
		if len([]rune(b)) >= 2 {
			if r, ok := try(b, a); ok {
				return r, a, b
			}
		}
	}
	return Result{}, "", ""
}

// Artist returns one random song by an artist, plus how many there are.
func (l *Library) Artist(name string) (Match, int) {
	l.mu.RLock()
	x := l.idx
	l.mu.RUnlock()
	return x.pick(x.artist(name))
}

// artist is an artist's songs, with those titled "A - B" where either half is the name.
// 优先返回精确索引与高信任中文简称的合并曲目；两者皆空时，才允许低信任拉丁简称在无多歌手歧义的前提下兜底。
func (x *index) artist(name string) []int {
	trimmed := strings.TrimSpace(name)
	n := names.Norm(trimmed)
	if n == "" {
		return nil
	}
	ids := x.artistExactOrHan(n)
	// 说全称（"G.E.M.邓紫棋"、"陈奕迅 (Eason Chan)"）和说中文名（"邓紫棋"）要得到同一批歌，
	// 所以全称有歌时也按中文名再查一遍。合唱署名例外：它有自己的歌时不拆成各人的歌。
	credits := 0
	for range names.ArtistCredits(trimmed) {
		credits++
	}
	if len(ids) == 0 || credits == 1 {
		ids = x.withHanNames(ids, trimmed, n)
	}
	if len(ids) > 0 {
		return ids
	}
	// 拉丁简称仅在精确与中文简称均无结果、且全部曲目归属同一主歌手时才兜底，防止撞名乱播。
	if latin := x.byArtistLatin[n]; len(latin) > 0 && x.oneSinger(latin, n) {
		return latin
	}
	return nil
}

// withHanNames 给 ids 补上按 name 的各个中文名查到的歌；头衔不同的（"MC小鱼" 与 "DJ小鱼"）不算。
func (x *index) withHanNames(ids []int, name, n string) []int {
	var seen map[int]bool
	out := ids
	for _, h := range names.ArtistHanNames(name) {
		if h == n || x.hanClash[h] {
			continue
		}
		loose := x.loose[h]
		for _, i := range x.artistExactOrHan(h) {
			if seen == nil {
				out = slices.Clone(ids) // ids 可能就是索引里的切片
				seen = make(map[int]bool, len(ids))
				for _, j := range ids {
					seen[j] = true
				}
			}
			if !seen[i] && (names.SameArtist(x.rows[i].Artist, name) || slices.Contains(loose, i)) {
				seen[i] = true
				out = append(out, i)
			}
		}
	}
	return out
}

func (x *index) artistExactOrHan(n string) []int {
	exact, loose, han := x.byArtist[n], x.loose[n], x.byArtistHan[n]
	if x.hanClash[n] {
		han = nil
	}
	if len(loose) == 0 && len(han) == 0 {
		return exact
	}
	if len(exact) == 0 && len(loose) == 0 {
		return han
	}
	out := make([]int, 0, len(exact)+len(loose)+len(han))
	seen := make(map[int]bool, len(exact)+len(loose)+len(han))
	for _, list := range [][]int{exact, loose, han} {
		for _, i := range list {
			if !seen[i] {
				seen[i] = true
				out = append(out, i)
			}
		}
	}
	return out
}

// hasArtistForSong 报告曲库中是否存在该歌手（含拉丁简称和分属几人的中文简称）；供带歌名交叉验证的场景使用。
func (x *index) hasArtistForSong(name string) bool {
	if len(x.artist(name)) > 0 {
		return true
	}
	n := names.Norm(strings.TrimSpace(name))
	return n != "" && len(x.byArtistLatin[n])+len(x.byArtistHan[n]) > 0
}

// oneSinger 报告这些歌里简称为 n 的是不是同一位歌手；一起唱过的嘉宾不算数。
func (x *index) oneSinger(ids []int, n string) bool {
	seen := map[string]bool{}
	var owners []string
	for _, i := range ids {
		if a := x.rows[i].Artist; !seen[a] {
			seen[a] = true
			owners = append(owners, names.AliasOwner(a, n))
		}
	}
	return len(names.GroupSingers(owners)) == 1
}

// Random returns any song.
func (l *Library) Random() (Match, int) {
	x := l.index()
	return x.pick(l.randomMusic(x))
}

// pick prefers ordinary songs: 1–12 minutes, no karaoke versions, easily decoded.
func (x *index) pick(ids []int) (Match, int) {
	if len(ids) == 0 {
		return Match{}, 0
	}
	good := x.ordinary(ids)
	return Match{TrackRow: x.rows[good[rand.IntN(len(good))]]}, len(ids)
}

// ordinary keeps ordinary songs, or all if there are none.
func (x *index) ordinary(ids []int) []int {
	var good []int
	for _, i := range ids {
		t := x.rows[i]
		if (t.DurationMS == 0 || t.DurationMS > 60_000 && t.DurationMS < 720_000) && names.VersionPenalty(t.Title, "") == 0 && formatRank(t) < 4 {
			good = append(good, i)
		}
	}
	if len(good) == 0 {
		good = ids
	}
	return good
}

// Find is the free-text search of the management page.
func (l *Library) Find(q string, limit int) []Match {
	l.mu.RLock()
	x := l.idx
	l.mu.RUnlock()
	var terms []string
	for _, f := range strings.Fields(q) {
		if n := names.Norm(f); n != "" {
			terms = append(terms, n)
		}
	}
	out := []Match{}
	if len(terms) == 0 {
		return out
	}
	for i, t := range x.rows {
		hay := x.hay[i]
		ok, score := true, formatRank(t)
		for _, term := range terms {
			if !strings.Contains(hay, term) {
				ok = false
				break
			}
			if names.Norm(t.Title) != term && names.Norm(t.Artist) != term {
				score += 10
			}
		}
		if ok {
			out = append(out, Match{TrackRow: t, Score: score})
		}
	}
	if len(out) == 0 {
		// Nothing fits as typed: what was meant may differ by one misheard character, as the
		// spoken lookups already allow. A singer's name, or a title long enough to go by alone.
		out = x.nearTerms(strings.Join(terms, ""))
	}
	return out[:min(limit, len(out))]
}

// Count is how many songs carry any of the credited artists.
func (l *Library) Count(artist string) int {
	l.mu.RLock()
	x := l.idx
	l.mu.RUnlock()
	n := 0
	for credit := range names.ArtistCredits(artist) {
		n = max(n, len(x.artist(credit)))
		// 括号里外的名字各查一次："陈奕迅 (Eason Chan)" 也算陈奕迅的歌。
		for _, a := range names.Artists(credit) {
			n = max(n, len(x.byArtist[a])+len(x.loose[a]))
		}
	}
	return n
}

// withoutArtist is the song's name in a title that also carries its singer, "歌手 - 歌名" or
// "歌名 - 歌手", as some tags have it; "" when the title is not one of those.
func withoutArtist(title, artist string) string {
	a, b, ok := strings.Cut(title, " - ")
	if !ok || strings.TrimSpace(artist) == "" {
		return ""
	}
	a, b = strings.TrimSpace(a), strings.TrimSpace(b)
	switch {
	case a == "" || b == "":
		return ""
	case names.ArtistMatch(a, artist):
		return b
	case names.ArtistMatch(b, artist):
		return a
	}
	return ""
}

// halves splits the title of a song with no artist at " - ": not "歌名 - Live" and the like, nor
// "01 - 歌名".
func halves(t store.TrackRow) (a, b string, ok bool) {
	if strings.TrimSpace(t.Artist) != "" {
		return "", "", false
	}
	a, b, ok = strings.Cut(t.Title, " - ")
	a, b = strings.TrimSpace(a), strings.TrimSpace(b)
	if !ok || a == "" || b == "" || len(names.Versions(b)) > 0 || strings.Trim(a, "0123456789") == "" {
		return "", "", false
	}
	return a, b, true
}

// credited reads a song's singer and name where they are not where they belong: a title that
// repeats its artist, a title of halves with no artist where the half the tags credit
// elsewhere is the singer, or a file named "歌名 - 歌手". When it cannot tell, it leaves the row.
func credited(t store.TrackRow, singers map[string]bool) (artist, title string, ok bool) {
	if bare := withoutArtist(t.Title, t.Artist); bare != "" {
		return t.Artist, bare, true
	}
	known := func(s string) bool {
		for _, n := range names.Artists(s) {
			if singers[n] {
				return true
			}
		}
		return false
	}
	if !t.Tagged {
		// Named "歌名 - 歌手" against the usual "歌手 - 歌名".
		if t.Artist != "" && known(t.Title) && !known(t.Artist) {
			return t.Title, t.Artist, true
		}
		return "", "", false
	}
	a, b, ok := halves(t)
	if !ok {
		return "", "", false
	}
	switch ka, kb := known(a), known(b); {
	case ka && !kb:
		return a, b, true
	case kb && !ka:
		return b, a, true
	}
	return "", "", false
}

// FindNamed lists the artists and albums whose names hold every word of q, so the search
// page can show all of them rather than those that happen to sit among the first songs.
// Artists with more songs come first; albums keep the newest first.
func (l *Library) FindNamed(q string, limit int) (artists []Artist, albums []Album) {
	x := l.index()
	var terms []string
	for _, f := range strings.Fields(q) {
		if n := names.Norm(f); n != "" {
			terms = append(terms, n)
		}
	}
	artists, albums = []Artist{}, []Album{}
	if len(terms) == 0 {
		return
	}
	holds := func(name string) bool {
		n := names.Norm(name)
		for _, t := range terms {
			if !strings.Contains(n, t) {
				return false
			}
		}
		return n != ""
	}
	for _, a := range x.artists {
		if len(artists) < limit && holds(a.Name) {
			artists = append(artists, a)
		}
	}
	// 专辑名对上的排前面；只是歌手对上的（搜歌手名时列出他的专辑）排后面。
	var byArtist []Album
	for _, a := range x.albums {
		switch {
		case holds(a.Name):
			albums = append(albums, a)
		case holds(a.Name + " " + a.Artist):
			byArtist = append(byArtist, a)
		}
	}
	albums = append(albums, byArtist...)
	return artists, albums[:min(limit, len(albums))]
}
