package library

import (
	"context"
	"slices"
	"strings"

	"trackferry/internal/names"
	"trackferry/internal/store"
)

// 点歌格式优先级设置项的键名。
const (
	SettingFormatMode  = "voice.format_mode"
	SettingFormatOrder = "voice.format_order"
)

// 点歌格式优先级的模式。
const (
	FormatModeMP3      = "mp3"
	FormatModeLossless = "lossless"
	FormatModeCustom   = "custom"
)

// 点歌格式分类。
const (
	FormatMP3      = "mp3"
	FormatLossless = "lossless"
	FormatAACOGG   = "aac_ogg"
	FormatHiRes    = "hires"
)

var (
	defaultMP3Order      = []string{FormatMP3, FormatLossless, FormatAACOGG, FormatHiRes}
	defaultLosslessOrder = []string{FormatLossless, FormatHiRes, FormatMP3, FormatAACOGG}
)

// FormatPrefs 是全家共用的语音/AI 点歌格式顺序偏好。
type FormatPrefs struct {
	Mode  string   `json:"mode"`
	Order []string `json:"order"`
}

// DefaultFormatPrefs 返回默认的 MP3 优先偏好。
func DefaultFormatPrefs() FormatPrefs {
	return FormatPrefs{
		Mode:  FormatModeMP3,
		Order: slices.Clone(defaultMP3Order),
	}
}

// MP3FormatPrefs 返回强制 MP3 优先的偏好（用于会自动转 MP3 的音箱）。
func MP3FormatPrefs() FormatPrefs {
	return DefaultFormatPrefs()
}

// ValidFormatMode 报告点歌格式模式是否合法。
func ValidFormatMode(mode string) bool {
	return mode == FormatModeMP3 || mode == FormatModeLossless || mode == FormatModeCustom
}

// ValidFormatOrder 报告自定义格式顺序是否为四类合法格式的完整排列。
func ValidFormatOrder(order []string) bool {
	if len(order) != len(defaultMP3Order) {
		return false
	}
	seen := make(map[string]bool, len(order))
	for _, item := range order {
		switch item {
		case FormatMP3, FormatLossless, FormatAACOGG, FormatHiRes:
			if seen[item] {
				return false
			}
			seen[item] = true
		default:
			return false
		}
	}
	return len(seen) == len(defaultMP3Order)
}

// ValidFormatOrderSetting 校验持久化的逗号分隔格式顺序字符串。
func ValidFormatOrderSetting(raw string) bool {
	if raw == "" {
		return true
	}
	return ValidFormatOrder(strings.Split(raw, ","))
}

// Normalize 规范化偏好，非法字段回落到默认值。
func (p FormatPrefs) Normalize() FormatPrefs {
	out := FormatPrefs{Mode: p.Mode}
	if !ValidFormatMode(out.Mode) {
		out.Mode = FormatModeMP3
	}
	if ValidFormatOrder(p.Order) {
		out.Order = slices.Clone(p.Order)
	} else {
		out.Order = slices.Clone(defaultMP3Order)
	}
	return out
}

// EffectiveOrder 返回当前模式下实际生效的四类格式顺序。
func (p FormatPrefs) EffectiveOrder() []string {
	n := p.Normalize()
	switch n.Mode {
	case FormatModeLossless:
		return slices.Clone(defaultLosslessOrder)
	case FormatModeCustom:
		return n.Order
	default:
		return slices.Clone(defaultMP3Order)
	}
}

// FormatCategory 将曲目归入四类格式之一。
// 无损指不超过 16 bit / 48 kHz 的 FLAC、WAV、ALAC，超过的算 Hi-Res。
func FormatCategory(t store.TrackRow) string {
	switch strings.ToLower(strings.TrimSpace(t.Format)) {
	case "mp3":
		return FormatMP3
	case "flac", "wav", "alac":
		if t.SampleRate > 48000 || t.Bits > 16 {
			return FormatHiRes
		}
		return FormatLossless
	case "m4a", "aac", "ogg":
		return FormatAACOGG
	default:
		if t.SampleRate > 48000 || t.Bits > 16 {
			return FormatHiRes
		}
		return FormatAACOGG
	}
}

