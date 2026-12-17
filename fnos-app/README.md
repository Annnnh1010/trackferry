# 飞牛应用包

把 TrackFerry 打成飞牛 fnOS 的 `.fpk`，在应用中心里一键装、一键起停。

```
./build.sh                 x86 与 ARM 各打一个包（不签名：自用、侧载）
./build.sh --sign          签名（上架应用中心）
./build.sh --arch arm      只打一个架构
```

产物：仓库根的 `dist/trackferry-<版本>-fnos-x86.fpk` 与 `-fnos-arm.fpk`。

---

## 为什么不用 Docker

同一件事有两种做法：

| | Docker 项目 | 直接跑程序（这个包） |
|---|---|---|
| 声明方式 | `config/resource` 里写 `docker-project` | `app/server/` 放可执行文件 |
| 谁管进程 | 应用中心拉起容器 | `cmd/main` 自己起、自己看 |
| 装机体积 | 拉镜像（几十 MB 起） | 包自带，约 13 MB |
| 网络 | 要映射端口 | 就是宿主网络，音箱取歌不用转 |
| 宿主的 ffmpeg | 用不上 | 能用上 |

TrackFerry 是单个静态二进制（`CGO_ENABLED=0`，SQLite 用纯 Go 的 modernc 实现），
没有运行时依赖，所以直接跑更划算。代价是进程管理要自己写，见下面的 `cmd/main`。

---

## 目录结构

```
fnos-app/
├── manifest                应用元数据：名字、版本、平台、端口、更新说明
├── ICON.PNG                64×64，应用中心列表图标（「跃水」APNG）
├── ICON_256.PNG            256×256，应用中心详情与桌面图标（「跃水」APNG）
├── config/
│   ├── privilege           run-as: package，以专用用户 trackferry 运行
│   └── resource            声明「应用文件」共享目录（放 初始化码.txt）
├── app/
│   ├── server/             程序本体（构建时现编，不进 Git）
│   └── ui/
│       ├── config          桌面图标定义，入口名 = desktop_applaunchname
│       └── images/         「跃水」动态桌面图标 64 / 256（APNG）
├── cmd/                    生命周期脚本，见下
├── wizard/                 四份向导，见下
├── build.sh                检查 + 编译 + 打包 + 自检
└── .gitignore
```

桌面入口通过 `app/ui/config` 的 `images/icon_{0}.png` 加载 `icon_64.png` 和
`icon_256.png`，包根目录的 `ICON.PNG` 和 `ICON_256.PNG`
同样使用循环播放的「跃水」APNG，默认帧保留原来的金鱼标志。
更新图标时请同步替换并保留动画帧，避免飞牛应用中心与桌面回退为静态图。
`app/ui/favicon.png` 只在网页标签上用，保持几 KB 的静态图。

---

## 构建

需要 Go、Node（检查 JSON 用）和 fnpack ≥ 1.3.3：

```bash
curl -L https://static2.fnnas.com/fnpack/fnpack-1.3.3-darwin-arm64 -o ~/bin/fnpack && chmod +x ~/bin/fnpack
./build.sh
```

`build.sh` 不改仓库里的任何文件。每个架构：

1. **打包前检查**——这些 fnpack 打得出来、应用中心却不收：
   - `appname` 是 `trackferry`（和上架登记的名字绑定，永远不能改）
   - `manifest` 的 `version` 等于仓库根的 `VERSION`
   - `changelog` 以「版本号：」开头、不超过 300 字
   - `desktop_applaunchname` 不超过 32 个字符，且在 `app/ui/config` 里有同名入口
   - 没有 CRLF 换行；JSON 都合法；`cmd/*` 没有语法错误
   - 四个图标尺寸对、都是 PNG、都不超过 1 MB
2. 把包的内容复制到 `dist/fnos-build/<arch>/`，把 `platform=` 改成这个架构，
   编译**这一个架构**的程序放进 `app/server/`，给 `cmd/*` 加执行位。
3. 在那个目录里 `fnpack build`，产物挪到 `dist/` 并带上版本和架构。
   （fnpack 把产物写在当前目录；留在包目录里，下次打包会把它一起打进去。）
4. **打包后自检**：包里有该有的文件、`platform` 对、程序是这个架构的；
   签名时还要有 `META-INF/` 的三个文件，并逐个核对 `checksums.json` 里的 SHA-256。

