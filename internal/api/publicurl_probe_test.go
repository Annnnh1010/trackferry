package api

import (
	"io"
	"net/http"
	"net/http/httptest"
	"testing"
)

// 「试一下」只认自己发出的暗号：别人的请求、过期的暗号都是 404。
func TestProbeAnswersOnlyItsOwnNonce(t *testing.T) {
	s := &Server{}
	mux := http.NewServeMux()
	mux.HandleFunc("GET /stream/_probe/{nonce}", s.probeServe)
	srv := httptest.NewServer(mux)
	defer srv.Close()

	n := newProbe()
	res, err := http.Get(srv.URL + "/stream/_probe/" + n)
	if err != nil {
		t.Fatal(err)
	}
	body, _ := io.ReadAll(res.Body)
	res.Body.Close()
	if res.StatusCode != 200 || string(body) != "trackferry:"+n {
		t.Fatalf("own nonce: %d %q", res.StatusCode, body)
	}
	dropProbe(n)
	for _, p := range []string{n, "guess"} {
		res, err := http.Get(srv.URL + "/stream/_probe/" + p)
		if err != nil {
			t.Fatal(err)
		}
		res.Body.Close()
		if res.StatusCode != 404 {
			t.Fatalf("%s: %d", p, res.StatusCode)
		}
	}
}
