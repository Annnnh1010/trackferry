package api

import (
	"cmp"
	"context"
	"errors"
	"fmt"
	"math"
	"net/http"
	"os"
	"slices"
	"strconv"
	"strings"
	"time"

	"trackferry/internal/library"
	"trackferry/internal/listrules"
	"trackferry/internal/lists"
	"trackferry/internal/observe"
	"trackferry/internal/online"
	"trackferry/internal/routing"
	"trackferry/internal/store"
	"trackferry/internal/takeover"
	"trackferry/internal/xiaomi"
)

// target is the speaker of a request that plays something on it.
func (s *Server) target(w http.ResponseWriter, r *http.Request) (store.Device, bool) {
	if !s.requireHomeControl(w, r) {
		return store.Device{}, false
	}
	if !s.Xiaomi.Status().Linked {
		writeError(w, http.StatusConflict, "not_linked", "还没有关联小米账号")
		return store.Device{}, false
	}
	d, err := s.Store.Device(r.Context(), r.PathValue("id"))
	if errors.Is(err, store.ErrNotFound) {
		writeError(w, http.StatusNotFound, "no_device", "没有这台音箱")
		return d, false
	}
	if err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return d, false
	}
	if !d.InAccount || d.Mode == store.ModeOff {
		writeError(w, http.StatusConflict, "device_off", "这台音箱没有接入。先在音箱页把它设为「观察」或「接管」")
		return d, false
	}
	if err := s.Stream.Ready(); err != nil {
		writeError(w, http.StatusConflict, "no_public_url", "音箱不知道从哪里取歌：在「设置 → 小爱音箱 → 取歌地址」里填上音箱能访问到的地址")
		return d, false
	}
	return d, true
}

