package subsonic

import (
	"context"
	"crypto/rand"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"errors"
	"io/fs"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
	"time"
	"unicode/utf8"

	"trackferry/internal/online"
)

// MaxServers bounds how many servers can be added.
const MaxServers = 8

// MaxName bounds a server's name.
const MaxName = 24

// Server is one server as kept on disk, in the private directory only. A server that takes
// tokens keeps a token made once from the password (Salt, Token), not the password; only one
// that refuses them keeps the password itself, as it must sign in with it.
type Server struct {
	ID            string `json:"id"`
	Name          string `json:"name"`
	URL           string `json:"url"`
	User          string `json:"user"`
	Password      string `json:"password,omitempty"`
	Salt          string `json:"salt,omitempty"`
	Token         string `json:"token,omitempty"`
	Type          string `json:"type,omitempty"`
	ServerVersion string `json:"server_version,omitempty"`
	AddedMS       int64  `json:"added_ms"`
	Keep          bool   `json:"keep,omitempty"`     // its songs heard are kept here, as the platforms' are
	KeepMP3       bool   `json:"keep_mp3,omitempty"` // kept as MP3 rather than as the original file
	CastMP3       bool   `json:"cast_mp3,omitempty"` // use the compatibility format for casting
	Badge         string `json:"badge,omitempty"`    // 用户自选的角标图片（data URL）；空为服务器软件徽标
}

// View is a server as the pages see it: never the password.
type View struct {
	ID            string `json:"id"`
	Source        string `json:"source"` // its name among the online platforms
	Name          string `json:"name"`
	URL           string `json:"url"`
	User          string `json:"user"`
	Type          string `json:"type,omitempty"`
	ServerVersion string `json:"server_version,omitempty"`
	AddedMS       int64  `json:"added_ms"`
	Password      bool   `json:"password"` // the password itself is kept: the server takes no tokens
	Keep          bool   `json:"keep"`     // its songs heard are kept here, as the platforms' are
	KeepMP3       bool   `json:"keep_mp3"` // kept as MP3 rather than as the original file
	CastMP3       bool   `json:"cast_mp3"`
	Badge         string `json:"badge,omitempty"`
}

func (s Server) view() View {
	brand := knownBrand(s.Type)
	return View{ID: s.ID, Source: Prefix + s.ID, Name: s.Name, URL: s.URL, User: s.User, Type: brand, ServerVersion: s.ServerVersion, AddedMS: s.AddedMS, Password: s.Password != "", Keep: s.Keep, KeepMP3: s.KeepMP3, CastMP3: s.CastMP3, Badge: s.Badge}
}

// Draft is what the form sends. An empty password keeps what is kept: the password or the token.
type Draft struct {
	Name     string `json:"name"`
	URL      string `json:"url"`
	User     string `json:"user"`
	Password string `json:"password"`

	salt, token string // kept, when the password was not typed again
}

// signIn is how a draft signs in: with the password typed or kept, else with the token kept.
func (d Draft) signIn(u *url.URL) *Client {
	h := online.ServerClient(online.HostPort(u))
	if d.Password == "" && d.token != "" {
		return TokenClient(u, d.User, d.salt, d.token, h)
	}
	return NewClient(u, d.User, d.Password, h)
}

// Steps of a try, in order.
const (
	StepAddress = "address"
	StepConnect = "connect"
	StepSignIn  = "signin"
	StepLibrary = "library"
	StepSearch  = "search"
)

// Step is one stage of a try.
type Step struct {
	Name   string `json:"name"`
	OK     bool   `json:"ok"`
	Detail string `json:"detail,omitempty"`
	MS     int64  `json:"ms"`
}

// Sample is a song the server offered when tried: proof that it plays.
type Sample struct {
	Title  string `json:"title"`
	Artist string `json:"artist"`
	Album  string `json:"album,omitempty"`
	Note   string `json:"note,omitempty"`
}

