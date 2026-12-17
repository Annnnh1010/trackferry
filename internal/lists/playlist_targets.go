package lists

import (
	"context"
	"errors"
	"fmt"
	"slices"
	"strings"
	"sync"
	"time"
	"unicode/utf8"

	"trackferry/internal/library"
)

// PlaylistInventory contains independently routed playlists and names the sources that failed.
func (s *Service) PlaylistInventory(ctx context.Context) ([]List, []PlaylistSource, error) {
	local, err := s.localPlaylists(ctx)
	if err != nil {
		return nil, nil, err
	}
	servers := s.Lib.On(ctx)
	type result struct {
		lists []List
		err   error
	}
	parts := make([]result, len(servers))
	var wg sync.WaitGroup
	for i, server := range servers {
		wg.Go(func() {
			c, cancel := context.WithTimeout(ctx, 4*time.Second)
			defer cancel()
			parts[i].lists, parts[i].err = remotePlaylists(c, server)
		})
	}
	wg.Wait()
	all := local
	var unavailable []PlaylistSource
	for i, part := range parts {
		if part.err != nil {
			server := servers[i]
			unavailable = append(unavailable, PlaylistSource{ID: server.Kind(), Name: server.Name()})
			continue
		}
		all = append(all, part.lists...)
	}
	return all, unavailable, nil
}

func exactPlaylistName(a, b string) bool {
	return strings.EqualFold(strings.Join(strings.Fields(a), " "), strings.Join(strings.Fields(b), " "))
}

func playlistSource(id string) string {
	if source, _, ok := strings.Cut(id, "~"); ok {
		return source
	}
	if _, ok := localID(id); ok {
		return HomeLocal
	}
	return ""
}

func (s *Service) playlistLocation(id string) string {
	source := playlistSource(id)
	if source == HomeLocal {
		return favoriteLocalName
	}
	if r := s.Lib.ServerKind(source); r != nil {
		return r.Name()
	}
	return id
}

// qualifiedPlaylist resolves the optional name of a library in a spoken playlist name.
func (s *Service) qualifiedPlaylist(name string) (source, title string) {
	prefix, title, ok := strings.Cut(strings.TrimSpace(name), "的")
	if !ok || strings.TrimSpace(title) == "" {
		return "", strings.TrimSpace(name)
	}
	prefix = strings.TrimSpace(prefix)
	if exactPlaylistName(prefix, favoriteLocalName) || exactPlaylistName(prefix, "TrackFerry") || prefix == "本地" {
		return HomeLocal, strings.TrimSpace(title)
	}
	for _, r := range s.Lib.Servers {
		if exactPlaylistName(prefix, r.Name()) || exactPlaylistName(prefix, r.Kind()) || prefix == "飞牛" && r.Kind() == library.KindFeiniu {
			return r.Kind(), strings.TrimSpace(title)
		}
	}
	return "", strings.TrimSpace(name)
}

func (s *Service) voicePlaylists(ctx context.Context, name string) ([]List, []PlaylistSource, string, string, error) {
	source, title := s.qualifiedPlaylist(name)
	if source != "" {
		all, err := s.BrowsePlaylists(ctx, source)
		return all, nil, source, title, err
	}
	all, unavailable, err := s.PlaylistInventory(ctx)
	return all, unavailable, "", title, err
}

func exactVoicePlaylists(all []List, title string) []List {
	if title == "" {
		return nil
	}
	var hits []List
	for _, p := range all {
		if exactPlaylistName(p.Name, title) {
			hits = append(hits, p)
		}
	}
	if len(hits) == 0 { // The parser strips the spoken trailing “歌单”.
		for _, p := range all {
			if exactPlaylistName(p.Name, title+"歌单") {
				hits = append(hits, p)
			}
		}
	}
	return hits
}

func (s *Service) preferPlaylist(ctx context.Context, hits []List, title string) (List, error) {
	if len(hits) == 1 {
		return hits[0], nil
	}
	for _, source := range append(slices.Clone(s.Lib.Sources(ctx).Order), HomeLocal) {
		if source == library.SourceFiles {
			source = HomeLocal
		}
		var chosen List
		for _, p := range hits {
			if playlistSource(p.ID) != source {
				continue
			}
			if chosen.ID != "" {
				return List{}, fmt.Errorf("%s有不止一张叫“%s”的歌单，请在曲库里选一张", s.playlistLocation(p.ID), title)
			}
			chosen = p
		}
		if chosen.ID != "" {
			return chosen, nil
		}
	}
	return List{}, fmt.Errorf("有不止一张叫“%s”的歌单，请说曲库名称", title)
}

