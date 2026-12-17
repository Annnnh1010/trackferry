# 设计一致性：网页是基准，原生端照它复刻

“像不像”不靠眼睛判断，交给五道机器检查。网页（PWA）是唯一基准；原生端（`android-native`、`windows-native`）只照着这里生成和测出来的数据做。

| 检查 | 管什么 | 基准文件 | 何时自动跑 |
| --- | --- | --- | --- |
| `parity.mjs tokens` | 每套主题的颜色：浏览器按 `app.css` 实算，和 `design/tokens.json` 核对 | `design/tokens.json` | 提交时，改了 `app.css`、`theme.ts`、`tokens.json` |
| `check_generated.py` | 各端令牌代码确实由 `generate.py` 从 `tokens.json` 生成，没人手改 | 生成的 `DesignTokens.kt` 等 | 提交时，改了令牌或生成文件 |
| `parity.mjs spec` | 关键元素的位置、尺寸、圆角、字号、字重：浏览器在 412×915 手机视口里实测 | `spec.json` | 推送时，改了 `web/src`、`design/`、`cmd/demo` |
| `parity.mjs shots` | 整页截图逐像素比 | `reference/*.png` | 同上 |
| `literals.mjs` | 原生端写死的 `Color(0x…)`、`12.dp` 只许减不许增 | `literals-baseline.json` | 提交时，改了 `android-native` 的 `.kt` |
| `check_list_rules.py` | 播放列表规则各端一份：随机是真打乱列表、「接下来」怎么排、一次显示多少、单曲跟多少首随机歌、推送带多少首、全部歌曲一页多少首。生成代码没人手改，各端也没另写数字或自己拼列表 | `design/list-rules.json`（`generate_list_rules.py` 生成 Go、TS、Kotlin、C#） | 提交时，改了服务端、网页、手机、电视、Windows、原生核心代码；发版和 CI 也跑 |

```sh
(cd web && npm ci)                         # 装 playwright（固定 1.60.0）
node design/parity/parity.mjs all          # 全部核对：先构建管理页，再在 18581 端口起虚构数据演示服
node design/parity/parity.mjs tokens --write   # 网页改了颜色：只改 tokens.json 里对不上的值
python3 design/generate.py                     # 再生成各端令牌代码
node design/parity/parity.mjs spec --write     # 网页改了布局：重写 spec.json
node design/parity/parity.mjs shots --write    # 重写基准截图
node design/parity/literals.mjs [--write]      # 写死数值核对；变少后 --write 锁住
```

已开着演示服时可加 `--base http://127.0.0.1:18561 --no-build`。

## 规则

- 数据全部来自 `go run ./cmd/demo preview` 的虚构内容，比对时演示服不联网（`TRACKFERRY_PREVIEW_OFFLINE=1`），页面对外请求一律拦下。**不用真实实例截图**：真实曲库、音箱名、播放记录不能进仓库，数据一直变也没法做基准。真实实例只用来人工目测补漏，发现虚构数据缺的情况（超长标题、大歌单等）就补进 `cmd/demo`。
- 网页有意改了界面：同一次提交里带上 `--write` 后的基准。原生端的比对测试随即失败，跟上之后才算完成。
- 网页改类名导致 `targets.json` 的选择器找不到元素，会直接报错，不会悄悄跳过。
- 榜单页会请求真实在线平台，按项目约定不进比对。
- 推荐歌手每次随机抽，截图里遮掉（`mask`），位置尺寸仍在 `spec.json` 里核。

## 安卓端接入（`android-native`）

### 1. 测试依赖

```kotlin
// app/build.gradle.kts
plugins { id("io.github.takahirom.roborazzi") version "<最新>" }
android { testOptions { unitTests.isIncludeAndroidResources = true } }
dependencies {
    testImplementation("org.robolectric:robolectric:<最新>")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    testImplementation("io.github.takahirom.roborazzi:roborazzi-compose:<最新>")
    testImplementation("org.json:json:<最新>")
}
```

测试在电脑的 JVM 上渲染 Compose，不用真机。设备统一用 `@Config(qualifiers = "w412dp-h915dp-xhdpi")`：412×915 dp 与网页视口一致，xhdpi 即 2 倍，与基准截图的像素尺寸一致。

### 2. 元素打标记

