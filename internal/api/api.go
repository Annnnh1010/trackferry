// Package api serves health checks, the management JSON API and the embedded web UI.
package api

import (
	"context"
	"crypto/sha256"
	"crypto/subtle"
	"encoding/json"
	"errors"
	"fmt"
	"log/slog"
	"net"
	"net/http"
	"os"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"
	"trackferry/funding"
	"trackferry/internal/cast"
	"trackferry/internal/comments"
	"trackferry/internal/fill"
	"trackferry/internal/netcover"

	"trackferry/internal/acquire"
	"trackferry/internal/aimode"
	"trackferry/internal/alarm"
	"trackferry/internal/auth"
	"trackferry/internal/cache"
	"trackferry/internal/config"
	"trackferry/internal/feiniu"
	"trackferry/internal/fscheck"
	"trackferry/internal/home"
	"trackferry/internal/hooks"
	"trackferry/internal/library"
	"trackferry/internal/lists"
	"trackferry/internal/live"
	"trackferry/internal/logx"
	"trackferry/internal/observe"
	"trackferry/internal/online"
	"trackferry/internal/routing"
	"trackferry/internal/space"
	"trackferry/internal/store"
	"trackferry/internal/stream"
	"trackferry/internal/subsonic"
	"trackferry/internal/takeover"
	"trackferry/internal/tv"
	"trackferry/internal/update"
	"trackferry/internal/xiaomi"
)

// Build identifies the running binary.
type Build struct {
	Version string `json:"version"`
	Commit  string `json:"commit"`
}

// Options holds everything the handlers need.
type Options struct {
	AI            *aimode.Service
	TV            *tv.Pairer    // optional, enabled with the TV TLS listener
	Remote        *tv.Remote    // the outputs driven as TVs: paired TVs and cast devices; defaults to TV's
	Cast          *cast.Manager // DLNA and Chromecast devices; nil: none
	Config        config.Config
	TVPort        int    // 电视直连接口的端口，0 为没有开
	DeployURL     string // TRACKFERRY_URL as deployed; Config.PublicBaseURL may hold the page's value
	Store         *store.Store
	Token         string // bearer token for scripts
	SetupCodePath string // file holding the one-time code that authorises the first admin password
	Packaged      bool   // the 飞牛 app package: no shell to read the code with, so the setup page shows it
	Build         Build
	Boot          store.Boot
	Xiaomi        *xiaomi.Manager
	Played        func(deviceID, title, artist string, track int64) // optional: a song was sent to a speaker
	Dispatcher    *takeover.Dispatcher                              // nil: nothing follows a song
	Observer      *observe.Observer                                 // nil in tests that do not need it
	Engine        *takeover.Engine                                  // nil: no takeover in this server
	Stream        *stream.Server                                    // serves /stream/ to speakers
	Library       *library.Library
	NetCovers     *netcover.Cache // the platforms' cover pictures; nil: none
	Fill          *fill.Filler    // covers and lyrics found online for the library; nil: off
	Cache         *cache.Cache    // nil: online songs are not kept
	Spaces        []Space         // the other things kept in the data folder, for the storage page
	// The two folders the converted copies may go to: in the data folder, and on the disk
	// mounted for the cache ("" when there is none that can be written).
	TranscodeData, TranscodeCache string
	// PackageCache 是飞牛应用设置里选的缓存目录（和数据目录同一处时为空）。
	PackageCache string
	// SongsAt 是听过的歌在缓存目录、数据目录各放哪个文件夹（交给 cache.Move，空串是缓存自己的
	// data/cache）；nil：没有缓存目录，只能放数据目录。
	SongsAt map[string]string
	// CacheDisk 是 Docker 挂给缓存的 /cache 那个文件夹，没挂时为空。
	CacheDisk    string
	Space        *space.Budget // the one limit every cache shares; nil: none
	Router       *routing.Router
	Lists        *lists.Service    // nil: no favourites or playlists
	Subsonic     *subsonic.Manager // the music servers people added, as online platforms
	Acquire      *acquire.Service  // Subsonic 转存与收藏歌单回写服务；nil 表示未配置
	MediaServers []MediaServer     // Navidrome, Jellyfin, Emby: servers that can provide the library
	Feiniu       *feiniu.Manager   // nil: no 飞牛音乐 in this server
	Netease      *online.Netease   // nil: no 网易云 login
	Hooks        *hooks.Service    // nil: no event push
	Comments     *comments.Service // 网易云 hot comments; nil: none
	Live         *live.Hub         // nil: no live view
	Home         *home.Tracker     // nil: no endpoint for home automation
	Update       *update.Checker   // nil: never looks for a newer release
	Funding      *funding.Keeper   // 赞赏进度；nil: 关于页不显示
	SetupLog     func(code string) // prints the setup code where the owner finds it
	Web          http.Handler      // embedded UI; nil serves nothing at /
	Log          *slog.Logger
	LogRing      *logx.Ring     // 网页实时日志与脱敏诊断报告数据源；nil 时返回空
	Alarms       *alarm.Service // 服务端音乐闹钟；nil 时不启用
}

// Server serves the HTTP API.
type Server struct {
	Options
	missMu    sync.Mutex // the list of songs taken off
	favs      favSnapshot
	here      here
	started   time.Time
	ready     atomic.Bool
	limiter   *auth.Limiter
	ipLimiter *auth.Limiter
	// xmLimiter throttles Xiaomi password attempts so a typo loop cannot get the account locked.
	xmLimiter *auth.Limiter
	fnLimiter *auth.Limiter // same for 飞牛音乐

	setupMu       sync.Mutex
	setupShown    time.Time
	clientTouchMu sync.Mutex
	clientSeen    map[string]clientSeenEntry
	routesMu      sync.RWMutex
	routes        map[string]RouteRole
	experience    experienceRequests
}

const (
	sessionCookie = "tf_session"
	sessionTTL    = 30 * 24 * time.Hour
	keptTTL       = 180 * 24 * time.Hour // "保存密码"
	visitTTL      = 12 * time.Hour       // without it, and gone with the browser
	csrfHeader    = "X-Requested-With"
	csrfValue     = "trackferry"
)

// New builds a Server. Call MarkReady once initialisation has finished.
func New(o Options) *Server {
	if o.Remote == nil && o.TV != nil {
		o.Remote = o.TV.Remote
	}
	if o.Log != nil {
		errLog.Store(o.Log)
	}
	return &Server{Options: o, started: time.Now(), limiter: auth.NewLimiter(), ipLimiter: auth.NewLimiterWith(25), xmLimiter: auth.NewLimiter(), fnLimiter: auth.NewLimiter()}
}

// MarkReady flips readiness on.
func (s *Server) MarkReady() { s.ready.Store(true) }

