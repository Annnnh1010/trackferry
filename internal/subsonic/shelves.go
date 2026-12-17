package subsonic

import (
	"context"
	"errors"
	"slices"
	"strings"
	"sync"
	"time"

	"trackferry/internal/online"
)

// 加进来的服务器也能按专辑、歌手来搜、来看：搜索页在线那边把它们排在酷我、网易云前面。

var _ online.Shelver = (*Source)(nil)

func (s *Source) server() string { return strings.TrimPrefix(s.name, Prefix) }

// missing turns the server's "not found" (70) into the platform having no such album or artist.
func missing(err error) error {
	var se ServerError
	if errors.Is(err, ErrNotFound) || errors.As(err, &se) && se.Code == 70 {
		return online.ErrNoShelf
	}
	return err
}

func firstArt(vals ...string) string {
	for _, v := range vals {
		if strings.TrimSpace(v) != "" {
			return strings.TrimSpace(v)
		}
	}
	return ""
}

// artistArt 是歌手的头像：OpenSubsonic 的 artistImageUrl 才是头像本身，先用它；
// 没有时用 coverArt（Navidrome 等服务端的歌手图走这里，有些服务端对歌手 ID 只回空图）；
// 都没有时借用手头已读到的专辑封面（从新到旧），不为头像再多问一次服务器。
func artistArt(a Artist, albums ...Album) string {
	if v := firstArt(a.ArtistImageURL); v != "" {
		return v
	}
	if v := firstArt(a.CoverArt); v != "" && len(albums) == 0 {
		return v
	}
	for _, al := range albums {
		if v := firstArt(al.CoverArt); v != "" {
			return v
		}
	}
	return firstArt(a.CoverArt)
}

func (s *Source) album(a Album) online.Shelf {
	origin := ResolveAlbumOrigin(s.brand, a)
	artist := cleanArtist(a.Artist, a.DisplayArtist, a.Artists)
	sh := online.Shelf{
		Kind: "album", ID: a.ID, Source: s.name, Origin: origin,
		Name: strings.TrimSpace(a.Name), Artist: artist,
		Cover: coverID(s.server(), firstArt(a.CoverArt, a.ID)), Songs: a.SongCount,
	}
	if a.Year > 1900 {
		sh.Released = time.Date(a.Year, 1, 1, 0, 0, 0, 0, time.UTC).UnixMilli()
	}
	return sh
}

func (s *Source) saved(x Song) online.Saved {
	d := Seconds(x.Duration)
	origin := ResolveSongOrigin(s.brand, x)
	artist := cleanArtist(x.Artist, x.DisplayArtist, x.Artists)
	album := cleanAlbum(x.Album)
	return online.Saved{
		Source: s.name, Origin: origin, ID: x.ID,
		Title: strings.TrimSpace(x.Title), Artist: artist, Album: album, ListedMS: d.Milliseconds(),
		Kbps: x.BitRate, SampleRate: x.SamplingRate, Format: format(x),
		Cover: coverID(s.server(), firstArt(x.CoverArt, x.AlbumID)),
	}
}

// page is what a search of size from offset says: the server does not count what it has, so
// the total is what is known, one page more while there are more.
func page[T any](items []T, out []online.Shelf, n, size int) online.ShelfPage {
	p := online.ShelfPage{Items: out, More: len(items) >= size}
	p.Total = (n-1)*size + len(out)
	if p.More {
		p.Total += size
	}
	return p
}

// FindShelves implements online.Shelver.
func (s *Source) FindShelves(ctx context.Context, kind, q string, n, size int) (online.ShelfPage, error) {
	n, size = max(n, 1), min(max(size, 1), 100)
	q = strings.TrimSpace(q)
	out := []online.Shelf{}
	if kind == "album" {
		as, err := s.c.SearchAlbums(ctx, q, size, (n-1)*size)
		if err != nil {
			return online.ShelfPage{}, err
		}
		for _, a := range as {
			if a.ID != "" {
				out = append(out, s.album(a))
			}
		}
		return page(as, out, n, size), nil
	}
	as, err := s.c.SearchArtists(ctx, q, size, (n-1)*size)
	if err != nil {
		return online.ShelfPage{}, err
	}
	for _, a := range as {
		if a.ID != "" {
			out = append(out, online.Shelf{
				Kind: "artist", ID: a.ID, Source: s.name, Origin: ResolveArtistOrigin(s.brand, a),
				Name: strings.TrimSpace(a.Name), Albums: a.AlbumCount,
				Cover: coverID(s.server(), artistArt(a)),
			})
		}
	}
	return page(as, out, n, size), nil
}

// Album implements online.Shelver: the album and its songs, in its order.
func (s *Source) Album(ctx context.Context, id string) (online.Shelf, []online.Saved, error) {
	a, err := s.c.Album(ctx, id)
	if err != nil {
		return online.Shelf{}, nil, missing(err)
	}
	sh := s.album(a)
	out := make([]online.Saved, 0, len(a.Song))
	for _, x := range a.Song {
		if x.ID != "" && !x.IsDir {
			out = append(out, s.saved(x))
		}
	}
	sh.Songs = len(out)
	return sh, out, nil
}

// artistMost bounds what is read of one artist's songs, as with the platforms.
const artistMost = 1000

// ArtistSongs implements online.Shelver: the server keeps no play counts, so it is every album
// of theirs, the newest first, each in its order.
func (s *Source) ArtistSongs(ctx context.Context, id string) (online.Shelf, []online.Saved, error) {
	ar, err := s.c.Artist(ctx, id)
	if err != nil {
		return online.Shelf{}, nil, missing(err)
	}
	albums := newest(ar.Album)
	read := make([][]Song, len(albums))
	var wg sync.WaitGroup
	gate := make(chan struct{}, 6)
	for i, a := range albums {
		wg.Go(func() {
			gate <- struct{}{}
			defer func() { <-gate }()
			if got, err := s.c.Album(ctx, a.ID); err == nil {
				read[i] = got.Song
			}
		})
	}
	wg.Wait()
	var out []online.Saved
	seen := map[string]bool{}
	for _, songs := range read {
		for _, x := range songs {
			if x.ID != "" && !x.IsDir && !seen[x.ID] && len(out) < artistMost {
				seen[x.ID] = true
				out = append(out, s.saved(x))
			}
		}
	}
	sh := online.Shelf{
		Kind: "artist", ID: ar.ID, Source: s.name, Origin: ResolveArtistOrigin(s.brand, ar),
		Name: strings.TrimSpace(ar.Name), Albums: len(ar.Album), Songs: len(out),
		Cover: coverID(s.server(), artistArt(ar, albums...)),
	}
	return sh, out, nil
}

func newest(as []Album) []Album {
	as = slices.Clone(as)
	slices.SortStableFunc(as, func(a, b Album) int { return b.Year - a.Year })
	return as
}

// ArtistAlbums implements online.Shelver: the newest first.
func (s *Source) ArtistAlbums(ctx context.Context, id string, n, size int) (online.ShelfPage, error) {
	n, size = max(n, 1), min(max(size, 1), 100)
	ar, err := s.c.Artist(ctx, id)
	if err != nil {
		return online.ShelfPage{}, missing(err)
	}
	as := newest(ar.Album)
	p := online.ShelfPage{Items: []online.Shelf{}, Total: len(as)}
	for _, a := range as[min((n-1)*size, len(as)):min(n*size, len(as))] {
		p.Items = append(p.Items, s.album(a))
	}
	p.More = n*size < len(as)
	return p, nil
}
