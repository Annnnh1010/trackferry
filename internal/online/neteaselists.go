package online

import (
	"context"
	"encoding/json"
	"errors"
	"net/http"
	"net/url"
	"regexp"
	"sort"
	"strconv"
	"strings"
)

// NeteaseList is a 网易云 playlist as it stands there. Its songs are saved the way a search
// would save them, so they play by the same path.
type NeteaseList struct {
	ID    string  `json:"id"`
	Name  string  `json:"name"`
	Cover string  `json:"cover,omitempty"` // NetCover ID
	Count int     `json:"count"`
	Liked bool    `json:"liked,omitempty"` // the account's 我喜欢的音乐
	Owner string  `json:"owner,omitempty"`
	Mine  bool    `json:"mine,omitempty"` // made by the account, not followed by it
	Songs []Saved `json:"-"`
}

// Errors for people.
var (
	ErrNoPlaylist = errors.New("网易云上没有这个歌单，或者它不公开")
	ErrNotSigned  = errors.New("还没有关联网易云账号")
	ErrBadLink    = errors.New("认不出这个链接：贴网易云歌单的分享链接，或者歌单的数字编号")
)

var (
	playlistID = regexp.MustCompile(`(?:playlist(?:/|\?(?:[^#]*&)?id=)|[?&]id=)(\d{3,20})`)
	digits     = regexp.MustCompile(`^\d{3,20}$`)
)

// PlaylistID reads a playlist's ID from what people paste: a share link, a page's address, or
// the number itself.
func PlaylistID(s string) (string, error) {
	s = strings.TrimSpace(s)
	if digits.MatchString(s) {
		return s, nil
	}
	if !strings.Contains(s, "163") && !strings.Contains(s, "163cn") {
		return "", ErrBadLink
	}
	if m := playlistID.FindStringSubmatch(strings.ReplaceAll(s, "/#/", "/")); m != nil {
		return m[1], nil
	}
	return "", ErrBadLink
}

// shortLink is the short address the 网易云 app shares a playlist under: it sends the browser
// on to the playlist's page.
var shortLink = regexp.MustCompile(`https?://(?:163cn\.tv|163\.cn)/[A-Za-z0-9]{3,32}`)

// PlaylistLink reads a playlist's ID from what people paste, as PlaylistID does, and also from
// what the app shares: 「分享歌单: 名字 https://163cn.tv/xxxx (@网易云音乐)」. The short address
// is opened once to see which page it sends to; nothing else of the text is opened.
func (n *Netease) PlaylistLink(ctx context.Context, s string) (string, error) {
	if id, err := PlaylistID(s); err == nil {
		return id, nil
	}
	short := shortLink.FindString(s)
	if short == "" {
		return "", ErrBadLink
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, short, nil)
	if err != nil {
		return "", ErrBadLink
	}
	req.Header.Set("User-Agent", userAgent)
	c := http.DefaultClient
	if n != nil && n.Client != nil {
		c = n.Client
	}
	once := *c
	once.CheckRedirect = func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }
	resp, err := once.Do(req)
	if err != nil {
		return "", errors.New("网易云的短链接打不开，换成歌单页的地址试试")
	}
	resp.Body.Close()
	to, err := url.Parse(resp.Header.Get("Location"))
	if err != nil || resp.StatusCode/100 != 3 || !neteaseHost(to.Hostname()) {
		return "", ErrBadLink
	}
	return PlaylistID(to.String())
}

func neteaseHost(h string) bool {
	return h == "music.163.com" || strings.HasSuffix(h, ".music.163.com")
}

type neteaseSong struct {
	ID int64 `json:"id"`
	N  text  `json:"name"`
	Dt int64 `json:"dt"`
	Ar []struct {
		Name string `json:"name"`
	} `json:"ar"`
	Al struct {
		Name text   `json:"name"`
		Pic  string `json:"picUrl"`
	} `json:"al"`
}

func (s neteaseSong) saved() Saved {
	var as []string
	for _, a := range s.Ar {
		if a.Name != "" {
			as = append(as, a.Name)
		}
	}
	o := Saved{Source: "netease", ID: strconv.FormatInt(s.ID, 10), Title: unesc(s.N), Artist: strings.Join(as, "/"), ListedMS: s.Dt, Album: unesc(s.Al.Name)}
	if s.Al.Pic != "" {
		o.Cover = CoverID(https(s.Al.Pic) + "?param=500y500")
	}
	return o
}

// https asks for a picture over TLS: the platforms hand out http:// addresses.
func https(u string) string {
	if rest, ok := strings.CutPrefix(u, "http://"); ok {
		return "https://" + rest
	}
	return u
}

// maxPlaylist bounds what is read of one playlist.
const maxPlaylist = 2000

