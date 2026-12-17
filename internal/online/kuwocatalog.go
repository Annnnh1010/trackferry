package online

import (
	"context"
	"encoding/json"
	"io"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"sync"
	"time"
)

// 酷我的专辑和歌手。网易云没版权的歌手（比如周杰伦）它的专辑搜不到、曲目也是灰的，酷我这边是全的。

// KuwoCatalog reads 酷我's albums and artists. Nothing needs signing in.
type KuwoCatalog struct {
	Client *http.Client
	Base   string // endpoint override for tests
}

func (k *KuwoCatalog) base() string {
	if k.Base != "" {
		return k.Base
	}
	return "http://search.kuwo.cn/r.s"
}

func (k *KuwoCatalog) get(ctx context.Context, v url.Values, out any) error {
	v.Set("encoding", "utf8")
	v.Set("show_copyright_off", "1")
	return getJSON(ctx, k.Client, k.base()+"?"+kuwoQuery(v), nil, out)
}

// kuwoQuery puts stype first: after the other names (url.Values sorts them), an artist's songs
// come back as somebody else's ten.
func kuwoQuery(v url.Values) string {
	st := v.Get("stype")
	if st == "" {
		return v.Encode()
	}
	rest := url.Values{}
	for k, x := range v {
		if k != "stype" {
			rest[k] = x
		}
	}
	return "stype=" + url.QueryEscape(st) + "&" + rest.Encode()
}

type kuwoSong struct {
	ID       text `json:"id"`
	RID      text `json:"musicrid"`
	Name     text `json:"name"`
	Artist   text `json:"artist"`
	Album    text `json:"album"`
	Duration text `json:"duration"`
	Pic      text `json:"web_albumpic_short"`
	Head     text `json:"web_artistpic_short"`
}

func (s kuwoSong) saved(cover string) Saved {
	id := strings.TrimPrefix(string(s.RID), "MUSIC_")
	if id == "" {
		id = string(s.ID)
	}
	o := Saved{Source: "kuwo", ID: id, Title: unesc(s.Name), Artist: kuwoArtists(unesc(s.Artist)), Album: unesc(s.Album), ListedMS: seconds(s.Duration).Milliseconds()}
	if o.Cover = kuwoCover(string(s.Pic)); o.Cover == "" {
		o.Cover = cover
	}
	return o
}

// kuwoArtists writes several singers the way the other platforms do: 周杰伦&费玉清 → 周杰伦/费玉清.
func kuwoArtists(s string) string { return strings.ReplaceAll(s, "&", "/") }

type kuwoAlbum struct {
	ID     text `json:"albumid"`
	Name   text `json:"name"`
	Artist text `json:"artist"`
	Pic    text `json:"pic"` // "300/s4s36/…jpg"
	Count  text `json:"musiccnt"`
	Songs  text `json:"songnum"`
	Pub    text `json:"pub"` // 2001-09-14
}

func (a kuwoAlbum) shelf() Shelf {
	s := Shelf{Kind: "album", ID: string(a.ID), Source: "kuwo", Name: unesc(a.Name), Artist: kuwoArtists(unesc(a.Artist)), Cover: kuwoCover(string(a.Pic)), Songs: max(a.Count.int(), a.Songs.int())}
	if t, err := time.Parse("2006-01-02", string(a.Pub)); err == nil && t.Year() > 1900 {
		s.Released = t.UnixMilli()
	}
	return s
}

