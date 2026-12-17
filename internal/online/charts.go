package online

import (
	"context"
	"errors"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"sync"
	"time"
)

// Chart is one of a platform's charts.
type Chart struct {
	Platform string   `json:"platform"` // netease | kuwo | kugou | qq
	Key      string   `json:"key"`      // hot | new | soaring | …: the same kind of chart has the same key everywhere
	Title    string   `json:"title"`
	Also     []string `json:"-"` // other names people call it by
	id       string
}

// ChartSongs is a chart as it stands.
type ChartSongs struct {
	Chart
	Songs []Saved `json:"-"`
	AtMS  int64   `json:"at_ms"` // when it was read
}

// Chart platforms, in the order they are shown.
var ChartPlatforms = []string{"netease", "kuwo", "kugou", "qq"}

// PlatformName names a chart platform for people.
func PlatformName(p string) string {
	switch p {
	case "netease":
		return "网易云"
	case "kuwo":
		return "酷我"
	case "kugou":
		return "酷狗"
	case "qq":
		return "QQ 音乐"
	}
	return p
}

var charts = []Chart{
	{Platform: "netease", Key: "hot", Title: "热歌榜", id: "3778678"},
	{Platform: "netease", Key: "new", Title: "新歌榜", id: "3779629"},
	{Platform: "netease", Key: "soaring", Title: "飙升榜", id: "19723756"},
	{Platform: "netease", Key: "original", Title: "原创榜", id: "2884035"},
	{Platform: "kuwo", Key: "hot", Title: "热歌榜", id: "16"},
	{Platform: "kuwo", Key: "new", Title: "新歌榜", id: "17"},
	{Platform: "kuwo", Key: "soaring", Title: "飙升榜", id: "93"},
	{Platform: "kuwo", Key: "sales", Title: "畅销榜", id: "145"},
	{Platform: "kugou", Key: "hot", Title: "TOP500", Also: []string{"热歌榜", "TOP五百", "top500"}, id: "8888"},
	{Platform: "kugou", Key: "new", Title: "新歌榜", id: "31308"},
	{Platform: "kugou", Key: "soaring", Title: "飙升榜", id: "6666"},
	{Platform: "kugou", Key: "viral", Title: "网络红歌榜", Also: []string{"红歌榜", "网络热歌榜"}, id: "23784"},
	{Platform: "qq", Key: "hot", Title: "热歌榜", Also: []string{"巅峰榜热歌"}, id: "26"},
	{Platform: "qq", Key: "new", Title: "新歌榜", Also: []string{"巅峰榜新歌"}, id: "27"},
	{Platform: "qq", Key: "soaring", Title: "飙升榜", id: "62"},
	{Platform: "qq", Key: "pop", Title: "流行指数榜", Also: []string{"流行榜", "巅峰榜流行指数"}, id: "4"},
}

// Charts lists every chart, platform by platform.
func Charts() []Chart { return append([]Chart(nil), charts...) }

// ChartOf is a platform's chart by its key.
func ChartOf(platform, key string) (Chart, bool) {
	for _, c := range charts {
		if c.Platform == platform && c.Key == key {
			return c, true
		}
	}
	return Chart{}, false
}

// Names are what a chart is called, its title first.
func (c Chart) Names() []string { return append([]string{c.Title}, c.Also...) }

// chartSize is how many songs of a chart are read.
const chartSize = 100

// chartFresh is how long a chart read is used again.
const chartFresh = 30 * time.Minute

// ErrNoChart is a chart that is not there.
var ErrNoChart = errors.New("没有这个榜单")

// ChartReader reads charts; read ones are kept for half an hour. Charts are read without signing
// in to anything.
type ChartReader struct {
	Client  *http.Client
	Netease *Netease          // reads 网易云's, whose charts are playlists
	Base    map[string]string // endpoint overrides for tests, by platform

	mu   sync.Mutex
	kept map[string]ChartSongs
	busy map[string]*sync.Mutex
}

