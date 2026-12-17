package takeover

import (
	"context"
	"errors"
	"log/slog"
	"slices"
	"strings"
	"sync"
	"time"
	"unicode/utf8"

	"trackferry/internal/intent"
	"trackferry/internal/lists"
	"trackferry/internal/live"
	"trackferry/internal/names"
	"trackferry/internal/online"
	"trackferry/internal/routing"
	"trackferry/internal/store"
	"trackferry/internal/stream"
	"trackferry/internal/xiaomi"
)

// Decider routes a command (routing.Router).
type Decider interface {
	Decide(ctx context.Context, in intent.Intent, query string) *routing.Route
}

// Streams prepares audio for speakers (stream.Server).
type Streams interface {
	Song(rel, label string, d time.Duration) (*stream.Handle, error)
	Proxy(open stream.Opener, label string, d time.Duration) (*stream.Handle, error)
	SongMP3(ctx context.Context, rel, label string, d time.Duration) (*stream.Handle, error)
	WarmMP3(rel string)
}

// Starter runs takeovers (Engine).
type Starter interface {
	Start(ctx context.Context, req Request) (store.TakeoverRun, error)
	Release(deviceID string)
	Hear(deviceID string, h Heard)
	Quiet(deviceID string) func(back bool)
	Playing(deviceID string) bool
	Say(ctx context.Context, deviceID string, work func() string) error
}

// Dispatcher routes every recorded command and, on speakers set to takeover, plays the
// result. On watch-only speakers the route is recorded as a preview.
type Dispatcher struct {
	Engine  Starter
	Store   *store.Store
	Router  Decider
	Streams Streams
	// Favorite adds a song to the favourites, or takes it out; changed is false when it was
	// that way already. Optional.
	Favorite       func(ctx context.Context, s lists.Song, on bool) (changed bool, err error)
	FavoriteReport func(context.Context, lists.Song, bool, []string) ([]lists.WriteTarget, error)
	// Next is the route of a later song of a list; optional.
	Next func(track int64, list string) (*routing.Route, bool)
	// Put adds a song to a playlist named aloud, or takes it out; optional.
	Put       func(ctx context.Context, s lists.Song, name string, on bool) (list string, changed bool, err error)
	PutReport func(context.Context, lists.Song, string, bool) (string, []lists.WriteTarget, error)
	// Create makes an empty playlist and gives its own name; optional.
	Create         func(ctx context.Context, name string) (string, error)
	CreatePlaylist func(context.Context, string) (lists.List, error)
	PutPlaylist    func(context.Context, string, lists.Song, bool) (bool, error)
	RecordProgress func(context.Context, string, store.PlaylistProgress) error
	Open           func(*routing.Route, online.Player) stream.Opener // online audio, in a form the player takes
	// Online gets an online song ready by its key; optional.
	Online func(ctx context.Context, key string) (*routing.Route, error)
	// Started hears of every song that starts on a speaker, with the list it plays from; optional.
	Started       func(deviceID string, rt *routing.Route, list string)
	PlaybackEvent func(deviceID string, rt *routing.Route, list string, event PlaybackEvent)
	// Keep stores an online song that is being heard; optional.
	Keep func(*routing.Route)
	// Skipped hears why a song that was sent was not kept; optional.
	Skipped func(rt *routing.Route, why string)
	Allowed func(deviceID string) bool // the speaker is released for takeover
	Log     *slog.Logger
	Live    *live.Hub // optional
	// Name of a speaker, for the web UI; optional.
	Name func(deviceID string) string
	// MP3 is whether lossless songs reach this speaker converted to MP3; optional.
	MP3 func(deviceID string) bool

	mu   sync.Mutex
	gens map[string]*generation
	last map[string]lastSong

	queues     map[string]*queue
	sent       map[string]*stream.Handle // the song each speaker was given last, for keep
	wished     int64                     // names wishes
	startLocks sync.Map                  // device ID to mutex, for starting or advancing manual playback

	// Random draws songs of the library to go on with; optional.
	Random func(n int) []int64
	// Draw draws random songs for "next" after a song put on alone, even when nothing follows one
	// on its own; optional.
	Draw func(n int) []int64
}

type lastSong struct {
	routing.Previous
	track int64  // in the library; 0 = not there
	key   string // an online song; "" = not one
	at    time.Time
}

// How long "another version" still points at a song.
const followFor = 15 * time.Minute

