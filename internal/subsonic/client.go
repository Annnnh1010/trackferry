// Package subsonic talks to a music server through the open Subsonic API (1.16.1): Navidrome,
// Gonic, Airsonic and the like. As a search source it only reads: ping, search3, getScanStatus
// and stream. As the library (Navidrome) it also stars songs and adds them to playlists.
//
// An address made for a song carries the account's token. It never leaves the server: songs
// reach the speakers and the browser through TrackFerry's own relay, and errors drop it.
package subsonic

import (
	"context"
	"crypto/md5"
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"regexp"
	"slices"
	"strconv"
	"strings"
	"sync/atomic"
	"time"
)

// apiVersion is what is asked for: 1.13 brought token sign-in, 1.16.1 is the last.
const apiVersion = "1.16.1"

const clientName = "TrackFerry"

// What goes wrong, for people.
var (
	ErrAddress     = errors.New("地址不对：要以 http:// 或 https:// 开头")
	ErrUnreachable = errors.New("连不上这个地址")
	ErrTimeout     = errors.New("服务器没有及时回答")
	ErrNotSubsonic = errors.New("这个地址回答的不是 Subsonic 接口")
	ErrSignIn      = errors.New("用户名或密码不对")
	ErrTooOld      = errors.New("服务器的接口版本太旧")
	ErrNotFound    = errors.New("服务器上没有它")
)

// ServerError is what the server itself said went wrong.
type ServerError struct {
	Code    int
	Message string
}

func (e ServerError) Error() string {
	if e.Message == "" {
		return fmt.Sprintf("服务器报错（%d）", e.Code)
	}
	return "服务器说：" + e.Message
}

// Base cleans what was typed into the root of the server: no /rest, no query, no slash at the end.
func Base(raw string) (*url.URL, error) {
	raw = strings.TrimSpace(raw)
	if raw != "" && !strings.Contains(raw, "://") {
		raw = "http://" + raw
	}
	u, err := url.Parse(raw)
	if err != nil || u.Scheme != "http" && u.Scheme != "https" || u.Hostname() == "" || u.User != nil {
		return nil, ErrAddress
	}
	u.RawQuery, u.Fragment = "", ""
	p := strings.TrimRight(u.Path, "/")
	if strings.HasSuffix(strings.ToLower(p), "/rest") {
		p = p[:len(p)-len("/rest")]
	}
	u.Path, u.RawPath = p, ""
	return u, nil
}

// Client is one account on one server. Safe for concurrent use.
type Client struct {
	base     *url.URL
	user     string
	password string
	http     *http.Client
	plain    atomic.Bool // the server refused tokens: the password goes hex-encoded instead
	// salt and token, when set, sign every request instead of the password, which is then
	// not kept at all (TokenClient).
	salt, token string
}

// TokenClient signs in with a token made once from the password (Token): the password itself
// need not be kept. Every Subsonic server since 1.13 takes a salt used more than once.
func TokenClient(base *url.URL, user, salt, token string, h *http.Client) *Client {
	return &Client{base: base, user: user, salt: salt, token: token, http: h}
}

// Token makes the salt and token TokenClient signs in with.
func Token(password string) (salt, token string) {
	b := make([]byte, 8)
	rand.Read(b)
	salt = hex.EncodeToString(b)
	sum := md5.Sum([]byte(password + salt))
	return salt, hex.EncodeToString(sum[:])
}

// NewClient signs in as user on the server at base, through h.
func NewClient(base *url.URL, user, password string, h *http.Client) *Client {
	return &Client{base: base, user: user, password: password, http: h}
}

// Base is the server's root address. It carries no credentials.
func (c *Client) Base() string { return c.base.String() }

// auth adds the account to a query: a fresh salt each time.
func (c *Client) auth(q url.Values) url.Values {
	q.Set("u", c.user)
	q.Set("v", apiVersion)
	q.Set("c", clientName)
	q.Del("t")
	q.Del("s")
	q.Del("p")
	if c.token != "" {
		q.Set("t", c.token)
		q.Set("s", c.salt)
		return q
	}
	if c.plain.Load() {
		q.Set("p", "enc:"+hex.EncodeToString([]byte(c.password)))
		return q
	}
	salt := make([]byte, 8)
	rand.Read(salt)
	s := hex.EncodeToString(salt)
	sum := md5.Sum([]byte(c.password + s))
	q.Set("t", hex.EncodeToString(sum[:]))
	q.Set("s", s)
	return q
}

