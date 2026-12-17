package intent

import "testing"

func TestLists(t *testing.T) {
	fav := Intent{Kind: KindList, Control: ListFavorites}
	named := func(n string) Intent { return Intent{Kind: KindList, Control: ListPlaylist, Title: n} }
	alb := func(n, a string) Intent { return Intent{Kind: KindList, Control: ListAlbum, Title: n, Artist: a} }
	this := Intent{Kind: KindList, Control: ListAlbum, Follow: true}
	put := func(c, n string) Intent { return Intent{Kind: KindFavorite, Control: c, Title: n, Follow: true} }
	for q, want := range map[string]Intent{
		"播放我的收藏": fav, "随机播放我的收藏": fav, "播放飞牛音乐的收藏": fav, "小爱同学，我想听我收藏的歌": fav, "播放收藏夹": fav,
		"播放收藏里的歌": fav, "播放我喜欢的歌": fav, "放一下我的收藏吧": fav, "听我的收藏": fav, "播放所有收藏的歌曲": fav, "播放收藏歌单": fav,
		"播放飞牛音乐里的收藏": fav, "播放飞牛里我的收藏": fav,
		"播放测试歌单": named("测试"), "播放歌单测试": named("测试"), "随机播放测试歌单里的歌": named("测试"), "我想听我的测试歌单": named("测试"),
		"播放名叫测试的歌单": named("测试"), "听测试歌单": named("测试"), "播放我的歌单": named(""), "播放飞牛音乐的测试歌单": named("测试"),
		"播放测试这个歌单": named("测试"), "循环播放开车歌单": named("开车"), "播放睡前歌单": named("睡前"), "播放my list歌单": named("my list"),
		"把这首歌加入测试歌单": put(ListAdd, "测试"), "加入测试歌单": put(ListAdd, "测试"), "将这首歌添加到我的测试歌单里": put(ListAdd, "测试"),
		"把这首歌加入歌单测试": put(ListAdd, "测试"), "收藏到测试歌单": put(ListAdd, "测试"), "给测试歌单加这首歌": put(ListAdd, "测试"),
		"在测试歌单里加入这首歌": put(ListAdd, "测试"), "把这首歌加入歌单": put(ListAdd, ""), "帮我把这首歌放进测试的歌单": put(ListAdd, "测试"),
		"从测试歌单里删掉这首歌": put(ListRemove, "测试"), "把这首歌从测试歌单移除": put(ListRemove, "测试"), "把这首歌移出测试歌单": put(ListRemove, "测试"),
		"收藏这首歌": put("add", ""), "把这首歌加入收藏": put("add", ""), "取消收藏": put("remove", ""), "加入我的收藏": put("add", ""),
		"播放范特西专辑": alb("范特西", ""), "播放专辑范特西": alb("范特西", ""), "我想听叶惠美这张专辑": alb("叶惠美", ""), "播放周杰伦的专辑范特西": alb("范特西", "周杰伦"),
		"播放周杰伦的范特西专辑": alb("范特西", "周杰伦"), "播放周杰伦的叶惠美这张专辑": alb("叶惠美", "周杰伦"), "播放范特西专辑里的所有歌": alb("范特西", ""), "听专辑七里香": alb("七里香", ""),
		"循环播放范特西专辑": alb("范特西", ""), "播放专辑名叫范特西": alb("范特西", ""),
		"播放这张专辑": this, "播放这首歌的专辑": this, "播放整张专辑": this, "放这首歌所在的专辑": this,
		"播放周杰伦的专辑": {Kind: KindArtist, Artist: "周杰伦"},
		"播放喜欢":     {Kind: KindSong, Title: "喜欢"}, "播放周杰伦的晴天": {Kind: KindSong, Title: "晴天", Artist: "周杰伦"}, "歌单有哪些": {}, "听海": {},
	} {
		if got := Parse(q); got != want {
			t.Errorf("%s: %+v", q, got)
		}
	}
}

func TestCharts(t *testing.T) {
	chart := func(c, name, platform string) Intent {
		return Intent{Kind: KindList, Control: c, Title: name, Artist: platform}
	}
	for q, want := range map[string]Intent{
		"放热歌榜": chart(ListChart, "热歌榜", ""), "播放酷狗飙升榜": chart(ListChart, "飙升榜", "kugou"), "放QQ新歌榜": chart(ListChart, "新歌榜", "qq"),
		"播放QQ音乐的流行指数榜": chart(ListChart, "流行指数榜", "qq"), "放网易云飙升榜": chart(ListChart, "飙升榜", "netease"),
		"放酷狗TOP500": chart(ListChart, "TOP500榜", "kugou"), "播放酷我热歌榜里的歌": chart(ListChart, "热歌榜", "kuwo"),
		"放热歌榜里我有的": chart(ListChartMine, "热歌榜", ""), "播放榜单里我有的歌": chart(ListChartMine, "热歌榜", ""),
		"播放酷狗飙升榜里曲库有的歌": chart(ListChartMine, "飙升榜", "kugou"),
		"播放网易云的跑步歌单":    {Kind: KindList, Control: ListNetease, Title: "跑步"}, "放我网易云喜欢的歌": {Kind: KindList, Control: ListNeteaseLiked},
		"播放网易云里我喜欢的音乐": {Kind: KindList, Control: ListNeteaseLiked},
		"播放热歌":         {Kind: KindSong, Title: "热歌"}, "放榜单": {Kind: KindSong, Title: "榜单"},
	} {
		if got := Parse(q); got != want {
			t.Errorf("%s = %+v, want %+v", q, got, want)
		}
	}
}
