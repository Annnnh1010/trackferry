// Command card draws funding/progress.svg, the progress card the README shows, from
// funding/progress.json. Day to day the numbers are edited by hand at the top of the
// SVG; run this again only when the goals change:
//
//	go run ./funding/card
package main

import (
	_ "embed"
	"encoding/base64"
	"fmt"
	"html"
	"log"
	"math"
	"os"
	"strconv"
	"strings"

	"trackferry/funding"
)

//go:embed fish.webp
var fish []byte

const (
	w, h       = 1200, 480
	left, span = 64.0, 1072.0 // the river, from x=left, span wide
	surface    = 366.0        // the water line
)

func main() {
	in, out := "funding/progress.json", "funding/progress.svg"
	if len(os.Args) == 3 {
		in, out = os.Args[1], os.Args[2]
	}
	b, err := os.ReadFile(in)
	if err != nil {
		log.Fatal(err)
	}
	p, err := funding.Parse(b)
	if err != nil {
		log.Fatal(err)
	}
	if err := os.WriteFile(out, []byte(draw(p)), 0o644); err != nil {
		log.Fatal(err)
	}
}

// yuan writes an amount with fen only when there are any: ¥500, ¥68.88.
func yuan(v float64) string {
	fen := int64(math.Round(v * 100))
	s := fmt.Sprint(fen / 100)
	for i := len(s) - 3; i > 0; i -= 3 {
		s = s[:i] + "," + s[i:]
	}
	if fen%100 != 0 {
		s += fmt.Sprintf(".%02d", fen%100)
	}
	return "¥" + s
}

func esc(s string) string { return html.EscapeString(s) }

// wave is a strip 2w wide, so sliding it by w loops without a seam.
func wave(y, amp float64, n int) string {
	step := float64(w*2) / float64(n*2)
	var d strings.Builder
	fmt.Fprintf(&d, "M0 %.1f", y)
	for i := 0; i < n*2; i++ {
		a := -amp
		if i%2 == 1 {
			a = amp
		}
		fmt.Fprintf(&d, " q %.1f %.1f %.1f 0", step/2, a, step)
	}
	fmt.Fprintf(&d, " V%d H0 Z", h)
	return d.String()
}

