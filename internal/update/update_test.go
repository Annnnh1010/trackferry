package update

import (
	"context"
	"io"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"testing"
)

func TestNewer(t *testing.T) {
	for _, c := range []struct {
		a, b string
		want bool
	}{{"1.0.1", "1.0.0", true}, {"v1.10.0", "1.9.9", true}, {"1.0.0", "1.0.0", false}, {"0.9.0", "1.0.0", false}, {"2.0.0", "dev", false}, {"2.0.0-rc1", "1.0.0", false}} {
		if Newer(c.a, c.b) != c.want {
			t.Errorf("Newer(%q, %q) != %v", c.a, c.b, c.want)
		}
	}
}

func TestCheck(t *testing.T) {
	calls, code := 0, 200
	body := `{"tag_name":"v1.2.0","html_url":"https://github.com/madrays/trackferry/releases/tag/v1.2.0","body":"新"}`
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		calls++
		if r.URL.Path != "/repos/madrays/trackferry/releases/latest" {
			t.Error(r.URL.Path)
		}
		w.WriteHeader(code)
		io.WriteString(w, body)
	}))
	defer srv.Close()
	mk := func() *Checker {
		c := New("madrays/trackferry", "1.0.0", true, slog.New(slog.DiscardHandler))
		c.API = srv.URL
		return c
	}
	c := mk()
	if st := c.Check(context.Background()); !st.Newer || st.Latest != "1.2.0" || st.Error != "" {
		t.Fatalf("%+v", st)
	}
	c.Check(context.Background())
	if calls != 1 {
		t.Fatalf("asked %d times", calls)
	}
	body = `{"tag_name":"v1.2.0","html_url":"javascript:alert(1)"}`
	if st := mk().Check(context.Background()); st.Error == "" || st.URL != "" {
		t.Fatalf("%+v", st)
	}
	code = 404
	if st := mk().Check(context.Background()); st.Error != errNone.Error() || st.Newer {
		t.Fatalf("%+v", st)
	}
}

func TestNotesLeaveTheDownloadGuideOut(t *testing.T) {
	body := "<p align=\"center\"><img src=\"x\"></p>\n<table><tr><td>Docker</td></tr></table>\n\n---\n\n## 这一版改了什么\n\n### 修复\n- 一条\n"
	if got := changes(body); got != "### 修复\n- 一条" {
		t.Fatalf("%q", got)
	}
	if got := changes("### 新增\n- 旧版说明\n"); got != "### 新增\n- 旧版说明" {
		t.Fatalf("%q", got)
	}
}