func (c *Client) endpoint(method string, q url.Values) string {
	u := *c.base
	u.Path = strings.TrimRight(u.Path, "/") + "/rest/" + method + ".view"
	u.RawQuery = c.auth(q).Encode()
	return u.String()
}

// response is the envelope of every answer.
type response struct {
	Body struct {
		Status        string `json:"status"`
		Version       string `json:"version"`
		Type          string `json:"type"`
		ServerVersion string `json:"serverVersion"`
		OpenSubsonic  bool   `json:"openSubsonic"`
		Error         *struct {
			Code    int    `json:"code"`
			Message string `json:"message"`
		} `json:"error"`
		SearchResult3 *struct {
			Song   []Song   `json:"song"`
			Album  []Album  `json:"album"`
			Artist []Artist `json:"artist"`
		} `json:"searchResult3"`
		Album    *Album  `json:"album"`
		Artist   *Artist `json:"artist"`
		Starred2 *struct {
			Song []Song `json:"song"`
		} `json:"starred2"`
		Playlists *struct {
			Playlist []Playlist `json:"playlist"`
		} `json:"playlists"`
		Playlist   *Playlist `json:"playlist"`
		Song       *Song     `json:"song"`
		LyricsList *struct {
			StructuredLyrics []structuredLyric `json:"structuredLyrics"`
		} `json:"lyricsList"`
		Lyrics *struct {
			Value string `json:"value"`
		} `json:"lyrics"`
		ScanStatus *struct {
			Scanning bool  `json:"scanning"`
			Count    int64 `json:"count"`
		} `json:"scanStatus"`
	} `json:"subsonic-response"`
}

// call asks the server and reads its answer. Errors never carry the address.
// 只读的接口先看记下的回答（answers.go），写操作做完让相关的回答作废。
func (c *Client) call(ctx context.Context, method string, q url.Values, r *response) error {
	if q == nil {
		q = url.Values{}
	}
	q.Set("f", "json")
	scope := c.scope()
	ttl, cached := keepFor[method]
	if method == "search3" && strings.TrimSpace(q.Get("query")) == "" {
		cached = false // 空关键词是把整个曲库一页页翻一遍（同步曲库用），要的就是此刻的样子
	}
	if !cached {
		_, err := c.ask(ctx, method, q, r)
		if ms, ok := changes[method]; ok && err == nil {
			answers.forget(scope, ms)
		}
		return err
	}
	key := answerKey(scope, method, q) // 签名前算：键里不带登录参数
	if v, ok := answers.get(key); ok {
		if v.err != nil {
			return v.err
		}
		if json.Unmarshal(v.body, r) == nil {
			return nil
		}
	}
	gen := answers.gen(scope)
	mine := false
	body, err, ok := answers.share(key, ctx.Done(), func() ([]byte, error) {
		mine = true
		return c.ask(ctx, method, q, r)
	})
	if !ok { // 等的那次没问成，或者自己等不及了
		if ctx.Err() != nil {
			return ErrTimeout
		}
		mine = true
		body, err = c.ask(ctx, method, q, r)
	}
	if mine {
		switch {
		case err == nil:
			answers.put(scope, gen, key, body, nil, ttl)
		case isMiss(err):
			answers.put(scope, gen, key, nil, err, min(ttl, missFor))
		}
	}
	if err != nil {
		return err
	}
	if !mine && json.Unmarshal(body, r) != nil {
		return ErrNotSubsonic
	}
	return nil
}

// ask 真去问服务器：每台服务器同时在问的有上限。答得好时把原始回答一并交回，好记下来。
func (c *Client) ask(ctx context.Context, method string, q url.Values, r *response) ([]byte, error) {
	gate := answers.gate(c.scope())
	select {
	case gate <- struct{}{}:
	case <-ctx.Done():
		return nil, ErrTimeout
	}
	defer func() { <-gate }()
	for {
		body, retry, err := c.once(ctx, method, q, r)
		if !retry {
			return body, err
		}
	}
}