// Handler returns the HTTP routes.
func (s *Server) Handler() http.Handler {
	mux := http.NewServeMux()
	mux.HandleFunc("GET /healthz/live", s.live)
	mux.HandleFunc("GET /healthz/ready", s.readyz)

	s.routesMu.Lock()
	s.routes = map[string]RouteRole{}
	s.routesMu.Unlock()

	pub := func(pattern string, h http.Handler) {
		s.recordRoute(pattern, RoutePublic)
		mux.Handle(pattern, h)
	}
	pub("GET /api/session", http.HandlerFunc(s.session))
	pub("POST /api/setup", s.csrf(http.HandlerFunc(s.setup)))
	pub("POST /api/login", s.csrf(http.HandlerFunc(s.login)))
	pub("POST /api/logout", s.csrf(http.HandlerFunc(s.logout)))

	member := func(pattern string, h http.HandlerFunc) {
		s.recordRoute(pattern, RouteMember)
		mux.Handle(pattern, s.requireRole(RouteMember, h))
	}
	admin := func(pattern string, h http.HandlerFunc) {
		s.recordRoute(pattern, RouteAdmin)
		mux.Handle(pattern, s.requireRole(RouteAdmin, h))
	}

	// 会话、自己与成员管理
	member("POST /api/password", s.changePassword)
	member("PUT /api/me/password", s.changePassword)
	member("GET /api/me", s.me)
	member("PUT /api/me", s.meRename)
	member("PUT /api/me/experience", s.experienceUpdate)
	member("GET /api/me/devices", s.meDevicesList)
	member("DELETE /api/me/devices/{kind}/{devId}", s.meDeviceKick)
	member("GET /api/status", s.status)

	admin("GET /api/users", s.usersList)
	admin("POST /api/users", s.userCreate)
	admin("PATCH /api/users/{id}", s.userUpdate)
	admin("PUT /api/users/{id}/password", s.userResetPassword)
	admin("DELETE /api/users/{id}", s.userDelete)
	admin("GET /api/users/{id}/devices", s.userDevicesList)
	admin("DELETE /api/users/{id}/devices/{kind}/{devId}", s.userDeviceKick)
	admin("GET /api/users/{id}/alarm-devices", s.userAlarmDevicesGet)
	admin("PUT /api/users/{id}/alarm-devices", s.userAlarmDevicesSet)

	// 日志、诊断与备份（仅管理员）
	admin("GET /api/logs", s.logsList)
	admin("GET /api/logs/stream", s.logsStream)
	admin("GET /api/diagnostics", s.diagnosticsExport)
	admin("GET /api/config/export", s.configExport)
	admin("POST /api/config/import", s.configImport)

	// 音乐闹钟（按音箱授权在 handler 内细判；节假日历刷新仅管理员）
	member("GET /api/alarms", s.alarmsList)
	member("POST /api/alarms", s.alarmCreate)
	member("PUT /api/alarms/{id}", s.alarmUpdate)
	member("DELETE /api/alarms/{id}", s.alarmDelete)
	member("POST /api/alarms/preview", s.alarmPreview)
	admin("POST /api/alarms/calendar/refresh", s.alarmCalendarRefresh)
	member("POST /api/alarms/prepare", s.alarmPrepare)
	member("POST /api/alarms/{id}/test", s.alarmTest)
	member("POST /api/alarms/{id}/stop", s.alarmStop)
	member("POST /api/alarms/{id}/snooze", s.alarmSnooze)

	// 取歌地址（仅管理员，向后兼容）
	admin("GET /api/public-url", s.publicURLState)
	admin("PUT /api/public-url", s.publicURLSave)
	admin("POST /api/public-url/check", s.publicURLCheck)

	// 内外网双地址与检测（成员可读线路状态，管理员可改；手机扫码页免登录）
	member("GET /api/network", s.networkState)
	admin("POST /api/network/check", s.networkCheck)
	admin("POST /api/network/verify/start", s.networkVerifyStart)
	admin("GET /api/network/verify-status/{id}", s.networkVerifyStatus)
	pub("GET /api/network/verify/{token}", http.HandlerFunc(s.networkVerifyPage))
	admin("PUT /api/network/home", s.networkSaveHome)
	admin("PUT /api/network/away", s.networkSaveAway)
	admin("DELETE /api/network/away", s.networkDeleteAway)
	if s.AI != nil {
		admin("GET /api/ai-mode", s.aiState)
		admin("GET /api/ai-mode/history", s.aiHistory)
		admin("GET /api/ai-mode/history/{id}", s.aiHistoryTurn)
		admin("PUT /api/ai-mode", s.aiSave)
		admin("POST /api/ai-mode/models", s.aiModels)
		admin("POST /api/ai-mode/test", s.aiTest)
		admin("POST /api/ai-mode/preview", s.aiPreview)
		admin("POST /api/ai-mode/music/preview", s.aiMusicPreview)
		admin("DELETE /api/ai-mode/session/{id}", s.aiStop)
	}
	if s.Remote == nil && s.TV != nil {
		s.Remote = s.TV.Remote // a pairer given after New
	}
	if s.TV != nil {
		mux.Handle(tvAPI+"/", s.tvHandler(true))
		admin("GET /api/tv/devices", s.tvDevices)
		admin("POST /api/tv/devices", s.tvApprove)
		admin("PUT /api/tv/devices/{id}", s.tvRename)
		admin("DELETE /api/tv/devices/{id}", s.tvRevoke)
	}
	if s.Remote != nil {
		admin("GET /api/tv/outputs", s.tvOutputs)
		admin("GET /api/tv/outputs/{id}/snapshot", s.tvSnapshot)
		admin("POST /api/tv/outputs/{id}/commands", s.tvCommand)
		admin("GET /api/tv/outputs/{id}/commands/{command}", s.tvCommandStatus)
		admin("DELETE /api/tv/outputs/{id}/commands/{command}", s.tvCommandCancel)
	}
	if s.Cast != nil {
		member("GET /api/cast", s.castList)
		member("POST /api/cast/scan", s.castScan)
		admin("PUT /api/cast/{id}", s.castSet)
	}
	if s.Funding != nil {
		member("GET /api/about/funding", func(w http.ResponseWriter, r *http.Request) {
			ctx, cancel := context.WithTimeout(r.Context(), 12*time.Second)
			defer cancel()
			if r.URL.Query().Get("refresh") == "1" {
				writeJSON(w, http.StatusOK, s.Funding.ForceRefresh(ctx))
				return
			}
			writeJSON(w, http.StatusOK, s.Funding.Get(ctx))
		})
		member("GET /api/about/partners/avatar/{name}", func(w http.ResponseWriter, r *http.Request) {
			ctx, cancel := context.WithTimeout(r.Context(), 25*time.Second) // 取到前页面先显示占位头像，这里慢慢等
			defer cancel()
			b, kind, err := s.Funding.Avatar(ctx, r.PathValue("name"))
			if err != nil {
				http.NotFound(w, r)
				return
			}
			w.Header().Set("Content-Type", kind)
			w.Header().Set("X-Content-Type-Options", "nosniff")
			w.Header().Set("Cache-Control", "private, max-age=31536000, immutable") // the name carries a hash of the picture
			_, _ = w.Write(b)
		})
	}
	if s.Update != nil {
		admin("GET /api/update", func(w http.ResponseWriter, _ *http.Request) { writeJSON(w, http.StatusOK, s.Update.Status()) })
		admin("POST /api/update", func(w http.ResponseWriter, r *http.Request) { writeJSON(w, http.StatusOK, s.Update.Check(r.Context())) })
		admin("PUT /api/update/proxy", func(w http.ResponseWriter, r *http.Request) {
			var in struct {
				Proxy string `json:"proxy"`
			}
			if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 4<<10)).Decode(&in); err != nil {
				writeError(w, http.StatusBadRequest, "bad_request", "请求格式不对")
				return
			}
			if err := s.Update.SetProxy(in.Proxy); err != nil {
				writeError(w, http.StatusBadRequest, "bad_proxy", err.Error())
				return
			}
			writeJSON(w, http.StatusOK, s.Update.Check(r.Context()))
		})
		admin("PUT /api/update/early", func(w http.ResponseWriter, r *http.Request) {
			var in struct {
				On bool `json:"on"`
			}
			if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 1<<10)).Decode(&in); err != nil {
				writeError(w, http.StatusBadRequest, "bad_request", "请求格式不对")
				return
			}
			if err := s.Update.SetEarly(in.On); err != nil {
				writeError(w, http.StatusConflict, "no_early", err.Error())
				return
			}
			s.Log.Info("更新　抢先更新", "打开", in.On)
			writeJSON(w, http.StatusOK, s.Update.Status())
		})
		admin("POST /api/update/install", func(w http.ResponseWriter, r *http.Request) {
			// Outlives this request.
			if err := s.Update.Install(context.WithoutCancel(r.Context())); err != nil {
				writeError(w, http.StatusConflict, "no_update", err.Error())
				return
			}
			s.Log.Info("更新　开始安装")
			writeJSON(w, http.StatusAccepted, s.Update.Status())
		})
	}
	admin("GET /api/xiaomi", s.xiaomiStatus)
	admin("DELETE /api/xiaomi", s.xiaomiUnlink)
	admin("POST /api/xiaomi/qr", s.qrStart)
	admin("GET /api/xiaomi/qr", s.qrStatus)
	admin("DELETE /api/xiaomi/qr", s.qrCancel)
	admin("GET /api/xiaomi/qr.png", s.qrImage)
	admin("POST /api/xiaomi/password", s.passwordStart)
	admin("GET /api/xiaomi/password", s.passwordStatus)
	admin("DELETE /api/xiaomi/password", s.passwordCancel)
	admin("POST /api/xiaomi/password/captcha", s.passwordCaptcha)
	admin("GET /api/xiaomi/password/captcha.png", s.passwordCaptchaImage)
	admin("POST /api/xiaomi/password/captcha/refresh", s.passwordCaptchaRefresh)
	admin("POST /api/xiaomi/password/verify", s.passwordVerify)
	member("GET /api/devices", s.devices)
	admin("POST /api/devices/sync", s.devicesSync)
	admin("PATCH /api/devices/{id}", s.deviceUpdate)
	if s.Live != nil {
		member("GET /api/live", s.liveEvents)
	}
	admin("GET /api/observer", s.observerStatus)
	admin("GET /api/commands", s.commands)
	admin("PATCH /api/commands/{id}", s.commandUpdate)
	admin("POST /api/devices/{id}/takeover-test", s.takeoverTest)
	admin("GET /api/stereo", s.stereoPairs)
	admin("POST /api/stereo", s.stereoSave)
	admin("DELETE /api/stereo/{id}", s.stereoDelete)
	admin("POST /api/stereo/test", s.stereoTest)
	admin("GET /api/takeover/runs", s.takeoverRuns)
	member("GET /api/playing", s.playing)
	member("PUT /api/playing", s.playingUpdate)
	admin("GET /api/voice-format", s.voiceFormat)
	admin("PUT /api/voice-format", s.voiceFormatUpdate)
	member("GET /api/listening", s.listening)
	member("PUT /api/listening", s.listeningUpdate)
	if s.Dispatcher != nil {
		member("POST /api/devices/{id}/play", s.play)
		member("GET /api/devices/{id}/queue", s.queue)
		if s.Engine != nil && s.Live != nil {
			member("GET /api/devices/{id}/handoff", s.speakerSnapshot)
			member("POST /api/devices/{id}/handoff", s.speakerReceive)
			member("POST /api/devices/{id}/handoff/pause", s.speakerPauseRun)
		}
		member("POST /api/devices/{id}/queue", s.queueChange)
	}
	if s.Engine != nil {
		member("POST /api/devices/{id}/control", s.control)
		member("GET /api/devices/{id}/control", s.controlState)
	}
	if s.Home != nil {
		member("GET /api/home", s.homeStatus)
		admin("PUT /api/home", s.homeSwitch)
		admin("POST /api/home/token", s.homeToken)
		ha := func(pattern string, h http.HandlerFunc) {
			s.recordRoute(pattern, RouteHA)
			mux.Handle(pattern, s.haAuth(h))
		}
		ha("GET /api/ha/state", s.haState)
		ha("GET /api/ha/events", s.haEvents)
		if s.Engine != nil {
			ha("POST /api/ha/speakers/{id}/control", s.control)
		}
		if s.Feiniu != nil && s.Library != nil {
			ha("GET /api/ha/cover/{id}", s.cover)
			ha("GET /api/ha/lyrics/{id}", s.haLyrics)
		}
	}
	if s.Lists != nil {
		member("GET /api/lists/covers", s.listCovers)
		member("GET /api/lists/{id}/cover", s.listCover)
		admin("PUT /api/lists/{id}/managers", s.listManagersSet)
	}
	admin("PUT /api/library/cast", s.castUpdate)
	if s.Library != nil && s.Router != nil {
		member("GET /api/library", s.libraryStatus)
		admin("PUT /api/library/sources", s.librarySources)
		member("GET /api/library/search", s.librarySearch)
		admin("POST /api/library/scan", s.libraryScan)
		admin("POST /api/library/forget-empty", s.libraryForgetEmpty)
		admin("PUT /api/library/every", s.libraryEvery)
		admin("PUT /api/library/tracks/{id}/lyrics", s.lyricsOffset)
		if s.Stream != nil {
			member("GET /api/here", s.hereList)
			member("GET /api/here/audio", s.hereAudio)
		}
		member("GET /api/library/missing", s.libraryMissing)
		member("GET /api/library/missing.csv", s.libraryMissingCSV)
		admin("POST /api/library/missing/dismiss", s.libraryMissingDismiss)
		member("POST /api/library/playlists/{guid}/tracks", s.libraryPlaylistAdd)
		member("GET /api/library/shelf", s.libraryShelf)
		member("GET /api/library/albums", s.libraryCatalog)
		member("GET /api/library/artists", s.libraryCatalog)
		member("GET /api/library/tracks", s.libraryCatalog) // 全部歌曲，每页 50 首
		member("GET /api/library/albums/{id}", s.libraryAlbum)
		member("GET /api/library/artist", s.libraryArtist)
		member("GET /api/library/favorites", s.libraryFavorites)
		member("GET /api/library/playlists", s.libraryPlaylists)
		member("GET /api/library/playlists/{guid}", s.libraryPlaylist)
		member("GET /api/library/online", s.librarySearchOnline)
		member("GET /api/library/online/albums", s.onlineShelves("album"))
		member("GET /api/library/online/artists", s.onlineShelves("artist"))
		member("GET /api/library/online/artists/{source}/{id}/albums", s.onlineArtistAlbums)
		member("GET /api/library/tracks/{id}/lyrics", s.libraryLyrics)
		member("POST /api/route/try", s.routeTry)
		member("GET /api/intent", s.intentGuide)
		member("POST /api/intent", s.intentExplain)
		member("GET /api/library/tracks/{id}/favorite", s.isFavorite)
		member("PUT /api/library/tracks/{id}/favorite", s.favorite)
		member("GET /api/library/online/favorite", s.onlineFavorite)
		member("PUT /api/library/online/favorite", s.onlineFavoriteSet)
		member("GET /api/lists", s.listsView)
		admin("PUT /api/lists/home", s.listsHome)
		admin("POST /api/lists/copy-feiniu", s.listsCopy)
		member("POST /api/lists", s.listCreate)
		admin("POST /api/lists/playlist-writes", s.writePlaylists)
		member("PATCH /api/lists/{id}", s.listRename)
		member("DELETE /api/lists/{id}", s.listDelete)
		member("POST /api/lists/{id}/items", s.listAdd)
		member("DELETE /api/lists/{id}/items", s.listRemove)
		member("GET /api/lists/{id}", s.listDetail)
		member("PUT /api/lists/{id}/cover", s.listCover)
		member("DELETE /api/lists/{id}/cover", s.listCover)
		member("PUT /api/lists/{id}/random-exclusion", s.listRandomExclusion)
		member("PUT /api/lists/{id}/listening", s.listListening)
		member("PUT /api/lists/{id}/progress", s.playlistProgress)
		member("GET /api/lists/{id}/missing.csv", s.listLacking)
		member("POST /api/lists/import", s.listImport)
		member("GET /api/lists/netease", s.neteaseLists)
		member("GET /api/lists/netease/mine", s.neteaseMine)
		admin("POST /api/lists/netease", s.neteaseFollow)
		admin("POST /api/lists/{id}/sync", s.listSync)
		if s.Hooks != nil {
			admin("GET /api/hooks", s.hooksView)
			admin("POST /api/hooks", s.hookPut)
			admin("POST /api/hooks/preview", s.hookPreview)
			admin("PUT /api/hooks/{id}", s.hookPut)
			admin("DELETE /api/hooks/{id}", s.hookDelete)
			admin("POST /api/hooks/{id}/secret", s.hookSecret)
			admin("POST /api/hooks/{id}/try", s.hookTry)
		}
		member("GET /api/charts", s.charts)
		member("GET /api/charts/{platform}", s.chartsOf)
		member("POST /api/charts/{platform}/{key}/save", s.chartSave)
		admin("GET /api/sources", s.sourceList)
		admin("PATCH /api/sources/{name}", s.sourceUpdate)
		if s.Subsonic != nil {
			admin("GET /api/sources/subsonic", s.subsonicList)
			admin("POST /api/sources/subsonic/try", s.subsonicTry)
			admin("POST /api/sources/subsonic", s.subsonicSave)
			admin("PUT /api/sources/subsonic/{id}", s.subsonicSave)
			admin("DELETE /api/sources/subsonic/{id}", s.subsonicDelete)
			admin("PUT /api/sources/subsonic/{id}/keep", s.subsonicKeep)
			admin("PUT /api/sources/subsonic/{id}/badge", s.subsonicBadge)
			admin("GET /api/sources/subsonic/{id}/search", s.subsonicSearch)
		}
		admin("GET /api/acquire", s.acquireOverview)
		admin("PUT /api/acquire/settings", s.acquireSettingsSave)
		admin("POST /api/acquire/tasks", s.acquireEnqueue)
		admin("POST /api/acquire/tasks/retry", s.acquireRetry)
		admin("POST /api/acquire/scan", s.acquireScan)
		admin("POST /api/acquire/missing", s.acquireMissing)
		admin("DELETE /api/acquire/tasks", s.acquireClear)
		if s.Comments != nil {
			member("GET /api/comments", s.songComments)
			admin("GET /api/comments/settings", s.commentsSettings)
			admin("PUT /api/comments/settings", s.commentsSave)
		}
		admin("PUT /api/sources/quality", s.qualityUpdate)
		admin("PATCH /api/sources/lx", s.lxUpdate) // 洛雪取链那一层，不在平台列表里，另有开关
		admin("PUT /api/library/fill", s.fillUpdate)
		member("GET /api/online/lyrics", s.onlineLyrics)
		member("POST /api/online/prepared", s.onlinePrepared)
		if s.Netease != nil {
			admin("GET /api/sources/netease/account", s.neteaseAccount)
			admin("DELETE /api/sources/netease/account", s.neteaseLogout)
			admin("POST /api/sources/netease/account", s.neteaseSignIn)
			admin("POST /api/sources/netease/qr", s.neteaseStart)
			admin("GET /api/sources/netease/qr", s.neteaseQR)
			admin("DELETE /api/sources/netease/qr", s.neteaseCancel)
		}
	}
	admin("GET /api/storage", s.storage)
	admin("DELETE /api/storage/{kind}", s.storageClear)
	admin("PUT /api/storage/transcode", s.storageTranscode)
	admin("PUT /api/storage/songs", s.storageSongs)
	if s.Cache != nil {
		admin("GET /api/cache", s.cacheStatus)
		admin("PUT /api/cache", s.cacheLimit)
		admin("DELETE /api/cache", s.cacheClear)
	}
	if s.Feiniu != nil && s.Library != nil {
		admin("GET /api/feiniu", s.feiniuStatus)
		admin("GET /api/feiniu/discover", s.feiniuDiscover)
		admin("POST /api/feiniu", s.feiniuLogin)
		admin("DELETE /api/feiniu", s.feiniuLogout)
		member("GET /api/cover/find", s.findCover)
		member("GET /api/cover/{id}", s.cover)
		admin("GET /api/library/servers", s.mediaList)
		admin("POST /api/library/servers/{kind}", s.mediaLogin)
		admin("DELETE /api/library/servers/{kind}", s.mediaLogout)
		member("GET /api/tech", s.tech)
		member("GET /api/versions", s.versions)
	}
	if s.Stream != nil {
		// Speakers fetch audio without a login; the unguessable token is the access control.
		mux.Handle("GET /stream/", s.Stream)
		mux.HandleFunc("GET /stream/_probe/{nonce}", s.probeServe) // 「试一下」走和音箱一样的路径
	}

	s.mountClientV1(mux)

	mux.HandleFunc("/api/", func(w http.ResponseWriter, _ *http.Request) {
		writeError(w, http.StatusNotFound, "not_found", "没有这个接口")
	})
	if s.Web != nil {
		mux.Handle("/", http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			if r.Method != http.MethodGet && r.Method != http.MethodHead {
				w.Header().Set("Allow", "GET, HEAD")
				http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
				return
			}
			s.Web.ServeHTTP(w, r)
		}))
	}
	return s.logRequests(securityHeaders(mux))
}

