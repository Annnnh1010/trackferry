package online

import (
	"context"
	"errors"
	"net/url"
	"strconv"
	"strings"
	"sync"
)

// 网易云的专辑和歌手：按名字搜、读专辑的整张曲目、读歌手的歌和专辑。都不用登录，跟榜单一样只拿来读目录，
// 歌真要放时还是走各家音源（网易云放不了的会按歌名歌手换一家）。

// Shelf is an album or an artist a platform has.
type Shelf struct {
	Kind     string `json:"kind"` // album | artist
	ID       string `json:"id"`   // the platform's own
	Source   string `json:"source"`
	Origin   string `json:"origin,omitempty"` // Subsonic 条目的来源分类标识
	Name     string `json:"name"`
	Artist   string `json:"artist,omitempty"` // an album's
	Cover    string `json:"cover,omitempty"`  // NetCover ID
	Songs    int    `json:"songs,omitempty"`  // as the platform counts them
	Albums   int    `json:"albums,omitempty"` // an artist's
	Released int64  `json:"released_ms,omitempty"`
}

// ErrNoShelf is an album or an artist the platform does not have.
var ErrNoShelf = errors.New("平台上没有这张专辑或这位歌手")

// ShelfPage is a page of albums or artists found, and whether there are more.
type ShelfPage struct {
	Items []Shelf `json:"items"`
	Total int     `json:"total"`
	More  bool    `json:"more"`
}

type neteaseAlbum struct {
	ID     int64  `json:"id"`
	Name   text   `json:"name"`
	Pic    string `json:"picUrl"`
	Size   int    `json:"size"`
	Time   int64  `json:"publishTime"`
	Artist struct {
		Name text `json:"name"`
	} `json:"artist"`
	Artists []struct {
		Name text `json:"name"`
	} `json:"artists"`
}

func (a neteaseAlbum) shelf() Shelf {
	artist := unesc(a.Artist.Name)
	if len(a.Artists) > 1 {
		var as []string
		for _, x := range a.Artists {
			if n := unesc(x.Name); n != "" {
				as = append(as, n)
			}
		}
		artist = strings.Join(as, "/")
	}
	s := Shelf{Kind: "album", ID: strconv.FormatInt(a.ID, 10), Source: "netease", Name: unesc(a.Name), Artist: artist, Songs: a.Size, Released: a.Time}
	if a.Pic != "" {
		s.Cover = CoverID(https(a.Pic) + "?param=500y500")
	}
	return s
}

type neteaseArtist struct {
	ID     int64  `json:"id"`
	Name   text   `json:"name"`
	Pic    string `json:"picUrl"`
	Img    string `json:"img1v1Url"`
	Albums int    `json:"albumSize"`
	Songs  int    `json:"musicSize"`
}

func (a neteaseArtist) shelf() Shelf {
	s := Shelf{Kind: "artist", ID: strconv.FormatInt(a.ID, 10), Source: "netease", Name: unesc(a.Name), Songs: a.Songs, Albums: a.Albums}
	pic := a.Pic
	if pic == "" || strings.Contains(pic, "5639395138885805") { // the platform's blank head
		pic = a.Img
	}
	if pic != "" && !strings.Contains(pic, "5639395138885805") {
		s.Cover = CoverID(https(pic) + "?param=300y300")
	}
	return s
}

// FindAlbums are the albums whose names hold q, a page of size from page 1.
func (n *Netease) FindAlbums(ctx context.Context, q string, page, size int) (ShelfPage, error) {
	var r struct {
		Result struct {
			Albums []neteaseAlbum `json:"albums"`
			Count  int            `json:"albumCount"`
		} `json:"result"`
	}
	if err := n.find(ctx, q, "10", page, size, &r); err != nil {
		return ShelfPage{}, err
	}
	out := ShelfPage{Items: []Shelf{}, Total: r.Result.Count}
	for _, a := range r.Result.Albums {
		out.Items = append(out.Items, a.shelf())
	}
	out.More = len(r.Result.Albums) == size && page*size < r.Result.Count
	return out, nil
}

// FindArtists are the artists whose names hold q, a page of size from page 1.
func (n *Netease) FindArtists(ctx context.Context, q string, page, size int) (ShelfPage, error) {
	var r struct {
		Result struct {
			Artists []neteaseArtist `json:"artists"`
			Count   int             `json:"artistCount"`
		} `json:"result"`
	}
	if err := n.find(ctx, q, "100", page, size, &r); err != nil {
		return ShelfPage{}, err
	}
	out := ShelfPage{Items: []Shelf{}, Total: r.Result.Count}
	for _, a := range r.Result.Artists {
		out.Items = append(out.Items, a.shelf())
	}
	out.More = len(r.Result.Artists) == size && page*size < r.Result.Count
	return out, nil
}

func (n *Netease) find(ctx context.Context, q, kind string, page, size int, v any) error {
	page, size = max(page, 1), min(max(size, 1), 100)
	form := url.Values{"s": {q}, "type": {kind}, "limit": {strconv.Itoa(size)}, "offset": {strconv.Itoa((page - 1) * size)}}
	_, err := n.post(ctx, "/api/cloudsearch/pc", form, "", v)
	return err
}

