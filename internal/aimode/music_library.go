package aimode

import (
	"context"
	"errors"
	"fmt"
	"slices"
	"strings"

	"trackferry/internal/cast"
	"trackferry/internal/library"
	"trackferry/internal/listrules"
	"trackferry/internal/names"
	"trackferry/internal/online"
	"trackferry/internal/routing"
	"trackferry/internal/store"
	"trackferry/internal/stream"
	"trackferry/internal/takeover"
	"trackferry/internal/tv"
	"trackferry/internal/xiaomi"
)

// MusicTools connects the model's read-only lookup to the same catalog and queues as the UI.
type MusicTools struct {
	Store      *store.Store
	Router     *routing.Router
	Dispatcher *takeover.Dispatcher
	Remote     *tv.Remote
	Cast       *cast.Manager
	Streams    *stream.Server
	TV         bool
}

type musicBackend interface {
	lookup(context.Context, []songGuess, bool) searchResult
	outputs(context.Context) ([]musicOutput, error)
	submit(context.Context, musicAction) error
}

type MusicTrack struct {
	Title  string `json:"title"`
	Artist string `json:"artist"`
	Album  string `json:"album,omitempty"`
	Source string `json:"source"`
	id     int64
	route  *routing.Route
}

type musicOutput struct {
	id, name, alias, kind string
	ready                 bool
}

type searchResult struct {
	tracks            []MusicTrack
	unreadable        bool
	onlineFailed      bool
	onlineUnavailable bool
	onlineChecks      []string
}

func (m *MusicTools) lookup(ctx context.Context, guesses []songGuess, allowOnline bool) searchResult {
	var result searchResult
	seen := map[string]bool{}
	for _, g := range guesses {
		if ctx.Err() != nil {
			return result
		}
		found := m.Router.Library.Song(g.Title, g.Artist, g.Title+" "+g.Version)
		for _, song := range found.Matches {
			if !sameVersion(song, g) {
				continue
			}
			route, ok := m.Router.Next(song.ID, "")
			if !ok {
				result.unreadable = true
				continue
			}
			identity := names.Norm(song.Title) + "\x00" + names.Norm(song.Artist) + "\x00" + names.Norm(song.Album)
			if seen[identity] {
				continue
			}
			seen[identity] = true
			result.tracks = append(result.tracks, MusicTrack{Title: song.Title, Artist: song.Artist, Album: song.Album, Source: "library", id: song.ID, route: route})
			if len(result.tracks) >= 5 {
				return result
			}
		}
	}
	if len(result.tracks) > 0 || !allowOnline {
		return result
	}
	if m.Router.Online == nil || !slices.ContainsFunc(m.Router.Online.Health(), func(h online.Health) bool { return h.Enabled }) {
		result.onlineUnavailable = true
		result.onlineChecks = []string{"没有启用的在线音源"}
		return result
	}
	for _, g := range guesses {
		if ctx.Err() != nil {
			return result
		}
		found, outcomes := m.Router.Online.Find(ctx, []online.Reading{{Title: g.Title, Artist: g.Artist}}, g.Version)
		for _, outcome := range outcomes {
			if outcome.State != online.StateDisabled {
				result.onlineChecks = append(result.onlineChecks, fmt.Sprintf("%s · %s · %s · %d 毫秒", onlineName(outcome.Source), g.Title, onlineStatus(outcome.State), outcome.MS))
			}
			switch outcome.State {
			case online.StateRestricted, online.StateError, online.StateTimeout, online.StateOpen:
				result.onlineFailed = true
			}
		}
		if found == nil || found.Near || g.Artist != "" && !names.ArtistMatch(found.Candidate.Artist, g.Artist) {
			continue
		}
		c := found.Candidate
		if !sameVersion(library.Match{TrackRow: store.TrackRow{Title: c.Title, Album: c.Album}}, g) {
			continue
		}
		key := names.Norm(c.Title) + "\x00" + names.Norm(c.Artist) + "\x00" + names.Norm(c.Album)
		if seen[key] {
			continue
		}
		seen[key] = true
		result.tracks = append(result.tracks, MusicTrack{Title: c.Title, Artist: c.Artist, Album: c.Album, Source: c.Source, route: routing.FromOnline(found)})
	}
	return result
}

func onlineName(source string) string {
	switch source {
	case "kuwo":
		return "酷我"
	case "kugou":
		return "酷狗"
	case "migu":
		return "咪咕"
	case "netease":
		return "网易云音乐"
	}
	return source
}

func onlineStatus(state string) string {
	switch state {
	case online.StateHit:
		return "已找到可播版本"
	case online.StateMiss:
		return "未匹配"
	case online.StateRestricted:
		return "受限或仅试听"
	case online.StateTimeout:
		return "超时"
	case online.StateOpen, online.StateSkipped:
		return "暂未查询"
	case online.StateError:
		return "请求失败"
	}
	return state
}

