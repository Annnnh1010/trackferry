#ifndef TF_AUDIO_DESKTOP_H
#define TF_AUDIO_DESKTOP_H

#include <stdbool.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

/**
 * tf-audio-desktop 不透明桌面音频引擎句柄。
 * 控制面函数返回 UTF-8 JSON 字符串，需调用 `tf_audio_free_string` 释放；
 * 高频频谱与时钟通过 `tf_audio_read_spectrum` / `tf_audio_read_clock` 零拷贝原子快照拉取。
 */
typedef struct TfAudioHandle TfAudioHandle;
typedef struct TfAudioPreparedSource TfAudioPreparedSource;

/** 创建桌面音频引擎（use_null_backend=true 时启用无声卡测试后端）。 */
TfAudioHandle* tf_audio_create(bool use_null_backend);

/** 销毁音频引擎并关闭输出流。 */
void tf_audio_destroy(TfAudioHandle* handle);

/** 释放由 tf_audio_* 返回的字符串内存。 */
void tf_audio_free_string(char* ptr);

/** 播放本地音频文件（FLAC / WAV / MP3 / AAC / ALAC），NaN 表示无 ReplayGain 元数据。 */
char* tf_audio_play_file(TfAudioHandle* handle, const char* path, float track_gain_db, float peak);

TfAudioPreparedSource* tf_audio_desktop_prepare_http(
    TfAudioHandle* handle, const char* url, const char* bearer, const char* cache_path
);
int32_t tf_audio_desktop_load_prepared(
    TfAudioHandle* handle, TfAudioPreparedSource* source, double replay_gain_db, uint8_t gapless_preload
);
void tf_audio_desktop_destroy_prepared(TfAudioPreparedSource* source);

/** 播放内置多风格合成测试音源（免登录测试模式）。 */
char* tf_audio_play_synth(
    TfAudioHandle* handle,
    const char* style,
    uint32_t sample_rate,
    uint64_t duration_ms
);

/** 预加载下一首合成音源以验证 Gapless 无缝切歌。 */
char* tf_audio_preload_next_synth(
    TfAudioHandle* handle,
    const char* style,
    uint32_t sample_rate,
    uint64_t duration_ms
);

/** 暂停播放。 */
char* tf_audio_pause(TfAudioHandle* handle);

/** 恢复播放。 */
char* tf_audio_resume(TfAudioHandle* handle);

/** 停止播放。 */
char* tf_audio_stop(TfAudioHandle* handle);

/** 精确跳转至指定毫秒位置。 */
char* tf_audio_seek_ms(TfAudioHandle* handle, uint64_t position_ms);

/** 设置 32-bit float 软件音量（0.0 ..= 1.5）。 */
char* tf_audio_set_volume(TfAudioHandle* handle, float volume);

/** 切换 8 套全端一致 EQ 预设（flat / bass_boost / vocal_clear / pop / classical / jazz / rock / late_night）。 */
char* tf_audio_set_eq_preset(TfAudioHandle* handle, const char* preset_name);

/** 切换共享模式 / 独占位完美模式（WASAPI Exclusive / CoreAudio Hog）。 */
char* tf_audio_set_exclusive(TfAudioHandle* handle, bool exclusive);

/** 高频无锁读取 32 段出声对齐 FFT 频谱与峰值（调用方需提供 32 个 float 空间）。 */
bool tf_audio_read_spectrum(TfAudioHandle* handle, float* out_bars_32, float* out_peaks_32);

/** 高频无锁读取播放时钟。 */
bool tf_audio_read_clock(
    TfAudioHandle* handle,
    uint64_t* out_position_ms,
    uint64_t* out_duration_ms,
    bool* out_playing
);

/** 导出引擎完整状态快照 JSON。 */
char* tf_audio_snapshot_json(TfAudioHandle* handle);

#ifdef __cplusplus
}
#endif

#endif /* TF_AUDIO_DESKTOP_H */
