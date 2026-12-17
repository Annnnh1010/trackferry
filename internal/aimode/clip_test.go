package aimode

import (
	"bytes"
	"context"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"

	"trackferry/internal/store"
	"trackferry/internal/stream"
	"trackferry/internal/xiaomi"
)

type clipSpeaker struct {
	fakeSpeaker
	id    string
	stops chan string
}

func (s *clipSpeaker) PlayStatus(context.Context, string) (xiaomi.PlayStatus, error) {
	return xiaomi.PlayStatus{Status: xiaomi.PlayPlaying, AudioID: s.id}, nil
}
func (s *clipSpeaker) PlayerOp(_ context.Context, _ string, op string) error {
	s.stops <- op
	return nil
}

func TestSpeechCleanupStopsOnlyItsOwnClip(t *testing.T) {
	for _, tc := range []struct {
		id       string
		wantStop bool
	}{{"clip", true}, {"different song", false}, {"", false}} {
		t.Run(tc.id, func(t *testing.T) {
			server := stream.New("http://nas", t.TempDir())
			original := bytes.Repeat([]byte("voice"), 192)
			clip, err := server.Speech(original, "mp3")
			if err != nil {
				t.Fatal(err)
			}
			clip.Duration = time.Millisecond
			path := strings.TrimPrefix(clip.URL, "http://nas")
			server.ServeHTTP(httptest.NewRecorder(), httptest.NewRequest(http.MethodGet, path, nil))
			speaker := &clipSpeaker{id: tc.id, stops: make(chan string, 1)}
			s := &Service{speaker: speaker}
			done := s.finishClip(store.Device{DeviceID: "study"}, clip, "clip", "试听")
			select {
			case stopped := <-done:
				if stopped != tc.wantStop || (len(speaker.stops) == 1) != tc.wantStop {
					t.Fatalf("wrong stop for %q: %t", tc.id, stopped)
				}
			case <-time.After(2 * time.Second):
				t.Fatal("speech cleanup did not finish")
			}
			result := httptest.NewRecorder()
			server.ServeHTTP(result, httptest.NewRequest(http.MethodGet, path, nil))
			if result.Code != http.StatusOK || result.Body.Len() != len(original) || bytes.Equal(result.Body.Bytes(), original) {
				t.Fatal("finished speech did not return a quiet, playable response")
			}
		})
	}
}