// Remember notes the song a speaker was asked for: of the library (track), online (key), or
// neither.
func (d *Dispatcher) Remember(dev, title, artist string, track int64, key string) {
	if title == "" {
		return
	}
	d.mu.Lock()
	defer d.mu.Unlock()
	if d.last == nil {
		d.last = map[string]lastSong{}
	}
	p := routing.Previous{Title: title, Artist: artist}
	if old := d.last[dev]; names.Norm(old.Title) == names.Norm(title) {
		p.Tried = old.Tried
	}
	if artist != "" {
		p.Tried = append(slices.Clone(p.Tried), artist)
	}
	d.last[dev] = lastSong{p, track, key, time.Now()}
}

func (d *Dispatcher) previous(dev string) (routing.Previous, bool) {
	d.mu.Lock()
	defer d.mu.Unlock()
	l, ok := d.last[dev]
	p := l.Previous
	p.Track = l.track
	return p, ok && time.Since(l.at) < followFor
}

// Forget says the speaker is no longer on the song it was asked for.
func (d *Dispatcher) Forget(dev string) {
	d.mu.Lock()
	defer d.mu.Unlock()
	delete(d.last, dev)
	delete(d.sent, dev) // what it was given is not what it plays: nothing to keep
}

// song is what a speaker's last song is to the lists.
func (l lastSong) song() lists.Song {
	return lists.Song{Track: l.track, Key: l.key, Title: l.Title, Artist: l.Artist}
}

// favorite does what was said about the song on the speaker, and says how it went.
// The second text is for saying aloud.
func (d *Dispatcher) favorite(ctx context.Context, dev string, on bool) (string, string) {
	d.mu.Lock()
	l, ok := d.last[dev]
	d.mu.Unlock()
	name := "《" + l.Title + "》"
	switch {
	case !ok:
		return "不知道说的是哪首歌", "没听出是哪首歌，没有收藏"
	case l.track == 0 && l.key == "":
		return name + "不是我们放的歌，收藏不了", l.Title + "不是我们放的，没法收藏"
	case d.Favorite == nil && d.FavoriteReport == nil:
		return "收藏用不了", "现在没法收藏"
	}
	ctx, cancel := context.WithTimeout(ctx, 10*time.Second)
	defer cancel()
	if d.FavoriteReport != nil {
		result, err := d.FavoriteReport(ctx, l.song(), on, nil)
		if err != nil {
			return name + "：" + err.Error(), "收藏没能更新"
		}
		ok, _, failed := lists.WriteCounts(result)
		if ok == 0 {
			return name + resultDetails(result), "收藏没能更新"
		}
		said := "已收藏"
		if !on {
			said = "已取消收藏"
		}
		if len(failed) > 0 {
			said += "，" + failed[0] + "没能更新"
		}
		return name + resultDetails(result), said
	}
	changed, err := d.Favorite(ctx, l.song(), on)
	switch {
	case errors.Is(err, lists.ErrOnline) || errors.Is(err, lists.ErrNotLinked):
		return name + "：" + err.Error(), err.Error()
	case err != nil:
		d.Log.Warn("收藏　没有成功", "原因", err)
		if on {
			return name + "没能收藏：" + err.Error(), l.Title + "收藏失败了"
		}
		return name + "没能移出收藏：" + err.Error(), l.Title + "取消收藏失败了"
	case on && changed:
		return name + "已收藏", "已收藏" + l.Title
	case on:
		return name + "已经在收藏里了", "已经在收藏里了"
	case changed:
		return name + "已取消收藏", "已取消收藏" + l.Title
	}
	return name + "本来就不在收藏里", "本来就不在收藏里"
}

// create makes a playlist as said, and puts the song on in it when asked to.
func (d *Dispatcher) create(ctx context.Context, dev, name string, add bool) (string, string) {
	if d.Create == nil && d.CreatePlaylist == nil {
		return "歌单用不了", "现在没法建歌单"
	}
	ctx, cancel := context.WithTimeout(ctx, 10*time.Second)
	defer cancel()
	if d.CreatePlaylist != nil {
		p, err := d.CreatePlaylist(ctx, name)
		if err != nil {
			return "没能新建歌单“" + name + "”：" + err.Error(), sayable(err)
		}
		said := "已新建" + p.Name + "歌单"
		if add && d.PutPlaylist != nil {
			d.mu.Lock()
			last, ok := d.last[dev]
			d.mu.Unlock()
			if !ok {
				said += "，没听出要加哪首歌"
			} else if _, err := d.PutPlaylist(ctx, p.ID, last.song(), true); errors.Is(err, lists.ErrQueued) {
				said += "，正在转存并加入歌单"
			} else if err != nil {
				return said + "：" + err.Error(), said + "，这首歌没能加入"
			} else {
				said += "，并把这首加进去了"
			}
		}
		return said, said
	}
	list, err := d.Create(ctx, name)
	if err != nil {
		return "没能新建歌单“" + name + "”：" + err.Error(), sayable(err)
	}
	if !add {
		return "已新建歌单“" + list + "”", "已新建" + list + "歌单"
	}
	why, said := d.put(ctx, dev, list, true)
	if strings.HasPrefix(said, "已加入") {
		return "已新建歌单“" + list + "”，" + why, "已新建" + list + "歌单，并把这首加进去了"
	}
	return "已新建歌单“" + list + "”，" + why, "已新建" + list + "歌单，" + said
}

