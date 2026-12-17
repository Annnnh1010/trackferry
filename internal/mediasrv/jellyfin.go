package mediasrv

import (
	"bytes"
	"context"
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"path/filepath"
	"strconv"
	"strings"
	"time"

	"trackferry/internal/library"
	"trackferry/internal/store"
)

// Jellyfin is a Jellyfin or an Emby server as the library. The two share their API; where
// they differ (how the token is sent, a few paths), emby says which.
type Jellyfin struct {
	base
	emby    bool
	version string // this program's, as the server is told
	http    *http.Client
}

// NewJellyfin reads the Jellyfin account kept in dir.
func NewJellyfin(dir, version string) (*Jellyfin, error) {
	j := &Jellyfin{base: base{kind: library.KindJellyfin, name: "Jellyfin", prefix: "jf:", path: filepath.Join(dir, "jellyfin.json")}, version: version, http: httpClient()}
	return j, j.load()
}

// NewEmby reads the Emby account kept in dir.
func NewEmby(dir, version string) (*Jellyfin, error) {
	j := &Jellyfin{base: base{kind: library.KindEmby, name: "Emby", prefix: "em:", path: filepath.Join(dir, "emby.json")}, emby: true, version: version, http: httpClient()}
	return j, j.load()
}

// item is what the servers say of a song, a playlist or an album.
type item struct {
	ID                   string            `json:"Id"`
	Name                 string            `json:"Name"`
	Type                 string            `json:"Type"`
	Album                string            `json:"Album"`
	AlbumID              string            `json:"AlbumId"`
	AlbumArtist          string            `json:"AlbumArtist"`
	Artists              []string          `json:"Artists"`
	RunTimeTicks         int64             `json:"RunTimeTicks"` // 100 ns
	Container            string            `json:"Container"`
	Path                 string            `json:"Path"`
	DateCreated          string            `json:"DateCreated"`
	ChildCount           int               `json:"ChildCount"`
	IndexNumber          int               `json:"IndexNumber"`       // the song's number on its album
	ParentIndexNumber    int               `json:"ParentIndexNumber"` // its disc
	PlaylistItemID       string            `json:"PlaylistItemId"`
	ImageTags            map[string]string `json:"ImageTags"`
	AlbumPrimaryImageTag string            `json:"AlbumPrimaryImageTag"`
	UserData             *struct {
		IsFavorite bool `json:"IsFavorite"`
	} `json:"UserData"`
	MediaSources []struct {
		Container    string `json:"Container"`
		Size         int64  `json:"Size"`
		MediaStreams []struct {
			Type       string `json:"Type"`
			Codec      string `json:"Codec"`
			SampleRate int    `json:"SampleRate"`
			BitDepth   int    `json:"BitDepth"`
		} `json:"MediaStreams"`
	} `json:"MediaSources"`
}

type items struct {
	Items []item `json:"Items"`
	Total int    `json:"TotalRecordCount"`
}

// statusError is an answer that was not a success.
type statusError int

func (e statusError) Error() string {
	switch int(e) {
	case http.StatusUnauthorized, http.StatusForbidden:
		return "服务器不认这个登录，请重新连接"
	case http.StatusNotFound:
		return "服务器上没有这一项"
	}
	return fmt.Sprintf("服务器报错（%d）", int(e))
}

// auth is the header that says who asks.
func (j *Jellyfin) auth(a Account) string {
	v := fmt.Sprintf(`MediaBrowser Client="TrackFerry", Device="TrackFerry", DeviceId="%s", Version="%s"`, a.DeviceID, j.version)
	if a.Token != "" {
		v += fmt.Sprintf(`, Token="%s"`, a.Token)
	}
	return v
}

// request asks the server; out, when not nil, reads a JSON answer. rng is a Range value or "".
func (j *Jellyfin) request(ctx context.Context, a Account, method, path string, q url.Values, body any, rng string) (*http.Response, error) {
	u, err := Base(a.URL)
	if err != nil {
		return nil, err
	}
	u.Path += path
	if q != nil {
		u.RawQuery = q.Encode()
	}
	var rd io.Reader
	if body != nil {
		raw, err := json.Marshal(body)
		if err != nil {
			return nil, err
		}
		rd = bytes.NewReader(raw)
	}
	req, err := http.NewRequestWithContext(ctx, method, u.String(), rd)
	if err != nil {
		return nil, ErrAddress
	}
	if body != nil {
		req.Header.Set("Content-Type", "application/json")
	}
	req.Header.Set("Accept", "application/json")
	if j.emby {
		req.Header.Set("X-Emby-Authorization", j.auth(a))
		if a.Token != "" {
			req.Header.Set("X-Emby-Token", a.Token)
		}
	} else {
		req.Header.Set("Authorization", j.auth(a))
	}
	if rng != "" {
		req.Header.Set("Range", rng)
	}
	resp, err := j.http.Do(req)
	if err != nil {
		return nil, reach(err)
	}
	return resp, nil
}