// once 问一次；retry 是该换成十六进制密码再问一次（服务器不认令牌）。
func (c *Client) once(ctx context.Context, method string, q url.Values, r *response) (body []byte, retry bool, err error) {
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, c.endpoint(method, q), nil)
	if err != nil {
		return nil, false, ErrAddress
	}
	req.Header.Set("Accept", "application/json")
	resp, err := c.http.Do(req)
	if err != nil {
		var ue *url.Error
		if errors.As(err, &ue) && ue.Timeout() || errors.Is(err, context.DeadlineExceeded) {
			return nil, false, ErrTimeout
		}
		return nil, false, ErrUnreachable
	}
	defer resp.Body.Close()
	body, err = io.ReadAll(io.LimitReader(resp.Body, 4<<20))
	if err != nil {
		return nil, false, ErrUnreachable
	}
	*r = response{}
	if json.Unmarshal(body, r) != nil || r.Body.Status == "" {
		if resp.StatusCode == http.StatusUnauthorized || resp.StatusCode == http.StatusForbidden {
			return nil, false, ErrSignIn
		}
		return nil, false, ErrNotSubsonic
	}
	if e := r.Body.Error; r.Body.Status != "ok" && e != nil {
		switch e.Code {
		case 40, 44: // wrong user or password; 44: not this kind of sign-in
			return nil, false, ErrSignIn
		case 41: // tokens not supported (LDAP accounts and the like): the hex password then
			if c.token == "" && !c.plain.Swap(true) {
				return nil, true, nil
			}
			return nil, false, ErrSignIn
		case 20, 30:
			return nil, false, ErrTooOld
		}
		return nil, false, ServerError{Code: e.Code, Message: e.Message}
	}
	return body, false, nil
}

// Info is what a server says about itself.
type Info struct {
	Type          string `json:"type,omitempty"` // navidrome, gonic… empty for the original server
	ServerVersion string `json:"server_version,omitempty"`
	API           string `json:"api"`
	OpenSubsonic  bool   `json:"open_subsonic"`
	Songs         int64  `json:"songs,omitempty"` // when the server says
	Scanning      bool   `json:"scanning,omitempty"`
	Token         bool   `json:"token"` // signed in with a token, not the password
}

// Ping signs in and reads what the server is.
func (c *Client) Ping(ctx context.Context) (Info, error) {
	var r response
	if err := c.call(ctx, "ping", nil, &r); err != nil {
		return Info{}, err
	}
	b := r.Body
	return Info{Type: b.Type, ServerVersion: b.ServerVersion, API: b.Version, OpenSubsonic: b.OpenSubsonic, Token: !c.plain.Load()}, nil
}

// Count is how many songs the server holds, when it says (getScanStatus; not every server counts).
func (c *Client) Count(ctx context.Context) (n int64, scanning, ok bool) {
	var r response
	if c.call(ctx, "getScanStatus", nil, &r) != nil || r.Body.ScanStatus == nil {
		return 0, false, false
	}
	return r.Body.ScanStatus.Count, r.Body.ScanStatus.Scanning, r.Body.ScanStatus.Count > 0
}

// Song is one song of the server.
type Song struct {
	ID            string      `json:"id"`
	Title         string      `json:"title"`
	Artist        string      `json:"artist"`
	ArtistID      string      `json:"artistId"`
	DisplayArtist string      `json:"displayArtist"` // OpenSubsonic 完整歌手署名
	Artists       []ArtistRef `json:"artists"`       // OpenSubsonic 多歌手列表
	Album         string      `json:"album"`
	AlbumID       string      `json:"albumId"`
	CoverArt      string      `json:"coverArt"`
	Duration      int         `json:"duration"` // seconds
	Suffix        string      `json:"suffix"`
	ContentType   string      `json:"contentType"`
	BitRate       int         `json:"bitRate"`
	Track         int         `json:"track"`
	DiscNumber    int         `json:"discNumber"`
	Year          int         `json:"year"`
	Size          int64       `json:"size"`
	Path          string      `json:"path"`
	Parent        string      `json:"parent"`
	Starred       string      `json:"starred"` // when it was starred; empty: it is not
	Created       string      `json:"created"`
	SamplingRate  int         `json:"samplingRate"` // OpenSubsonic
	BitDepth      int         `json:"bitDepth"`     // OpenSubsonic
	IsDir         bool        `json:"isDir"`
	Type          string      `json:"type"` // music, podcast…
	IsLocal       bool        `json:"isLocal"`
}

// Album is an album as the server keeps it; Song is filled when it is read whole.
type Album struct {
	ID            string      `json:"id"`
	Name          string      `json:"name"`
	Artist        string      `json:"artist"`
	ArtistID      string      `json:"artistId"`
	DisplayArtist string      `json:"displayArtist"`
	Artists       []ArtistRef `json:"artists"`
	CoverArt      string      `json:"coverArt"`
	SongCount     int         `json:"songCount"`
	Year          int         `json:"year"`
	Song          []Song      `json:"song"`
}