func (s *Server) live(w http.ResponseWriter, _ *http.Request) {
	writeJSON(w, http.StatusOK, map[string]string{"status": "alive"})
}

type check struct {
	Name  string `json:"name"`
	OK    bool   `json:"ok"`
	Error string `json:"error,omitempty"`
}

func (s *Server) checks(ctx context.Context) []check {
	ctx, cancel := context.WithTimeout(ctx, 2*time.Second)
	defer cancel()
	out := []check{{Name: "initialised", OK: s.ready.Load()}}
	db := check{Name: "database", OK: true}
	if err := s.Store.Ping(ctx); err != nil {
		db.OK, db.Error = false, err.Error()
	}
	data := fscheck.CheckData(s.Config.DataDir)
	// The folder is optional: with 飞牛音乐 nothing is mounted.
	if _, err := os.Stat(s.Config.MusicDir); err == nil {
		music := fscheck.CheckMusic(s.Config.MusicDir)
		out = append(out, check{Name: "music_read_only", OK: music.OK(), Error: music.Error})
	}
	return append(out, db,
		check{Name: "data_writable", OK: data.Writable, Error: data.Error})
}

// readyz reports whether TrackFerry's own prerequisites hold. External services (Xiaomi,
// online sources) are reported elsewhere and never make the process unready.
func (s *Server) readyz(w http.ResponseWriter, r *http.Request) {
	checks := s.checks(r.Context())
	code := http.StatusOK
	for _, c := range checks {
		if !c.OK {
			code = http.StatusServiceUnavailable
		}
	}
	writeJSON(w, code, map[string]any{"ready": code == http.StatusOK, "checks": checks})
}