// Report is how a try went. OK: it can be added.
type Report struct {
	OK      bool     `json:"ok"`
	Base    string   `json:"base,omitempty"`
	Name    string   `json:"name,omitempty"` // what it would be called, when no name was given
	Info    *Info    `json:"info,omitempty"`
	Steps   []Step   `json:"steps"`
	Samples []Sample `json:"samples"`
	Error   string   `json:"error,omitempty"`
}

// Errors of the list itself.
var (
	ErrNoServer = errors.New("没有这台服务器了")
	ErrTooMany  = errors.New("最多加 8 台服务器")
	ErrTwice    = errors.New("这台服务器的这个账号已经加过了")
	ErrNoUser   = errors.New("要填用户名")
	ErrNoPass   = errors.New("要填密码")
	ErrFailed   = errors.New("试过了，连不上")
)

// Manager keeps the servers and makes each one an online platform. Safe for concurrent use.
type Manager struct {
	path   string
	online *online.Service

	mu         sync.Mutex
	list       []Server
	http       *http.Client // shared by every server, made once: each its own would keep its own connections
	publicHTTP *http.Client // 抓取外链图片时使用的公网受限客户端（测试时可替换）
}

// Open reads the servers from path and adds each to svc.
func Open(path string, svc *online.Service) (*Manager, error) {
	m := &Manager{path: path, online: svc}
	raw, err := os.ReadFile(path)
	if errors.Is(err, fs.ErrNotExist) {
		return m, nil
	}
	if err != nil {
		return m, err
	}
	if err := json.Unmarshal(raw, &m.list); err != nil {
		return m, err
	}
	for i := range m.list {
		m.list[i].Type = knownBrand(m.list[i].Type)
		m.attach(m.list[i])
	}
	return m, nil
}

// Servers are the servers, in the order they were added.
func (m *Manager) Servers() []View {
	m.mu.Lock()
	defer m.mu.Unlock()
	out := make([]View, 0, len(m.list))
	for _, s := range m.list {
		out = append(out, s.view())
	}
	return out
}

func (m *Manager) find(id string) (int, bool) {
	for i, s := range m.list {
		if s.ID == id {
			return i, true
		}
	}
	return -1, false
}

func client(s Server) (*Client, error) {
	u, err := Base(s.URL)
	if err != nil {
		return nil, err
	}
	return Draft{User: s.User, Password: s.Password, salt: s.Salt, token: s.Token}.signIn(u), nil
}

// attach makes s an online platform, its address reachable.
// attach reports whether s could be added; when not, nothing was allowed.
func (m *Manager) attach(s Server) bool {
	c, err := client(s)
	if err != nil {
		return false
	}
	online.AllowServer(online.HostPort(c.base))
	if m.http == nil {
		m.http = online.Client() // it reaches the server now, as it fetches the songs
	}
	c.http = m.http
	m.online.Put(&Source{c: c, name: Prefix + s.ID, label: s.Name, brand: knownBrand(s.Type), badge: s.Badge})
	return true
}

// replace puts s in the place of old: the new address is allowed before the old one is
// forgotten, and the old stays when the new cannot be added.
func (m *Manager) replace(old, s Server) {
	if m.attach(s) {
		forget(old)
	}
}

func (m *Manager) detach(s Server) {
	m.online.Drop(Prefix + s.ID)
	forget(s)
}

// forget closes the way to s's address and drops the answers it gave. attach again with the
// same ID keeps its switch.
func forget(s Server) {
	if u, err := Base(s.URL); err == nil {
		online.ForgetServer(online.HostPort(u))
		answers.forget((&Client{base: u, user: s.User}).scope(), []string{""})
	}
}

// fill completes a draft from the kept server: the password not typed again.
func (m *Manager) fill(id string, d Draft) (Draft, error) {
	d.Name, d.URL, d.User = strings.TrimSpace(d.Name), strings.TrimSpace(d.URL), strings.TrimSpace(d.User)
	if id != "" && d.Password == "" {
		m.mu.Lock()
		i, ok := m.find(id)
		if ok {
			d.Password, d.salt, d.token = m.list[i].Password, m.list[i].Salt, m.list[i].Token
		}
		m.mu.Unlock()
		if !ok {
			return d, ErrNoServer
		}
	}
	return d, nil
}