func resultDetails(results []lists.WriteTarget) string {
	details := make([]string, 0, len(results))
	for _, result := range results {
		text := "已更新"
		if result.Status == "queued" && result.Message != "" {
			text = result.Message
		} else if !result.OK() {
			text = result.Message
		}
		details = append(details, result.Name+"："+text)
	}
	return strings.Join(details, "；")
}

func (d *Dispatcher) inLibrary(dev string) bool {
	d.mu.Lock()
	defer d.mu.Unlock()
	l, ok := d.last[dev]
	return ok && (l.track != 0 || l.key != "")
}

// stereoRelayLead 在说话音箱自身已开启且放行接管、且属于已实测确认立体声组合的副箱、
// 同时主推音箱也在账号中并已开启且放行接管时，返回主推音箱。
func (d *Dispatcher) stereoRelayLead(ctx context.Context, dev, mode string) (store.Device, bool) {
	if d.Store == nil || mode != store.ModeTakeover || (d.Allowed != nil && !d.Allowed(dev)) {
		return store.Device{}, false
	}
	pair, ok, err := d.Store.StereoPairForDevice(ctx, dev)
	if err != nil || !ok || !pair.Active() || pair.PeerDeviceID != dev {
		return store.Device{}, false
	}
	lead, err := d.Store.Device(ctx, pair.LeadDeviceID)
	if err != nil || !lead.InAccount || lead.Mode != store.ModeTakeover || (d.Allowed != nil && !d.Allowed(lead.DeviceID)) {
		return store.Device{}, false
	}
	return lead, true
}

// Follows reports that a speaker was asked for a song recently.
// 若说话音箱是已启用的立体声副箱（且主副双方均开启接管），同步检查主推音箱的跟进上下文，
// 使「换个版本」「收藏这首」在任一只音箱上都能连贯命中。
func (d *Dispatcher) Follows(dev string) bool {
	if _, ok := d.previous(dev); ok {
		return true
	}
	if d.Store == nil {
		return false
	}
	ctx := context.Background()
	dv, err := d.Store.Device(ctx, dev)
	if err != nil || !dv.InAccount {
		return false
	}
	if lead, ok := d.stereoRelayLead(ctx, dev, dv.Mode); ok {
		_, leadOK := d.previous(lead.DeviceID)
		return leadOK
	}
	return false
}

type generation struct {
	n      int
	cancel context.CancelFunc
}

// begin makes c the speaker's newest command, cancelling the routing of an older one.
func (d *Dispatcher) begin(ctx context.Context, dev string) (context.Context, func() bool, func()) {
	d.mu.Lock()
	defer d.mu.Unlock()
	if d.gens == nil {
		d.gens = map[string]*generation{}
	}
	g := d.gens[dev]
	if g == nil {
		g = &generation{}
		d.gens[dev] = g
	}
	if g.cancel != nil {
		g.cancel()
	}
	ctx, cancel := context.WithCancel(ctx)
	g.n++
	g.cancel = cancel
	n := g.n
	return ctx, func() bool { d.mu.Lock(); defer d.mu.Unlock(); return g.n == n }, cancel
}

