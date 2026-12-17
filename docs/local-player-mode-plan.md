# 纯听模式开发方案

**状态**　已落地并持续回归。基于 2026-12-13 工作区，Git 基线为 `80ec0114`（v1.22.0）。本文件同时作为实现规格、跨端验收清单和后续维护边界。具体命令以当前仓库脚本和实际工具链为准。

**目标场景**　家人在手机上搜到歌，点一下就在耳机里听。客厅开始放歌、家人切换设备或音箱掉线，都不会改变这台手机的封面、进度、底栏和下一首。用同一账号打开电脑，仍能保留电脑原有的使用方式。

**阅读顺序**　先读[冻结范围](#2-不可妥协的约束)和[状态转换](#44-状态转换和声音归属)。服务端按[接口契约](#5-服务端数据和接口契约)写测试，PWA 和安卓按[手机交互](#6-pwa-和安卓的共同体验方案)与[播放规则](#7-播放器体验细节)逐屏交付，Windows 按[桌面接入](#610-windows-的协调处理)实施。按[开发顺序](#8-实现阶段)和[验收脚本](#97-可复用验收脚本)交付，最后核对[发布和回滚](#11-发布和回滚)。

## 1. 结论先行

纯听模式让用户只关心听什么、听到哪里、接下来放什么。音源仍可来自 NAS 曲库或已启用的在线平台，声音由当前客户端的音频引擎输出。耳机、蓝牙、USB DAC 和系统声卡继续可用。系统级音频路由遵循操作系统设置，TrackFerry 不承诺控制应用外的投屏行为。

它有两个独立维度。

| 维度 | 值 | 含义 |
| --- | --- | --- |
| 账号权限 `experience_policy` | `local_only` | 管理员锁定为纯听模式，用户不能自行进入全功能模式 |
| 账号权限 `experience_policy` | `switchable` | 用户可以在纯听模式和全功能模式之间切换 |
| 当前设备状态 `experience_mode` | `local_player` | 当前设备只运行本机播放器流程 |
| 当前设备状态 `experience_mode` | `home_control` | 当前设备沿用现有全功能流程 |

默认行为必须保持不变。

- 现有账号默认使用 `switchable`。
- 现有网页会话默认使用 `home_control`。
- 现有安卓设备和 Windows 设备默认使用 `home_control`。
- 管理员默认使用 `switchable`。
- 原有创建成员流程未传策略时沿用 `switchable`。从「成员播放权限」新建成员时默认选中「仅纯听模式」，创建请求显式提交所选策略，一次写入。
- 电视应用不参与这套模式，也不增加登录流程。

因此，已经在使用全功能模式的用户升级后看不到任何变化，也不需要重新配置。

## 2. 不可妥协的约束

### 2.1 全功能模式的兼容边界

这是本功能的第一验收条件。

除第 6.9 节设置入口与单独提出的界面修复外，全功能模式下保持以下内容不变。

- 页面布局、颜色、尺寸、字号、圆角、动效和导航结构
- PWA 当前的输出选择、音箱、电视、投放和接力流程
- 安卓当前的输出抽屉、远端观察、Media3 播放和接力流程
- Windows 当前的输出菜单、设备面板、托盘、快捷键和 WASAPI 播放
- 现有 API 默认响应、错误码、鉴权范围和常态业务请求次数。新增能力通过现有身份读取请求显式协商，模式切换、权限失效与网络异常时才额外核验身份，见第 5.4 节
- 现有服务端后台任务、SSE、音箱状态同步和播放记录
- 现有 `design/parity/spec.json`、截图基准和原生端 parity 测试

设置的「播放」分组增加「使用模式」，管理员的「家庭成员」区域增加「成员播放权限」。两项都在设置中直接打开，取消保留原页面。其余页面不增加模式徽标或引导。不得把无音箱、只选了本机、未关联小米、普通成员或网络离线自动解释为纯听。

允许在身份确认和页面挂载边界增加分支，复用原有组件与音频引擎。所有纯听专属样式、订阅、持久化、文案和新增操作只能在该分支生效。不得修改全局主题值、旧组件默认参数、`shownOutput`、`barOutput`、`takesNewTV` 或全功能的选中目标来实现纯听。

### 2.2 PWA 和安卓必须先统一体验契约

PWA 是当前设计基准，安卓原生端已经按照 PWA 的页面结构和尺寸做了复刻。纯听模式必须先定义一份两端共享的交互契约，再分别接入网页和 Compose。

两端在纯听模式下必须保持一致。

- 应用内页面入口和页面名称一致，系统启动入口按平台提供
- 当前歌曲、播放队列、播放模式和播放位置的含义一致
- 播放、暂停、上一首、下一首、拖动和加入队列的行为一致
- 空闲、加载、缓冲、播放失败、断网和已下载的提示含义一致
- 纯听模式的开关位置和文案含义一致
- 当前设备不再显示为可选择的“远端输出”

允许平台有自然差异。

- PWA 使用浏览器 `Audio` 和 `MediaSession`
- 安卓使用 Media3、前台播放服务、通知栏和系统媒体会话
- Windows 使用 WASAPI、SMTC、托盘和全局快捷键

这些是底层实现差异，不能改变用户看到的播放语义。

### 2.3 纯听模式不改变现有视觉语言

纯听模式不新建一套颜色、不新建一套圆角、不新建一套卡片风格。

继续使用现有内容。

- PWA 的水面、封面、歌词、液态玻璃、Dock 和 `design/tokens.json`
- 安卓的 `DesignTokens.kt`、`SpecParityTest` 和 Compose 组件
- Windows 的现有主题资源、`ThemeManager` 和播放器控件

纯听模式只改变以下内容。

- 哪些数据请求会启动
- 当前播放目标的语义
- 设备选择器在当前状态下承载的内容
- 与家庭设备有关的提示和操作是否出现

## 3. 现有代码结论

### 3.1 PWA 和安卓已经共享主要播放语义

PWA 的本机播放器主要在这些文件中。

- `web/src/here.ts`
- `web/src/playback.ts`
- `web/src/output-rule.ts`
- `web/src/outputs.ts`
- `web/src/components/SpeakerChip.tsx`
- `web/src/components/SwitchOutput.tsx`
- `web/src/components/Queue.tsx`
- `web/src/pages/Home.tsx`

安卓对应的核心位置如下。

- `android-native/app/src/main/java/com/trackferry/nativeapp/player/PlaybackStore.kt`
- `android-native/app/src/main/java/com/trackferry/nativeapp/player/PlaybackController.kt`
- `android-native/app/src/main/java/com/trackferry/nativeapp/data/NetworkRepository.kt`
- `android-native/app/src/main/java/com/trackferry/nativeapp/ui/MainApp.kt`
- `android-native/app/src/main/java/com/trackferry/nativeapp/ui/HomeScreen.kt`
- `android-native/app/src/main/java/com/trackferry/nativeapp/ui/Sheets.kt`

两端可复用本机队列、媒体时钟、歌词和播控。以下差异直接影响工作量。

| 能力 | 现状 | 本期交付 |
| --- | --- | --- |
| 最近播放 | Web 的「点歌记录」取自家庭口令和推歌，搜索另存「最近送过」。安卓 `HistorySheetContent` 也会拉 `/api/commands` | 独立的纯听历史，只认本机实际起播事件 |
| 恢复 | Web `here.ts` 用全局 `trackferry.here` 和 `.queue`，存储不足时截断。安卓 `savedLocal` 只在内存保存队列和下标。Windows 有更新恢复逻辑 | 为纯听增加按实例和账号隔离的持久化，保留原有全功能键的语义 |
| 离线 | `web/public/sw.js` 只缓存网页与静态资源。安卓和 Windows 有离线音频路径 | 原生端验证完整文件后播放，网页保留队列和可用缓冲，不承诺断网冷启动 |
| 更新 | 原生 `/api/client/v1/live` 同时发送家庭事件与 `update` | 纯听按需使用已有更新状态接口，保留客户端升级能力 |

### 3.2 目前的耦合点

当前模式切换需要处理的耦合主要在以下位置。

| 位置 | 现有行为 | 纯听模式要求 |
| --- | --- | --- |
| `web/src/App.tsx` | 登录后统一加载 `/api/devices`，管理员还会启动电视和公共地址相关流程 | 纯听模式只加载播放器所需数据 |
| `web/src/live.ts` | 只要页面订阅 `useLive()` 就建立 `/api/live` | 纯听模式不得建立家庭设备 SSE |
| `web/src/outputs.ts` | 本机、音箱、电视一起组成输出集合 | 纯听模式输出集合固定为当前设备 |
| `web/src/output-rule.ts` | 可能从当前选择切到正在播放的远端输出 | 纯听模式只能返回本机 |
| `web/src/pages/Home.tsx` | 首页混合本机播放器、点歌记录和音箱流转 | 纯听模式保留播放器区域，移除家庭流转数据依赖 |
| `web/src/pages/Search.tsx` | 搜索结果带“播放到”选择器 | 纯听模式点击即在本机播放 |
| `web/src/components/Dock.tsx` | 底栏和 NowBar 会显示当前输出状态 | 纯听模式只显示当前设备播放状态 |
| 安卓 `NetworkRepository` | 启动实时客户端，打开输出页时读取输出设备 | 纯听模式不启动远端实时客户端，不请求输出设备 |
| 安卓 `PlaybackController` | 远端目标会启动 SSE 和远端轮询 | 纯听模式永远保持 `OutputKind.Local` |
| Windows `AppServices.cs` | 连接后启动实时流 | 纯听模式延迟或跳过远端实时流 |
| Windows `CoreMusicRepository` | 输出目标列表包含小爱、电视和投放 | 纯听模式只返回本机目标 |
| Windows `DiscoverHomePage.xaml.cs` | 首页渲染“家中设备”区域 | 纯听模式改为本机队列摘要，布局尺寸保持原区域尺寸 |

### 3.3 现有设计一致性机制

网页是设计基准。安卓必须继续通过现有 parity 机制对齐网页。

- `design/parity/spec.json`
- `design/parity/targets.json`
- `android-native/app/src/test/java/com/trackferry/nativeapp/SpecParityTest.kt`
- `design/generate.py`
- `design/generate_list_rules.py`
- `scripts/check-native.sh`

先实现 PWA 纯听状态并量取位置，再让安卓使用同名 `testTag`。新增基准单独保存在 `design/parity/local-player/`，禁止覆盖现有 `spec.json`、`targets.json` 和 `reference/`。执行细节见第 9.6 节。

## 4. 产品模型

### 4.1 面向用户的名称

管理页使用“播放体验”。

权限选项使用以下文案。

| 选项 | 说明 |
| --- | --- |
| 仅纯听模式 | 只能在各自登录的手机、电脑或网页上听歌 |
| 允许自由切换 | 可以逐台选择纯听模式或全功能模式，原有角色和授权继续生效 |

当前设备的模式使用以下文案。

| 模式 | 展示文案 |
| --- | --- |
| `local_player` | 纯听模式 |
| `home_control` | 全功能模式 |

不在用户界面使用“本机模式”作为主名称。代码和接口可以保留 `local_player`，产品文案使用“纯听模式”。

### 4.2 权限和当前模式分离

管理员分配的是能力边界，用户切换的是当前设备状态。

| 账号权限 | 当前设备状态 | 允许行为 |
| --- | --- | --- |
| `local_only` | `local_player` | 只能使用当前设备播放器 |
| `local_only` | `home_control` | 若旧数据留下此组合，读取时强制返回 `local_player`，主动请求全功能返回 `403` |
| `switchable` | `local_player` | 使用纯听体验，可切换到全功能 |
| `switchable` | `home_control` | 完全沿用现有功能 |

服务端以账号策略为上限。`can_change_mode` 仅对有有效会话或设备令牌的 `switchable` 用户为真。允许自行切换不扩大原角色权限，尤其不能把网页成员提升为管理员，也不改变原生端已有的遥控权限。

### 4.3 模式状态的作用域

模式状态按登录设备保存，不放在全局用户设置里。

- 网页保存到对应的网页会话
- 安卓和 Windows 保存到对应的 `client_devices`
- 同一成员的手机和电脑可以处于不同模式
- 账号权限是用户级的，所有设备都必须服从

同一 Cookie 的多个标签共享模式。独立浏览器、独立 Cookie 容器和不同设备令牌分别记忆。刷新、重启和同一实例的内外网切换沿用有效凭据的模式。退出后重登、清除站点数据或重新配对产生新凭据，按账号策略初始化。不得用设备名称、IP 或 User-Agent 猜测旧设备。

### 4.4 状态转换和声音归属

所有客户端使用相同的转换表。模式只改变当前客户端的职责。歌曲接力必须由全功能模式中的显式接力操作触发。

| 触发 | 界面和播放 | 权限与持久化 |
| --- | --- | --- |
| 身份尚未确认 | 沿用启动占位，不闪现上次账号的标题或家庭设备 | 首次身份响应前不启动家庭请求。断网恢复按第 7.4 节 |
| 全功能中本机正在播，进入纯听 | 继续同一音频实例，不重播、不跳秒、不重复写历史 | 同一已确认账号的本机队列、进度和顺序随播放保留，冻结原远端选择 |
| 全功能正在查看或遥控音箱，进入纯听 | 只恢复当前账号在本机的播放现场。没有就展示空闲态。若本机原本也在播放，以引擎为准 | 不读远端快照，不把远端歌填入本机，不暂停远端，不调用接力 |
| 从纯听回到全功能 | 本机声音保持。正常加载全功能，恢复原有输出偏好及原生端既有选择逻辑 | 不执行推歌、抢播或自动暂停。纯听定时器失效，避免到点操作家庭设备 |
| 管理员锁定成员 | 同账号所有已登录端切入纯听，关闭家庭页面和弹层。已有本机播放不中断 | 同事务将该用户的会话和设备模式写成 `local_player`。保留原歌单和闹钟授权记录 |
| 管理员解除锁定 | 已登录端仍留在纯听，恢复自主选择入口。新凭据按 `switchable` 初始化 | 不自动重连设备、不恢复旧命令 |
| 主动切换失败 | 确认未写入时保留原页、队列和声音。超时显示「暂时无法确认，点此重试」 | 暂停远端操作，先重读身份再决定是否重试。禁止未确认时放开全功能 |
| 退出、换账号、换实例或收到有效的 `401` | 停止本机旧账号音频，清理弹层、通知、歌词、历史和内存引用，回到原登录流程 | 取消旧请求，不读取下一账号名下的存储，不主动停止家庭设备 |

### 4.5 过期操作与多端同步

1. 模式切换只允许一个写请求在途。用户点击后立即关闭重复提交和远端操作，提交成功后原子替换身份快照。取消或关闭未保存的选择页不产生写请求。
2. 用实例、用户、当前会话及递增的本地版本标记每次异步操作。切换时取消远端订阅、队列分页、快照、接力等待、旧页面的自动选台和重连。晚到的完成、失败和清理回调都不能修改新状态，尤其不能触发接力的第二步「暂停原设备」。
3. 浏览器以 `BroadcastChannel` 通知同源标签重新读取 `/api/session`，不可用时用 `storage` 事件。通知只包含失效信号。遇到过期页面恢复、变更信号、离线重连或 `403 local_only` 时合并刷新，禁止循环重试被拒请求。
4. 服务端收权时使对应家庭 SSE 失效，客户端收到变更事件或异常断流后先核验身份。既有正常连接轮换仍按原规则处理。纯听没有家庭 SSE，在打开独立选择页、返回前台和重连时更新策略。全功能常态不新增定时轮询。无连接的空闲页面可能暂时停留在旧界面，下一次服务端请求即受新权限约束。不得声称离线界面可即时刷新。
5. 纯听内的有效点击只发给本机。来自上一模式的延迟命令、外部链接携带的设备目标和失效快捷指令直接丢弃，禁止把旧推歌命令改成本机自动播放。

## 5. 服务端数据和接口契约

### 5.1 数据库迁移

新增 `internal/store/migrations/0023_playback_experience.sql`。

当前最后一次迁移是 `0022_users.sql`。若合入前编号已占用，按实际顺序顺延，并同步 `internal/store/store_test.go` 中的版本断言。下面是迁移草案。

```sql
ALTER TABLE users
ADD COLUMN experience_policy TEXT NOT NULL DEFAULT 'switchable'
CHECK (experience_policy IN ('switchable', 'local_only')
       AND (role <> 'admin' OR experience_policy = 'switchable'));

ALTER TABLE sessions
ADD COLUMN experience_mode TEXT NOT NULL DEFAULT 'home_control'
CHECK (experience_mode IN ('home_control', 'local_player'));

ALTER TABLE client_devices
ADD COLUMN experience_mode TEXT NOT NULL DEFAULT 'home_control'
CHECK (experience_mode IN ('home_control', 'local_player'));
```

迁移只增列。升级后旧会话、令牌、角色、授权、歌单、别名与密码哈希保持不变。数据库默认值只承担旧数据兼容。新凭据在写入事务内读取实际归属账号，锁定成员直接写入 `local_player`。停用、删除和重置密码仍走现有撤销流程。

### 5.2 Store API

| 代码位置 | 必须覆盖的调用点 | 实现约束 |
| --- | --- | --- |
| `internal/store/users.go` | `User`、`scanUser`、所有对应 SELECT、`SessionUser`、成员增改、用户列表 | 保持投影列顺序和 Scan 一致。内部策略字段不随 `store.User` 自动序列化，按接口显式构造视图 |
| `internal/store/admin.go` | `CreateSessionForUser`、续签、改密保留会话 | 现有令牌哈希定位。当前凭据保留或替换时继承原模式，新登录使用新凭据默认值 |
| `internal/store/client.go` | `ClientDeviceByToken`、`CreateClientDevice`、`ApprovePairing`、`ConsumeQRPairing` | 以归属用户为准，设备自报 `platform` 不授予豁免。扫码、配对码和密码登录共用初始化规则 |
| 建议新增 `internal/store/experience.go` | `SetUserExperiencePolicy`、`SetSessionExperienceMode`、`SetClientDeviceExperienceMode` | 返回提交后的策略和有效模式。所有更新都绑定当前身份，不能只凭客户端给出的 ID 修改记录 |

策略写入使用单个写事务。校验目标存在且为成员，更新 `users.experience_policy` 和 `updated_at`。锁定时同时更新该成员全部 `sessions` 和未撤销的 `client_devices`。任一步出错全部回滚。解除时只更新账号策略，不回填设备。重复保存同值幂等。

模式写入在同一事务重查用户状态、策略、归属、过期时间或撤销标志。网页用会话哈希和 `user_id`，原生用当前设备 ID、令牌哈希和 `user_id`。检查受影响行数，区分失效与策略拒绝。以 SQLite 写入顺序裁决并发，不用请求开始时的旧 `Principal` 直接覆盖。事务内使用 `tx` 读取，提交成功才发送失效通知，失败不广播。

### 5.3 统一的主体状态

在 `internal/api/principal.go` 增加统一判断。

```go
type ExperiencePolicy string
type ExperienceMode string

const (
    ExperienceLocalOnly ExperiencePolicy = "local_only"
    ExperienceSwitchable ExperiencePolicy = "switchable"

    ExperienceLocalPlayer ExperienceMode = "local_player"
    ExperienceHomeControl ExperienceMode = "home_control"
)
```

`Principal` 只携带服务端从数据库读取的策略和模式，切换能力由方法计算。

```go
ExperiencePolicy ExperiencePolicy
ExperienceMode   ExperienceMode
```

增加方法。

```go
func (p Principal) IsLocalPlayer() bool
func (p Principal) CanUseHomeControl() bool
func (p Principal) CanChangeExperienceMode() bool
```

判断规则如下。

- 管理员账号始终是 `switchable`，进入纯听后同样受当前模式约束。固定脚本令牌 `PrincipalSystem` 保持原权限，没有个人模式，不能写自己的模式
- `local_only` 永远只能使用 `local_player`
- `switchable` 按当前会话或设备模式决定
- 仅已鉴权的家庭设备通道沿用原规则。用户路由缺失主体时拒绝。任何未知策略、模式或读库失败都不能放行家庭能力

`resolvePrincipal` 和 `clientAuthCore` 都要调用同一个用户主体构造函数。设备令牌可走两套路由，原生 SSE 还支持查询参数令牌。身份读取、权限判断、写入和失效通知必须指向同一主体。现有 `can.settings`、闹钟授权和歌单管理语义保持，不能用它们推测模式。对受限主体的响应不返回闹钟设备 ID，纯听返回 `can.alarm_devices=[]`，切回后重读原授权。独立授权页只允许全功能管理员访问。

### 5.4 `/api/session` 和 `/api/client/v1/me`

**唯一传输位置为响应顶层 `experience`，与 `user`、`can` 同级。** 新客户端在原来的身份 GET 上携带 `X-TrackFerry-Experience: 1`。沿用原调用次数和路径，不新增启动探测。已登录响应按请求头选择扩展字段，设置 `Cache-Control: private, no-store` 和 `Vary: X-TrackFerry-Experience`。未登录、初始化和固定脚本身份不暴露个人模式。未协商的全功能请求保持原响应。

以下是成功响应增加的字段。`server_id` 复用 `Store.ServerID`，作为切换服务器后区分播放器存储的依据。

```json
{
  "server_id": "00000000-0000-4000-8000-000000000001",
  "experience": {
    "policy": "switchable",
    "mode": "local_player",
    "can_change_mode": true
  }
}
```

锁定成员固定返回 `{"policy":"local_only","mode":"local_player","can_change_mode":false}`。`switchable` 的两种模式均可切换。客户端同样验证组合，锁定优先。`/api/me` 继续负责设备名称。`/api/login`、`/api/client/v1/auth`、配对和扫码保留原响应结构，成功后沿用 session 或 me 读取。`api.go` 的 `login` 和 `client_auth.go` 的 `clientPasswordAuth` 手工构造主体时也要填入实际策略和初始模式，保证首次响应就按有效权限过滤 `alarm_devices`。不能根据登录响应省略字段提前启动全功能。

请求头只协商表示形式。撤去请求头、换旧版客户端、直接发 Bearer 或更改 `platform` 都不能改变服务端算出的有效模式。已确认支持的标记按实例保存，网页首次识别同时记录站点与实例的对应关系，禁止将其他服务器的标记带入。纯听客户端从不依赖可由用户修改的本地缓存来获取远控权限。

| 身份读取结果 | 客户端处理 |
| --- | --- |
| 首次连接旧实例，身份成功且完整，但完全没有 `experience` | 沿用原有全功能，关闭模式入口。直接打开选择页提示「请先更新服务端」 |
| 已知支持模式的实例突然缺字段、返回非法值、`null` 或主体不完整 | 不启用远端功能，重读一次。仍异常时提示「暂时无法确认播放权限」，可重试或退出 |
| 请求失败、超时、无网 | 进入未确认状态，按第 7.4 节处理。不能把 `Unconfirmed`、演示管理员默认值或 `ping.capabilities.outputs` 当成授权 |
| `401` 或 `authenticated=false` | 执行原失效登录流程。只有当前实例和凭据对应的响应才能触发登出 |

#### 5.4.1 管理员授权接口

独立「成员播放权限」页复用已有用户路由，沿用 `RouteAdmin` 和 Cookie 写请求的 CSRF 校验。原生管理员也使用相同路径并携带设备 Bearer。只在独立页的请求中协商扩展响应。

| 请求 | 数据及结果 |
| --- | --- |
| `GET /api/users` | `users[]` 各项增加 `experience_policy`。只取成员列表，不并发加载音箱、闹钟和歌单 |
| `POST /api/users` | 在现有 `username`、`display_name`、`password` 基础上可带 `experience_policy`。验证通过后在创建行时生效，返回 `201` 和含策略的用户 |
| `PATCH /api/users/{id}` | 只改策略时提交 `{"experience_policy":"local_only"}` 或 `{"experience_policy":"switchable"}`，成功返回 `200` 和最新用户。未传字段保持原策略，显式空值拒绝 |

角色不足沿用 `403 forbidden`，管理员不允许被锁定，返回 `409 admin_protected`。用户不存在返回 `404 no_user`，非法策略返回 `400 bad_experience_policy`。记录操作人、目标用户、变更前后的策略和受影响会话数，不记凭据、设备标识或播放内容。切换模式和授予权限是不同操作，成员请求体不得设置策略。

### 5.5 模式接口

网页会话使用 `RouteMember`，必须是当前 Cookie 会话并通过 `X-Requested-With: trackferry` 校验。此写入口拒绝 Bearer，混合凭据不允许代改会话。

```text
PUT /api/me/experience
```

原生客户端使用 `RouteClient`，必须通过设备 Bearer 鉴权。

```text
PUT /api/client/v1/me/experience
```

请求体如下。

```json
{
  "mode": "local_player"
}
```

响应返回完整体验状态。

```json
{
  "experience": {
    "policy": "switchable",
    "mode": "local_player",
    "can_change_mode": true
  }
}
```

服务端规则如下。

- `local_only` 请求 `home_control` 返回 `403 local_only`，重复写 `local_player` 幂等成功，不能借此放开开关
- 非法或缺失模式返回 `400 bad_experience_mode`，多余字段按现有严格 JSON 解码返回 `400 bad_json`。不可提交 `user_id`、`device_id`、`policy` 或他人凭据
- 凭据失效或无法通过该路由的鉴权返回 `401`，已识别的固定脚本或混合凭据不能写个人模式，返回 `403 forbidden`。存储失败返回 `500 internal`。成功返回 `200`，客户端以响应为准，不乐观开启远端能力
- 网页会话只能修改自己的会话
- 原生设备只能修改自己的设备
- 修改成功后立即返回新状态
- 修改不会自动停止正在播放的音箱或电视
- 从全功能切到纯听时，客户端负责停止自身远端观察并回到本机
- 从纯听切到全功能时，客户端不会自动把当前歌曲推到远端

### 5.6 服务端远端接口的防线

纯听模式的客户端不会请求远端接口，但服务端必须阻止旧客户端或手工请求绕过。

**裁决顺序**　先确认身份、现有角色和 CSRF，再应用模式，最后执行对象授权及业务处理。路由注册时显式标注音乐、本人账号、登录设备管理、家庭控制、系统管理或混合响应，保留原 `RouteRole`。可在 `member/admin/dev` 包装器增加分类参数或在精确的注册模式表登记。不要按 URL 字符串包含 `devices` 批量拒绝。全功能沿用原角色裁决，纯听未分类的受保护路由默认拒绝，测试枚举注册表防漏。

下列已挂载路由若通过原有角色检查，在 `local_player` 下均返回 `403 local_only` 和 `{"error":"local_only","message":"当前使用纯听模式"}`。返回前不查目标是否存在，不访问设备或下发命令。

- `POST /api/devices/{id}/play`
- `GET /api/devices/{id}/queue`
- `POST /api/devices/{id}/queue`
- `GET /api/devices/{id}/control`
- `POST /api/devices/{id}/control`
- `GET /api/devices/{id}/handoff`
- `POST /api/devices/{id}/handoff`
- `POST /api/devices/{id}/handoff/pause`
- `GET /api/client/v1/outputs/{id}/snapshot`
- `POST /api/client/v1/outputs/{id}/commands`
- `POST /api/client/v1/handoff`
- `GET /api/live`、`GET /api/client/v1/live`，包括原生端 `?token=` 兼容路径
- 主端口 `/api/tv/outputs` 下的列表、快照、命令、状态与取消，`/api/tv/devices` 的管理操作，`/api/cast` 下的读取、扫描和开关
- `/api/alarms` 所有读取、创建、预览、准备、试听、停止与延后，即使成员曾被授权管理闹钟。已排程任务照常运行
- `/api/playing`、`/api/listening` 的读写，`/api/home`、观察、口令、接管记录、音箱测试、AI、缺歌清单和导出、系统配置及管理操作。纯听定时暂停完全在端上执行
- 原生 `update/server/check`、`update/server/install`。即使管理员在纯听，也只能在切回后发起服务端更新

两项兼容例外只为旧客户端保留返回结构。新纯听客户端**不请求**以下列表，在本地构造唯一目标。

| 接口 | 纯听服务端结果 | 原因 |
| --- | --- | --- |
| `GET /api/devices` | `200`，`devices=[]`、`takeover_supported=false` | 旧网页把该请求作为启动依赖，返回错误会卡住首页 |
| `GET /api/client/v1/outputs` | `200`，`speakers=[]`、`tvs=[]`、`now_ms` | 安卓和 Windows 自己创建本机目标。服务端不伪造本机设备 |

以下能力继续可用。

- `GET /api/here`
- `GET /api/here/audio`
- `GET /api/client/v1/stream/{ref}`
- `GET /api/client/v1/download/{ref}`
- 曲库同步
- 搜索、歌词、封面、收藏、歌单和播放进度
- 本人设备更名、改密、登录会话管理、退出和原生客户端版本更新。`/api/me/devices` 和 `/api/client/v1/devices` 只允许本人名下的登录设备，不能列出或操作其他用户的设备

混合响应逐字段检查。`GET /api/library` 的纯听视图只保留曲库浏览所需计数、扫描状态与本机音质能力，去掉目录、运行错误详情和投屏选项。音源展示使用搜索或歌曲响应已有标签，禁止拉取管理接口填图标。`GET /api/status`、`/api/intent`、`/api/route/try` 不属于播放器请求。原生应用更新只提供普通成员可见的版本和安装包状态。

音乐写入保持原授权。成员加入一张歌单走已有 `POST /api/library/playlists/{guid}/tracks` 或 `POST /api/lists/{id}/items`，不能为纯听把管理员专用的 `/api/lists/playlist-writes` 对成员开放。多选时逐目标汇总成功与失败。管理员在纯听也用音乐写入接口。歌曲收藏和加歌单仍遵循服务端原有自动转存策略，客户端不主动触发管理任务。

#### 5.6.1 长连接和在途请求

`internal/api/live.go` 会订阅整个 `Live` 并发送初始状态，连接上限为 10 分钟。只校验建连会让已在线的受限成员继续收到数据。必须验证以下顺序。

1. 两套鉴权都在 `s.Live.Subscribe()` 之前执行模式检查。已连接的家庭 SSE 和待执行的远程命令按用户与凭据登记可取消上下文。使用会话摘要或设备内部 ID，禁止保存明文令牌到注册表。
2. 注册后再确认有效权限，关闭「读完旧权限后才登记」的竞争窗口。收权事务提交后通知对应用户全部连接。个人切换只通知该凭据。由 SSE 写协程发送无家庭内容的 `experience_changed` 信号并结束，不能在另一个协程并发写响应。写入失败也要注销订阅，禁止继续发 `hello`、`flow`、`pulse`。
3. 对授权后还要等网络或解析曲目的操作，在第一个不可撤销的设备动作前复核权限及取消状态。对照 `play`、`queueChange`、`speakerReceive`、`clientHandoff`、`tvCommand` 的实际下发位置，涵盖排队、延迟重试与接力暂停源端。已交付的独立播放不强制停止，未确认接力按既有确认或取消协议收尾，不补发。
4. 断开家庭订阅不影响本机音乐流、其他用户、HA、配对电视和服务端观察任务。原生端改由 `GET /api/client/v1/update` 在检查更新、安装包准备期间和必要重连时读取 `platform`、`arch` 对应状态。结束后停止轮询，保留原签名校验。

服务端禁止用“隐藏设备”作为唯一保护。接口检查必须发生在产生播放副作用之前。

### 5.7 OpenAPI 和契约

同步修改 `docs/openapi-client-v1.yaml`。

- `ClientCapabilities` 的旧必需字段不变，`ClientMeResponse` 顶层增加可选 `experience` 与 `server_id`，声明请求头和三种合法组合
- 增加 `PUT /api/client/v1/me/experience`，`security` 仅 `DeviceBearer`。`DeviceQueryToken` 仍限 `/live`。网页和管理员接口写入 `docs/api.md`
- 为输出列表补充 `200` 空数组示例，远端动作和事件流补充 `403 local_only`
- 补充模式字段的枚举和值含义

同步修改以下契约测试。

- `internal/api/wire_contract_test.go`
- `internal/api/client_test.go`
- `internal/api/users_test.go`
- `native-core/crates/tf-core/tests/go_wire_contract.rs`
- 安卓 `ClientApiServiceTest`
- Windows `TrackFerryApiClientTests`

### 5.8 Rust 与跨语言契约

先给 `native-core/testdata/policy_cases.json` 增加 `experience` 用例，再改 `native-core/crates/tf-core/src/models.rs` 的 `MeInfo`、`client_policy.rs`、安卓 `TfCoreBridge` 实际调用和 Windows `Native/ClientPolicy.cs`。输入区分身份已确认、是否已知支持该能力、字段是否存在以及策略、模式、可切换值。输出为 `local_player`、`home_control`、`legacy` 或 `unconfirmed` 及可切换标志。未知身份一律不授权。只做客户端状态归一化，远程访问的最终裁决在 Go。

正常向量包含两种 `switchable`、锁定、旧实例。异常向量覆盖锁定却报全功能、未知枚举、缺键、空值、错误类型、离线及身份变化。安卓和 Windows 保留字段存在性，经共享 JSON 接口调用同一规则。网页独立实现并读取同组向量验证。禁止原生桥接失败后在本地猜测管理员权限。若引入新必需命令或改变调用约定，同时更新 `contract` 和两端启动校验，不能只改 Rust。仅增加可选 HTTP 字段不强制提升 HTTP 协议版本。

## 6. PWA 和安卓的共同体验方案

### 6.1 页面不新建大框架

PWA 和安卓当前主要页面保持原来的页面骨架。

- 主页仍然是“此刻”
- 搜索仍然是“搜索”
- 曲库仍然是“曲库”
- 榜单仍然是“榜单”
- 更多仍然是“更多”
- 播放器仍然位于当前主页和底部播放条

手机底栏顺序固定为「此刻、曲库、榜单、更多」，右侧仍是独立搜索圆钮。保留原 Dock 的收拢、滑动选择、安全区和搜索键盘行为。封面、主标题、歌词、进度条、五个主控、底部工具行的位置沿用 PWA 当前本机播放页。保留水面、金鱼、跟随封面取色和减少动效的既有处理。不要增加模式标题、锁头、说明横幅、禁用的设备按钮或空卡片。

两个手机端共用以下任务路径。每条路径先实现网页，再用同一份虚构曲库在安卓重放。无需将 Windows 桌面排版搬到手机。

| 任务 | 两端相同的动作和结果 | 返回位置 |
| --- | --- | --- |
| 在曲库继续听 | 曲库 → 歌单 → 点第 3 首。高亮第 3 首，底栏同步，下一首是第 4 首 | 点底栏封面进「此刻」，返回仍在原歌单第 3 首附近 |
| 搜一首放到下一首 | 搜索 → 输入歌名 → 歌曲更多 → 下一首播放。当前歌不断，短提示「已加入下一首」 | 关闭菜单，保留关键词、筛选和滚动位置 |
| 看歌词并换版本 | 此刻 → 点歌词定位 → 点音质 → 选择版本。成功则沿用当前位置和队列，失败保留原版本 | 关闭弹层回到同一首，避开播放器重挂载 |
| 想听刚才那首 | 此刻 → 历史图标 → 最近播放 → 点歌曲。按一次明确选歌处理 | 收起抽屉，返回此刻。更多里的同名入口打开同一个抽屉 |
| 睡前播放 | 此刻 → 定时图标 → 30 分钟后暂停。原位显示已开启状态 | 切到其他页面倒计时继续，到点只暂停本机 |

### 6.2 主页的保留和替换

现有播放器区域全部保留。

- 封面
- 歌曲名和歌手
- 歌词
- 进度
- 播放控制
- 音质
- 音效
- 收藏
- 热评
- 历史

纯听模式替换家庭相关内容。

| 现有内容 | 纯听模式内容 |
| --- | --- |
| 主控下方的设备胶囊 | 显示当前音乐来源，如「我的收藏」「晚风歌单」「搜索结果」。点击返回来源并定位当前项 |
| 主控行原队列键 | 保留原位置、数量和「播放列表」弹层，不在同一行再放第二个队列键 |
| 接力切换键 | 原位替换为「睡眠定时」，尺寸、描边、激活态沿用相邻工具按钮 |
| 点歌记录键 | 原位打开「最近播放」，按日期显示本账号在本设备播放过的音乐 |
| 设备状态、语音提示和流转 | 不创建这些区域。播放错误仅在原提示位显示，空闲时引导选歌 |
| 其他页面底部迷你播放条 | 封面、标题、播放和下一首保持原位。原切换输出位置用于打开「播放列表」 |
| 桌面网页侧栏 | 复用原点歌记录容器，顶部切换「接下来 / 最近播放」，优先展示接下来。原试一句位置改为搜索音乐 |

**来源胶囊的回退顺序。** 保存来源类型、稳定标识、显示名称、筛选和选中项引用。专辑、歌手、歌单、榜单、收藏优先返回对应详情。搜索返回原查询和筛选，不凭歌名重新猜。正在播放但无明确来源时，本地曲目优先进入当前专辑或歌手页，在线曲目直达搜索该歌手/专辑；未在播放或无上下文信息时显示「随机听听」，点击一键触发全曲库随机播放（避免与底部「曲库」标签重复）。播放列表只从主控行的队列键打开。胶囊单行省略，辅助阅读报全名，禁止挤走定时和历史键。

**定时器。** PWA 与安卓统一用「睡眠定时」弹层，提供 15、30、45、60 分钟后暂停，沿用 Windows 已有档位。只保留一个截止时间，重复选择替换。再次打开显示剩余时间和「取消定时」。到点仅对原账号当前本机播放执行暂停，保留歌曲和进度，已暂停则直接结束。切歌继续计时，退出、停止并清空、换服、切换模式时取消。安卓由播放服务计时，网页在恢复执行、媒体事件和自动续歌前核对截止时间。浏览器冻结期间可能延迟，不承诺后台准点。冷启动不恢复过期定时。

### 6.3 共同的播放上下文

PWA 和安卓需要使用同一份语义模型。

```text
LocalPlaybackContext
  mode
  currentTrack
  queue
  currentIndex
  positionMs
  durationMs
  isPlaying
  isBuffering
  playMode
  listName
  playlistId
  sessionMs
  canSeek
  isDownloaded
  error
```

下表给出状态来源。`LocalPlaybackContext` 是界面读取的视图，不再复制一份可写队列。

| 语义 | PWA | 安卓 | 判定规则 |
| --- | --- | --- | --- |
| 使用模式 | session 顶层 `experience` | `currentMe` 解析后的体验状态 | 与循环播放的 `mode` 分开命名 |
| 当前项、顺序、位置 | `hereSong(h)`、`h.songs`、`h.i` | `PlaybackSnapshot.currentTrack`、`queue`、`currentIndex` | 用稳定歌曲引用识别，不用标题和分页下标 |
| 实际进度 | `hereSounding(h).read`、媒体 `currentTime` | `PlaybackStore.clock`、ExoPlayer 位置校准 | 进度条、歌词、锁屏共用音频时钟。拖动值只做预览 |
| 播放意图与实际播放 | `h.on`、`h.waiting`、`playing` 事件 | `playWhenReady`、`isBuffering`、`onIsPlayingChanged` | 缓冲不记历史，播放成功以本机引擎确认为准 |
| 队列来源及进度 | `h.list`、`playlist_id`、`session_ms` | `PlaybackController` 当前歌单和会话，补可读来源信息 | 单独保留来源路由，不能把远端队列标题当作来源 |
| 可定位与离线 | `seekable`，无持久离线下载 | 引擎可定位状态，`AudioCacheManager` 完整文件命中 | 无能力时不提供无效操作，不用「缓存中」冒充「已下载」 |
| 循环模式 | `order / loop / shuffle / one` | `Sequential / Loop / Shuffle / RepeatOne` | 顺序、列表循环、随机、单曲循环。显示顺序和实际下一首一致 |

### 6.4 共同操作语义

| 操作 | PWA | 安卓 |
| --- | --- | --- |
| 播放歌曲 | `playHere` 或 `playListHere` | `PlaybackController.playTrack` 或 `playQueue` |
| 暂停和继续 | `here.toggle` | `PlaybackController.togglePlayPause` |
| 上一首和下一首 | `here.previous`、`here.next` | `PlaybackController.prevTrack`、`nextTrack` |
| 加入下一首 | `playHere(song, 'next')` | `PlaybackController.enqueue(..., next = true)` |
| 加入队尾 | `playHere(song, 'last')` | `PlaybackController.enqueue(..., next = false)` |
| 队列排序 | `here.moveUpcoming` | `PlaybackStore.moveQueueItem` |
| 仅保留当前曲目 | `here.clearUpcoming` | 复用 `QueueSheetContent.onKeepCurrentOnly`，原子保留当前项和位置 |
| 播放模式 | `here.mode` | `PlaybackController.cyclePlayMode` 同步排列与模式 |
| 拖动 | `here.seek` | `PlaybackController.seekTo` |
| 恢复进度 | `here` 的本地状态和歌单进度 | `PlaybackStore` 和服务器歌单进度 |

### 6.5 纯听模式下的输出模型

PWA 纯听分支的目标常量是 `HERE`，仅在共用组件必须接收目标时构造本机数据，`song`、`playing` 和 `waiting` 全部从当前播放状态计算。禁止用固定 `true` 伪造正在播放。`useOnNow` 的歌曲高亮和 `NowBar` 只看本机。全功能分支保持原 `useOutputs`、`useStage` 和输出选择算法。

安卓的 `NetworkRepository.outputTargets` 在纯听模式下只返回 `OutputKind.Local`。

安卓 `PlaybackController` 在纯听模式下必须满足以下条件。

- `outputTargetId` 始终是 `"local"`
- 不启动 `restartRemoteObserver`
- 不调用 `getOutputs`
- 不调用 `handoffToRemote`
- 不调用 `queueRemote`
- 不调用远端控制接口
- 不根据远端 SSE 修改本机播放状态

Web 纯听播放入口可向 `playOn` 显式传 `HERE` 或直接调用本机函数。`here.ts` 的 `playHere`、`playListHere`、`playOnlineHere` 均会调用 `lookAt('here')`，纯听必须跳过这次写入。`ear.ts` 中 `trackferry.speaker`、`trackferry.play-output` 原值保持不动。显式远端操作和过期回调按第 4.5 节处理。

### 6.6 PWA 的实时连接

`web/src/live.ts` 当前通过 `useLive` 的订阅建立 SSE。

纯听模式下有两层保护。

第一层是组件不订阅家庭流转状态。

- `Home.tsx` 不读取家庭 `flows`
- `Search.tsx` 不读取家庭 `flows`
- `Dock.tsx` 不根据家庭设备状态计算 NowBar
- 纯听组件树不挂载会订阅 `useLive` 的输出分支，同时检查 `onNow.ts`、`SpeakerChip`、`SwitchOutput`、`Play`、`Ears` 和 `Queue`。用不同子组件分别调用 Hook，不能在同一组件内按模式改变 Hook 顺序

第二层是 `web/src/live.ts` 增加显式开关。

建议增加。

```ts
export function setRemoteLiveEnabled(enabled: boolean): void
```

关闭时必须完成以下动作。

- 关闭现有 `EventSource`
- 清空家庭流转状态和 pulse
- 不启动重连计时器
- 后续没有订阅者时保持关闭

切回全功能后由 `App.tsx` 恢复现有按需订阅。清除旧重连、延迟关闭及 `pulse` 合并计时器。避免 `StrictMode` 二次挂载导致重复订阅。初始化按身份分支，纯听不执行 `loadData` 中的 `api.devices()`、`api.xiaomi()`、`monitorTV()` 和 `seedPublicURL()`，也不进入 `welcome`。保持原全功能分支需要的 `data` 就绪条件，不能靠虚构已关联的小米账号跳过加载。

`nav.ts` 会将电视深链解析成带 `id` 的 `home`。在挂载页面、`lookAt(tvTarget(...))`、导航和浏览器前进后退前校验路由。纯听收到家庭旧链接时用 `replaceState` 回「此刻」，不留返回循环。已安装 PWA 的旧「音箱」系统快捷方式也按此处理，不改全功能 manifest。旧安卓 WebView 继续使用网页及现有媒体桥，验证 `WebActivity.kt` 返回键、锁屏、页面重载和安全区。

### 6.7 安卓的实时连接

`LiveEventClient` 不需要重写协议，只需由 `NetworkRepository` 控制是否启动。

纯听模式下。

- `TrackFerryApp.refreshCurrentMe()` 得到 `local_player` 后，不调用 `liveClient.ensureRunning()`
- `MainApp` 不打开远端输出抽屉
- `PlaybackController` 不创建远端观察协程
- 模式切换到 `home_control` 后再启动实时客户端
- 退出账号或权限降级时立即关闭实时客户端

同时拦截 `NetworkRepository.syncLibrary` 完成后直接调用的 `liveClient.ensureRunning()` 和 `apiService.getOutputs()`，只改 `refreshOutputs()` 会漏掉冷启动。`LiveEventClient.stop()` 要取消当前网络读取和重试，清掉 `LiveSnapshot`。`KeepAliveTabSlot` 缓存的旧页面、`SheetRoute.Output`、`SwitchOutput` 及其待执行回调一起清理。保留本机 Media3 服务、音频焦点和系统控件。更新状态按第 5.6.1 节处理。

### 6.8 搜索和曲库的播放入口

| 页面 | 纯听内容与操作 | 两端共同验收点 |
| --- | --- | --- |
| 搜索 | 保留标题、输入框和筛选。原右上胶囊换成「最近播放」。保留「最近搜过」，把「最近送过」换成最近播放的前几项 | 点击歌名开播，点击歌手或专辑看详情。切换条件时丢弃旧结果。无结果显示「换个歌名或歌手试试」 |
| 曲库 | 歌曲总数右侧同一行放「随机播放」，直接使用曲库状态和 `library_random`，不占独立行。保留搜索、收藏、歌单、全部歌曲、歌手和专辑 | 空库收起随机操作，搜索框不被挤压。下钻返回保留页码、排序和滚动位置 |
| 歌单、专辑、歌手 | 保留原封面、文本、播放和列表结构。详情页原选设备位有队列时显示「播放列表」，无队列时自然收起 | 点击「继续播放」才应用共享进度，点某一首从该首开始。管理按钮按 `read_only`、`can_manage` 和已有权限显示 |
| 榜单 | 原排名、筛选与可播范围不变。缺歌点开搜索，保留榜单选择 | 顺序连播不打乱名次，不出现转发设备或取流确认提示 |
| 更多 | 原主题胶囊和列表样式不变。依次为「最近播放」「播放设置」「音质与音效」「我的账号」「关于」 | 播放设置含睡眠定时和歌词偏好。安卓已有下载入口在账号行前保留，网页不显示不可用的下载项 |
| 我的账号 | 仅保留本人资料、更名、改密、登录设备管理、退出。可切换者在纯听内显示「使用模式」 | 登录设备仅管理凭据，不显示家庭输出。锁定者无模式选择、灰锁或申请权限提示 |
| 关于 | 品牌、版本、安装与下载、赞赏进度、同路人、交流群、支持码和作者署名 | 正常页面宽度展示，同路人返回关于。更新权限服从当前身份，不挂载家庭管理面板 |

歌曲「更多」统一按「下一首播放、加入队尾、收藏或取消收藏、添加到歌单、查看专辑、查看歌手、其他版本、下载」排列。按真实数据和能力省略不可用项。保留现有菜单键和长按入口，不能要求长按才能完成操作。下载只在有实际文件能力的平台出现，和向 NAS 转存分开。

复用 `Sheet.tsx` 与 `GlassBottomSheet`。打开二级页后，系统返回、网页返回或关闭动作一次只退出一层。输入法打开时先退出输入法。关闭后恢复触发处焦点和列表位置。播放不强制跳出搜索或曲库。实际播放后直接更新高亮和底栏，不显示「已送往本机」。入队、移除和失败才用短反馈。

检查 `servers-said.ts`、`AddTo.tsx`、`Acquire.tsx`、`QualityCard.tsx`、`Sheets.kt` 和安卓设置页的自动请求。纯听只加载本页必要音乐数据，不允许先请求管理接口再吞掉 `403`。歌词偏移按原权限落库，无写权限时在本设备记偏好，不提升成员权限。

### 6.9 纯听模式的入口

日常切换在设置里完成。点击打开原位弹层，取消或返回保留设置位置，成功保存后回到「此刻」。旧服务端及锁定用户都不显示切换操作。

| 平台 | 全功能入口 | 纯听内切回 |
| --- | --- | --- |
| 浏览器、PWA、安卓 WebView | 设置 → 播放 → 使用模式 | 更多 → 播放设置 → 使用模式，或从我的账号进入 |
| 安卓原生 | 更多 → 设置 → 播放 → 使用模式 | 更多 → 播放设置 → 使用模式，或从我的账号进入 |
| Windows | 设置 → 播放 → 使用模式 | 设置 → 播放 → 使用模式 |

保留网页 `/#/experience`、`/#/experience/members`、安卓长按桌面图标和 Windows 开始菜单的快捷方式。验收必须从普通设置进入，确认无需退出账号、输入地址或重启客户端。

登录前提供同名「使用模式」作为无系统快捷方式时的兜底，只在未登录界面提供，不影响已登录全功能页面。普通登录和自动恢复均不弹选择页。未登录只记下一次性的页面目的地，鉴权后再读取权限。不得把凭据、账号或待保存的模式写进链接、Intent 或命令行。外部入口只能打开页面，绝不直接写设置。共享 Cookie 的浏览器切换影响所有同会话标签，独立 Cookie 必须在对应容器内操作。

**选择页。** 标题「使用模式」。沿用已有单选分组，当前项有勾选和可访问的选中状态。选择「纯听模式」时说明「只在这台设备上听歌」，选择「全功能模式」时说明「使用账号已获授权的全部功能」。按钮为「取消」「保存」，未修改时保存不可用。保存中保留页面并防止重复点击，失败后保留待选项并允许重试。成功后进入对应模式「此刻」。锁定账号打开链接直接进入纯听，旧服务端处理见第 5.4 节。

全功能管理员从「设置 → 设备与安全 → 家庭成员」打开「成员播放权限」。Windows 与「家庭成员」并列。弹窗列出成员名称、当前策略和停用状态，提供「添加成员」和第 4.1 节的两个单选项。保存锁定前提示「该成员所有已登录设备将切换到纯听模式，家里正在播放的音乐会继续。」选择「取消」不写入，选择「确认」提交。解除后提示「已允许自由切换，各设备仍保持纯听模式」。管理员自身策略只读。普通成员直达授权子页退回可用入口，不请求用户列表。

沿用以下页面的表单控件、字段校验和风格，仅在新入口组合。不能直接挂载会加载家庭设备的整个设置页。

- 网页参照 `web/src/components/FamilyMembers.tsx`，在路由解析入口处理新路径。
- 安卓参照 `ui/FamilyManager.kt`，选择页与 PWA 的选项顺序、说明、保存和返回语义一致。
- Windows 参照 `Pages/SettingsPage.Family.cs`，在独立对话框内完成同一流程。

### 6.10 Windows 的协调处理

Windows 不与 PWA 和安卓共用相同布局，因此只对齐播放语义。

纯听模式下。

- `CoreMusicRepository.GetOutputTargetsAsync` 只返回本机目标
- `PlaybackStore.ActiveOutputTarget` 固定为本机
- `MainWindow` 的输出胶囊原位显示当前来源，遵循第 6.2 节。保留既有音效、定时、音量、队列和本机声卡选择，不显示单项设备菜单
- `DiscoverHomePage` 中 `DevicesPanel` 原位切换「接下来」与「最近播放」。待播曲目按实际顺序展示，「查看完整队列」打开现有队列。最近播放按天分组，展示封面、歌名、歌手和播放时间，清空需确认。空列表显示品牌鱼与「去曲库选歌」，保持左右栏宽度与下方内容位置
- 托盘、Mini Player、桌面歌词、快捷键继续操作本机
- 不启动家庭实时流
- 不读取远端快照

`AppServices.ConnectServerAsync` 等待 `GetClientMeAsync` 后再决定是否调用 `StartLiveStreamAsync`。`RenderHomeDevicesAsync`、首页刷新、沉浸页、表格右键、专辑和歌单详情都要独立检查，不得绕过仓储直接调用 `GetSpeakersAsync`。`PlaybackStore` 按 `OutputTargetKind.LocalDesktop` 识别本机，兼容现有 `local` 与 `local-desktop`。切入时恢复 `_savedLocalQueue` 或 `_savedLibraryQueue` 及其游标，用音频引擎校正进度。禁止将 `HandoffCurrentToTargetAsync` 当作回到本机的操作。

主窗口、Mini Player、桌面歌词、托盘、快捷键和 SMTC 必须绑定同一队列与音频时钟。应用升级恢复与普通冷启动分开，避免把 `RestoreAfterUpdateAsync` 中的自动播放分支用于冷启动。Windows 全功能模式保持原菜单、设备抽屉、更新和激活逻辑。

## 7. 播放器体验细节

### 7.1 首次使用

保持「此刻」舞台高度和主控位置，沿用已有金鱼、封面占位和短提示。空闲时不显示虚构专辑、假进度或无意义的音频参数。

| 状态 | 显示和动作 |
| --- | --- |
| 首次使用，有曲库且无队列 | 金鱼、标题「今天听点什么？」、原位「随机播放」「去曲库」。只有用户明确点播放才出声 |
| 有暂停现场 | 显示上次封面、歌名、歌手和真实进度，主键为「继续播放」，点一下接着听 |
| 正在同步 | 有本地目录就先显示，空目录显示「正在读取曲库」，只在确认零首后显示空库 |
| 无曲库但允许线上搜索 | 「曲库里还没有歌」和「去搜索」。无可用音源时提示「请联系管理员接入曲库」，管理员可通过独立入口切回全功能 |
| 缺封面、歌词或音质 | 使用现有缺省封面，歌词区显示「暂无歌词」或纯文本。未知音质不虚标，不阻塞播放 |
| 点歌后正在准备 | 立即响应点按，主控原位等待，允许暂停或再次选歌。实际播放后才开始推进歌词和进度 |

### 7.2 冷启动恢复

启动顺序统一如下。

```text
确认当前实例、账号、有效模式，或进入受限离线恢复
→ 检查本机是否已有同账号的活动媒体会话
→ 无活动会话时读取本地播放器状态
→ 恢复当前设备的队列和播放位置
→ 恢复音质、音效和播放模式
→ 显示暂停状态
→ 后台同步曲库、歌单和收藏
```

禁止应用启动时自动发声。

安卓 Activity 重建、Windows 窗口重新激活和网页从后台恢复时，若已有同一账号的活动媒体会话，直接绑定实时状态。禁止用磁盘旧快照覆盖正在播放的歌曲、创建第二个引擎或重复写入历史。

**保存结构。** 纯听按 `server_id + user.id + 当前客户端的本地存储空间` 分区，内含 `schema_version`、队列修订号、原始顺序、实际顺序、稳定曲目引用、当前索引、位置毫秒、来源和播放模式。必须能恢复随机前顺序及已插入的歌曲。只保存必要展示元数据和不可逆推出凭据的曲目标识，不保存音频地址、令牌、文件绝对路径和家庭设备数据。读取时重新解析取流地址。

**写入时机。** 增删、排序、换歌、暂停、定位完成和进入后台立即保存。播放中每 5 秒最多更新一次位置，队列仅在修订号变化时写入，不在每帧重写整表。网页纯听使用 IndexedDB 事务，原生使用已有本地存储或临时文件原子替换。多标签只有实际拥有本次播放的标签写进度，旧修订号不得覆盖新队列。存储不足时本次播放继续，提示「本次播放进度可能无法保存」，不静默截断成长队列的一小段。

**恢复优先级。** 活动引擎 → 同账号有效本机快照 → 空闲。只在用户点歌单的「继续播放」时读取共享 `resume`。当前位置用稳定引用与原始位置交叉校验，歌曲已移除时选下一首可用歌并保持暂停，全部失效则进入空闲。不得把无归属的旧全局队列或上个账号的搜索词迁入纯听。离开纯听后保留本机在播现场，不能重写全功能设备偏好。

`internal/store/playlist_progress.go` 以歌单为键。已有共享进度规则必须保留，纯听也会更新明确开启记忆的歌单。用新的 `session_ms` 和递增的 `sampled_ms` 防旧写入，自动跟歌不回写原歌单。个人播放历史、设备队列和共享歌单进度是三个不同的数据集合。纯听不提供隐身承诺。

### 7.3 播放失败

播放失败时保留当前歌曲和队列，错误展示在当前播放器区域。

以下为端上展示分类，不要求改动原有服务端错误名。

| 分类 | 文案 | 动作 |
| --- | --- | --- |
| `offline` | 暂时连不上服务器 | 保留位置，重连后可继续。原生端可查看已下载 |
| `no_audio` | 这首歌暂时放不了 | 提供「换版本」或「下一首」，没有可用选项时提供「重试」 |
| `stream_error` | 播放中断了 | 重试沿原位置取流，重新解析失效地址。用户已暂停时不自动恢复 |
| `decode_error` | 这台设备暂时无法播放这个版本 | 有可用替代音质才提供重选，禁止无限重试 |
| `permission` | 播放权限已更新 | 仅在用户确实遇到受限操作时提示一次，刷新身份，不能把普通歌单 `403 list_locked` 当成模式变化 |

手动选歌失败时保留选择和前后队列，不静默跳到另一首。自动续歌遇到不可播项可按实际队列顺序跳过，最多连续检查 5 个不同条目或一轮内剩余项，以先达到者为准。离线、未授权、顺序播放到尾或单曲循环遇错立即停在可重试状态。旧请求的失败不覆盖新歌。

纯听模式不要出现“音箱没有回应”“接管失败”“设备未确认”等全功能文案。

### 7.4 断网

PWA 当前只能在已有浏览器缓存或已打开音频流的范围内继续播放。第一阶段不扩展浏览器离线下载系统，避免把 PWA 的 Service Worker、Cache Storage 和音频 Range 缓存混成一个大改动。

第一阶段行为如下。

- 当前音频流已经可播放时尽量继续播放
- 已存在本地队列和元数据时继续显示
- 未取到音频的下一首显示连接错误
- 恢复连接后允许重新加载

安卓和 Windows 保留现有本地缓存和下载能力。

- 已完整缓存的歌曲继续播放
- 当前队列继续保留
- 连接恢复后重新同步歌曲信息
- 不因断网清空队列

只有本地仍有同一实例和账号的有效身份记录且没有明确注销或撤销时，才能离线恢复该分区数据。已知离线只允许本机操作，切换至全功能必须在线确认。原生端按实例、账号、曲目、媒体版本和音质验证完整文件，不能拿半个 Range 缓存冒充完整下载。恢复网络先核验身份，再同步曲库与当前元数据，不重置播放头。无网时无法收到服务端即时撤销，重连后若 `401` 立即停止旧会话。

### 7.5 播放历史

第一版在三端分别保存当前设备、当前账号的纯听历史。复用「历史」入口，只读独立分区。每条保存曲目引用、标题、歌手、封面引用、来源和实际起播时间。按本地自然日倒序，连续同曲合并，默认保留最近 200 条。支持清空并确认，清空不动队列、收藏和共享进度。空态显示「听过的歌会留在这里」和「去曲库」。

- PWA 在当前 `loadID` 首次 `playing` 时写入，不能根据搜索点击、`playOn` 返回或 `play` 事件提前写入。搜索词也按账号分区。
- 安卓在 `onIsPlayingChanged(true)` 校验当前媒体项后写入。现有 `recordPlayHistory` 的准备阶段调用不得让纯听重复记账，`HistorySheetContent` 不再拉口令记录。
- Windows 在当前播放请求对应的本地引擎确认出声后写入，不能用 `CurrentTrackChanged`、SMTC 元数据变动或更新恢复快照替代。

每次有效起播使用独立播放标识去重。暂停继续、缓冲恢复、拖动、重组、恢复页面和失败重试不重复计数。失败、预载、仅查看详情、远端播放都不生成记录。历史和共享歌单分开保存，本期不增加服务端历史表。

### 7.6 播放队列

纯听模式继续使用现有队列规则。

- `design/list-rules.json` 是唯一规则来源
- PWA 使用 `web/src/playlist.ts`
- 安卓和 Windows 使用 `native-core`
- 不使用音箱远端队列窗口
- 本机队列允许使用完整 `max_queue`
- 单曲后的跟歌规则保持现有 `follow`

当前规则是「接下来」每页 60、全部歌曲每页 50、单曲随机跟歌最多 500、队列上限 20,000。实现读取生成常量。`push_most` 只适用于远端推送。不得把 `internal/api/play.go` 的 `maxSongs`、远端接力分页或曲库预览页当成本机队列上限。

| 操作 | 两端统一结果 |
| --- | --- |
| 单曲播放 | 先播指定歌曲，按服务端 `GET /api/here?source=random` 结果一次追加去重后的自动项。手动排歌先于自动项。换歌后旧跟歌响应失效 |
| 从列表第 N 首开始 | 先排除不可播项，用曲目引用重新定位，不能沿用过滤前下标。歌单只有一首也保持歌单身份，不接随机歌。按顺序播放一次的列表结束即停 |
| 上一首 | 可定位且已过 4 秒时回到当前曲开头，其他情况按现有列表规则取上一首。暂停下定位保持暂停 |
| 下一首与队尾 | 当前项重复入队不动。待播中已有同曲时移动到指定位置，不复制。队尾指手动项末尾、自动项之前。空队列时按明确点播处理 |
| 调整顺序 | 「调整顺序」只操作当前之后的待播项，支持上移、下移，触控拖动同样提交一次移动。拖动取消不改队列。当前歌和播放位置不变 |
| 移除与停止 | 移除当前项后选择下一可用项并保持播放或暂停意图。移除最后一项进入空闲。「仅保留当前曲目」不重播，不触发跟歌。「停止播放」清空本机队列和恢复记录，保留历史 |
| 随机与循环 | 开随机当前项排第一，关闭恢复原顺序和插入关系。只在列表循环时把已播项接到「接下来」末尾。按键下一首与自然放完分开处理 |
| 定位、版本和音质 | 拖动时预览，松手才发起定位，不可定位时不假跳。换版本保留当前队列位置及播放意图，时长变短则截到有效范围。选择失败不丢原曲 |

对照 `web/src/playlist.ts` 的 `putNext`、`here.ts` 的 `automatic` 和安卓 `PlaybackStore.enqueue` 的 `unique` 行为。若已有实现不同，先为纯听建立同一组输入和期望，再用独立适配或新增命令对齐。新增原生队列行为先补 `native-core/testdata/queue.json` 或共享播放用例，不改全功能既有行为。大队列按页展示和加载元数据，不一次渲染 20,000 行。

## 8. 实现阶段

### 开工顺序

先读 [贡献规则](../CONTRIBUTING.md)、[架构](architecture.md)、[设计一致性规范](../design/parity/README.md) 和 [安卓约定](../android-native/AGENTS.md)。修改原生实现、服务端接口或播放规则前执行 `scripts/setup-hooks.sh`。记录当前 `git status --short`、工作区基线和已有失败，不能重置他人的改动。以下清单均以仓库根目录为起点。

| 工作包 | 前置条件 | 可交付结果 | 退出条件 |
| --- | --- | --- | --- |
| 0 基准 | 当前工作区 | 全功能的截图、元素、请求与播放序列基线，虚构账号及曲库 | F01 至 F03 可重复执行，原基准不变 |
| 1A 服务端 | 0 | 先写迁移、接口、并发与拒绝用例，再实现策略和两套鉴权 | S01 至 S06 通过，服务端独立具备约束力 |
| 1B 共享契约 | 1A 确定响应形状 | OpenAPI、Go 输出样本、Rust 向量、Kotlin 和 C# 实际调用 | 两端可正确识别三种合法组合、旧实例和异常输入 |
| 2 与 3 手机双端 | 1A、1B | 按下表每次交付一个页面或弹层，PWA 先量取，安卓逐项跟进 | 每一行的截图、状态、操作序列与禁止请求断言通过 |
| 4 Windows | 1A、1B，可与手机端并行 | 启动、播放、队列摘要、快捷方式、系统媒体接入 | W01、W02 与共用播放用例通过 |
| 5 发布验收 | 以上全部 | 管理授权闭环、异常回归、实际客户端构建及发布说明 | 所有适用场景有结果，未验证项逐条列出 |

手机端每次只做表内一个交付单元，阶段 2、3 交替执行。先读该页面引用的网页子组件、样式和调用方，再复刻安卓。每次保留一对截图、对应 `spec` 差异、交互记录和测试结果。禁止先改完全部 PWA 再让安卓凭截图猜行为。

| 顺序 | PWA 代码，位于 `web/src/` | 安卓代码，位于 `com/trackferry/nativeapp/` | 验收 |
| --- | --- | --- | --- |
| 01 身份和模式选择 | `App.tsx`、`nav.ts`、`session.tsx`、`pages/Auth.tsx` | `MainActivity.kt`、`TrackFerryApp.kt`、`ui/ConnectScreen.kt` | F01、S02、M01 |
| 02 纯听启动和底栏 | `live.ts`、`ear.ts`、`onNow.ts`、`components/Dock.tsx` | `data/NetworkRepository.kt`、`network/LiveEventClient.kt`、`ui/MainApp.kt` | M01、M02、M10 |
| 03 此刻 | `pages/Home.tsx`、`components/Speaker.tsx` 的 `HereButtons`、`components/Lyrics.tsx` | `ui/HomeScreen.kt`、`player/PlaybackController.kt` | M02、M03 |
| 04 详情与队列 | `components/Queue.tsx`、`playlist.ts`、`here.ts` | `ui/Sheets.kt` 的 `QueueSheetContent`、`player/PlaybackStore.kt` | M04、M05 |
| 05 搜索和歌曲菜单 | `pages/Search.tsx`、`components/TrackMenu.tsx`、`components/EntryMenu.tsx`、`components/AddTo.tsx` | `ui/SearchScreen.kt`、`ui/Sheets.kt` 的歌曲菜单与歌单选择 | M06 |
| 06 曲库和详情 | `pages/Library.tsx`、`components/Play.tsx`、`playback.ts` | `ui/LibraryScreen.kt`、`ui/LibraryDetailPages.kt` | M03、M07 |
| 07 榜单 | `pages/Charts.tsx` | `ui/ChartsScreen.kt` | M07，只用假响应 |
| 08 历史、定时和更多 | `pages/More.tsx`、`components/Sheet.tsx`、纯听设置组合 | `ui/MoreScreen.kt`、`ui/Sheets.kt`、`player/TrackFerryPlaybackService.kt` | M08、M09 |
| 09 账号及授权 | 播放设置和家庭成员弹层 | 播放设置和家庭成员弹层 | S02、S03、M10 |

### 阶段 0 设计冻结和基准

目标是确认全功能模式没有行为变化。

工作内容如下。

- 记录当前 PWA home、search、library、more 的截图和 parity 数值
- 记录安卓对应页面的 `SpecParityTest` 结果
- 补充全功能模式的远端输出、接力、SSE 和播放回归用例
- 确认当前工作区已有未提交改动不被覆盖

完成标准如下。

- 改动前基准有可复现结果，已有差异单独保存，禁止改写参考图掩盖差异
- 全功能流程的请求清单有记录
- PWA 与安卓共享第 6 节逐屏交互和第 9.7 节的同一组验收数据

### 阶段 1 服务端体验权限

修改范围如下。

- `internal/store/migrations/0023_playback_experience.sql`
- `internal/store/users.go`
- `internal/store/admin.go`
- `internal/store/client.go`
- `internal/api/principal.go`
- `internal/api/api.go`
- `internal/api/client.go`
- `internal/api/client_auth.go`
- `internal/api/users.go`
- `internal/api/live.go`、`internal/api/client_update.go`、`internal/api/library.go`
- 建议新增的 `internal/api/experience.go` 和 `internal/store/experience.go`
- `internal/api/client_music.go`
- `internal/api/control.go`
- `internal/api/play.go`
- `internal/api/queue.go`
- `internal/api/tv_speaker.go`
- `docs/openapi-client-v1.yaml`
- `docs/api.md`、`native-core/crates/tf-core/src/models.rs`、`native-core/crates/tf-core/src/client_policy.rs` 及两端桥接与调用方

测试范围如下。

- 旧数据库迁移后默认仍是全功能
- `local_only` 无法切换到全功能
- `switchable` 可以切换
- 纯听模式远端命令、快照及家庭 SSE 被拒绝。两个列表按第 5.6 节返回空数组，原角色拒绝仍优先
- 本机歌曲、歌词、封面、同步和下载仍然可用
- 管理员可选择纯听，固定脚本令牌保持原有系统权限
- 成员停用、删除和重置密码仍然立即失效

### 阶段 2 PWA 状态隔离

修改范围如下。

- `web/src/api.ts`
- `web/src/permissions.ts`
- `web/src/session.tsx`
- `web/src/App.tsx`
- `web/src/live.ts`
- `web/src/outputs.ts`
- `web/src/ear.ts`、`web/src/onNow.ts`、`web/src/here.ts`、`web/src/nav.ts`。`output-rule.ts` 只做回归验证
- `web/src/playback.ts`
- `web/src/pages/Home.tsx`
- `web/src/pages/Search.tsx`
- `web/src/components/Dock.tsx`
- `web/src/components/TrackMenu.tsx`
- 建议新增 `web/src/experience.ts`、`web/src/pages/Experience.tsx`、`web/src/local-player/`。新样式由纯听根容器限定，不覆盖 `app.css` 默认选择器

实现要求如下。

- 全功能模式走原有分支，不改变组件输出
- 纯听模式停止家庭 SSE
- 纯听模式的 `outputs` 只返回 `HERE`
- 播放入口自动走 `playHere`
- 搜索和曲库不再显示“播放到”选择器
- 主页不请求 observer、commands、takeover runs 和音箱 sources
- 模式切换后刷新 session、输出、主页和播放器状态
- 纯听忽略旧 localStorage 中保存的远端目标，实际目标固定 `HERE`，不改写原值

### 阶段 3 安卓与 PWA 对齐

修改范围如下。

- `android-native/app/src/main/java/com/trackferry/nativeapp/model/Models.kt`
- `android-native/app/src/main/java/com/trackferry/nativeapp/network/ClientApiService.kt`
- `android-native/app/src/main/java/com/trackferry/nativeapp/TrackFerryApp.kt`
- `android-native/app/src/main/java/com/trackferry/nativeapp/data/NetworkRepository.kt`
- `android-native/app/src/main/java/com/trackferry/nativeapp/player/PlaybackController.kt`
- `android-native/app/src/main/java/com/trackferry/nativeapp/player/PlaybackStore.kt`
- `android-native/app/src/main/java/com/trackferry/nativeapp/ui/MainApp.kt`
- `android-native/app/src/main/java/com/trackferry/nativeapp/ui/HomeScreen.kt`
- `android-native/app/src/main/java/com/trackferry/nativeapp/ui/Sheets.kt`
- `android-native/app/src/main/java/com/trackferry/nativeapp/ui/MoreScreen.kt` 和独立的纯听设置、成员权限及历史组件
- `android-native/app/src/main/AndroidManifest.xml`、`MainActivity.kt`、应用快捷方式资源、媒体通知与桌面小组件入口

实现要求如下。

- `ClientMeInfo` 解析体验权限和当前模式
- 只在第 5.4 节规定的旧实例兼容条件下保持全功能
- 纯听模式不启动 `LiveEventClient`
- 纯听模式不请求 `/api/client/v1/outputs`
- `OutputTarget` 只保留 `Local`
- 播放页维持现有结构和尺寸
- 所有需要增加或修改的元素使用现有 `DesignTokens`
- 新元素使用与网页对应的 `spec` id
- 模式切换后清理远端观察协程和远端快照
- 权限降级后自动切回本机并停止远端观察

### 阶段 4 Windows 接入

修改范围如下。

- `windows-native/src/TrackFerry.CoreBridge/Models/MultiUserModels.cs`
- `windows-native/src/TrackFerry.CoreBridge/Data/ITrackFerryApiClient.cs` 及对应沙盒实现
- `windows-native/src/TrackFerry.CoreBridge/Data/HttpTrackFerryApiClient.cs`
- `windows-native/src/TrackFerry.CoreBridge/Data/CoreMusicRepository.cs`
- `windows-native/src/TrackFerry.CoreBridge/State/PlaybackStore.cs`
- `windows-native/src/TrackFerry.Desktop/Services/AppServices.cs`
- `windows-native/src/TrackFerry.Desktop/MainWindow.xaml.cs`
- `windows-native/src/TrackFerry.Desktop/Pages/DiscoverHomePage.xaml.cs`
- `windows-native/src/TrackFerry.Desktop/App.xaml.cs`、`MainWindow.xaml`、`Pages/DiscoverHomePage.xaml` 的纯听模板与独立模式页
- `windows-native/installer/TrackFerry.iss`，新增使用模式快捷方式并验证卸载清理

实现要求如下。

- 当前用户权限进入 `CurrentMe`
- `CanUseHomeControl` 统一控制输出列表和远端动作
- 纯听模式不启动远端 SSE
- 输出胶囊在纯听时原位展示歌曲来源，点击不会打开家庭设备抽屉
- 全功能模式保持原菜单、设备抽屉和远端接力
- 纯听模式下快捷键、托盘、Mini Player、桌面歌词只操作本机

### 阶段 5 成员管理和跨端验收

修改范围如下。

- PWA、安卓、Windows 的独立成员播放权限页，包含保存、失败与并发更新回读
- 服务端用户列表字段
- OpenAPI 和 wire contract
- 文档和测试数据

验收重点是全功能模式和纯听模式之间的差异是否只发生在计划内的状态分支。

## 9. 测试方案

### 9.1 服务端单元和接口测试

新增或扩展以下测试。

- `internal/store/upgrade_users_test.go`
- `internal/store/store_test.go`
- `internal/api/users_test.go`
- `internal/api/client_test.go`
- `internal/api/me_test.go`
- `internal/api/play_test.go`
- `internal/api/queue_test.go`
- `internal/api/wire_contract_test.go`

至少覆盖以下矩阵。

| 主体 | 策略 | 模式 | 本机流 | 音箱播放 | 服务端输出列表 | 模式切换 |
| --- | --- | --- | --- | --- | --- | --- |
| 管理员 | `switchable` | 全功能 | 允许 | 原规则 | 原规则 | 允许 |
| 管理员 | `switchable` | 纯听 | 允许 | 拒绝 | 空数组 | 允许 |
| 成员 | `local_only` | 纯听 | 允许 | 拒绝 | 空数组 | 禁止切全功能 |
| 成员 | `switchable` | 全功能 | 允许 | 原规则 | 原规则 | 允许 |
| 成员 | `switchable` | 纯听 | 允许 | 拒绝 | 空数组 | 允许 |
| 家庭设备令牌 | 不适用 | 不适用 | 按原有电视通道 | 按原有通道 | 不进入体验策略 | 不支持 |

### 9.2 PWA 测试

新增 `web/tests/experience-mode.test.ts`，测试纯函数优先。

- `resolveSessionCapabilities`
- `resolveExperience`
- 纯听目标固定 `HERE`，原 `shownOutput` 的所有用例保持原结果
- 旧 localStorage 的目标键在切入、播放和切出后没有被纯听覆盖
- 全功能模式输出集合不变
- 模式切换请求和错误码解析
- 纯听模式的远端操作不会发出请求

PWA 端到端演示服测试要验证请求边界。

- 纯听模式不请求 `/api/live`
- 纯听模式不请求 `/api/devices`
- 纯听模式不请求 `/api/commands`
- 纯听模式不请求 `/api/takeover/runs`
- 纯听模式不请求 `/api/sources`
- 全功能模式请求清单与改动前一致

### 9.3 安卓测试

保留 `android-native/app/src/test/java/com/trackferry/nativeapp/SpecParityTest.kt` 的原有断言，增加读取纯听专属基准的用例，测试实现见第 9.6 节。

新增或扩展测试。

- `ClientApiServiceTest`
- `PlaybackStoreTest`
- `PerformanceGuardsTest`
- 纯听模式下 `outputTargets` 只有本机
- 纯听模式下不会启动 LiveEventClient
- 从全功能切到纯听后远端观察任务被取消
- 账号策略降级后自动回本机
- PWA 对应页面元素的 `testTag` 和尺寸一致

### 9.4 Windows 测试

扩展 `windows-native/tests/TrackFerry.Desktop.Tests`。

- `ClientMeInfo` 解析新字段
- 旧服务端响应兼容
- 纯听模式输出目标只有本机
- 纯听模式不会调用远端播放接口
- 全功能模式现有输出和接力测试保持通过
- 模式切换不破坏本地播放队列和恢复位置

### 9.5 必跑验证

从仓库根目录执行。只用本地假服务和虚构数据，关闭 `TF_LIVE`，禁止请求线上平台、家庭设备或真实媒体服务器。依赖版本和工具链遵循 [贡献规则](../CONTRIBUTING.md)。`npm ci` 在首次准备构建环境时执行，运行跨端脚本前准备好原生工具链。

```sh
unset TF_LIVE UPDATE_GOLDEN
export TRACKFERRY_PREVIEW_OFFLINE=1
go vet ./... && go test -race ./...
(cd web && npm test && npm run build)
python3 design/parity/check_generated.py
python3 design/parity/check_list_rules.py
node design/parity/literals.mjs
node design/parity/parity.mjs all
(cd android-native && JAVA_HOME=/opt/homebrew/opt/openjdk@17 ANDROID_HOME=/Users/madrays/Library/Android/sdk ./gradlew testDebugUnitTest --console=plain)
dotnet test windows-native/tests/TrackFerry.Desktop.Tests -p:NuGetAudit=false
bash scripts/check-native.sh
```

首次构建还没有可嵌入的网页资源时，先执行 `(cd web && npm ci && npm run build)`。Android 的命令给出本机路径，其他机器替换为对应 JDK 17 和 Android SDK 36 目录。`check-native.sh` 会运行已有的电视共享测试，保持该检查，不改电视应用。原生检查输出需单列 `SpecParityTest`、`literals.mjs`、JNI、P/Invoke 和 Windows 发布构建结果。缺环境的项目标「未验证」及原因，不能用跳过、空断言或本地备用实现替代。

### 9.6 PWA 与安卓视觉一致性

**已有基准只读。** `design/parity/targets.json` 定义 412 × 915 视口、2 倍截图、`night` 布局测量、`shotTolerance=0.004`。原首页核对 `night / obsidian / mist / paper`，搜索、曲库、更多核对 `night / mist`。保留原脚本、原阈值、原遮罩和原测试。禁止在根基准执行 `--write`。已通过机器阈值仍须查看差异图，任何本功能导致的全功能可见差异均阻止合入。

**新基准单独生成。** 纯听基准已经放在 `design/parity/local-player/` 下，包含 `targets.json`、`spec.json`、`reference/`、`cases.json` 和 `check.mjs`。纯听检查命令是 `node design/parity/local-player/check.mjs all`。只允许该脚本写自己的参考目录。用独立 Cookie 在本地演示服经真实模式接口进入纯听，冻结时钟、随机序列、封面和播放器状态，屏蔽外部请求。不得只用 CSS 隐藏设备模拟纯听。

| 屏幕 | 新语义标记示例 | 必测状态 |
| --- | --- | --- |
| 此刻 | `listen.home.source`、`listen.home.timer`、`listen.home.history` | 初次空闲、暂停恢复、播放、有歌词、缓冲、无封面 |
| 底栏 | `listen.bar.track`、`listen.bar.queue`、`listen.bar.toggle` | 折叠、展开、长歌名、键盘弹起 |
| 搜索、曲库 | `listen.search.history`、`listen.library.random` | 空查询、结果、长歌单、无曲库、加载时返回 |
| 队列和最近播放 | `listen.queue.current`、`listen.queue.next`、`listen.history.first` | 空、一首、跨页、调整顺序、清空、二级弹层返回 |
| 更多、选择页 | `listen.more.settings`、`listen.mode.local`、`listen.mode.save` | 锁定、可切换、提交中、错误重试、普通成员不可见授权 |

1. PWA 先给可测量节点稳定选择器，安卓用同名 `Modifier.spec` 传出位置、半径、字号、字重和内边距。未替换的控件沿用 `home.cover`、`home.play`、`dock.capsule`、`dock.orb` 等既有标记，直接与全功能原几何值比对。用途变更的位置对照原锚点，对比新文案和点击结果。
2. 安卓沿用 `w412dp-h915dp-xhdpi`、SDK 35 的测试配置。坐标、宽高、行高、左右内边距允许 ±1，圆角和字号 ±0.5，字重 ±20。安卓读取 PWA 测量数据，截图用于同平台回归，不跨渲染器硬比字体像素。缺标记或缺属性即失败，不新增跳过项。
3. 新增尺寸、颜色和字号从 `design/tokens.json` 生成，优先复用现有令牌。确需增加时运行 `python3 design/generate.py` 并检查不会改变旧值，不手改 `DesignTokens.kt`。不为本功能提高 `literals-baseline.json`。
4. 加验窄屏 360 × 800、宽屏 430 × 932、横屏、桌面网页、Windows 常用缩放和系统大字号。检查刘海/手势区、键盘、长中英文混排、无歌词、焦点返回、读屏选中状态和减少动态效果。放大字体时允许自然增高，主控和关闭按钮必须可达。
5. 榜单不加入现有可能访问真实平台的截图流程。单独注入本地榜单响应并阻断外网，检查排名、不可播项、进入搜索和返回。截图不得出现真实账号、家庭信息或地址。

### 9.7 可复用验收脚本

同一套假数据包含管理员、可切换成员、锁定成员、同一成员的两个会话与两台原生设备、一个有授权的闹钟和两种管理权的歌单。准备可定位的三首虚构曲目 A、B、C，另有一个缺失项 X、一首在线曲目 D、一个无法解码的样本和一条延迟返回的媒体流。使用假时钟、假设备和录制调用次数的本地服务。

| 编号 | 操作 | 必须观察到的结果 |
| --- | --- | --- |
| F01 | 旧库升级，分别登录管理员和成员，进入所有原页面 | 正常入口无新弹层或菜单，原布局、权限、默认输出、初始化流程和常态请求序列一致 |
| F02 | 全功能选择音箱、音箱下线、恢复、模拟电视上线，分别测试接力成功与失败 | 原自动选择和回退逻辑一致，确认成功后才暂停源，失败保留原播放 |
| F03 | 全功能只选本机，分别测试没有家庭设备和所有设备离线 | 仍是全功能，按原行为出现引导或选择器，不自动切换纯听 |
| S01 | 从第 21、22 号迁移的库分别升级、重开，测试管理员重设和已有会话 | 旧数据保留，迁移只执行一次，新旧凭据按策略初始化 |
| S02 | 新建锁定账号，用 Cookie、密码、配对码、二维码分别登录，尝试篡改策略和设备 ID | 第一条请求就受限，身份快照一致，字段和角色校验正确，未产生家庭副作用 |
| S03 | 同人手机进纯听、电脑全功能。并发执行「切全功能」与管理员锁定，再解除 | 手机切换不影响电脑，锁定提交后所有凭据只可纯听，解除后不自动返回全功能 |
| S04 | 对路由表逐条发起 Cookie、旧设备 Bearer、SSE 查询令牌及错误凭据请求 | 角色拒绝、模式拒绝、空列表、正常音乐读取分开断言。拒绝时设备、扫描、调度、队列调用计数均为零 |
| S05 | 同账号连接双 SSE，另一成员另开连接。控制首次快照、接力确认和收权的先后顺序 | 受限连接结束，无后续家庭事件，其他账号连接保持。延迟确认不得暂停本机或源设备 |
| S06 | 旧实例缺字段、已知新实例缺字段、非法枚举、CSRF 缺失、模式提交超时、令牌撤销 | 命中第 5 节指定分支，未确认绝不远控。`401`、普通 `403` 和模式限制处理不同 |
| M01 | 锁定账号冷启动，预存旧远端目标，访问家庭深链并后退 | 首帧无家庭信息，无设备请求，旧目标存储未被改写，回到此刻 |
| M02 | 播 A 后在家庭假服务切歌、改音量、上线下线，切换四个标签及搜索 | 仅本机媒体时钟、A 的歌词、封面、队列与底栏变化。家庭请求计数为零 |
| M03 | 从 `[A,X,B,C]` 点 B，拖动后暂停，调音质、切页面、回到来源 | B 仍选中，定位不弹回，暂停不出声。回到同一列表位置，下一首为 C |
| M04 | 播 A，手动加入 C、B，再把 B 移到下一首，延迟返回随机续歌 | 当前为 A，无重复，接下来为 B、C，手动项领先自动项。切换到新列表后旧响应不污染队列 |
| M05 | 依次测试 0、1、60、61、501、20,000 首，排序、随机恢复、删除、停止、重启 | 翻页数量正确，不截成远端窗口。顺序、原始排名和当前项一致，停止后不自动恢复 |
| M06 | 快速连续选 A、B、D，让 A 和 B 的请求最后失败，D 缓冲两次 | 只有 D 在播，历史只新增一次，旧错误不弹出，搜索页保留原词和滚动位置 |
| M07 | 打开收藏、只读和受管歌单、榜单，试加歌、删歌、继续播放 | 共享权限不变，单曲歌单不跟歌，显式继续才使用共享进度，缺歌转搜索 |
| M08 | 到点暂停、取消定时、切模式，模拟手机锁屏、音频焦点丢失和应用恢复 | 定时仅影响原本机会话，不误停音箱，不二次起播，原生系统媒体与界面一致 |
| M09 | 断网时依次播放完整下载、部分缓存和未下载歌曲，随后重连 | 区分网页与原生能力。无无限重试，队列不丢，完整文件可播，重连不抢播 |
| M10 | A 播放时切换模式，在远端视图收权，切换账号、服务器、前后台和浏览器标签 | 没有第二个音频实例，远端旧回调失效，账号间历史、队列和搜索词无串用 |
| W01 | 通过独立快捷方式冷启动及再次激活，测试 Mini Player、托盘、SMTC 和全局键 | 只有一个进程内播放现场，状态一致，无复用旧远端命令 |
| W02 | 查看首页摘要、打开长队列、选 USB 声卡、进入沉浸页，再切回全功能 | 摘要按真实顺序，声卡可选，设备抽屉和原控制行为仅在全功能恢复 |

**网络断言。** 在本地假服务记录方法、路由模板和调用次数，网页增加浏览器级请求监听，安卓与 Windows 在客户端传输层断言。身份确认后依次走首页、搜索、曲库、榜单假数据、更多、菜单、队列、后台再返回，并令假时钟跨过现有轮询与重连周期。第 5.6 节受限路由、两个空列表兼容接口、`/api/sources` 和 `/api/acquire` 的主动请求总数必须为零，不能以返回 `403` 当成客户端通过。直接验证服务端拒绝的测试使用单独客户端，避免污染这项计数。切换 10 次后确认家庭连接、订阅、重试任务和媒体监听器没有累积。

## 10. 视觉和交互验收清单

### 全功能模式

- [ ] PWA 现有四套主题截图无变化
- [ ] 安卓 `SpecParityTest` 原有页面通过
- [ ] 输出选择器仍显示原有设备
- [ ] 搜索、曲库和歌单仍然可以选择远端设备
- [ ] 音箱 SSE、电视状态和投放流程不变
- [ ] Windows 设备抽屉和接力流程不变
- [ ] 有全功能权限的旧客户端可以继续使用，已锁定账号在旧客户端也无法控制家庭设备
- [ ] 有权限的用户能从设置切换，管理员能从家庭成员授权。主页和底栏无额外模式入口，旧截图基准和阈值未变

### 纯听模式

- [ ] PWA 和安卓入口、页面骨架和播放器位置一致
- [ ] 当前设备不会显示成一个需要选择的远端设备
- [ ] 点击歌曲立即进入本机播放流程
- [ ] 不显示音箱、电视、投放、接力和家庭流转提示
- [ ] 搜索、曲库、榜单、歌单和收藏仍然可以播放
- [ ] 当前歌曲、队列、歌词和进度在两端语义一致
- [ ] 模式切换不改变全功能用户已有布局
- [ ] 断网时原生端已下载歌曲继续播放
- [ ] 权限降级后服务端拒绝远端接口
- [ ] 纯听模式不会启动家庭设备 SSE
- [ ] 模式切换后不会自动停止家里的音箱
- [ ] 清空最近播放不影响队列，清空队列不删除最近播放，切换账号不会展示上一人的历史
- [ ] 客户端更新可检查、下载和验签，不依赖家庭事件流
- [ ] PWA 和安卓对照图、状态用例、设备调用计数及 Windows 播控记录随验收提交

## 11. 发布和回滚

### 发布顺序

1. 用旧库结构和虚构账号演练迁移与恢复。验证不携带能力协商头的全功能会话和设备令牌继续可用。
2. 先完成服务端兼容和强制授权，再构建嵌入服务端的网页，按现有发布机制配套安卓和 Windows。更新 `docs/usage.md`、`docs/api.md`、`docs/architecture.md`、`docs/security.md` 和 `CHANGELOG.md` 的未发布区域。`VERSION` 由发版脚本维护。
3. 在本地演示服验证旧端连新服、新端连旧服、新端连新服，以及浏览器缓存旧资源的情况。用测试成员先验锁定、解锁、退出、重新配对和撤销，再交付管理员授权入口。只允许兼容的实例显示该入口。
4. 用户说明列出第 6.9 节的设置路径、登录会话的记忆范围、共享歌单进度、离线差异和更新要求。旧客户端可能仍渲染旧控件，受限操作由服务端拒绝，需升级后才能获得完整纯听界面。

### 回滚原则

- 客户端回退时保留支持策略的服务端和数据库列。网页随二进制嵌入，回退网页需重新构建含授权逻辑的服务端，不能直接换回旧二进制。保留管理员独立授权入口和自助切回通道。
- 不自动把锁定成员改成 `switchable`。切换异常优先回退纯听呈现层或修复接口，原生客户端仍可通过原更新路径恢复。回退后复测 F01、S02、S04、S05。
- **旧服务端无法执行策略。** 已有 `local_only` 时不得直接降级到不识别策略的版本。确需降级时，先由管理员明确决定如何处理受限账号。可在维护窗口暂停这些账号并撤销登录凭据，验证旧版本仍拒绝登录后再恢复服务。不得带着可用旧会话恢复未执行授权的服务，也不得用删除列或覆盖真实数据库来试错。

## 12. 不在本次范围内

以下内容明确排除。

- 电视应用登录
- 电视应用 UI 改造
- 全面重做 PWA 首页
- 全面重做安卓首页
- 浏览器完整离线下载系统
- 新建跨设备个人听歌历史服务
- 修改现有全功能模式的任何视觉基准
- 修改服务端音箱自动接管规则
- 修改 Home Assistant、小爱语音、服务端已保存闹钟的调度及全功能模式的闹钟权限

电视独立通道 `/api/tv/v1`、小爱语音、HA 和服务端自动调度沿用原身份与规则。来自已登录用户的电视遥控、投放、闹钟试听、停止和延后按第 5.6 节限制。不得改动 `android-tv/`、电视配对协议或给电视新增登录。

## 13. 交付顺序和提交拆分

建议拆成以下提交或变更单元，避免一次改动跨越过大。

1. `测试：固定全功能模式回归场景`
2. `新增：按账号和登录设备管理播放体验`
3. `新增：统一纯听权限与原生端契约`
4. `新增：接入纯听启动与模式选择`
5. `新增：对齐网页和安卓纯听播放页`，按第 8 节逐页拆分，每次带对应测试
6. `新增：接入 Windows 纯听与系统播控`
7. `新增：提供独立的成员播放权限入口`
8. `文档：说明纯听模式用法和权限边界`

以上为变更拆分建议。每个单元附上验证结果和已知限制。最终执行第 9.5 节的完整检查，保存第 9.6 节的视觉差异和第 9.7 节的场景结果。
