// Package comments reads 网易云音乐's hot comments for a song, to be read like short stories
// while it plays. It only reads, signed out, and gives nothing rather than something wrong.
package comments

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"sync"
	"time"
)

// Tabs of a song's comments.
const (
	Hot = "hot"
	New = "new"
)

// How long things are kept.
const (
	matchFor   = 7 * 24 * time.Hour
	hotFor     = 6 * time.Hour
	newFor     = 10 * time.Minute
	limitedFor = 5 * time.Minute
	gap        = 250 * time.Millisecond // between two requests to 网易云
	hotPage    = 30
	newPage    = 20
)

// ErrLimited is 网易云 asking to slow down; nothing is asked of it for a while.
var ErrLimited = errors.New("网易云暂时限制了请求")

// Item is one comment.
type Item struct {
	ID    int64  `json:"id"`
	User  string `json:"user"`
	Text  string `json:"text"`
	Likes int64  `json:"likes"`
	At    int64  `json:"at"` // ms
}

// Page is one page of a song's comments.
type Page struct {
	Matched string `json:"matched,omitempty"` // id, original or cover; empty: none found
	By      string `json:"by,omitempty"`      // whose version the comments are under
	Song    string `json:"song,omitempty"`    // its title on 网易云
	Total   int64  `json:"total"`
	Items   []Item `json:"items"`
	More    bool   `json:"more"`
	Next    int    `json:"next,omitempty"` // the offset of the page after
}

// Query names the song.
type Query struct {
	Title, Artist string
	Online        string // "netease:<id>" when the song is one
	Covers        bool   // a cover's comments will do when the original is not found
}

// Service finds and keeps comments.
type Service struct {
	Client *http.Client
	Base   string // endpoint override for tests

	mu      sync.Mutex
	matches map[string]matchEntry
	pages   map[string]pageEntry
	tops    map[string]topEntry
	flight  map[string]*call
	until   time.Time // limited until
	last    time.Time // the last request
	now     func() time.Time
}

type matchEntry struct {
	orig, cover Match
	at          time.Time
}

type pageEntry struct {
	p  Page
	at time.Time
}

type topEntry struct {
	id    int64
	songs []Cand
	at    time.Time
}

type call struct {
	done chan struct{}
	err  error
}

// Get gives a page of the song's comments. A song not found is an empty page, not an error.
func (s *Service) Get(ctx context.Context, q Query, tab string, offset int) (Page, error) {
	if tab != New {
		tab = Hot
	}
	offset = max(0, min(offset, 2000))
	m, err := s.match(ctx, q)
	if err != nil || m.ID == 0 {
		return Page{Items: []Item{}}, err
	}
	p, err := s.page(ctx, m.ID, tab, offset)
	if err != nil {
		return Page{Items: []Item{}}, err
	}
	p.Matched, p.By, p.Song = m.Kind, m.Artist, m.Title
	return p, nil
}

func (s *Service) clock() time.Time {
	if s.now != nil {
		return s.now()
	}
	return time.Now()
}

func (s *Service) init() {
	if s.matches == nil {
		s.matches, s.pages, s.tops, s.flight = map[string]matchEntry{}, map[string]pageEntry{}, map[string]topEntry{}, map[string]*call{}
	}
}

// once runs f for key, with callers of the same key at the same time waiting for it.
func (s *Service) once(ctx context.Context, key string, f func() error) error {
	s.mu.Lock()
	s.init()
	if c, ok := s.flight[key]; ok {
		s.mu.Unlock()
		select {
		case <-c.done:
			return c.err
		case <-ctx.Done():
			return ctx.Err()
		}
	}
	c := &call{done: make(chan struct{})}
	s.flight[key] = c
	s.mu.Unlock()
	c.err = f()
	s.mu.Lock()
	delete(s.flight, key)
	s.mu.Unlock()
	close(c.done)
	return c.err
}