// Try asks the server as the form says, step by step, and saves nothing. id names the kept
// server whose password stands when none is typed.
func (m *Manager) Try(ctx context.Context, id string, d Draft) Report {
	d, err := m.fill(id, d)
	if err != nil {
		return Report{Steps: []Step{}, Samples: []Sample{}, Error: err.Error()}
	}
	return try(ctx, d)
}

func try(ctx context.Context, d Draft) Report {
	r := Report{Steps: []Step{}, Samples: []Sample{}}
	fail := func(step string, err error, start time.Time) Report {
		r.Steps = append(r.Steps, Step{Name: step, Detail: err.Error(), MS: time.Since(start).Milliseconds()})
		r.Error = err.Error()
		return r
	}
	start := time.Now()
	u, err := Base(d.URL)
	if err != nil {
		return fail(StepAddress, err, start)
	}
	r.Base = u.String()
	r.Steps = append(r.Steps, Step{Name: StepAddress, OK: true, Detail: u.Host})
	switch {
	case d.User == "":
		return fail(StepSignIn, ErrNoUser, start)
	case d.Password == "" && d.token == "":
		return fail(StepSignIn, ErrNoPass, start)
	}
	c := d.signIn(u)
	ctx, cancel := context.WithTimeout(ctx, 12*time.Second)
	defer cancel()

	start = time.Now()
	pctx, done := context.WithTimeout(ctx, 5*time.Second)
	info, err := c.Ping(pctx)
	done()
	took := time.Since(start).Milliseconds()
	switch {
	case errors.Is(err, ErrSignIn):
		r.Steps = append(r.Steps, Step{Name: StepConnect, OK: true, Detail: "是 Subsonic 接口", MS: took})
		return fail(StepSignIn, err, start)
	case err != nil:
		return fail(StepConnect, err, start)
	}
	info.Type = knownBrand(info.Type)
	r.Info = &info
	r.Steps = append(r.Steps, Step{Name: StepConnect, OK: true, Detail: describe(info), MS: took})
	signin := "用令牌登录，密码不保存"
	if !info.Token {
		signin = "服务器不收令牌，只能保存密码、用它登录"
	}
	r.Steps = append(r.Steps, Step{Name: StepSignIn, OK: true, Detail: signin, MS: took})

	start = time.Now()
	n, scanning, counted := c.Count(ctx)
	info.Songs, info.Scanning = n, scanning
	lib := "服务器没有说有多少首"
	switch {
	case counted && scanning:
		lib = "正在扫描，已有 " + thousands(n) + " 首"
	case counted:
		lib = thousands(n) + " 首"
	}
	r.Steps = append(r.Steps, Step{Name: StepLibrary, OK: true, Detail: lib, MS: time.Since(start).Milliseconds()})

	start = time.Now()
	songs, err := c.Search(ctx, "", 4, 0)
	if err != nil {
		return fail(StepSearch, err, start)
	}
	for _, s := range songs {
		if s.Title != "" && !s.IsLocal && len(r.Samples) < 3 {
			r.Samples = append(r.Samples, Sample{Title: s.Title, Artist: s.Artist, Album: s.Album, Note: note(s)})
		}
	}
	found := "搜索能用"
	if len(r.Samples) == 0 {
		found = "搜索能用，空着搜没给歌，按歌名搜时才有"
	}
	r.Steps = append(r.Steps, Step{Name: StepSearch, OK: true, Detail: found, MS: time.Since(start).Milliseconds()})
	r.OK = true
	r.Name = defaultName(info, u.Hostname())
	return r
}

func describe(i Info) string {
	parts := []string{}
	if t := typeName(i.Type); t != "" {
		parts = append(parts, strings.TrimSpace(t+" "+i.ServerVersion))
	}
	parts = append(parts, "接口 "+i.API)
	if i.OpenSubsonic {
		parts = append(parts, "OpenSubsonic")
	}
	return strings.Join(parts, " · ")
}

