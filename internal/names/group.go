package names

import "slices"

// GroupSingers 把属于同一位歌手的署名归到一组（"周杰伦" 与 "周杰伦/费玉清"、"邓紫棋" 与
// "G.E.M.邓紫棋"），每组给出最先出现的署名。头衔写明不同的（"DJ小鱼" 与 "MC小鱼"）始终分开，
// 中间有只写 "小鱼" 的也不连起来。每个署名只拆一次，按名字查组，几百位歌手也不会变慢。
func GroupSingers(credits []string) []string {
	type group struct {
		first  string
		titles map[string]string // 组里各中文名带的头衔
		into   int               // 并进了哪一组；没并过就是自己
	}
	var groups []group
	root := func(g int) int {
		for groups[g].into != g {
			g = groups[g].into
		}
		return g
	}
	clash := func(a, b map[string]string) bool {
		if len(a) > len(b) {
			a, b = b, a
		}
		for name, x := range a {
			if y := b[name]; x != "" && y != "" && x != y {
				return true
			}
		}
		return false
	}
	absorb := func(to, from map[string]string) {
		for name, x := range from {
			if to[name] == "" {
				to[name] = x
			}
		}
	}
	byName := map[string][]int{}
	seen := map[string]bool{}
	for _, c := range credits {
		if seen[c] {
			continue
		}
		seen[c] = true
		exact := Artists(c)
		if len(exact) == 0 {
			continue
		}
		keys := append(slices.Clone(exact), Norm(c))
		titles := map[string]string{}
		for _, k := range artistHanKeys(c, exact) {
			keys = append(keys, k.name)
			if k.title != "" && titles[k.name] == "" {
				titles[k.name] = k.title
			}
		}
		var found []int
		for _, k := range keys {
			for _, g := range byName[k] {
				if g = root(g); !slices.Contains(found, g) {
					found = append(found, g)
				}
			}
		}
		slices.Sort(found)
		at := -1
		for _, g := range found {
			switch {
			case at < 0:
				if !clash(groups[g].titles, titles) {
					at = g
					absorb(groups[g].titles, titles)
				}
			case !clash(groups[g].titles, groups[at].titles):
				absorb(groups[at].titles, groups[g].titles)
				groups[g].into = at
			}
		}
		if at < 0 {
			at = len(groups)
			groups = append(groups, group{first: c, titles: titles, into: at})
		}
		for _, k := range keys {
			if k != "" && !slices.ContainsFunc(byName[k], func(g int) bool { return root(g) == at }) {
				byName[k] = append(byName[k], at)
			}
		}
	}
	var out []string
	for i, g := range groups {
		if g.into == i {
			out = append(out, g.first)
		}
	}
	return out
}

// AliasOwner 返回署名里简称为 want 的那一位（"Eric甲某/嘉宾" 的 Eric 是 "Eric甲某"）；
// 不是靠简称对上的返回整个署名。判断是不是同一位歌手要看它，不能看合作的嘉宾。
func AliasOwner(credit, want string) string {
	w := Norm(want)
	for p := range ArtistCredits(credit) {
		if slices.ContainsFunc(ArtistAliases(p), func(a ArtistAlias) bool { return a.Name == w }) {
			return p
		}
	}
	return credit
}