// play sends a list, or an online song, to a speaker.
func (s *Server) play(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Source   string  `json:"source"` // favorites | playlist | artist | album | picks | track | online
		ID       string  `json:"id"`     // the playlist, album or online song
		Name     string  `json:"name"`   // the artist
		Track    int64   `json:"track_id"`
		Ref      string  `json:"ref"` // the song of a list to begin with, when it is not in the library
		Position int64   `json:"position_ms"`
		Only     string  `json:"only"`      // "library": only the library's songs of the list
		Order    string  `json:"order"`     // "title": an album's songs by their titles
		Tracks   []int64 `json:"track_ids"` // the discovery draw already on screen
		Title    string  `json:"title"`
		Artist   string  `json:"artist"`
		Songs    []struct {
			Key     string `json:"key"`
			TrackID int64  `json:"track_id"`
			Title   string `json:"title"`
			Artist  string `json:"artist"`
		} `json:"songs"` // online songs in order, from the search typed as an artist or an album
		List  string `json:"list"`  // what they are called on the speaker
		Start int    `json:"start"` // the one of them to begin with
		Next  bool   `json:"next"`  // after the song that is on
		Last  bool   `json:"last"`  // add a library song at the end of the queue
	}
	// A row of up to maxSongs songs with their names: more than the 16 KiB of other requests.
	if !readJSONLimit(w, r, &req, 256<<10) {
		return
	}
	d, ok := s.target(w, r)
	if !ok {
		return
	}
	if req.Last && (req.Next || req.Source != "track") {
		writeError(w, http.StatusBadRequest, "bad_source", "只有曲库歌曲可以放到队尾")
		return
	}
	if req.Source == "songs" {
		s.playSongs(w, r, d, req.List, req.Start, req.Songs)
		return
	}
	if req.Source == "track" {
		rt, ok := s.Router.Next(req.Track, "")
		if !ok {
			writeError(w, http.StatusNotFound, "no_track", "这首歌暂时读不到")
			return
		}
		if (req.Next || req.Last) && s.Dispatcher.QueueTrack(d.DeviceID, req.Track, req.Next) {
			writeJSON(w, http.StatusOK, map[string]bool{"queued": true})
			return
		}
		s.answerRun(w, r, d)(s.Dispatcher.Push(r.Context(), d, rt))
		return
	}
	if req.Next {
		w0 := takeover.Wish{Title: req.Title, Artist: req.Artist}
		switch req.Source {
		case "online":
			w0.Route = func(ctx context.Context) (*routing.Route, error) {
				f, err := s.Router.TakeOnline(ctx, req.ID, req.Title, req.Artist)
				if err != nil {
					return nil, err
				}
				return routing.FromOnline(f), nil
			}
		default:
			writeError(w, http.StatusBadRequest, "bad_source", "只有单首歌可以排到下一首")
			return
		}
		if len(w0.Title) > 300 {
			w0.Title = ""
		}
		if len(w0.Artist) > 300 {
			w0.Artist = ""
		}
		queued, err := s.Dispatcher.Want(d.DeviceID, w0)
		if err != nil {
			writeError(w, http.StatusConflict, "full", err.Error())
			return
		}
		if queued {
			writeJSON(w, http.StatusOK, map[string]bool{"queued": true})
			return
		}
		rt, err := w0.Route(r.Context())
		if err != nil {
			writeError(w, http.StatusBadGateway, "no_audio", "这首放不了："+err.Error())
			return
		}
		s.answerRun(w, r, d)(s.Dispatcher.Push(r.Context(), d, rt))
		return
	}
	if req.Source == "online" {
		// Picked by hand: asked again even when it did not play a while ago.
		found, err := s.Router.TakeOnline(online.Fresh(r.Context()), req.ID, req.Title, req.Artist)
		if errors.Is(err, online.ErrGone) {
			writeError(w, http.StatusNotFound, "gone", err.Error())
			return
		}
		if err != nil {
			writeError(w, http.StatusBadGateway, "no_audio", "这首放不了："+err.Error())
			return
		}
		if !s.requireHomeControl(w, r) {
			return
		}
		s.answerRun(w, r, d)(s.Dispatcher.Push(r.Context(), d, routing.FromOnline(found)))
		return
	}
	list, songs, ok := s.collectSongs(w, r, req.Source, req.ID, req.Name, req.Tracks, req.Only, req.Order)
	if !ok {
		return
	}
	at, found := startOf(songs, req.Ref, req.Track)
	if !found {
		writeError(w, http.StatusConflict, "track_moved", "这首已不在播放列表里，刷新后再试")
		return
	}
	answer := s.answerRun(w, r, d) // who had the speaker, before it changes hands
	key, rules := s.playlistScope(r, req.Source, req.ID)
	scope := takeover.Continuation{}
	if rules.Ordered {
		scope.Mode = takeover.ModeOrder
	}
	if rules.Remember {
		scope.PlaylistID, scope.SessionMS = key, time.Now().UnixMilli()
	}
	if req.Position < 0 || req.Position > (7*24*time.Hour).Milliseconds() || req.Position != 0 && (at < 0 || key == "") {
		writeError(w, http.StatusBadRequest, "bad_position", "播放进度无效")
		return
	}
	pos := req.Position
	if at < 0 && pos == 0 {
		if idx, savedPos, ok := resumeStart(songs, s.resumeOf(r.Context(), key, rules, songs)); ok {
			at, pos = idx, savedPos
			scope.Resumed = true
		}
	}
	if !s.requireHomeControl(w, r) {
		return
	}
	run, err := s.Dispatcher.PlayCollection(r.Context(), d, list, itemsOf(songs), at, time.Duration(pos)*time.Millisecond, scope)
	if errors.Is(err, online.ErrGone) {
		writeError(w, http.StatusNotFound, "gone", err.Error())
		return
	}
	if err != nil && at >= 0 && !scope.Resumed && songs[at].ID == 0 {
		writeError(w, http.StatusBadGateway, "no_audio", "这首放不了："+err.Error())
		return
	}
	answer(run, err)
}

