package lists

import (
	"context"
	"encoding/json"
	"errors"
	"strings"
	"sync"
	"time"

	"trackferry/internal/online"
	"trackferry/internal/store"
)

// 在线的专辑和歌手：搜索页点开的一张专辑、一位歌手，当成只读的单子来看和放。
// ID 是 "album:kuwo:1287"、"artist:netease:6452"，第二段是读它的平台；曲库有的歌照样放曲库的。

const (
	albumPrefix  = "album:"
	artistPrefix = "artist:"
)

// shelfFresh is how long an album or an artist read is used again.
const shelfFresh = 30 * time.Minute

// ErrShelf is a change asked of an online album or artist.
var ErrShelf = errors.New("在线的专辑和歌手只能看不能改；想改就先加进自己的歌单")

// ShelfID is the list ID of an online album or artist.
func ShelfID(kind, source, id string) string { return kind + ":" + source + ":" + id }

func shelfID(id string) (kind, source, ext string, ok bool) {
	switch {
	case strings.HasPrefix(id, albumPrefix):
		kind = "album"
	case strings.HasPrefix(id, artistPrefix):
		kind = "artist"
	default:
		return "", "", "", false
	}
	source, ext, ok = strings.Cut(id[len(kind)+1:], ":")
	return kind, source, ext, ok && source != "" && ext != ""
}

// fixedOnline is a list read from a platform as it stands: a chart, an online album or artist.
func fixedOnline(id string) bool {
	if _, _, ok := chartID(id); ok {
		return true
	}
	_, _, _, ok := shelfID(id)
	return ok
}

type shelfRead struct {
	at    time.Time
	shelf online.Shelf
	songs []online.Saved
}

type shelfCache struct {
	mu   sync.Mutex
	kept map[string]shelfRead
	busy map[string]*sync.Mutex
}

// Shelf is an online album with every song on it, or an online artist with their songs, the most
// played first; read at most half an hour ago.
func (s *Service) Shelf(ctx context.Context, id string) (List, []Entry, error) {
	kind, source, ext, ok := shelfID(id)
	if !ok {
		return List{}, nil, ErrNoList
	}
	if s.Catalog == nil {
		return List{}, nil, online.ErrNoCatalog
	}
	c := &s.shelves
	c.mu.Lock()
	if c.kept == nil {
		c.kept, c.busy = map[string]shelfRead{}, map[string]*sync.Mutex{}
	}
	one := c.busy[id]
	if one == nil {
		one = &sync.Mutex{}
		c.busy[id] = one
	}
	c.mu.Unlock()
	one.Lock() // one read at a time per album: the others wait for it
	defer one.Unlock()
	c.mu.Lock()
	had, have := c.kept[id]
	c.mu.Unlock()
	if !have || time.Since(had.at) > shelfFresh {
		read, err := s.readShelf(ctx, kind, source, ext)
		switch {
		case errors.Is(err, online.ErrNoShelf):
			return List{}, nil, ErrNoList
		case err != nil && !have:
			return List{}, nil, err
		case err == nil:
			c.mu.Lock()
			for k, v := range c.kept { // a few dozen at most
				if time.Since(v.at) > shelfFresh {
					delete(c.kept, k)
				}
			}
			c.kept[id] = read
			c.mu.Unlock()
			had = read
		}
	}
	es := make([]Entry, 0, len(had.songs))
	for _, sg := range had.songs {
		raw, _ := json.Marshal(sg)
		es = append(es, s.resolve(store.ListItem{Ref: refOnline + sg.Source + ":" + sg.ID, Title: sg.Title, Artist: sg.Artist, Album: sg.Album,
			DurationMS: sg.ListedMS, Song: string(raw)}))
	}
	if at, _ := s.prepared.Load(id); at != had.at.UnixMilli() {
		s.Prepare(context.WithoutCancel(ctx), es)
		s.prepared.Store(id, had.at.UnixMilli())
	}
	sh := had.shelf
	l := List{ID: id, Name: sh.Name, Cover: sh.Cover, Tracks: len(es), Kind: kind, ReadOnly: true, Source: sh.Source, From: sh.Artist,
		SyncedMS: had.at.UnixMilli(), Library: Count(es).Library}
	return l, es, nil
}

func (s *Service) readShelf(ctx context.Context, kind, source, ext string) (shelfRead, error) {
	ctx, cancel := context.WithTimeout(ctx, 20*time.Second)
	defer cancel()
	var (
		sh    online.Shelf
		songs []online.Saved
		err   error
	)
	if kind == "album" {
		sh, songs, err = s.Catalog.Album(ctx, source, ext)
	} else {
		sh, songs, err = s.Catalog.ArtistSongs(ctx, source, ext)
	}
	return shelfRead{at: time.Now(), shelf: sh, songs: songs}, err
}

// Title names the list for people, as a queue says what it plays.
func (l List) Title() string {
	switch l.Kind {
	case "chart":
		return l.Name
	case "album":
		return "专辑“" + l.Name + "”"
	case "artist":
		return l.Name + "的歌"
	}
	return "歌单“" + l.Name + "”"
}