// TrackOf prepares a route's audio. ok is false when Xiao AI keeps the request.
func (d *Dispatcher) TrackOf(dev string, rt *routing.Route, tr *live.Trace) (Track, bool, error) {
	var h *stream.Handle
	var err error
	converted := false
	length := time.Duration(rt.DurationMS) * time.Millisecond
	switch {
	case rt.Match() != nil:
		if d.MP3 != nil && d.MP3(dev) {
			ctx, cancel := context.WithTimeout(context.Background(), mp3Wait)
			start := time.Now()
			h, err = d.Streams.SongMP3(ctx, rt.Path, rt.Label(), length)
			cancel()
			switch {
			case err == nil:
				converted = true
				took := time.Since(start)
				if took > time.Second {
					d.Log.Info("转码　无损转成 MP3", "歌", rt.Label(), "用时ms", took.Milliseconds())
					rt.Because("转码", "无损转成 320k MP3，等了 %.1f 秒", took.Seconds())
				} else {
					rt.Because("转码", "用转好的 320k MP3")
				}
			case errors.Is(err, stream.ErrNotLossless), errors.Is(err, stream.ErrNoConverter):
			default:
				d.Log.Warn("转码　没转成，改放原文件", "歌", rt.Label(), "原因", err)
				rt.Because("转码", "没转成，放原文件：%v", err)
			}
		}
		if h == nil || err != nil {
			h, err = d.Streams.Song(rt.Path, rt.Label(), length)
		}
		if h != nil && h.Lossless() && d.Store != nil {
			if dv, e := d.Store.Device(context.Background(), dev); e == nil && xiaomi.NoFLAC(dv.Hardware) {
				if dv.MP3Off {
					rt.Because("格式", "这个型号据说放不了无损原文件，你关了“无损转 MP3”：不出声就在音箱页打开它")
				} else {
					rt.Because("格式", "这个型号放不了无损原文件，这首又没能转成 MP3：换在线 MP3 版本")
				}
			}
		}
	case rt.Found() != nil:
		// A speaker takes lossless files as they are unless it is to get them as MP3, as with the library's.
		p := online.Player{Lossless: d.MP3 == nil || !d.MP3(dev)}
		if h, err = d.Streams.Proxy(d.Open(rt, p), rt.Label(), length); err == nil && d.Keep != nil {
			defer func() { go d.keep(dev, h, rt) }() // after it is noted as sent, below
		}
	default:
		return Track{}, false, nil
	}
	if err != nil {
		return Track{}, false, err
	}
	d.mu.Lock()
	if d.sent == nil {
		d.sent = map[string]*stream.Handle{}
	}
	d.sent[dev] = h
	d.mu.Unlock()
	Follow(h, tr)
	h.HoldReplays() // what follows is put on while the speaker waits, not after it began this one again
	// No Duration: a song the user paused must not be cut off by the clock. Its end is the
	// speaker asking for the first byte again.
	track := Track{URL: h.URL, Label: h.Label, Fetched: h.Fetched(), Restarted: h.Restarted(), Release: h.Release,
		Length: length, Lost: h.Lost, Resume: d.resumerFor(dev, h, tr), Seekable: h.Seekable(), MP3: converted}
	if d.Store != nil {
		if srv, ok := d.Streams.(*stream.Server); ok {
			if dv, e := d.Store.Device(context.Background(), dev); e == nil {
				ApplyTrackRoute(&track, h, dv, srv)
				// 若主线路是在家无损、备选线路是在外，且用户未显式关闭转码，首次切在外时按需快速准备 320k MP3 省流版本。
				if rt.Match() != nil && !converted && h.Lossless() && !dv.MP3Off && track.AltRoute == store.RouteAway {
					rel, lbl, awayBase := rt.Path, rt.Label(), srv.AwayBase()
					track.AltPrepare = func(pctx context.Context) (Track, bool) {
						if awayBase == "" {
							return Track{}, false
						}
						tctx, cancel := context.WithTimeout(pctx, 3*time.Second)
						defer cancel()
						mh, merr := d.Streams.SongMP3(tctx, rel, lbl, length)
						if merr != nil || mh == nil {
							d.Streams.WarmMP3(rel)
							return Track{}, false
						}
						Follow(mh, tr)
						mh.HoldReplays()
						return Track{
							URL:       mh.URLWithBase(awayBase),
							Route:     store.RouteAway,
							Label:     mh.Label,
							Fetched:   mh.Fetched(),
							Restarted: mh.Restarted(),
							Release:   mh.Release,
							Length:    length,
							Lost:      mh.Lost,
							Resume:    d.resumerFor(dev, mh, tr),
							Seekable:  mh.Seekable(),
							MP3:       true,
						}, true
					}
				}
			}
		}
	}
	return track, true, nil
}

func (d *Dispatcher) resumerFor(dev string, h *stream.Handle, tr *live.Trace) func(context.Context, time.Duration) (Track, time.Duration, error) {
	srv, _ := d.Streams.(*stream.Server)
	return RoutedResumer(h, tr, d.Store, dev, srv)
}