// Artist is an artist as the server keeps them; Album is filled when they are read whole.
type Artist struct {
	ID             string  `json:"id"`
	Name           string  `json:"name"`
	CoverArt       string  `json:"coverArt"`
	ArtistImageURL string  `json:"artistImageUrl"`
	AlbumCount     int     `json:"albumCount"`
	Album          []Album `json:"album"`
}

// Playlist is one of the account's playlists; Entry is filled when it is read whole.
type Playlist struct {
	ID        string `json:"id"`
	Name      string `json:"name"`
	SongCount int    `json:"songCount"`
	CoverArt  string `json:"coverArt"`
	Entry     []Song `json:"entry"`
}

// Search finds songs: only songs, no artists or albums.
func (c *Client) Search(ctx context.Context, query string, count, offset int) ([]Song, error) {
	q := url.Values{"query": {query}, "artistCount": {"0"}, "albumCount": {"0"},
		"songCount": {strconv.Itoa(count)}, "songOffset": {strconv.Itoa(offset)}}
	var r response
	if err := c.call(ctx, "search3", q, &r); err != nil {
		return nil, err
	}
	if r.Body.SearchResult3 == nil {
		return nil, nil
	}
	return r.Body.SearchResult3.Song, nil
}

// SearchAlbums finds albums, size of them after offset.
func (c *Client) SearchAlbums(ctx context.Context, query string, size, offset int) ([]Album, error) {
	q := url.Values{"query": {query}, "artistCount": {"0"}, "songCount": {"0"},
		"albumCount": {strconv.Itoa(size)}, "albumOffset": {strconv.Itoa(offset)}}
	var r response
	if err := c.call(ctx, "search3", q, &r); err != nil || r.Body.SearchResult3 == nil {
		return nil, err
	}
	return r.Body.SearchResult3.Album, nil
}

// SearchArtists finds artists, size of them after offset.
func (c *Client) SearchArtists(ctx context.Context, query string, size, offset int) ([]Artist, error) {
	q := url.Values{"query": {query}, "albumCount": {"0"}, "songCount": {"0"},
		"artistCount": {strconv.Itoa(size)}, "artistOffset": {strconv.Itoa(offset)}}
	var r response
	if err := c.call(ctx, "search3", q, &r); err != nil || r.Body.SearchResult3 == nil {
		return nil, err
	}
	return r.Body.SearchResult3.Artist, nil
}

// Album reads an album with its songs.
func (c *Client) Album(ctx context.Context, id string) (Album, error) {
	var r response
	if err := c.call(ctx, "getAlbum", url.Values{"id": {id}}, &r); err != nil {
		return Album{}, err
	}
	if r.Body.Album == nil {
		return Album{}, ErrNotFound
	}
	return *r.Body.Album, nil
}

// Artist reads an artist with their albums, without the songs.
func (c *Client) Artist(ctx context.Context, id string) (Artist, error) {
	var r response
	if err := c.call(ctx, "getArtist", url.Values{"id": {id}}, &r); err != nil {
		return Artist{}, err
	}
	if r.Body.Artist == nil {
		return Artist{}, ErrNotFound
	}
	return *r.Body.Artist, nil
}

// Stream is the address of a song as MP3 at most kbps, the one format every speaker plays.
// It carries the account: it stays on this server.
func (c *Client) Stream(id string, kbps int) string {
	return c.endpoint("stream", url.Values{"id": {id}, "format": {"mp3"}, "maxBitRate": {strconv.Itoa(kbps)}, "estimateContentLength": {"true"}})
}

// Original 返回不限码率、不经转码的原始音频流地址。
func (c *Client) Original(id string) string {
	return c.endpoint("stream", url.Values{"id": {id}, "format": {"raw"}, "maxBitRate": {"0"}})
}

// Download 返回标准 Subsonic 的原始文件下载端点地址。
func (c *Client) Download(id string) string {
	return c.endpoint("download", url.Values{"id": {id}})
}

// StartScan 触发 Subsonic 服务器执行曲库增量扫描。
func (c *Client) StartScan(ctx context.Context) error {
	var r response
	return c.call(ctx, "startScan", nil, &r)
}

// Seconds is a duration in seconds as the API counts.
func Seconds(n int) time.Duration { return time.Duration(n) * time.Second }

// Starred lists the starred songs.
func (c *Client) Starred(ctx context.Context) ([]Song, error) {
	var r response
	if err := c.call(ctx, "getStarred2", nil, &r); err != nil {
		return nil, err
	}
	if r.Body.Starred2 == nil {
		return nil, nil
	}
	return r.Body.Starred2.Song, nil
}

