package api

import (
	"context"
	"errors"
	"net/http"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
	"time"

	"trackferry/internal/listrules"
	"trackferry/internal/online"
	"trackferry/internal/routing"
	"trackferry/internal/store"
	"trackferry/internal/stream"
	"trackferry/internal/takeover"
)

// Songs heard in the browser that shows the page.

// heardFor is how long the address of an online song is used again. A browser asks for a song
// in several pieces.
const heardFor = 20 * time.Minute

type here struct {
	mu    sync.Mutex
	found map[string]*heard
}

type heard struct {
	once  sync.Once
	at    time.Time
	open  stream.Opener
	label string
	err   error
}

// take finds an online song, once for all the pieces of it.
func (h *here) take(key string, find func() (stream.Opener, string, error)) *heard {
	h.mu.Lock()
	for k, x := range h.found {
		if time.Since(x.at) > heardFor {
			delete(h.found, k)
		}
	}
	x := h.found[key]
	if x == nil {
		x = &heard{at: time.Now()}
		if h.found == nil {
			h.found = map[string]*heard{}
		}
		h.found[key] = x
	}
	h.mu.Unlock()
	x.once.Do(func() { x.open, x.label, x.err = find() })
	if x.err != nil {
		h.drop(key, x)
	}
	return x
}

func (h *here) drop(key string, x *heard) {
	h.mu.Lock()
	defer h.mu.Unlock()
	if h.found[key] == x {
		delete(h.found, key)
	}
}

// hereAudio sends a song to the browser: ?track= one of the library, ?online= one a search has
// shown. index=1 gives a browser that cannot find its way in FLAC one that says where what is.
func (s *Server) hereAudio(w http.ResponseWriter, r *http.Request) {
	if key := r.URL.Query().Get("online"); key != "" {
		if len(key) > 200 || s.Dispatcher == nil || s.Dispatcher.Open == nil {
			writeError(w, http.StatusNotFound, "no_audio", "这首放不了")
			return
		}
		x := s.here.take(key, func() (stream.Opener, string, error) {
			// Others may be waiting for it too, so it does not end with this request.
			ctx, cancel := context.WithTimeout(context.WithoutCancel(r.Context()), 20*time.Second)
			defer cancel()
			title, artist := r.URL.Query().Get("title"), r.URL.Query().Get("artist")
			if len(title)+len(artist) > 600 {
				title, artist = "", ""
			}
			f, err := s.Router.TakeOnline(ctx, key, title, artist)
			if err != nil {
				return nil, "", err
			}
			rt := routing.FromOnline(f)
			return s.Dispatcher.Open(rt, online.Player{Browser: true}), rt.Label(), nil
		})
		switch {
		case errors.Is(x.err, online.ErrGone):
			writeError(w, http.StatusNotFound, "gone", x.err.Error())
		case x.err != nil:
			writeError(w, http.StatusBadGateway, "no_audio", "这首放不了："+x.err.Error())
		default:
			s.Stream.ProxyHere(w, r, func(ctx context.Context, rng string) (*http.Response, error) {
				resp, err := x.open(ctx, rng)
				if err != nil && ctx.Err() == nil { // addresses do not last: the next request finds a new one
					s.here.drop(key, x)
				}
				return resp, err
			}, x.label)
		}
		return
	}
	id, _ := strconv.ParseInt(r.URL.Query().Get("track"), 10, 64)
	t, ok := s.Library.Track(id)
	if !ok {
		writeError(w, http.StatusNotFound, "no_track", "曲库里没有这首歌了")
		return
	}
	label := strings.Trim(t.Artist+" - "+t.Title, " -")
	if kbps, _ := strconv.Atoi(r.URL.Query().Get("kbps")); kbps > 0 && s.smaller(t, kbps) {
		// A smaller copy, for a slow connection. Not made: the original, rather than nothing.
		aac := r.URL.Query().Get("codec") == "aac"
		made := s.Stream.HasAt(t.Path, kbps, aac)
		start := time.Now()
		err := s.Stream.SongHereAt(w, r, t.Path, label, kbps, aac)
		switch {
		case err == nil:
			if !made {
				s.Log.Info("转码　网页要小一点的", "歌", label, "码率", kbps, "AAC", aac && s.Stream.AAC(), "用时ms", time.Since(start).Milliseconds())
			}
			return
		case r.Context().Err() != nil: // the browser moved on
			return
		}
		s.Log.Warn("转码　网页要的码率没转成，放原文件", "歌", label, "码率", kbps, "原因", err)
	}
	if err := s.Stream.SongHere(w, r, t.Path, label, r.URL.Query().Get("index") == "1"); err != nil {
		writeError(w, http.StatusNotFound, "no_audio", "这首歌暂时读不到")
	}
}

// smaller reports whether a song at kbps is a real saving over its original: always for a
// lossless one, else when the original is clearly larger (or its rate is unknown).
func (s *Server) smaller(t store.TrackRow, kbps int) bool {
	if !stream.Rate(kbps) {
		return false
	}
	if lossless[t.Format] || stream.Lossless(filepath.Ext(t.Path)) {
		return true
	}
	v := s.trackTech(t)
	return v.Kbps == 0 || v.Kbps > kbps*11/10
}

// hereList lists the songs of something to play through in the browser.
func (s *Server) hereList(w http.ResponseWriter, r *http.Request) {
	q := r.URL.Query()
	type song struct {
		ID         int64  `json:"id"`
		Online     string `json:"online,omitempty"`
		Ref        string `json:"ref,omitempty"`
		Source     string `json:"source,omitempty"`
		Origin     string `json:"origin,omitempty"`
		Title      string `json:"title"`
		Artist     string `json:"artist"`
		Album      string `json:"album,omitempty"`
		Cover      string `json:"cover,omitempty"`
		DurationMS int64  `json:"duration_ms"`
	}
	var list string
	var songs []listSong
	if q.Get("source") == "random" { // what comes after a song that was put on alone
		list = "接着随机放"
		for _, id := range s.following(listrules.Follow) {
			if t, ok := s.Library.Track(id); ok {
				songs = append(songs, listSong{Item: takeover.Item{ID: t.ID, Title: t.Title, Artist: t.Artist}, Album: t.Album, Cover: t.Cover, DurationMS: t.DurationMS})
			}
		}
	} else {
		var ok bool
		if list, songs, ok = s.collectSongs(w, r, q.Get("source"), q.Get("id"), q.Get("name"), nil, q.Get("only"), q.Get("order")); !ok {
			return
		}
	}
	out := make([]song, 0, len(songs))
	for _, x := range songs {
		out = append(out, song{x.ID, x.Online, x.Ref, x.Source, x.Origin, x.Title, x.Artist, x.Album, x.Cover, x.DurationMS})
	}
	key, rules := s.playlistScope(r, q.Get("source"), q.Get("id"))
	resume := s.resumeOf(r.Context(), key, rules, songs)
	writeJSON(w, http.StatusOK, map[string]any{"list": list, "songs": out, "playlist_id": key, "listening": rules, "resume": resume})
}