// Playlist reads a playlist and all its songs (up to 2000). A private one needs the account
// that may see it to be signed in.
func (n *Netease) Playlist(ctx context.Context, id string) (NeteaseList, error) {
	var r struct {
		Code     int `json:"code"`
		Playlist *struct {
			ID          int64         `json:"id"`
			Name        text          `json:"name"`
			Cover       string        `json:"coverImgUrl"`
			Count       int           `json:"trackCount"`
			SpecialType int           `json:"specialType"`
			Tracks      []neteaseSong `json:"tracks"`
			TrackIDs    []struct {
				ID int64 `json:"id"`
			} `json:"trackIds"`
			Creator *struct {
				Name string `json:"nickname"`
			} `json:"creator"`
		} `json:"playlist"`
	}
	form := url.Values{"id": {id}, "n": {strconv.Itoa(maxPlaylist)}, "s": {"0"}}
	if _, err := n.post(ctx, "/api/v6/playlist/detail", form, n.cookie(), &r); err != nil {
		return NeteaseList{}, err
	}
	p := r.Playlist
	if p == nil || r.Code != 200 {
		return NeteaseList{}, ErrNoPlaylist
	}
	l := NeteaseList{ID: strconv.FormatInt(p.ID, 10), Name: unesc(p.Name), Count: p.Count, Liked: p.SpecialType == 5}
	if p.Cover != "" {
		l.Cover = CoverID(https(p.Cover) + "?param=500y500")
	}
	if p.Creator != nil {
		l.Owner = p.Creator.Name
	}
	have := map[int64]bool{}
	for _, s := range p.Tracks {
		if len(l.Songs) >= maxPlaylist {
			break
		}
		have[s.ID] = true
		l.Songs = append(l.Songs, s.saved())
	}
	// The detail holds the first so many songs in full; the rest are asked for by ID.
	var rest []int64
	for _, t := range p.TrackIDs {
		if !have[t.ID] && len(l.Songs)+len(rest) < maxPlaylist {
			rest = append(rest, t.ID)
		}
	}
	for len(rest) > 0 {
		batch := rest[:min(500, len(rest))]
		rest = rest[len(batch):]
		songs, err := n.songs(ctx, batch)
		if err != nil {
			return NeteaseList{}, err
		}
		l.Songs = append(l.Songs, songs...)
	}
	// In the playlist's order, whatever order the details came in.
	at := map[string]int{}
	for i, t := range p.TrackIDs {
		at[strconv.FormatInt(t.ID, 10)] = i
	}
	if len(at) > 0 {
		pos := func(s Saved) int {
			if i, ok := at[s.ID]; ok {
				return i
			}
			return len(at)
		}
		sort.SliceStable(l.Songs, func(i, j int) bool { return pos(l.Songs[i]) < pos(l.Songs[j]) })
	}
	return l, nil
}

// songs reads songs by ID, 500 at most at a time.
func (n *Netease) songs(ctx context.Context, ids []int64) ([]Saved, error) {
	type ref struct {
		ID int64 `json:"id"`
	}
	c := make([]ref, len(ids))
	for i, id := range ids {
		c[i] = ref{id}
	}
	b, _ := json.Marshal(c)
	var r struct {
		Songs []neteaseSong `json:"songs"`
	}
	if _, err := n.post(ctx, "/api/v3/song/detail", url.Values{"c": {string(b)}}, n.cookie(), &r); err != nil {
		return nil, err
	}
	out := make([]Saved, 0, len(r.Songs))
	for _, s := range r.Songs {
		out = append(out, s.saved())
	}
	return out, nil
}

// MyPlaylists are the signed-in account's playlists, 我喜欢的音乐 first, then those it made, then
// those it follows. Their songs are not read.
func (n *Netease) MyPlaylists(ctx context.Context) ([]NeteaseList, error) {
	cookie := n.cookie()
	if cookie == "" {
		return nil, ErrNotSigned
	}
	var me struct {
		Profile *struct {
			ID int64 `json:"userId"`
		} `json:"profile"`
	}
	if _, err := n.post(ctx, "/api/nuser/account/get", url.Values{}, cookie, &me); err != nil {
		return nil, err
	}
	if me.Profile == nil {
		return nil, errors.New("网易云的登录过期了，到「在线音源」里重新扫码")
	}
	uid := strconv.FormatInt(me.Profile.ID, 10)
	var r struct {
		Playlist []struct {
			ID          int64  `json:"id"`
			Name        text   `json:"name"`
			Cover       string `json:"coverImgUrl"`
			Count       int    `json:"trackCount"`
			SpecialType int    `json:"specialType"`
			Subscribed  bool   `json:"subscribed"`
			Creator     *struct {
				Name string `json:"nickname"`
			} `json:"creator"`
		} `json:"playlist"`
	}
	if _, err := n.post(ctx, "/api/user/playlist", url.Values{"uid": {uid}, "limit": {"1000"}, "offset": {"0"}}, cookie, &r); err != nil {
		return nil, err
	}
	out := []NeteaseList{}
	for _, p := range r.Playlist {
		l := NeteaseList{ID: strconv.FormatInt(p.ID, 10), Name: unesc(p.Name), Count: p.Count, Liked: p.SpecialType == 5, Mine: !p.Subscribed}
		if p.Cover != "" {
			l.Cover = CoverID(https(p.Cover) + "?param=300y300")
		}
		if p.Creator != nil {
			l.Owner = p.Creator.Name
		}
		if l.Liked {
			l.Name = "我喜欢的音乐"
		}
		out = append(out, l)
	}
	sortLists(out)
	return out, nil
}

func sortLists(ls []NeteaseList) {
	rank := func(l NeteaseList) int {
		switch {
		case l.Liked:
			return 0
		case l.Mine:
			return 1
		}
		return 2
	}
	sort.SliceStable(ls, func(i, j int) bool { return rank(ls[i]) < rank(ls[j]) })
}

// Linked reports a signed-in account whose session holds.
func (n *Netease) Linked() bool { return n.cookie() != "" }
