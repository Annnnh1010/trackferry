package api

import (
	"fmt"
	"net/http"
	"path/filepath"
	"strconv"
	"strings"

	"trackferry/internal/audio"
	"trackferry/internal/library"
	"trackferry/internal/online"
	"trackferry/internal/store"
	"trackferry/internal/subsonic"
)

// techView is what a song really plays as, said the same way on every screen.
type techView struct {
	online.Tech
	Tier  string `json:"tier"`  // hires | lossless | high | standard | ""
	Label string `json:"label"` // "FLAC 24bit 96kHz", "MP3 320k"
	Known bool   `json:"known"` // read from the audio; false: only the format is known
	// From is the original's label when this is a smaller copy made of it.
	From string `json:"from,omitempty"`
	// Where a library song is kept: folder | feiniu | server; Brand is the server's software.
	Origin     string `json:"origin,omitempty"`
	OriginName string `json:"origin_name,omitempty"`
	Brand      string `json:"brand,omitempty"`
	// Upstream 表示 Subsonic 服务器条目的来源分类标识。
	Upstream string `json:"upstream,omitempty"`
	// Source 是在线歌实际从哪个音源放的：按键要的那家关着、换了别家代放时才写。
	Source string `json:"source,omitempty"`
}

// keptIn says where a library song is kept, for the page to name its source.
func (s *Server) keptIn(v *techView, t store.TrackRow) {
	switch srv := s.Library.ServerOf(t.Path); {
	case t.GUID == "":
		v.Origin, v.OriginName = "folder", "音乐文件夹"
	case srv == nil:
	case srv.Kind() == library.KindFeiniu:
		v.Origin, v.OriginName = "feiniu", srv.Name()
	default:
		v.Origin, v.OriginName, v.Brand = "server", srv.Name(), srv.Kind()
	}
}

var lossless = map[string]bool{"flac": true, "wav": true, "alac": true}

func viewOf(t online.Tech, known bool) techView {
	v := techView{Tech: t, Known: known}
	f := strings.ToUpper(t.Format)
	switch {
	case lossless[t.Format]:
		v.Tier = "lossless"
		if t.Bits > 16 || t.SampleRate > 48000 {
			v.Tier = "hires"
		}
		v.Label = f
		if t.Bits > 0 {
			v.Label += fmt.Sprintf(" %dbit", t.Bits)
		}
		if t.SampleRate > 0 {
			v.Label += " " + strings.TrimSuffix(strconv.FormatFloat(float64(t.SampleRate)/1000, 'f', 1, 64), ".0") + "kHz"
		}
	case t.Kbps > 0:
		v.Tier = "standard"
		if t.Kbps >= 256 {
			v.Tier = "high"
		}
		v.Label = fmt.Sprintf("%s %dk", f, t.Kbps)
	default:
		v.Label = f
	}
	return v
}

// tech says what a song plays as: ?track=<id> for the library, ?online=<key> for an online song.
func (s *Server) tech(w http.ResponseWriter, r *http.Request) {
	q := r.URL.Query()
	if id, err := strconv.ParseInt(q.Get("track"), 10, 64); err == nil && id > 0 {
		t, ok := s.Library.Track(id)
		if !ok {
			writeError(w, http.StatusNotFound, "no_track", "曲库里没有这首歌了")
			return
		}
		v := s.trackTech(t)
		// ?kbps: what a browser that asked for that rate plays, once the copy is made.
		aac := q.Get("codec") == "aac"
		if kbps, _ := strconv.Atoi(q.Get("kbps")); kbps > 0 && s.smaller(t, kbps) && s.Stream.HasAt(t.Path, kbps, aac) {
			made := onlineTech(kbps, 44100)
			if aac && s.Stream.AAC() {
				made.Format = "aac"
			}
			c := viewOf(made, true)
			c.From = v.Label
			if c.From == "" {
				c.From = "原文件"
			}
			v = c
		}
		s.keptIn(&v, t)
		writeJSON(w, http.StatusOK, v)
		return
	}
	key := q.Get("online")
	if key == "" || len(key) > 512 {
		writeError(w, http.StatusBadRequest, "bad_request", "要 track 或 online")
		return
	}
	// 别家代放的：按实际放的那一份说来源和规格。
	played, playedOrigin := "", ""
	if c, ok := s.Router.Online.PlayedAs(key); ok {
		key, played, playedOrigin = c.Source+":"+c.ID, c.Source, c.Origin
	}
	candTech, upstream, hasCand := s.Router.Online.CandidateMeta(key)
	if upstream == "" {
		upstream = playedOrigin
	}
	if upstream == "" {
		if source, id, ok := strings.Cut(key, ":"); ok && strings.HasPrefix(source, subsonic.Prefix) {
			if s.Subsonic != nil {
				upstream = s.Subsonic.ResolveIDOrigin(source, id)
			} else {
				upstream = subsonic.ResolveIDOrigin("", id)
			}
		}
	}
	if t, ok := s.Router.Online.TechOf(key); ok {
		v := viewOf(t, true)
		v.Upstream, v.Source = upstream, played
		writeJSON(w, http.StatusOK, v)
		return
	}
	if source, id, ok := strings.Cut(key, ":"); ok && s.Cache != nil {
		if t, ok := s.Cache.Tech(source, id); ok {
			v := viewOf(t, true)
			v.Upstream, v.Source = upstream, played
			writeJSON(w, http.StatusOK, v)
			return
		}
	}
	if hasCand && candTech.Format != "" {
		v := viewOf(candTech, candTech.Kbps > 0 || candTech.SampleRate > 0)
		v.Upstream, v.Source = upstream, played
		writeJSON(w, http.StatusOK, v)
		return
	}
	v := viewOf(online.Tech{Format: "mp3"}, false)
	v.Upstream, v.Source = upstream, played
	writeJSON(w, http.StatusOK, v)
}

func (s *Server) trackTech(t store.TrackRow) techView {
	tt := online.Tech{Format: t.Format, SampleRate: t.SampleRate, Bits: t.Bits}
	if t.GUID == "" && !strings.HasPrefix(t.Path, library.RemotePrefix) {
		// The folder's own file: read its frames for the real bit rate.
		ext := strings.ToLower(filepath.Ext(t.Path))
		if !filepath.IsLocal(filepath.FromSlash(t.Path)) {
			return viewOf(tt, false)
		}
		if m, err := audio.ReadFile(filepath.Join(s.Config.MusicDir, filepath.FromSlash(t.Path)), ext); err == nil {
			tt.Kbps = m.Kbps
			if m.SampleRate > 0 {
				tt.SampleRate = m.SampleRate
			}
		}
	}
	if tt.Kbps == 0 && t.Size > 0 && t.DurationMS > 0 {
		tt.Kbps = int(t.Size * 8 / t.DurationMS) // the file's size over its length
	}
	if lossless[t.Format] {
		return viewOf(tt, t.Bits > 0 && t.SampleRate > 0)
	}
	return viewOf(tt, tt.Kbps > 0)
}

func onlineTech(kbps, rate int) online.Tech {
	return online.Tech{Format: "mp3", Kbps: kbps, SampleRate: rate, Bits: 16}
}
