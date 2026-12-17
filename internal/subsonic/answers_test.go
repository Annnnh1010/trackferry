package subsonic

import (
	"context"
	"fmt"
	"net/http"
	"net/http/httptest"
	"sync"
	"sync/atomic"
	"testing"
	"time"
)

// 同样的问法只真问一次；同一刻一起问的合成一次；写操作让相关的回答作废；翻整个曲库的不记。
func TestAnswersCached(t *testing.T) {
	var hits sync.Map
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		n, _ := hits.LoadOrStore(r.URL.Path, new(atomic.Int32))
		n.(*atomic.Int32).Add(1)
		time.Sleep(30 * time.Millisecond)
		switch r.URL.Path {
		case "/rest/search3.view":
			fmt.Fprint(w, `{"subsonic-response":{"status":"ok","version":"1.16.1","searchResult3":{"song":[{"id":"1","title":"晴天"}]}}}`)
		case "/rest/getStarred2.view":
			fmt.Fprint(w, `{"subsonic-response":{"status":"ok","version":"1.16.1","starred2":{"song":[]}}}`)
		default:
			fmt.Fprint(w, `{"subsonic-response":{"status":"ok","version":"1.16.1"}}`)
		}
	}))
	defer srv.Close()
	count := func(p string) int32 {
		n, ok := hits.Load(p)
		if !ok {
			return 0
		}
		return n.(*atomic.Int32).Load()
	}
	u, _ := Base(srv.URL)
	c := NewClient(u, "me", "pw", srv.Client())
	ctx := context.Background()

	var wg sync.WaitGroup
	for range 8 {
		wg.Go(func() {
			if s, err := c.Search(ctx, "晴天", 20, 0); err != nil || len(s) != 1 {
				t.Errorf("search %v %v", s, err)
			}
		})
	}
	wg.Wait()
	if s, _ := NewClient(u, "me", "pw", srv.Client()).Search(ctx, "晴天", 20, 0); len(s) != 1 {
		t.Fatal("another client of the same server should share it")
	}
	if n := count("/rest/search3.view"); n != 1 {
		t.Fatalf("search asked %d times", n)
	}
	c.Search(ctx, "晴天", 20, 20) // 别的页是别的问法
	if n := count("/rest/search3.view"); n != 2 {
		t.Fatalf("next page asked %d times", n)
	}
	c.Search(ctx, "", 20, 0)
	c.Search(ctx, "", 20, 0)
	if n := count("/rest/search3.view"); n != 4 {
		t.Fatalf("whole library walk should not be kept: %d", n)
	}

	c.Starred(ctx)
	c.Starred(ctx)
	if n := count("/rest/getStarred2.view"); n != 1 {
		t.Fatalf("starred asked %d times", n)
	}
	if err := c.Star(ctx, "1", true); err != nil {
		t.Fatal(err)
	}
	c.Starred(ctx)
	if n := count("/rest/getStarred2.view"); n != 2 {
		t.Fatalf("star should forget starred: %d", n)
	}
}