// FindAlbums are 酷我's albums for q, a page of size from page 1. This one search answers in
// single-quoted almost-JSON.
func (k *KuwoCatalog) FindAlbums(ctx context.Context, q string, page, size int) (ShelfPage, error) {
	page, size = max(page, 1), min(max(size, 1), 100)
	v := url.Values{"all": {q}, "ft": {"album"}, "itemset": {"web_2013"}, "client": {"kt"}, "pn": {strconv.Itoa(page - 1)}, "rn": {strconv.Itoa(size)}, "rformat": {"json"}, "encoding": {"utf8"}}
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, k.base()+"?"+v.Encode(), nil)
	if err != nil {
		return ShelfPage{}, err
	}
	req.Header.Set("User-Agent", userAgent)
	resp, err := k.Client.Do(req)
	if err != nil {
		return ShelfPage{}, err
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		return ShelfPage{}, httpError(resp.StatusCode)
	}
	b, err := io.ReadAll(io.LimitReader(resp.Body, 4<<20))
	if err != nil {
		return ShelfPage{}, err
	}
	var r struct {
		Total  text        `json:"total"`
		Albums []kuwoAlbum `json:"albumlist"`
	}
	if err := json.Unmarshal(doubleQuoted(b), &r); err != nil {
		return ShelfPage{}, err
	}
	out := ShelfPage{Items: []Shelf{}, Total: r.Total.int()}
	for _, a := range r.Albums {
		if a.ID != "" {
			out.Items = append(out.Items, a.shelf())
		}
	}
	out.More = len(r.Albums) == size && page*size < out.Total
	return out, nil
}

// doubleQuoted turns single-quoted almost-JSON into JSON: its strings get double quotes, a
// double quote inside one is escaped, and \' is a plain quote.
func doubleQuoted(b []byte) []byte {
	out := make([]byte, 0, len(b)+64)
	in := false
	for i := 0; i < len(b); i++ {
		c := b[i]
		switch {
		case !in && c == '\'':
			in = true
			out = append(out, '"')
		case in && c == '\\' && i+1 < len(b):
			if b[i+1] == '\'' {
				out = append(out, '\'')
			} else {
				out = append(out, c, b[i+1])
			}
			i++
		case in && c == '"':
			out = append(out, '\\', '"')
		case in && c == '\'':
			in = false
			out = append(out, '"')
		case in && c < 0x20:
			out = append(out, ' ')
		default:
			out = append(out, c)
		}
	}
	return out
}

// FindArtists are 酷我's artists for q, a page of size from page 1.
func (k *KuwoCatalog) FindArtists(ctx context.Context, q string, page, size int) (ShelfPage, error) {
	page, size = max(page, 1), min(max(size, 1), 100)
	var r struct {
		Total text `json:"TOTAL"`
		List  []struct {
			ID     text `json:"ARTISTID"`
			Name   text `json:"ARTIST"`
			Pic    text `json:"PICPATH"`
			Albums text `json:"ALBUMNUM"`
			Songs  text `json:"SONGNUM"`
		} `json:"abslist"`
	}
	v := url.Values{"client": {"kt"}, "all": {q}, "ft": {"artist"}, "pn": {strconv.Itoa(page - 1)}, "rn": {strconv.Itoa(size)}, "rformat": {"json"}, "vermerge": {"1"}, "mobi": {"1"}}
	if err := k.get(ctx, v, &r); err != nil {
		return ShelfPage{}, err
	}
	out := ShelfPage{Items: []Shelf{}, Total: r.Total.int()}
	for _, a := range r.List {
		if a.ID == "" {
			continue
		}
		s := Shelf{Kind: "artist", ID: string(a.ID), Source: "kuwo", Name: unesc(a.Name), Songs: a.Songs.int(), Albums: a.Albums.int()}
		if a.Pic != "" {
			s.Cover = CoverID("https://img1.kuwo.cn/star/starheads/" + string(a.Pic))
		}
		out.Items = append(out.Items, s)
	}
	out.More = len(r.List) == size && page*size < out.Total
	return out, nil
}