func (s *Server) status(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	resp := map[string]any{
		"build":              s.Build,
		"started_at":         s.started.UTC(),
		"uptime_s":           int(time.Since(s.started).Seconds()),
		"process":            map[string]int{"uid": os.Getuid(), "gid": os.Getgid()},
		"music":              fscheck.CheckMusic(s.Config.MusicDir),
		"data":               fscheck.CheckData(s.Config.DataDir),
		"current_boot":       s.Boot,
		"takeover_supported": len(s.Config.TakeoverSpeakers) > 0,
	}
	if n, err := s.Store.BootCount(ctx); err == nil {
		resp["boot_count"] = n
	}
	if fb, err := s.Store.FirstBoot(ctx); err == nil {
		resp["first_boot"] = fb
	}
	if v, err := s.Store.SchemaVersion(ctx); err == nil {
		resp["schema_version"] = v
	}
	writeJSON(w, http.StatusOK, resp)
}

// --- admin session ---

func (s *Server) setupRequired(ctx context.Context) (bool, error) {
	_, err := s.Store.AdminCredential(ctx)
	if errors.Is(err, store.ErrNotFound) {
		return true, nil
	}
	return false, err
}

func (s *Server) cookieSession(r *http.Request) bool {
	ck, err := r.Cookie(sessionCookie)
	if err != nil || ck.Value == "" {
		return false
	}
	ok, err := s.Store.SessionValid(r.Context(), ck.Value, time.Now())
	return err == nil && ok
}