// maxSongs bounds an online list sent to a speaker in one go.
const maxSongs = 300

// playSongs plays online songs on a speaker in the order the page shows them.
func (s *Server) playSongs(w http.ResponseWriter, r *http.Request, d store.Device, list string, start int, songs []struct {
	Key     string `json:"key"`
	TrackID int64  `json:"track_id"`
	Title   string `json:"title"`
	Artist  string `json:"artist"`
}) {
	list = strings.TrimSpace(list)
	if len(songs) == 0 || len(songs) > maxSongs || start < 0 || start >= len(songs) || list == "" || len(list) > 300 {
		writeError(w, http.StatusBadRequest, "bad_list", "要放的歌说不清")
		return
	}
	items := make([]takeover.Item, 0, len(songs))
	at := -1
	for i, x := range songs {
		if i == start {
			at = len(items)
		}
		if x.TrackID > 0 { // a song of the library, as a row of a search shows it
			if _, ok := s.Library.Track(x.TrackID); ok {
				items = append(items, takeover.Item{ID: x.TrackID, Title: x.Title, Artist: x.Artist})
			} else if i == start {
				at = -1
			}
			continue
		}
		if x.Key == "" || len(x.Key) > 512 || len(x.Title) > 300 || len(x.Artist) > 300 {
			writeError(w, http.StatusBadRequest, "bad_list", "列表里有一首歌说不清是哪首")
			return
		}
		items = append(items, takeover.Item{Online: x.Key, Title: x.Title, Artist: x.Artist})
	}
	if at < 0 {
		writeError(w, http.StatusConflict, "track_moved", "这首已不在曲库里，刷新后再试")
		return
	}
	answer := s.answerRun(w, r, d) // who had the speaker, before it changes hands
	run, err := s.Dispatcher.PlayItems(r.Context(), d, list, items, at)
	if errors.Is(err, online.ErrGone) {
		writeError(w, http.StatusNotFound, "gone", err.Error())
		return
	}
	if err != nil {
		writeError(w, http.StatusBadGateway, "no_audio", "这首放不了："+err.Error())
		return
	}
	answer(run, nil)
}

// following draws what follows songs that were not picked as a whole, as the settings say.
func (s *Server) following(n int) []int64 {
	return takeover.Following(context.Background(), s.Store, s.Library, n)
}

// withRandom has random songs follow one, as the settings say.
func (s *Server) withRandom(first int64) []int64 {
	ids := []int64{first}
	for _, id := range s.following(listrules.Follow) {
		if id != first {
			ids = append(ids, id)
		}
	}
	return ids
}

// collect lists the songs of something that can be played through.
func (s *Server) collect(w http.ResponseWriter, r *http.Request, source, id, name string, picks []int64, order string) (list string, ids []int64, ok bool) {
	return s.collectTracks(w, r, source, id, name, picks, order, true)
}

