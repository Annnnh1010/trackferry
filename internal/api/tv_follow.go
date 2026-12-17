package api

import (
	"net/http"
	"time"

	"trackferry/internal/live"
	"trackferry/internal/online"
	"trackferry/internal/store"
	"trackferry/internal/tv"
)

// 跟随显示（#57）：电视不出声，只跟着另一台设备显示封面、进度和歌词。
// 声音在小爱音箱或另一台电视上，这里只给出那台设备此刻在放什么、放到哪。

// followView is one device a television can follow, and what it plays now.
type followView struct {
	ID   string `json:"id"`
	Name string `json:"name"`
	Kind string `json:"kind"` // speaker | tv
	// State: playing | paused | idle (nothing of ours on) | offline (not heard from lately).
	State      string   `json:"state"`
	Song       *tvTrack `json:"song,omitempty"`
	PositionMS int64    `json:"position_ms"` // where the song is at the moment of the answer
	DurationMS int64    `json:"duration_ms"`
}

// tvFollowList lists every device this television can follow, playing ones first.
func (s *Server) tvFollowList(w http.ResponseWriter, r *http.Request) {
	self, _ := r.Context().Value(tvDeviceKey{}).(string)
	out := s.follows(r, self)
	playing := make([]followView, 0, len(out))
	rest := make([]followView, 0, len(out))
	for _, v := range out {
		if v.State == "playing" || v.State == "paused" {
			playing = append(playing, v)
		} else {
			rest = append(rest, v)
		}
	}
	writeJSON(w, http.StatusOK, map[string]any{"devices": append(playing, rest...)})
}

// tvFollowOne is what one device plays now. The television asks every second or two and
// moves its clock on by itself in between, so a drift never lasts.
func (s *Server) tvFollowOne(w http.ResponseWriter, r *http.Request) {
	self, _ := r.Context().Value(tvDeviceKey{}).(string)
	id := r.PathValue("id")
	for _, v := range s.follows(r, self) {
		if v.ID == id {
			writeJSON(w, http.StatusOK, v)
			return
		}
	}
	writeError(w, http.StatusNotFound, "not_found", "这台设备不在了")
}

func (s *Server) follows(r *http.Request, self string) []followView {
	now := time.Now()
	out := []followView{}
	if s.Live != nil && s.Store != nil {
		if devs, err := s.Store.Devices(r.Context()); err == nil {
			flows := s.Live.Flows()
			for _, d := range devs {
				if !d.InAccount {
					continue
				}
				v := speakerFollow(flows, d.DeviceID, now)
				v.ID, v.Name, v.Kind = d.DeviceID, firstNonEmpty(d.Alias, d.Name), "speaker"
				if v.Song != nil && v.Song.ID > 0 && s.Library != nil {
					if t, ok := s.Library.Track(v.Song.ID); ok {
						full := tvTrackFrom(t)
						v.Song = &full
						if v.DurationMS == 0 {
							v.DurationMS = t.DurationMS
						}
					}
				}
				out = append(out, v)
			}
		}
	}
	if s.Remote != nil && s.Store != nil {
		if devs, err := s.Store.TVs(r.Context()); err == nil {
			for _, d := range devs {
				if d.ID == self {
					continue // 跟着自己没有意义
				}
				p, online := s.Remote.State(d.ID, false)
				v := tvFollow(p, online, now)
				v.ID, v.Name, v.Kind = d.ID, d.Name, "tv"
				if v.Song != nil && s.Library != nil {
					if rows := s.tvMetadata([]tv.Ref{p.Current}); len(rows) == 1 {
						v.Song = &rows[0]
					}
				}
				out = append(out, v)
			}
		}
	}
	return out
}

// speakerFollow reads what a speaker plays from the server's own record of its run: the song we
// sent and the clock the takeover keeps, which stops while the speaker pauses or 小爱 talks.
func speakerFollow(flows []live.Flow, device string, now time.Time) followView {
	v := followView{State: "idle"}
	for i := len(flows) - 1; i >= 0; i-- {
		f := flows[i]
		if f.DeviceID != device {
			continue
		}
		song := runSong(f.Run)
		if song == nil {
			continue // a question to 小爱 or a test, not one of our songs
		}
		if f.Done || f.Player == nil || f.Player.Phase == "" {
			return v // the newest song of this speaker is over, or not begun
		}
		p := f.Player
		v.Song = &tvTrack{ID: song.TrackID, Online: song.Online, Title: song.Title, Artist: song.Artist, Album: song.Album, Cover: song.Cover, DurationMS: song.DurationMS}
		if song.TrackID <= 0 {
			// 在线歌带上出自哪家，跟随页和播放页一样显示来源和服务器角标
			_, _, named := online.ByName(song.Online)
			v.Song.Source, v.Song.Origin, v.Song.ByName = song.Source, song.Origin, named
		}
		v.DurationMS = song.DurationMS
		if v.DurationMS == 0 && p.Duration > 0 {
			v.DurationMS = p.Duration
		}
		v.PositionMS = p.Elapsed
		if p.Phase == "playing" {
			v.State = "playing"
			v.PositionMS += max(0, now.UnixMilli()-p.AtMS)
		} else {
			v.State = "paused"
		}
		if v.DurationMS > 0 {
			v.PositionMS = min(v.PositionMS, v.DurationMS)
		}
		return v
	}
	return v
}

// runSong is the song of a takeover run as the live view carries it.
func runSong(run any) *store.Song {
	switch r := run.(type) {
	case store.TakeoverRun:
		return r.Song
	case *store.TakeoverRun:
		if r != nil {
			return r.Song
		}
	}
	return nil
}

// tvFollow reads what another TrackFerry television plays from what it last reported.
func tvFollow(p tv.Playback, online bool, now time.Time) followView {
	v := followView{State: "idle"}
	if !online {
		v.State = "offline"
		return v
	}
	if p.Count == 0 || p.Current.ID <= 0 && p.Current.Online == "" {
		return v
	}
	v.Song = &tvTrack{ID: p.Current.ID, Online: p.Current.Online, Title: p.Current.Title, Artist: p.Current.Artist}
	v.DurationMS, v.PositionMS = p.Duration, p.Position
	switch p.Phase {
	case "playing":
		v.State = "playing"
		v.PositionMS += max(0, now.UnixMilli()-p.At)
	case "paused", "buffering":
		v.State = "paused"
	default:
		v.State, v.Song, v.PositionMS, v.DurationMS = "idle", nil, 0, 0
	}
	if v.DurationMS > 0 {
		v.PositionMS = min(v.PositionMS, v.DurationMS)
	}
	return v
}
