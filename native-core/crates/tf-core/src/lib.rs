//! `tf-core`：TrackFerry 全端共享音乐业务核心。
//!
//! 覆盖协议选路、认证配对、SSE 事件流重连、SQLite 曲库镜像与离线拼音秒搜、
//! 逐字/双语歌词解析、唯一音频缓存与离线下载池、播放队列模型、mDNS 发现、
//! 免登录演示沙盒数据源与粗粒度 C-ABI 导出层。

pub mod cache;
pub mod client;
mod client_policy;
pub mod discovery;
pub mod error;
pub mod ffi;
#[cfg(any(target_os = "android", feature = "jni-test"))]
pub mod jni_bridge;
#[cfg(any(target_os = "android", feature = "jni-test"))]
mod jni_dsp;
pub mod library;
mod library_mirror;
mod library_queue;
pub mod live;
pub mod lyrics;
pub mod models;
pub mod names;
pub mod pinyin;
pub mod queue;
pub mod release;
pub mod repository;
pub mod routing;
pub mod sandbox;
pub mod sources;
