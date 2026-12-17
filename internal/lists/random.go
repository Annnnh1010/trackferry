package lists

import (
	"context"
	"encoding/json"
	"strings"
	"time"
)

const settingRandomExcluded = "lists.random_excluded"

func (s *Service) loadRandomRules(ctx context.Context) error {
	value, err := s.St.Setting(ctx, settingRandomExcluded)
	if err != nil || value == "" {
		return err
	}
	if err := json.Unmarshal([]byte(value), &s.randomRules); err != nil {
		return err
	}
	s.applyRandomRules()
	return nil
}

func (s *Service) applyRandomRules() {
	paths := map[string]bool{}
	for _, refs := range s.randomRules {
		for _, ref := range refs {
			paths[ref] = true
		}
	}
	s.Lib.SetRandomExcluded(paths)
}

func (s *Service) randomListID(ctx context.Context, id string) string {
	if strings.ContainsAny(id, ":~") || s.Lib == nil {
		return id
	}
	if server := s.Lib.Active(ctx); server != nil {
		return server.Kind() + "~" + id
	}
	return id
}

func (s *Service) RandomExcluded(ctx context.Context, id string) bool {
	key := s.randomListID(ctx, id)
	s.randomMu.Lock()
	defer s.randomMu.Unlock()
	_, ok := s.randomRules[key]
	return ok
}

// SetRandomExcluded persists both the selection and its tracks. The last known members
// remain excluded while a linked music server is offline or the process is restarted.
func (s *Service) SetRandomExcluded(ctx context.Context, id string, on bool) error {
	id = s.randomListID(ctx, id)
	if fixedOnline(id) || id == "favorites" {
		return ErrReadOnly
	}
	s.randomMu.Lock()
	defer s.randomMu.Unlock()
	return s.saveRandomRule(ctx, id, on)
}

// saveRandomRule requires randomMu.
func (s *Service) saveRandomRule(ctx context.Context, id string, on bool) error {
	var refs []string
	if on {
		_, entries, err := s.Playlist(ctx, id)
		if err != nil {
			return err
		}
		for _, e := range entries {
			if path, ok := strings.CutPrefix(e.Ref, refLibrary); ok {
				refs = append(refs, path)
			}
			if e.Track != nil {
				refs = append(refs, e.Track.Path)
			}
		}
	}
	old, had := s.randomRules[id]
	if on {
		if s.randomRules == nil {
			s.randomRules = map[string][]string{}
		}
		s.randomRules[id] = refs
	} else if had {
		delete(s.randomRules, id)
	} else {
		return nil
	}
	value, err := json.Marshal(s.randomRules)
	if err == nil {
		err = s.St.SetSetting(ctx, settingRandomExcluded, string(value))
	}
	if err != nil {
		if had {
			s.randomRules[id] = old
		} else {
			delete(s.randomRules, id)
		}
		return err
	}
	s.applyRandomRules()
	return nil
}

func (s *Service) refreshRandomRule(ctx context.Context, id string) {
	id = s.randomListID(ctx, id)
	s.randomMu.Lock()
	defer s.randomMu.Unlock()
	if _, ok := s.randomRules[id]; !ok {
		return
	}
	ctx, cancel := context.WithTimeout(context.WithoutCancel(ctx), 8*time.Second)
	defer cancel()
	if err := s.saveRandomRule(ctx, id, true); err != nil && s.Log != nil {
		s.Log.Warn("歌单　暂用上次的随机排除范围", "歌单", id, "原因", err)
	}
}

func (s *Service) refreshRandomRules(ctx context.Context) {
	s.randomMu.Lock()
	ids := make([]string, 0, len(s.randomRules))
	for id := range s.randomRules {
		ids = append(ids, id)
	}
	s.randomMu.Unlock()
	for _, id := range ids {
		if ctx.Err() != nil {
			return
		}
		s.refreshRandomRule(ctx, id)
	}
}