// Star stars a song, or takes the star away.
func (c *Client) Star(ctx context.Context, id string, on bool) error {
	method := "star"
	if !on {
		method = "unstar"
	}
	var r response
	return c.call(ctx, method, url.Values{"id": {id}}, &r)
}

// Playlists lists the account's playlists, without their songs.
func (c *Client) Playlists(ctx context.Context) ([]Playlist, error) {
	var r response
	if err := c.call(ctx, "getPlaylists", nil, &r); err != nil {
		return nil, err
	}
	if r.Body.Playlists == nil {
		return nil, nil
	}
	return r.Body.Playlists.Playlist, nil
}

func (c *Client) CreatePlaylist(ctx context.Context, name string) (string, error) {
	var r response
	if err := c.call(ctx, "createPlaylist", url.Values{"name": {name}}, &r); err != nil {
		return "", err
	}
	if r.Body.Playlist != nil {
		return r.Body.Playlist.ID, nil
	}
	return "", nil
}

// Playlist reads a playlist whole.
func (c *Client) Playlist(ctx context.Context, id string) (Playlist, error) {
	var r response
	if err := c.call(ctx, "getPlaylist", url.Values{"id": {id}}, &r); err != nil {
		return Playlist{}, err
	}
	if r.Body.Playlist == nil {
		return Playlist{}, ServerError{Message: "没有这个歌单"}
	}
	return *r.Body.Playlist, nil
}

// PutInPlaylist adds a song to a playlist, or takes every copy of it out. changed: it was not
// already as asked.
func (c *Client) PutInPlaylist(ctx context.Context, playlist, id string, on bool) (bool, error) {
	p, err := c.Playlist(ctx, playlist)
	if err != nil {
		return false, err
	}
	q := url.Values{"playlistId": {playlist}}
	for i, s := range p.Entry {
		if s.ID != id {
			continue
		}
		if on {
			return false, nil
		}
		q.Add("songIndexToRemove", strconv.Itoa(i))
	}
	if on {
		q.Set("songIdToAdd", id)
	} else if !q.Has("songIndexToRemove") {
		return false, nil
	}
	var r response
	return true, c.call(ctx, "updatePlaylist", q, &r)
}

type structuredLyric struct {
	Lang   string `json:"lang"`
	Synced bool   `json:"synced"`
	Offset int    `json:"offset"`
	Line   []struct {
		Start *int   `json:"start"`
		Value string `json:"value"`
	} `json:"line"`
}

// inlineMetaRe 匹配行内残留的控制标签或畸形负时间戳（如 [ver:v1.0]、[00:-1.000]）。
var inlineMetaRe = regexp.MustCompile(`^\s*(?:\[[a-zA-Z0-9_-]+:[^\]]*\]|\[\d+:-?[0-9.:-]+\])\s*`)

func cleanLyricValue(raw string) string {
	s := strings.TrimSpace(raw)
	for {
		next := strings.TrimSpace(inlineMetaRe.ReplaceAllString(s, ""))
		if next == s {
			break
		}
		s = next
	}
	return s
}

func isTranslationLang(lang string) bool {
	l := strings.ToLower(strings.TrimSpace(lang))
	return l == "zh" || l == "zho" || l == "chi" || strings.HasPrefix(l, "zh-") || strings.HasPrefix(l, "zh_")
}

func isPlaceholderLyrics(s string) bool {
	l := strings.ToLower(strings.TrimSpace(s))
	if l == "" {
		return true
	}
	return strings.Contains(l, "lyrics not found") ||
		strings.Contains(l, "getlyricsbysongid") ||
		l == "no lyrics" || l == "暂无歌词"
}

type timedLine struct {
	ms   int
	text string
}