// knownBrands 仅保留标准已知的自建音乐库软件标识；其余未知实现统一视为通用 Subsonic 兼容服务。
var knownBrands = map[string]string{
	"navidrome":         "Navidrome",
	"gonic":             "Gonic",
	"airsonic":          "Airsonic",
	"airsonic-advanced": "Airsonic-Advanced",
	"funkwhale":         "Funkwhale",
	"lms":               "LMS",
	"ampache":           "Ampache",
	"subsonic":          "Subsonic",
	"supysonic":         "Supysonic",
	"nextcloud music":   "Nextcloud Music",
}

func knownBrand(t string) string {
	k := strings.ToLower(strings.TrimSpace(t))
	if _, ok := knownBrands[k]; ok {
		return k
	}
	return ""
}

// typeName 返回已知服务器软件的标准展示名称。
func typeName(t string) string {
	return knownBrands[strings.ToLower(strings.TrimSpace(t))]
}

func defaultName(i Info, host string) string {
	if t := typeName(i.Type); t != "" {
		return cut(t)
	}
	return cut(host)
}

func cut(s string) string {
	s = strings.TrimSpace(s)
	for utf8.RuneCountInString(s) > MaxName {
		_, n := utf8.DecodeLastRuneInString(s)
		s = s[:len(s)-n]
	}
	return s
}

func thousands(n int64) string {
	d := strconv.FormatInt(n, 10)
	var b strings.Builder
	for i := range len(d) {
		if i > 0 && (len(d)-i)%3 == 0 {
			b.WriteByte(',')
		}
		b.WriteByte(d[i])
	}
	return b.String()
}

// Save tries the server and, when it answers, adds it (id empty) or changes the kept one.
// The report says how the try went either way.
func (m *Manager) Save(ctx context.Context, id string, d Draft) (View, Report, error) {
	if v, ok, err := m.rename(id, d); ok || err != nil {
		return v, Report{OK: err == nil, Steps: []Step{}, Samples: []Sample{}}, err
	}
	d, err := m.fill(id, d)
	if err != nil {
		return View{}, Report{Steps: []Step{}, Samples: []Sample{}, Error: err.Error()}, err
	}
	r := try(ctx, d)
	if !r.OK {
		return View{}, r, ErrFailed
	}
	m.mu.Lock()
	defer m.mu.Unlock()
	for _, s := range m.list {
		if s.ID != id && strings.EqualFold(s.URL, r.Base) && s.User == d.User {
			return View{}, r, ErrTwice
		}
	}
	name := cut(d.Name)
	if name == "" {
		name = r.Name
	}
	s := Server{Name: name, URL: r.Base, User: d.User, Type: knownBrand(r.Info.Type), ServerVersion: r.Info.ServerVersion}
	switch {
	case d.Password == "": // not typed again: what was kept still signs in
		s.Password, s.Salt, s.Token = "", d.salt, d.token
	case r.Info.Token:
		s.Salt, s.Token = Token(d.Password)
	default:
		s.Password = d.Password
	}
	list := append([]Server(nil), m.list...)
	if id == "" {
		if len(list) >= MaxServers {
			return View{}, r, ErrTooMany
		}
		s.ID, s.AddedMS = newID(), time.Now().UnixMilli()
		list = append(list, s)
	} else {
		i, ok := m.find(id)
		if !ok {
			return View{}, r, ErrNoServer
		}
		s.ID, s.AddedMS, s.Keep, s.KeepMP3, s.CastMP3, s.Badge = id, list[i].AddedMS, list[i].Keep, list[i].KeepMP3, list[i].CastMP3, list[i].Badge
		list[i] = s
	}
	if err := m.write(list); err != nil {
		return View{}, r, err
	}
	if i, ok := m.find(s.ID); ok {
		m.replace(m.list[i], s)
	} else {
		m.attach(s)
	}
	m.list = list
	return s.view(), r, nil
}

