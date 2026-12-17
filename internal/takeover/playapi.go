package takeover

import (
	"context"

	"trackferry/internal/store"
	"trackferry/internal/xiaomi"
)

// ResolvePlayAPI 根据型号默认能力与历史自动学习结果，决定本次优先与备选的推流接口。
// 优先采用已学习接口；未学习时按型号默认（UsesMusicAPI 为真优先 player_play_music，否则 player_play_url）。
func ResolvePlayAPI(hardware, learned string) (primary, alt string) {
	switch learned {
	case xiaomi.PlayAPIMusic, xiaomi.PlayAPIURL:
		primary = learned
	default:
		primary = xiaomi.DefaultPlayAPI(hardware)
	}
	return primary, xiaomi.AlternatePlayAPI(primary)
}

// recordPlayAPIOutcome 按「优中选优」规则更新单台音箱的推流接口记忆：
// - 首推直接成功：清零连续切换计数，不覆盖已有学习结果；
// - 切换接口后才取流成功：
//   - 若是首推被音箱硬拒绝（DeviceError），或切到的备选是能力更强的 player_play_music：立即记住；
//   - 若是从更优的 player_play_music 因超时降级到 player_play_url：连续两次降级才记住，避免偶发网络抖动误降级。
func recordPlayAPIOutcome(ctx context.Context, st *store.Store, deviceID, hardware, usedAPI string, switched, hardRefusal bool) {
	if st == nil || deviceID == "" || (usedAPI != xiaomi.PlayAPIMusic && usedAPI != xiaomi.PlayAPIURL) {
		return
	}
	dev, err := st.Device(ctx, deviceID)
	if err != nil {
		return
	}
	if !switched {
		if dev.PlayAPIStreak != 0 {
			_ = st.SetDevicePlayAPILearned(ctx, deviceID, dev.PlayAPILearned, 0)
		}
		return
	}
	if dev.PlayAPILearned == usedAPI {
		if dev.PlayAPIStreak != 0 {
			_ = st.SetDevicePlayAPILearned(ctx, deviceID, usedAPI, 0)
		}
		return
	}
	// 硬拒绝（如 -32768）或升级回能力更强的 music API（带 REPLACE_ALL 与 audio_id）：立即生效。
	if hardRefusal || usedAPI == xiaomi.PlayAPIMusic {
		learned := usedAPI
		// 回到型号默认接口时清空覆盖值，保持状态整洁。
		if learned == xiaomi.DefaultPlayAPI(hardware) {
			learned = store.PlayAPIAuto
		}
		_ = st.SetDevicePlayAPILearned(ctx, deviceID, learned, 0)
		return
	}
	// 从更优的 music API 因静默未取流降级到 url API：连续两次才落盘记住。
	nextStreak := dev.PlayAPIStreak + 1
	if nextStreak >= 2 {
		_ = st.SetDevicePlayAPILearned(ctx, deviceID, usedAPI, 0)
		return
	}
	_ = st.SetDevicePlayAPILearned(ctx, deviceID, dev.PlayAPILearned, nextStreak)
}
