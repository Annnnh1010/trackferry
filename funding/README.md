# 赞赏进度

关于页先读作者自己的服务（`funding.Self`），收到赞赏那一刻数字和「同路人」名单就是新的。服务慢过 3 秒或连不上时，用 GitHub 和镜像上的这份 `progress.json`；都不通时用上次读到的，再不行用这个版本自带的。名单和头像只有服务有，读到过的会存在本地，断网照样显示。

日常只维护服务上的数据，这个目录不用跟着改：

- **README 卡片**直接引用服务画的实时图（`<前缀>/card.svg`），收款记进去就变。
- **关于页**读过一次服务之后，服务连不上时用的是本地存的那份，不会退回这里的旧快照。

这里的 `progress.json` 和 `progress.svg` 只给从没连上过服务的新装用户兜底，跟不跟得上无所谓。想更新它们，在 GitHub 网页上改两个文件：

1. **`progress.json`**：改 `raised`（已攒多少元）、`backers`（几位朋友）、`updated`（日期）。
2. **`progress.svg`**：开头两行注释之间那一小块，改成同样的数字：

   ```
   <style>svg{--raised:25}</style>            ← 已攒的金额，只写数字
   <text id="raised">¥25</text>               ← 卡片上显示的金额
   <text id="backers">已经攒下，来自 2 位朋友</text>
   <text id="updated">作者每天更新 · 最近 2026-12-04</text>
   ```

两边没改齐时，`go test ./funding/...` 会报错。

改档位（金额或标题）时，先改 `progress.json` 的 `goals`，再在本地运行 `go run ./funding/card` 重画卡片。

`progress.json` 写错了（不是合法 JSON、金额是负数、档位没有从小到大排）时，服务器不会采用，会接着用上一次读到的数字。
