package com.trackferry.nativeapp.design

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * 1:1 移植自 `web/src/components/jelly.ts` 的二阶弹簧模型。
 *
 * @param k 弹簧刚度系数
 * @param ring 阻尼比（< 1 会产生欠阻尼回弹，越小余震越持久）
 * @param initial 初始位置
 */
class SecondOrderSpring(
    private val k: Float,
    ring: Float,
    initial: Float = 0f,
) {
    private val c: Float = 2f * sqrt(k) * ring

    var x: Float = initial
        private set
    var to: Float = initial
    var v: Float = 0f
        private set

    fun step(dt: Float) {
        v += (-k * (x - to) - c * v) * dt
        x += v * dt
    }

    fun set(value: Float) {
        x = value
        to = value
        v = 0f
    }

    val calm: Boolean
        get() = abs(x - to) < 0.002f && abs(v) < 0.02f
}

/**
 * 果冻透镜物理状态机（1:1 移植 `web/src/components/jelly.ts`）：
 * - 5 根独立二阶弹簧：`x(290, 0.86)`、`tall(300, 0.22, 1)`、`lift(300, 0.8)`、`px(320, 0.6)`、`py(260, 0.34)`；
 * - 4ms 固定子步积分，防止高刷/掉帧时的数值发散；
 * - 通过 `withFrameNanos` 按需唤醒，全部弹簧收敛后自动停帧，静止期零耗电。
 */
@Stable
class JellyPhysicsState(
    private val scope: CoroutineScope,
) {
    private val xSpring = SecondOrderSpring(290f, 0.86f)
    private val tallSpring = SecondOrderSpring(300f, 0.22f, 1f)
    private val liftSpring = SecondOrderSpring(300f, 0.8f)
    private val pxSpring = SecondOrderSpring(320f, 0.6f)
    private val pySpring = SecondOrderSpring(260f, 0.34f)
    private val allSprings = arrayOf(xSpring, tallSpring, liftSpring, pxSpring, pySpring)

    private var frameJob: Job? = null
    private var placed: Boolean = false

    var held: Boolean = false
        private set

    // 透镜实时渲染状态
    var lensOffsetX by mutableFloatStateOf(0f)
        private set
    var lensOffsetY by mutableFloatStateOf(0f)
        private set
    var lensScaleX by mutableFloatStateOf(1f)
        private set
    var lensScaleY by mutableFloatStateOf(1f)
        private set
    var lift by mutableFloatStateOf(0f)
        private set

    // 胶囊整体形变实时渲染状态
    var boxOffsetX by mutableFloatStateOf(0f)
        private set
    var boxOffsetY by mutableFloatStateOf(0f)
        private set
    var boxScaleX by mutableFloatStateOf(1f)
        private set
    var boxScaleY by mutableFloatStateOf(1f)
        private set

    // 内部同步缓存，供 Tab 图标临近形变读取
    private var tallCurrent by mutableFloatStateOf(1f)
    private var pyCurrent by mutableFloatStateOf(0f)

    /** 速度归一化项：静止为 0，上限 0.1（严格对齐 jelly.ts:64）。 */
    private val speed: Float
        get() = min(0.1f, abs(xSpring.v) / 11000f)

    /** 移动到目标左侧像素位置；首次布局直接瞬移到位。 */
    fun go(leftPx: Float) {
        if (!placed) {
            put(leftPx)
            return
        }
        if (abs(leftPx - xSpring.to) < 0.5f) return
        xSpring.to = leftPx
        wake()
    }

    /** 立即落位（用于首次布局或容器尺寸变化）。 */
    fun put(leftPx: Float) {
        placed = true
        xSpring.set(leftPx)
        publish()
    }

    /** 手指按住或松开胶囊。 */
    fun hold(on: Boolean) {
        held = on
        if (!on) {
            pxSpring.to = 0f
            pySpring.to = 0f
        }
        wake()
    }

    /**
     * 手指越界或偏离中心拖拽时的柔阻尼形变（tanh 柔限幅：`most * tanh(v / (most * 9))`）。
     */
    fun drag(dx: Float, dy: Float) {
        pxSpring.to = softClamp(dx, 7f)
        pySpring.to = softClamp(dy, 9f)
        wake()
    }

    /** 停止物理帧循环并释放协程。 */
    fun stop() {
        frameJob?.cancel()
        frameJob = null
    }

    /**
     * 计算指定 Tab 图标的临近放大系数（横向），当透镜靠近该 Tab 时产生弹性放大。
     *
     * @param tabCenterPx Tab 中心相对于胶囊内容区左缘的像素坐标
     * @param tabWidthPx 单个 Tab 的像素宽度
     */
    fun iconScale(tabCenterPx: Float, tabWidthPx: Float): Float {
        val near = iconProximity(tabCenterPx, tabWidthPx)
        return 1f + 0.13f * near
    }

    /**
     * 计算指定 Tab 图标的纵向弹性缩放（叠合 `tall` 弹簧余震，对齐 jelly.ts:73）。
     */
    fun iconScaleY(tabCenterPx: Float, tabWidthPx: Float): Float {
        val near = iconProximity(tabCenterPx, tabWidthPx)
        return 1f + 0.13f * near + (tallCurrent - 1f) * 0.5f * near
    }

    /**
     * 计算指定 Tab 图标随手指垂直拖拽产生的微幅上浮/下沉偏移。
     */
    fun iconOffsetY(tabCenterPx: Float, tabWidthPx: Float): Float {
        val near = iconProximity(tabCenterPx, tabWidthPx)
        return if (near > 0f) pyCurrent * 0.5f else 0f
    }

    private fun iconProximity(tabCenterPx: Float, tabWidthPx: Float): Float {
        if (tabWidthPx <= 1f || lift <= 0.001f) return 0f
        val lensCenterPx = lensOffsetX + tabWidthPx * 0.5f
        val dist = abs(tabCenterPx - lensCenterPx)
        return max(0f, 1f - dist / (tabWidthPx * 0.9f)) * lift
    }

    private fun softClamp(v: Float, most: Float): Float =
        (most * tanh((v / (most * 9f)).toDouble())).toFloat()

    private fun wake() {
        if (frameJob?.isActive == true) return
        frameJob = scope.launch {
            var lastNanos = 0L
            while (true) {
                var shouldContinue = true
                withFrameNanos { now ->
                    if (lastNanos == 0L) {
                        lastNanos = now
                        return@withFrameNanos
                    }
                    var dt = min(0.034f, ((now - lastNanos) / 1_000_000_000.0).toFloat())
                    lastNanos = now
                    if (dt <= 0f) return@withFrameNanos

                    liftSpring.to = if (held || abs(xSpring.x - xSpring.to) > 10f) 1f else 0f
                    while (dt > 0f) {
                        val stepDt = min(dt, 0.004f)
                        tallSpring.to = 1f + 0.17f * liftSpring.to - speed * 1.1f
                        for (s in allSprings) {
                            s.step(stepDt)
                        }
                        dt -= 0.004f
                    }

                    val calm = !held && allSprings.all { it.calm }
                    if (calm) {
                        for (s in allSprings) {
                            s.set(s.to)
                        }
                    }
                    publish()
                    shouldContinue = !calm
                }
                if (!shouldContinue) break
            }
            frameJob = null
        }
    }

    private fun publish() {
        val l = liftSpring.x.coerceIn(0f, 1f)
        val y = pySpring.x
        val p = pxSpring.x
        val grow = 1f + 0.014f * l

        lift = l
        tallCurrent = tallSpring.x
        pyCurrent = y

        lensOffsetX = xSpring.x
        lensOffsetY = y * 0.55f
        lensScaleX = 1f + 0.05f * l + speed
        lensScaleY = tallSpring.x + abs(y) * 0.008f

        val activeBox = l > 0.001f || p != 0f || y != 0f
        if (activeBox) {
            boxOffsetX = p
            boxOffsetY = y * 0.4f
            boxScaleX = grow + abs(p) * 0.003f - abs(y) * 0.002f
            boxScaleY = grow - abs(p) * 0.004f + abs(y) * 0.006f
        } else {
            boxOffsetX = 0f
            boxOffsetY = 0f
            boxScaleX = 1f
            boxScaleY = 1f
        }
    }
}

