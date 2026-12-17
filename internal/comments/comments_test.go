package comments

import (
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync/atomic"
	"testing"
	"time"
)

// What 网易云 gives for 「晴天 周杰伦」: the original is gone, covers and other songs remain.
var sunny = []Cand{
	{ID: 1, Title: "告白气球", Artist: "周杰伦"},
	{ID: 2, Title: "晴天 (伴奏)", Artist: "小A"},
	{ID: 3, Title: "晴天", Artist: "Jay"},
	{ID: 4, Title: "晴天（原唱：周杰伦）", Artist: "小B"},
	{ID: 5, Title: "晴天的雨", Artist: "周杰伦"},
}

func TestPick(t *testing.T) {
	cases := []struct {
		name          string
		title, artist string
		found         []Cand
		covers        bool
		hinted        bool
		id            int64
		kind          string
	}{
		{"singer's own first", "后来", "刘若英", []Cand{{ID: 10, Title: "后来", Artist: "某翻唱"}, {ID: 11, Title: "后来", Artist: "刘若英"}}, true, false, 11, KindOriginal},
		{"live is not wanted when the plain song is there", "海阔天空", "Beyond", []Cand{{ID: 20, Title: "海阔天空 (Live)", Artist: "Beyond"}, {ID: 21, Title: "海阔天空", Artist: "BEYOND"}}, true, false, 21, KindOriginal},
		{"live when asked for", "海阔天空 (Live)", "Beyond", []Cand{{ID: 21, Title: "海阔天空", Artist: "Beyond"}, {ID: 20, Title: "海阔天空 (Live)", Artist: "Beyond"}}, false, false, 20, KindOriginal},
		{"no covers: nothing", "晴天", "周杰伦", sunny, false, false, 0, ""},
		{"cover naming the original first, not the bare one", "晴天", "周杰伦", sunny, true, false, 4, KindCover},
		{"never another title", "晴天", "周杰伦", []Cand{{ID: 5, Title: "晴天的雨", Artist: "周杰伦"}, {ID: 1, Title: "告白气球", Artist: "周杰伦"}}, true, false, 0, ""},
		{"traditional and full width fold", "後來", "劉若英", []Cand{{ID: 11, Title: "后来", Artist: "刘若英"}}, false, false, 11, KindOriginal},
		{"featuring counts", "Something Just Like This", "Coldplay", []Cand{{ID: 30, Title: "Something Just Like This", Artist: "The Chainsmokers/Coldplay"}}, false, false, 30, KindOriginal},
		{"a stranger's short title, found by a search naming the singer", "晴天", "周杰伦", []Cand{{ID: 3, Title: "晴天", Artist: "Jay"}}, true, true, 3, KindCover},
		{"a stranger's short title is refused", "再见", "张震岳", []Cand{{ID: 40, Title: "再见", Artist: "别人"}}, true, false, 0, ""},
		{"a short title naming the original is fine", "再见", "张震岳", []Cand{{ID: 40, Title: "再见", Artist: "别人"}, {ID: 41, Title: "再见 (翻自 张震岳)", Artist: "路人"}}, true, false, 41, KindCover},
		{"a long stranger's title will do", "小幸运", "田馥甄", []Cand{{ID: 50, Title: "小幸运", Artist: "路人"}}, true, false, 50, KindCover},
		{"bare versions last", "小幸运", "田馥甄", []Cand{{ID: 51, Title: "小幸运 (伴奏)", Artist: "路人"}, {ID: 50, Title: "小幸运", Artist: "路人"}}, true, false, 50, KindCover},
		{"no title", "", "谁", sunny, true, false, 0, ""},
	}
	// Others upload under the singer's name: by id, theirs are covers.
	impostor := []Cand{{ID: 60, Title: "稻香(治愈版)", Artist: "周杰伦.", ArtistIDs: []int64{9}}, {ID: 61, Title: "稻香", Artist: "周杰伦", ArtistIDs: []int64{6452}}}
	if m := Pick("稻香", "周杰伦", 6452, impostor[:1], false, true); m.ID != 0 {
		t.Errorf("impostor taken as the singer: %+v", m)
	}
	if m := Pick("稻香", "周杰伦", 6452, impostor, false, true); m.ID != 61 {
		t.Errorf("the singer's own by id: %+v", m)
	}
	// A sung cover before a piano one, even one naming the original.
	if m := Pick("七里香", "周杰伦", 6452, []Cand{{ID: 70, Title: "七里香 (钢琴版) [原唱: 周杰伦]", Artist: "某琴"}, {ID: 71, Title: "七里香", Artist: "某人"}}, true, true); m.ID != 71 {
		t.Errorf("sung cover first: %+v", m)
	}
	for _, c := range cases {
		m := Pick(c.title, c.artist, 0, c.found, c.covers, c.hinted)
		if m.ID != c.id || m.Kind != c.kind {
			t.Errorf("%s: got %d %q, want %d %q", c.name, m.ID, m.Kind, c.id, c.kind)
		}
	}
}

func TestClean(t *testing.T) {
	in := []Item{
		{Text: "打卡"},
		{Text: "2024年了还有人在听吗"},
		{Text: "[大哭][大哭][大哭]"},
		{Text: "😭😭😭！！！"},
		{Text: "第一次听这首歌是在高三的晚自习，同桌把耳机分了我一只。"},
		{Text: "第一次听这首歌是在高三的晚自习，同桌把耳机分了我一只。"},
		{Text: "  第一段\r\n\r\n\r\n\n第二段 \n第三段，后来我们都没再联系过。  "},
	}
	got := Clean(in, Hot)
	if len(got) != 2 {
		t.Fatalf("got %d: %+v", len(got), got)
	}
	if got[1].Text != "第一段\n\n第二段\n第三段，后来我们都没再联系过。" {
		t.Errorf("text %q", got[1].Text)
	}
	if n := len(Clean([]Item{{Text: "好听"}, {Text: "[强]"}}, New)); n != 1 {
		t.Errorf("new keeps short ones: %d", n)
	}
}

