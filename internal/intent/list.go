package intent

import (
	"regexp"
	"strings"
)

// What a list request means, in Control.
const (
	ListFavorites = "favorites"
	ListPlaylist  = "playlist" // Title is its name; "" when none was said
	ListAlbum     = "album"    // Title is its name, Artist whose; no Title: the one the song is from
	// A chart: Title is its name ("热歌榜"), Artist the platform (netease | kuwo | kugou | qq; ""
	// when none was said). ListChartMine plays only the songs of it the library has.
	ListChart     = "chart"
	ListChartMine = "chart_mine"
	// A 网易云 playlist copied here: Title is its name. ListNeteaseLiked: 我喜欢的音乐.
	ListNetease      = "netease"
	ListNeteaseLiked = "netease_liked"
)

// What a favourite request means, in Control, when it is about a playlist: Title names it.
const (
	ListAdd    = "list_add"
	ListRemove = "list_remove"
	ListNew    = "list_new"     // make an empty playlist
	ListNewAdd = "list_new_add" // make one and put the song on in it
)

// Verbs that only make a request of a list: "听我的收藏" is one, "听海" is not.
var listVerbs = []string{"循环播放", "连续播放", "顺序播放", "开始播放", "打开", "听听", "听一下", "听"}

const (
	listOwner = `^(?:一下)?(?:飞牛音乐|飞牛)?(?:里面|里|中)?的?(?:我的|我)?`
	listSongs = `(?:里面|里|中)?的?(?:所有|全部)?(?:歌曲|歌|音乐|单曲)?`
)

var (
	favoritesRe = regexp.MustCompile(listOwner + `(?:所有|全部)?的?(?:收藏(?:过的|夹|列表|歌单)?` + listSongs + `|(?:喜欢|红心)的?(?:歌曲|歌单|歌|音乐))$`)
	namedRe     = regexp.MustCompile(listOwner + `(?:名字叫|名叫|名为|叫做|叫)?(.*?)(?:的|这个|那个)?歌单` + listSongs + `$`)
	thisAlbumRe = regexp.MustCompile(`^(?:一下)?(?:这首歌|这首|这歌|当前歌曲|现在这首歌|现在这首)?(?:所在|所属)?的?(?:这张|这个|整张|当前|当前这张|本张)?(?:完整|全部|整张)?专辑(?:里面|里|中)?的?(?:所有|全部)?(?:歌曲|歌)?$`)
	albumRe     = regexp.MustCompile(`^(?:一下)?(?:整张|一张|整个|全部)?(.+?)(?:的)?(?:这张|那张|整张|这个)?专辑` + listSongs + `$`)
	albumsRe    = regexp.MustCompile(`^(?:一下)?(?:(.+?)的)?(?:这张|那张|整张)?专辑(?:名字叫|名叫|名为|叫做|叫|里的|里)?(.+)$`)
	afterRe     = regexp.MustCompile(listOwner + `歌单(?:名字叫|名叫|名为|叫做|叫)?(.+)$`)

	platformWord = `(网易云音乐|网易云|网易|酷我音乐|酷我|酷狗音乐|酷狗|QQ音乐|qq音乐|QQ|qq|扣扣音乐|扣扣)`
	chartRe      = regexp.MustCompile(`^(?:一下)?` + platformWord + `?(?:上|里)?的?(热歌|新歌|飙升|原创|畅销|TOP500|top500|TOP五百|top五百|网络红歌|网络热歌|红歌|流行指数|流行|巅峰)?榜(?:单)?(?:里面|里|中|上)?的?(我有的|我曲库有的|我曲库里有的|曲库里?有的|我的曲库里?有的)?(?:所有|全部)?(?:歌曲|歌|音乐)?$`)
	neteaseOwn   = `^(?:一下)?(?:我的?)?(?:网易云音乐|网易云|网易)(?:上|里面|里)?的?(?:我的?)?`
	likedRe      = regexp.MustCompile(neteaseOwn + `(?:(?:我)?喜欢的?(?:音乐|歌曲|歌)|红心(?:歌曲|歌)?)$`)
	neteaseRe    = regexp.MustCompile(neteaseOwn + `(?:名字叫|名叫|名为|叫做|叫)?(.*?)(?:的|这个|那个)?歌单` + listSongs + `$`)
)