**为什么分两个包**：飞牛的规范是 `platform=all` 只用于不带架构相关程序的包。
分开后各约 13 MB（原来一个通用包 25 MB）。装错架构时，`install_callback`
会直接说该下哪个文件名。

### 签名

侧载不查签名，自用用默认的不签名即可。上架应用中心必须签：

```bash
# 证书二选一：导入到 fnpack，或放进 .private/ 或 .private/fnos/（不进 Git）
fnpack cert import -key developer.key -crt developer.crt
./build.sh --sign
```

- **私钥永远只在本机**：不提交、不发给任何人、不贴进聊天。
- 证书一年有效。过期后打包照样“成功”，上传会被拒——`build.sh --sign`
  过期直接失败，30 天内过期会提醒。
- 签完之后包里任何改动都会让签名失效；所有修改都在 `fnpack build` 之前完成。
- 平台上传时依次校验：签名 → appname → 版本号（必须比上一版大）。

### 发版

`scripts/release.sh x.y.z` 会把版本号写进 `manifest`，并要求先写好
`changelog=x.y.z：……`（应用中心里显示的那句，用户看得懂的一两句话）。
`scripts/check-release.sh` 每次提交都核对这两项。
`scripts/publish.sh` 调 `build.sh` 打两个包、各签一份 TrackFerry 的更新签名，
随 Release 一起上传；本机有飞牛开发者证书时自动加 `--sign`。

上架前还要自己做的：在每个支持的 fnOS 版本和架构上实际装一遍（`os_min_version`
要写真正测过的版本），准备真实截图。

---

## manifest 关键字段

```ini
appname=trackferry              # 唯一标识，决定 /var/apps/trackferry；永远不改
version=1.15.0                  # scripts/release.sh 写，必须和 VERSION 一致、只增不减
display_name=TrackFerry
platform=x86                    # build.sh 按架构改成 x86 / arm
source=thirdparty
service_port=18561              # 网页端口，电视端固定 +1
checkport=false                 # 端口检查在 cmd/main 里做：要说清是谁占着，升级时旧进程也不该被误判
ctl_stop=true                   # 让用户能启停
install_type=                   # 空：安装时由用户选存储空间，数据跟着走
disable_authorization_path=false # 要「授权目录」：另设缓存目录时靠它
desktop_uidir=ui
desktop_applaunchname=trackferry.Application
changelog=1.15.0：……            # 应用中心显示，一两句用户看得懂的话
```

---

## 四份向导

| 文件 | 何时出现 | 收集什么 |
|---|---|---|
| `wizard/install` | 安装时 | `wizard_cache_dir`（可留空） |
| `wizard/upgrade` | 升级时 | 无，只说明数据会保留 |
| `wizard/uninstall` | 卸载时 | `wizard_delete_data`（保留 / 删除） |
| `wizard/config` | 应用设置 | `wizard_cache_dir`（可留空） |

字段值会变成同名环境变量交给 `cmd/` 下的脚本，所以字段名改动等于改接口。
缓存目录另外记在 `var/cache_dir`：应用中心平时起停应用时不保证带着向导的值，
只靠环境变量的话，重启后设置会丢。

**能用的标签只有 `<b>` 和 `<br>`**。`<div style="...">` 会被飞牛的渲染器
连同样式一起剥掉，只剩纯文本——想做层次就靠全角空格缩进。

**没有目录选择器**。字段类型只有 text / password / radio / checkbox /
select / switch / tips，所以缓存目录只能手填路径。

**布尔值要用 radio**。`switch` 类型配 `initValue: false` 会被 fnpack 判为非法：

```
Packing failed. File "uninstall" is not valid due to JSON format or content validation failure.
```

改成 `radio` + 字符串 `"true"` / `"false"` 才过。

---

## 生命周期脚本

脚本都用 `bash 脚本` 互相调用，不依赖执行位（以前包里的 `cmd/*` 没有 x 位，
`[ -x main ] || exit 0` 让升级前的停服务被悄悄跳过）。

| 脚本 | 职责 |
|---|---|
| `install_init` | 认 CPU 架构；检查缓存目录（同 `config_init`） |
| `install_callback` | 确认包里有这台机器架构的程序；建数据目录；记下缓存目录 |
| `upgrade_init` | 停服务 |
| `upgrade_callback` | 同 `install_callback` 的检查；清掉旧 pid 文件 |
| `uninstall_init` | 停服务 |
| `uninstall_callback` | 停服务；选了“删掉”才清空应用数据目录 |
| `config_init` | 检查缓存目录：完整路径、不是系统目录、不是存储空间根、不在应用数据目录里 |
| `config_callback` | 记下缓存目录；原本在运行才重启 |
| **`main`** | `start` / `stop` / `restart` / `status` |