`spec.json` 里每个元素的 id（如 `dock.capsule`、`home.play`）就是原生端对应组件的 `testTag`。圆角、字号、字重 Compose 的测试读不出来，用一个自定义语义属性带出去：

```kotlin
// design/Spec.kt
val SpecRadius = SemanticsPropertyKey<Float>("SpecRadius")
val SpecFont = SemanticsPropertyKey<Pair<Float, Int>>("SpecFont") // sp, weight

fun Modifier.spec(id: String, radius: Dp? = null, font: TextStyle? = null) = this
    .testTag(id)
    .semantics {
        radius?.let { this[SpecRadius] = it.value }
        font?.let { this[SpecFont] = it.fontSize.value to (it.fontWeight?.weight ?: 400) }
    }
```

### 3. 布局比对测试

```kotlin
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w412dp-h915dp-xhdpi", sdk = [35])
class SpecParityTest {
    @get:Rule val rule = createComposeRule()
    private val spec = JSONObject(File("../../design/parity/spec.json").readText())
    // 与 parity.mjs 的 TOL 一致
    private val tol = mapOf("x" to 1f, "y" to 1f, "w" to 1f, "h" to 1f, "radius" to .5f,
        "fontSize" to .5f, "fontWeight" to 20f, "lineHeight" to 1f)

    @Test fun home() = check("home") { /* 用演示同款虚构数据渲染首页 */ }

    private fun check(page: String, content: @Composable () -> Unit) {
        rule.setContent { content() }
        val wrong = mutableListOf<String>()
        val els = spec.getJSONObject("elements")
        for (id in els.keys()) {
            val want = els.getJSONObject(id)
            if (want.getString("page") != page) continue
            val node = runCatching { rule.onNodeWithTag(id, useUnmergedTree = true).fetchSemanticsNode() }
                .getOrElse { wrong += "$id：原生端没有这个 testTag"; continue }
            val b = with(rule.density) { node.boundsInRoot.let { r -> mapOf(
                "x" to r.left.toDp().value, "y" to r.top.toDp().value,
                "w" to r.width.toDp().value, "h" to r.height.toDp().value) } }
            val got = b + listOfNotNull(
                node.config.getOrNull(SpecRadius)?.let { "radius" to it },
                node.config.getOrNull(SpecFont)?.let { "fontSize" to it.first },
                node.config.getOrNull(SpecFont)?.let { "fontWeight" to it.second.toFloat() })
            for (k in want.keys()) {
                if (k == "page" || want.isNull(k)) continue
                val v = got[k] ?: run { wrong += "$id.$k：原生端没带出这个值"; null } ?: continue
                val w = want.getDouble(k).toFloat()
                if (abs(v - w) > (tol[k] ?: 0f)) wrong += "$id.$k：网页 $w，原生 $v"
            }
        }
        assertTrue("和网页对不上（${wrong.size} 处）：\n" + wrong.joinToString("\n"), wrong.isEmpty())
    }
}
```

失败信息直接是“`dock.capsule.radius`：网页 31，原生 26”这种，照着改即可。

### 4. 截图比对

用 Roborazzi 截同一页（同样的虚构数据、关掉动画、水面停在静止帧），和 `reference/<页面>-<主题>.png` 比，阈值与 `targets.json` 的 `shotTolerance` 一致（0.4%）；`spec.json` 的 `pages.<页面>.mask` 是要遮掉的区域（CSS px，乘 2 即像素）。

### 5. 做不到的效果写成例外

液态玻璃的 SVG 弯折、WebGL 水面这类两端实现必然不同的，写进 `design/parity/exceptions.json`，每项写元素 id 或区域、原因、原生端用什么替代；比对时跳过这些，其余照常卡。

### 6. 给复刻 Agent 的约定（放进 `android-native/AGENTS.md`）

- 不得手写颜色、尺寸、字号：一律引用 `DesignTokens.kt`；缺的先加进 `design/tokens.json` 再 `python3 design/generate.py`。`DesignTokens.kt` 不得手改。
- 做一个界面就给对应元素打 `spec(id)`，并让 `SpecParityTest` 覆盖这一页。
- 声称完成前必须跑：`./gradlew testDebugUnitTest`（含布局与截图比对）和 `node design/parity/literals.mjs`，并附上失败项清单或差异图。差异超过阈值不得说“已完成”或“基本一致”。
- 一次只交一个组件或一页。
