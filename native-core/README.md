# native-core

安卓和 Windows 原生客户端共用的 Rust 核心，一处实现、两端调用。

| crate | 做什么 | 谁在用 |
| --- | --- | --- |
| `tf-core` | 原生客户端接口 `/api/client/v1/*`、设备令牌、增量曲库同步（SQLite 镜像）、播放队列与策略、发布签名校验 | 安卓（JNI）、Windows（P/Invoke） |
| `tf-audio-desktop` | WASAPI 音频引擎：Symphonia 解码、缓冲、按 Range 续传 | Windows |
| `tf-dsp` | 浮点均衡、低音、声场、平衡、切换过渡和软限幅 | 安卓经 `tf-core` 的 JNI 处理 Media3 PCM，Windows 经 `tf-audio-desktop` 处理 |
| `tf-cli` | 命令行验证工具，调试核心库和音频引擎用 | 开发 |

C 头文件在 `include/`。共享规则、状态变化和跨端时间轴用例位于 `testdata/`。修改接口后从仓库根目录运行 `bash scripts/check-native.sh`。新增命令和发布兼容性要求见 [跨端契约检查](../CONTRIBUTING.md#跨端契约检查)。

```sh
cargo test --workspace --locked
```
