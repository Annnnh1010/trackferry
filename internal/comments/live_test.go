package comments

import (
	"context"
	"os"
	"testing"
)

// TF_LIVE=1 go test -run Live -v ./internal/comments asks the real 网易云.
func TestLive(t *testing.T) {
	if os.Getenv("TF_LIVE") == "" {
		t.Skip("set TF_LIVE=1 to ask 网易云")
	}
	s := &Service{}
	songs := [][2]string{
		{"晴天", "周杰伦"}, {"稻香", "周杰伦"}, {"七里香", "周杰伦"}, {"夜曲", "周杰伦"}, // 下架
		{"后来", "刘若英"}, {"後來", "劉若英"}, {"海阔天空", "Beyond"}, {"十年", "陈奕迅"}, {"小幸运", "田馥甄"},
		{"成都", "赵雷"}, {"成都（Live版）", "赵雷"}, {"光年之外", "G.E.M.邓紫棋"}, {"孤勇者", "陈奕迅"}, // 版本、别名
		{"Yellow", "Coldplay"}, {"Something Just Like This", "The Chainsmokers/Coldplay"}, {"Lemon", "米津玄師"}, // 外文
		{"再见", "张震岳"}, {"爱", "小虎队"}, {"雨", "某个不存在的人"}, // 一两个字
	}
	for _, q := range songs {
		p, err := s.Get(context.Background(), Query{Title: q[0], Artist: q[1], Covers: true}, Hot, 0)
		first := ""
		if len(p.Items) > 0 {
			r := []rune(p.Items[0].Text)
			first = string(r[:min(30, len(r))])
		}
		t.Logf("%s / %s → %s %q by %q, %d items, total %d, err %v | %s", q[0], q[1], p.Matched, p.Song, p.By, len(p.Items), p.Total, err, first)
	}
}
