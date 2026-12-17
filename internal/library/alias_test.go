package library

import (
	"context"
	"slices"
	"testing"
)

func TestArtistAliasesLookupAndSafety(t *testing.T) {
	lib, _ := newLib(t, map[string][]byte{
		"a.flac": flac("句号", "G.E.M.邓紫棋", 230),
		"b.flac": flac("泡沫", "邓紫棋", 250),
		"c.flac": flac("25℃", "万妮达Vinida Weng", 200),
		"d.flac": flac("冬天又来临", "罗言RollFlash", 210),
		"e.flac": flac("身份", "何洁 / 苏醒AllenSu", 220),
		"f.flac": flac("无人知晓的我", "Eric周兴哲", 240),
		"g.flac": flac("小黄昏", "Eric周传雄", 235),
		"h.flac": flac("Moon", "Air", 205),
		"i.flac": flac("Moon", "艾热AIR", 215),
		"j.flac": flac("别叫我达芬奇", "小鬼-王琳凯", 195),
		"k.flac": flac("差不多先生", "MC热狗", 225),
		"l.flac": flac("老街", "MC光光", 225),
		"m.flac": flac("句号", "邓紫棋", 231), // 与 a.flac 同歌手不同写法
	})
	if err := lib.Scan(context.Background()); err != nil {
		t.Fatal(err)
	}

	// 1. 歌手页分组不受影响：混排歌手正常展示原始全称，不消失、不分裂。
	_, artists := lib.Groups()
	var artistNames []string
	for _, a := range artists {
		artistNames = append(artistNames, a.Name)
	}
	for _, want := range []string{"G.E.M.邓紫棋", "万妮达Vinida Weng", "罗言RollFlash", "Eric周兴哲"} {
		if !slices.Contains(artistNames, want) {
			t.Fatalf("歌手页缺少 %q: got %v", want, artistNames)
		}
	}
	for _, forbidden := range []string{"万妮达", "罗言", "周兴哲", "gem", "eric"} {
		if slices.Contains(artistNames, forbidden) {
			t.Fatalf("歌手页不该因简称多出重复卡片 %q: got %v", forbidden, artistNames)
		}
	}

	// 2. 中文简称点歌、无“的”字连读切分、同歌手多写法不误报同名歧义。
	if r := lib.Song("句号", "邓紫棋", "放邓紫棋的句号"); len(r.Matches) != 2 {
		t.Fatalf("邓紫棋-句号应合并两种写法: %+v", r.Matches)
	}
	if r := lib.Song("句号", "", "放句号"); r.Ambiguous {
		t.Fatalf("同一歌手的 G.E.M.邓紫棋 与 邓紫棋 不应判为多歌手歧义: %+v", r.Artists)
	}
	if r := lib.Song("25℃", "万妮达", ""); len(r.Matches) != 1 || r.Matches[0].Artist != "万妮达Vinida Weng" {
		t.Fatalf("万妮达-25℃: %+v", r.Matches)
	}
	if r := lib.Song("身份", "苏醒", ""); len(r.Matches) != 1 || r.Matches[0].Artist != "何洁 / 苏醒AllenSu" {
		t.Fatalf("苏醒-身份: %+v", r.Matches)
	}
	if r := lib.Song("别叫我达芬奇", "王琳凯", ""); len(r.Matches) != 1 || r.Matches[0].Artist != "小鬼-王琳凯" {
		t.Fatalf("王琳凯连字符艺名: %+v", r.Matches)
	}
	if r, title, artist := lib.Split("罗言冬天又来临", "放罗言冬天又来临"); len(r.Matches) != 1 || title != "冬天又来临" || artist != "罗言" {
		t.Fatalf("无空格切分罗言失败: %+v %q %q", r.Matches, title, artist)
	}

	// 3. 精确匹配永远优先，绝不被拉丁简称干扰（Air vs 艾热AIR）。
	if r := lib.Song("Moon", "Air", ""); len(r.Matches) != 1 || r.Matches[0].Artist != "Air" {
		t.Fatalf("精确 Air 不应混入 艾热AIR: %+v", r.Matches)
	}

	// 4. 纯点歌手：中文简称合并同人；拉丁简称仅在唯一主歌手时兜底，多歌手撞名拦截。
	if _, n := lib.Artist("邓紫棋"); n != 3 {
		t.Fatalf("邓紫棋应合并 G.E.M.邓紫棋 与 邓紫棋 共 3 首，got %d", n)
	}
	// 说全称和说中文名是同一批歌；括号写法也算。
	for _, name := range []string{"G.E.M.邓紫棋", "邓紫棋 (G.E.M.)"} {
		if _, n := lib.Artist(name); n != 3 || lib.Count(name) != 3 {
			t.Fatalf("%s 应与邓紫棋一样是 3 首，got %d / %d", name, n, lib.Count(name))
		}
	}
	if _, n := lib.Artist("MC热狗"); n != 1 {
		t.Fatalf("MC热狗 只有 1 首，got %d", n)
	}
	if _, n := lib.Artist("GEM"); n != 1 {
		t.Fatalf("唯一主歌手 GEM 应兜底命中 G.E.M.邓紫棋，got %d", n)
	}
	if _, n := lib.Artist("Eric"); n != 0 {
		t.Fatalf("Eric 同时命中周兴哲与周传雄，纯点歌手必须拒绝盲猜，got %d", n)
	}
	if _, n := lib.Artist("MC"); n != 0 {
		t.Fatalf("头衔词 MC 不应命中任何歌手，got %d", n)
	}
	// 但带歌名交叉验证时，Eric 仍可精准命中周兴哲。
	if r := lib.Song("无人知晓的我", "Eric", ""); len(r.Matches) != 1 || r.Matches[0].Artist != "Eric周兴哲" {
		t.Fatalf("带歌名交叉验证 Eric 应命中 Eric周兴哲: %+v", r.Matches)
	}
	if r, _, _ := lib.Split("Eric无人知晓的我", ""); len(r.Matches) != 1 || r.Matches[0].Artist != "Eric周兴哲" {
		t.Fatalf("Split 带歌名交叉验证 Eric 应命中 Eric周兴哲: %+v", r.Matches)
	}

	// 5. 中文简称 + 差一字容错联动。
	if r := lib.Near("无人知晓的我", "周星哲", ""); len(r.Matches) != 1 || r.Matches[0].Artist != "Eric周兴哲" {
		t.Fatalf("Near 歌手差一字未命中 Eric周兴哲: %+v", r.Matches)
	}
	if r := lib.Near("无人知晓的窝", "周兴哲", ""); len(r.Matches) != 1 || r.Matches[0].Artist != "Eric周兴哲" {
		t.Fatalf("Near 歌名差一字+中文简称未命中 Eric周兴哲: %+v", r.Matches)
	}
	if got := lib.NearArtist("周星哲"); got != "周兴哲" {
		t.Fatalf("NearArtist(周星哲) = %q, want 周兴哲", got)
	}
	if got := lib.NearArtist("罗严"); got != "" {
		t.Fatalf("二字中文简称不应触发 NearArtist，got %q", got)
	}
}

