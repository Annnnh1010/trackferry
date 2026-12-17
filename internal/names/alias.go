package names

import (
	"slices"
	"strings"
	"unicode"

	"golang.org/x/text/width"
)

// AliasKind 标识从单个歌手署名派生出的简称所属语言侧。
// 中文侧碰撞率极低，可用于同人判断与容错；拉丁侧碰撞风险高，仅用于受限兜底与歌名交叉验证。
type AliasKind uint8

const (
	AliasHan   AliasKind = iota + 1 // 中文简称（高信任，如 G.E.M.邓紫棋 → 邓紫棋）
	AliasLatin                      // 拉丁简称（低信任，如 G.E.M.邓紫棋 → gem、Eric周兴哲 → eric）
)

// ArtistAlias 表示从单个歌手署名派生出的规范化简称。
type ArtistAlias struct {
	Name string
	Kind AliasKind
}

// MatchTier 表示歌手匹配的置信层级，数值越大越精确。
type MatchTier uint8

const (
	MatchNone       MatchTier = iota
	MatchLatinAlias           // 拉丁简称命中（低信任）
	MatchHanAlias             // 中文简称命中（高信任）
	MatchExact                // 精确命中（全称/多歌手/括号）
)

// genericHanAliases 过滤单独成段时不具备歌手区分度的中文泛称。
var genericHanAliases = map[string]bool{
	"先生": true, "小姐": true, "女士": true, "老师": true,
	"乐队": true, "乐团": true, "合唱团": true, "组合": true,
	"女团": true, "男团": true, "歌手": true, "主播": true, "合唱": true,
	"儿歌": true, "童谣": true, "歌曲": true, "专辑": true, "精选": true, "电台": true, "频道": true,
	"男声": true, "女声": true, "童声": true,
	"翻唱": true, "原唱": true, "伴奏": true, "纯音乐": true,
	"群星": true, "音乐": true, "官方": true, "工作室": true, "唱片": true,
	"兄妹": true, "兄弟": true, "姐妹": true, "版本": true, "现场": true, "合集": true,
}

// genericLatinAliases 过滤单独成段时极易碰撞的拉丁头衔、角色与版本词。
var genericLatinAliases = map[string]bool{
	"mc": true, "dj": true, "lil": true, "big": true,
	"mr": true, "mrs": true, "ms": true, "dr": true, "miss": true, "sir": true, "the": true,
	"feat": true, "ft": true, "vs": true, "featuring": true, "prod": true,
	"official": true, "music": true, "band": true, "group": true,
	"live": true, "remix": true, "cover": true, "demo": true, "version": true,
}

// ArtistAliases 从歌手署名中提取派生简称（不含与原单人署名完全相同的键）。
// 只拆两种明确结构：
// 1. 严格两端的中英混排（如 "G.E.M.邓紫棋"、"万妮达Vinida Weng"、"Eric周兴哲"）；
// 2. 连字符连接的两段纯中文双艺名（如 "小鬼-王琳凯"）。
func ArtistAliases(credit string) []ArtistAlias {
	var out []ArtistAlias
	add := func(a ArtistAlias) {
		if a.Name == "" {
			return
		}
		for _, prev := range out {
			if prev.Name == a.Name && prev.Kind == a.Kind {
				return
			}
		}
		out = append(out, a)
	}
	for p := range ArtistCredits(credit) {
		full := Norm(p)
		if full == "" {
			continue
		}
		target := p
		if plain, extra := SplitTitle(p); extra != "" {
			target = plain
		}
		for _, a := range splitCreditAliases(target, full) {
			add(a)
		}
	}
	return out
}

func splitCreditAliases(raw, fullNorm string) []ArtistAlias {
	s := strings.TrimSpace(width.Narrow.String(raw))
	if s == "" {
		return nil
	}
	if aliases := splitBipartiteScript(s, fullNorm); len(aliases) > 0 {
		return aliases
	}
	return splitHyphenHan(s, fullNorm)
}

// splitBipartiteScript 仅在署名严格由一段纯汉字与一段含拉丁字母的部分组成（交替恰好一次）时拆分。
func splitBipartiteScript(s, fullNorm string) []ArtistAlias {
	type segKind uint8
	const (
		segNone segKind = iota
		segHan
		segLatin
	)
	var (
		order        []segKind
		cur          segKind
		hanBuf       strings.Builder
		latinBuf     strings.Builder
		pendingDigit strings.Builder
		hanCount     int
		latinLetters int
	)
	flushDigitsToLatin := func() {
		if pendingDigit.Len() > 0 {
			latinBuf.WriteString(pendingDigit.String())
			pendingDigit.Reset()
		}
	}
	for _, r := range s {
		switch {
		case unicode.Is(unicode.Han, r):
			if cur != segHan {
				if cur == segLatin {
					flushDigitsToLatin()
				} else if pendingDigit.Len() > 0 {
					// 数字紧挨在中文段开头（如 "24小时ABC"），不算纯中文艺名。
					return nil
				}
				cur = segHan
				order = append(order, segHan)
				if len(order) > 2 {
					return nil
				}
			} else if pendingDigit.Len() > 0 {
				// 中文段内部夹杂数字（如 "周1杰伦ABC"），不拆。
				return nil
			}
			hanBuf.WriteRune(r)
			hanCount++
		case unicode.Is(unicode.Latin, r):
			if cur != segLatin {
				cur = segLatin
				order = append(order, segLatin)
				if len(order) > 2 {
					return nil
				}
			}
			flushDigitsToLatin()
			latinBuf.WriteRune(r)
			latinLetters++
		case unicode.IsDigit(r):
			if cur == segLatin {
				latinBuf.WriteRune(r)
			} else {
				pendingDigit.WriteRune(r)
			}
		case unicode.IsLetter(r):
			// 含日文假名、韩文等其他文字时不做中英切分。
			return nil
		}
	}
	if cur == segLatin {
		flushDigitsToLatin()
	}
	if len(order) != 2 || hanCount == 0 || latinLetters == 0 {
		return nil
	}
	var out []ArtistAlias
	if han := Norm(hanBuf.String()); validHanAlias(han, fullNorm) {
		out = append(out, ArtistAlias{Name: han, Kind: AliasHan})
	}
	if latin := Norm(latinBuf.String()); latinLetters >= 3 && latin != "" && latin != fullNorm && !genericLatinAliases[latin] {
		out = append(out, ArtistAlias{Name: latin, Kind: AliasLatin})
	}
	return out
}