// rename changes only the name of a kept server, when nothing else changes: the server
// need not answer for that. ok: it was only that.
func (m *Manager) rename(id string, d Draft) (View, bool, error) {
	if id == "" || d.Password != "" {
		return View{}, false, nil
	}
	m.mu.Lock()
	defer m.mu.Unlock()
	i, ok := m.find(id)
	if !ok {
		return View{}, false, ErrNoServer
	}
	s := m.list[i]
	u, err := Base(d.URL)
	if err != nil || !strings.EqualFold(u.String(), s.URL) || strings.TrimSpace(d.User) != s.User {
		return View{}, false, nil
	}
	if name := cut(d.Name); name != "" {
		s.Name = name
	}
	list := append([]Server(nil), m.list...)
	list[i] = s
	if err := m.write(list); err != nil {
		return View{}, true, err
	}
	m.replace(m.list[i], s)
	m.list = list
	return s.view(), true, nil
}

// Keeps reports whether the songs heard from the server named source (subsonic-<id>) are kept
// here, as the platforms' are. Off by default: the server is at hand already.
func (m *Manager) Keeps(source string) bool {
	id, ok := strings.CutPrefix(source, Prefix)
	if !ok {
		return false
	}
	m.mu.Lock()
	defer m.mu.Unlock()
	i, found := m.find(id)
	return found && m.list[i].Keep
}

// KeepsOriginal reports whether a kept song of the server named source is kept as the file
// the server has, rather than as MP3. The original unless people chose MP3.
func (m *Manager) KeepsOriginal(source string) bool {
	id, ok := strings.CutPrefix(source, Prefix)
	if !ok {
		return false
	}
	m.mu.Lock()
	defer m.mu.Unlock()
	i, found := m.find(id)
	return found && !m.list[i].KeepMP3
}

// CastsOriginal reports whether the server's original audio is preferred for casting.
func (m *Manager) CastsOriginal(source string) bool {
	id, ok := strings.CutPrefix(source, Prefix)
	if !ok {
		return false
	}
	m.mu.Lock()
	defer m.mu.Unlock()
	i, found := m.find(id)
	return found && !m.list[i].CastMP3
}

// SetAudioPrefs applies the supplied audio preferences in one write.
func (m *Manager) SetAudioPrefs(id string, keep, keepMP3, castMP3 *bool) (View, error) {
	return m.change(id, func(s *Server) {
		if keep != nil {
			s.Keep = *keep
		}
		if keepMP3 != nil {
			s.KeepMP3 = *keepMP3
		}
		if castMP3 != nil {
			s.CastMP3 = *castMP3
		}
	})
}

// MaxBadge 是角标图片 data URL 的长度上限：前端缩成 96×96 后通常只有几 KB。
const MaxBadge = 48 << 10

// ErrBadBadge 表示角标不是可用的 PNG、JPEG、WebP 或 GIF 图片。
var ErrBadBadge = errors.New("角标要是 48 KB 以内的 PNG、JPEG、WebP 或 GIF 图片")

// SetBadge 换上用户自选的角标；badge 为空时恢复服务器软件徽标。
func (m *Manager) SetBadge(id, badge string) (View, error) {
	badge = strings.TrimSpace(badge)
	if badge != "" && !validBadge(badge) {
		return View{}, ErrBadBadge
	}
	v, err := m.change(id, func(s *Server) { s.Badge = badge })
	if err == nil {
		m.mu.Lock()
		if i, ok := m.find(id); ok {
			m.replace(m.list[i], m.list[i]) // 先放行再收回一次，放行计数不涨
		}
		m.mu.Unlock()
	}
	return v, err
}

func validBadge(b string) bool {
	if len(b) > MaxBadge {
		return false
	}
	for _, t := range []string{"image/png", "image/jpeg", "image/webp", "image/gif"} {
		if rest, ok := strings.CutPrefix(b, "data:"+t+";base64,"); ok {
			raw, err := base64.StdEncoding.DecodeString(rest)
			// 声明的类型要和内容本身对得上，免得把别的东西当图片存下来
			return err == nil && len(raw) > 0 && http.DetectContentType(raw) == t
		}
	}
	return false
}

