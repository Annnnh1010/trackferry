package api

import (
	"context"
	"encoding/json"
	"net/http"
	"reflect"
	"testing"

	"trackferry/internal/library"
	"trackferry/internal/online"
	"trackferry/internal/routing"
	"trackferry/internal/store"
	"trackferry/internal/stream"
	"trackferry/internal/takeover"
)

type queueSpeaker struct{}

func (queueSpeaker) Start(context.Context, takeover.Request) (store.TakeoverRun, error) {
	return store.TakeoverRun{}, nil
}
func (queueSpeaker) Release(string)              {}
func (queueSpeaker) Hear(string, takeover.Heard) {}
func (queueSpeaker) Quiet(string) func(bool)     { return func(bool) {} }
func (queueSpeaker) Playing(string) bool         { return true }
func (queueSpeaker) Say(context.Context, string, func() string) error {
	return nil
}

func TestSpeakerQueueShowsOnlineSongsBeforePlayingThem(t *testing.T) {
	s, token := newServer(t)
	ctx := context.Background()
	s.Library = library.New(t.TempDir(), s.Store, s.Log)
	s.Router = &routing.Router{Online: &online.Service{Recall: func(key string) (online.Saved, bool) {
		if key != "netease:2" {
			return online.Saved{}, false
		}
		return online.Saved{Source: "netease", ID: "2", Title: "第二首", Cover: "art-2", ListedMS: 210000}, true
	}}}
	var resolved []string
	s.Dispatcher = &takeover.Dispatcher{
		Engine:  queueSpeaker{},
		Store:   s.Store,
		Streams: stream.New("http://nas", t.TempDir()),
		Log:     s.Log,
		Open:    func(*routing.Route, online.Player) stream.Opener { return nil },
		Online: func(_ context.Context, key string) (*routing.Route, error) {
			resolved = append(resolved, key)
			return routing.ForTest(key, "歌手"), nil
		},
	}
	device, err := s.Store.Device(ctx, "d1")
	if err != nil {
		t.Fatal(err)
	}
	songs := []takeover.Item{
		{Online: "netease:1", Title: "第一首", Artist: "歌手"},
		{Online: "netease:2", Title: "第二首", Artist: "歌手"},
		{ID: 99},
		{Online: "netease:4", Title: "第四首", Artist: "歌手"},
	}
	if _, err := s.Dispatcher.PlayOnline(ctx, device, "歌手的歌", songs, 0); err != nil {
		t.Fatal(err)
	}

	rec, _ := do(t, s.Handler(), "/api/devices/d1/queue", token)
	var queue struct {
		Songs []queued `json:"songs"`
		Total int      `json:"total"`
	}
	if err := json.Unmarshal(rec.Body.Bytes(), &queue); rec.Code != http.StatusOK || err != nil {
		t.Fatalf("GET queue: %d %s (%v)", rec.Code, rec.Body, err)
	}
	want := []queued{
		{Pick: takeover.Pick{Slot: takeover.Slot{ID: -2, At: 1}}, Title: "第二首", Artist: "歌手", Cover: "art-2", DurationMS: 210000, Source: "netease", Online: "netease:2"},
		{Pick: takeover.Pick{Slot: takeover.Slot{ID: 99, At: 2}}, Title: "曲库里没有这首歌了"},
		{Pick: takeover.Pick{Slot: takeover.Slot{ID: -4, At: 3}}, Title: "第四首", Artist: "歌手", Source: "netease", Online: "netease:4"},
	}
	if queue.Total != len(songs) || !reflect.DeepEqual(queue.Songs, want) {
		t.Fatalf("unexpected queue: %+v", queue)
	}
	if len(resolved) != 1 {
		t.Fatalf("listing resolved upcoming songs: %v", resolved)
	}
	if err := s.Dispatcher.Jump(ctx, "d1", queue.Songs[0].Pick); err != nil || len(resolved) != 2 || resolved[1] != "netease:2" {
		t.Fatalf("could not play the listed online song: %v, resolved %v", err, resolved)
	}
	if err := s.Dispatcher.Remove("d1", queue.Songs[2].Pick); err != nil {
		t.Fatalf("could not remove the listed online song: %v", err)
	}
}
