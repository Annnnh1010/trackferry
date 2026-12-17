# trackferry 项目约定

> 给编码 Agent 的项目级约束。构建、提交、发版的完整规则见 `CONTRIBUTING.md`，各包职责见 `docs/architecture.md`，这里不重复，只写 Agent 容易踩的和必须知道的。

## 目录速查

| 目录 | 内容 |
| --- | --- |
| `cmd/trackferry` | 程序入口 |
| `internal/` | 后端，包职责见 `docs/architecture.md` |
| `web/` | 管理页，React + TypeScript + Vite，构建后嵌入程序 |
| `android-tv/` | 电视应用，Compose for TV + Media3 |
| `android-app/` | 安卓手机端 WebView 壳 |
| `fnos-app/` | 飞牛应用包 |
| `custom_components/` | Home Assistant 集成 |
| `build/`、`scripts/` | 发版镜像、检查脚本与 Git 钩子 |
| `dist/` | 构建产物，**不手改** |

## 动手前

- 先读 `CONTRIBUTING.md` 的相关章节，再读 `docs/architecture.md` 里对应包的职责，然后才改代码。
- 前端构建：`(cd web && npm ci && npm run build)`；后端运行：`go run ./cmd/trackferry`。
- 默认数据目录 `/data`，本地用 `TRACKFERRY_CONFIG` 指向自己的配置文件。
- 改前端时另开 `cd web && npm run dev`，接口转发到 18561。

## 验证（声称完成前必须跑）

```sh
go vet ./... && go test -race ./...
cd web && npm test && npm run build
```

- 测试**只允许连本地假服务**：不得访问真实的小米、飞牛、Navidrome、Jellyfin、Emby、Subsonic、在线平台或音箱。
- 跑不动的验证要明确写"未验证"和原因，不要默认成功。

## 不能碰的东西

- `.private/`、`data/`：凭据、真实对话、家庭地址、设备标识、音频地址，禁止进入仓库、截图和测试样例。
- `dist/`：构建产物，改源码后重新构建。
- `VERSION`：由发版脚本维护，不手改。
- 截图与测试数据一律用虚构内容。

## 提交

- 中文 `类型：内容`，32 个汉字以内，正文写清改了什么、为什么、怎么验证。完整规则见 `CONTRIBUTING.md` 的「提交与推送规则」，`commit-msg` 钩子会拦不合规的。
- 类型只用：新增、修复、优化、重构、文档、测试、构建、维护、发布。
- 多行说明先写进文件，再 `git commit -F 说明.txt`，不要出现字面的 `\n`。
- 不带工具自动生成的协作署名。
- `main` 不重写、不强推；版本标签必须与 `VERSION` 一致。

## 交互

- 动手前一句话说要做什么；有发现、换方向、卡住、连干四五步后各说一句，不静默执行。
- 单个子模块改完就 `/compact`，不把会话拖到几十万 Token。
- 改动前先读文件，只改必要处，不顺手重构无关代码。