// ClientOf 根据音源标识（subsonic-<id>）构造对应的已认证 Subsonic 客户端，用于下载原文件、拉取歌曲详情与歌词。
func (m *Manager) ClientOf(source string) (*Client, bool) {
	id, ok := strings.CutPrefix(source, Prefix)
	if !ok || id == "" {
		return nil, false
	}
	m.mu.Lock()
	i, found := m.find(id)
	var sv Server
	if found {
		sv = m.list[i]
	}
	hc := m.http
	m.mu.Unlock()
	if !found {
		return nil, false
	}
	c, err := client(sv)
	if err != nil {
		return nil, false
	}
	if hc == nil {
		hc = online.Client()
	}
	c.http = hc
	return c, true
}

// BrandOf 返回指定音源（subsonic-<id>）对应的已识别标准服务器软件标识；未知实现返回空字符串。
func (m *Manager) BrandOf(source string) string {
	if m == nil {
		return ""
	}
	id, ok := strings.CutPrefix(source, Prefix)
	if !ok || id == "" {
		return ""
	}
	m.mu.Lock()
	defer m.mu.Unlock()
	if i, found := m.find(id); found {
		return knownBrand(m.list[i].Type)
	}
	return ""
}

// ResolveIDOrigin 按对应服务器的协议身份边界，对条目 ID 执行防腐层来源解析。
func (m *Manager) ResolveIDOrigin(source, songID string) string {
	return ResolveIDOrigin(m.BrandOf(source), songID)
}

// EnabledSources 返回当前所有已启用 Subsonic 服务器的音源名称（按优先级顺序）。
func (m *Manager) EnabledSources() []string {
	if m == nil || m.online == nil {
		return nil
	}
	var out []string
	for _, s := range m.online.Order() {
		if strings.HasPrefix(s, Prefix) {
			out = append(out, s)
		}
	}
	return out
}

// QuickHit 表示设置页对单台 Subsonic 服务器执行在线试搜时返回的单条曲目摘要。
type QuickHit struct {
	Key        string `json:"key"`
	ID         string `json:"id"`
	Source     string `json:"source"`
	Origin     string `json:"origin,omitempty"`
	Title      string `json:"title"`
	Artist     string `json:"artist"`
	Album      string `json:"album,omitempty"`
	Cover      string `json:"cover,omitempty"`
	Note       string `json:"note,omitempty"`
	Format     string `json:"format,omitempty"`
	Kbps       int    `json:"kbps,omitempty"`
	DurationMS int64  `json:"duration_ms,omitempty"`
}

// QuickSearch 直接向指定 ID 的已保存 Subsonic 服务器发起实时检索，不受全局启用开关限制，用于设置页验证音源与平台识别。
func (m *Manager) QuickSearch(ctx context.Context, id, query string, limit int) ([]QuickHit, int64, error) {
	query = strings.TrimSpace(query)
	if query == "" {
		return []QuickHit{}, 0, nil
	}
	m.mu.Lock()
	i, found := m.find(id)
	var sv Server
	if found {
		sv = m.list[i]
	}
	hc := m.http
	m.mu.Unlock()
	if !found {
		return nil, 0, ErrNoServer
	}
	c, err := client(sv)
	if err != nil {
		return nil, 0, err
	}
	if hc == nil {
		hc = online.Client()
	}
	c.http = hc

	if limit <= 0 || limit > 20 {
		limit = 8
	}
	start := time.Now()
	sctx, cancel := context.WithTimeout(ctx, 8*time.Second)
	defer cancel()
	songs, err := c.Search(sctx, query, limit, 0)
	took := time.Since(start).Milliseconds()
	if err != nil {
		return nil, took, err
	}
	brand := knownBrand(sv.Type)
	srcName := Prefix + sv.ID
	out := make([]QuickHit, 0, len(songs))
	for _, x := range songs {
		if x.ID == "" || strings.TrimSpace(x.Title) == "" || x.IsDir || x.IsLocal {
			continue
		}
		art := x.CoverArt
		if art == "" {
			art = x.AlbumID
		}
		out = append(out, QuickHit{
			Key:        srcName + ":" + x.ID,
			ID:         x.ID,
			Source:     srcName,
			Origin:     ResolveSongOrigin(brand, x),
			Title:      strings.TrimSpace(x.Title),
			Artist:     cleanArtist(x.Artist, x.DisplayArtist, x.Artists),
			Album:      cleanAlbum(x.Album),
			Cover:      coverID(sv.ID, art),
			Note:       note(x),
			Format:     format(x),
			Kbps:       x.BitRate,
			DurationMS: Seconds(x.Duration).Milliseconds(),
		})
	}
	return out, took, nil
}

