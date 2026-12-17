package subsonic

import (
	"context"
	"encoding/base64"
	"errors"
	"io"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"time"

	"trackferry/internal/online"
)

// Prefix starts the platform name of every server: subsonic-<id>.
const Prefix = "subsonic-"

// Source is a server as one of the online platforms: searched like the others, its songs
// played through the relay.
type Source struct {
	c     *Client
	name  string
	label string
	brand string
	badge string
}

var (
	_ online.Lyricist   = (*Source)(nil)
	_ online.SlowSource = (*Source)(nil)
)

// SearchBudget 为异地或实时聚合型 Subsonic 服务提供更充裕的搜索预算。
func (s *Source) SearchBudget() time.Duration { return 4200 * time.Millisecond }

// Name implements online.Source.
func (s *Source) Name() string { return s.name }

// Label implements online.Labeled.
func (s *Source) Label() string { return s.label }

// Badge implements online.Badged：用户自选的角标图片。
func (s *Source) Badge() string { return s.badge }

// Kind implements online.Labeled.
func (s *Source) Kind() string { return "subsonic" }

// Brand implements online.Labeled: the server's software, as it says; "subsonic" when it
// does not say.
func (s *Source) Brand() string {
	if b := strings.ToLower(strings.TrimSpace(s.brand)); b != "" {
		return b
	}
	return "subsonic"
}

// Search implements online.Source.
func (s *Source) Search(ctx context.Context, q string) ([]online.Candidate, error) {
	n, size := online.PageOf(ctx)
	songs, err := s.c.Search(ctx, strings.TrimSpace(q), size, (n-1)*size)
	if err != nil {
		return nil, err
	}
	out := make([]online.Candidate, 0, len(songs))
	srvID := strings.TrimPrefix(s.name, Prefix)
	for _, x := range songs {
		if x.ID == "" || strings.TrimSpace(x.Title) == "" || x.IsDir || x.IsLocal {
			continue
		}
		d := Seconds(x.Duration)
		origin := ResolveSongOrigin(s.brand, x)
		artist := cleanArtist(x.Artist, x.DisplayArtist, x.Artists)
		album := cleanAlbum(x.Album)
		art := x.CoverArt
		if art == "" {
			art = x.AlbumID
		}
		out = append(out, online.Candidate{
			Source: s.name, Origin: origin, ID: x.ID,
			Title: strings.TrimSpace(x.Title), Artist: artist, Album: album,
			Duration: d, DurationMS: d.Milliseconds(), Note: note(x), Format: format(x),
			File:  online.Tech{Kbps: x.BitRate, SampleRate: x.SamplingRate, Bits: x.BitDepth},
			Cover: coverID(srvID, art),
		})
	}
	return out, nil
}

// Lyrics 实现 online.Lyricist，使 Subsonic 音源能够为在线播放与本地曲库补词提供同步/双语 LRC 歌词。
func (s *Source) Lyrics(ctx context.Context, c online.Candidate) (string, error) {
	lrc, err := s.c.Lyrics(ctx, Song{ID: c.ID, Title: c.Title, Artist: c.Artist})
	if err != nil {
		return "", err
	}
	if strings.TrimSpace(lrc) == "" {
		return "", online.ErrNoLyrics
	}
	return lrc, nil
}

// format is what the file is: its suffix, with Apple Lossless told apart from AAC, which
// both come as .m4a.
func format(x Song) string {
	f := strings.ToLower(strings.TrimPrefix(x.Suffix, "."))
	if (f == "m4a" || f == "mp4") && x.BitRate > 400 {
		return "alac"
	}
	return f
}

// lossless are the formats that keep everything; speakers vary in whether they take them.
var lossless = map[string]bool{"flac": true, "wav": true, "alac": true, "ape": true, "aiff": true, "aif": true, "wv": true, "dsf": true, "dff": true}

// takes reports whether p plays a file of format f as it is.
func takes(p online.Player, f string) bool { return p.Takes(f) }

// note says what the file is, when the server says: FLAC 无损, MP3 320k.
func note(x Song) string {
	f := strings.ToUpper(x.Suffix)
	switch {
	case f == "":
		return ""
	case lossless[format(x)]:
		if format(x) == "alac" {
			return "ALAC 无损"
		}
		return f + " 无损"
	case x.BitRate > 0:
		return f + " " + strconv.Itoa(x.BitRate) + "k"
	}
	return f
}

// Resolve implements online.Source: the song as MP3 at the quality asked, which every player
// takes. Addresses offers the original file to players that take it; whatever plays a song
// from here goes through online.Shaper (the opener does), or it always gets the MP3.
func (s *Source) Resolve(ctx context.Context, c online.Candidate) (string, error) {
	return s.c.Stream(c.ID, kbps(ctx)), nil
}