func (s *Service) match(ctx context.Context, q Query) (Match, error) {
	if id, ok := strings.CutPrefix(q.Online, "netease:"); ok {
		if n, err := strconv.ParseInt(id, 10, 64); err == nil && n > 0 {
			return Match{ID: n, Kind: KindID}, nil
		}
	}
	key := TitleKey(q.Title) + "|" + normArtist(q.Artist)
	if TitleKey(q.Title) == "" {
		return Match{}, nil
	}
	pick := func(e matchEntry) Match {
		if e.orig.ID != 0 || !q.Covers {
			return e.orig
		}
		return e.cover
	}
	s.mu.Lock()
	s.init()
	e, ok := s.matches[key]
	s.mu.Unlock()
	if ok && s.clock().Sub(e.at) < matchFor {
		return pick(e), nil
	}
	err := s.once(ctx, "m"+key, func() error {
		orig, cover, err := s.lookup(ctx, q.Title, q.Artist)
		if err != nil {
			return err
		}
		s.mu.Lock()
		s.prune()
		s.matches[key] = matchEntry{orig: orig, cover: cover, at: s.clock()}
		s.mu.Unlock()
		return nil
	})
	if err != nil {
		return Match{}, err
	}
	s.mu.Lock()
	e = s.matches[key]
	s.mu.Unlock()
	return pick(e), nil
}

// lookup finds the original and, when there is none, the best cover.
func (s *Service) lookup(ctx context.Context, title, artist string) (orig, cover Match, err error) {
	singer := firstArtist(artist)
	var id int64
	if singer != "" {
		if id, err = s.artist(ctx, singer); err != nil {
			return Match{}, Match{}, err
		}
	}
	found, err := s.search(ctx, strings.TrimSpace(title+" "+singer))
	if err != nil {
		return Match{}, Match{}, err
	}
	if m := Pick(title, artist, id, found, false, true); m.ID != 0 {
		return m, Match{}, nil
	}
	// A song taken off 网易云 is not in its search, but often still in its singer's list.
	if id != 0 {
		top, err := s.top(ctx, id)
		if err != nil {
			return Match{}, Match{}, err
		}
		if m := Pick(title, artist, id, top, false, true); m.ID != 0 {
			return m, Match{}, nil
		}
	}
	covers := Rank(title, artist, id, found, true, singer != "")
	if len(covers) == 0 && singer != "" {
		alone, err := s.search(ctx, title)
		if err != nil {
			return Match{}, Match{}, err
		}
		covers = Rank(title, artist, id, alone, true, false)
	}
	return Match{}, s.liveliest(ctx, covers), nil
}

// liveliest is the cover, of the first few, that people talk about most.
func (s *Service) liveliest(ctx context.Context, covers []Match) Match {
	if len(covers) == 0 {
		return Match{}
	}
	best, most := covers[0], int64(-1)
	for _, c := range covers[:min(4, len(covers))] {
		p, err := s.page(ctx, c.ID, Hot, 0)
		if err != nil {
			break // what is known so far will do
		}
		if n := p.Total*100 + int64(len(p.Items)); len(p.Items) > 0 && n > most {
			best, most = c, n
		}
	}
	return best
}

// artist finds the singer on 网易云: the first of that name, as others go by it too ("周杰伦.").
func (s *Service) artist(ctx context.Context, name string) (int64, error) {
	key := normArtist(name)
	if key == "" {
		return 0, nil
	}
	s.mu.Lock()
	s.init()
	e, ok := s.tops[key]
	s.mu.Unlock()
	if ok && s.clock().Sub(e.at) < matchFor {
		return e.id, nil
	}
	var r struct {
		Result struct {
			Artists []struct {
				ID    int64    `json:"id"`
				Name  string   `json:"name"`
				Alias []string `json:"alias"`
				Trans string   `json:"trans"`
			} `json:"artists"`
		} `json:"result"`
	}
	if err := s.call(ctx, http.MethodPost, "/api/cloudsearch/pc", url.Values{"s": {name}, "type": {"100"}, "limit": {"10"}}, &r); err != nil {
		return 0, err
	}
	var id int64
	for _, a := range r.Result.Artists {
		known := []string{a.Name, a.Trans}
		known = append(known, a.Alias...)
		for _, n := range known {
			if n != "" && normArtist(n) == key {
				id = a.ID
				break
			}
		}
		if id != 0 {
			break
		}
	}
	s.mu.Lock()
	s.tops[key] = topEntry{id: id, at: s.clock()}
	s.mu.Unlock()
	return id, nil
}

