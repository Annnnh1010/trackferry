package acquire

import "testing"

// 同一首没下成的歌再被加进来（自动收藏、补缺歌会反复加）：重新排队那一条，删掉它的重复失败记录，别的歌不动。
func TestRequeueFailedReusesRowAndDropsTwins(t *testing.T) {
	s := &Service{byID: map[string]*Task{}}
	add := func(id, key, title, artist, status string) {
		task := &Task{ID: id, Key: key, Title: title, Artist: artist, Status: status, Message: "没找到", WantFavorites: []string{"a"}}
		s.tasks = append(s.tasks, task)
		s.byID[id] = task
	}
	add("1", "", "虚构的歌", "虚构歌手", StatusFailed)
	add("2", "", "虚构的歌", "虚构歌手", StatusFailed)
	add("3", "kw:9", "虚构的歌", "虚构歌手", StatusFailed)
	add("4", "", "另一首", "虚构歌手", StatusFailed)
	add("5", "", "虚构的歌", "虚构歌手", StatusDone)

	got := s.requeueFailedLocked(SongReq{Title: "虚构的歌", Artist: "虚构歌手"}, []string{"b"}, nil)
	if got == nil || got.ID != "1" || got.Status != StatusQueued {
		t.Fatalf("应重排第一条：%+v", got)
	}
	if len(got.WantFavorites) != 2 {
		t.Fatalf("回写目标要合并：%v", got.WantFavorites)
	}
	var ids []string
	for _, task := range s.tasks {
		ids = append(ids, task.ID)
	}
	if want := "1,4,5"; joinIDs(ids) != want {
		t.Fatalf("剩下的记录 %v，想要 %s", ids, want)
	}
	if _, ok := s.byID["2"]; ok {
		t.Fatal("删掉的记录还在索引里")
	}
	if s.requeueFailedLocked(SongReq{Title: "没下过的歌"}, nil, nil) != nil {
		t.Fatal("没失败过的歌不该命中")
	}
}

func joinIDs(ids []string) string {
	out := ""
	for i, id := range ids {
		if i > 0 {
			out += ","
		}
		out += id
	}
	return out
}