func (s *Server) bearer(r *http.Request) bool {
	got, ok := strings.CutPrefix(r.Header.Get("Authorization"), "Bearer ")
	return ok && subtle.ConstantTimeCompare([]byte(got), []byte(s.Token)) == 1
}

// clientDeviceBearer 校验已授权原生客户端设备令牌，放行 /api/* 管理接口。
func (s *Server) clientDeviceBearer(r *http.Request) bool {
	if s.Store == nil {
		return false
	}
	token := extractBearerToken(r)
	if token == "" {
		return false
	}
	sum := sha256.Sum256([]byte(token))
	dev, err := s.Store.ClientDeviceByToken(r.Context(), sum[:])
	if err != nil {
		return false
	}
	s.touchClientAsync(dev.ID, detectClientLink(r))
	return true
}

func (s *Server) session(w http.ResponseWriter, r *http.Request) {
	need, err := s.setupRequired(r.Context())
	if err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	multiUser := false
	if s.Store != nil {
		if has, herr := s.Store.HasMembers(r.Context()); herr == nil {
			multiUser = has
		}
	}
	p, _, authedOK := s.resolvePrincipal(r)
	authed := !need && authedOK
	body := map[string]any{
		"setup_required": need,
		"authenticated":  authed,
		"multi_user":     multiUser,
		"build":          s.Build,
	}
	if authed {
		userObj, canObj := s.buildUserCapabilities(r.Context(), p)
		body["user"] = userObj
		body["can"] = canObj
	}
	if need {
		s.showSetupCode()
		body["packaged"] = s.Packaged
		// 只有飞牛应用包把初始化码直接给页面：装完点图标就进来，用户手里没有命令行可看。
		// Docker 和直接运行的部署照旧要从日志或 setup-code 命令里拿，码不出现在网上。
		if s.Packaged {
			if code, err := auth.LoadOrCreateSetupCode(s.SetupCodePath); err == nil && code != "" {
				body["setup_code"] = code
			}
		}
	}
	s.writeIdentity(w, r, p, body)
}

// showSetupCode puts the code at the end of the log when somebody opens the setup page, at
// most once every two minutes.
func (s *Server) showSetupCode() {
	if s.SetupLog == nil {
		return
	}
	s.setupMu.Lock()
	defer s.setupMu.Unlock()
	if time.Since(s.setupShown) < 2*time.Minute {
		return
	}
	if code, err := auth.LoadOrCreateSetupCode(s.SetupCodePath); err == nil {
		s.setupShown = time.Now()
		s.SetupLog(code)
	}
}

func clientKey(r *http.Request) string {
	host, _, err := net.SplitHostPort(r.RemoteAddr)
	if err != nil {
		return r.RemoteAddr
	}
	return host
}

func (s *Server) throttledBy(w http.ResponseWriter, lim *auth.Limiter, key string) bool {
	if lim == nil {
		return false
	}
	if ok, wait := lim.Allow(key, time.Now()); !ok {
		w.Header().Set("Retry-After", strconv.Itoa(int(wait.Seconds())+1))
		writeError(w, http.StatusTooManyRequests, "throttled", fmt.Sprintf("试得太多了，%d 分钟后再试", max(1, int(wait.Round(time.Minute)/time.Minute))))
		return true
	}
	return false
}

func (s *Server) throttledKey(w http.ResponseWriter, key string) bool {
	return s.throttledBy(w, s.limiter, key)
}

func (s *Server) throttled(w http.ResponseWriter, r *http.Request) bool {
	return s.throttledKey(w, clientKey(r))
}

// startSession signs the browser in for userID. A session that is not to outlive the browser leaves the
// cookie without an end.
func (s *Server) startSession(w http.ResponseWriter, r *http.Request, ttl time.Duration) error {
	return s.startSessionForUser(w, r, 1, ttl)
}

func (s *Server) startSessionForUser(w http.ResponseWriter, r *http.Request, userID int64, ttl time.Duration) error {
	tok := auth.NewToken()
	exp := time.Now().Add(ttl)
	if err := s.Store.CreateSessionForUser(r.Context(), userID, tok, exp, deviceName(r.UserAgent())); err != nil {
		return err
	}
	_ = s.Store.PruneSessions(r.Context(), time.Now())
	ck := &http.Cookie{
		Name: sessionCookie, Value: tok, Path: "/",
		HttpOnly: true, SameSite: http.SameSiteStrictMode, Secure: r.TLS != nil,
	}
	if ttl != visitTTL {
		ck.Expires, ck.MaxAge = exp, int(ttl.Seconds())
	}
	http.SetCookie(w, ck)
	return nil
}

