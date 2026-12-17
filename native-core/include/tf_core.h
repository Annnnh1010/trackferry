#ifndef TF_CORE_H
#define TF_CORE_H

#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

/**
 * tf-core 不透明运行时句柄。
 * 所有返回 `char*` 的函数均返回 UTF-8 JSON 字符串，调用方使用完毕后必须调用 `tf_core_free_string` 释放。
 */
typedef struct TfCoreHandle TfCoreHandle;

/** 创建 tf-core 运行时实例（data_dir 可为空指针，默认使用临时目录）。 */
TfCoreHandle* tf_core_create(const char* data_dir);

/** 销毁 tf-core 运行时实例。 */
void tf_core_destroy(TfCoreHandle* handle);

/** 释放由 tf_core_* 返回的字符串内存。 */
void tf_core_free_string(char* ptr);

void* tf_library_open(const char* path);
void tf_library_close(void* handle);
char* tf_library_call(void* handle, const char* command);
int32_t tf_queue_rule(int32_t action, int32_t count, int32_t current, int32_t mode,
                      int32_t argument, int32_t flags, uint64_t seed);
char *tf_lyrics_parse(const char *command);
char *tf_client_policy(const char *command);
int32_t tf_verify_release(const char *version, const char *platform, const char *sha256, const char *signature);
char *tf_sha256_file(const char *path);
void *tf_client_queue_open(void);
void tf_client_queue_close(void *queue);
char *tf_client_queue_call(void *queue, const char *command);
void* tf_library_queue_open(const char* path);
void* tf_library_queue_restore(const char* path, const char* saved);
void tf_library_queue_close(void* handle);
char* tf_library_queue_call(void* handle, const char* command);

/** 一键进入免登录演示/测试模式并同步虚构曲库到本地 SQLite 镜像。 */
char* tf_core_enter_sandbox(TfCoreHandle* handle);

/** 配置免登录沙盒的边缘故障注入参数（SandboxFaultConfig JSON）。 */
char* tf_core_configure_sandbox_faults(TfCoreHandle* handle, const char* fault_json);

/** 配置真实服务器连接档案（ServerProfile JSON）并切换到远程模式。 */
char* tf_core_configure_server(TfCoreHandle* handle, const char* profile_json);

/** 通知网络接入类型变化（wifi / ethernet / cellular / none）并触发 400ms LAN/WAN 自动选路。 */
char* tf_core_refresh_route(TfCoreHandle* handle, const char* transport);

/** 离线全文 + 汉字拼音 + 首字母秒搜本地曲库镜像。 */
char* tf_core_search_library(TfCoreHandle* handle, const char* query, uint32_t limit);
char* tf_core_sync_library_all(TfCoreHandle* handle);
char* tf_core_tracks_by_album(TfCoreHandle* handle, const char* album_id);
char* tf_core_tracks_by_artist(TfCoreHandle* handle, const char* artist_name);

/** 执行队列操作命令 JSON 并返回最新 QueueState 快照。 */
char* tf_core_queue_command(TfCoreHandle* handle, const char* cmd_json);

/** 获取曲目歌词文档（含逐字时间片、双语翻译与偏移量）。 */
char* tf_core_get_lyrics(TfCoreHandle* handle, const char* track_id);

/** 按播放毫秒位置二分查找当前高亮行与逐字进度。 */
char* tf_core_locate_lyric(TfCoreHandle* handle, const char* track_id, uint64_t position_ms);

/** 查询指定曲目在缓存池中的命中状态与总缓存占用。 */
char* tf_core_cache_status(TfCoreHandle* handle, const char* track_id, const char* quality);

/** 导出单一状态源完整 JSON 快照。 */
char* tf_core_state_snapshot(TfCoreHandle* handle);

#ifdef __cplusplus
}
#endif

#endif /* TF_CORE_H */