// Read gets a chart's songs, from what was read in the last half hour when it can.
func (r *ChartReader) Read(ctx context.Context, platform, key string) (ChartSongs, error) {
	c, ok := ChartOf(platform, key)
	if !ok {
		return ChartSongs{}, ErrNoChart
	}
	k := platform + "/" + key
	r.mu.Lock()
	if r.busy == nil {
		r.busy, r.kept = map[string]*sync.Mutex{}, map[string]ChartSongs{}
	}
	one := r.busy[k]
	if one == nil {
		one = &sync.Mutex{}
		r.busy[k] = one
	}
	r.mu.Unlock()
	one.Lock() // one read at a time per chart: the others wait for it
	defer one.Unlock()
	r.mu.Lock()
	had, ok := r.kept[k]
	r.mu.Unlock()
	if ok && time.Since(time.UnixMilli(had.AtMS)) < chartFresh {
		return had, nil
	}
	songs, err := r.read(ctx, c)
	if err != nil {
		if ok { // stale beats nothing
			return had, nil
		}
		return ChartSongs{}, err
	}
	out := ChartSongs{Chart: c, Songs: songs, AtMS: time.Now().UnixMilli()}
	r.mu.Lock()
	r.kept[k] = out
	r.mu.Unlock()
	return out, nil
}

// Kept is a chart read lately, without reading it.
func (r *ChartReader) Kept(platform, key string) (ChartSongs, bool) {
	r.mu.Lock()
	defer r.mu.Unlock()
	c, ok := r.kept[platform+"/"+key]
	return c, ok
}

func (r *ChartReader) base(platform, def string) string {
	if b := r.Base[platform]; b != "" {
		return b
	}
	return def
}

func (r *ChartReader) read(ctx context.Context, c Chart) ([]Saved, error) {
	ctx, cancel := context.WithTimeout(ctx, 10*time.Second)
	defer cancel()
	switch c.Platform {
	case "netease":
		if r.Netease == nil {
			return nil, ErrNoChart
		}
		l, err := r.Netease.Playlist(ctx, c.id)
		if err != nil {
			return nil, err
		}
		return l.Songs[:min(chartSize, len(l.Songs))], nil
	case "kuwo":
		return r.kuwo(ctx, c.id)
	case "kugou":
		return r.kugou(ctx, c.id)
	case "qq":
		return r.qq(ctx, c.id)
	}
	return nil, ErrNoChart
}

func (r *ChartReader) kuwo(ctx context.Context, id string) ([]Saved, error) {
	v := url.Values{"from": {"pc"}, "fmt": {"json"}, "pn": {"0"}, "rn": {strconv.Itoa(chartSize)}, "type": {"bang"}, "data": {"content"}, "id": {id}}
	var res struct {
		List []struct {
			ID     text `json:"id"`
			Name   text `json:"name"`
			Artist text `json:"artist"`
			Album  text `json:"album"`
		} `json:"musiclist"`
	}
	pics := make(chan map[string]string, 1)
	go func() { pics <- r.kuwoPics(ctx, id) }()
	if err := getJSON(ctx, r.Client, r.base("kuwo", "https://kbangserver.kuwo.cn/ksong.s")+"?"+v.Encode(), nil, &res); err != nil {
		return nil, err
	}
	pic := <-pics
	out := make([]Saved, 0, len(res.List))
	for _, s := range res.List {
		if s.ID == "" || s.Name == "" {
			continue
		}
		// The chart's "duration" is not the song's length (often 20 or less), so none is kept.
		out = append(out, Saved{Source: "kuwo", ID: string(s.ID), Title: unesc(s.Name), Artist: strings.ReplaceAll(unesc(s.Artist), "&", "/"), Album: unesc(s.Album),
			Cover: CoverID(pic[string(s.ID)])})
	}
	return out, nil
}

// kuwoPics are a 酷我 chart's album pictures by song ID. The list read above has none; the web's
// copy of the chart has them, 30 to a page. Pictures are a nicety: what cannot be read is left out.
func (r *ChartReader) kuwoPics(ctx context.Context, id string) map[string]string {
	out := map[string]string{}
	var mu sync.Mutex
	var wg sync.WaitGroup
	for pn := 1; pn <= (chartSize+29)/30; pn++ {
		wg.Go(func() {
			v := url.Values{"bangId": {id}, "pn": {strconv.Itoa(pn)}, "rn": {"30"}, "httpsStatus": {"1"}}
			var res struct {
				Data struct {
					List []struct {
						RID text   `json:"rid"`
						Pic string `json:"pic"`
					} `json:"musicList"`
				} `json:"data"`
			}
			if getJSON(ctx, r.Client, r.base("kuwoweb", "https://wapi.kuwo.cn/api/www/bang/bang/musicList")+"?"+v.Encode(), nil, &res) != nil {
				return
			}
			mu.Lock()
			defer mu.Unlock()
			for _, s := range res.Data.List {
				if s.RID != "" && s.Pic != "" {
					out[string(s.RID)] = s.Pic
				}
			}
		})
	}
	wg.Wait()
	return out
}

