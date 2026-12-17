package api

import (
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"slices"
	"testing"

	"trackferry/internal/library"
	"trackferry/internal/lists"
	"trackferry/internal/routing"
)

func TestMissingPlaylistCoverUsesDefaultArtwork(t *testing.T) {
	server, token := newServer(t)
	server.Library = library.New(server.Config.MusicDir, server.Store, server.Log)
	server.Lists = &lists.Service{}
	server.Router = &routing.Router{}
	request := httptest.NewRequest(http.MethodGet, "/api/lists/favorites/cover", nil)
	request.Header.Set("Authorization", "Bearer "+token)
	response := httptest.NewRecorder()
	server.Handler().ServeHTTP(response, request)
	if response.Code != http.StatusNoContent || response.Body.Len() != 0 {
		t.Fatalf("missing cover: status %d, body %q", response.Code, response.Body.String())
	}
}

func TestListCoversNamesOnlyThoseWithArtwork(t *testing.T) {
	server, token := newServer(t)
	server.Library = library.New(server.Config.MusicDir, server.Store, server.Log)
	server.Lists = &lists.Service{}
	server.Router = &routing.Router{}
	ctx := t.Context()
	if err := server.Store.SetListCover(ctx, "favorites", []byte("x")); err != nil {
		t.Fatal(err)
	}
	if err := server.Store.SetListCover(ctx, "local:3", []byte("y")); err != nil {
		t.Fatal(err)
	}
	if err := server.Store.SetSetting(ctx, "list-cover", "not a cover"); err != nil {
		t.Fatal(err)
	}
	request := httptest.NewRequest(http.MethodGet, "/api/lists/covers", nil)
	request.Header.Set("Authorization", "Bearer "+token)
	response := httptest.NewRecorder()
	server.Handler().ServeHTTP(response, request)
	var got struct{ IDs []string }
	if err := json.Unmarshal(response.Body.Bytes(), &got); err != nil || response.Code != http.StatusOK {
		t.Fatalf("covers: status %d, body %q", response.Code, response.Body.String())
	}
	if !slices.Equal(got.IDs, []string{"favorites", "local:3"}) {
		t.Fatalf("covers: %v", got.IDs)
	}
}

// webp builds the head of a WebP file whose first chunk is chunk, with size bytes after RIFF.
func webp(chunk string, head []byte) []byte {
	b := append([]byte("RIFF\x00\x00\x00\x00WEBP"+chunk), head...)
	for len(b) < 30 {
		b = append(b, 0)
	}
	n := len(b) - 8
	b[4], b[5], b[6], b[7] = byte(n), byte(n>>8), byte(n>>16), byte(n>>24)
	return b
}

func TestWebPCoverSizeIsChecked(t *testing.T) {
	// VP8X: flags and reserved (8 bytes from offset 16), then the canvas minus one, 24 bits each.
	ext := func(w, h int) []byte {
		w, h = w-1, h-1
		return append(make([]byte, 8), byte(w), byte(w>>8), byte(w>>16), byte(h), byte(h>>8), byte(h>>16))
	}
	// VP8L: chunk size (4), signature, then 14 bits each minus one.
	lossless := func(w, h int) []byte {
		v := uint32(w-1) | uint32(h-1)<<14
		return []byte{0, 0, 0, 0, 0x2f, byte(v), byte(v >> 8), byte(v >> 16), byte(v >> 24)}
	}
	// VP8: chunk size (4), frame tag (3), start code, then 14 bits each.
	lossy := func(w, h int) []byte {
		return []byte{0, 0, 0, 0, 0, 0, 0, 0x9d, 0x01, 0x2a, byte(w), byte(w >> 8), byte(h), byte(h >> 8)}
	}
	for _, c := range []struct {
		name string
		b    []byte
		ok   bool
	}{
		{"extended", webp("VP8X", ext(800, 600)), true},
		{"extended too big", webp("VP8X", ext(5000, 600)), false},
		{"lossless", webp("VP8L", lossless(1024, 1024)), true},
		{"lossless too big", webp("VP8L", lossless(4097, 10)), false},
		{"lossy", webp("VP8 ", lossy(640, 640)), true},
		{"lossy without start code", webp("VP8 ", make([]byte, 14)), false},
	} {
		if got := validListCover(c.b); got != c.ok {
			t.Errorf("%s: valid %v, want %v", c.name, got, c.ok)
		}
	}
}