// platforms are what people call the chart platforms.
var platforms = map[string]string{"网易云音乐": "netease", "网易云": "netease", "网易": "netease", "酷我音乐": "kuwo", "酷我": "kuwo",
	"酷狗音乐": "kugou", "酷狗": "kugou", "QQ音乐": "qq", "qq音乐": "qq", "QQ": "qq", "qq": "qq", "扣扣音乐": "qq", "扣扣": "qq"}

// chart recognises "热歌榜", "酷狗飙升榜", "QQ新歌榜", "热歌榜里我有的", and 网易云 playlists:
// "网易云的跑步歌单", "我网易云喜欢的歌".
func chart(body string) (Intent, bool) {
	tight := strings.ReplaceAll(body, " ", "")
	for _, t := range []string{"TOP500", "top500", "TOP五百", "top五百"} {
		if i := strings.Index(tight, t); i >= 0 && !strings.HasPrefix(tight[i+len(t):], "榜") {
			tight = tight[:i+len(t)] + "榜" + tight[i+len(t):] // "酷狗TOP500" is a chart without saying 榜
		}
	}
	if m := chartRe.FindStringSubmatch(tight); m != nil && (m[2] != "" || m[3] != "" || m[1] != "") {
		in := Intent{Kind: KindList, Control: ListChart, Title: m[2] + "榜", Artist: platforms[m[1]]}
		if m[2] == "" || m[2] == "巅峰" {
			in.Title = "热歌榜" // "榜单里我有的", "酷狗榜": the chart everyone has
		}
		if m[3] != "" {
			in.Control = ListChartMine
		}
		return in, true
	}
	if likedRe.MatchString(tight) {
		return Intent{Kind: KindList, Control: ListNeteaseLiked}, true
	}
	if m := neteaseRe.FindStringSubmatch(tight); m != nil {
		return Intent{Kind: KindList, Control: ListNetease, Title: m[1]}, true
	}
	return Intent{}, false
}

// list recognises "播放我的收藏", "播放测试歌单", "随机播放歌单测试".
func list(q string) (Intent, bool) {
	body, ok := "", false
	for _, v := range listVerbs {
		if body, ok = strings.CutPrefix(q, v); ok {
			break
		}
	}
	if !ok {
		if body, ok = stripVerb(q); !ok {
			return Intent{}, false
		}
	}
	body = strings.TrimSpace(body)
	for _, p := range []string{"随机播放", "播放", "随机"} {
		body = strings.TrimPrefix(body, p)
	}
	tight := strings.ReplaceAll(body, " ", "")
	if in, ok := chart(body); ok {
		return in, true
	}
	if favoritesRe.MatchString(tight) {
		return Intent{Kind: KindList, Control: ListFavorites}, true
	}
	for _, re := range []*regexp.Regexp{namedRe, afterRe} {
		if m := re.FindStringSubmatch(body); m != nil {
			return Intent{Kind: KindList, Control: ListPlaylist, Title: strings.TrimSpace(m[1])}, true
		}
	}
	return album(body)
}

// album recognises "播放专辑范特西", "播放周杰伦的范特西专辑", "播放这张专辑". "周杰伦的专辑" is about
// a singer as far as words tell; the library knows better (routing).
func album(body string) (Intent, bool) {
	tight := strings.ReplaceAll(body, " ", "")
	if thisAlbumRe.MatchString(tight) {
		return Intent{Kind: KindList, Control: ListAlbum, Follow: true}, true
	}
	if strings.HasSuffix(tight, "的专辑") && strings.Count(tight, "的") == 1 {
		return Intent{}, false
	}
	whose, name := "", ""
	if m := albumsRe.FindStringSubmatch(body); m != nil && !albumTail(m[2]) {
		whose, name = m[1], m[2]
	} else if m := albumRe.FindStringSubmatch(body); m != nil {
		name = m[1]
		if a, t, ok := strings.Cut(name, "的"); ok && a != "" && t != "" {
			whose, name = a, t
		}
	}
	if name = cleanName(name); name == "" {
		return Intent{}, false
	}
	return Intent{Kind: KindList, Control: ListAlbum, Title: name, Artist: cleanName(whose)}, true
}