func (s *Server) setup(w http.ResponseWriter, r *http.Request) {
	var req struct {
		SetupCode string `json:"setup_code"`
		Password  string `json:"password"`
	}
	if !readJSON(w, r, &req) || s.throttled(w, r) {
		return
	}
	need, err := s.setupRequired(r.Context())
	if err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	if !need {
		writeError(w, http.StatusConflict, "already_setup", "管理密码已经设置过了，请直接登录")
		return
	}
	want, err := auth.LoadOrCreateSetupCode(s.SetupCodePath)
	if err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	if !auth.SetupCodeMatches(want, req.SetupCode) {
		s.limiter.Fail(clientKey(r), time.Now())
		writeError(w, http.StatusForbidden, "bad_setup_code", "初始化码不对。在 NAS 上运行 docker exec trackferry /trackferry setup-code 查看")
		return
	}
	hash, salt, err := auth.Hash(req.Password)
	if err != nil {
		writeError(w, http.StatusBadRequest, "weak_password", "密码至少 8 位")
		return
	}
	if err := s.Store.SetAdminCredential(r.Context(), store.AdminCredential{Hash: hash, Salt: salt, Iterations: auth.Iterations}, false); err != nil {
		writeError(w, http.StatusConflict, "already_setup", "管理密码已经设置过了，请直接登录")
		return
	}
	s.limiter.Reset(clientKey(r))
	_ = os.Remove(s.SetupCodePath) // single use
	s.Log.Info("网页　管理密码已设置")
	if err := s.startSession(w, r, sessionTTL); err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]bool{"authenticated": true})
}

func (s *Server) login(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Username string `json:"username"`
		Password string `json:"password"`
		Remember *bool  `json:"remember"`
	}
	if !readJSON(w, r, &req) {
		return
	}
	uname := strings.TrimSpace(req.Username)
	ipKey := clientKey(r)
	userKey := ipKey + "|" + strings.ToLower(uname)
	if uname != "" {
		if s.throttledKey(w, userKey) || s.throttledBy(w, s.ipLimiter, ipKey) {
			return
		}
	} else if s.throttledKey(w, ipKey) || s.throttledBy(w, s.ipLimiter, ipKey) {
		return
	}

	if uname == "" && s.usernameRequired(r.Context()) {
		writeError(w, http.StatusBadRequest, "username_required", "已经有家庭成员了，管理员也要填用户名")
		return
	}
	var u store.User
	var err error
	if uname == "" {
		u, err = s.Store.AdminUser(r.Context())
	} else {
		u, err = s.Store.UserByUsername(r.Context(), uname)
	}
	if errors.Is(err, store.ErrNotFound) {
		need, _ := s.setupRequired(r.Context())
		if need {
			writeError(w, http.StatusConflict, "setup_required", "还没有设置管理密码")
			return
		}
		now := time.Now()
		if uname != "" {
			s.limiter.Fail(userKey, now)
		} else {
			s.limiter.Fail(ipKey, now)
		}
		s.ipLimiter.Fail(ipKey, now)
		msg := "密码不对"
		if uname != "" {
			msg = "用户名或密码不对"
		}
		writeError(w, http.StatusUnauthorized, "bad_password", msg)
		return
	}
	if err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	if u.Disabled || !auth.Verify(req.Password, u.PasswordHash, u.Salt, u.Iterations) {
		now := time.Now()
		if uname != "" {
			s.limiter.Fail(userKey, now)
		} else {
			s.limiter.Fail(ipKey, now)
		}
		s.ipLimiter.Fail(ipKey, now)
		msg := "密码不对"
		if uname != "" {
			msg = "用户名或密码不对"
		}
		writeError(w, http.StatusUnauthorized, "bad_password", msg)
		return
	}
	if uname != "" {
		s.limiter.Reset(userKey)
	} else {
		s.limiter.Reset(ipKey)
	}
	ttl := time.Duration(sessionTTL)
	if req.Remember != nil && *req.Remember {
		ttl = keptTTL
	} else if req.Remember != nil {
		ttl = visitTTL
	}
	if err := s.startSessionForUser(w, r, u.ID, ttl); err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	p := userPrincipal(u, "", "")
	userObj, canObj := s.buildUserCapabilities(r.Context(), p)
	writeJSON(w, http.StatusOK, map[string]any{
		"authenticated": true,
		"user":          userObj,
		"can":           canObj,
	})
}

func (s *Server) logout(w http.ResponseWriter, r *http.Request) {
	if ck, err := r.Cookie(sessionCookie); err == nil {
		_ = s.Store.DeleteSession(r.Context(), ck.Value)
	}
	http.SetCookie(w, &http.Cookie{Name: sessionCookie, Value: "", Path: "/", MaxAge: -1, HttpOnly: true, SameSite: http.SameSiteStrictMode})
	writeJSON(w, http.StatusOK, map[string]bool{"authenticated": false})
}

func (s *Server) changePassword(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Current string `json:"current"`
		New     string `json:"new"`
	}
	if !readJSON(w, r, &req) || s.throttled(w, r) {
		return
	}
	p, ok := principalFromContext(r.Context())
	if !ok || p.UserID <= 0 {
		writeError(w, http.StatusUnauthorized, "unauthorized", "请先登录")
		return
	}
	u, err := s.Store.UserByID(r.Context(), p.UserID)
	if err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	if !auth.Verify(req.Current, u.PasswordHash, u.Salt, u.Iterations) {
		s.limiter.Fail(clientKey(r), time.Now())
		writeError(w, http.StatusUnauthorized, "bad_password", "当前密码不对")
		return
	}
	hash, salt, err := auth.Hash(req.New)
	if err != nil {
		writeError(w, http.StatusBadRequest, "weak_password", "新密码至少 8 位")
		return
	}
	if err := s.Store.SetUserPassword(r.Context(), u.ID, store.AdminCredential{Hash: hash, Salt: salt, Iterations: auth.Iterations}); err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	// 改完踢掉自己的其他网页会话和原生端设备，只保留当前这台。
	if p.SessionToken != "" {
		_ = s.Store.DeleteUserSessionsExcept(r.Context(), u.ID, p.SessionToken)
		_ = s.Store.RevokeUserClientDevices(r.Context(), u.ID, time.Now().UTC())
	} else if p.DeviceID != "" {
		_ = s.Store.DeleteUserSessions(r.Context(), u.ID)
		_ = s.Store.RevokeUserClientDevicesExcept(r.Context(), u.ID, p.DeviceID, time.Now().UTC())
	} else {
		_ = s.Store.DeleteUserSessions(r.Context(), u.ID)
		_ = s.Store.RevokeUserClientDevices(r.Context(), u.ID, time.Now().UTC())
		if err := s.startSessionForUser(w, r, u.ID, sessionTTL); err != nil {
			writeError(w, http.StatusInternalServerError, "internal", err.Error())
			return
		}
	}
	if s.Log != nil {
		s.Log.Info("成员　修改密码", "用户", u.Username)
	}
	writeJSON(w, http.StatusOK, map[string]bool{"ok": true})
}