// draw writes the card. Everything that changes day to day sits in one short block at
// the top of the file, so it can be edited by hand on GitHub next to progress.json;
// the rest (where the fish is, which dock is lit, which goal is next) follows from
// --raised in CSS, so nothing else needs touching until the goals change.
func draw(p funding.Progress) string {
	top := p.Goals[len(p.Goals)-1].At
	var s strings.Builder
	f := func(format string, a ...any) { fmt.Fprintf(&s, format, a...) }

	f(`<svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" viewBox="0 0 %d %d" width="%d" height="%d" role="img" aria-label="TrackFerry 下一程：原生客户端的赞赏进度">
`, w, h, w, h)
	f(`<!-- ===== 每天改这里，和 funding/progress.json 一起改；下面的都不用动 ===== -->
<style>svg{--raised:%s}</style>
<defs>
<text id="raised">%s</text>
<text id="backers">%s</text>
<text id="updated">%s</text>
</defs>
<!-- ===== 改到这里为止 ===== -->
`, plain(p.Raised), yuan(p.Raised), esc(backers(p.Backers)), esc(updated(p.Updated)))

	f(`<style>
svg{font-family:'PingFang SC','HarmonyOS Sans SC','Microsoft YaHei','Noto Sans SC','Noto Sans CJK SC',sans-serif;--f:min(max(var(--raised),0) / %s,1)}
.num{font-family:'SF Pro Display','Segoe UI','Helvetica Neue',Arial,'PingFang SC',sans-serif}
.at{transform:translateX(calc(max(var(--f),.03) * %.0fpx))}
.route{transform-origin:%.0fpx 0;transform:scaleX(var(--f))}
.draw{transform-origin:%.0fpx 0;animation:draw 1.8s cubic-bezier(.16,1,.3,1) both}@keyframes draw{from{transform:scaleX(0)}}
.slide{animation:slide 14s linear infinite}.slide2{animation:slide 9s linear infinite reverse}
@keyframes slide{to{transform:translateX(-%dpx)}}
.bob{animation:bob 3.2s ease-in-out infinite;transform-box:fill-box;transform-origin:center}
@keyframes bob{50%%{transform:translateY(-6px) rotate(5deg)}}
.ring{animation:ring 2.6s ease-out infinite;transform-box:fill-box;transform-origin:center;opacity:0}.ring2{animation-delay:1.3s}
@keyframes ring{0%%{transform:scale(.3);opacity:.9}100%%{transform:scale(2.2);opacity:0}}
.beacon{animation:beacon 2.8s ease-in-out infinite}@keyframes beacon{50%%{opacity:.35}}
.spark{animation:spark 3.6s ease-out infinite;opacity:0}@keyframes spark{10%%{opacity:.9}100%%{opacity:0;transform:translateY(-60px)}}
`, plain(top), span, left, left, w)
	// Which goal is reached, which is next: opacity snaps between 0 and 1 around each amount.
	prev := ""
	for i, g := range p.Goals {
		at := plain(g.At)
		f(".got%d{opacity:clamp(0,calc((var(--raised) - %s) * 1000 + 1),1)}\n", i, at)
		if prev == "" {
			f(".next%d{opacity:clamp(0,calc((%s - var(--raised)) * 1000),1)}\n", i, at)
		} else {
			f(".next%d{opacity:min(clamp(0,calc((var(--raised) - %s) * 1000 + 1),1),clamp(0,calc((%s - var(--raised)) * 1000),1))}\n", i, prev, at)
		}
		prev = at
	}
	f(`@media (prefers-reduced-motion:reduce){.slide,.slide2,.bob,.ring,.beacon,.spark,.draw{animation:none}.ring,.spark{display:none}}
</style>
`)
	f(`<defs>
<clipPath id="card"><rect width="%d" height="%d" rx="28"/></clipPath>
<radialGradient id="g1" cx="1" cy="0" r=".8"><stop offset="0" stop-color="#8fd3d6" stop-opacity=".16"/><stop offset="1" stop-color="#8fd3d6" stop-opacity="0"/></radialGradient>
<radialGradient id="g2" cx="0" cy="1" r=".7"><stop offset="0" stop-color="#f4c95d" stop-opacity=".13"/><stop offset="1" stop-color="#f4c95d" stop-opacity="0"/></radialGradient>
<linearGradient id="num" x1="0" y1="0" x2="0" y2="1"><stop offset=".1" stop-color="#fff"/><stop offset="1.2" stop-color="#f4c95d"/></linearGradient>
<linearGradient id="gold" x1="0" x2="1"><stop offset="0" stop-color="#8fd3d6"/><stop offset=".7" stop-color="#ffe7a6"/><stop offset="1" stop-color="#fff"/></linearGradient>
<linearGradient id="sea" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="#8fd3d6" stop-opacity=".07"/><stop offset="1" stop-color="#060c10" stop-opacity=".6"/></linearGradient>
<radialGradient id="glow" cx=".5" cy=".5" r=".5"><stop offset="0" stop-color="#ffde8c" stop-opacity=".55"/><stop offset="1" stop-color="#ffde8c" stop-opacity="0"/></radialGradient>
<linearGradient id="trail" x1="0" x2="1"><stop offset="0" stop-color="#f4c95d" stop-opacity="0"/><stop offset="1" stop-color="#f4c95d" stop-opacity=".22"/></linearGradient>
<linearGradient id="cta" x1="0" y1="0" x2="1" y2="1"><stop offset="0" stop-color="#ffe7a6"/><stop offset=".55" stop-color="#f4c95d"/><stop offset="1" stop-color="#e8a94a"/></linearGradient>
<filter id="soft" x="-50%%" y="-50%%" width="200%%" height="200%%"><feGaussianBlur stdDeviation="6"/></filter>
</defs>
`, w, h)
	f(`<g clip-path="url(#card)"><rect width="%d" height="%d" fill="#0b1215"/><rect width="%d" height="%d" fill="url(#g1)"/><rect width="%d" height="%d" fill="url(#g2)"/>`, w, h, w, h, w, h)
	f(`<rect x=".5" y=".5" width="%d" height="%d" rx="27.5" fill="none" stroke="#f6f3ec" stroke-opacity=".14"/>`, w-1, h-1)

	// Words.
	f(`<path d="M64 62h22" stroke="#f4c95d" stroke-width="2"/><text x="96" y="67" fill="#f4c95d" font-size="16" letter-spacing="3">下一程 · 原生客户端</text>`)
	f(`<use href="#updated" xlink:href="#updated" x="%d" y="67" text-anchor="end" fill="#f6f3ec" fill-opacity=".42" font-size="15"/>`, w-64)
	f(`<text x="64" y="122" fill="#f6f3ec" font-size="38" font-weight="700">安卓和 Windows 已经上船，下一站 iOS 与 Mac。</text>`)
	f(`<text x="64" y="162" fill="#f6f3ec" fill-opacity=".62" font-size="18">第一档攒满了，两个原生端已经做出来，正在公测。iOS 和 Mac 接着按赞赏开工。</text>`)
	f(`<use class="num" href="#raised" xlink:href="#raised" x="60" y="252" fill="url(#num)" font-size="84" font-weight="800" letter-spacing="-2"/>`)
	f(`<use href="#backers" xlink:href="#backers" x="64" y="290" fill="#f6f3ec" fill-opacity=".55" font-size="18"/>`)
	for i, g := range p.Goals {
		f(`<g class="next%d" text-anchor="end"><text x="%d" y="200" fill="#f6f3ec" fill-opacity=".5" font-size="17">下一档 · %s</text><text class="num" x="%d" y="252" fill="#f4c95d" font-size="50" font-weight="800">%s</text></g>`, i, w-64, esc(g.Title), w-64, yuan(g.At))
	}
	f(`<g class="got%d"><text x="%d" y="250" text-anchor="end" fill="#9fe0b4" font-size="34" font-weight="700">全部解锁，开工！</text></g>`, len(p.Goals)-1, w-64)

	// The river.
	f(`<rect x="0" y="%.0f" width="%d" height="%.0f" fill="url(#sea)"/>`, surface-10, w, float64(h)-surface+10)
	f(`<g class="slide"><path d="%s" fill="#8fd3d6" fill-opacity=".09"/></g>`, wave(surface-6, 9, 9))
	f(`<g class="slide2"><path d="%s" fill="none" stroke="#f6f3ec" stroke-opacity=".2" stroke-width="1.4"/></g>`, wave(surface, 6, 6))
	f(`<path d="M%.0f %.0fH%.0f" stroke="#f6f3ec" stroke-opacity=".28" stroke-width="3" stroke-dasharray="6 7"/>`, left, surface, left+span)
	f(`<g class="draw"><g class="route"><rect x="%.0f" y="%.0f" width="%.0f" height="90" fill="url(#trail)"/><rect x="%.0f" y="%.0f" width="%.0f" height="4" rx="2" fill="url(#gold)"/><rect x="%.0f" y="%.0f" width="%.0f" height="4" rx="2" fill="#ffd36b" opacity=".7" filter="url(#soft)"/></g></g>`,
		left, surface-14, span, left, surface-2, span, left, surface-2, span)

	// Docks.
	for i, g := range p.Goals {
		gx := left + g.At/top*span
		anchor, bx := "middle", gx-24
		if i == len(p.Goals)-1 {
			anchor, bx = "end", gx-48
		}
		cx := bx + 24
		f(`<path d="M%.0f 336V%.0f" stroke="#f6f3ec" stroke-opacity=".25"/>`, cx, surface+40)
		f(`<g class="next%d"><rect class="beacon" x="%.0f" y="278" width="64" height="64" rx="20" fill="#f4c95d" fill-opacity=".12"/></g>`, i, bx-8)
		f(`<rect x="%.0f" y="286" width="48" height="48" rx="14" fill="#1a1c17" stroke="#f6f3ec" stroke-opacity=".2"/>`, bx)
		f(`<rect class="next%d" x="%.0f" y="286" width="48" height="48" rx="14" fill="none" stroke="#f4c95d" stroke-opacity=".75"/>`, i, bx)
		if i%2 == 0 { // desktop and phone
			f(`<g fill="none" stroke="#f6f3ec" stroke-opacity=".85" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" transform="translate(%.0f 298)"><rect x="0" y="2" width="15" height="11" rx="1.6"/><path d="M4 17h7"/><rect x="15" y="6" width="7" height="14" rx="1.6"/></g>`, cx-11)
		} else { // phone and laptop
			f(`<g fill="none" stroke="#f6f3ec" stroke-opacity=".85" stroke-width="1.8" stroke-linecap="round" transform="translate(%.0f 298)"><rect x="0" y="-1" width="12" height="24" rx="3"/><path d="M4 2h4M5 19.5h2"/></g>`, cx-6)
		}
		f(`<g class="got%d"><rect x="%.0f" y="286" width="48" height="48" rx="14" fill="url(#cta)"/><path d="M%.0f 310l6 6 12-12" fill="none" stroke="#1b1404" stroke-width="2.6" stroke-linecap="round" stroke-linejoin="round"/></g>`, i, bx, cx-9)
		f(`<text class="num" x="%.0f" y="%.0f" text-anchor="%s" fill="#f6f3ec" font-size="22" font-weight="800">%s</text>`, gx, surface+66, anchor, yuan(g.At))
		f(`<text x="%.0f" y="%.0f" text-anchor="%s" fill="#f6f3ec" fill-opacity=".65" font-size="17">%s</text>`, gx, surface+92, anchor, esc(g.Title))
	}

	// The fish and its light, moved along by --raised.
	f(`<g class="at">`)
	f(`<ellipse cx="%.0f" cy="%.0f" rx="70" ry="60" fill="url(#glow)"/>`, left, surface)
	f(`<rect x="%.0f" y="%.0f" width="2" height="%.0f" fill="#fff6d8" opacity=".85"/><rect x="%.0f" y="%.0f" width="8" height="%.0f" fill="#ffd36b" opacity=".5" filter="url(#soft)"/>`, left-1, surface, float64(h)-surface, left-4, surface, float64(h)-surface)
	for i := 0; i < 6; i++ {
		f(`<circle class="spark" style="animation-delay:-%.2fs" cx="%.0f" cy="%.0f" r="1.8" fill="#ffe7a6"/>`, float64(i)*.6, left-8-float64(i%3)*10, float64(h)-14-float64(i)*4)
	}
	f(`<ellipse class="ring" cx="%.0f" cy="%.0f" rx="28" ry="7" fill="none" stroke="#ffe7a6" stroke-width="1.5"/><ellipse class="ring ring2" cx="%.0f" cy="%.0f" rx="28" ry="7" fill="none" stroke="#ffe7a6" stroke-width="1.5"/>`, left-10, surface, left-10, surface)
	b64 := base64.StdEncoding.EncodeToString(fish)
	f(`<g class="bob"><image href="data:image/webp;base64,%s" xlink:href="data:image/webp;base64,%s" x="0" y="%.0f" width="72" height="72" transform="translate(%.0f 0) scale(-1 1)"/></g>`, b64, b64, surface-64, left+26)
	f(`</g>`)
	f(`</g></svg>
`)
	return s.String()
}

// plain writes a number the way CSS wants it: no grouping, no trailing zeros.
func plain(v float64) string { return strconv.FormatFloat(v, 'f', -1, 64) }

func backers(n int) string {
	if n <= 0 {
		return "已经攒下"
	}
	return fmt.Sprintf("已经攒下，来自 %d 位朋友", n)
}

func updated(d string) string {
	if d == "" {
		return "作者每天更新"
	}
	return "作者每天更新 · 最近 " + d
}