// albumTail reports words after 专辑 that name no album.
func albumTail(s string) bool {
	s = strings.TrimSpace(s)
	for _, p := range []string{"里面", "里", "中", "的", "所有", "全部"} {
		s = strings.TrimPrefix(s, p)
	}
	switch s {
	case "", "歌", "歌曲", "音乐", "单曲":
		return true
	}
	return false
}

var (
	theSong    = `(?:这首歌曲|这首歌|这首|这个歌|这歌|当前歌曲|当前这首歌|当前这首|现在这首歌|现在这首|正在放的歌|正在播放的歌|正在放的这首歌|它)`
	putIn      = `(?:添加到|添加进|添加入|加入到|加入|加到|加进|放入|放进|放到|存到|存进|存入|收藏到|收藏进|收进|收到)`
	listEnd    = `歌单(?:里面|里|中)?去?$`
	addRe      = regexp.MustCompile(`^` + theSong + `?` + putIn + `(.*?)` + listEnd)
	addAfterRe = regexp.MustCompile(`^` + theSong + `?` + putIn + `歌单(.+?)(?:里面|里|中)?去?$`)
	addHereRe  = regexp.MustCompile(`^(?:在|往|向)?(.*?)歌单(?:里面|里|中)?(?:添加|加入|加上|放入|加)` + theSong + `$`)
	outRe      = regexp.MustCompile(`^` + theSong + `?(?:从|在)(.*?)歌单(?:里面|里|中)?(?:把|将)?` + theSong + `?(?:删除|删掉|删了|移除|移出|去掉|拿掉)` + theSong + `?$`)
	outOfRe    = regexp.MustCompile(`^` + theSong + `?(?:移出|移除出)(.*?)歌单$`)
)

var (
	newVerb  = `(?:新建|创建|新增|建立|建(?:一个|一张|个))`
	newRe    = regexp.MustCompile(`^` + newVerb + `(?:一个|一张|个)?(?:新的?)?(?:歌单(?:叫做|叫|名叫|名为)?(.+?)|(?:叫做|叫|名叫|名为)(.+?)的?歌单|(.+?)歌单)$`)
	newAddRe = regexp.MustCompile(`^(.+?)[，,、。 ]*(?:然后|再)?(?:把|将)?` + theSong + `?(?:加进去|加进来|放进去|放进来|加到里面|放到里面|加入进去|加上)$`)
)

// create recognises "新建歌单跑步" and "新建歌单跑步，把这首加进去". Nothing else makes one.
func create(q string) (Intent, bool) {
	in := Intent{Kind: KindFavorite, Control: ListNew}
	if m := newAddRe.FindStringSubmatch(q); m != nil {
		q, in.Control, in.Follow = m[1], ListNewAdd, true
	}
	m := newRe.FindStringSubmatch(strings.TrimRight(q, "，,、。 "))
	if m == nil {
		return Intent{}, false
	}
	name := strings.TrimSpace(m[1] + m[2] + m[3])
	name = strings.TrimSuffix(strings.TrimPrefix(name, "“"), "”")
	if name == "" || name == "的" {
		return Intent{}, false
	}
	in.Title = name
	return in, true
}

// put recognises "把这首歌加入测试歌单" and its opposite. q is as favorite trims it.
func put(q string) (Intent, bool) {
	if in, ok := create(q); ok {
		return in, true
	}
	for i, re := range []*regexp.Regexp{addRe, addAfterRe, addHereRe, outRe, outOfRe} {
		m := re.FindStringSubmatch(q)
		if m == nil {
			continue
		}
		name := m[1]
		for _, p := range []string{"飞牛音乐的", "飞牛的", "我的", "名字叫", "名叫", "名为", "叫做", "叫"} {
			name = strings.TrimPrefix(name, p)
		}
		for _, s := range []string{"的", "这个", "那个"} {
			name = strings.TrimSuffix(name, s)
		}
		in := Intent{Kind: KindFavorite, Control: ListAdd, Title: name, Follow: true}
		if i > 2 {
			in.Control = ListRemove
		}
		if name == "收藏" || name == "喜欢" {
			in.Title, in.Control = "", strings.TrimPrefix(in.Control, "list_")
		}
		return in, true
	}
	return Intent{}, false
}
