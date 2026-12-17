package feiniu

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"io"
	"mime/multipart"
	"net/http"
	"net/textproto"
	"net/url"
	"slices"
	"strconv"
	"sync"
)

// Playlist is one of the account's playlists.
type Playlist struct {
	GUID   string `json:"guid"`
	Name   string `json:"name"`
	Cover  string `json:"coverId,omitempty"`
	Tracks int    `json:"trackCount,omitempty"`
}

const (
	listPage = 300
	listMax  = 6000 // songs read of one list
)

// Playlists lists the account's playlists.
func (m *Manager) Playlists(ctx context.Context) ([]Playlist, error) {
	c, err := m.client()
	if err != nil {
		return nil, err
	}
	var out struct {
		List []Playlist `json:"list"`
	}
	err = c.call(ctx, http.MethodGet, "/playlist/list", nil, nil, &out)
	m.note(c, err)
	if err != nil {
		return out.List, err
	}
	// 插件生成的歌单（如「猜你喜欢」）编号不是飞牛音乐自己的格式，也读不出歌，不列出来
	out.List = slices.DeleteFunc(out.List, func(p Playlist) bool { return !idRe.MatchString(p.GUID) })
	// 飞牛音乐的歌单列表不带歌曲数，逐张读第一页的 total 补上；读不到的保持 0。
	var wg sync.WaitGroup
	sem := make(chan struct{}, 4)
	for i := range out.List {
		if out.List[i].Tracks > 0 {
			continue
		}
		wg.Add(1)
		go func(p *Playlist) {
			defer wg.Done()
			sem <- struct{}{}
			defer func() { <-sem }()
			var page songPage
			q := url.Values{"playlistGUID": {p.GUID}, "page": {"1"}, "size": {"1"}}
			if c.call(ctx, http.MethodGet, "/track/playlist-detail/list", q, nil, &page) == nil {
				p.Tracks = page.Total
			}
		}(&out.List[i])
	}
	wg.Wait()
	return out.List, nil
}

// CreatePlaylist uploads TrackFerry's default cover and creates the list in 飞牛音乐.
func (m *Manager) CreatePlaylist(ctx context.Context, name string, cover []byte) (string, error) {
	c, err := m.client()
	if err != nil {
		return "", err
	}
	if len(cover) == 0 {
		return "", errors.New("没有可用的歌单封面")
	}
	var body bytes.Buffer
	mp := multipart.NewWriter(&body)
	part, err := mp.CreatePart(textproto.MIMEHeader{
		"Content-Disposition": {`form-data; name="file"; filename="trackferry.png"`},
		"Content-Type":        {"image/png"},
	})
	if err == nil {
		_, err = part.Write(cover)
	}
	if err != nil {
		return "", err
	}
	if err := mp.Close(); err != nil {
		return "", err
	}
	resp, err := c.do(c.http, func() (*http.Request, error) {
		req, err := c.request(ctx, http.MethodPost, "/static/cover/playlist", nil, nil)
		if err == nil {
			req.Header.Set("Content-Type", mp.FormDataContentType())
			req.Body = io.NopCloser(bytes.NewReader(body.Bytes()))
			req.ContentLength = int64(body.Len())
		}
		return req, err
	})
	if err != nil {
		m.note(c, err)
		return "", err
	}
	var uploaded struct {
		CoverID string `json:"coverId"`
	}
	err = readAPIResponse(resp, &uploaded)
	resp.Body.Close()
	if err != nil {
		return "", err
	}
	if uploaded.CoverID == "" {
		return "", errors.New("飞牛音乐没有返回封面标识")
	}
	var raw json.RawMessage
	err = c.call(ctx, http.MethodPost, "/playlist/create", nil, map[string]string{"name": name, "coverId": uploaded.CoverID}, &raw)
	if err != nil {
		return "", err
	}
	var p Playlist
	if json.Unmarshal(raw, &p) == nil && p.GUID != "" {
		return p.GUID, nil
	}
	var id string
	_ = json.Unmarshal(raw, &id)
	return id, nil
}

// ErrForeignPlaylist: a list made by a 飞牛音乐 plug-in rather than in 飞牛音乐 itself.
var ErrForeignPlaylist = errors.New("这是飞牛音乐插件生成的歌单，TrackFerry 只支持在飞牛音乐里自己建的歌单")

// PlaylistSongs reads a playlist.
func (m *Manager) PlaylistSongs(ctx context.Context, guid string) ([]Song, error) {
	if !idRe.MatchString(guid) {
		return nil, ErrForeignPlaylist
	}
	return m.all(ctx, "/track/playlist-detail/list", url.Values{"playlistGUID": {guid}})
}

// Favorites reads the account's favourites.
func (m *Manager) Favorites(ctx context.Context) ([]Song, error) {
	return m.all(ctx, "/favorite-track/list", url.Values{"sort": {"favoriteAt,desc"}})
}

func (m *Manager) all(ctx context.Context, path string, q url.Values) ([]Song, error) {
	c, err := m.client()
	if err != nil {
		return nil, err
	}
	var out []Song
	q.Set("size", strconv.Itoa(listPage))
	for page := 1; ; page++ {
		q.Set("page", strconv.Itoa(page))
		var p songPage
		err := c.call(ctx, http.MethodGet, path, q, nil, &p)
		var refused *APIError
		if !errors.As(err, &refused) {
			m.note(c, err)
		}
		if err != nil {
			return nil, err
		}
		out = append(out, p.List...)
		if len(p.List) == 0 || len(out) >= p.Total || len(out) >= listMax {
			return out, nil
		}
	}
}

// PutInPlaylist adds a song to a playlist, or takes it out. changed is false when it was
// that way already.
func (m *Manager) PutInPlaylist(ctx context.Context, playlist, guid string, on bool) (changed bool, err error) {
	songs, err := m.PlaylistSongs(ctx, playlist)
	if err != nil {
		return false, err
	}
	in := false
	for _, s := range songs {
		in = in || s.GUID == guid
	}
	if in == on {
		return false, nil
	}
	c, err := m.client()
	if err != nil {
		return false, err
	}
	path := "/playlist/remove-track"
	if on {
		path = "/playlist/add-track"
	}
	err = c.call(ctx, http.MethodPost, path, nil, map[string]any{"guid": playlist, "trackGUIDs": []string{guid}}, nil)
	var refused *APIError
	if !errors.As(err, &refused) {
		m.note(c, err)
	}
	return err == nil, err
}