// top is the singer's most played songs on 网易云, with those taken off it.
func (s *Service) top(ctx context.Context, id int64) ([]Cand, error) {
	key := "#" + strconv.FormatInt(id, 10)
	s.mu.Lock()
	s.init()
	e, ok := s.tops[key]
	s.mu.Unlock()
	if ok && s.clock().Sub(e.at) < matchFor {
		return e.songs, nil
	}
	var t struct {
		Songs []song `json:"songs"`
	}
	if err := s.call(ctx, http.MethodGet, "/api/artist/top/song?id="+strconv.FormatInt(id, 10), nil, &t); err != nil {
		return nil, err
	}
	songs := cands(t.Songs)
	s.mu.Lock()
	s.tops[key] = topEntry{id: id, songs: songs, at: s.clock()}
	s.mu.Unlock()
	return songs, nil
}

type song struct {
	ID int64  `json:"id"`
	N  string `json:"name"`
	Ar []struct {
		ID   int64  `json:"id"`
		Name string `json:"name"`
	} `json:"ar"`
	Artists []struct {
		ID   int64  `json:"id"`
		Name string `json:"name"`
	} `json:"artists"`
}

func cands(songs []song) []Cand {
	out := make([]Cand, 0, len(songs))
	for _, x := range songs {
		c := Cand{ID: x.ID, Title: x.N}
		var as []string
		for _, a := range append(x.Ar, x.Artists...) {
			as = append(as, a.Name)
			c.ArtistIDs = append(c.ArtistIDs, a.ID)
		}
		c.Artist = strings.Join(as, "/")
		out = append(out, c)
	}
	return out
}

func (s *Service) search(ctx context.Context, q string) ([]Cand, error) {
	var r struct {
		Result struct {
			Songs []song `json:"songs"`
		} `json:"result"`
	}
	if err := s.call(ctx, http.MethodPost, "/api/cloudsearch/pc", url.Values{"s": {q}, "type": {"1"}, "limit": {"30"}}, &r); err != nil {
		return nil, err
	}
	return cands(r.Result.Songs), nil
}

func (s *Service) page(ctx context.Context, id int64, tab string, offset int) (Page, error) {
	key := fmt.Sprintf("%d|%s|%d", id, tab, offset)
	keep := hotFor
	if tab == New {
		keep = newFor
	}
	read := func() (Page, bool) {
		s.mu.Lock()
		defer s.mu.Unlock()
		s.init()
		e, ok := s.pages[key]
		return e.p, ok && s.clock().Sub(e.at) < keep
	}
	if p, ok := read(); ok {
		return p, nil
	}
	err := s.once(ctx, "p"+key, func() error {
		p, err := s.fetch(ctx, id, tab, offset)
		if err != nil {
			return err
		}
		s.mu.Lock()
		s.prune()
		s.pages[key] = pageEntry{p: p, at: s.clock()}
		s.mu.Unlock()
		return nil
	})
	if err != nil {
		return Page{}, err
	}
	p, _ := read()
	return p, nil
}

type raw struct {
	ID   int64  `json:"commentId"`
	Text string `json:"content"`
	Like int64  `json:"likedCount"`
	Time int64  `json:"time"`
	User struct {
		Nick string `json:"nickname"`
	} `json:"user"`
}