@Composable
fun rememberJellyPhysicsState(): JellyPhysicsState {
    val scope = rememberCoroutineScope()
    val state = remember(scope) { JellyPhysicsState(scope) }
    DisposableEffect(state) {
        onDispose { state.stop() }
    }
    return state
}

private val ChromaticCyan = Color(0xFF8FC9DC)
private val ChromaticPeach = Color(0xFFFFC2A4)

/**
 * 运动态果冻透镜光学色散边缘高光（致敬 `app.css` `--lens-move-shadow`）：
 * 左缘青色 `#8FC9DC` + 右缘蜜桃色 `#FFC2A4` + 顶缘水滴镜面高光，随 `lift` 进度平滑显隐。
 */
fun Modifier.jellyLensChromaticRim(
    liftProgress: Float,
    cornerRadius: Dp,
    isDark: Boolean,
): Modifier = drawWithContent {
    drawContent()
    val l = liftProgress.coerceIn(0f, 1f)
    if (l <= 0.01f) return@drawWithContent

    val r = cornerRadius.toPx()
    val cr = CornerRadius(r, r)

    // 左青右桃色散外缘折射描边
    val chromaticStroke = Brush.horizontalGradient(
        colorStops = arrayOf(
            0.00f to ChromaticCyan.copy(alpha = (if (isDark) 0.78f else 0.72f) * l),
            0.26f to ChromaticCyan.copy(alpha = (if (isDark) 0.24f else 0.20f) * l),
            0.50f to Color.White.copy(alpha = (if (isDark) 0.34f else 0.60f) * l),
            0.74f to ChromaticPeach.copy(alpha = (if (isDark) 0.26f else 0.22f) * l),
            1.00f to ChromaticPeach.copy(alpha = (if (isDark) 0.82f else 0.75f) * l),
        ),
        startX = 0f,
        endX = size.width,
    )
    drawRoundRect(
        brush = chromaticStroke,
        cornerRadius = cr,
        style = Stroke(width = 1.4.dp.toPx()),
    )

    // 左缘柔和青色内晕 + 右缘蜜桃色内晕
    drawRoundRect(
        brush = Brush.horizontalGradient(
            colorStops = arrayOf(
                0.00f to ChromaticCyan.copy(alpha = 0.20f * l),
                0.22f to Color.Transparent,
                0.78f to Color.Transparent,
                1.00f to ChromaticPeach.copy(alpha = 0.22f * l),
            ),
            startX = 0f,
            endX = size.width,
        ),
        cornerRadius = cr,
    )

    // 顶部水滴拱形镜面反光
    drawRoundRect(
        brush = Brush.verticalGradient(
            0.00f to Color.White.copy(alpha = (if (isDark) 0.24f else 0.50f) * l),
            0.42f to Color.Transparent,
            startY = 0f,
            endY = size.height * 0.55f,
        ),
        cornerRadius = cr,
    )
}