func (s *Server) collectTracks(w http.ResponseWriter, r *http.Request, source, id, name string, picks []int64, order string, deduplicate bool) (list string, ids []int64, ok bool) {
	switch source {
	case "library_random":
		list, ids = "曲库随机播放", s.Library.RandomIDs(listrules.Follow)
	case "favorites":
		list = "我的收藏"
		if s.Lists == nil {
			tracks, _ := s.Library.Favorites(0, math.MaxInt)
			for _, t := range tracks {
				ids = append(ids, t.ID)
			}
			break
		}
		// The songs of the library among them; the online ones play from the list itself.
		es, _, err := s.Lists.FavoritesView(r.Context(), id)
		if err != nil {
			listError(w, err)
			return
		}
		slices.Reverse(es)
		for _, t := range tracksOf(es) {
			ids = append(ids, t.ID)
		}
	case "playlist":
		if !s.hasLists(w) {
			return
		}
		ctx, cancel := context.WithTimeout(r.Context(), 15*time.Second)
		defer cancel()
		l, es, err := s.Lists.Playlist(ctx, id)
		if err != nil {
			listError(w, err)
			return
		}
		list = l.Title()
		for _, t := range tracksOf(es) {
			ids = append(ids, t.ID)
		}
	case "artist":
		list = name + "的歌"
		for _, t := range s.Library.ArtistTracks(name, math.MaxInt) {
			ids = append(ids, t.ID)
		}
	case "album":
		a, ts := s.Library.AlbumTracks(id)
		// as the album's page shows it: its own sort, or the one kept with the album's listening rules
		if order == "title" || s.Lists != nil && s.Lists.PlaylistListening(r.Context(), lists.AlbumKey(id)).ByTitle {
			library.ByTitle(ts)
		}
		list = "专辑“" + a.Name + "”"
		for _, t := range ts {
			ids = append(ids, t.ID)
		}
	case "picks":
		// The draw of the home page, or with a name a whole page of "全部歌曲".
		if len(picks) > maxSongs || len(name) > 300 {
			writeError(w, http.StatusBadRequest, "bad_list", fmt.Sprintf("一次最多放 %d 首", maxSongs))
			return
		}
		list = cmp.Or(strings.TrimSpace(name), "随手翻到的")
		for _, id := range picks {
			if _, ok := s.Library.Track(id); ok {
				ids = append(ids, id)
			}
		}
		if len(ids) > 0 && strings.TrimSpace(name) == "" { // the draw goes on as anything else not picked as a whole
			for _, id := range s.withRandom(ids[0])[1:] {
				if !slices.Contains(ids, id) {
					ids = append(ids, id)
				}
			}
		}
	default:
		writeError(w, http.StatusBadRequest, "bad_source", "不支持这种播放来源")
		return
	}
	if deduplicate {
		seen := make(map[int64]bool, len(ids))
		unique := make([]int64, 0, len(ids))
		for _, id := range ids {
			if !seen[id] {
				unique = append(unique, id)
				seen[id] = true
			}
		}
		ids = unique
	}
	if len(ids) == 0 {
		writeError(w, http.StatusNotFound, "empty", list+"里没有可放的歌")
		return
	}
	return list, ids, true
}

// answerRun tells how a push went. It is called before the push, so it sees who had the
// speaker: one browser taking it from another is told so.
func (s *Server) answerRun(w http.ResponseWriter, r *http.Request, d store.Device) func(store.TakeoverRun, error) {
	me, had := s.who(r), s.Dispatcher.By(d.DeviceID)
	return func(run store.TakeoverRun, err error) {
		if err != nil {
			writeError(w, http.StatusConflict, "no_audio", err.Error())
			return
		}
		s.Dispatcher.Tag(d.DeviceID, me)
		run.DeviceName = firstNonEmpty(d.Alias, d.Name)
		writeJSON(w, http.StatusAccepted, struct {
			store.TakeoverRun
			Took string `json:"took,omitempty"` // the browser whose song this one replaced
		}{run, took(me, had)})
	}
}

// took is the other browser a song was taken from; "" when it was this one or none.
func took(me, had string) string {
	if had == me {
		return ""
	}
	return had
}

func (s *Server) playing(w http.ResponseWriter, r *http.Request) {
	writeJSON(w, http.StatusOK, takeover.LoadPrefs(r.Context(), s.Store))
}

type mp3SpeakerInfo struct {
	DeviceID string `json:"device_id"`
	Name     string `json:"name"`
}

type voiceFormatOut struct {
	library.FormatPrefs
	MP3Speakers []mp3SpeakerInfo `json:"mp3_speakers"`
}