// formatSubRank 给出同类别内部的稳定次序。
func formatSubRank(format string) int {
	switch strings.ToLower(strings.TrimSpace(format)) {
	case "mp3":
		return 0
	case "flac":
		return 0
	case "wav":
		return 1
	case "alac":
		return 2
	case "m4a", "aac":
		return 0
	case "ogg":
		return 1
	default:
		return 5
	}
}

// formatRankWithPrefs 计算曲目在指定格式顺序下的排序值（越小越优先）。
func formatRankWithPrefs(t store.TrackRow, prefs FormatPrefs) int {
	cat := FormatCategory(t)
	order := prefs.EffectiveOrder()
	pos := len(order)
	for i, c := range order {
		if c == cat {
			pos = i
			break
		}
	}
	return pos*10 + formatSubRank(t.Format)
}

// SameRecording 判断两首曲目是否为同一录音的不同格式文件。
// 规则：歌名、歌手、版本一致且时长相差不超过 3 秒。
func SameRecording(a, b store.TrackRow) bool {
	ta, tb := names.Norm(a.Title), names.Norm(b.Title)
	if ta == "" || ta != tb {
		return false
	}
	if !names.SameArtist(a.Artist, b.Artist) {
		return false
	}
	if !slices.Equal(names.Versions(a.Title+" "+a.Album), names.Versions(b.Title+" "+b.Album)) {
		return false
	}
	return sameLength(a.DurationMS, b.DurationMS)
}

// LoadFormatPrefs 从数据库读取点歌格式偏好。
func LoadFormatPrefs(ctx context.Context, st *store.Store) FormatPrefs {
	out := DefaultFormatPrefs()
	if st == nil {
		return out
	}
	if mode, err := st.Setting(ctx, SettingFormatMode); err == nil && ValidFormatMode(mode) {
		out.Mode = mode
	}
	if raw, err := st.Setting(ctx, SettingFormatOrder); err == nil && raw != "" {
		if parts := strings.Split(raw, ","); ValidFormatOrder(parts) {
			out.Order = parts
		}
	}
	return out.Normalize()
}

// SaveFormatPrefs 持久化点歌格式偏好。
func SaveFormatPrefs(ctx context.Context, st *store.Store, prefs FormatPrefs) error {
	p := prefs.Normalize()
	if err := st.SetSetting(ctx, SettingFormatMode, p.Mode); err != nil {
		return err
	}
	return st.SetSetting(ctx, SettingFormatOrder, strings.Join(p.Order, ","))
}

// FormatPrefs 返回当前生效的点歌格式偏好。
func (l *Library) FormatPrefs() FormatPrefs {
	if l == nil {
		return DefaultFormatPrefs()
	}
	l.mu.RLock()
	p := l.formatPrefs
	l.mu.RUnlock()
	if p.Mode == "" {
		return DefaultFormatPrefs()
	}
	return p.Normalize()
}

// SetFormatPrefs 更新内存中的点歌格式偏好。
func (l *Library) SetFormatPrefs(prefs FormatPrefs) {
	p := prefs.Normalize()
	l.mu.Lock()
	l.formatPrefs = p
	l.mu.Unlock()
}

// FindRecordingMP3 为指定曲目查找同一录音的现成 MP3 副本（满足 openable 时返回）。
func (l *Library) FindRecordingMP3(trackID int64, openable func(string) bool) (store.TrackRow, bool) {
	l.mu.RLock()
	x := l.idx
	l.mu.RUnlock()
	i, ok := x.byID[trackID]
	if !ok {
		return store.TrackRow{}, false
	}
	base := x.rows[i]
	if FormatCategory(base) == FormatMP3 {
		return base, true
	}
	want := names.Norm(base.Title)
	if want == "" {
		return store.TrackRow{}, false
	}
	baseSrc := l.sourceOf(base)
	var fallback *store.TrackRow
	for _, idx := range x.byTitle[want] {
		cand := x.rows[idx]
		if cand.ID == base.ID || FormatCategory(cand) != FormatMP3 {
			continue
		}
		if !SameRecording(base, cand) {
			continue
		}
		if openable != nil && !openable(cand.Path) {
			continue
		}
		if l.sourceOf(cand) == baseSrc {
			return cand, true
		}
		if fallback == nil {
			c := cand
			fallback = &c
		}
	}
	if fallback != nil {
		return *fallback, true
	}
	return store.TrackRow{}, false
}
