<div align="center">

<img src="docs/images/hero.webp" alt="TrackFerry：掌控喇叭的神" width="100%">

<br>

[![Release](https://img.shields.io/github/v/release/madrays/trackferry?style=for-the-badge&logo=github&label=Release&labelColor=142c38&color=f2a98f)](https://github.com/madrays/trackferry/releases)
[![Stars](https://img.shields.io/github/stars/madrays/trackferry?style=for-the-badge&logo=github&label=Stars&labelColor=142c38&color=f8c27e)](https://github.com/madrays/trackferry/stargazers)
[![Docker Pulls](https://img.shields.io/docker/pulls/madrays/trackferry?style=for-the-badge&logo=docker&logoColor=white&label=Pulls&labelColor=142c38&color=8fd3d6)](https://hub.docker.com/r/madrays/trackferry)
[![License](https://img.shields.io/badge/License-MIT-b7e4c7?style=for-the-badge&labelColor=142c38)](LICENSE)

<img src="https://img.shields.io/badge/amd64_%7C_arm64_%7C_armv7-142c38?style=flat-square&logo=linux&logoColor=white" alt="amd64、arm64 与 armv7">
<img src="https://img.shields.io/badge/Go-142c38?style=flat-square&logo=go" alt="Go">
<img src="https://img.shields.io/badge/React-142c38?style=flat-square&logo=react" alt="React">
<img src="https://img.shields.io/badge/Rust-142c38?style=flat-square&logo=rust" alt="Rust">
<img src="https://img.shields.io/badge/Kotlin_%C2%B7_Compose-142c38?style=flat-square&logo=kotlin&logoColor=b7e4c7" alt="Kotlin 与 Jetpack Compose">
<img src="https://img.shields.io/badge/WinUI_3_%C2%B7_.NET_8-142c38?style=flat-square&logo=dotnet&logoColor=8fd3d6" alt="WinUI 3 与 .NET 8">
<img src="https://img.shields.io/badge/Android_TV-142c38?style=flat-square&logo=android&logoColor=b7e4c7" alt="Android TV">
<img src="https://img.shields.io/badge/SQLite-142c38?style=flat-square&logo=sqlite&logoColor=8fd3d6" alt="SQLite">

<br><br>

<a href="#快速开始"><img src="docs/images/tab-start.svg" alt="快速开始" height="44"></a>
<a href="#功能"><img src="docs/images/tab-features.svg" alt="功能" height="44"></a>
<a href="#界面"><img src="docs/images/tab-screens.svg" alt="界面" height="44"></a>
<a href="#文档"><img src="docs/images/tab-docs.svg" alt="文档" height="44"></a>
<a href="https://github.com/madrays/trackferry"><img src="docs/images/tab-star.svg" alt="点个星标" height="44"></a>

</div>

<br>

<p align="center">家里会出声的东西，从今天起听同一个人的。</p>

<br>

> [!WARNING]
> **本版本是 Beta。** 安卓和 Windows 原生客户端、家庭多用户第一次发布，可能不稳定，还需要多轮验证和迭代。升级服务端前请先备份 `data` 目录；原生客户端暂不建议作为家里唯一的播放方式。碰到问题欢迎在 [Issues](https://github.com/madrays/trackferry/issues) 反馈。

TrackFerry 住在你的 NAS 里。对小爱说一声，或者在手机上选一首，就能把歌送到小爱音箱、Android TV、DLNA 功放或 Chromecast。手机和电脑也能直接放，家里没有小爱照样用。

歌先从自己的地盘找：飞牛音乐、Navidrome、Jellyfin、Emby，或者一个普通的音乐文件夹，接一家就能用。已经有多家曲库，也可以一起接，同一录音合并显示，按「来源顺序」优先播放。想补歌，再按需添加 Subsonic 服务器和酷我、酷狗、咪咕、网易云等在线音源。启用的来源都找不到时，才把话筒还给小爱。

不知道听什么？四家平台的榜单摆在那，曲库里有的会标出来；网易云上攒的歌单也能整张搬过来。

歌还会跟着你走。厨房音箱上放到一半，坐到沙发上在“切换到”里点一下电视，当前曲目、播放位置和队列就一起换过去；出门前还可以接回手机。小爱音箱能接到多准，取决于设备和音频能否定位。

你只管开口，或者点一下。

## 整体结构

<img src="docs/images/topology.svg" alt="整体结构：网页、安卓和 Windows 原生端等四种发号施令的方式，四处歌源（曲库服务器、音乐文件夹、榜单与歌单、在线找歌），五类出声设备，都经过 NAS 上的 TrackFerry" width="100%">

几端分工：

- **服务端**（Go + SQLite）：NAS 上一个 Docker 容器，是大脑。听小爱的对话、找歌、推流、记账，网页关了它照样干活。
- **网页**（React + TypeScript，嵌在服务端里）：手机、平板、电脑打开就能用，装到主屏就是一个应用。遥控所有喇叭，也能自己出声。
- **原生客户端（Beta）**：[安卓](android-native/README.md)（Kotlin + Jetpack Compose + Media3）和 [Windows](windows-native/README.md)（WinUI 3 + .NET 8），共用一份 Rust 核心 [native-core](native-core/README.md)。锁屏和通知栏能控制，后台不掉线。
- **电视端**（Kotlin + Compose for TV + Media3）：Android TV 应用。大屏点歌、看歌词，自己就是一只喇叭，也能被手机遥控、和手机互相接力。

## 一句话，三秒钟

<img src="docs/images/desk-flow.webp" alt="流转：一句“放一首成都”经过曲库、四个在线音源，最终在客厅音箱出声" width="100%">

对客厅的小爱说“放一首成都”。

曲库里没有。四家在线音源同时问，网易云先给出完整版。TrackFerry 先让小爱安静，再把歌推给音箱，等音箱真的取了流、报了在播，最后把音量还回去。图里这一次，从听到点歌到音箱出声用了 3.1 秒。

这一路经过了谁、为什么选这首、每一步花了多久，都画在“流转”页上，事后还能回放。小爱嘴快想抢在前奏前面说“好的”？有三种压法，按音箱选。

## 功能

<img src="docs/images/hero.svg" alt="小爱点歌，曲库优先" width="100%">

<table>
<tr>
<td width="33%" valign="top"><h3>🗣️ 开口点歌</h3>歌名、歌手、专辑、歌单、收藏都能点，“放热歌榜”“放我网易云喜欢的歌”也行。“换成林屿的版本”“收藏这首”接得住，听错一个字会按曲库纠正。</td>
<td width="33%" valign="top"><h3>🎵 几家曲库，一个曲库</h3>飞牛音乐、Navidrome、Jellyfin、Emby、音乐文件夹可以同时开，在「来源顺序」里排先后。同一首歌只显示一份，放排前面的；那家连不上，自动换下一家。</td>
<td width="33%" valign="top"><h3>🌊 在线补歌</h3>曲库没有的，先问你加的 Subsonic 服务器，再从酷我、酷狗、咪咕、网易云找免费完整版；登录自己的网易云，会员能听的也能放。每个来源单独开关。</td>
</tr>
<tr>
<td valign="top"><h3>🏆 榜单</h3>网易云、酷我、酷狗、QQ 音乐各四张，每张前 100 首。曲库有的会标出来，能只放曲库有的，能存成歌单。电视上也有。</td>
<td valign="top"><h3>☁️ 网易云歌单</h3>贴分享链接，或从登录的账号里挑，“我喜欢的音乐”也行，每天自动同步。曲库没有的歌进缺歌清单，能导出表格，补进曲库后自己消失。</td>
<td valign="top"><h3>❤️ 收藏和歌单</h3>收藏页汇总各个来源，同一录音只显示一行。新建歌单可选 TrackFerry 或支持创建的曲库。同名歌单可一起加，也可以指定来源。用榜单存出的本地歌单一样能换封面、改名和删除。</td>
</tr>
<tr>
<td valign="top"><h3>📡 投放</h3>DLNA 和 Chromecast 设备直接出现在“切换到”里，由服务器驱动。设备掉线自动重连，被别的应用占着不硬抢。</td>
<td valign="top"><h3>📺 电视端</h3>同一局域网里自动找到 NAS，输入配对码就连上。曲库、搜索、榜单、歌词都在大屏上，声音从电视出。</td>
<td valign="top"><h3>🔀 接力</h3>正在放的歌，可以从音箱换到电视，再接回手机。队列和播放方式一起带过去，支持定位的音频从原进度附近接着放。</td>
</tr>
<tr>
<td valign="top"><h3>🎚️ 真实音质</h3>“此刻”页标的是实际取到的格式和码率，不是猜的。点一下看同一首歌的其他版本，从当前进度换过去。音箱放不了无损，可以先在 NAS 上转成 MP3。</td>
<td valign="top"><h3>🔁 连续播放</h3>专辑、歌手、收藏、歌单、榜单按各自的列表放；单曲播完可停止，也可从曲库或收藏里接随机音乐。想听的排到“下一首放”。故事歌单可以排除出音乐随机，按集数播一遍，并记住听到哪一集。</td>
<td valign="top"><h3>🤫 压住小爱</h3>普通、加强、等她说完，三种方式按音箱选。小爱负责听，TrackFerry 负责放；听歌时和她聊两句，聊完从断点接着唱。</td>
</tr>
<tr>
<td valign="top"><h3>🔊 多台音箱</h3>每台各放各的，分别设为不接入、观察或接管。观察只记录会放什么，不出声，适合先试再交权。</td>
<td valign="top"><h3>🧹 缓存与空间</h3>线上歌、转码的 MP3、封面共用一个上限，默认 4 GB，满了先删最久没用的。放在哪、盘还剩多少、各占多少一眼看清，能分类清空。</td>
<td valign="top"><h3>🔔 事件推送</h3>放了一首歌、有歌放不了、音箱上的一句话、歌单刷新了，签好名 POST 到你给的地址，送不到再试 3 次。</td>
</tr>
<tr>
<td valign="top"><h3>🏠 Home Assistant</h3>每只音箱都是一个媒体播放器，状态实时推送，歌词、队列和控制都能接进自动化。</td>
<td valign="top"><h3>🤖 AI 问答（实验性）</h3>对小爱说口令进入，接上自己的大模型问问题，回答用选好的声音播报。哼不出歌名？说一句歌词或描述一下，它帮你猜是哪首。</td>
<td valign="top"><h3>⬆️ 一键更新</h3>设置页点一下就升级。更新包验签，新版本起不来自动退回旧版本。</td>
</tr>
<tr>
<td valign="top"><h3>📱 原生客户端（Beta）</h3>安卓和 Windows 纯原生 App：锁屏和通知栏控制、后台不掉线、局域网自动找到服务端，App 里一键更新自己和服务端。</td>
<td valign="top"><h3>👨‍👩‍👧 家庭成员（Beta）</h3>每人一个账号。收藏和歌单全家共用，歌单可以指定专人管，闹钟按人和音箱授权；系统设置只有管理员能动。</td>
<td valign="top"><h3>⏰ 音乐闹钟</h3>到点用收藏、歌单、榜单或单曲叫醒，按法定工作日和调休响；响铃时说「停止播放」就停。</td>
</tr>
</table>

## 几个常用例子

- **开口放自己曲库里的歌。** 连好曲库后，对小爱说「播放晴天」，或者在手机上搜到这首歌，再选要出声的设备。只有一个曲库时，连好就可以听。
- **收藏一首歌，顺手加到通勤歌单。** 点红心或说「收藏这首」，在收藏页就能看见这首歌的位置。说「加到通勤歌单」，会写入能访问的完全同名歌单。只想加到飞牛，就说「加到飞牛的通勤歌单」。
- **睡前故事从昨天那一集接着听。** 建张「睡前故事」歌单，在「顺序与进度」里按集数排序、开启按顺序播放一次和跨设备记进度，再把其中的曲目排除出音乐随机。明天直接说「播放睡前故事歌单」，或在手机、电视上点「继续播放」。前奏和说书就此各走各的。

## 界面

### 📱 手机：口袋里的总控台

<p align="center">
  <img src="docs/images/m-home.webp" alt="此刻：歌词与真实音质" width="24%">
  <img src="docs/images/m-search.webp" alt="搜索" width="24%">
  <img src="docs/images/m-library.webp" alt="曲库" width="24%">
  <img src="docs/images/m-speakers.webp" alt="音箱" width="24%">
</p>

<p align="center">
  <img src="docs/images/m-flow.webp" alt="流转" width="24%">
  <img src="docs/images/m-tv.webp" alt="电视和投放" width="24%">
  <img src="docs/images/m-settings.webp" alt="设置" width="24%">
  <img src="docs/images/m-versions.webp" alt="换个版本" width="24%">
</p>

- **此刻**：歌词跟着唱，切歌、拖进度、调音量、换播放方式、收藏、加歌单、换一只喇叭，都在一屏里
- **搜索**：曲库和在线音源一起搜，在线结果也按歌手、专辑分好组，点一下就放，也能排到下一首
- **曲库**：几家曲库合成一份，收藏、歌单、专辑、歌手、随手翻到的，每一处都能整张、整单连播；网易云歌单也在“歌单”里
- **榜单**：四家平台的榜单，曲库有的会标出来，每首写明是曲库有、平台有还是按歌名找
- **音箱**：每台的模式、音量、队列和压住小爱的方式，一眼看完
- **电视和投放**：配对电视，开关 DLNA 和 Chromecast；也能用浏览器自带的 AirPlay 或 Cast 把这台手机的声音送出去
- **整页跟着封面变色**，底栏是会折射的液态玻璃。好看不算功能，但确实好看

安卓手机和 Windows 电脑也可以装原生客户端（Beta，见[安装与更新](docs/usage.md#安装与更新原生客户端)）。它连接同一台服务器，支持锁屏、通知栏和耳机控制。

### 🖥️ 电脑：同一套，更宽

| 此刻 | 曲库 |
| :---: | :---: |
| ![此刻](docs/images/desk-home.webp) | ![曲库](docs/images/readme-library.webp) |

### 📺 电视：大屏也归它管

| 首页 | 正在播放 |
| :---: | :---: |
| ![电视首页](docs/images/tv-home.webp) | ![电视正在播放](docs/images/tv-player.webp) |

网页「设置 → 下载客户端」里按服务器自己的版本给出安卓、Windows（这两个是 Beta）、电视盒子和飞牛应用包。
也可以去 [Releases](https://github.com/madrays/trackferry/releases) 找同名文件——64 位盒子用
`trackferry-tv-<版本>-android-arm64-v8a.apk`，32 位用 `...-armeabi-v7a.apk`（拿不准就用 32 位的，
64 位盒子也能装），之后可以在设置页一键更新。说明见 [docs/android-tv.md](docs/android-tv.md)。

### 📚 从手机继续到电视

| 手机 · 歌单顺序与进度 | Android TV · 继续播放 |
| :---: | :---: |
| <img src="docs/images/readme-listening.webp" alt="手机上的顺序和进度设置" width="280"> | <img src="docs/images/readme-tv-listening.webp" alt="Android TV 上的歌单与继续播放按钮" width="620"> |

在手机或网页上编辑歌单、换封面和设置顺序。电视上可以选集、继续播放或从头开始，播放进度记在服务器上。

<sub>界面截图来自网页和 Android TV 模拟器，使用演示曲库与测试设备。</sub>

## 快速开始

准备一台 NAS（amd64 或 arm64；32 位 armv7 也有镜像，但还没在实机上测过）。要用小爱点歌时，再准备同一局域网内的小爱音箱。只用手机、电脑、电视或投放设备也可以。

两种装法，选一个：

- **Docker**（下面这段）：任何有 Docker 的 NAS 都能用。
- **飞牛应用包**：fnOS 用户按 CPU 装 `trackferry-<版本>-fnos-x86.fpk` 或 `-fnos-arm.fpk`，在应用中心里点装，不需要 Docker、不用写配置。
  装完打开桌面图标，**初始化码直接显示在页面上**。详见 [fnos-app/README.md](fnos-app/README.md)。

**1. 下载部署文件**

```sh
mkdir -p trackferry && cd trackferry && curl -fLO https://raw.githubusercontent.com/madrays/trackferry/main/compose.yaml
```

**2. 看一眼配置**

`compose.yaml` 里可能要改的只有三处：

- **端口**：默认 18561，电视端自动用 18562；
- **音乐文件夹**：只读挂一个文件夹当曲库（挂上后在「设置 → 曲库 → 音乐文件夹」打开，能和飞牛音乐、Navidrome、Jellyfin、Emby 同时开；只有 Docker 部署能用）；
- **在线歌的缓存**：默认放在 `data/cache`。线上歌、转码的文件、封面共用一个上限，默认 4 GB，满了先删最久没用的，在「设置 → 缓存与空间」里调或分类清空。想把线上歌放到别的盘就挂一个 `/cache`；转码的文件默认在 `data/mp3`，挂了 `/cache` 后可在同一页改成放缓存盘。

音箱从「设置 → 小爱音箱 → 音箱取歌地址」显示的地址取流。请填音箱能访问的 NAS 地址，点「保存并试一下」检查。手机端显示服务器当前用于取流的地址。

> 老版本升级上来的 `compose.yaml` 里如果还留着 `TRACKFERRY_URL`，不删也能用：
> 它只作为全新部署的初始值，页面里设过的值优先。

想用音乐文件夹的话，顺手把 `volumes` 里音乐文件夹那一行的 `#` 去掉，改成自己的路径，末尾的 `:ro` 保留；起来后在「设置 → 曲库 → 音乐文件夹」把开关打开：

```yaml
- /vol1/1000/Music:/music:ro
```

> [!WARNING]
> **音箱放 FLAC 不出声？** L05B、L05C、LX05、L16A 等型号放不了无损，TrackFerry 默认先把无损歌转成 320k MP3 再给它们（你的能放无损就在音箱页关掉“无损转 MP3”）。飞牛音乐里的歌由飞牛转，默认镜像就行（48 kHz 的歌结尾会少最多 2 秒左右）。音乐文件夹里的歌要 ffmpeg：把 `compose.yaml` 里的 `image` 改成 **`madrays/trackferry:ffmpeg`**。别的型号不出声，装了 ffmpeg 后在“音箱”页点开那台音箱，打开 **“无损转 MP3”**。
>
> ffmpeg 的代价：每首歌第一次要等几秒（ARM 小盒子可能十几秒）、转码时占一个 CPU 核、MP3 有损；这个镜像约 220 MB，不能在设置页一键更新。详见[无损转 MP3](docs/configuration.md#无损转-mp3)。

**3. 启动**

```sh
docker compose up -d
```

**4. 拿到初始化码**

码在容器启动日志里，单独一个框，`docker compose logs trackferry` 就能看到。
也可以用命令再看一次：

```sh
docker exec trackferry /trackferry setup-code
```

**5. 完成设置**

打开 `http://<NAS 地址>:18561`，填初始化码，设管理密码，然后：

- 在「设置 → 曲库」连上飞牛音乐、Navidrome、Jellyfin、Emby，或打开音乐文件夹；接一家就能用，开了不止一家再在「来源顺序」里排先后。有补歌需要，可以在「设置 → 找歌」另加 Subsonic 服务器；
- 有小爱就登录小米账号（没有可以跳过），先把音箱设为“观察”，看过流转觉得靠谱，再改成“接管”。

**6. 装到手机，全家一起用**

iPhone 用 Safari 打开，分享 → 添加到主屏幕。

安卓和 Windows 也可以装原生客户端（Beta）：在网页「设置 → 下载客户端」下载，锁屏能控制、后台不掉线，App 里一键更新。
两种方式的取舍见[装到手机或电脑桌面](docs/usage.md#装到手机或电脑桌面)。

只有管理员一个账号时，全家用同一个管理密码登录；想各用各的，在「设置 → 设备与安全 → 家庭成员」给家人开账号（Beta），见[家庭成员与权限](docs/usage.md#家庭成员与权限)。每台设备会自动起个名字，在「设置 → 设备与安全 → 这台设备」里改成“客厅 iPad”这样好认的，往音箱送歌时会写上是谁点的。见[家里多人一起用](docs/usage.md#家里多人一起用)。

**7. 电视和投放（可选）**

- **电视：** 在 [Releases](https://github.com/madrays/trackferry/releases) 下载电视应用装到盒子上，打开后选这台 NAS，在网页“更多 → 电视和投放 → 配对电视”里输入屏幕上的配对码。
- **投放：** 同一个页面里打开局域网里的 DLNA / Chromecast 设备，它就出现在“切换到”里。

> [!IMPORTANT]
> 接管前，先让 xiaomusic 等程序退出对这台音箱的控制。一只喇叭只能有一个神。

> [!TIP]
> 管理页打不开或音箱不出声，先检查 TCP 18561。电视可用 HTTPS 反代这个端口，局域网直连用 TCP 18562。UDP 5353 用于自动发现，不能组播时仍可手动连接。DLNA 搜索使用 UDP 1900。见[部署教程](docs/deployment.md#第四步放行端口)。

<details>
<summary><b>更新</b></summary>

两种装法，更新方式不一样。

**Docker 部署**

“设置 → 关于”会提示新版本，点“更新”即可——它把新程序下载到 `data/update`，下次启动时接管，
镜像本身不动，起不来会自动退回旧版本。用的是 `ffmpeg` 镜像时没有这个按钮，用下面的命令更新。

也可以用命令：先备份 `data`，再在 `compose.yaml` 所在目录执行：

```sh
docker compose pull && docker compose up -d
```

**飞牛应用包（fnOS）**

在应用中心里更新，和别的应用一样：有新版时应用中心会提示，点更新即可。

不想等应用中心审核，就在「设置 → 关于」打开「抢先更新」，新版本一发布就能在页面里直接装；应用中心更新到同一版后自动换回去。

- 升级走应用中心，或抢先更新；
- 数据（管理密码、曲库索引、音箱设置、缓存）都保留，位置不变；
- 缓存目录如果放在你自己授权的目录里，升级也不会动它。

</details>

<details>
<summary><b>从源码构建</b></summary>

```sh
git clone https://github.com/madrays/trackferry.git && cd trackferry
```

修改 `compose.yaml` 后执行：

```sh
docker compose -f compose.yaml -f compose.build.yaml up -d --build
```

</details>

## 文档

| 使用 | 了解与参与 |
| --- | --- |
| 🚀 [部署教程](docs/deployment.md) | 🧭 [架构](docs/architecture.md) |
| 🗣️ [使用说明](docs/usage.md) | 🔌 [接口](docs/api.md) |
| 📱 [装到手机](docs/usage.md#装到手机或电脑桌面) | 🎧 [音箱的三种模式](docs/usage.md#音箱的三种模式) |
| 📺 [电视端](docs/android-tv.md) | 🔁 [连续播放](docs/usage.md#连续播放) |
| 📲 [原生客户端（Beta）](docs/usage.md#安装与更新原生客户端) | 🐟 [飞牛应用包](fnos-app/README.md) |
| 🏠 [接入 Home Assistant](docs/homeassistant.md) | 🤝 [参与贡献](CONTRIBUTING.md) |
| ⚙️ [配置](docs/configuration.md) | 📝 [更新记录](CHANGELOG.md) |
| 🩺 [问题排查](docs/troubleshooting.md) | 💛 [致谢](docs/credits.md) |
| 🔐 [隐私与安全](docs/security.md) | 🔔 [事件推送](docs/api.md#事件推送) |
| 🎵 [曲库从哪来](docs/usage.md#曲库从哪来) | 🤖 [AI 问答（实验性）](docs/usage.md#ai-问答实验性) |
| 🏆 [榜单和网易云歌单](docs/usage.md#榜单和网易云歌单) | ❤️ [收藏和歌单](docs/usage.md#收藏和歌单) |
| 📚 [故事歌单与跨设备进度](docs/usage.md#睡前故事从昨天那一集接着听) | 🔄 [更新与退回](docs/deployment.md#更新与退回) |

## 参与

<img src="https://tfapi.iuio.de/add55890/card.svg" alt="下一程 · 原生客户端：第一档 ¥500 已攒满，安卓 + Windows 原生端正在公测；下一档 iOS + Mac 原生端从 ¥1000 改成了 ¥3000；底下一栏是已经上船的同路人" width="100%">

第一档 ¥500 攒满了，谢谢每一位同路人：安卓和 Windows 原生端已经做出来，正在公测。下一档是 iOS + Mac，原定 ~~¥1000~~，现在是 **¥3000**——¥1000 是做安卓前拍脑袋定的，真做起来才知道：苹果年费、测试真机、四端一起维护，咖啡和头发都在超支。只好厚着脸皮改一改，见谅。已经攒下的每一分都算数。进度是实时的，收到赞赏那一刻就变，设置页“关于”里看到的是同一份数字。

问题和建议请提 [Issue](https://github.com/madrays/trackferry/issues)，改代码前看一下[贡献说明](CONTRIBUTING.md)。

<img src="docs/images/community.webp" alt="掌控喇叭的神：QQ 交流群 126231567，WX 支持码" width="100%">

<p align="center">
  <a href="https://qm.qq.com/q/BiVvUNeUiA"><img src="https://img.shields.io/badge/QQ_%E4%BA%A4%E6%B5%81%E7%BE%A4-126231567_%E4%B8%80%E9%94%AE%E5%8A%A0%E7%BE%A4-8fd3d6?style=for-the-badge&logo=tencentqq&logoColor=8fd3d6&labelColor=142c38" alt="QQ 交流群 126231567 一键加群"></a>
  <a href="https://tfapi.iuio.de/claim"><img src="https://img.shields.io/badge/%E8%80%81%E7%A5%96%E7%BE%A4-%E8%87%AA%E5%8A%A9%E5%85%A5%E7%BE%A4%20%2F%20%E6%94%B9%E5%90%8D%E7%89%87-f4c95d?style=for-the-badge&logo=wechat&logoColor=f4c95d&labelColor=142c38" alt="老祖群 自助入群 / 修改名片"></a>
</p>

想聊用法、交流折腾心得，扫左边进 QQ 交流群（群号 126231567），手机上也可以直接点上方徽章一键加群；觉得好用想请作者喝一杯，扫右边微信赞赏码，V50 随缘，音量随你。赞赏记录会登上[同路人](https://tfapi.iuio.de/claim)页，**累计满 20 元可凭微信单号自助领取 7 天微信「老祖群」二维码**（和同好深聊音箱玩法，群友需求优先琢磨），也可自助修改一次头像、留名与留言。设置页“关于”与“同路人”里也有对应入口。

<div align="center">

喜欢 TrackFerry 的话，点个 ⭐ 吧。

<a href="https://star-history.com/#madrays/trackferry&Date">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="https://api.star-history.com/svg?repos=madrays/trackferry&type=Date&theme=dark">
    <img src="https://api.star-history.com/svg?repos=madrays/trackferry&type=Date" alt="星标趋势" width="720">
  </picture>
</a>

</div>

## 同路人

TrackFerry 最早就是用了 [xiaomusic](https://github.com/hanxi/xiaomusic) 之后才想做的。现在 xiaomusic 停更了，作者 hanxi 转去做 Songloft，停更公告里还顺手推荐了 TrackFerry，感谢大佬抬一手 🙏

TrackFerry 不合用的话，这两个也值得看看：

<table>
<tr>
<td width="50%" align="center" valign="top">
<a href="https://github.com/songloft-org/songloft"><img src="https://raw.githubusercontent.com/songloft-org/songloft/main/docs/public/social-preview.png" alt="Songloft" width="100%"></a>
<h3>🎵 Songloft</h3>
<sub>xiaomusic 作者的新项目 · 插件化、无广告的音乐服务器</sub>
<br><br>
<a href="https://github.com/songloft-org/songloft"><img src="https://img.shields.io/github/stars/songloft-org/songloft?style=flat-square&logo=github&label=Stars&labelColor=142c38&color=8fd3d6" alt="Songloft 星标"></a>
<a href="https://songloft.hanxi.cc/"><img src="https://img.shields.io/badge/%E6%96%87%E6%A1%A3-songloft.hanxi.cc-b7e4c7?style=flat-square&labelColor=142c38" alt="Songloft 文档"></a>
</td>
<td width="50%" align="center" valign="top">
<a href="https://github.com/ziyang89/xiaoai-jukebox"><img src="https://raw.githubusercontent.com/ziyang89/xiaoai-jukebox/main/docs/screenshots/overview.png" alt="小爱点歌台" width="100%"></a>
<h3>🎤 小爱点歌台</h3>
<sub>XiaoAI Jukebox · 一只小爱，一屋子人一起点歌</sub>
<br><br>
<a href="https://github.com/ziyang89/xiaoai-jukebox"><img src="https://img.shields.io/github/stars/ziyang89/xiaoai-jukebox?style=flat-square&logo=github&label=Stars&labelColor=142c38&color=f8c27e" alt="小爱点歌台星标"></a>
<img src="https://img.shields.io/badge/%E4%BE%9D%E8%B5%96-0-f2a98f?style=flat-square&labelColor=142c38" alt="零依赖">
</td>
</tr>
<tr>
<td valign="top">

- 📚 自己就是曲库，管本地音乐，也能放视频
- 🧩 插件随便装，功能比我们多得多
- 📱 安卓、iOS、Windows、macOS、鸿蒙都有原生客户端
- 📺 还有 Kodi 插件，Xbox、Apple TV 上也能听
- 🎒 手机上不用服务器也能直接放

</td>
<td valign="top">

- 📲 手机扫码就能点，不用装 App
- 🗳️ 切歌要投票过半，谁也别想一人霸屏
- 👍 三个人点赞，这首就往前挪一位
- ⏰ 到点自动停，队列留着明天接着听
- 💬 带聊天室和点歌打榜，办公室里很热闹

</td>
</tr>
</table>

怎么选？

| | ⛴️ TrackFerry | 🎵 Songloft | 🎤 小爱点歌台 |
| --- | --- | --- | --- |
| 主要管 | 家里的喇叭谁来放 | 一整套音乐服务器 | 一只音箱大家一起点 |
| 歌从哪来 | 接现成的飞牛、Navidrome、Jellyfin、Emby、文件夹，没有再去网上找 | 自己管本地曲库，插件扩展 | 在线搜，播过的存到本地 |
| 在哪用 | 网页 + Android TV，安卓 / Windows 原生端（Beta） | 全平台原生客户端 + Kodi | 网页，扫码就进 |
| 适合 | 想让小爱、电视、功放乖乖听话 | 想要功能多、客户端全 | 办公室，或一家人抢一只音箱 |

## 版权与使用说明

TrackFerry 是面向个人与家庭的自托管本地音乐播放与管理工具，使用前请留意以下约定：

- **不提供音频内容**：TrackFerry 不内置、不托管、不分发任何音频或受版权保护的资源。
- **仅限合法自建与非商业自用**：仅用于管理个人合法获得的音乐文件、用户自行授权的账号，以及用户自行架设的标准 Subsonic / 媒体服务器（例如跨住处 NAS 之间的自建曲库同步）。缓存或同步到本地的文件仅限个人与家庭非商业自用，请勿公开传播或搭建对外公共服务。
- **第三方服务与责任自担**：用户自行接入的第三方服务器、公开接口及音频、封面、歌词内容的版权均归词曲作者、唱片公司与原平台所有。使用相关功能请遵守所在国家/地区的法律法规，因不当使用引发的法律责任由使用者自行承担，项目作者与贡献者不承担相关责任。
- **商标声明**：项目与文档中提及的品牌、平台与协议名称（如小米、小爱音箱、飞牛、Navidrome、Jellyfin、Emby、Subsonic、Home Assistant 等）均归各自权利人所有，仅用于兼容与互操作说明，与 TrackFerry 无关联、授权或背书关系。
- **隐私与数据**：所有账号凭据、曲库索引与播放记录均保存在你自己的设备上，详见[隐私与安全](docs/security.md)。
- **权利人反馈**：如版权或商标权利人认为本项目代码或文档存在不妥之处，请通过 [GitHub Issues](https://github.com/madrays/trackferry/issues) 联系，核实后会及时处理。

请尊重知识产权，支持正版音乐。

## 致谢与许可

感谢 [xiaomusic](https://github.com/hanxi/xiaomusic)、[fnmusic-miot](https://github.com/le5inioo/fnmusic-miot)、[songloft-plugin-miot](https://github.com/songloft-org/songloft-plugin-miot)、[fnos_music_ext](https://github.com/javycoder/fnos_music_ext) 和 [musicdl](https://github.com/CharlesPikachu/musicdl)。

TrackFerry 以 [MIT](LICENSE) 许可开源。