// --- Xiaomi account ---

func (s *Server) xiaomiStatus(w http.ResponseWriter, _ *http.Request) {
	resp := map[string]any{"account": s.Xiaomi.Status()}
	if qr, ok := s.Xiaomi.QR(); ok {
		resp["qr"] = qr
	}
	writeJSON(w, http.StatusOK, resp)
}

func (s *Server) xiaomiUnlink(w http.ResponseWriter, _ *http.Request) {
	if err := s.Xiaomi.Unlink(); err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	s.Log.Info("小米　已解除关联")
	writeJSON(w, http.StatusOK, map[string]any{"account": s.Xiaomi.Status()})
}

func xiaomiError(w http.ResponseWriter, err error) {
	kind := xiaomi.KindOf(err)
	msg := map[string]string{
		xiaomi.KindNetwork:  "连不上小米服务器，请检查 NAS 的外网连接",
		xiaomi.KindUpstream: "小米服务器拒绝了请求",
		xiaomi.KindProtocol: "小米接口返回了看不懂的内容，可能接口有变化",
		xiaomi.KindExpired:  "二维码已过期，请刷新",
		xiaomi.KindAuth:     "小米登录已失效，请重新扫码",
	}[kind]
	writeJSON(w, http.StatusBadGateway, map[string]string{"error": "xiaomi_" + kind, "message": msg, "detail": err.Error()})
}

func (s *Server) qrStart(w http.ResponseWriter, r *http.Request) {
	ctx, cancel := context.WithTimeout(r.Context(), 20*time.Second)
	defer cancel()
	st, err := s.Xiaomi.StartQR(ctx)
	if err != nil {
		xiaomiError(w, err)
		return
	}
	writeJSON(w, http.StatusOK, st)
}

func (s *Server) qrStatus(w http.ResponseWriter, _ *http.Request) {
	st, ok := s.Xiaomi.QR()
	if !ok {
		writeError(w, http.StatusNotFound, "no_qr", "没有进行中的扫码登录")
		return
	}
	writeJSON(w, http.StatusOK, st)
}

func (s *Server) qrCancel(w http.ResponseWriter, _ *http.Request) {
	s.Xiaomi.CancelQR()
	w.WriteHeader(http.StatusNoContent)
}

func (s *Server) qrImage(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Cache-Control", "no-store")
	w.Header().Set("X-Content-Type-Options", "nosniff")
	ctx, cancel := context.WithTimeout(r.Context(), 8*time.Second)
	defer cancel()
	q := r.URL.Query()
	image, ct, err := s.Xiaomi.QRImage(ctx, q.Get("id"), q.Get("backup") == "1")
	if err != nil {
		xiaomiError(w, err)
		return
	}
	w.Header().Set("Content-Type", ct)
	w.Write(image)
}

// --- devices ---

func (s *Server) devices(w http.ResponseWriter, r *http.Request) {
	if p, ok := principalFromContext(r.Context()); ok && p.IsLocalPlayer() {
		writeJSON(w, http.StatusOK, map[string]any{"devices": []any{}, "takeover_supported": false})
		return
	}
	devs, err := s.Store.Devices(r.Context())
	if err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"devices": s.deviceViews(devs), "takeover_supported": len(s.Config.TakeoverSpeakers) > 0})
}

func (s *Server) devicesSync(w http.ResponseWriter, r *http.Request) {
	if !s.Xiaomi.Status().Linked {
		writeError(w, http.StatusConflict, "not_linked", "还没有关联小米账号")
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 60*time.Second)
	defer cancel()
	info := s.Xiaomi.Sync(ctx)
	devs, err := s.Store.Devices(r.Context())
	if err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"sync": info, "devices": s.deviceViews(devs), "takeover_supported": len(s.Config.TakeoverSpeakers) > 0})
}

func (s *Server) deviceUpdate(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Mode         string  `json:"mode"`
		Hush         *string `json:"hush"`
		MP3          *bool   `json:"mp3"`
		CoverAudioID *string `json:"cover_audio_id"`
		RoutePin     *string `json:"route_pin"`
	}
	if !readJSON(w, r, &req) {
		return
	}
	if req.Hush != nil {
		s.deviceHush(w, r, *req.Hush)
		return
	}
	if req.MP3 != nil {
		s.deviceMP3(w, r, *req.MP3)
		return
	}
	if req.CoverAudioID != nil {
		s.deviceCoverAudioID(w, r, *req.CoverAudioID)
		return
	}
	if req.RoutePin != nil {
		s.deviceRoutePin(w, r, *req.RoutePin)
		return
	}
	switch req.Mode {
	case store.ModeOff, store.ModeObserve:
	case store.ModeTakeover:
		d, err := s.Store.Device(r.Context(), r.PathValue("id"))
		if err == nil && !s.takeoverAllowed(d) {
			writeError(w, http.StatusConflict, "takeover_unavailable", "这台音箱还没开放接管：先在 config.yaml 的 takeover_speakers 里加上它的名字")
			return
		}
	default:
		writeError(w, http.StatusBadRequest, "bad_mode", "mode 只能是 off、observe 或 takeover")
		return
	}
	d, err := s.Store.SetDeviceMode(r.Context(), r.PathValue("id"), req.Mode)
	if errors.Is(err, store.ErrNotFound) {
		writeError(w, http.StatusNotFound, "no_device", "没有这台音箱")
		return
	}
	if err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	s.Log.Info("音箱　改了模式", "音箱", d.Name, "模式", d.Mode)
	writeJSON(w, http.StatusOK, s.deviceView(d))
}

type deviceView struct {
	store.Device
	TakeoverAllowed bool `json:"takeover_allowed"`
	CanWake         bool `json:"can_wake"`
	CanHush         bool `json:"can_hush"`
	// CanMP3 is whether ffmpeg is there for the lossless-to-MP3 switch; ServerMP3 whether a
	// library server (飞牛音乐, Navidrome, Jellyfin, Emby) is, which converts its own songs without it.
	CanMP3        bool          `json:"can_mp3"`
	ServerMP3     bool          `json:"server_mp3"`
	UsesMusicAPI  bool          `json:"uses_music_api"`
	HasBothRoutes bool          `json:"has_both_routes,omitempty"`
	Notes         []xiaomi.Note `json:"notes"`
}

func (s *Server) deviceView(d store.Device) deviceView {
	d.Hush = firstNonEmpty(takeover.HushStyle(d.Hush, d.Hardware, d.MiotDID), takeover.HushChosenNormal)
	notes := xiaomi.Notes(d.Hardware)
	if notes == nil {
		notes = []xiaomi.Note{}
	}
	d.MP3 = xiaomi.WantsMP3(d.Hardware, d.MP3, d.MP3Off) // what is done, chosen or not
	hasBoth := s.Stream != nil && s.Stream.HasBothBases()
	return deviceView{d, s.takeoverAllowed(d), xiaomi.CanWake(d.Hardware, d.MiotDID), xiaomi.CanHush(d.Hardware, d.MiotDID), s.Stream != nil && s.Stream.FFmpeg(), s.serverMP3(), xiaomi.UsesMusicAPI(d.Hardware), hasBoth, notes}
}