// splitHyphenHan 拆分用连字符连接的两段纯中文艺名（如 "小鬼-王琳凯"）。
func splitHyphenHan(s, fullNorm string) []ArtistAlias {
	parts := strings.FieldsFunc(s, func(r rune) bool {
		return r == '-' || r == '—' || r == '–'
	})
	if len(parts) != 2 {
		return nil
	}
	var out []ArtistAlias
	for _, p := range parts {
		n := Norm(p)
		if !validHanAlias(n, fullNorm) {
			return nil
		}
		out = append(out, ArtistAlias{Name: n, Kind: AliasHan})
	}
	return out
}

func validHanAlias(norm, fullNorm string) bool {
	if norm == "" || norm == fullNorm || genericHanAliases[norm] {
		return false
	}
	return isPureHanAtLeast(norm, 2)
}

func isPureHanAtLeast(s string, minRunes int) bool {
	n := 0
	for _, r := range s {
		if !unicode.Is(unicode.Han, r) {
			return false
		}
		n++
	}
	return n >= minRunes
}

// hanKey 是跨写法判断同人用的中文键；title 是它前后的头衔（"MC小鱼" 的 mc），没有则为空。
type hanKey struct {
	name, title string
}

// sharesHanKey 报告两边是否有同一个中文名。头衔都写明却不同的（"MC小鱼" 与 "DJ小鱼"）是两个人。
func sharesHanKey(a, b []hanKey) bool {
	for _, x := range a {
		for _, y := range b {
			if x.name == y.name && (x.title == y.title || x.title == "" || y.title == "") {
				return true
			}
		}
	}
	return false
}

// creditTitle 返回单个署名里夹带的拉丁头衔（mc、dj 这类），没有则为空。
func creditTitle(credit string) string {
	latin := Norm(strings.Map(func(r rune) rune {
		if unicode.Is(unicode.Han, r) {
			return -1
		}
		return r
	}, credit))
	if genericLatinAliases[latin] {
		return latin
	}
	return ""
}

// artistHanKeys 返回可用于跨写法同人判断的中文键集合（纯中文精确名 + 中文简称）。
func artistHanKeys(credit string, exact []string) []hanKey {
	var out []hanKey
	add := func(name, title string) {
		if k := (hanKey{name, title}); name != "" && !slices.Contains(out, k) {
			out = append(out, k)
		}
	}
	for _, x := range exact {
		if !genericHanAliases[x] && isPureHanAtLeast(x, 2) {
			add(x, "")
		}
	}
	for p := range ArtistCredits(credit) {
		for _, a := range ArtistAliases(p) {
			if a.Kind == AliasHan {
				add(a.Name, creditTitle(p))
			}
		}
	}
	return out
}

// ArtistHanAliases 返回歌手署名中派生出的全部高信任中文简称（去重）。
func ArtistHanAliases(credit string) []string {
	var out []string
	for _, a := range ArtistAliases(credit) {
		if a.Kind == AliasHan && !slices.Contains(out, a.Name) {
			out = append(out, a.Name)
		}
	}
	return out
}

// ArtistHanNames 返回署名可用来回查的全部中文名：纯中文的原名（含括号里外）与派生简称（去重）。
func ArtistHanNames(credit string) []string {
	var out []string
	for _, k := range artistHanKeys(credit, Artists(credit)) {
		if !slices.Contains(out, k.name) {
			out = append(out, k.name)
		}
	}
	return out
}

// ArtistMatchExact 报告 credit 是否按原有精确规则（全称、多歌手切分、括号）匹配 want。
func ArtistMatchExact(credit, want string) bool {
	w := Norm(want)
	if w == "" {
		return false
	}
	if Norm(credit) == w {
		return true
	}
	for _, a := range Artists(credit) {
		if a == w {
			return true
		}
	}
	return false
}

// ArtistMatchTier 返回 credit 与 want 的歌手匹配置信层级。
func ArtistMatchTier(credit, want string) MatchTier {
	w := Norm(want)
	if w == "" {
		return MatchNone
	}
	if ArtistMatchExact(credit, want) {
		return MatchExact
	}
	best := MatchNone
	for _, a := range ArtistAliases(credit) {
		if a.Name != w {
			continue
		}
		if a.Kind == AliasHan {
			return MatchHanAlias
		}
		if best < MatchLatinAlias {
			best = MatchLatinAlias
		}
	}
	if best != MatchNone {
		return best
	}
	// 反向仅允许通过高信任中文简称匹配（如 want="G.E.M.邓紫棋", credit="邓紫棋"），
	// 绝不经由拉丁简称反配，避免 "Eric周兴哲" 误配 "Eric Clapton"。
	wantHan := artistHanKeys(want, nil)
	if len(wantHan) == 0 {
		return MatchNone
	}
	if sharesHanKey(wantHan, artistHanKeys(credit, Artists(credit))) {
		return MatchHanAlias
	}
	return MatchNone
}