func formatStructuredLyrics(items []structuredLyric) string {
	var syncedTracks [][]timedLine
	var syncedLangs []string
	var plainFallback string

	for _, item := range items {
		if item.Synced {
			var lines []timedLine
			for _, ln := range item.Line {
				if ln.Start == nil {
					continue
				}
				val := cleanLyricValue(ln.Value)
				if val == "" {
					continue
				}
				ms := max(*ln.Start+item.Offset, 0)
				lines = append(lines, timedLine{ms: ms, text: val})
			}
			if len(lines) > 0 {
				syncedTracks = append(syncedTracks, lines)
				syncedLangs = append(syncedLangs, item.Lang)
				continue
			}
		}
		if plainFallback == "" {
			var pb strings.Builder
			for _, ln := range item.Line {
				if val := cleanLyricValue(ln.Value); val != "" {
					pb.WriteString(val)
					pb.WriteByte('\n')
				}
			}
			plainFallback = strings.TrimSpace(pb.String())
		}
	}

	if len(syncedTracks) == 0 {
		if isPlaceholderLyrics(plainFallback) {
			return ""
		}
		return plainFallback
	}

	primary := syncedTracks[0]
	var trans []timedLine
	if len(syncedTracks) > 1 {
		for i := 1; i < len(syncedTracks); i++ {
			if isTranslationLang(syncedLangs[i]) && !isTranslationLang(syncedLangs[0]) {
				trans = syncedTracks[i]
				break
			}
		}
		if trans == nil && !isTranslationLang(syncedLangs[0]) && isTranslationLang(syncedLangs[1]) {
			trans = syncedTracks[1]
		}
	}

	merged := make([]timedLine, 0, len(primary)+len(trans))
	merged = append(merged, primary...)
	// 若存在中文译文轨，将毫秒级微小偏差（≤350ms）吸附到主歌词行时间戳，并按时间稳定排序为标准双语 LRC
	for _, tr := range trans {
		snap := tr.ms
		bestDiff := 351
		sameText := false
		for _, p := range primary {
			diff := p.ms - tr.ms
			if diff < 0 {
				diff = -diff
			}
			if diff < bestDiff {
				bestDiff = diff
				snap = p.ms
				sameText = strings.EqualFold(strings.TrimSpace(p.text), strings.TrimSpace(tr.text))
			}
		}
		if sameText || tr.text == "//" {
			continue
		}
		merged = append(merged, timedLine{ms: snap, text: tr.text})
	}
	slices.SortStableFunc(merged, func(a, b timedLine) int {
		return a.ms - b.ms
	})

	var b strings.Builder
	for _, ln := range merged {
		fmt.Fprintf(&b, "[%02d:%02d.%02d]%s\n", ln.ms/60000, ln.ms/1000%60, ln.ms%1000/10, ln.text)
	}
	return strings.TrimSpace(b.String())
}

// Lyrics 优先通过 OpenSubsonic getLyricsBySongId 获取结构化同步/双语歌词并格式化为 LRC，
// 若服务端不支持或无结果则回退到 getLyrics。
func (c *Client) Lyrics(ctx context.Context, s Song) (string, error) {
	var r response
	if s.ID != "" && c.call(ctx, "getLyricsBySongId", url.Values{"id": {s.ID}}, &r) == nil && r.Body.LyricsList != nil {
		if text := formatStructuredLyrics(r.Body.LyricsList.StructuredLyrics); text != "" {
			return text, nil
		}
	}
	if strings.TrimSpace(s.Title) == "" {
		return "", nil
	}
	r = response{}
	if err := c.call(ctx, "getLyrics", url.Values{"artist": {s.Artist}, "title": {s.Title}}, &r); err != nil {
		return "", err
	}
	if r.Body.Lyrics == nil || isPlaceholderLyrics(r.Body.Lyrics.Value) {
		return "", nil
	}
	return strings.TrimSpace(r.Body.Lyrics.Value), nil
}

// CoverArt is the address of a cover at size pixels.
func (c *Client) CoverArt(id string, size int) string {
	return c.endpoint("getCoverArt", url.Values{"id": {id}, "size": {strconv.Itoa(size)}})
}

// Get fetches an address this client made (Stream, Original, CoverArt); rng is a Range value or "".
func (c *Client) Get(ctx context.Context, addr, rng string) (*http.Response, error) {
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, addr, nil)
	if err != nil {
		return nil, ErrAddress
	}
	if rng != "" {
		req.Header.Set("Range", rng)
	}
	resp, err := c.http.Do(req)
	if err != nil {
		if errors.Is(err, context.DeadlineExceeded) {
			return nil, ErrTimeout
		}
		return nil, ErrUnreachable
	}
	return resp, nil
}

// Song reads one song.
func (c *Client) Song(ctx context.Context, id string) (Song, error) {
	var r response
	if err := c.call(ctx, "getSong", url.Values{"id": {id}}, &r); err != nil {
		return Song{}, err
	}
	if r.Body.Song == nil {
		return Song{}, ServerError{Message: "没有这首歌"}
	}
	return *r.Body.Song, nil
}