func sameVersion(song library.Match, guess songGuess) bool {
	plain, _ := names.SplitTitle(song.Title)
	if names.Norm(song.Title) != names.Norm(guess.Title) && names.Norm(plain) != names.Norm(guess.Title) {
		return false
	}
	version := names.Norm(guess.Version)
	if version == "" {
		return true
	}
	label := song.Title + " " + song.Album
	if version == "原唱" || version == "原版" || version == "录音室版" {
		return names.VersionPenalty(label, "原唱") == 0
	}
	switch version {
	case "live", "现场版", "现场", "演唱会版", "演唱会":
		return mentions(label, "live", "现场", "演唱会")
	default:
		return strings.Contains(names.Norm(label), strings.TrimSuffix(version, "版"))
	}
}

func (m *MusicTools) outputs(ctx context.Context) ([]musicOutput, error) {
	devices, err := m.Store.Devices(ctx)
	if err != nil {
		return nil, err
	}
	out := make([]musicOutput, 0, len(devices))
	for _, d := range devices {
		if !d.InAccount {
			continue
		}
		name := d.Alias
		if name == "" {
			name = d.Name
		}
		out = append(out, musicOutput{d.DeviceID, name, d.Name, "speaker", d.Mode != store.ModeOff && d.Presence == "online"})
	}
	if m.TV && m.Remote != nil {
		tvs, err := m.Store.TVs(ctx)
		if err != nil {
			return nil, err
		}
		for _, d := range tvs {
			_, on := m.Remote.State(d.ID, false)
			out = append(out, musicOutput{d.ID, d.Name, "", "tv", on})
		}
	}
	if m.Cast != nil && m.Remote != nil {
		for _, d := range m.Cast.On() {
			_, on := m.Remote.State(d.ID, false)
			out = append(out, musicOutput{d.ID, d.Name, "", d.Kind, on})
		}
	}
	return out, nil
}

var (
	errMusicQueue  = errors.New("目标设备没有正在播放的队列")
	errMusicOutput = errors.New("目标设备未接入或已离线")
)

func (m *MusicTools) submit(ctx context.Context, a musicAction) error {
	if err := ctx.Err(); err != nil {
		return err
	}
	track, output := a.track, a.output
	route := track.route
	if track.id > 0 {
		var ok bool
		route, ok = m.Router.Next(track.id, "")
		if !ok {
			return errors.New("这首歌现在读不到")
		}
	} else {
		if route == nil || route.Online == "" || m.Router.Online == nil || !m.Router.Online.Enabled(route.Source) {
			return errors.New("这个在线音源暂时不可用")
		}
		found, err := m.Router.Online.Take(ctx, route.Online)
		if err != nil {
			return err
		}
		route = routing.FromOnline(found)
	}
	if output.kind == "speaker" {
		d, err := m.Store.Device(ctx, output.id)
		if err != nil || !d.InAccount || d.Mode == store.ModeOff || d.Presence != "online" {
			return errMusicOutput
		}
		if err = m.Streams.Ready(); err != nil {
			return errors.New("音箱还没有可用的 NAS 取流地址")
		}
		// 会转 MP3 的音箱优先换成同一录音的现成 MP3，避免不必要的实时转码。
		if track.id > 0 && xiaomi.WantsMP3(d.Hardware, d.MP3, d.MP3Off) {
			if alt, ok := m.Router.Library.FindRecordingMP3(track.id, m.Router.Openable); ok && alt.ID != track.id {
				if altRoute, ok := m.Router.Next(alt.ID, ""); ok {
					track.id, route = alt.ID, altRoute
				}
			}
		}
		if a.next {
			if err := ctx.Err(); err != nil {
				return err
			}
			if track.id > 0 {
				if m.Dispatcher.QueueTrack(output.id, track.id, true) {
					return nil
				}
				return errMusicQueue
			}
			queued, err := m.Dispatcher.Want(output.id, takeover.Wish{Title: track.Title, Artist: track.Artist, Route: func(ctx context.Context) (*routing.Route, error) { return m.Dispatcher.Online(ctx, route.Online) }})
			if err == nil && !queued {
				return errMusicQueue
			}
			return err
		}
		_, err = m.Dispatcher.Push(ctx, d, route)
		return err
	}
	if m.Remote == nil {
		return errMusicOutput
	}
	p, on := m.Remote.State(output.id, false)
	if !on {
		return errMusicOutput
	}
	items := []tv.Ref{{ID: track.id, Online: route.Online, Title: track.Title, Artist: track.Artist}}
	command := tv.Command{Action: "load", Items: items}
	if a.next {
		if p.Count == 0 || p.Entry == "" {
			return errMusicQueue
		}
		command.Action, command.QueueMode, command.Revision, command.Entry = "insert", "next", p.Revision, p.Entry
	} else {
		for _, id := range takeover.Following(ctx, m.Store, m.Router.Library, listrules.Follow) {
			if id != track.id {
				command.Items = append(command.Items, tv.Ref{ID: id})
			}
		}
	}
	if err := ctx.Err(); err != nil {
		return err
	}
	_, err := m.Remote.Submit(output.id, command)
	if errors.Is(err, tv.ErrOffline) {
		return errMusicOutput
	}
	return err
}
