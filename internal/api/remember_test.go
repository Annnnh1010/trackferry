package api

import (
	"net/http"
	"net/http/httptest"
	"testing"
	"time"

	"trackferry/internal/store"
)

func TestSessionLasts(t *testing.T) {
	s, _ := newServer(t)
	if err := s.Store.SetAdminCredential(t.Context(), store.AdminCredential{Hash: []byte("h"), Salt: []byte("s"), Iterations: 1}, false); err != nil {
		t.Fatal(err)
	}
	for _, ttl := range []time.Duration{sessionTTL, keptTTL, visitTTL} {
		w := httptest.NewRecorder()
		if err := s.startSession(w, httptest.NewRequest(http.MethodPost, "/api/login", nil), ttl); err != nil {
			t.Fatal(err)
		}
		want := int(ttl.Seconds())
		if ttl == visitTTL {
			want = 0
		}
		if ck := w.Result().Cookies()[0]; ck.MaxAge != want || !ck.HttpOnly {
			t.Fatalf("%v %+v", ttl, ck)
		}
	}
}