// OpenOriginal 为入库下载打开最高规格原始音频流：优先尝试标准 download 端点，被拒时回退到无上限 raw stream。
func (m *Manager) OpenOriginal(ctx context.Context, source, songID string) (Song, *http.Response, error) {
	return m.OpenStream(ctx, source, songID, true)
}

// OpenStream 按音质偏好打开 Subsonic 音频流：preferLossless 为真时优先请求无损原文件，否则优先请求 320k MP3 流。
func (m *Manager) OpenStream(ctx context.Context, source, songID string, preferLossless bool) (Song, *http.Response, error) {
	c, ok := m.ClientOf(source)
	if !ok {
		return Song{}, nil, ErrNoServer
	}
	sg, _ := c.Song(ctx, songID)
	if sg.ID == "" {
		sg.ID = songID
	}
	addrs := []string{c.Download(songID), c.Original(songID), c.Stream(songID, 320)}
	if !preferLossless {
		addrs = []string{c.Stream(songID, 320), c.Original(songID), c.Download(songID)}
	}
	for _, addr := range addrs {
		resp, err := c.Get(ctx, addr, "")
		if err != nil {
			if ctx.Err() != nil {
				return sg, nil, err
			}
			continue
		}
		ct := strings.ToLower(resp.Header.Get("Content-Type"))
		if resp.StatusCode == http.StatusOK && !strings.Contains(ct, "json") && !strings.Contains(ct, "xml") && !strings.HasPrefix(ct, "text/") {
			return sg, resp, nil
		}
		resp.Body.Close()
	}
	return sg, nil, ErrNotFound
}

// SetKeepMP3 chooses how a server's songs are kept: as MP3, or as the original file. Songs kept
// the other way are kept again the new way when next played.
func (m *Manager) SetKeepMP3(id string, mp3 bool) (View, error) {
	return m.change(id, func(s *Server) { s.KeepMP3 = mp3 })
}

// SetKeep turns keeping a server's songs here on or off. What was kept stays until the cache
// lets it go.
func (m *Manager) SetKeep(id string, on bool) (View, error) {
	return m.change(id, func(s *Server) { s.Keep = on })
}

func (m *Manager) change(id string, f func(*Server)) (View, error) {
	m.mu.Lock()
	defer m.mu.Unlock()
	i, ok := m.find(id)
	if !ok {
		return View{}, ErrNoServer
	}
	list := append([]Server(nil), m.list...)
	f(&list[i])
	if err := m.write(list); err != nil {
		return View{}, err
	}
	m.list = list
	return list[i].view(), nil
}

// Delete forgets a server and its password.
func (m *Manager) Delete(id string) error {
	m.mu.Lock()
	defer m.mu.Unlock()
	i, ok := m.find(id)
	if !ok {
		return ErrNoServer
	}
	list := append(append([]Server(nil), m.list[:i]...), m.list[i+1:]...)
	if err := m.write(list); err != nil {
		return err
	}
	m.detach(m.list[i])
	m.list = list
	return nil
}

// write keeps the list on disk, readable by this program only.
func (m *Manager) write(list []Server) error {
	raw, err := json.MarshalIndent(list, "", "  ")
	if err != nil {
		return err
	}
	if err := os.MkdirAll(filepath.Dir(m.path), 0o700); err != nil {
		return err
	}
	tmp := m.path + ".tmp"
	if err := os.WriteFile(tmp, raw, 0o600); err != nil {
		return err
	}
	return os.Rename(tmp, m.path)
}

func newID() string {
	b := make([]byte, 4)
	rand.Read(b)
	return hex.EncodeToString(b)
}