func (r *ChartReader) kugou(ctx context.Context, id string) ([]Saved, error) {
	// http only: over https the same address answers with nothing.
	v := url.Values{"rankid": {id}, "page": {"1"}, "pagesize": {strconv.Itoa(chartSize)}, "format": {"json"}}
	var res struct {
		Data struct {
			Info []struct {
				Hash     string `json:"hash"`
				File     text   `json:"filename"` // 歌手 - 歌名
				Name     text   `json:"songname"`
				Singer   text   `json:"singername"` // often null
				Duration text   `json:"duration"`
				Album    text   `json:"album_name"`
				Cover    string `json:"album_sizable_cover"` // with {size} in it
			} `json:"info"`
		} `json:"data"`
	}
	if err := getJSON(ctx, r.Client, r.base("kugou", "http://mobilecdn.kugou.com/api/v3/rank/song")+"?"+v.Encode(), nil, &res); err != nil {
		return nil, err
	}
	out := make([]Saved, 0, len(res.Data.Info))
	for _, s := range res.Data.Info {
		if s.Hash == "" {
			continue
		}
		artist, title := unesc(s.Singer), unesc(s.Name)
		if f := unesc(s.File); artist == "" || title == "" {
			if a, t, ok := strings.Cut(f, " - "); ok {
				artist, title = a, t
			} else if title == "" {
				title = f
			}
		}
		artist = strings.ReplaceAll(artist, "、", "/")
		out = append(out, Saved{Source: "kugou", ID: s.Hash, Title: title, Artist: artist, Album: unesc(s.Album), ListedMS: seconds(s.Duration).Milliseconds(),
			Cover: CoverID(strings.ReplaceAll(s.Cover, "{size}", "400"))})
	}
	return out, nil
}

func (r *ChartReader) qq(ctx context.Context, id string) ([]Saved, error) {
	v := url.Values{"topid": {id}, "format": {"json"}, "page": {"detail"}, "tpl": {"3"}, "type": {"top"}, "song_begin": {"0"}, "song_num": {strconv.Itoa(chartSize)}}
	var res struct {
		List []struct {
			Data struct {
				Mid      string `json:"songmid"`
				Name     text   `json:"songname"`
				Album    text   `json:"albumname"`
				AlbumMid string `json:"albummid"`
				Interval text   `json:"interval"`
				Singer   []struct {
					Name string `json:"name"`
				} `json:"singer"`
			} `json:"data"`
		} `json:"songlist"`
	}
	if err := getJSON(ctx, r.Client, r.base("qq", "https://c.y.qq.com/v8/fcg-bin/fcg_v8_toplist_cp.fcg")+"?"+v.Encode(), map[string]string{"Referer": "https://y.qq.com/"}, &res); err != nil {
		return nil, err
	}
	out := make([]Saved, 0, len(res.List))
	for _, s := range res.List {
		d := s.Data
		if d.Mid == "" || d.Name == "" {
			continue
		}
		var as []string
		for _, a := range d.Singer {
			as = append(as, a.Name)
		}
		// QQ gives no free audio: its songs are kept by name and found elsewhere.
		out = append(out, Saved{Source: "qq", ID: d.Mid, Title: unesc(d.Name), Artist: strings.Join(as, "/"), Album: unesc(d.Album), ListedMS: seconds(d.Interval).Milliseconds(),
			Cover: qqCover(d.AlbumMid)})
	}
	return out, nil
}

// qqCover is QQ 音乐's 300 px picture of an album, by the album's mid.
func qqCover(mid string) string {
	if mid == "" || strings.ContainsAny(mid, "/?#") {
		return ""
	}
	return CoverID("https://y.gtimg.cn/music/photo_new/T002R300x300M000" + mid + ".jpg")
}