// A fake 网易云: the song is gone from search but on its singer's list.
func fake(t *testing.T, hits *atomic.Int32, limited *atomic.Bool) *httptest.Server {
	return httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		hits.Add(1)
		if limited.Load() {
			w.Write([]byte(`{"code":-462}`))
			return
		}
		_ = r.ParseForm()
		var v any
		switch {
		case r.URL.Path == "/api/cloudsearch/pc" && r.Form.Get("type") == "100":
			v = map[string]any{"code": 200, "result": map[string]any{"artists": []any{map[string]any{"id": 6452, "name": "周杰伦"}}}}
		case r.URL.Path == "/api/cloudsearch/pc":
			v = map[string]any{"code": 200, "result": map[string]any{"songs": []any{
				map[string]any{"id": 3, "name": "晴天", "ar": []any{map[string]any{"name": "Jay"}}},
				map[string]any{"id": 7, "name": "稻香 (Live)", "ar": []any{map[string]any{"name": "某人"}}},
				map[string]any{"id": 8, "name": "稻香", "ar": []any{map[string]any{"id": 9, "name": "周杰伦."}}},
			}}}
		case r.URL.Path == "/api/artist/top/song":
			v = map[string]any{"code": 200, "songs": []any{map[string]any{"id": 185709, "name": "稻香", "ar": []any{map[string]any{"id": 6452, "name": "周杰伦"}}}}}
		case strings.HasPrefix(r.URL.Path, "/api/v1/resource/hotcomments/R_SO_4_185709"):
			v = map[string]any{"code": 200, "total": 99, "hasMore": true, "hotComments": []any{
				map[string]any{"commentId": 1, "content": "小时候以为稻香是一种米，长大才知道是回不去的夏天。", "likedCount": 5, "time": 1, "user": map[string]any{"nickname": "甲"}},
				map[string]any{"commentId": 2, "content": "打卡", "likedCount": 9, "time": 2, "user": map[string]any{"nickname": "乙"}},
			}}
		case strings.HasPrefix(r.URL.Path, "/api/v1/resource/hotcomments/R_SO_4_3"):
			v = map[string]any{"code": 200, "total": 1, "hasMore": false, "hotComments": []any{
				map[string]any{"commentId": 3, "content": "翻唱也好听，晴天永远是晴天。", "likedCount": 1, "time": 3, "user": map[string]any{"nickname": "丙"}},
			}}
		default:
			http.NotFound(w, r)
			return
		}
		_ = json.NewEncoder(w).Encode(v)
	}))
}

func TestService(t *testing.T) {
	var hits atomic.Int32
	var limited atomic.Bool
	srv := fake(t, &hits, &limited)
	defer srv.Close()
	s := &Service{Base: srv.URL}
	ctx := context.Background()

	p, err := s.Get(ctx, Query{Title: "稻香", Artist: "周杰伦"}, Hot, 0)
	if err != nil || p.Matched != KindOriginal || len(p.Items) != 1 || !p.More || p.Next != 2 {
		t.Fatalf("original from the singer's list: %+v %v", p, err)
	}
	before := hits.Load()
	if _, err := s.Get(ctx, Query{Title: "稻香", Artist: "周杰伦"}, Hot, 0); err != nil || hits.Load() != before {
		t.Errorf("kept: %d more requests, %v", hits.Load()-before, err)
	}

	p, _ = s.Get(ctx, Query{Title: "晴天", Artist: "周杰伦"}, Hot, 0)
	if p.Matched != "" || len(p.Items) != 0 {
		t.Errorf("no covers wanted: %+v", p)
	}
	before = hits.Load()
	p, _ = s.Get(ctx, Query{Title: "晴天", Artist: "周杰伦", Covers: true}, Hot, 0)
	if p.Matched != KindCover || p.By != "Jay" || len(p.Items) != 1 || hits.Load() != before {
		t.Errorf("cover without searching again: %+v, %d requests", p, hits.Load()-before)
	}

	p, _ = s.Get(ctx, Query{Online: "netease:185709"}, Hot, 0)
	if p.Matched != KindID || len(p.Items) != 1 {
		t.Errorf("by id: %+v", p)
	}

	// Limited: nothing kept, and nothing asked for a while.
	limited.Store(true)
	if _, err := s.Get(ctx, Query{Title: "七里香", Artist: "周杰伦"}, Hot, 0); err != ErrLimited {
		t.Errorf("limited: %v", err)
	}
	limited.Store(false)
	before = hits.Load()
	if _, err := s.Get(ctx, Query{Title: "七里香", Artist: "周杰伦"}, Hot, 0); err != ErrLimited || hits.Load() != before {
		t.Errorf("still waiting: %v, %d requests", err, hits.Load()-before)
	}
	now := time.Now().Add(limitedFor + time.Second)
	s.now = func() time.Time { return now }
	if _, err := s.Get(ctx, Query{Title: "七里香", Artist: "周杰伦"}, Hot, 0); err != nil {
		t.Errorf("after the wait: %v", err)
	}
}