// call asks the server and reads its JSON answer into out (nil: none wanted).
func (j *Jellyfin) call(ctx context.Context, a Account, method, path string, q url.Values, body, out any) error {
	resp, err := j.request(ctx, a, method, path, q, body, "")
	if err != nil {
		return err
	}
	defer resp.Body.Close()
	if resp.StatusCode >= 300 {
		io.Copy(io.Discard, io.LimitReader(resp.Body, 64<<10))
		return statusError(resp.StatusCode)
	}
	if out == nil {
		return nil
	}
	if err := json.NewDecoder(io.LimitReader(resp.Body, 32<<20)).Decode(out); err != nil {
		return errors.New("服务器的回答读不懂")
	}
	return nil
}

func (j *Jellyfin) do(ctx context.Context, method, path string, q url.Values, out any) error {
	a, err := j.account()
	if err != nil {
		return err
	}
	err = j.call(ctx, a, method, path, q, nil, out)
	j.note(err)
	return err
}

// items lists the account's items as q asks. Jellyfin lists them under /Items for a user;
// Emby, under the user.
func (j *Jellyfin) items(ctx context.Context, q url.Values) (items, error) {
	a, err := j.account()
	if err != nil {
		return items{}, err
	}
	path := "/Items"
	if j.emby {
		path = "/Users/" + url.PathEscape(a.UserID) + "/Items"
	} else {
		q.Set("userId", a.UserID)
	}
	var out items
	err = j.do(ctx, http.MethodGet, path, q, &out)
	return out, err
}

const songFields = "MediaSources,DateCreated,Path"

func songQuery() url.Values {
	return url.Values{"IncludeItemTypes": {"Audio"}, "Recursive": {"true"}, "Fields": {songFields}, "EnableUserData": {"true"}}
}

// publicInfo is what the server says before signing in.
type publicInfo struct {
	ServerName  string `json:"ServerName"`
	Version     string `json:"Version"`
	ProductName string `json:"ProductName"`
	ID          string `json:"Id"`
}

// Login signs in with the password, step by step, and keeps the access token the server
// hands out (not the password).
func (j *Jellyfin) Login(ctx context.Context, raw, user, password string) Report {
	user = strings.TrimSpace(user)
	ctx, cancel := context.WithTimeout(ctx, 15*time.Second)
	defer cancel()
	s, a, info, ok := j.reach(ctx, raw, user == "")
	if !ok {
		return s.r
	}
	var signed struct {
		AccessToken string `json:"AccessToken"`
		User        struct {
			ID   string `json:"Id"`
			Name string `json:"Name"`
		} `json:"User"`
	}
	err := j.call(ctx, a, http.MethodPost, "/Users/AuthenticateByName", nil, map[string]string{"Username": user, "Pw": password}, &signed)
	var se statusError
	switch {
	case errors.As(err, &se) && (se == http.StatusUnauthorized || se == http.StatusForbidden || se == http.StatusBadRequest):
		return s.fail(StepSignIn, ErrSignIn)
	case err != nil:
		return s.fail(StepSignIn, err)
	case signed.AccessToken == "" || signed.User.ID == "":
		return s.fail(StepSignIn, ErrSignIn)
	}
	a.User, a.Token, a.UserID = user, signed.AccessToken, signed.User.ID
	if signed.User.Name != "" {
		a.User = signed.User.Name
	}
	s.ok(StepSignIn, "已登录，只保存服务器给的令牌")
	return j.finish(ctx, s, a, info)
}