func (s *Server) mp3Speakers(ctx context.Context) []mp3SpeakerInfo {
	out := []mp3SpeakerInfo{}
	if s.Store == nil {
		return out
	}
	devs, err := s.Store.Devices(ctx)
	if err != nil {
		return out
	}
	for _, d := range devs {
		if !d.InAccount || !xiaomi.WantsMP3(d.Hardware, d.MP3, d.MP3Off) {
			continue
		}
		name := strings.TrimSpace(d.Alias)
		if name == "" {
			name = strings.TrimSpace(d.Name)
		}
		if name == "" {
			name = d.DeviceID
		}
		out = append(out, mp3SpeakerInfo{DeviceID: d.DeviceID, Name: name})
	}
	return out
}

func (s *Server) voiceFormat(w http.ResponseWriter, r *http.Request) {
	p := library.LoadFormatPrefs(r.Context(), s.Store)
	writeJSON(w, http.StatusOK, voiceFormatOut{
		FormatPrefs: p,
		MP3Speakers: s.mp3Speakers(r.Context()),
	})
}

func (s *Server) voiceFormatUpdate(w http.ResponseWriter, r *http.Request) {
	cur := library.LoadFormatPrefs(r.Context(), s.Store)
	var req struct {
		Mode  string   `json:"mode"`
		Order []string `json:"order"`
	}
	if !readJSON(w, r, &req) {
		return
	}
	if req.Mode == "" {
		req.Mode = cur.Mode
	}
	if !library.ValidFormatMode(req.Mode) {
		writeError(w, http.StatusBadRequest, "bad_format_mode", "格式顺序只支持 mp3、lossless 或 custom")
		return
	}
	order := cur.Order
	if len(req.Order) > 0 {
		if !library.ValidFormatOrder(req.Order) {
			writeError(w, http.StatusBadRequest, "bad_format_order", "自定义顺序必须包含且仅包含 MP3、无损、AAC/OGG、Hi-Res 四类")
			return
		}
		order = req.Order
	}
	next := library.FormatPrefs{Mode: req.Mode, Order: order}.Normalize()
	if err := library.SaveFormatPrefs(r.Context(), s.Store, next); err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	if s.Library != nil {
		s.Library.SetFormatPrefs(next)
	}
	writeJSON(w, http.StatusOK, voiceFormatOut{
		FormatPrefs: next,
		MP3Speakers: s.mp3Speakers(r.Context()),
	})
}

func (s *Server) playingUpdate(w http.ResponseWriter, r *http.Request) {
	p := takeover.LoadPrefs(r.Context(), s.Store) // what is left out stays
	if !readJSON(w, r, &p) {
		return
	}
	if p.Pool != "library" && p.Pool != "favorites" {
		writeError(w, http.StatusBadRequest, "bad_pool", "只能从整个曲库或我的收藏里挑")
		return
	}
	if p.Hours < 0 || p.Hours > 24 {
		writeError(w, http.StatusBadRequest, "bad_hours", "时间要在 0 到 24 小时之间，0 是不限")
		return
	}
	if err := takeover.SavePrefs(r.Context(), s.Store, p); err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	writeJSON(w, http.StatusOK, p)
}

// nasClock is the time the sleep window is read by: this machine's, in its time zone.
type nasClock struct {
	Zone   string `json:"zone"`       // Asia/Shanghai; empty when not known
	Offset int    `json:"offset_min"` // east of UTC
	NowMS  int64  `json:"now_ms"`
}

func clockNow() nasClock {
	t := time.Now()
	_, off := t.Zone()
	zone := time.Local.String()
	if zone == "Local" {
		zone = os.Getenv("TZ")
	}
	return nasClock{Zone: strings.TrimPrefix(zone, ":"), Offset: off / 60, NowMS: t.UnixMilli()}
}

type listeningOut struct {
	observe.Prefs
	Clock nasClock `json:"clock"`
}

func (s *Server) listening(w http.ResponseWriter, r *http.Request) {
	writeJSON(w, http.StatusOK, listeningOut{observe.LoadPrefs(r.Context(), s.Store), clockNow()})
}

