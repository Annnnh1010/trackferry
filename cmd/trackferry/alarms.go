package main

import (
	"context"
	"errors"
	"log/slog"
	"math/rand/v2"
	"path/filepath"
	"strings"
	"time"

	"trackferry/internal/alarm"
	"trackferry/internal/library"
	"trackferry/internal/lists"
	"trackferry/internal/live"
	"trackferry/internal/routing"
	"trackferry/internal/store"
	"trackferry/internal/stream"
	"trackferry/internal/takeover"
	"trackferry/internal/xiaomi"
)

func setupAlarms(
	ctx context.Context,
	dataDir string,
	holidayURL string,
	st *store.Store,
	xm *xiaomi.Manager,
	engine *takeover.Engine,
	dispatcher *takeover.Dispatcher,
	router *routing.Router,
	lib *library.Library,
	shelf *lists.Service,
	streams *stream.Server,
	hub *live.Hub,
	log *slog.Logger,
) *alarm.Service {
	cal := alarm.NewCalendar(filepath.Join(dataDir, "holidays"))
	if holidayURL != "" {
		cal.Sources = append([]string{holidayURL}, cal.Sources...)
	}
	go cal.Run(ctx, log)
	svc := alarm.NewService(st, cal, log)
	svc.IsPlaying = engine.Playing
	svc.GetVolume = func(ctx context.Context, deviceID string) (int, error) {
		p, err := xm.PlayStatus(ctx, deviceID)
		if err != nil {
			return -1, err
		}
		return p.Volume, nil
	}
	svc.SetVolume = xm.SetVolume
	svc.StopDevice = func(ctx context.Context, deviceID string) {
		engine.Release(deviceID)
		_ = xm.PlayerOp(ctx, deviceID, "stop")
	}
	svc.Play = func(ctx context.Context, a store.Alarm, d store.Device, round int, maxDur time.Duration, onEnd func(takeover.End)) (string, error) {
		rt, err := resolveAlarmRoute(ctx, a, round, router, lib, shelf)
		var track takeover.Track
		var song *store.Song
		var tr *live.Trace

		devLabel := d.Name
		if d.Alias != "" {
			devLabel = d.Alias
		}

		if err == nil && rt != nil {
			tr = hub.Begin(live.Flow{Kind: "alarm", DeviceID: d.DeviceID, Device: devLabel, Said: "闹钟：" + a.Name})
			t, ok, terr := dispatcher.TrackOf(d.DeviceID, rt, tr)
			if terr == nil && ok {
				track = t
				song = songFromRoute(rt)
			} else if terr != nil {
				err = terr
			} else {
				err = errors.New("未找到可播放音源")
			}
		}

		// 若配置音源失败且开启了兜底，依次尝试曲库随机一首或内置触屏兼容提示音
		if err != nil && a.FallbackTone {
			if lib != nil && router != nil && lib.Size() > 0 {
				if m, n := lib.Random(); n > 0 && m.ID > 0 {
					if fallbackRT, ok := router.Next(m.ID, "闹钟兜底"); ok {
						tr = hub.Begin(live.Flow{Kind: "alarm", DeviceID: d.DeviceID, Device: devLabel, Said: "闹钟兜底：" + a.Name})
						if t, ok2, terr := dispatcher.TrackOf(d.DeviceID, fallbackRT, tr); terr == nil && ok2 {
							track = t
							song = songFromRoute(fallbackRT)
							err = nil
						}
					}
				}
			}
			if err != nil && streams != nil {
				if h, terr := streams.ToneFor(xiaomi.WantsMP3(d.Hardware, d.MP3, d.MP3Off)); terr == nil {
					tr = hub.Begin(live.Flow{Kind: "alarm", DeviceID: d.DeviceID, Device: devLabel, Said: "闹钟提示音：" + a.Name})
					takeover.Follow(h, tr)
					track = takeover.Track{
						URL: h.URL, Label: h.Label, Fetched: h.Fetched(), Restarted: h.Restarted(),
						Duration: h.Duration, Length: h.Duration, Lost: h.Lost,
					}
					takeover.ApplyTrackRoute(&track, h, d, streams)
					err = nil
				}
			}
		}
		if err != nil {
			return "", err
		}

		if maxDur > 0 && (track.Duration == 0 || maxDur < track.Duration) {
			track.Duration = maxDur
		}

		// 显式清空原有连播队列，避免闹钟结束后误接随机音乐
		dispatcher.Drop(d.DeviceID)
		_, err = engine.Start(ctx, takeover.Request{
			DeviceID: d.DeviceID,
			Hardware: d.Hardware,
			Kind:     "alarm",
			AudioID:  d.CoverAudioID,
			Track:    track,
			Song:     song,
			Trace:    tr,
			Ended:    onEnd,
		})
		if err != nil {
			return "", err
		}
		return track.Label, nil
	}
	go svc.Run(ctx)
	return svc
}