// mp3Wait is the longest a speaker waits for a conversion before it gets the original file.
// The conversion goes on and is kept for the next time.
var mp3Wait = 90 * time.Second

// warm converts the song after the current one of q while it plays.
func (d *Dispatcher) warm(q *queue) {
	if d.MP3 == nil || !d.MP3(q.dev) {
		return
	}
	d.mu.Lock()
	var id int64
	if len(q.wishes) > 0 {
		id = q.wishes[0].Track
	} else if len(q.ids) > 1 {
		id = q.ids[(q.pos+1)%len(q.ids)]
	}
	d.mu.Unlock()
	if id <= 0 || d.Next == nil {
		return
	}
	if rt, ok := d.song(q, id); ok && rt.Match() != nil {
		d.Streams.WarmMP3(rt.Path)
	}
}

// How long a song must be wanted before it is kept. Tests shorten it.
var (
	keepFetch = time.Minute
	keepAfter = 20 * time.Second
)

// keep stores an online song once the speaker has been at it for a while: it fetched it, and
// no other online song was sent to it within keepAfter. Whether the speaker still holds a
// connection says nothing: many read a song in ranges, idle in between.
func (d *Dispatcher) keep(dev string, h *stream.Handle, rt *routing.Route) {
	select {
	case <-h.Fetched():
	case <-time.After(keepFetch):
		d.notKept(rt, "音箱一分钟都没来取这首")
		return
	}
	time.Sleep(keepAfter)
	d.mu.Lock()
	still := d.sent[dev] == h
	d.mu.Unlock()
	if !still {
		d.notKept(rt, "没放满 20 秒就换了歌")
		return
	}
	d.Keep(rt)
}

func (d *Dispatcher) notKept(rt *routing.Route, why string) {
	d.Log.Info("缓存　不存："+why, "音频", rt.Label())
	if d.Skipped != nil {
		d.Skipped(rt, why)
	}
}

// Resumer continues h's song from a point.
func Resumer(h *stream.Handle, tr *live.Trace) func(context.Context, time.Duration) (Track, time.Duration, error) {
	return RoutedResumer(h, tr, nil, "", nil)
}

// RoutedResumer 同 Resumer，接续的那一段也按音箱的取歌线路给地址。
func RoutedResumer(h *stream.Handle, tr *live.Trace, st *store.Store, dev string, streams *stream.Server) func(context.Context, time.Duration) (Track, time.Duration, error) {
	return func(ctx context.Context, at time.Duration) (Track, time.Duration, error) {
		n, start, err := h.Resume(ctx, at)
		if err != nil {
			return Track{}, 0, err
		}
		Follow(n, tr)
		n.HoldReplays()
		track := Track{URL: n.URL, Label: n.Label, Fetched: n.Fetched(), Restarted: n.Restarted(), Release: n.Release, Lost: n.Lost}
		if st != nil && streams != nil {
			if d, err := st.Device(ctx, dev); err == nil {
				ApplyTrackRoute(&track, n, d, streams)
			}
		}
		return track, start, nil
	}
}

// Follow reports a stream's progress.
func Follow(h *stream.Handle, tr *live.Trace) {
	if tr != nil {
		h.Watch(func(s stream.Served) {
			tr.Audio(live.Audio{Bytes: s.Bytes, Total: s.Total, Requests: s.Requests, Open: s.Open})
		})
	}
}

// Halt ends the list on a speaker and whatever is being prepared for it.
func (d *Dispatcher) Halt(dev string) {
	d.Drop(dev)
	d.mu.Lock()
	defer d.mu.Unlock()
	delete(d.sent, dev) // stopped before keepAfter: not heard enough to keep
	if g := d.gens[dev]; g != nil {
		g.n++
		if g.cancel != nil {
			g.cancel()
		}
	}
}