func (s *Service) fetch(ctx context.Context, id int64, tab string, offset int) (Page, error) {
	thread := "R_SO_4_" + strconv.FormatInt(id, 10)
	var out Page
	var list []raw
	if tab == Hot {
		var r struct {
			Hot   []raw `json:"hotComments"`
			More  bool  `json:"hasMore"`
			Total int64 `json:"total"`
		}
		if err := s.call(ctx, http.MethodGet, fmt.Sprintf("/api/v1/resource/hotcomments/%s?limit=%d&offset=%d", thread, hotPage, offset), nil, &r); err != nil {
			return Page{}, err
		}
		list, out.More, out.Total, out.Next = r.Hot, r.More && len(r.Hot) > 0, r.Total, offset+len(r.Hot)
	} else {
		var r struct {
			New   []raw `json:"comments"`
			More  bool  `json:"more"`
			Total int64 `json:"total"`
		}
		if err := s.call(ctx, http.MethodGet, fmt.Sprintf("/api/v1/resource/comments/%s?limit=%d&offset=%d", thread, newPage, offset), nil, &r); err != nil {
			return Page{}, err
		}
		list, out.More, out.Total, out.Next = r.New, r.More && len(r.New) > 0, r.Total, offset+len(r.New)
	}
	out.Items = Clean(list2items(list), tab)
	if !out.More {
		out.Next = 0
	}
	return out, nil
}

func list2items(list []raw) []Item {
	out := make([]Item, 0, len(list))
	for _, c := range list {
		out = append(out, Item{ID: c.ID, User: c.User.Nick, Text: c.Text, Likes: c.Like, At: c.Time})
	}
	return out
}

// prune drops what has run out, when the maps grow; called with mu held.
func (s *Service) prune() {
	if len(s.pages)+len(s.matches)+len(s.tops) < 4000 {
		return
	}
	now := s.clock()
	for k, e := range s.pages {
		if now.Sub(e.at) > hotFor {
			delete(s.pages, k)
		}
	}
	for k, e := range s.matches {
		if now.Sub(e.at) > matchFor {
			delete(s.matches, k)
		}
	}
	for k, e := range s.tops {
		if now.Sub(e.at) > matchFor {
			delete(s.tops, k)
		}
	}
	if len(s.pages) > 3000 { // still too many: start over rather than grow
		s.pages = map[string]pageEntry{}
	}
}

// call asks 网易云, one request at a time and not too often, signed out.
func (s *Service) call(ctx context.Context, method, path string, form url.Values, v any) error {
	s.mu.Lock()
	if s.clock().Before(s.until) {
		s.mu.Unlock()
		return ErrLimited
	}
	wait := gap - s.clock().Sub(s.last)
	if wait < 0 {
		wait = 0
	}
	s.last = s.clock().Add(wait)
	s.mu.Unlock()
	if wait > 0 {
		t := time.NewTimer(wait)
		select {
		case <-t.C:
		case <-ctx.Done():
			t.Stop()
			return ctx.Err()
		}
	}
	base := s.Base
	if base == "" {
		base = "https://music.163.com"
	}
	var body io.Reader
	if form != nil {
		body = strings.NewReader(form.Encode())
	}
	req, err := http.NewRequestWithContext(ctx, method, base+path, body)
	if err != nil {
		return err
	}
	if form != nil {
		req.Header.Set("Content-Type", "application/x-www-form-urlencoded")
	}
	req.Header.Set("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36")
	req.Header.Set("Referer", "https://music.163.com/")
	client := s.Client
	if client == nil {
		client = &http.Client{Timeout: 8 * time.Second}
	}
	resp, err := client.Do(req)
	if err != nil {
		return err
	}
	defer resp.Body.Close()
	b, err := io.ReadAll(io.LimitReader(resp.Body, 4<<20))
	if err != nil {
		return err
	}
	var code struct {
		Code int `json:"code"`
	}
	_ = json.Unmarshal(b, &code)
	if resp.StatusCode == http.StatusTooManyRequests || code.Code == 405 || code.Code == -460 || code.Code == -462 {
		s.mu.Lock()
		s.until = s.clock().Add(limitedFor)
		s.mu.Unlock()
		return ErrLimited
	}
	if resp.StatusCode != http.StatusOK || (code.Code != 0 && code.Code != 200) {
		return fmt.Errorf("网易云回答 %d/%d", resp.StatusCode, code.Code)
	}
	return json.Unmarshal(b, v)
}