func TestAliasSharedBySeveralSingersIsNotPickedBlindly(t *testing.T) {
	lib, _ := newLib(t, map[string][]byte{
		"a.flac": flac("甲", "DJ小鱼", 200),
		"b.flac": flac("乙", "MC小鱼", 200),
		"c.flac": flac("丙", "小鱼", 200),
		"d.flac": flac("同名", "Eric周兴哲", 200),
		"e.flac": flac("同名", "Eric周传雄", 200),
		"f.flac": flac("丁", "DJ小雨", 200),
		"g.flac": flac("戊", "MC小雨", 200),
		"h.flac": flac("合", "DJ小鱼", 200),
		"i.flac": flac("合", "小鱼", 200),
		"j.flac": flac("合", "MC小鱼", 200),
		"k.flac": flac("己", "Leo甲某/嘉宾", 200),
		"l.flac": flac("庚", "Leo乙某/嘉宾", 200),
	})
	if err := lib.Scan(context.Background()); err != nil {
		t.Fatal(err)
	}
	if m, n := lib.Artist("小鱼"); n != 2 || m.Artist != "小鱼" {
		t.Fatalf("小鱼 只该有自己的 2 首: %d %s", n, m.Artist)
	}
	if _, n := lib.Artist("小雨"); n != 0 {
		t.Fatalf("小雨 分属两人，不替人挑: %d", n)
	}
	if r := lib.Song("甲", "小鱼", ""); len(r.Matches) != 1 {
		t.Fatalf("带歌名时简称仍能对上: %+v", r.Matches)
	}
	if r := lib.Song("同名", "Eric", ""); len(r.Matches) != 2 || !r.Ambiguous {
		t.Fatalf("Eric 对上两位歌手，应算同名歌: %+v", r)
	}
	if _, n := lib.Artist("Leo"); n != 0 {
		t.Fatalf("同一位嘉宾不能把两位 Leo 连成一人: %d", n)
	}
	if r := lib.Song("合", "", ""); !r.Ambiguous || len(r.Artists) != 2 {
		t.Fatalf("小鱼 不该把 DJ小鱼 与 MC小鱼 连成一人: %+v", r.Artists)
	}
	if r := lib.Song("合", "小鱼", ""); len(r.Matches) != 1 || r.Matches[0].Artist != "小鱼" {
		t.Fatalf("有小鱼自己的就放自己的: %+v", r.Matches)
	}
}