// LoginKey links with an API key made in the server's console. A key belongs to no user, so
// user says whose favourites and playlists to use; "" is fine when the server has only one.
func (j *Jellyfin) LoginKey(ctx context.Context, raw, user, key string) Report {
	user, key = strings.TrimSpace(user), strings.TrimSpace(key)
	ctx, cancel := context.WithTimeout(ctx, 15*time.Second)
	defer cancel()
	s, a, info, ok := j.reach(ctx, raw, false)
	if !ok {
		return s.r
	}
	if key == "" {
		return s.fail(StepSignIn, ErrNoKey)
	}
	a.Token, a.Key = key, true
	var users []struct {
		ID     string `json:"Id"`
		Name   string `json:"Name"`
		Policy struct {
			IsDisabled bool `json:"IsDisabled"`
		} `json:"Policy"`
	}
	err := j.call(ctx, a, http.MethodGet, "/Users", nil, nil, &users)
	var se statusError
	switch {
	case errors.As(err, &se) && (se == http.StatusUnauthorized || se == http.StatusForbidden):
		return s.fail(StepSignIn, ErrKey)
	case err != nil:
		return s.fail(StepSignIn, err)
	}
	var names, ids []string // the users that may sign in: a disabled one is no choice
	for _, u := range users {
		if u.Policy.IsDisabled {
			continue
		}
		names, ids = append(names, u.Name), append(ids, u.ID)
		if user != "" && strings.EqualFold(u.Name, user) {
			a.User, a.UserID = u.Name, u.ID
		}
	}
	if user == "" && len(names) == 1 {
		a.User, a.UserID = names[0], ids[0]
	}
	switch {
	case a.UserID != "":
	case user == "" && len(names) > 1:
		return s.fail(StepSignIn, fmt.Errorf("服务器上有 %d 个用户，填上用哪个用户的收藏和歌单", len(names)))
	case user == "":
		return s.fail(StepSignIn, errors.New("服务器上没有可用的用户"))
	default:
		return s.fail(StepSignIn, fmt.Errorf("服务器上没有叫「%s」的用户", user))
	}
	s.ok(StepSignIn, "用 API 密钥连接，用户 "+a.User)
	return j.finish(ctx, s, a, info)
}

// reach checks the address and that it is this kind of server; ok false: s.r says why.
func (j *Jellyfin) reach(ctx context.Context, raw string, noUser bool) (s *steps, a Account, info publicInfo, ok bool) {
	s = newSteps()
	u, err := Base(raw)
	if err != nil {
		s.fail(StepAddress, ErrAddress)
		return
	}
	s.ok(StepAddress, u.Host)
	if noUser {
		s.fail(StepSignIn, ErrNoUser)
		return
	}
	a = Account{URL: u.String(), DeviceID: deviceID()}
	if old, err := j.account(); err == nil && old.DeviceID != "" && old.URL == a.URL {
		a.DeviceID = old.DeviceID // signing in again replaces this program's session rather than adding one
	}
	err = j.call(ctx, a, http.MethodGet, "/System/Info/Public", nil, nil, &info)
	if err == nil && info.Version == "" {
		err = fmt.Errorf("这个地址回答的不是 %s", j.name)
	}
	if err != nil {
		var se statusError
		if errors.As(err, &se) {
			err = fmt.Errorf("这个地址回答的不是 %s", j.name)
		}
		s.fail(StepConnect, err)
		return
	}
	product := strings.ToLower(info.ProductName)
	switch {
	case j.emby && strings.Contains(product, "jellyfin"):
		s.fail(StepConnect, errors.New("这是 Jellyfin，请用 Jellyfin 那张卡片连接"))
		return
	case !j.emby && strings.Contains(product, "emby"):
		s.fail(StepConnect, errors.New("这是 Emby，请用 Emby 那张卡片连接"))
		return
	}
	s.ok(StepConnect, strings.TrimSpace(info.ServerName+" · "+j.name+" "+info.Version))
	return s, a, info, true
}

// finish counts the songs the account sees and keeps the account.
func (j *Jellyfin) finish(ctx context.Context, s *steps, a Account, info publicInfo) Report {
	q := songQuery()
	q.Set("Limit", "0")
	path := "/Items"
	if j.emby {
		path = "/Users/" + url.PathEscape(a.UserID) + "/Items"
	} else {
		q.Set("userId", a.UserID)
	}
	var n items
	if err := j.call(ctx, a, http.MethodGet, path, q, nil, &n); err != nil {
		return s.fail(StepLibrary, err)
	}
	lib := strconv.Itoa(n.Total) + " 首"
	if n.Total == 0 {
		lib = "这个账号看不到音乐，先在服务器上建一个音乐媒体库"
	}
	s.ok(StepLibrary, lib)
	a.ServerName, a.ServerVersion, a.LinkedMS = info.ServerName, info.Version, time.Now().UnixMilli()
	if err := j.keep(a); err != nil {
		return s.fail(StepLibrary, err)
	}
	s.r.OK = true
	v := j.View()
	s.r.View = &v
	return s.r
}