func resolveAlarmRoute(ctx context.Context, a store.Alarm, round int, router *routing.Router, lib *library.Library, shelf *lists.Service) (*routing.Route, error) {
	ref := alarm.ParseSourceRef(a.SourceRef)
	pickIndex := func(n int) int {
		if n <= 1 {
			return 0
		}
		if a.Shuffle {
			return rand.IntN(n)
		}
		if round <= 1 {
			return 0
		}
		return (round - 1) % n
	}
	switch a.SourceKind {
	case "track":
		if router == nil || ref.TrackID <= 0 {
			return nil, errors.New("曲库未就绪或未选定曲目")
		}
		rt, ok := router.Next(ref.TrackID, "闹钟")
		if !ok {
			return nil, errors.New("曲库里找不到这首歌")
		}
		return rt, nil

	case "online":
		// 完整支持 Subsonic 单曲（source="subsonic-<id>"）与其他在线单曲
		if router == nil || router.Online == nil {
			return nil, errors.New("在线音源未启用")
		}
		if ref.Key != "" {
			f, err := router.TakeOnline(ctx, ref.Key, ref.Title, ref.Artist)
			if err == nil {
				return routing.FromOnline(f), nil
			}
		}
		if strings.TrimSpace(ref.Title) != "" {
			f, err := router.TakeOnline(ctx, "", ref.Title, ref.Artist)
			if err == nil {
				return routing.FromOnline(f), nil
			}
			return nil, err
		}
		return nil, errors.New("闹钟在线曲目信息不完整")

	case "favorites":
		if shelf != nil {
			if items, err := shelf.Favorites(ctx); err == nil && len(items) > 0 {
				pick := items[pickIndex(len(items))]
				return routeFromListEntry(ctx, pick, router)
			}
		}
		if lib != nil && router != nil && lib.Size() > 0 {
			if m, n := lib.Random(); n > 0 && m.ID > 0 {
				if rt, ok := router.Next(m.ID, "闹钟"); ok {
					return rt, nil
				}
			}
		}
		return nil, errors.New("收藏为空且曲库无可用曲目")

	case "list":
		if shelf == nil || ref.ListID == "" {
			return nil, errors.New("未选择歌单")
		}
		_, entries, err := shelf.Playlist(ctx, ref.ListID)
		if err != nil || len(entries) == 0 {
			return nil, errors.New("歌单为空或读取失败")
		}
		pick := entries[pickIndex(len(entries))]
		return routeFromListEntry(ctx, pick, router)

	case "chart":
		if shelf == nil {
			return nil, errors.New("榜单服务未就绪")
		}
		_, entries, err := shelf.Chart(ctx, ref.Platform, ref.ChartKey)
		if err != nil || len(entries) == 0 {
			return nil, errors.New("读取榜单失败或榜单为空")
		}
		pick := entries[pickIndex(len(entries))]
		return routeFromListEntry(ctx, pick, router)
	}
	return nil, errors.New("不支持的闹钟音源类型")
}

func routeFromListEntry(ctx context.Context, it lists.Entry, router *routing.Router) (*routing.Route, error) {
	if it.Track != nil && router != nil {
		if rt, ok := router.Next(it.Track.ID, "闹钟"); ok {
			return rt, nil
		}
	}
	if router != nil && router.Online != nil {
		// 支持歌单内嵌的 Subsonic / 在线曲目引用
		if it.Key != "" {
			if f, err := router.TakeOnline(ctx, it.Key, it.Title, it.Artist); err == nil {
				return routing.FromOnline(f), nil
			}
		}
		if it.Title != "" {
			if f, err := router.TakeOnline(ctx, "", it.Title, it.Artist); err == nil {
				return routing.FromOnline(f), nil
			}
		}
	}
	return nil, errors.New("无法解析歌单曲目：" + it.Title)
}

func songFromRoute(rt *routing.Route) *store.Song {
	if rt == nil {
		return nil
	}
	if m := rt.Match(); m != nil {
		return &store.Song{TrackID: m.ID, Title: m.Title, Artist: m.Artist, Album: m.Album, Cover: m.Cover, DurationMS: m.DurationMS}
	}
	if f := rt.Found(); f != nil {
		c := f.Candidate
		return &store.Song{
			Title: c.Title, Artist: c.Artist, Album: c.Album, Cover: c.Cover,
			DurationMS: c.DurationMS, Source: c.Source, Origin: c.Origin, Online: c.Source + ":" + c.ID,
		}
	}
	return nil
}