// Album is an album and every song on it, in its order.
func (n *Netease) Album(ctx context.Context, id string) (Shelf, []Saved, error) {
	if _, err := strconv.ParseInt(id, 10, 64); err != nil {
		return Shelf{}, nil, ErrNoShelf
	}
	var r struct {
		Code  int           `json:"code"`
		Album *neteaseAlbum `json:"album"`
		Songs []neteaseSong `json:"songs"`
	}
	if _, err := n.post(ctx, "/api/v1/album/"+id, url.Values{}, "", &r); err != nil {
		return Shelf{}, nil, err
	}
	if r.Album == nil || r.Album.ID == 0 {
		return Shelf{}, nil, ErrNoShelf
	}
	sh := r.Album.shelf()
	out := make([]Saved, 0, len(r.Songs))
	for _, s := range r.Songs {
		v := s.saved()
		if v.Cover == "" {
			v.Cover = sh.Cover
		}
		out = append(out, v)
	}
	sh.Songs = len(out)
	return sh, out, nil
}

// artistMost bounds what is read of one artist's songs.
const artistMost = 1000

// ArtistSongs is an artist and their songs, the most played first: every one, up to a thousand.
func (n *Netease) ArtistSongs(ctx context.Context, id string) (Shelf, []Saved, error) {
	if _, err := strconv.ParseInt(id, 10, 64); err != nil {
		return Shelf{}, nil, ErrNoShelf
	}
	const step = 100
	type page struct {
		Total int      `json:"total"`
		More  bool     `json:"more"`
		Songs []idOnly `json:"songs"`
	}
	one := func(ctx context.Context, from int) (page, error) {
		var p page
		form := url.Values{"id": {id}, "offset": {strconv.Itoa(from)}, "limit": {strconv.Itoa(step)}, "order": {"hot"}, "total": {"true"}, "private_cloud": {"true"}, "work_type": {"1"}}
		_, err := n.post(ctx, "/api/v1/artist/songs", form, "", &p)
		return p, err
	}
	first, err := one(ctx, 0)
	if err != nil {
		return Shelf{}, nil, err
	}
	sh, _ := n.artist(ctx, id)
	pages := [][]int64{ids(first.Songs)}
	if first.More && first.Total > step {
		total := min(first.Total, artistMost)
		rest := make([][]int64, (total-1)/step)
		var wg sync.WaitGroup
		for i := range rest {
			wg.Go(func() {
				if p, err := one(ctx, (i+1)*step); err == nil {
					rest[i] = ids(p.Songs)
				}
			})
		}
		wg.Wait()
		pages = append(pages, rest...)
	}
	var all []int64
	seen := map[int64]bool{}
	for _, p := range pages {
		for _, v := range p {
			if !seen[v] {
				seen[v] = true
				all = append(all, v)
			}
		}
	}
	if len(all) == 0 {
		if sh.ID == "" {
			return Shelf{}, nil, ErrNoShelf
		}
		return sh, nil, nil
	}
	out := make([]Saved, 0, len(all))
	for i := 0; i < len(all); i += 500 {
		got, err := n.songs(ctx, all[i:min(i+500, len(all))])
		if err != nil {
			return Shelf{}, nil, err
		}
		out = append(out, got...)
	}
	if sh.ID == "" {
		sh = Shelf{Kind: "artist", ID: id, Source: "netease"}
	}
	if sh.Name == "" && len(out) > 0 {
		sh.Name = out[0].Artist
	}
	sh.Songs = max(sh.Songs, len(out))
	return sh, out, nil
}

type idOnly struct {
	ID int64 `json:"id"`
}

func ids(songs []idOnly) []int64 {
	out := make([]int64, 0, len(songs))
	for _, s := range songs {
		out = append(out, s.ID)
	}
	return out
}

// artist is what the platform says of an artist, with no songs.
func (n *Netease) artist(ctx context.Context, id string) (Shelf, error) {
	var r struct {
		Artist *neteaseArtist `json:"artist"`
	}
	if _, err := n.post(ctx, "/api/artist/albums/"+id, url.Values{"offset": {"0"}, "limit": {"1"}}, "", &r); err != nil {
		return Shelf{}, err
	}
	if r.Artist == nil || r.Artist.ID == 0 {
		return Shelf{}, ErrNoShelf
	}
	return r.Artist.shelf(), nil
}

// ArtistAlbums are an artist's albums, the newest first, a page of size from page 1.
func (n *Netease) ArtistAlbums(ctx context.Context, id string, page, size int) (ShelfPage, error) {
	if _, err := strconv.ParseInt(id, 10, 64); err != nil {
		return ShelfPage{}, ErrNoShelf
	}
	page, size = max(page, 1), min(max(size, 1), 100)
	var r struct {
		Artist *neteaseArtist `json:"artist"`
		Albums []neteaseAlbum `json:"hotAlbums"`
		More   bool           `json:"more"`
	}
	form := url.Values{"offset": {strconv.Itoa((page - 1) * size)}, "limit": {strconv.Itoa(size)}}
	if _, err := n.post(ctx, "/api/artist/albums/"+id, form, "", &r); err != nil {
		return ShelfPage{}, err
	}
	out := ShelfPage{Items: []Shelf{}, More: r.More}
	if r.Artist != nil {
		out.Total = r.Artist.Albums
	}
	for _, a := range r.Albums {
		out.Items = append(out.Items, a.shelf())
	}
	return out, nil
}