失败时给用户看的那句话写进 `$TRIM_TEMP_LOGFILE`，应用中心会弹出来；
`main status` 按规范返回 0（在运行）或 3（没在运行）。

`main` 里做这几件事：

**1. 只认自己的进程**

`app.pid` 里的号要核对 `/proc/<pid>/cmdline` 确实是 `server/trackferry-*`。
NAS 重启后旧 pid 可能已经分给了别的进程：只看 `kill -0` 的话，`start`
会以为已经在跑、`stop` 会去杀不相干的进程。pid 文件丢了但程序还在跑时，
`status` 会认回它，`start` 会先停掉它再起。

**2. 端口固定，不顺延**

```bash
PORT="${TRIM_SERVICE_PORT:-18561}"
TVPORT=$((PORT + 1))          # 18562
```

桌面图标、音箱取歌地址、电视连接端口都按它算。被占就启动失败，
并说清多半是旧的 Docker 版 TrackFerry。

**3. 起进程并降权**

脚本本身是普通用户（`run-as: package`）就直接 `setsid nohup`；以 root 跑时用
`setpriv` / `runuser` 切到数据目录的属主，程序绝不以 root 运行。
属主只修正不对的文件，不再每次 `chown -R` 整个数据目录。

**4. 渲染配置并写初始化码说明**

```yaml
data_dir: "<TRIM_PKGVAR>/data"
public_base_url: "http://<探测到的局域网 IP>:18561"
takeover_speakers:
  - "*"
update_check: true
```

`public_base_url` 只是默认值。页面「设置 → 小爱音箱 → 音箱取歌地址」存的值在数据库里，
优先于它，每次启动重写配置也不会被冲掉。

初始化码写到「应用文件」共享目录的 `初始化码.txt`，设好密码后自动改成
"已经设置过"，并写上忘记密码时怎么重置。页面上也直接显示初始化码。

**5. 缓存目录（软链）**

`mp3`、`cache`、`thumbs`、`netcovers` 四类缓存按设置放到另设的目录或数据目录里，
程序眼里路径不变。换位置时**先复制、复制成功才删旧的**；复制失败就原样留着、
日志里写一行。另设的目录用不了（多半没授权）时不阻止启动，缓存照旧放在原处：

```
[WARN] 缓存目录用不了：/vol1/1000/Cache/trackferry
       多半是没授权。到「应用设置 → 授权目录」把它加进去（读写），再重启应用。
```

**日志在哪**：「应用文件」共享目录里的 `运行日志.log`（文件管理 →「应用文件」→ trackferry），和 `初始化码.txt` 放在一起，用户不用 SSH 就能打开。应用数据目录用户看不到，所以不放那里；共享目录写不进时才退回应用数据目录的 `app.log`。从旧版本升级上来时，旧 `app.log` 会在第一次启动时并进来。

**日志轮转**：`运行日志.log` 超过 20 MB 只留最后 4000 行。

---

## 缓存目录与授权

缓存默认放在应用数据目录，跟着安装时选的存储空间走，什么都不用做。
只有想放到别处时才需要授权：

```
应用设置 → 授权目录 → 添加 /vol1/1000/Cache/trackferry → 权限选「读写」→ 重启应用
```

**为什么要授权**：程序以专用用户 `trackferry` 运行，对 `/vol1/1000/...`
这类属于你自己的目录没有写权限。

**做对了的标志**：重启后日志里出现 `缓存目录：/vol1/1000/Cache/trackferry`。

设了缓存目录后，听过的歌和转码的文件默认放在那里，也可以在「设置 → 缓存与空间」里改放数据目录
（分别在 `data/heard`、`data/mp3-data`）；线上封面和曲库小封面跟着缓存目录走。

---

## 常见问题

**装完打不开页面**
看应用中心有没有弹出启动失败的原因；完整日志在 文件管理 →「应用文件」→ trackferry → `运行日志.log`。
最常见的是 18561 / 18562 被旧的 Docker 版占着。