// Trust implements online.Trusted. The server said how long the song is, so its MP3 is not
// probed: that would have it convert the start of the song, whoever plays it. A first byte of
// the file as kept shows the server is there and lets this account have it; when it does not,
// the MP3 address is probed as with any platform.
func (s *Source) Trust(ctx context.Context, u string, c online.Candidate) (online.Stream, bool) {
	ctx, cancel := context.WithTimeout(ctx, 8*time.Second)
	defer cancel()
	dur := c.Duration
	if dur <= 0 {
		if sg, err := s.c.Song(ctx, c.ID); err == nil && sg.Duration > 0 {
			dur = Seconds(sg.Duration)
		}
	}
	if dur <= 0 {
		return online.Stream{}, false
	}
	resp, err := s.c.Get(ctx, s.c.Original(c.ID), "bytes=0-0")
	if err != nil {
		return online.Stream{}, false
	}
	resp.Body.Close()
	ctype := strings.ToLower(resp.Header.Get("Content-Type"))
	if resp.StatusCode >= 300 || strings.Contains(ctype, "json") || strings.Contains(ctype, "xml") || strings.HasPrefix(ctype, "text/") {
		return online.Stream{}, false
	}
	return online.Stream{URL: u, Duration: dur, Type: "audio/mpeg", Kbps: kbps(ctx), SampleRate: 44100}, true
}

func kbps(ctx context.Context) int {
	if online.QualityOf(ctx) == online.Standard {
		return 128
	}
	return 320
}

// Addresses implements online.Shaper. The original file goes to a player that takes it as it
// is, unless the standard quality was asked for; when the server refuses the original (some
// only let chosen users download), the MP3 is next.
// A song whose format the server did not say is played as MP3.
func (s *Source) Addresses(u string, c online.Candidate, p online.Player) []string {
	if p.Format == "mp3" {
		if p.Original && c.Format == "mp3" {
			return []string{s.c.Original(c.ID)}
		}
		return []string{u}
	}
	if p.Format != "" {
		if p.Format != c.Format {
			return nil
		}
		return []string{s.c.Original(c.ID)}
	}
	if c.Format == "" || !takes(p, c.Format) {
		return []string{u}
	}
	if q, err := url.Parse(u); err == nil && q.Query().Get("maxBitRate") == "128" {
		return []string{u} // the standard quality was asked for: smaller files, not the best ones
	}
	return []string{s.c.Original(c.ID), u}
}

// CoverPrefix starts the cover ID of a server's picture: sub-<server ID>-<its cover ID>. The
// picture is fetched by the server here, signed in: its address, which holds the sign-in, never
// reaches a browser.
const CoverPrefix = "sub-"

func coverID(server, art string) string {
	art = strings.TrimSpace(art)
	if server == "" || art == "" || len(art) > 800 {
		return ""
	}
	return CoverPrefix + server + "-" + base64.RawURLEncoding.EncodeToString([]byte(art))
}

func isDirectURL(s string) bool {
	return strings.HasPrefix(s, "http://") || strings.HasPrefix(s, "https://")
}

// Cover 获取服务器条目的封面图片，兼容标准封面 ID 与直接图床 URL（如专辑或歌手外链图）。
func (m *Manager) Cover(ctx context.Context, id string, size int) (*http.Response, error) {
	server, art, ok := strings.Cut(strings.TrimPrefix(id, CoverPrefix), "-")
	b, err := base64.RawURLEncoding.DecodeString(art)
	if !ok || err != nil || len(b) == 0 {
		return nil, ErrAddress
	}
	m.mu.Lock()
	i, found := m.find(server)
	var sv Server
	if found {
		sv = m.list[i]
	}
	if m.publicHTTP == nil { // 建一次共用，不是每张外链封面都新建连接池
		m.publicHTTP = online.PublicClient()
	}
	pub := m.publicHTTP
	m.mu.Unlock()
	if !found {
		return nil, ErrAddress
	}
	rawArt := string(b)
	if isDirectURL(rawArt) {
		req, reqErr := http.NewRequestWithContext(ctx, http.MethodGet, rawArt, nil)
		if reqErr == nil {
			req.Header.Set("User-Agent", "Mozilla/5.0")
			if resp, doErr := pub.Do(req); doErr == nil {
				ct := strings.ToLower(resp.Header.Get("Content-Type"))
				if resp.StatusCode == http.StatusOK && !strings.Contains(ct, "html") && !strings.Contains(ct, "json") {
					return resp, nil
				}
				resp.Body.Close()
			}
		}
	}
	c, err := client(sv)
	if err != nil {
		return nil, err
	}
	m.mu.Lock()
	hc := m.http
	m.mu.Unlock()
	if hc == nil {
		hc = online.Client()
	}
	c.http = hc
	return c.Get(ctx, c.CoverArt(rawArt, size), "")
}

// FetchCoverBytes 读取封面的完整图片字节与规范化 MIME 类型，供转存内嵌封面使用。
func (m *Manager) FetchCoverBytes(ctx context.Context, source, coverArt string) ([]byte, string, error) {
	srvID, ok := strings.CutPrefix(source, Prefix)
	if !ok || srvID == "" || strings.TrimSpace(coverArt) == "" {
		return nil, "", errors.New("no cover")
	}
	cid := coverArt
	if !strings.HasPrefix(cid, CoverPrefix) {
		cid = coverID(srvID, coverArt)
	}
	if cid == "" {
		return nil, "", errors.New("no cover")
	}
	resp, err := m.Cover(ctx, cid, 1024)
	if err != nil {
		return nil, "", err
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		return nil, "", errors.New("cover http status")
	}
	data, err := io.ReadAll(io.LimitReader(resp.Body, 8<<20))
	if err != nil || len(data) < 16 {
		return nil, "", errors.New("empty cover")
	}
	mime := http.DetectContentType(data)
	switch mime {
	case "image/jpeg", "image/png", "image/webp", "image/gif":
		return data, mime, nil
	default:
		return nil, "", errors.New("not image")
	}
}
