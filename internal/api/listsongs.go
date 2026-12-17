package api

import (
	"context"
	"net/http"
	"slices"
	"time"

	"trackferry/internal/lists"
	"trackferry/internal/online"
	"trackferry/internal/store"
	"trackferry/internal/takeover"
)

func (s *Server) playlistScope(r *http.Request, source, id string) (key string, rules lists.Listening) {
	if s.Lists == nil || id == "" {
		return
	}
	switch source {
	case "playlist":
		key = s.Lists.PlaylistKey(r.Context(), id)
	case "album":
		key = lists.AlbumKey(id)
	default:
		return
	}
	rules = s.Lists.PlaylistListening(r.Context(), key)
	return
}

// listSong is one song of something played through: a song of the library (ID) or an online one
// (Online, with its title and artist to find it elsewhere when its own copy cannot be had).
type listSong struct {
	takeover.Item
	Ref        string // what the list calls it, so a song not in the library can be started from
	Source     string // the platform an online song is from
	Origin     string // Subsonic 服务器条目的来源分类标识
	Album      string
	Cover      string
	DurationMS int64
}

// collectSongs lists what plays through, in its order: for a playlist, a chart or the favourites,
// the songs of the library and the online ones together, as the list shows them. A song neither
// the library nor any platform has is left out. Every output — this browser, a speaker, a
// television — plays the same list from this. only "library" keeps the library's songs of it.
func (s *Server) collectSongs(w http.ResponseWriter, r *http.Request, source, id, name string, picks []int64, only, order string) (list string, songs []listSong, ok bool) {
	var es []lists.Entry
	switch {
	case source == "playlist":
		if !s.hasLists(w) {
			return
		}
		ctx, cancel := context.WithTimeout(r.Context(), 15*time.Second)
		defer cancel()
		l, all, err := s.Lists.Playlist(ctx, id)
		if err != nil {
			listError(w, err)
			return
		}
		list = l.Title()
		es = all
	case source == "favorites" && s.Lists != nil:
		all, _, err := s.Lists.FavoritesView(r.Context(), id)
		if err != nil {
			listError(w, err)
			return
		}
		slices.Reverse(all)
		list, es = "我的收藏", all
	default:
		var ids []int64
		if list, ids, ok = s.collect(w, r, source, id, name, picks, order); !ok {
			return
		}
		for _, id := range ids {
			if t, ok := s.Library.Track(id); ok {
				songs = append(songs, listSong{Item: takeover.Item{ID: t.ID, Title: t.Title, Artist: t.Artist}, Album: t.Album, Cover: t.Cover, DurationMS: t.DurationMS})
			}
		}
		return list, songs, len(songs) > 0
	}
	// What the list keeps of its online songs is what finds them when their turn comes.
	s.Lists.Prepare(context.WithoutCancel(r.Context()), es)
	seenID, seenKey := map[int64]bool{}, map[string]bool{}
	for _, e := range es {
		switch {
		case e.State == lists.StateLibrary && e.Track != nil:
			t := *e.Track
			if seenID[t.ID] {
				continue
			}
			seenID[t.ID] = true
			songs = append(songs, listSong{Item: takeover.Item{ID: t.ID, Title: t.Title, Artist: t.Artist}, Ref: e.Ref, Album: t.Album, Cover: t.Cover, DurationMS: t.DurationMS})
		case e.State == lists.StateOnline && e.Key != "" && only != "library":
			if seenKey[e.Key] {
				continue
			}
			seenKey[e.Key] = true
			songs = append(songs, listSong{Item: takeover.Item{Online: e.Key, Title: e.Title, Artist: e.Artist}, Ref: e.Ref, Source: e.Source, Origin: e.Origin, Album: e.Album, Cover: e.Cover, DurationMS: e.DurationMS})
		}
	}
	if s.Router != nil && s.Router.Online != nil {
		var order []online.Want
		for _, x := range songs {
			if x.Online != "" {
				order = append(order, online.Want{Key: x.Online, Title: x.Title, Artist: x.Artist})
			} else {
				order = append(order, online.Want{}) // a library song: nothing to get ready
			}
		}
		s.Router.Online.Follow(order)
	}
	if only == "library" {
		list += "里曲库有的"
	}
	if len(songs) == 0 {
		writeError(w, http.StatusNotFound, "empty", list+"里没有可放的歌")
		return
	}
	return list, songs, true
}

// startOf is where a list starts: the song named by its ref or its library id; -1 when neither
// was given. ok is false when the song named is no longer there.
func startOf(songs []listSong, ref string, track int64) (int, bool) {
	if ref == "" && track == 0 {
		return -1, true
	}
	for i, x := range songs {
		if ref != "" && x.Ref == ref || ref == "" && track != 0 && x.ID == track {
			return i, true
		}
	}
	if ref != "" && track != 0 { // the list was read again since: the library's copy still names it
		for i, x := range songs {
			if x.ID == track {
				return i, true
			}
		}
	}
	return 0, false
}

func (s *Server) resumeOf(ctx context.Context, key string, rules lists.Listening, songs []listSong) *lists.Resume {
	if s.Lists == nil || key == "" || !rules.Remember {
		return nil
	}
	entries := make([]lists.Entry, 0, len(songs))
	for _, song := range songs {
		e := lists.Entry{Ref: song.Ref, Title: song.Title, Key: song.Online, State: lists.StateOnline}
		if song.ID > 0 {
			e.State = lists.StateLibrary
			e.Track = &store.TrackRow{ID: song.ID, DurationMS: song.DurationMS}
		}
		entries = append(entries, e)
	}
	return s.Lists.ResumePlaylist(ctx, key, entries)
}

func resumeStart(songs []listSong, resume *lists.Resume) (int, int64, bool) {
	if resume == nil {
		return -1, 0, false
	}
	if resume.Index >= 0 && resume.Index < len(songs) {
		song := songs[resume.Index]
		if resume.TrackID > 0 && song.ID == resume.TrackID || resume.Online != "" && song.Online == resume.Online {
			return resume.Index, resume.Position, true
		}
	}
	if at, found := startOf(songs, resume.Ref, resume.TrackID); found && at >= 0 {
		return at, resume.Position, true
	}
	if resume.Online != "" {
		for i, song := range songs {
			if song.Online == resume.Online {
				return i, resume.Position, true
			}
		}
	}
	return -1, 0, false
}

func itemsOf(songs []listSong) []takeover.Item {
	out := make([]takeover.Item, len(songs))
	for i, x := range songs {
		out[i] = x.Item
	}
	return out
}
