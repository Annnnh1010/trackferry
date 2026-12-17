# TrackFerry Windows 原生端（Beta）

> **Beta**：第一次发布，可能遇到闪退、播放中断或显示不对。碰到问题请在设置页导出诊断包，到 Issues 反馈。

Windows 10（2004）及以上的桌面客户端，按当前用户安装，不需要管理员权限。发版提供 x64 安装包 `trackferry-windows-<版本>-x64-setup.exe`。首次安装若看到「已保护你的电脑」，核对文件来源后点「更多信息」→「仍要运行」。

## 能做什么

- 「此刻」首页、曲库、榜单、歌单、收藏、热评、沉浸舞台，和网页同一套数据。
- 本机通过 WASAPI 出声，或推到音箱、电视、DLNA、Chromecast，并双向接力。
- 局域网自动发现服务端；先显示本机曲库快照，再在后台同步。
- 家庭成员各自登录；「设置 → 版本与更新」里更新这台电脑，管理员还能更新服务端。安装包先核对发布签名再运行。

## 技术栈

| 部分 | 用的是 |
| --- | --- |
| 界面 | WinUI 3（Windows App SDK 1.6，免打包、自包含），.NET 8，Win2D |
| 核心 | Rust [`tf-core`](../native-core)（网络、曲库同步、播放策略，与安卓共用）和 `tf-audio-desktop`（WASAPI 音频引擎），经 P/Invoke 调用 |
| 安装器 | Inno Setup 6，见 `installer/` |

目录：`src/TrackFerry.CoreBridge` 是与界面无关的数据和状态层，`src/TrackFerry.Desktop` 是界面，`tests/` 是单元测试。

## 构建与测试

在 Windows 上需要 .NET 8 SDK、Rust（MSVC）和 Inno Setup 6：

```powershell
dotnet test tests\TrackFerry.Desktop.Tests
installer\build.ps1 -ToolchainRoot D:\toolchain   # 编 Rust 核心、发布应用、打安装包
```

界面颜色来自 `design/tokens.json` 生成的 `Design/DesignTokens.cs` 与 `Design/ThemeResources.xaml`，不手改。测试只连本地假服务。

### 图标与动效

窗口默认使用 WinUI 3 的透明磨砂。主题面板可切换为云母或纯净实色，重启后保留选择。窗口材质和内容面板的着色强度在 `Services/WindowMaterial.cs` 中分别设置。

`icons/pairs.mjs` 为每个操作定义同一语义的静止态和动作态。播放、收藏、静音等跟随实际状态，一次性操作响应悬停、键盘聚焦和按下。系统关闭动画时直接切到目标图形。

修改路径时在 `windows-native/icons` 下执行 `npm ci`、`npm run generate` 和 `npm test`。生成器使用 `morphicons/react` v2 的 `MorphIcon` 采样路径并验证插值结果，把矢量坐标和弹簧参数写入 `Controls/IconPaths.g.cs`。提交时一并保留生成文件。WinUI 在本机绘制，日常编译和运行无需 Node 或 WebView。