// Album is a 酷我 album and every song on it, in its order.
func (k *KuwoCatalog) Album(ctx context.Context, id string) (Shelf, []Saved, error) {
	if _, err := strconv.ParseInt(id, 10, 64); err != nil {
		return Shelf{}, nil, ErrNoShelf
	}
	var r struct {
		kuwoAlbum
		Songs []kuwoSong `json:"musiclist"`
	}
	if err := k.get(ctx, url.Values{"stype": {"albuminfo"}, "albumid": {id}, "alflac": {"1"}, "vipver": {"1"}, "sortby": {"1"}, "newver": {"1"}, "mobi": {"1"}}, &r); err != nil {
		return Shelf{}, nil, err
	}
	if r.Name == "" && len(r.Songs) == 0 {
		return Shelf{}, nil, ErrNoShelf
	}
	r.kuwoAlbum.ID = text(id)
	sh := r.kuwoAlbum.shelf()
	out := make([]Saved, 0, len(r.Songs))
	for _, s := range r.Songs {
		out = append(out, s.saved(sh.Cover))
	}
	sh.Songs = len(out)
	return sh, out, nil
}

// ArtistSongs is a 酷我 artist and their songs, the most played first: up to a thousand.
func (k *KuwoCatalog) ArtistSongs(ctx context.Context, id string) (Shelf, []Saved, error) {
	if _, err := strconv.ParseInt(id, 10, 64); err != nil {
		return Shelf{}, nil, ErrNoShelf
	}
	const step = 100
	type page struct {
		Artist text       `json:"artist"`
		Total  text       `json:"total"`
		Songs  []kuwoSong `json:"musiclist"`
	}
	one := func(n int) (page, error) {
		var p page
		err := k.get(ctx, url.Values{"stype": {"artist2music"}, "artistid": {id}, "pn": {strconv.Itoa(n)}, "rn": {strconv.Itoa(step)}, "sortby": {"0"}, "mobi": {"1"}}, &p)
		return p, err
	}
	first, err := one(0)
	if err != nil {
		return Shelf{}, nil, err
	}
	if first.Artist == "" && len(first.Songs) == 0 {
		return Shelf{}, nil, ErrNoShelf
	}
	pages := []page{first}
	if total := min(first.Total.int(), artistMost); total > step {
		rest := make([]page, (total-1)/step)
		var wg sync.WaitGroup
		for i := range rest {
			wg.Go(func() { rest[i], _ = one(i + 1) })
		}
		wg.Wait()
		pages = append(pages, rest...)
	}
	var out []Saved
	seen := map[string]bool{}
	for _, p := range pages {
		for _, s := range p.Songs {
			v := s.saved("")
			if v.ID != "" && !seen[v.ID] {
				seen[v.ID] = true
				out = append(out, v)
			}
		}
	}
	sh := Shelf{Kind: "artist", ID: id, Source: "kuwo", Name: unesc(first.Artist), Songs: first.Total.int()}
	for _, s := range first.Songs {
		if s.Head != "" {
			sh.Cover = CoverID("https://img1.kuwo.cn/star/starheads/" + string(s.Head))
			break
		}
	}
	return sh, out, nil
}

// ArtistAlbums are a 酷我 artist's albums, the newest first, a page of size from page 1.
func (k *KuwoCatalog) ArtistAlbums(ctx context.Context, id string, page, size int) (ShelfPage, error) {
	if _, err := strconv.ParseInt(id, 10, 64); err != nil {
		return ShelfPage{}, ErrNoShelf
	}
	page, size = max(page, 1), min(max(size, 1), 100)
	var r struct {
		Total  text        `json:"total"`
		Albums []kuwoAlbum `json:"albumlist"`
	}
	if err := k.get(ctx, url.Values{"stype": {"albumlist"}, "artistid": {id}, "pn": {strconv.Itoa(page - 1)}, "rn": {strconv.Itoa(size)}, "sortby": {"1"}, "mobi": {"1"}}, &r); err != nil {
		return ShelfPage{}, err
	}
	out := ShelfPage{Items: []Shelf{}, Total: r.Total.int()}
	for _, a := range r.Albums {
		if a.ID != "" {
			out.Items = append(out.Items, a.shelf())
		}
	}
	out.More = len(r.Albums) == size && page*size < out.Total
	return out, nil
}
