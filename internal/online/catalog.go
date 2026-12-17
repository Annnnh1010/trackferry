package online

import (
	"context"
	"errors"
	"strings"
	"sync"

	"trackferry/internal/names"
)

// Catalog finds albums and artists on the platforms that list them — the servers people added
// (Subsonic), 酷我 and 网易云 — and reads one whole. An album keeps the platform it was found on.
type Catalog struct {
	Online  *Service // its switched-on servers that list albums, before the platforms
	Kuwo    *KuwoCatalog
	Netease *Netease
}

// ErrNoCatalog is no platform being there to look albums and artists up on.
var ErrNoCatalog = errors.New("没有能查专辑和歌手的在线平台")

// Shelver is a platform that lists albums and artists too: a server people added.
type Shelver interface {
	Source
	FindShelves(ctx context.Context, kind, q string, page, size int) (ShelfPage, error)
	Album(ctx context.Context, id string) (Shelf, []Saved, error)
	ArtistSongs(ctx context.Context, id string) (Shelf, []Saved, error)
	ArtistAlbums(ctx context.Context, id string, page, size int) (ShelfPage, error)
}

// Shelvers are the switched-on servers people added that list albums and artists, in the order
// songs are looked for. The built-in platforms are the Catalog's own, not these.
func (s *Service) Shelvers() []Shelver {
	var out []Shelver
	for _, e := range s.all() {
		s.mu.Lock()
		on := e.enabled
		s.mu.Unlock()
		_, own := e.src.(Labeled)
		if sh, ok := e.src.(Shelver); ok && on && own {
			out = append(out, sh)
		}
	}
	return out
}

func (s *Service) shelver(name string) Shelver {
	for _, sh := range s.Shelvers() {
		if sh.Name() == name {
			return sh
		}
	}
	return nil
}

// shelver is one platform's way to albums and artists.
type shelver interface {
	FindShelves(ctx context.Context, kind, q string, page, size int) (ShelfPage, error)
	Album(ctx context.Context, id string) (Shelf, []Saved, error)
	ArtistSongs(ctx context.Context, id string) (Shelf, []Saved, error)
	ArtistAlbums(ctx context.Context, id string, page, size int) (ShelfPage, error)
}

type named struct {
	name string
	shelver
}

// FindShelves implements shelver for 酷我.
func (k *KuwoCatalog) FindShelves(ctx context.Context, kind, q string, page, size int) (ShelfPage, error) {
	if kind == "album" {
		return k.FindAlbums(ctx, q, page, size)
	}
	return k.FindArtists(ctx, q, page, size)
}

// FindShelves implements shelver for 网易云.
func (n *Netease) FindShelves(ctx context.Context, kind, q string, page, size int) (ShelfPage, error) {
	if kind == "album" {
		return n.FindAlbums(ctx, q, page, size)
	}
	return n.FindArtists(ctx, q, page, size)
}

func (c *Catalog) shelvers() []named {
	var out []named
	if c.Online != nil {
		for _, sh := range c.Online.Shelvers() {
			out = append(out, named{sh.Name(), sh})
		}
	}
	if c.Kuwo != nil {
		out = append(out, named{"kuwo", c.Kuwo})
	}
	if c.Netease != nil {
		out = append(out, named{"netease", c.Netease})
	}
	return out
}

func (c *Catalog) one(source string) shelver {
	switch {
	case source == "kuwo" && c.Kuwo != nil:
		return c.Kuwo
	case source == "netease" && c.Netease != nil:
		return c.Netease
	case c.Online != nil:
		if sh := c.Online.shelver(source); sh != nil {
			return sh
		}
	}
	return nil
}

// Sources are the platforms albums and artists come from, in the order their finds are shown.
func (c *Catalog) Sources() []string {
	var out []string
	for _, n := range c.shelvers() {
		out = append(out, n.name)
	}
	return out
}

// Find is a page of albums ("album") or artists ("artist") whose names hold q, from every
// platform at once: theirs alternate, the servers people added first, and one already shown by
// name is shown once.
func (c *Catalog) Find(ctx context.Context, kind, q string, page, size int) (ShelfPage, error) {
	srcs := c.shelvers()
	if len(srcs) == 0 {
		return ShelfPage{}, ErrNoCatalog
	}
	pages := make([]ShelfPage, len(srcs))
	errs := make([]error, len(srcs))
	var wg sync.WaitGroup
	for i, src := range srcs {
		wg.Go(func() { pages[i], errs[i] = src.FindShelves(ctx, kind, q, page, size) })
	}
	wg.Wait()
	return merge(pages, errs)
}

func merge(pages []ShelfPage, errs []error) (ShelfPage, error) {
	out := ShelfPage{Items: []Shelf{}}
	ok := false
	for i := range pages {
		if errs[i] == nil {
			ok = true
			out.Total += pages[i].Total
			out.More = out.More || pages[i].More
		}
	}
	if !ok {
		return ShelfPage{}, errs[0]
	}
	seen := map[string]bool{}
	for n := 0; ; n++ {
		left := false
		for i, p := range pages {
			if errs[i] != nil || n >= len(p.Items) {
				continue
			}
			left = true
			s := p.Items[n]
			k := shelfKey(s)
			if seen[k] {
				out.Total--
				continue
			}
			seen[k] = true
			out.Items = append(out.Items, s)
		}
		if !left {
			break
		}
	}
	return out, nil
}

// shelfKey is what makes two finds the same album or artist across platforms.
func shelfKey(s Shelf) string {
	if s.Kind == "artist" {
		return "artist\x00" + names.Norm(s.Name)
	}
	lead, _, _ := strings.Cut(s.Artist, "/")
	return "album\x00" + names.Norm(s.Name) + "\x00" + names.Norm(lead)
}

// Album is an album and every song on it, read from the platform it is on.
func (c *Catalog) Album(ctx context.Context, source, id string) (Shelf, []Saved, error) {
	if sh := c.one(source); sh != nil {
		return sh.Album(ctx, id)
	}
	return Shelf{}, nil, ErrNoShelf
}

// ArtistSongs is an artist and their songs, the most played first.
func (c *Catalog) ArtistSongs(ctx context.Context, source, id string) (Shelf, []Saved, error) {
	if sh := c.one(source); sh != nil {
		return sh.ArtistSongs(ctx, id)
	}
	return Shelf{}, nil, ErrNoShelf
}

// ArtistAlbums are an artist's albums, the newest first, a page at a time.
func (c *Catalog) ArtistAlbums(ctx context.Context, source, id string, page, size int) (ShelfPage, error) {
	if sh := c.one(source); sh != nil {
		return sh.ArtistAlbums(ctx, id, page, size)
	}
	return ShelfPage{}, ErrNoShelf
}
