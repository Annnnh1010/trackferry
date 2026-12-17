package takeover

import (
	"context"

	"trackferry/internal/store"
	"trackferry/internal/stream"
)

// ResolveSpeakerRoute 根据音箱固定设置与历史学习结果，决定本次优先和备选的取歌线路。
// 单地址时返回空 route 与空 altBase，不产生任何额外探测行为。
func ResolveSpeakerRoute(dev store.Device, streams *stream.Server) (route, primaryBase, altRoute, altBase string) {
	if streams == nil {
		return "", "", "", ""
	}
	if !streams.HasBothBases() {
		return "", streams.Base(), "", ""
	}
	switch dev.RoutePin {
	case store.RouteHome:
		return store.RouteHome, streams.HomeBase(), "", ""
	case store.RouteAway:
		return store.RouteAway, streams.AwayBase(), "", ""
	}
	// 默认自动：优先用记住的线路，没记住时从在家地址开始，另一条作为约 3 秒未取流时的切换备选。
	primary := dev.RouteLearned
	if primary != store.RouteHome && primary != store.RouteAway {
		primary = store.RouteHome
	}
	alt := store.RouteAway
	if primary == store.RouteAway {
		alt = store.RouteHome
	}
	return primary, streams.BaseFor(primary), alt, streams.BaseFor(alt)
}

// ApplyTrackRoute 用音箱对应的主/备线路填充 Track 的取流地址。
func ApplyTrackRoute(t *Track, h *stream.Handle, dev store.Device, streams *stream.Server) {
	if t == nil || h == nil || streams == nil {
		return
	}
	route, primaryBase, altRoute, altBase := ResolveSpeakerRoute(dev, streams)
	if primaryBase != "" {
		t.URL = h.URLWithBase(primaryBase)
	}
	t.Route = route
	if altBase != "" && altBase != primaryBase {
		t.AltURL = h.URLWithBase(altBase)
		t.AltRoute = altRoute
	} else {
		t.AltURL = ""
		t.AltRoute = ""
	}
}

// startWith 让曲目先放 next 这一段；两条线路的地址一起换，换线路时不会回到整首的开头。
func (t *Track) startWith(next Track) {
	t.URL, t.Fetched, t.Restarted, t.Lost = next.URL, next.Fetched, next.Restarted, next.Lost
	t.Route, t.AltURL, t.AltRoute = next.Route, next.AltURL, next.AltRoute
}

// via 把地址换成 route 这条线路的；没有这条线路时不变。
func (t Track) via(route string) Track {
	if route != "" && t.AltURL != "" && t.AltRoute == route {
		t.URL, t.AltURL = t.AltURL, t.URL
		t.Route, t.AltRoute = t.AltRoute, t.Route
	}
	return t
}

// playingTrack 返回音箱真正在放的那条流和它的线路。另备了在外的流时，播完、重放和续播都要看被取走的那一条：
// 只有一条被取过就是它；都取过时，以最后推送的 lastURL 为准。
func playingTrack(main Track, alt *Track, lastURL, route string) (Track, string) {
	if alt == nil {
		return main, route
	}
	fetched := func(c <-chan struct{}) bool {
		select {
		case <-c:
			return true
		default:
			return false
		}
	}
	useAlt := fetched(alt.Fetched)
	if useAlt && fetched(main.Fetched) {
		useAlt = lastURL == alt.URL
	}
	if !useAlt {
		return main, main.Route
	}
	main.Fetched, main.Restarted, main.Release, main.Lost = alt.Fetched, alt.Restarted, alt.Release, alt.Lost
	main.MP3, main.Seekable = alt.MP3, alt.Seekable
	if alt.Resume != nil {
		main.Resume = alt.Resume
	}
	return main, alt.Route
}

// recordSpeakerRouteOutcome 按 7.1 节规则更新音箱记住的线路：
// - 直接首推成功：清零连续切换计数（偶然一次失败不会记错）；
// - 连续两次换到另一条线路才成功：记住那一条并清零计数；
// - 用户已手动固定线路时不修改学习结果。
func recordSpeakerRouteOutcome(ctx context.Context, st *store.Store, deviceID, usedRoute string, switched bool) {
	if st == nil || deviceID == "" || (usedRoute != store.RouteHome && usedRoute != store.RouteAway) {
		return
	}
	dev, err := st.Device(ctx, deviceID)
	if err != nil || dev.RoutePin != store.RouteAuto {
		return
	}
	if !switched {
		if dev.RouteStreak != 0 {
			_ = st.SetDeviceRouteLearned(ctx, deviceID, dev.RouteLearned, 0)
		}
		return
	}
	if dev.RouteLearned == usedRoute {
		if dev.RouteStreak != 0 {
			_ = st.SetDeviceRouteLearned(ctx, deviceID, usedRoute, 0)
		}
		return
	}
	nextStreak := dev.RouteStreak + 1
	if nextStreak >= 2 {
		_ = st.SetDeviceRouteLearned(ctx, deviceID, usedRoute, 0)
		return
	}
	_ = st.SetDeviceRouteLearned(ctx, deviceID, dev.RouteLearned, nextStreak)
}
