# 参与贡献

欢迎提交 Issue 和 Pull Request。报告问题前请先看[问题排查](docs/troubleshooting.md)，并去掉日志里的家庭地址、设备标识和对话内容。较大的改动建议先开 Issue 讨论。

## 目录

```
cmd/trackferry     程序入口
internal/          后端，各包职责见 docs/architecture.md
web/               管理页（React + TypeScript + Vite），构建后嵌入程序
android-tv/        电视应用（Compose for TV + Media3），见 docs/android-tv.md
android-app/       安卓手机应用（WebView 壳），见 android-app/README.md
fnos-app/          飞牛应用包，见 fnos-app/README.md
custom_components/ Home Assistant 集成，见 docs/homeassistant.md
build/             发版镜像
scripts/           检查、发版与开发部署
scripts/hooks/     Git 钩子
docs/              文档与截图
```

## 本地运行

需要 Go（版本见 `go.mod`）和 Node 22。

```sh
(cd web && npm ci && npm run build)
```

```sh
go run ./cmd/trackferry
```

默认数据目录是 `/data`，本地用 `TRACKFERRY_CONFIG` 指向自己的配置文件来更改。改前端时另开 `cd web && npm run dev`，接口会转到 18561。

## 测试

```sh
go vet ./... && go test -race ./...
```

```sh
cd web && npm test && npm run build
```

测试只用本地假服务，不得连真实的小米、飞牛、Navidrome、Jellyfin、Emby、Subsonic、在线平台或音箱。

## 跨端契约检查

修改原生端、服务端接口或播放规则前，先执行 `scripts/setup-hooks.sh`。本地完整检查用 `bash scripts/check-native.sh`，需要 Python 3.9 及以上、Go、Rust、Node.js 22.6 及以上、.NET 8 SDK、JDK 17 和 Android SDK 36。Windows 安装包由构建机再次用发布目录内的 DLL 执行 C# 契约测试。

| 阶段 | 阻断条件 |
| --- | --- |
| 提交前 | 暂存区的 Rust 导出与 C 头文件、C#、Kotlin 声明不符，契约版本不同，新增策略缺少原生端调用，命令缺少成功用例 |
| 推送前 | 对要推送的提交单独解包，在该版本上运行 Go、Rust、JNI、P/Invoke、网页和电视共享测试。桥接库缺失、报告缺失或指定测试跳过会失败 |
| 持续集成 | `Shared client contract` 和 `Windows native contract` 分别检查共享契约与 Windows 发布构建。仓库管理员应将两个检查设为主分支合并的必要条件 |
| 发版前 | 重跑跨端检查。安卓检查 APK 的两种 ABI、JNI 符号和本次原生库哈希，Windows 运行实际打包 DLL。沿用上次构建时还需校验四个安装包的摘要 |

新增共享规则时，先在 `native-core/testdata/` 补正常和失败场景，再改 Rust、两端桥接和实际调用。`policy_cases.json` 覆盖策略，`queue.json` 和 `mirror.json` 是按顺序执行的状态变化。队列和策略精确对比，镜像只检查要求的对象字段，数组必须保持长度与顺序。公共时间轴见 `lyrics.tsv`，公共下一首行为见 `playback.tsv`。网页和电视各自使用平台实现，电视只参加歌词测试。变更跨语言调用约定或必需字段时，同步提升 `contract` 和两端启动检查版本。

`python3 scripts/test-native-gate.py` 会在内存中模拟错误签名、调用缺失等变更。不要用空用例、跳过测试或本地备用实现绕过检查。实际音频设备、系统安装交互和服务端升级仍需要单独验收。

## 提交与推送规则

克隆后执行一次，启用检查：

```sh
scripts/setup-hooks.sh
```

提交说明写成：

```
修复：金鱼在速度变化时抖动

游动相位原来由时间乘以当前速度得到，速度一变相位就跳。
改为逐帧累加，并给速度和幅度加了缓动。

在流转页连续回放十条记录，没有再出现跳变。
```

| 规则 | 要求 |
| --- | --- |
| 语言 | 标题和正文都用中文 |
| 标题 | `类型：内容`，32 个汉字以内，末尾不加标点 |
| 类型 | 新增、修复、优化、重构、文档、测试、构建、维护、发布 |
| 正文 | 必须有。写清改了什么、为什么、怎么验证 |
| 换行 | 标题后空一行；每行 40 个汉字以内；用真正的换行，不能出现字面的 `\n` |
| 署名 | 不带工具自动生成的协作署名 |

多行说明建议写进文件再提交：

```sh
git commit -F 说明.txt
```

本地钩子会检查：

| 时机 | 检查 |
| --- | --- |
| 提交前 `pre-commit` | 私有数据、疑似密钥、大文件、行尾空格、Go 格式、版本一致、原生接口与共享用例覆盖 |
| 写说明 `commit-msg` | 上表全部规则 |
| 推送前 `pre-push` | 每条待推送的说明、Go 与管理页测试、跨端契约验证。`main` 不能强推或删除。版本标签须与 `VERSION` 一致，不能移动或删除 |

Pull Request 的标题和说明遵循同样的语言、换行与署名规则。

## 不进仓库的东西

凭据、真实对话、家庭地址、设备标识、音频地址。放在 `.private/` 或 `data/`，两者都被忽略。截图与测试样例一律用虚构数据。

## 部署到 NAS 调试

```sh
TRACKFERRY_SSH_HOST=<别名> TRACKFERRY_DEPLOY_DIR=<目录> scripts/deploy.sh
```

在 NAS 上构建 `trackferry:local` 并重启。不覆盖 NAS 上的 `compose.yaml`、`.env` 和 `data/`，会留下旧镜像 `rollback.tar.gz` 和旧数据库 `data/trackferry.db.before`。

## 版本

采用[语义化版本](https://semver.org/lang/zh-CN/)。升级时需要手动处理的改动进大版本，新功能进小版本，修复进修订版。面向用户的改动请写进 `CHANGELOG.md` 的“未发布”。