func (s *Server) listeningUpdate(w http.ResponseWriter, r *http.Request) {
	p := observe.LoadPrefs(r.Context(), s.Store) // what is left out stays
	if !readJSON(w, r, &p) {
		return
	}
	if bad := p.Check(); bad != "" {
		writeError(w, http.StatusBadRequest, "bad_listening", bad)
		return
	}
	if err := observe.SavePrefs(r.Context(), s.Store, p); err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	if s.Observer != nil {
		s.Observer.Apply(p)
	}
	writeJSON(w, http.StatusOK, listeningOut{p, clockNow()})
}

func (s *Server) deviceHush(w http.ResponseWriter, r *http.Request, hush string) {
	d, err := s.Store.Device(r.Context(), r.PathValue("id"))
	if err != nil {
		writeError(w, http.StatusNotFound, "no_device", "没有这台音箱")
		return
	}
	switch {
	case hush != takeover.HushChosenNormal && hush != takeover.HushStrong && hush != takeover.HushWait:
		writeError(w, http.StatusBadRequest, "bad_hush", "hush 只能是 normal、strong 或 wait")
		return
	case hush == takeover.HushStrong && !xiaomi.CanHush(d.Hardware, d.MiotDID):
		writeError(w, http.StatusConflict, "cannot_hush", "这个型号不能通过米家静音")
		return
	}
	if err := s.Store.SetDeviceHush(r.Context(), d.DeviceID, hush); err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	if hush != takeover.HushChosenNormal && xiaomi.CanHush(d.Hardware, d.MiotDID) {
		go s.Xiaomi.WarmHome(context.WithoutCancel(r.Context()))
	}
	d.Hush = hush
	s.Log.Info("音箱　改了静音方式", "音箱", d.Name, "方式", hush)
	writeJSON(w, http.StatusOK, s.deviceView(d))
}

func (s *Server) deviceMP3(w http.ResponseWriter, r *http.Request, on bool) {
	d, err := s.Store.Device(r.Context(), r.PathValue("id"))
	if err != nil {
		writeError(w, http.StatusNotFound, "no_device", "没有这台音箱")
		return
	}
	if on && !s.canMP3() {
		writeError(w, http.StatusConflict, "no_ffmpeg", "没找到 ffmpeg，也没连上曲库服务器，转不了 MP3：放这首歌的在线 MP3 版本试试")
		return
	}
	if err := s.Store.SetDeviceMP3(r.Context(), d.DeviceID, on); err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	d.MP3, d.MP3Off = on, !on
	s.Log.Info("音箱　改了无损转 MP3", "音箱", d.Name, "打开", on)
	writeJSON(w, http.StatusOK, s.deviceView(d))
}

// searchPage is how many songs each platform gives the search page at a time.
const searchPage = 30

func (s *Server) librarySearchOnline(w http.ResponseWriter, r *http.Request) {
	q := strings.TrimSpace(r.URL.Query().Get("q"))
	if q == "" || len([]rune(q)) > 100 {
		writeError(w, http.StatusBadRequest, "bad_text", "搜索词要在 1 到 100 字之间")
		return
	}
	// 搜索页每家一页 30 首，往下翻要下一页；口令点歌照旧只看每家前 15 首。
	pn, _ := strconv.Atoi(r.URL.Query().Get("page"))
	pn = min(max(pn, 1), 10)
	songs, outs := s.Router.Online.Search(online.WithPage(r.Context(), pn, searchPage), q)
	for i := range songs { // found not to play a short while ago: shown so, not offered
		if why, dead := s.Router.Online.Dead(songs[i].Key, "", ""); dead {
			songs[i].Dead = why
		}
	}
	more := false
	for _, o := range outs {
		more = more || o.Found >= searchPage
	}
	writeJSON(w, http.StatusOK, map[string]any{"songs": songs, "sources": outs, "page": pn, "more": more && pn < 10})
}
