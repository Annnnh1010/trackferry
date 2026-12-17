package api

import (
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"testing"
	"time"

	"trackferry/internal/library"
	"trackferry/internal/lists"
	"trackferry/internal/routing"
	"trackferry/internal/store"
	"trackferry/internal/stream"
	"trackferry/internal/takeover"
)

func TestStartOfFindsTheTappedRow(t *testing.T) {
	songs := []listSong{
		{Item: takeover.Item{ID: 7}, Ref: "lib:7"},
		{Item: takeover.Item{Online: "qq:a"}, Ref: "qq:a"},
		{Item: takeover.Item{ID: 9}, Ref: "lib:9"},
	}
	for _, c := range []struct {
		ref   string
		track int64
		at    int
		found bool
	}{
		{"", 0, -1, true},     // the whole list
		{"qq:a", 0, 1, true},  // an online row
		{"", 9, 2, true},      // an older page that sends the track
		{"gone", 7, 0, true},  // ref moved, track still there
		{"gone", 0, 0, false}, // the row left the list
		{"", 42, 0, false},
	} {
		at, found := startOf(songs, c.ref, c.track)
		if at != c.at || found != c.found {
			t.Errorf("%q %d: got %d %v", c.ref, c.track, at, found)
		}
	}
}

func TestHereListAndResumeStartForAlbum(t *testing.T) {
	s, tok := newServer(t)
	ctx := context.Background()
	rows := []store.TrackRow{
		{Path: "01.m4a", Title: "第1集", Artist: "示例", Album: "示例有声书", AlbumID: "book1", DurationMS: 120000, Tagged: true},
		{Path: "02.m4a", Title: "第2集", Artist: "示例", Album: "示例有声书", AlbumID: "book1", DurationMS: 120000, Tagged: true},
		{Path: "03.m4a", Title: "第3集", Artist: "示例", Album: "示例有声书", AlbumID: "book1", DurationMS: 120000, Tagged: true},
	}
	if err := s.Store.SaveTracks(ctx, 1, rows, nil); err != nil {
		t.Fatal(err)
	}
	s.Library = library.New(t.TempDir(), s.Store, s.Log)
	if err := s.Library.Load(ctx); err != nil {
		t.Fatal(err)
	}
	s.Router = &routing.Router{Library: s.Library}
	s.Stream = stream.New("http://nas", t.TempDir())
	s.Lists = &lists.Service{Lib: s.Library, St: s.Store, Log: s.Log}
	key := lists.AlbumKey("book1")
	if err := s.Lists.SetPlaylistListening(ctx, key, lists.Listening{Remember: true}); err != nil {
		t.Fatal(err)
	}
	_, ts := s.Library.AlbumTracks("book1")
	now := time.Now().UnixMilli()
	if err := s.Lists.RecordPlaylistProgress(ctx, key, store.PlaylistProgress{
		TrackID: ts[1].ID, Position: 23000, SessionMS: now - 50, SampleMS: now,
	}); err != nil {
		t.Fatal(err)
	}

	h := s.Handler()
	rec := call(h, http.MethodGet, "/api/here?source=album&id=book1", tok, "")
	if rec.Code != http.StatusOK {
		t.Fatalf("status=%d body=%s", rec.Code, rec.Body.String())
	}
	var body struct {
		PlaylistID string        `json:"playlist_id"`
		Resume     *lists.Resume `json:"resume"`
	}
	if err := json.Unmarshal(rec.Body.Bytes(), &body); err != nil {
		t.Fatal(err)
	}
	if body.PlaylistID != key || body.Resume == nil || body.Resume.TrackID != ts[1].ID || body.Resume.Position != 23000 {
		t.Fatalf("unexpected hereList resume: %+v", body)
	}

	_, songs, ok := s.collectSongs(httptest.NewRecorder(), httptest.NewRequest(http.MethodGet, "/", nil), "album", "book1", "", nil, "", "")
	if !ok {
		t.Fatal("collectSongs failed")
	}
	idx, pos, resumed := resumeStart(songs, s.resumeOf(ctx, key, lists.Listening{Remember: true}, songs))
	if !resumed || idx != 1 || pos != 23000 {
		t.Fatalf("resumeStart=%d %d %v", idx, pos, resumed)
	}
}