// Logout ends the session on the server, when it answers, and forgets the account.
func (j *Jellyfin) Logout(ctx context.Context) error {
	if a, err := j.account(); err == nil && !a.Key { // an API key stays: it is revoked in the server's console
		ctx, cancel := context.WithTimeout(ctx, 4*time.Second)
		j.call(ctx, a, http.MethodPost, "/Sessions/Logout", nil, nil, nil)
		cancel()
	}
	return j.forget()
}

// Rows reads a page of songs, in the order they were added, so new ones come last.
func (j *Jellyfin) Rows(ctx context.Context, page, size int) ([]library.Row, int, error) {
	q := songQuery()
	q.Set("SortBy", "DateCreated,SortName")
	q.Set("SortOrder", "Ascending")
	q.Set("StartIndex", strconv.Itoa((page-1)*size))
	q.Set("Limit", strconv.Itoa(size))
	got, err := j.items(ctx, q)
	if err != nil {
		return nil, 0, err
	}
	out := make([]library.Row, 0, len(got.Items))
	for _, it := range got.Items {
		out = append(out, j.row(it))
	}
	return out, got.Total, nil
}

func (j *Jellyfin) row(it item) library.Row {
	container, codec, size, rate, bits := it.Container, "", int64(0), 0, 0
	if len(it.MediaSources) > 0 {
		m := it.MediaSources[0]
		if m.Container != "" {
			container = m.Container
		}
		size = m.Size
		for _, st := range m.MediaStreams {
			if strings.EqualFold(st.Type, "Audio") {
				codec, rate, bits = st.Codec, st.SampleRate, st.BitDepth
				break
			}
		}
	}
	// A container may name several ("mov,mp4,m4a"); the file's own suffix settles it.
	suffix := strings.TrimPrefix(strings.ToLower(filepath.Ext(it.Path)), ".")
	f := format(suffix, codec)
	if f == "" {
		for c := range strings.SplitSeq(container, ",") {
			if f = format(c, codec); f != "" {
				break
			}
		}
	}
	name := strings.TrimSpace(it.Name)
	if c := strings.TrimSpace(suffix + " " + codec); c != "" {
		name += "（" + c + "）"
	}
	switch {
	case it.ID == "" || strings.TrimSpace(it.Name) == "":
		return library.Row{Skip: "broken", Name: name}
	case strings.Contains(strings.ToLower(codec), "dts"):
		return library.Row{Skip: "dts", Name: name}
	case f == "":
		return library.Row{Skip: "format", Name: name}
	}
	artist := strings.Join(it.Artists, "/")
	if artist == "" {
		artist = it.AlbumArtist
	}
	t := store.TrackRow{Path: j.prefix + it.ID, GUID: it.ID, Root: j.root(), Size: size, Title: strings.TrimSpace(it.Name),
		Artist: strings.TrimSpace(artist), Album: strings.TrimSpace(it.Album), DurationMS: it.RunTimeTicks / 10_000, Format: f,
		SampleRate: rate, Bits: bits, Tagged: true, AddedMS: added(it.DateCreated),
		TrackNo: max(it.IndexNumber, 0), DiscNo: max(it.ParentIndexNumber, 0)}
	if it.UserData != nil {
		t.Favorite = it.UserData.IsFavorite
	}
	if it.AlbumID != "" {
		t.AlbumID = j.prefix + it.AlbumID
	}
	t.Cover = j.cover(it)
	return library.Row{Track: t, FilePath: it.Path, Name: name}
}

// cover is the cover ID of an item: its own picture, else its album's.
func (j *Jellyfin) cover(it item) string {
	switch {
	case it.ImageTags["Primary"] != "":
		return j.prefix + it.ID
	case it.AlbumPrimaryImageTag != "" && it.AlbumID != "":
		return j.prefix + it.AlbumID
	}
	return ""
}

func (j *Jellyfin) root() string {
	if a, err := j.account(); err == nil && a.ServerName != "" {
		return a.ServerName
	}
	return j.name
}

func (j *Jellyfin) stream(ctx context.Context, path string, q url.Values, rng string) (*http.Response, error) {
	a, err := j.account()
	if err != nil {
		return nil, err
	}
	resp, err := j.request(ctx, a, http.MethodGet, path, q, nil, rng)
	j.note(err)
	if err != nil {
		return nil, err
	}
	return audio(resp)
}