// OnCommand is the observer callback.
func (d *Dispatcher) OnCommand(ctx context.Context, c store.Command, hardware, mode string) {
	// 若说话的音箱本身已开启并放行接管，且是已实测确认的立体声副箱，将口令无缝归并到主推音箱执行，
	// 同时在点歌时压住副箱的小爱抢答；若副箱处于观察模式或未放行，则只保留观察记录，绝不触发播放或静音。
	heardFrom := c.DeviceID
	stereoRelayed := false
	stereoFromName := ""
	if lead, ok := d.stereoRelayLead(ctx, c.DeviceID, mode); ok {
		stereoFromName = d.name(c.DeviceID)
		c.DeviceID = lead.DeviceID
		hardware = lead.Hardware
		mode = lead.Mode
		stereoRelayed = true
	}
	ctx, current, done := d.begin(ctx, c.DeviceID)
	defer done()
	bg := context.WithoutCancel(ctx)
	take := mode == store.ModeTakeover && d.Allowed(c.DeviceID)
	// Why it sounds, or does not.
	act := func() string {
		switch {
		case take:
			return "这台音箱已接管，停下小爱，由我们放"
		case mode == store.ModeTakeover:
			return "这台音箱还没放行接管，只记录"
		}
		return "这台音箱设为观察，只记录"
	}
	stage := func(s, why string) {
		if mode == store.ModeTakeover {
			d.Store.SetCommandStage(bg, c.ID, s)
		}
		d.Log.Info("点歌　处理", "记录", c.ID, "模式", mode, "阶段", s, "说明", why)
	}
	in := intent.Intent{Kind: c.IntentKind, Title: c.IntentTitle, Artist: c.IntentArtist, Control: c.IntentControl}
	tr := d.Live.Begin(live.Flow{Kind: "command", DeviceID: c.DeviceID, Device: d.name(c.DeviceID), CommandID: c.ID, Said: c.Query,
		UpstreamMS: c.UpstreamMS, SeenMS: c.SeenMS, Intent: in})
	ctx = live.With(ctx, tr)
	if c.Stale {
		rt := &routing.Route{Decision: routing.Native, Layers: []routing.Layer{}, Preview: true, Reason: "读到得太晚，没有处理"}
		rt.Because("听成", "%s", routing.Heard(c.Query, in))
		rt.Because("没处理", "读到这句话时已经过了太久，再放会打断现在的播放")
		d.Store.SetCommandRoute(bg, c.ID, rt.JSON())
		tr.Route(*rt)
		tr.Done(rt.Reason)
		stage(store.StageSkipped, "record arrived too late")
		return
	}
	if in.Kind == intent.KindFavorite {
		rt := &routing.Route{Decision: routing.Native, Layers: []routing.Layer{}, Preview: !take, Reason: "只记录，没有收藏"}
		rt.Because("听成", "%s", routing.Heard(c.Query, in))
		sound := ""
		if take {
			// Xiao AI does not know what is playing and says so. Ours is the answer that counts;
			// over music of her own, hers is.
			work := func() (said string) {
				start := time.Now()
				switch in.Control {
				case intent.ListAdd, intent.ListRemove:
					rt.Reason, said = d.put(bg, c.DeviceID, in.Title, in.Control == intent.ListAdd)
				case intent.ListNew, intent.ListNewAdd:
					rt.Reason, said = d.create(bg, c.DeviceID, in.Title, in.Control == intent.ListNewAdd)
				default:
					rt.Reason, said = d.favorite(bg, c.DeviceID, in.Control == "add")
				}
				rt.MS = time.Since(start).Milliseconds()
				return said
			}
			switch {
			case d.Engine.Playing(c.DeviceID):
				sound = "压住了小爱的回答，由我们报结果，歌接着放"
			case d.inLibrary(c.DeviceID):
				sound = "没有歌在放，没动小爱，只报了结果"
			}
			if sound == "" {
				work()
				sound = "放的不是我们推的歌，没动小爱"
			} else if err := d.Engine.Say(ctx, c.DeviceID, work); err != nil {
				sound = "结果没报出来：" + describe(err)
				if ctx.Err() != nil {
					sound = "又说了别的，没再报结果"
				}
			}
		}
		if !take {
			rt.Because("没收藏", "%s", act())
		} else {
			rt.Because("收藏", "%s", rt.Reason)
			rt.Because("出声", "%s", sound)
		}
		d.Store.SetCommandRoute(bg, c.ID, rt.JSON())
		tr.Route(*rt)
		tr.Done(rt.Reason)
		stage(store.StageNative, rt.Reason)
		return
	}
	if q := d.queued(c.DeviceID); take && q != nil && (in.Control == "next" || in.Control == "previous") {
		rt, req, ok := d.skip(q, c, hardware, tr)
		if !current() {
			tr.Done("同一台音箱有了更新的口令")
			stage(store.StageSkipped, "superseded while preparing")
			return
		}
		if ok && d.queued(c.DeviceID) == q {
			rt.Basis = nil
			rt.Because("听成", "%s", routing.Heard(c.Query, in))
			rt.Because("选它", "%s", skipped(q))
			rt.Because("出声", "%s", act())
			d.Remember(c.DeviceID, rt.Title, rt.Artist, rt.TrackID, onlineKey(rt))
			d.Store.SetCommandRoute(bg, c.ID, rt.JSON())
			tr.Route(*rt)
			req.Ended = d.turn(q)
			if _, err := d.Engine.Start(ctx, req); err != nil {
				d.Drop(c.DeviceID)
				tr.Done("没能开始接管")
				stage(store.StageNative, "could not start takeover")
				return
			}
			stage(store.StageTakenOver, rt.Source)
			return
		}
	}
	if in.Kind == intent.KindControl {
		if in.Control == "next" || in.Control == "previous" {
			d.Forget(c.DeviceID)
			d.Drop(c.DeviceID)
		}
		if in.Control == "stop" {
			d.mu.Lock()
			delete(d.sent, c.DeviceID)
			d.mu.Unlock()
		}
		if take {
			d.Engine.Release(c.DeviceID)
			d.Engine.Hear(c.DeviceID, Heard{Control: in.Control})
		}
		rt := &routing.Route{Decision: routing.Native, Layers: []routing.Layer{}, Preview: !take, Reason: "播放控制由小爱处理"}
		rt.Because("听成", "%s", routing.Heard(c.Query, in))
		rt.Because("交给小爱", "暂停、继续、停止、切歌由小爱自己做")
		d.Store.SetCommandRoute(bg, c.ID, rt.JSON())
		tr.Route(*rt)
		tr.Done(rt.Reason)
		stage(store.StageSkipped, "playback controls stay with Xiao AI")
		return
	}
	// Not a word of the answer, however long it takes to find the song.
	unquiet := func(bool) {}
	unquietPeer := func(bool) {}
	if take && in.Music() {
		unquiet = once(d.Engine.Quiet(c.DeviceID))
		defer unquiet(true)
		if stereoRelayed && heardFrom != c.DeviceID {
			unquietPeer = once(d.Engine.Quiet(heardFrom))
			defer unquietPeer(true)
		}
	}
	// Whatever is asked for now, the list is over.
	list := d.unqueue(c.DeviceID)
	if p, ok := d.previous(c.DeviceID); ok {
		ctx = routing.After(ctx, p)
	}
	if d.MP3 != nil && d.MP3(c.DeviceID) {
		ctx = routing.PreferMP3(ctx)
	}
	rt := d.Router.Decide(ctx, in, c.Query)
	rt.Preview = !take
	if rt.Decision != routing.Native {
		if stereoRelayed {
			rt.Because("立体声", "从「%s」转到主推音箱「%s」立体声出声", stereoFromName, d.name(c.DeviceID))
		}
		rt.Because("出声", "%s", act())
	} else {
		rt.Because("交给小爱", "%s", rt.Reason)
	}
	if !current() {
		rt.Reason, rt.Preview = "同一台音箱有了更新的口令", true
		rt.Because("没出声", "%s", rt.Reason)
		d.Store.SetCommandRoute(bg, c.ID, rt.JSON())
		tr.Route(*rt)
		tr.Done(rt.Reason)
		stage(store.StageSkipped, "superseded while routing")
		return
	}
	if rt.Decision != routing.Native {
		d.Remember(c.DeviceID, rt.Title, rt.Artist, rt.TrackID, onlineKey(rt))
	} else if in.Kind == intent.KindSong {
		d.Remember(c.DeviceID, in.Title, in.Artist, 0, "")
	} else if in.Kind == intent.KindArtist || in.Kind == intent.KindRandom {
		d.Forget(c.DeviceID)
	}
	save := func() {
		if err := d.Store.SetCommandRoute(bg, c.ID, rt.JSON()); err != nil {
			d.Log.Warn("点歌　结果没有存上", "记录", c.ID, "原因", err)
		}
	}
	if !take {
		save()
		tr.Route(*rt)
		tr.Done("")
		stage(store.StageObserved, rt.Decision)
		return
	}
	t, ok, err := d.TrackOf(c.DeviceID, rt, tr)
	if err != nil {
		rt.Reason, rt.Decision = "准备音频失败："+err.Error(), routing.Native
		d.Log.Warn("点歌　准备音频失败", "记录", c.ID, "原因", err)
	}
	if err != nil {
		rt.Because("交给小爱", "%s", rt.Reason)
	}
	save()
	tr.Route(*rt)
	if !ok {
		tr.Done("")
		if in.Kind == intent.KindVersion && !slices.Contains(c.AnswerTypes, "AUDIO") {
			// Nothing to change to: the song goes on once Xiao AI has answered.
			if list != nil && d.Engine.Playing(c.DeviceID) {
				d.enqueue(list)
			}
			d.Engine.Hear(c.DeviceID, Heard{Answer: utf8.RuneCountInString(c.Answer), At: time.Now()})
		} else {
			d.Engine.Release(c.DeviceID)
			d.Engine.Hear(c.DeviceID, Heard{Audio: true})
		}
		stage(store.StageNative, rt.Reason)
		return
	}
	// Checked again right before acting: preparing audio takes time too.
	if !current() {
		tr.Done("同一台音箱有了更新的口令")
		stage(store.StageSkipped, "superseded while preparing")
		return
	}
	var offset time.Duration
	if rt.PositionMS > 0 && t.Seekable && t.Resume != nil {
		if next, actual, seekErr := t.Resume(ctx, time.Duration(rt.PositionMS)*time.Millisecond); seekErr == nil {
			t.startWith(next)
			offset = actual
		} else {
			d.Log.Info("歌单　无法在音箱定位，从单集开头播放", "歌单", rt.List)
		}
	}
	// 和网页送歌一样记下是哪首：切换输出、电视跟随、接着放都要从这里读，语音点的歌缺了它就当成不是我们的。
	song := &store.Song{TrackID: rt.TrackID, Title: rt.Title, Artist: rt.Artist, Album: rt.Album, Cover: rt.Cover, DurationMS: rt.DurationMS, List: rt.List, Online: onlineKey(rt), Source: onlineSource(rt), Origin: rt.Origin, MP3: t.MP3}
	req := Request{DeviceID: c.DeviceID, Hardware: hardware, Kind: "command", CommandID: c.ID, UpstreamMS: c.UpstreamMS, Track: t, StartAt: offset, Trace: tr, Answer: utf8.RuneCountInString(c.Answer), Song: song, PlaybackEvent: d.playbackEvents(c.DeviceID, rt, rt.List)}
	if ids := rt.Queue(); len(ids) > 0 && d.Next != nil {
		q := &queue{dev: c.DeviceID, hardware: hardware, list: rt.List, ids: ids, order: rt.Order(), playlistID: rt.PlaylistID, sessionMS: time.Now().UnixMilli()}
		if rt.Ordered {
			q.mode = ModeOrder
		}
		for id, o := range rt.Outside() {
			if q.outside == nil {
				q.outside = map[int64]Item{}
			}
			q.outside[id] = Item{Online: o.Key, Title: o.Title, Artist: o.Artist}
		}
		if at := slices.Index(q.order, ids[0]); at >= 0 && (rt.Ordered || d.PlayMode(bg, c.DeviceID) == ModeLoop) {
			q.ids, q.pos = slices.Clone(q.order), at
		}
		req.Progress = d.progressOf(q, rt)
		req.Ended = d.follow(q)
	} else if more := rt.Ahead(); len(more) > 0 && d.Next != nil && d.Online != nil {
		req.Ended = d.follow(onlineQueue(c.DeviceID, hardware, rt, more))
	} else {
		req.Ended = d.After(c.DeviceID, hardware, rt.TrackID, rt, false)
	}
	if _, err := d.Engine.Start(ctx, req); err != nil {
		d.Drop(c.DeviceID)
		d.Log.Warn("接管　没有开始", "原因", err)
		tr.Done("没能开始接管")
		stage(store.StageNative, "could not start takeover")
		return
	}
	unquiet(false) // the run has it now
	stage(store.StageTakenOver, rt.Source)
	d.started(c.DeviceID, rt, rt.List)
}

// once lets only the first call through.
func once(f func(bool)) func(bool) {
	var o sync.Once
	return func(b bool) { o.Do(func() { f(b) }) }
}

// started tells Started, without waiting for it.
func (d *Dispatcher) started(dev string, rt *routing.Route, list string) {
	if d.Started != nil && rt != nil {
		go d.Started(dev, rt, list)
	}
}

func (d *Dispatcher) playbackEvents(dev string, rt *routing.Route, list string) func(PlaybackEvent) {
	if d.PlaybackEvent == nil {
		return nil
	}
	return func(event PlaybackEvent) { d.PlaybackEvent(dev, rt, list, event) }
}
