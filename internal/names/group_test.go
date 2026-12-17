package names

import (
	"fmt"
	"slices"
	"testing"
)

func TestGroupSingers(t *testing.T) {
	for _, c := range []struct{ in, want []string }{
		{[]string{"周杰伦", "周杰伦/费玉清", "周杰伦"}, []string{"周杰伦"}},
		{[]string{"邓紫棋", "G.E.M.邓紫棋"}, []string{"邓紫棋"}},
		{[]string{"甲某", "乙某", "甲某/乙某"}, []string{"甲某"}},
		{[]string{"DJ小鱼", "小鱼", "MC小鱼"}, []string{"DJ小鱼", "MC小鱼"}},
		{[]string{"Eric甲某", "Eric乙某"}, []string{"Eric甲某", "Eric乙某"}},
		{[]string{"", "甲某"}, []string{"甲某"}},
	} {
		if got := GroupSingers(c.in); !slices.Equal(got, c.want) {
			t.Errorf("%q: %q，应为 %q", c.in, got, c.want)
		}
	}
	for credit, want := range map[string]string{"Eric甲某/嘉宾": "Eric甲某", "嘉宾/Eric乙某": "Eric乙某", "别人": "别人"} {
		if got := AliasOwner(credit, "Eric"); got != want {
			t.Errorf("%s: %s", credit, got)
		}
	}
}

func BenchmarkGroupSingers(b *testing.B) {
	credits := make([]string, 200)
	for i := range credits {
		credits[i] = fmt.Sprintf("歌手%c%c", rune(0x4e00+i), rune(0x5e00+i))
	}
	b.ReportAllocs()
	for b.Loop() {
		if len(GroupSingers(credits)) != 200 {
			b.Fatal("各是各的")
		}
	}
}