// Open fetches the file as it is kept.
func (j *Jellyfin) Open(ctx context.Context, guid, rng string) (*http.Response, error) {
	return j.stream(ctx, "/Audio/"+url.PathEscape(guid)+"/stream", url.Values{"static": {"true"}}, rng)
}

// MP3 has the server convert the song.
func (j *Jellyfin) MP3(ctx context.Context, guid string, kbps, _ int, w io.Writer) (time.Duration, error) {
	q := url.Values{"audioCodec": {"mp3"}, "audioBitRate": {strconv.Itoa(kbps * 1000)}, "maxAudioChannels": {"2"}, "static": {"false"}}
	resp, err := j.stream(ctx, "/Audio/"+url.PathEscape(guid)+"/stream.mp3", q, "")
	if err != nil {
		return 0, err
	}
	defer resp.Body.Close()
	_, err = io.Copy(w, resp.Body)
	return 0, err
}

func (j *Jellyfin) Cover(ctx context.Context, id, size string) (*http.Response, error) {
	a, err := j.account()
	if err != nil {
		return nil, err
	}
	px, _ := strconv.Atoi(size)
	px = max(px, 160)
	q := url.Values{"maxWidth": {strconv.Itoa(px)}, "maxHeight": {strconv.Itoa(px)}, "quality": {"90"}}
	resp, err := j.request(ctx, a, http.MethodGet, "/Items/"+url.PathEscape(id)+"/Images/Primary", q, nil, "")
	j.note(err)
	if err != nil {
		return nil, err
	}
	return image(resp)
}

// Lyrics reads what Jellyfin keeps of a song's lyrics, as LRC when they are timed. Emby keeps
// lyrics as subtitles of the song, which are not read: other sources fill in.
func (j *Jellyfin) Lyrics(ctx context.Context, guid string) (string, error) {
	if j.emby {
		return "", nil
	}
	var out struct {
		Lyrics []struct {
			Text  string `json:"Text"`
			Start *int64 `json:"Start"` // 100 ns
		} `json:"Lyrics"`
	}
	err := j.do(ctx, http.MethodGet, "/Audio/"+url.PathEscape(guid)+"/Lyrics", nil, &out)
	var se statusError
	if errors.As(err, &se) && se == http.StatusNotFound {
		return "", nil
	}
	if err != nil {
		return "", err
	}
	var b strings.Builder
	for _, l := range out.Lyrics {
		if l.Start != nil {
			ms := *l.Start / 10_000
			fmt.Fprintf(&b, "[%02d:%02d.%02d]", ms/60000, ms/1000%60, ms%1000/10)
		}
		b.WriteString(l.Text)
		b.WriteByte('\n')
	}
	return strings.TrimSpace(b.String()), nil
}

// Favorite marks a song, or takes the mark away. Newer Jellyfin moved the path; the old one
// is tried when the new is not there.
func (j *Jellyfin) Favorite(ctx context.Context, guid string, on bool) error {
	a, err := j.account()
	if err != nil {
		return err
	}
	method := http.MethodPost
	if !on {
		method = http.MethodDelete
	}
	id := url.PathEscape(guid)
	old := "/Users/" + url.PathEscape(a.UserID) + "/FavoriteItems/" + id
	var se statusError
	if !j.emby {
		err = j.call(ctx, a, method, "/UserFavoriteItems/"+id, url.Values{"userId": {a.UserID}}, nil, nil)
		if !errors.As(err, &se) || se != http.StatusNotFound && se != http.StatusMethodNotAllowed {
			j.note(err)
			return err
		}
	}
	err = j.call(ctx, a, method, old, nil, nil, nil)
	if j.emby && !on && errors.As(err, &se) && (se == http.StatusNotFound || se == http.StatusMethodNotAllowed) {
		err = j.call(ctx, a, http.MethodPost, old+"/Delete", nil, nil, nil)
	}
	j.note(err)
	return err
}

func (j *Jellyfin) Favorites(ctx context.Context) ([]library.RemoteSong, error) {
	q := songQuery()
	q.Set("Filters", "IsFavorite")
	q.Set("SortBy", "SortName")
	got, err := j.items(ctx, q)
	return j.remoteSongs(got.Items), err
}

