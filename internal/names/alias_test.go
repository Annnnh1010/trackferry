package names

import (
	"slices"
	"testing"
)

func TestArtistAliases(t *testing.T) {
	tests := []struct {
		credit string
		want   []ArtistAlias
	}{
		{"G.E.M.邓紫棋", []ArtistAlias{{Name: "邓紫棋", Kind: AliasHan}, {Name: "gem", Kind: AliasLatin}}},
		{"G.E.M.鄧紫棋", []ArtistAlias{{Name: "邓紫棋", Kind: AliasHan}, {Name: "gem", Kind: AliasLatin}}},
		{"万妮达Vinida Weng", []ArtistAlias{{Name: "万妮达", Kind: AliasHan}, {Name: "vinidaweng", Kind: AliasLatin}}},
		{"罗言RollFlash", []ArtistAlias{{Name: "罗言", Kind: AliasHan}, {Name: "rollflash", Kind: AliasLatin}}},
		{"何洁 / 苏醒AllenSu", []ArtistAlias{{Name: "苏醒", Kind: AliasHan}, {Name: "allensu", Kind: AliasLatin}}},
		{"Eric周兴哲", []ArtistAlias{{Name: "周兴哲", Kind: AliasHan}, {Name: "eric", Kind: AliasLatin}}},
		{"GAI周延", []ArtistAlias{{Name: "周延", Kind: AliasHan}, {Name: "gai", Kind: AliasLatin}}},
		{"Key.L刘聪", []ArtistAlias{{Name: "刘聪", Kind: AliasHan}, {Name: "keyl", Kind: AliasLatin}}},
		{"A-Lin黄丽玲", []ArtistAlias{{Name: "黄丽玲", Kind: AliasHan}, {Name: "alin", Kind: AliasLatin}}},
		{"F.I.R.飞儿乐团", []ArtistAlias{{Name: "飞儿乐团", Kind: AliasHan}, {Name: "fir", Kind: AliasLatin}}},
		{"杨和苏KeyNG", []ArtistAlias{{Name: "杨和苏", Kind: AliasHan}, {Name: "keyng", Kind: AliasLatin}}},
		{"艾热AIR", []ArtistAlias{{Name: "艾热", Kind: AliasHan}, {Name: "air", Kind: AliasLatin}}},
		{"MC热狗", []ArtistAlias{{Name: "热狗", Kind: AliasHan}}},  // mc 仅两字母且为头衔词，不拆
		{"Lil小鬼", []ArtistAlias{{Name: "小鬼", Kind: AliasHan}}}, // lil 为头衔黑名单，不拆
		{"MCHotDog热狗", []ArtistAlias{{Name: "热狗", Kind: AliasHan}, {Name: "mchotdog", Kind: AliasLatin}}},
		{"小鬼-王琳凯", []ArtistAlias{{Name: "小鬼", Kind: AliasHan}, {Name: "王琳凯", Kind: AliasHan}}},
		{"阿YueYue", []ArtistAlias{{Name: "yueyue", Kind: AliasLatin}}}, // 单字汉字不拆
		// 以下均为防误拆反例，必须返回空
		{"王OK", nil},
		{"K先生", nil},
		{"A计划B面", nil},
		{"3Bangz", nil},
		{"1022女声", nil},
		{"24小时ABC", nil},
		{"周1杰伦ABC", nil},
		{"周杰伦", nil},
		{"Beyond", nil},
	}
	for _, tc := range tests {
		got := ArtistAliases(tc.credit)
		if !slices.Equal(got, tc.want) {
			t.Errorf("ArtistAliases(%q) = %+v, want %+v", tc.credit, got, tc.want)
		}
	}
}

func TestArtistMatchTierAndSameArtist(t *testing.T) {
	tierCases := []struct {
		credit, want string
		tier         MatchTier
	}{
		{"G.E.M.邓紫棋", "G.E.M.邓紫棋", MatchExact},
		{"G.E.M.邓紫棋", "邓紫棋", MatchHanAlias},
		{"G.E.M.邓紫棋", "GEM", MatchLatinAlias},
		{"邓紫棋", "G.E.M.邓紫棋", MatchHanAlias},
		{"万妮达Vinida Weng", "万妮达", MatchHanAlias},
		{"罗言RollFlash", "罗言", MatchHanAlias},
		{"何洁 / 苏醒AllenSu", "苏醒", MatchHanAlias},
		{"Eric周兴哲", "周兴哲", MatchHanAlias},
		{"Eric周兴哲", "Eric", MatchLatinAlias},
		{"Air", "Air", MatchExact},
		{"艾热AIR", "Air", MatchLatinAlias},
		// 防误判反例
		{"Eric Clapton", "Eric周兴哲", MatchNone},
		{"MC光光", "MC热狗", MatchNone},
		{"DJ小鱼", "MC小鱼", MatchNone},
		{"MC热狗", "MC", MatchNone},
		{"王OK", "王", MatchNone},
		{"王OK", "OK", MatchNone},
	}
	for _, tc := range tierCases {
		if got := ArtistMatchTier(tc.credit, tc.want); got != tc.tier {
			t.Errorf("ArtistMatchTier(%q, %q) = %d, want %d", tc.credit, tc.want, got, tc.tier)
		}
	}

	sameCases := []struct {
		a, b string
		want bool
	}{
		{"邓紫棋", "G.E.M.邓紫棋", true},
		{"G.E.M.邓紫棋", "邓紫棋 (G.E.M.)", true},
		{"何洁 / 苏醒AllenSu", "苏醒", true},
		{"小鬼-王琳凯", "王琳凯", true},
		{"Eric周兴哲", "周兴哲", true},
		// 严禁凭拉丁简称或短段乱认亲
		{"Eric周兴哲", "Eric Clapton", false},
		{"Eric周兴哲", "Eric周传雄", false},
		{"MC热狗", "MC光光", false},
		{"艾热AIR", "Air", false},
		// 泛称与不同头衔不算同一人，同头衔或只写名字的仍算
		{"SING女团", "SNH48女团", false},
		{"ABC儿歌", "BabyBus儿歌", false},
		{"AI歌手", "KTV歌手", false},
		{"Hi-Res专辑", "CD专辑", false},
		{"DJ小鱼", "MC小鱼", false},
		{"DJ小鱼", "小鱼", true},
		{"MC热狗", "MCHotDog热狗", true},
		{"王", "王OK", false},
	}
	for _, tc := range sameCases {
		if got := SameArtist(tc.a, tc.b); got != tc.want {
			t.Errorf("SameArtist(%q, %q) = %v, want %v", tc.a, tc.b, got, tc.want)
		}
	}

	if ArtistMatch("艾热AIR", "Air") || !ArtistMatch("G.E.M.邓紫棋", "邓紫棋") {
		t.Error("ArtistMatch 只认全称和中文简称")
	}

	if !CreditNear("G.E.M.邓紫棋", "邓子棋") {
		t.Error("中文简称应支持差一字容错: 邓子棋 -> G.E.M.邓紫棋")
	}
	if !CreditNear("Eric周兴哲", "周星哲") {
		t.Error("中文简称应支持差一字容错: 周星哲 -> Eric周兴哲")
	}
	if CreditNear("罗言RollFlash", "罗严") {
		t.Error("二字中文简称不得触发差一字容错")
	}
	if CreditNear("Eric周兴哲", "Erac") {
		t.Error("短拉丁简称不得触发差一字容错")
	}
}
