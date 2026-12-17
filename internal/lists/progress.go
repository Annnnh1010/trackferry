package lists

import (
	"context"
	"errors"
	"slices"
	"strings"
	"time"

	"golang.org/x/text/collate"
	"golang.org/x/text/language"
	"trackferry/internal/store"
)

type Listening struct {
	Ordered  bool `json:"ordered"`
	Remember bool `json:"remember"`
	ByTitle  bool `json:"by_title"`
}

type Resume struct {
	Ref      string `json:"ref"`
	TrackID  int64  `json:"track_id,omitempty"`
	Online   string `json:"online,omitempty"`
	Title    string `json:"title"`
	Position int64  `json:"position_ms"`
	Index    int    `json:"index"`
}

// PlaylistKey retains the server identity even if library priorities are reordered.
func (s *Service) PlaylistKey(ctx context.Context, id string) string { return s.randomListID(ctx, id) }

func (s *Service) PlaylistListening(ctx context.Context, id string) Listening {
	id = s.PlaylistKey(ctx, id)
	v, _ := s.St.Setting(ctx, "lists.listening:"+id)
	return Listening{Ordered: strings.Contains(v, "o"), Remember: strings.Contains(v, "r"), ByTitle: strings.Contains(v, "t")}
}

func (s *Service) SetPlaylistListening(ctx context.Context, id string, rules Listening) error {
	if fixedOnline(id) {
		return ErrReadOnly
	}
	if _, _, err := s.Playlist(ctx, id); err != nil {
		return err
	}
	id = s.PlaylistKey(ctx, id)
	var flags string
	if rules.Ordered {
		flags += "o"
	}
	if rules.Remember {
		flags += "r"
	}
	if rules.ByTitle {
		flags += "t"
	}
	return s.St.SetSetting(ctx, "lists.listening:"+id, flags)
}

func sortPlaylist(entries []Entry) {
	order := collate.New(language.Chinese, collate.Numeric, collate.IgnoreCase)
	slices.SortStableFunc(entries, func(a, b Entry) int { return order.CompareString(a.Title, b.Title) })
}

func (s *Service) ResumePlaylist(ctx context.Context, id string, entries []Entry) *Resume {
	if !s.PlaylistListening(ctx, id).Remember {
		return nil
	}
	key := s.PlaylistKey(ctx, id)
	progress, err := s.St.PlaylistProgress(ctx, key)
	if err != nil || progress.SessionMS == 0 {
		return nil
	}
	track := progress.TrackID
	if t, ok := s.Lib.Track(track); ok {
		track = t.ID
	}
	found := false
	for i, e := range entries {
		if !found {
			if !(e.Track != nil && track > 0 && e.Track.ID == track || e.Key != "" && e.Key == progress.Online) {
				continue
			}
			found = true
			if progress.Finished {
				continue
			}
		}
		if e.State == StateMissing {
			continue
		}
		out := &Resume{Ref: e.Ref, Title: e.Title, Online: e.Key, Index: i}
		if e.Track != nil {
			out.TrackID = e.Track.ID
		}
		if !progress.Finished {
			out.Position = progress.Position
		}
		return out
	}
	return nil
}

func (s *Service) RecordPlaylistProgress(ctx context.Context, id string, p store.PlaylistProgress) error {
	if len(id) > 512 || id == "" || (p.TrackID <= 0) == (p.Online == "") || len(p.Online) > 512 || p.Position < 0 || p.Position > (7*24*time.Hour).Milliseconds() ||
		p.SessionMS <= 0 || p.SampleMS < p.SessionMS || p.SampleMS > time.Now().Add(time.Minute).UnixMilli() {
		return errors.New("播放进度无效")
	}
	if !s.PlaylistListening(ctx, id).Remember {
		return nil
	}
	return s.St.SavePlaylistProgress(ctx, s.PlaylistKey(ctx, id), p)
}