func (j *Jellyfin) Playlists(ctx context.Context) ([]library.RemoteList, error) {
	q := url.Values{"IncludeItemTypes": {"Playlist"}, "Recursive": {"true"}, "Fields": {"ChildCount"}, "SortBy": {"SortName"}}
	got, err := j.items(ctx, q)
	if err != nil {
		return nil, err
	}
	out := make([]library.RemoteList, 0, len(got.Items))
	for _, p := range got.Items {
		out = append(out, library.RemoteList{GUID: p.ID, Name: p.Name, Cover: j.cover(p), Tracks: p.ChildCount})
	}
	return out, nil
}

func (j *Jellyfin) playlist(ctx context.Context, id string) ([]item, error) {
	a, err := j.account()
	if err != nil {
		return nil, err
	}
	var out items
	q := url.Values{"userId": {a.UserID}, "Fields": {songFields}}
	if j.emby {
		q = url.Values{"UserId": {a.UserID}, "Fields": {songFields}}
	}
	err = j.do(ctx, http.MethodGet, "/Playlists/"+url.PathEscape(id)+"/Items", q, &out)
	return out.Items, err
}

func (j *Jellyfin) PlaylistSongs(ctx context.Context, id string) ([]library.RemoteSong, error) {
	all, err := j.playlist(ctx, id)
	return j.remoteSongs(all), err
}

func (j *Jellyfin) CreatePlaylist(ctx context.Context, name string, _ []byte) (string, error) {
	a, err := j.account()
	if err != nil {
		return "", err
	}
	var created struct{ ID string }
	params := url.Values{"name": {name}, "userId": {a.UserID}, "mediaType": {"Audio"}}
	err = j.call(ctx, a, http.MethodPost, "/Playlists", params, nil, &created)
	j.note(err)
	return created.ID, err
}

// PutInPlaylist adds a song to a playlist, or takes every copy of it out.
func (j *Jellyfin) PutInPlaylist(ctx context.Context, playlist, guid string, on bool) (bool, error) {
	all, err := j.playlist(ctx, playlist)
	if err != nil {
		return false, err
	}
	a, err := j.account()
	if err != nil {
		return false, err
	}
	var entries []string
	for _, it := range all {
		if it.ID == guid {
			if on {
				return false, nil
			}
			entries = append(entries, it.PlaylistItemID)
		}
	}
	path := "/Playlists/" + url.PathEscape(playlist) + "/Items"
	if on {
		err = j.call(ctx, a, http.MethodPost, path, url.Values{"ids": {guid}, "userId": {a.UserID}}, nil, nil)
	} else if len(entries) > 0 {
		err = j.call(ctx, a, http.MethodDelete, path, url.Values{"entryIds": {strings.Join(entries, ",")}}, nil, nil)
	} else {
		return false, nil
	}
	j.note(err)
	return err == nil, err
}

// TriggerScan 通知 Jellyfin 或 Emby 刷新媒体库索引。
func (j *Jellyfin) TriggerScan(ctx context.Context) error {
	return j.do(ctx, http.MethodPost, "/Library/Refresh", nil, nil)
}

// RecentRows 按创建时间倒序拉取 Jellyfin/Emby 中最新入库的音频项。
func (j *Jellyfin) RecentRows(ctx context.Context, _ string, limit int) ([]library.Row, error) {
	q := songQuery()
	q.Set("SortBy", "DateCreated,SortName")
	q.Set("SortOrder", "Descending")
	q.Set("StartIndex", "0")
	q.Set("Limit", strconv.Itoa(max(limit, 30)))
	got, err := j.items(ctx, q)
	if err != nil {
		return nil, err
	}
	out := make([]library.Row, 0, len(got.Items))
	for _, it := range got.Items {
		out = append(out, j.row(it))
	}
	return out, nil
}

func (j *Jellyfin) remoteSongs(all []item) []library.RemoteSong {
	out := make([]library.RemoteSong, 0, len(all))
	for _, it := range all {
		if it.Type != "" && it.Type != "Audio" {
			continue
		}
		artist := strings.Join(it.Artists, "/")
		if artist == "" {
			artist = it.AlbumArtist
		}
		out = append(out, library.RemoteSong{GUID: it.ID, Title: it.Name, Artist: artist, Album: it.Album, DurationMS: it.RunTimeTicks / 10_000})
	}
	return out
}

// deviceID names this program to the server, so its sessions show as one device.
func deviceID() string {
	b := make([]byte, 12)
	rand.Read(b)
	return "trackferry-" + hex.EncodeToString(b)
}

var (
	_ library.Server = (*Jellyfin)(nil)
	_ library.Server = (*Navidrome)(nil)
)
