# 接口

## 播放体验

登录网页或原生客户端后，当前设备可使用「纯听模式」或「全功能模式」。
账号策略由管理员设置，设备当前模式由当前会话或设备令牌保存。

网页使用 `PUT /api/me/experience`，原生客户端使用
`PUT /api/client/v1/me/experience`。网页只接受带防跨站请求头的当前 Cookie，原生只接受设备令牌。请求只传 `mode`。

```json
{"mode":"local_player"}
```

`local_player` 只允许当前设备本机播放。`home_control` 沿用家庭设备、
投放和接力功能。被管理员锁定为纯听的账号无法写入
`home_control`。模式接口只改变当前登录设备，不会停止已经在家庭设备上
播放的歌曲。

`GET /api/session` 和 `GET /api/client/v1/me` 带 `X-TrackFerry-Experience: 1` 时，已登录的个人身份会增加 `server_id` 和 `experience`。`experience` 含 `policy`、`mode`、`can_change_mode`。写入模式返回 `{"experience":{"policy":"switchable","mode":"local_player","can_change_mode":true}}`。同一 Cookie 的页面共享选择，不同凭据各自保存。

全功能管理员使用同一请求头读取 `GET /api/users`，每人增加 `experience_policy`。`POST /api/users`、`PATCH /api/users/{id}` 可提交 `local_only` 或 `switchable`。新建未传默认可切换，修改未传保留原值。收回权限会将成员全部凭据切入纯听并终止家庭订阅，解除后保留各端纯听状态。尝试锁定管理员返回 `409 admin_protected`。非法策略或模式分别返回 `400 bad_experience_policy` 和 `400 bad_experience_mode`。

服务端在角色和 CSRF 校验后执行模式校验，兼容旧客户端。纯听时家庭操作、快照和事件流返回 `403 local_only`。`GET /api/devices`、`GET /api/client/v1/outputs` 返回 `200` 和空列表。曲库、在线来源、本机取流、共享歌单、收藏、本人登录设备管理和应用更新仍按原授权使用。

管理页使用的 JSON 接口，也可以给脚本用。接口可能随版本调整。

## 鉴权与角色

- 浏览器：登录后的会话 Cookie，写操作加请求头 `X-Requested-With: trackferry`。
- 原生客户端：通过 `/api/client/v1/auth` 或配对换取的设备专属 `Authorization: Bearer <设备令牌>`，按所属用户角色鉴权。

## 原生客户端更新

原生客户端通过 `/api/client/v1/update` 查看版本。安卓使用 `platform=android&arch=universal`，Windows 使用 `platform=windows&arch=x64`。状态分为 `server` 和 `app`。成员可更新自己的 App，只有管理员可通过 `POST /api/client/v1/update/server/check` 和 `POST /api/client/v1/update/server/install` 检查、安装服务端更新。

`POST /api/client/v1/update/app` 准备服务端当前版本的安装包，`GET /api/client/v1/update/app/file` 下载。安装包就绪时返回 SHA-256 和签名，下载响应支持 `Range`、`If-Range`，`ETag` 为包的 SHA-256。已登录的网页也可以准备和下载安装包。实时连接携带平台参数时，状态变化通过 `update` 事件发送。细节见 [原生客户端 API](openapi-client-v1.yaml)。
- 脚本：`Authorization: Bearer <data/private/admin_token 的内容>`，权限等同管理员。

所有接口在服务端按角色表划分 `member`（成员可用）与 `admin`（仅管理员）；成员访问管理员接口统一返回 `403 forbidden`（「这需要管理员来做」）；歌单删改受管理者保护时返回 `403 list_locked`。错误统一返回 `{"error": "代号", "message": "给人看的说明"}`。

## 无需登录

| 接口 | 说明 |
| --- | --- |
| `GET /healthz/live` | 进程在运行 |
| `GET /healthz/ready` | 数据库与目录可用，含版本 |
| `GET /api/session` | 登录状态与版本 |
| `POST /api/setup` · `/api/login` · `/api/logout` | 初始化、登录、退出。登录可带 `remember`：`true` 180 天，`false` 随浏览器关闭失效（最长 12 小时），不写 30 天。有家庭成员时必须带 `username`，否则返回 `400 username_required`；`/api/client/v1/auth` 同样如此 |
| `GET /stream/<令牌>` | 音箱取歌 |

