package api

import (
	"context"
	"errors"
	"net/http"
	"strconv"
	"strings"
	"time"

	"trackferry/internal/live"
	"trackferry/internal/store"
	"trackferry/internal/stream"
	"trackferry/internal/takeover"
	"trackferry/internal/xiaomi"
)

// takeoverTest interrupts Xiao AI on one speaker and plays a test sound through the same
// loop a real takeover uses. It works while the
// takeover mode itself is still locked; it only needs the speaker to be enabled.
func (s *Server) takeoverTest(w http.ResponseWriter, r *http.Request) {
	if s.Engine == nil || s.Stream == nil {
		writeError(w, http.StatusServiceUnavailable, "unavailable", "这个版本没有接管功能")
		return
	}
	var req struct {
		Source  string `json:"source"` // tone | library | track
		TrackID int64  `json:"track_id"`
	}
	if !readJSON(w, r, &req) {
		return
	}
	if req.Source != "tone" && req.Source != "library" && req.Source != "track" {
		writeError(w, http.StatusBadRequest, "bad_source", "source 只能是 tone、library 或 track")
		return
	}
	d, ok := s.target(w, r)
	if !ok {
		return
	}
	var h *stream.Handle
	var err error
	var song *store.Song
	kind := "test"
	length := time.Duration(0) // only the tone is stopped by the clock
	wantsMP3 := xiaomi.WantsMP3(d.Hardware, d.MP3, d.MP3Off)
	convertedMP3 := false
	openSong := func(rel, label string, dur time.Duration) (*stream.Handle, bool, error) {
		if wantsMP3 {
			ctx, cancel := context.WithTimeout(r.Context(), 90*time.Second)
			h, merr := s.Stream.SongMP3(ctx, rel, label, dur)
			cancel()
			if merr == nil {
				return h, true, nil
			}
			if !errors.Is(merr, stream.ErrNotLossless) && !errors.Is(merr, stream.ErrNoConverter) {
				s.Log.Warn("转码　测试音频没转成，改放原文件", "音箱", d.Name, "原因", merr)
			}
		}
		h, serr := s.Stream.Song(rel, label, dur)
		return h, false, serr
	}
	if req.Source == "tone" {
		if h, err = s.Stream.ToneFor(wantsMP3); err == nil {
			length = h.Duration
		}
	} else if req.Source == "track" {
		t, ok := store.TrackRow{}, false
		if s.Library != nil {
			t, ok = s.Library.Track(req.TrackID)
		}
		if !ok {
			writeError(w, http.StatusNotFound, "no_track", "曲库里没有这首歌了")
			return
		}
		kind = "push"
		song = &store.Song{TrackID: t.ID, Title: t.Title, Artist: t.Artist, Album: t.Album, Cover: t.Cover, DurationMS: t.DurationMS}
		h, convertedMP3, err = openSong(t.Path, strings.Trim(t.Artist+" - "+t.Title, " -"), time.Duration(t.DurationMS)*time.Millisecond)
		if song != nil {
			song.MP3 = convertedMP3
		}
	} else if s.Library != nil && s.Library.Size() > 0 {
		m, _ := s.Library.Random()
		h, convertedMP3, err = openSong(m.Path, strings.Trim(m.Artist+" - "+m.Title, " -"), time.Duration(m.DurationMS)*time.Millisecond)
	} else {
		var rel string
		if rel, err = s.Stream.RandomFile(); err == nil {
			h, convertedMP3, err = openSong(rel, "", 0)
		}
	}
	if err != nil {
		writeError(w, http.StatusConflict, "no_audio", "准备测试音频失败："+err.Error())
		return
	}
	if song != nil && s.Played != nil {
		s.Played(d.DeviceID, song.Title, song.Artist, song.TrackID)
	}
	tr := s.Live.Begin(live.Flow{Kind: kind, DeviceID: d.DeviceID, Device: firstNonEmpty(d.Alias, d.Name), Said: h.Label})
	takeover.Follow(h, tr)
	var ended func(takeover.End)
	var release func()
	if song != nil && s.Dispatcher != nil {
		ended = s.Dispatcher.After(d.DeviceID, d.Hardware, song.TrackID, nil, true)
		h.HoldReplays()
		release = h.Release
	}
	track := takeover.Track{URL: h.URL, Label: h.Label, Fetched: h.Fetched(), Restarted: h.Restarted(), Release: release, Duration: length,
		Length: h.Duration, Lost: h.Lost, Resume: takeover.RoutedResumer(h, tr, s.Store, d.DeviceID, s.Stream), Seekable: h.Seekable(), MP3: convertedMP3}
	takeover.ApplyTrackRoute(&track, h, d, s.Stream)
	run, err := s.Engine.Start(r.Context(), takeover.Request{DeviceID: d.DeviceID, Hardware: d.Hardware, Kind: kind, Trace: tr, Song: song, Ended: ended,
		Track: track})
	if err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	s.Log.Info("接管　开始测试", "音箱", d.Name, "音频", req.Source, "记录", run.ID)
	run.DeviceName = firstNonEmpty(d.Alias, d.Name)
	writeJSON(w, http.StatusAccepted, run)
}

func (s *Server) takeoverRuns(w http.ResponseWriter, r *http.Request) {
	limit, _ := strconv.Atoi(r.URL.Query().Get("limit"))
	runs, err := s.Store.Runs(r.Context(), limit)
	if err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"runs": runs, "stream_ready": s.Stream != nil && s.Stream.Ready() == nil})
}

func firstNonEmpty(v ...string) string {
	for _, x := range v {
		if x != "" {
			return x
		}
	}
	return ""
}