// WriteNamed adds to all exact-name matches, or one explicitly qualified location.
// Removal needs an unambiguous destination because a same name does not imply shared contents.
func (s *Service) WriteNamed(ctx context.Context, sg Song, name string, on bool) (string, []WriteTarget, error) {
	all, unavailable, source, title, err := s.voicePlaylists(ctx, name)
	if err != nil {
		return "", nil, err
	}
	hits := exactVoicePlaylists(all, title)
	if len(hits) == 0 {
		if len(unavailable) > 0 {
			return "", nil, fmt.Errorf("%s暂时读不到，无法确认“%s”是哪张歌单", unavailable[0].Name, title)
		}
		var p List
		if source == "" {
			p, err = s.Find(ctx, name)
		} else {
			p, err = pick(all, title)
		}
		if err != nil {
			return "", nil, err
		}
		hits = []List{p}
	}
	if len(hits) > 1 && (!on || source != "") {
		return "", nil, fmt.Errorf("有多张“%s”，请在曲库里选择要更新的歌单", title)
	}
	// 语音删歌按家庭设备主体检查歌单管理者：有管理者则不删并语音告知。
	if !on && s.St != nil {
		for _, p := range hits {
			if ms, merr := s.St.ListManagers(ctx, p.ID); merr == nil && len(ms) > 0 {
				return "", nil, &ListLockedError{Name: p.Name}
			}
		}
	}
	ids := make([]string, len(hits))
	for i, p := range hits {
		ids[i] = p.ID
	}
	results := s.WritePlaylists(ctx, sg, ids, on)
	for _, missing := range unavailable {
		results = append(results, outcome(missing.ID, missing.Name, false, errors.New("暂时无法读取该曲库的同名歌单")))
	}
	return hits[0].Name, results, nil
}

func (s *Service) WritePlaylists(ctx context.Context, sg Song, ids []string, on bool) []WriteTarget {
	ids = slices.Compact(slices.Sorted(slices.Values(ids)))
	out := make([]WriteTarget, len(ids))
	var wg sync.WaitGroup
	for i, id := range ids {
		if _, local := localID(id); local {
			changed, err := s.Put(ctx, id, sg, on)
			out[i] = outcome(id, favoriteLocalName, changed, err)
			continue
		}
		wg.Go(func() {
			c, cancel := context.WithTimeout(ctx, 7*time.Second)
			defer cancel()
			changed, err := s.Put(c, id, sg, on)
			out[i] = outcome(id, s.playlistLocation(id), changed, err)
		})
	}
	wg.Wait()
	return out
}

// CreateAt creates in the explicitly selected library, defaulting to TrackFerry.
func (s *Service) CreateAt(ctx context.Context, source, name string) (List, error) {
	if source == "" || source == HomeLocal {
		return s.CreateLocal(ctx, name)
	}
	name, err := cleanName(name)
	if err != nil {
		return List{}, err
	}
	if source == library.KindFeiniu && utf8.RuneCountInString(name) > 32 {
		return List{}, badName("飞牛音乐的歌单名最多 32 字")
	}
	r, _, err := s.listOn(ctx, source+"~create")
	if err != nil {
		return List{}, err
	}
	if r.Kind() != source {
		return List{}, ErrNotLinked
	}
	creator, ok := r.(library.PlaylistCreator)
	if !ok {
		return List{}, library.ErrPlaylistCreate
	}
	s.createMu.Lock()
	defer s.createMu.Unlock()
	before, err := remotePlaylists(ctx, r)
	if err != nil {
		return List{}, err
	}
	if slices.ContainsFunc(before, func(p List) bool { return exactPlaylistName(p.Name, name) }) {
		return List{}, badName(r.Name() + "已经有叫“" + name + "”的歌单了")
	}
	id, err := creator.CreatePlaylist(ctx, name, s.DefaultCover)
	if err != nil {
		return List{}, err
	}
	if id != "" {
		return List{ID: source + "~" + id, Name: name, From: r.Name()}, nil
	}
	after, err := remotePlaylists(ctx, r)
	if err == nil {
		var matches []List
		for _, p := range after {
			if exactPlaylistName(p.Name, name) {
				matches = append(matches, p)
			}
		}
		if len(matches) == 1 {
			return matches[0], nil
		}
	}
	return List{}, errors.New("已向" + r.Name() + "提交创建，请刷新歌单列表确认结果")
}