func (s *Server) deviceRoutePin(w http.ResponseWriter, r *http.Request, raw string) {
	pin := strings.TrimSpace(raw)
	if pin != store.RouteAuto && pin != store.RouteHome && pin != store.RouteAway {
		writeError(w, http.StatusBadRequest, "bad_route_pin", "取歌线路只能是自动、在家或在外")
		return
	}
	id := r.PathValue("id")
	if _, err := s.Store.Device(r.Context(), id); errors.Is(err, store.ErrNotFound) {
		writeError(w, http.StatusNotFound, "no_device", "没有这台音箱")
		return
	} else if err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	if err := s.Store.SetDeviceRoutePin(r.Context(), id, pin); err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	d, err := s.Store.Device(r.Context(), id)
	if err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	s.Log.Info("音箱　改了取歌线路", "音箱", d.Name, "线路", firstNonEmpty(pin, "auto"))
	writeJSON(w, http.StatusOK, s.deviceView(d))
}

func (s *Server) deviceCoverAudioID(w http.ResponseWriter, r *http.Request, raw string) {
	id := strings.TrimSpace(raw)
	if len(id) > 32 {
		writeError(w, http.StatusBadRequest, "bad_cover_audio_id", "默认封面编号不能超过 32 位")
		return
	}
	for _, ch := range id {
		if ch < '0' || ch > '9' {
			writeError(w, http.StatusBadRequest, "bad_cover_audio_id", "默认封面编号只能填写纯数字（留空恢复默认）")
			return
		}
	}
	devID := r.PathValue("id")
	if _, err := s.Store.Device(r.Context(), devID); errors.Is(err, store.ErrNotFound) {
		writeError(w, http.StatusNotFound, "no_device", "没有这台音箱")
		return
	} else if err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	if err := s.Store.SetDeviceCoverAudioID(r.Context(), devID, id); err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	d, err := s.Store.Device(r.Context(), devID)
	if err != nil {
		writeError(w, http.StatusInternalServerError, "internal", err.Error())
		return
	}
	s.Log.Info("音箱　更新带屏默认封面", "音箱", d.Name, "自定义", id != "")
	writeJSON(w, http.StatusOK, s.deviceView(d))
}

// serverMP3 is whether a library server is linked and answering: 飞牛音乐, Navidrome, Jellyfin
// and Emby each convert their own songs to MP3, ffmpeg or not.
func (s *Server) serverMP3() bool {
	if s.Library == nil {
		return false
	}
	for _, srv := range s.Library.Servers {
		if srv.Ready() {
			return true
		}
	}
	return false
}

// canMP3 is whether some song here can be made MP3: ffmpeg converts any, a server its own.
func (s *Server) canMP3() bool { return (s.Stream != nil && s.Stream.FFmpeg()) || s.serverMP3() }

func (s *Server) takeoverAllowed(d store.Device) bool {
	return s.Config.TakeoverAllowed(firstNonEmpty(d.Alias, d.Name))
}

func (s *Server) deviceViews(devs []store.Device) []deviceView {
	out := []deviceView{}
	for _, d := range devs {
		out = append(out, s.deviceView(d))
	}
	return out
}

// --- middleware ---

// csrf requires a custom header on state-changing requests. Browsers cannot add it to a
// cross-site form post, and cross-origin fetches with it need a preflight we never grant.
func (s *Server) csrf(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Method != http.MethodGet && r.Method != http.MethodHead && r.Header.Get(csrfHeader) != csrfValue {
			writeError(w, http.StatusForbidden, "csrf", "missing "+csrfHeader+" header")
			return
		}
		next.ServeHTTP(w, r)
	})
}

func (s *Server) auth(next http.Handler) http.Handler {
	return s.requireRole(RouteMember, next)
}

func securityHeaders(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		h := w.Header()
		h.Set("X-Content-Type-Options", "nosniff")
		h.Set("X-Frame-Options", "DENY")
		h.Set("Referrer-Policy", "no-referrer")
		h.Set("Content-Security-Policy", "default-src 'self'; img-src 'self' data:; style-src 'self' 'unsafe-inline'; frame-ancestors 'none'; base-uri 'none'")
		next.ServeHTTP(w, r)
	})
}

type statusRecorder struct {
	http.ResponseWriter
	code int
}

func (r *statusRecorder) Unwrap() http.ResponseWriter { return r.ResponseWriter }

func (r *statusRecorder) WriteHeader(code int) { r.code = code; r.ResponseWriter.WriteHeader(code) }

func (s *Server) logRequests(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		start := time.Now()
		rec := &statusRecorder{ResponseWriter: w, code: http.StatusOK}
		next.ServeHTTP(rec, r)
		if strings.HasPrefix(r.URL.Path, "/healthz/") || !strings.HasPrefix(r.URL.Path, "/api/") && rec.code < 400 {
			return
		}
		// Reading pages is no event; changes and refusals are.
		level := slog.LevelInfo
		// The login page asks whether a QR login is going on; most of the time none is.
		asked := rec.code == http.StatusNotFound && r.Method == http.MethodGet && r.URL.Path == "/api/xiaomi/qr"
		if rec.code >= 400 && rec.code != http.StatusUnauthorized && !asked {
			level = slog.LevelWarn
		} else if r.Method == http.MethodGet {
			level = slog.LevelDebug
		}
		s.Log.Log(r.Context(), level, "网页　"+r.Method+" "+r.URL.Path, "状态", rec.code, "用时ms", time.Since(start).Milliseconds())
	})
}

func readJSON(w http.ResponseWriter, r *http.Request, v any) bool {
	return readJSONLimit(w, r, v, 16<<10)
}

func readJSONLimit(w http.ResponseWriter, r *http.Request, v any, limit int64) bool {
	dec := json.NewDecoder(http.MaxBytesReader(w, r.Body, limit))
	dec.DisallowUnknownFields()
	if err := dec.Decode(v); err != nil {
		logErr("请求格式不对", r.URL.Path, err)
		writeError(w, http.StatusBadRequest, "bad_json", "请求格式不对，刷新页面再试")
		return false
	}
	return true
}

// errLog 记下接口里的原始错误；用户只看到一句能看懂的话。
var errLog atomic.Pointer[slog.Logger]

func logErr(msg, where string, err any) {
	if l := errLog.Load(); l != nil {
		l.Warn(msg, "位置", where, "细节", err)
	}
}

// writeError 返回错误。服务端内部错误的原文只进日志，不直接给用户看。
func writeError(w http.ResponseWriter, code int, kind, msg string) {
	if kind == "internal" && code >= 500 {
		logErr("内部错误", "", msg)
		msg = "TrackFerry 出了点问题，再试一次；还不行就看看日志"
	}
	writeJSON(w, code, map[string]string{"error": kind, "message": msg})
}

func writeJSON(w http.ResponseWriter, code int, v any) {
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.Header().Set("Cache-Control", "no-store")
	w.WriteHeader(code)
	enc := json.NewEncoder(w)
	enc.SetIndent("", "  ")
	enc.Encode(v)
}