**音箱答应了却不出声**
音箱取歌地址不对。到「设置 → 小爱音箱 → 音箱取歌地址」确认它是**音箱能打开的地址**：
局域网内就是 NAS 的 IP，外网要填反代后的完整网址，并且那个网址要能从公网
访问到 TrackFerry（只代理网页、没代理音频流，会出现连得上却没声音）。

**升级后提示端口被占用**
多半是别的程序占着。`main start` 会先停掉自己没登记的旧进程，所以不会是 TrackFerry 自己。

**忘了管理密码**

SSH 到 NAS（`uname -m` 是 x86_64 就用 amd64，aarch64 就用 arm64）：

```bash
sudo -u trackferry env TRACKFERRY_CONFIG=/var/apps/trackferry/var/data/config.yaml \
  /var/apps/trackferry/target/server/trackferry-amd64 reset-admin
```

刷新页面会重新出现设置密码页和新的初始化码。`初始化码.txt` 里也写着这条命令。

**「设置 → 关于」里怎么更新**
平时等应用中心审核后点「更新」；想早点用上，打开「抢先更新」在页面里直接装，见下面「更新」一节。

**「设置 → 曲库」里音乐文件夹打不开**
正常。应用包不挂载音乐文件夹，这一项一直是关的。曲库用飞牛音乐，或 Navidrome、Jellyfin、Emby，可以同时开几个。

**自动找不到飞牛音乐**

确认飞牛音乐已在应用中心启动。在 TrackFerry 的「设置 → 曲库 → 飞牛音乐」里，粘贴打开飞牛音乐用的完整地址，例如 `https://192.168.1.10:8443`。如果飞牛用 HTTP 80 端口，填 `http://192.168.1.10:80`，TrackFerry 会先探测并尝试同一台飞牛返回的 HTTPS 跳转。只在可信局域网使用 HTTP。

**和 Docker 版能不能共存**
不能同时跑，见下面「与 Docker 部署的关系」。

---

## 更新

两条路：

- **应用中心**（默认）：有新版时「设置 → 关于」会提示，等应用中心审核后在那里点「更新」，或下载新版安装包在应用中心手动装。
- **抢先更新**：在「设置 → 关于」打开后，新版本一发布就能在页面里直接装，不等审核；装前先备份数据，起不来自动退回。应用中心更新到同一版后，自动换回应用中心的版本。

实现上，`cmd/main` 启动时设 `TRACKFERRY_PACKAGED=1`：没打开抢先更新时，程序只检查、报告，不自己换版本，免得应用中心显示的版本和实际在跑的对不上。

### 迁移过来时的一个坑

从 Docker 版复制来的 `data/` 里可能留着 `update/installed.json`，程序启动时会让位给那份下载过的二进制。`cmd/main` 因此在每次启动时清掉不是抢先更新留下的这份记录。

### 两条路的对照

| | 谁负责升级 | 「关于」里会说什么 |
|---|---|---|
| Docker 部署 | 程序自己（下载到 `data/update`，下次启动接管） | 有新版本，并给一个「更新」按钮 |
| 飞牛应用包 | 应用中心；打开抢先更新后由程序自己装 | 有新版本，写清应用中心、手动安装包、抢先更新三条路 |

### 版本号

`manifest` 的 `version` 由 `scripts/release.sh` 写成 `VERSION` 的值，`check-release.sh`
和 `build.sh` 都会核对；程序里的 `main.version` 也来自同一个值。所以三处永远是同一个数字：

```
VERSION              1.15.0
manifest version=    1.15.0
trackferry version   1.15.0（commit 也写进去）
```

升级时数据全部保留：管理密码、小米账号关联、曲库服务器的连接、曲库索引、收藏和歌单、音箱设置，以及你授权出去的缓存目录。

---

## 卸载

`wizard/uninstall` 里让用户选：

- **保留**（默认）：管理密码、音箱设置、曲库索引都留着，重装接着用
- **删除**：清空应用数据目录（`TRIM_PKGVAR` 是软链时先解析成真实目录，只认名字是 trackferry 的那一个），重装等于全新

两种情况都不动：音乐文件（本来就没复制）、用户选的缓存目录、小米账号关联。

---

## 与 Docker 部署的关系

两条路互不干扰，但**不能同时跑**——都占 18561。从 Docker 换到这个包时：

```bash
docker stop trackferry && docker rm trackferry
```

数据不会自动搬过去。要保留的话先备份 `data/`，装好后复制到
`/var/apps/trackferry/var/data/`。