## 点歌与音箱

| 接口 | 说明 |
| --- | --- |
| `GET /api/commands?limit=&before=` | 点歌记录 |
| `PATCH /api/commands/{id}` | 标注小爱当时的反应 |
| `POST /api/route/try` `{"text":"播放晴天"}` | 试一句，不出声 |
| `GET /api/intent` · `POST /api/intent` | 说法示例；解释一句话 |
| `GET /api/devices` · `POST /api/devices/sync` · `PATCH /api/devices/{id}` | 音箱列表、同步、改模式、别名，或压住小爱的方式 `{"hush":"normal\|strong\|wait"}` |
| `POST /api/devices/{id}/takeover-test` | 接管测试，会出声 |
| `GET·POST /api/devices/{id}/control` | 播放状态与音量；控制：`{"action":"play\|pause\|stop\|next\|previous\|wake"}`、`{"action":"volume","volume":35}`、`{"action":"seek","position":毫秒,"run_id":播放记录ID}` 或 `{"action":"mode","mode":"loop\|shuffle\|one"}`。`run_id` 可选，控制端应传当前记录 ID；换歌后该定位返回 409。成功返回 204；播放中的定位要等音箱回读，暂停中的定位留到恢复播放时生效 |
| `GET·POST /api/devices/{id}/queue` | 播放列表；点一首放、移出 |
| `POST /api/devices/{id}/play` | `source` 支持 `favorites`、`playlist`、`artist`、`album`、`picks`、`track`、`online`、`songs`。`songs` 是一串在线歌按给的顺序放（搜索在线音源时按歌手、按专辑分出的一组）：`songs` 为 `[{key,title,artist}]`（最多 300 首），`list` 是列表名，`start` 是从第几首（0 起）开始，放完从头循环，不接随机。`id` 为歌单、专辑或线上歌曲，`name` 为歌手（专辑加 `order: "title"` 按歌名排，默认按曲目号），`track_ids` 为本次“随手翻到的”列表（最多 12 首）。列表可用 `track_id` 指定从哪首开始，`track` 用 `track_id` 指定单曲。单曲可用 `next: true` 排到下一首，曲库歌曲也可用 `last: true` 放到队尾。成功时若接替了另一台设备点的歌，返回里带 `took`（那台设备的名字）；队列里的 `by` 是点这首的设备名。 |
| `GET·PUT /api/playing` `{"single":true,"pool":"library","hours":3}` | 连续播放的设置：`single` 点的歌放完是否随机接上，`pool` 为 `library` 或 `favorites`，`hours` 为 0 不限；没写的不变 |
| `GET·PUT /api/listening` | 听歌识别：要不要读音箱的对话、多久读一次、没人说话时放慢、睡眠时段等，见[听歌识别](usage.md#听歌识别)；没写的不变 |
| `GET·POST /api/devices/{id}/handoff` · `POST /api/devices/{id}/handoff/pause` | 音箱和电视、本机之间接力：取这台音箱现在的列表和进度；把列表接到这台音箱；接过去后暂停原来那次播放 |
| `GET /api/takeover/runs?limit=` | 接管经过 |
| `GET /api/observer` | 监听状态 |
| `GET /api/live` | 实时事件（SSE）：`hello` 全量，`flow` 一条点歌的变化（从网页送来的带 `by`，点歌设备的名字），`pulse` 一次监听 |

## 曲库与音源

| 接口 | 说明 |
| --- | --- |
| `GET /api/library` · `POST /api/library/scan` | 状态，含自动同步间隔 `every_minutes`；同步 |
| `POST /api/library/forget-empty` | 音乐文件夹读出来是空的时（多半是挂载掉了），马上清掉它原来的歌，不等自动处理 |
| `PUT /api/library/every` `{"minutes":360}` | 自动同步间隔，分钟：0（关）、5、15、30、60、180、360、720、1440 |
| `PUT /api/library/sources` `{"server":{"kind":"navidrome","on":true}}` · `{"folder":true}` · `{"order":["jellyfin","files"]}` | 曲库来源开关，可以同时开几个；`kind` 为 `feiniu`、`navidrome`、`jellyfin`、`emby`。`order` 排先后（`files` 是音乐文件夹），必须正好是开着的那几个：同一首歌几处都有时显示排在前面的那份，它连不上就换下一份。`GET /api/library` 的 `use.order` 是现在的顺序；同步报告开着几个来源时 `source` 为 `many`，各家的明细在 `parts` |
| `GET /api/library/servers` | Navidrome、Jellyfin、Emby 的连接状态（不含令牌）和曲库来源 |
| `POST /api/library/servers/{kind}` `{"url":"","user":"","password":""}` | 连接并设为曲库；Jellyfin、Emby 可以给 `key`（API 密钥）代替 `password`，此时 `user` 可空。回 `report` 逐步说明 |
| `DELETE /api/library/servers/{kind}` | 断开，删除保存的令牌，这家的歌从曲库清掉 |
| `GET /api/here` · `GET /api/here/audio?track=\|online=` | 在浏览器里放：要放的列表（`source=random` 是随机的 30 首）；音频，`index=1` 时 FLAC 装进带索引的 MP4，不重新编码，给跳不准 FLAC 的浏览器；`kbps=320\|192\|128` 时转小再放，加 `codec=aac` 转成 AAC（.m4a，要 ffmpeg，没有时仍是 MP3） |
| `GET /api/library/search?q=` · `/shelf` · `/albums/{id}` · `/artist` | 搜索与浏览 |
| `GET /api/library/artists` · `/api/library/albums` | 完整目录，每页 24 项。`page` 从 1 开始，超出范围时返回末页。`sort=name` 按名称，`tracks` 按歌曲数（歌手默认），`added` 按收录时间（专辑默认）。返回 `items`、`page`、`pages`、`total`。`GET /api/library/albums/{id}` 是一张专辑和它的歌：曲库服务器给了曲目号时按碟号、曲目号排，否则按文件名；`order=title` 按歌名排 |
| `GET /api/library/favorites` · `/playlists` · `/playlists/{guid}` | 收藏、歌单、歌单详情。列表查询 `source` 可选 `local` 或具体曲库，`playlists?source=all` 读取全部。收藏条目的 `locations` 列出收藏位置，`unavailable` 列出未能读取的曲库 |
| `GET /api/library/online?q=` | 搜在线音源；半天内确认放不了的歌带 `dead`（原因） |
| `GET /api/library/online/albums?q=&page=` · `GET /api/library/online/artists?q=&page=` | 在线的专辑、歌手，一页 20 个：`items` 每个带 `kind`、`id`、`source`、`name`、`artist`、`cover`、`songs`、`albums`、`released_ms`；`total`、`more`、`page`。同时问自己加的 Subsonic 服务器（排最前）、酷我和网易云，同名同主唱的只留先到的一份 |
| `GET /api/library/online/artists/{source}/{id}/albums?page=` | 一位在线歌手的专辑，新的在前，一页 20 张 |
| `GET /api/online/lyrics?key=` | 在线歌的歌词，先问它自己的平台，再找曲库和别的平台 |
| `GET /api/tech?track=\|online=[&kbps=&codec=]` · `GET /api/versions?title=&artist=` | 一首歌的格式、码率、音质档位；同一首歌在曲库和各平台的版本，供“换个版本” |
| `GET /api/cover/find?title=&artist=&album=` | 没封面的歌按歌名找一张，回图片地址，找不到 404 |
| `GET /api/library/tracks?page=&size=&sort=name\|added` | 「全部歌曲」一页：`sort=name` 按歌名，否则按收录时间新的在前；`size` 默认 50，取值 10～100；回 `items/page/pages/total` |
| `GET·PUT /api/library/tracks/{id}/lyrics` | 歌词，`offset_ms` 为正表示提前；PUT `{"offset_ms":500}` 记下偏移 |
| `GET /api/library/missing` · `/api/library/missing.csv` | 缺歌清单，不含已补上和移除的；导出同一份 |
| `POST /api/library/missing/dismiss` `{"title":"","artist":"","back":false}` | 从缺歌清单移除；`back` 为撤销 |
| `POST /api/library/playlists/{guid}/tracks` | 把曲库的歌加入曲库服务器上的歌单（本地歌单用 `/api/lists/{id}/items`） |
| `GET /api/cache` · `PUT` `{"limit_mb": 4096}` 或 `{"on": false}` · `DELETE` | 线上歌曲缓存：是否在存 `on`、用量、真实目录 `folder`、是否挂了缓存盘 `mounted`、挂了却写不进去的原因 `fallback`、所在盘的剩余与总量、最近一次存或没存的结果 `last`。`PUT` 改的是所有缓存共用的总上限（512 到 102400 MB，`-1` 为不限）或线上歌存不存（关掉会清空已存的）；`DELETE` 清空 |
| `GET /api/storage` · `DELETE /api/storage/{kind}` | 数据目录里各类东西各占多少：线上歌（同上）、`mp3` 转码、`covers` 线上封面、`thumbs` 曲库小封面、`db` 数据库，带路径和文件数；数据目录所在盘的剩余与总量；共用的总上限 `limit_mb` 和缓存一共占了多少 `used_bytes`（不含数据库）。`DELETE` 清空一类（`songs` 或上面除 `db` 以外的），下次用到时再生成；`transcode` 说转码的文件放在哪（`place`：`data` 或 `cache`）、能不能选缓存盘（`can_cache`） |
| `PUT /api/storage/transcode` | `{place: "data"\|"cache"}`：转码的文件改放数据目录或挂载的缓存盘（没挂 `/cache` 时不能选 `cache`）；原来转好的删掉，用到时再转 |
| `GET·PUT /api/library/tracks/{id}/favorite` | 收藏。PUT `{"on":true}` 更新所有适用来源。可传 `targets` 限定目标，响应 `targets` 逐项报告结果。 |
| `GET·PUT /api/library/online/favorite` `{"key":"","on":true}` | 收藏在线歌到 TrackFerry |
| `PUT /api/library/fill` `{"on":true}` | 给曲库里没有封面、歌词的歌去线上补 |
| `GET /api/cover/{id}` | 封面 |
| `GET /api/about/funding` | 原生客户端的赞赏进度，格式同 `funding/progress.json`；`from` 是 self（作者的赞赏服务）、github、mirror、saved（上次读到的）或 builtin（版本自带的）。`partners` 是同路人名单，金额单位是分，读不到时保留上次的 |
| `GET /api/about/partners/avatar/{name}` | 名单里某人的头像，由服务器代取并存在本地；不在名单里的名字返回 404 |
| `PATCH /api/sources/{name}` `{"enabled":false}` | 音源开关，`name` 为 `kuwo`、`kugou`、`migu`、`netease`，或 Subsonic 服务器的 `subsonic-<id>` |
| `PUT /api/sources/quality` `{"quality":"standard\|high"}` | 线上歌的音质 |
| `PUT /api/library/cast` `{"mp3":true}` | 投屏时曲库里的无损歌转成 MP3 再投；没有 ffmpeg 也没连上曲库服务器（飞牛音乐、Navidrome、Jellyfin、Emby）时打开会回 409 |
| `GET /api/sources/subsonic` · `POST /api/sources/subsonic/try` · `POST /api/sources/subsonic` · `PUT·DELETE /api/sources/subsonic/{id}` | 找歌用的 Subsonic 服务器：列表与各自状态；按表单试连不保存；新加；改、删。表单 `{"name":"","url":"","user":"","password":""}`，改的时候密码留空表示不变 |
| `PUT /api/sources/subsonic/{id}/keep` `{"keep":true,"mp3":false,"cast_mp3":false}` | 这台服务器的音频选项，只改带上的字段：`keep` 听过的歌要不要存到本机，`mp3` 存成 MP3（否则存原文件），`cast_mp3` 投屏一律给 MP3（否则优先原文件） |
| `PUT /api/sources/subsonic/{id}/badge` `{"badge":"data:image/png;base64,…"}` | 换上这台服务器的自选角标（正方形小图），空字符串恢复成服务器软件的徽标 |
| `GET /api/acquire` · `PUT /api/acquire/settings` | 转存：能存的位置、已存多少、入库后扫描哪些曲库、任务列表；改设置（存到哪里、什么时候转存、音质、文件名排法、标签、封面、歌词等） |
| `POST /api/acquire/tasks` `{"songs":[{"key":"","title":"","artist":"","album":""}],"favorite":false,"playlists":[]}` | 把歌加进转存队列；带 `favorite` 或 `playlists` 时入库后再点亮收藏、写进那些歌单 |
| `POST /api/acquire/tasks/retry` `{"id":""}` · `POST /api/acquire/scan` · `POST /api/acquire/missing` `{"limit":0}` · `DELETE /api/acquire/tasks` | 重试一首（不带 `id` 重试全部没下成的）；通知曲库扫描；把缺歌清单排进转存队列；清掉已完成的 |
| `POST /api/online/prepared` `{"songs":[{"key":"","title":"","artist":""}]}` | 一批在线歌的预载情况，最多 40 首：`state` 为 `ready`、`asking` 或 `dead`，`as` 是实际要用的那一份（`source`、`origin`、`key`） |
| `GET /api/comments?title=&artist=\|online=&tab=&offset=` · `GET·PUT /api/comments/settings` `{"on":true,"covers":true}` | 一首歌的网易云热评，一页；热评开关，`covers` 为翻唱的歌找原唱的热评 |
| `GET / POST / DELETE /api/sources/netease/account` | 网易云登录状态 / 用浏览器的 MUSIC_U 登录（`cookie`）/ 退出 |
| `POST / GET / DELETE /api/sources/netease/qr` | 取二维码内容 / 查扫码进度（waiting、scanned、expired、done）/ 取消 |
| `GET·POST·DELETE /api/feiniu` · `GET /api/feiniu/discover` | 飞牛音乐登录与查找 |

## 列表与榜单

列表的 id：本地歌单 `local:<n>`，网易云歌单的副本 `mirror:<n>`，榜单 `chart:<平台>:<榜>`，在线专辑 `album:<平台>:<id>`、在线歌手 `artist:<平台>:<id>`（平台是 `kuwo`、`netease` 或自己加的服务器 `subsonic-<id>`；歌手是最热的歌，最多 1000 首），收藏 `favorites`。按来源读取的服务器歌单 id 为 `kind~id`。网易云歌单、榜单和在线专辑、歌手只读，改它们会返回 409 `read_only`。

| 接口 | 说明 |
| --- | --- |
| `GET /api/lists` · `PUT /api/lists/home` `{"home":"local\|server"}` · `POST /api/lists/copy-feiniu` | 旧客户端的列表视图及迁移接口；一次性从曲库服务器复制到本地 |
| `POST /api/lists` `{"name":"","source":"local"}` · `PATCH /api/lists/{id}` `{"name":""}` · `DELETE /api/lists/{id}` | 按 `source` 新建，省略时建到本地。本地歌单可改名和删除，同步副本可停止同步 |
| `POST /api/lists/{id}/items` `{"songs":[{"track_id":1}\|{"key":"在线歌"}\|{"title":"","artist":""}]}` · `DELETE /api/lists/{id}/items` `{"ref":""}` | 加歌、删一首（也可以给 `title`、`artist`） |
| `GET /api/lists/{id}` | 一张列表现在的样子：`list`；`entries` 每首带 `state`（`library`、`online`、`missing`），按歌名找的带 `by_name`；半天内确认放不了的在线歌是 `missing` 并带 `why`（原因）；`tracks` 是曲库里有的；`summary` 是三种各几首 |
| `POST /api/lists/playlist-writes` `{"ids":["local:1","feiniu~abcd"],"song":{"track_id":1}}` | 按明确的歌单 ID 批量加入，返回各来源 `targets`，状态为 `changed`、`unchanged`、`skipped` 或 `failed` |
| `PUT /api/lists/{id}/random-exclusion` `{"exclude":true}` | 排除这个歌单里的曲目，只影响音乐自动随机；读回从歌单详情的 `random_excluded` |
| `PUT /api/lists/{id}/listening` `{"ordered":true,"remember":true,"by_title":true}` | 顺序播放一次、共享进度、按名称与数字排序；详情返回 `listening` 和可选的 `resume` |
| `PUT /api/lists/{id}/progress` | 已登录播放端上报 `track_id` 或 `online`、`position_ms`、`finished`、`session_ms` 和 `sampled_ms`。新会话优先，同一会话按采样时间更新，电视随播放心跳报告 |
| `GET /api/lists/{id}/missing.csv` | 这张列表里曲库没有的歌 |
| `POST /api/lists/import` `{"name":"","items":[{"title":"","artist":""}]}` | 一次建好一张本地歌单，最多 2000 首，多的截掉（返回里的 `cut`）。曲库里有的记成曲库的歌，没有的只记歌名，以后曲库补上了自动对上 |
| `GET /api/lists/netease` | 同步过来的网易云歌单，和有没有连网易云账号 `linked` |
| `GET /api/lists/netease/mine` | 已连账号里的歌单；同步过的带 `followed`（这里的 id） |
| `POST /api/lists/netease` `{"link":"分享链接或 id"}` · `{"liked":true}` | 同步一张网易云歌单，或者账号的「我喜欢的音乐」。只从网易云往这边拉，每天刷新一次；刷新失败时保留原来的，`sync_error` 写明原因 |
| `POST /api/lists/{id}/sync` | 马上刷新一张网易云歌单 |
| `GET /api/charts` | 有哪些榜单，按平台分；`plays` 为 `false` 的平台（QQ）放不了自己的歌，按歌名去别处找 |
| `GET /api/charts/{platform}` | 一个平台的全部榜单，每张带 `summary`；榜单读一次管半小时 |
| `POST /api/charts/{platform}/{key}/save` `{"name":""}` | 把榜单现在的样子存成一张本地歌单，名字可不填 |

## 事件推送

| 接口 | 说明 |
| --- | --- |
| `GET /api/hooks` | 推送目标、可选事件、最近 20 次投递结果（`results`）和每个启用目标最近的正式投递（`last`） |
| `POST /api/hooks` · `PUT /api/hooks/{id}` | 保存目标，字段为 `provider`、`name`、`url`、`events`、`on`，最多 10 个。钉钉和飞书可填写 `keyword`、`signing_secret`。编辑时留空地址保留原地址，留空签名密钥保留原值，设置 `clear_signing_secret` 可清除密钥 |
| `POST /api/hooks/preview` | 传 `event`、`template`，用示例数据渲染预览。通用 Webhook 传 `json: true`，机器人文本可传 `keyword` |
| `DELETE /api/hooks/{id}` · `POST /api/hooks/{id}/secret` · `POST /api/hooks/{id}/try` | 删除目标、换新通用 Webhook 的签名密钥、发一条测试。通用 Webhook 可用 `?event=song.started` 测试已订阅事件，发送示例数据并带 `X-TrackFerry-Test: true` |

`provider` 支持 `generic`、`dingtalk`、`feishu`、`wecom`、`telegram`、`slack`、`discord`。Telegram 使用 `bot_token`、`chat_id` 和可选的 `thread_id`。编辑时留空 Bot Token 会保留原值。机器人地址和密钥不会返回给浏览器。旧配置中符合平台地址格式的目标会自动识别，可在设置里显式选择通用 Webhook。

机器人目标可用 `templates` 为各事件保存自定义文本，例如 `{"song.started":"{{device}} 正在播放《{{title}}》"}`。允许的变量从 `GET /api/hooks` 的 `fields` 读取。模板留空使用默认文案。

通用 Webhook 默认请求体为 `{"event":"song.played","at":"RFC 3339 时间","data":{…}}`。也可以用 `templates` 为各事件保存 JSON 文本，支持任意合法 JSON 值。占位变量写在 JSON 字段值里，例如 `{"type":"{{event}}","name":"正在播放 {{title}}","payload":"{{data}}"}`。单独占一个值的变量保留原始类型，例如 `"{{data}}"` 渲染为对象，`"{{total}}"` 渲染为数字。缺少的字段作为独立值时渲染为 `null`，放入一段文字时渲染为空。可用变量见 `GET /api/hooks` 返回的 `json_fields`。`{{message}}` 是一段能直接读的通知文字，给只认文字字段的推送服务用。

请求头 `X-TrackFerry-Event` 是事件名。`X-TrackFerry-Signature` 是 `sha256=` 加上用这个地址的密钥对实际发送的请求体计算的 HMAC-SHA256 十六进制。

| 事件 | `data` |
| --- | --- |
| `song.started`、`song.finished`、`song.failed` | 音箱确认播放、播完整首或播放失败，带 `device`、`title`、`artist`、`album`、`source`、`from`、`list`。失败还带 `reason` |
| `song.played` | 兼容旧订阅，在发起音箱接管任务时触发。包含相同的曲目信息 |
| `song.missing` | `title`、`artist`；列表里遇到的带 `list`，点歌没找到的带 `said`、`device`、`reason` |
| `command` | `device`、`said`（听成什么）、`intent`（理解成什么）、`decision`、`reason`（怎么处理的）、`title`、`artist`、`source`、`list`、`note` |
| `list.synced` | `id`、`list`、`source`、`total`、`library`、`online`、`missing` |
| `list.sync_failed` | `id`、`list`、`source`、`reason` |

通用 Webhook 以 2xx 为成功。机器人按平台回执判断成功并显示拒绝原因。后台投递遇到临时错误会按 2 秒、10 秒、30 秒的间隔重试，并参考平台返回的 `Retry-After`。队列与最近记录保存在内存中。消息只包含订阅事件的内容，不带音频地址或登录信息。

## AI 问答（实验性）

见[AI 问答](usage.md#ai-问答实验性)。密钥只写不读，返回里只有 `has_key`。

| 接口 | 说明 |
| --- | --- |
| `GET·PUT /api/ai-mode` | 现在的配置和状态；保存配置 |
| `POST /api/ai-mode/models` · `/test` · `/preview` · `/music/preview` | 列出接口上的模型；问一句试试；试听声音；试一下“找歌与点歌” |
| `GET /api/ai-mode/history` · `/history/{id}` | 最近几轮的运行记录，只在内存里 |
| `DELETE /api/ai-mode/session/{id}` | 结束一台音箱上正在进行的问答 |

## 电视遥控与投放

| 接口 | 说明 |
| --- | --- |
| `GET /api/tv/devices` · `POST` · `PUT·DELETE /api/tv/devices/{id}` | 已配对和等待配对的电视；确认配对 `{"code":"电视上的六位码"}`；改名、撤销 |
| `GET /api/tv/outputs` · `/api/tv/outputs/{id}/snapshot` | 在线的电视和它们在放什么；一台电视现在的列表和进度 |
| `POST /api/tv/outputs/{id}/commands` · `GET·DELETE /api/tv/outputs/{id}/commands/{command}` | 给电视发一条播放或控制指令，返回 202 和指令编号；查它的结果、取消 |
| `GET /api/cast` · `POST /api/cast/scan` · `PUT /api/cast/{id}` `{"on":true}` | 局域网里找到的 DLNA、Chromecast 设备；重新搜索；打开或关掉一台 |

## Android TV

电视服务启用后，网页端口也挂载 `/api/tv/v1/`，供 HTTPS 反代转发。探测响应中 `web` 为真时使用代理地址，媒体和控制请求仍须携带已配对电视的 Bearer 令牌。网页端口、非局域网或带转发标记的配对请求，须由全功能管理员向 `POST /api/tv/devices` 同时提交 `code` 和 `password`。未提供密码返回 `403 tv_password_required`，验证失败返回 `403 bad_password` 并计入限流。密码不会经过电视。局域网直连原有配对流程保留。

Android TV 使用独立的 HTTPS 端口（默认 `18562`）。`/api/tv/v1/info` 用于发现后的探测，`POST /api/tv/v1/pair`、`/pair/status` 和 `/pair/cancel` 用于配对。`/api/tv/v1/shelf`、`/search`、`/playlists`、`/queue`、`/cover/{id}`、`/cover/find?title=&artist=&album=`（没封面的歌按歌名找，直接回图片，找不到回 404）、`/sources`（在线平台和自己加的音乐服务器的名字）、`/lyrics/{id}`、`/audio?track=`，以及和网页同一份的 `/online`（搜在线音源）、`/online/albums`、`/online/artists`、`/online/artists/{source}/{id}/albums`（在线专辑和歌手，点开用 `/queue?source=playlist&id=album:kuwo:1287` 这样放）、`/online-lyrics`、`/tech`、`/versions`、`/comments`、`POST /online-prepared`（播放列表的预载情况，和网页的 `/api/online/prepared` 同样），只接受 TV 设备凭据。手机遥控电视时，电视用 `POST /api/tv/v1/sync` 定时报告播放状态并取回待办指令，`GET /pending?command=` 查一条指令是否还在等，`POST /resolve` 把队列里的条目换成歌曲信息。管理员从 Web 端的 `/api/tv/devices` 查看或确认配对，经 `/api/tv/devices/{id}` 撤销。

已配对设备可通过 `GET /api/tv/v1/tracks/{id}/favorite` 查收藏状态，通过同一路径的 `PUT` 设置 `{"on":true}` 或 `{"on":false}`，并用 `POST /api/tv/v1/playlists/{guid}/tracks` 把 `{"track_id":123}` 加入现有歌单。加入成功后返回 `changed`，歌曲已在歌单中时返回 `false`。

榜单和网页同一份：`GET /api/tv/v1/charts` 列出平台和榜单，`GET /api/tv/v1/charts/{platform}` 给每张榜的 `summary`（曲库有几首），`GET /api/tv/v1/charts/{platform}/{key}` 给整张榜。每首带 `state`（`library`、`online`、`missing`）：曲库的歌带 `track`（和 `/queue` 里的歌同样的字段，不带文件路径），在线能放的带 `key` 和 `source`，按歌名去找的带 `by_name`。`POST /api/tv/v1/charts/{platform}/{key}/save` 用 `{"name":""}` 把榜单存成歌单。

`GET /api/tv/v1/queue?source=random` 返回随机的 30 首，电视点播单曲后用它接着放。`/lyrics/{id}` 带上这首歌的 `offset_ms`，`PUT /api/tv/v1/lyrics/{id}/offset` 用 `{"offset_ms":300}` 改它，范围是 ±60000，正数让歌词提前。这个值和网页共用。

`GET /api/tv/v1/app?abi=armeabi-v7a|arm64-v8a` 说明和服务器同版本的电视应用：`version`、`phase`（空、`download`、`ready`、`failed`）、进度 `done`/`total`、就绪后的 `size` 和 `sha256`，失败时的 `error`。`POST` 同一路径让服务器从 Release 取包并核对签名。就绪后 `GET /api/tv/v1/app/apk?abi=` 下载安装包，响应头 `X-TrackFerry-SHA256` 和 `X-TrackFerry-Version` 给出校验值和版本。

## 账号与系统

| 接口 | 说明 |
| --- | --- |
| `GET·DELETE /api/xiaomi` | 关联状态、解除 |
| `/api/xiaomi/qr`、`/qr.png` | 扫码登录 |
| `/api/xiaomi/password`、`/captcha`、`/verify` | 密码登录 |
| `POST /api/password` · `PUT /api/me/password` | 改当前登录用户自己的密码（成员与管理员均可用），改完踢掉自己的其他网页会话与原生设备，保留当前设备 |
| `GET·PUT /api/me` `{"name":"客厅 iPad"}` | 这台设备的名字（1 到 20 个字，仅设备自己或管理员可改） |
| `GET /api/me/devices` · `DELETE /api/me/devices/{kind}/{devId}` | 查看或踢下线自己名下的网页会话与原生设备（`kind` 为 `web` 或 `client`） |
| `GET·POST /api/users` · `PATCH·DELETE /api/users/{id}` | 仅管理员：家庭成员列表（含设备数、可管歌单、可管闹钟音箱）、添加成员、改用户名/显示名、停用启用、删除成员。用户名不区分大小写，重复返回 `409 duplicate_username`，`admin` 只留给管理员 |
| `PUT /api/users/{id}/password` | 仅管理员：重置成员密码并立即踢掉其全部网页会话和原生设备 |
| `GET /api/users/{id}/devices` · `DELETE /api/users/{id}/devices/{kind}/{devId}` | 仅管理员：查看或踢掉指定成员名下的设备 |
| `GET·PUT /api/users/{id}/alarm-devices` | 仅管理员：读取或设置某成员可管理闹钟的音箱 ID 列表（`{"device_ids":[...]}`） |
| `PUT /api/lists/{id}/managers` | 仅管理员：指定某张歌单的管理者（`{"user_ids":[...]}`；空数组表示所有人可删改） |
| `GET /api/status` | 运行状态 |
| `GET·PUT /api/public-url` · `POST /api/public-url/check` `{"url":""}` | 音箱取歌地址：现在的值和来自哪里（`page` 页面填的、`config` 部署时给的）；保存，`{"empty":true}` 回到部署时的值；“试一下”，按音箱的路径回连一次 |
| `GET·PUT /api/home` · `POST /api/home/token` | Home Assistant 接口的开关 `{"enabled": true}`；换新令牌，只返回这一次 |
| `/api/ha/…` | 给 Home Assistant 用，另有令牌，见[接入 Home Assistant](homeassistant.md) |
| `GET /api/update` · `POST /api/update` | 上次检查结果与安装进度；立即检查 |
| `POST /api/update/install` | 安装最新版本并重启 |
| `PUT /api/update/proxy` | 设置更新用的代理 `{"proxy": "http://192.168.1.2:7890"}`，空字符串为直接连接 |
