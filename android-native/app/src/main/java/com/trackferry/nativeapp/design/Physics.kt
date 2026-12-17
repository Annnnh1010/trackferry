package com.trackferry.nativeapp.design

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.annotation.RequiresApi
import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.FlingBehavior
import androidx.compose.foundation.gestures.ScrollScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.trackferry.nativeapp.model.PerformanceTier
import kotlin.math.abs

/**
 * 基于 `DesignTokens.Motion` 的统一弹簧曲线。
 */
object TfMotion {
    fun <T> snapSpring(): SpringSpec<T> = spring(
        dampingRatio = DesignTokens.Motion.springSnapDamping,
        stiffness = DesignTokens.Motion.springSnapStiffness,
    )

    fun <T> jellySpring(): SpringSpec<T> = spring(
        dampingRatio = DesignTokens.Motion.springJellyDamping,
        stiffness = DesignTokens.Motion.springJellyStiffness,
    )

    fun <T> sheetSpring(): SpringSpec<T> = spring(
        dampingRatio = DesignTokens.Motion.springSheetDamping,
        stiffness = DesignTokens.Motion.springSheetStiffness,
    )

    fun <T> expandSpring(): SpringSpec<T> = spring(
        dampingRatio = DesignTokens.Motion.springExpandDamping,
        stiffness = DesignTokens.Motion.springExpandStiffness,
    )
}

/**
 * 复刻 iOS 列表平滑惯性减速的自定义 FlingBehavior。
 */
@Composable
fun rememberIosFlingBehavior(): FlingBehavior {
    val decay = remember { exponentialDecay<Float>(frictionMultiplier = 1.65f, absVelocityThreshold = 0.4f) }
    return remember(decay) {
        object : FlingBehavior {
            override suspend fun ScrollScope.performFling(initialVelocity: Float): Float {
                if (abs(initialVelocity) < 40f) return initialVelocity
                var velocityLeft = initialVelocity
                var lastValue = 0f
                AnimationState(
                    initialValue = 0f,
                    initialVelocity = initialVelocity,
                ).animateDecay(decay) {
                    val delta = value - lastValue
                    val consumed = scrollBy(delta)
                    lastValue = value
                    velocityLeft = velocity
                    if (abs(delta - consumed) > 0.5f) cancelAnimation()
                }
                return velocityLeft
            }
        }
    }
}

@RequiresApi(Build.VERSION_CODES.S)
private object Api31HapticsHelper {
    fun getDefaultVibrator(context: Context): Vibrator? {
        val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
        return vm?.defaultVibrator
    }

    fun lowTickEffect(): VibrationEffect = VibrationEffect.startComposition()
        .addPrimitive(VibrationEffect.Composition.PRIMITIVE_LOW_TICK, 0.45f)
        .compose()
}

@RequiresApi(Build.VERSION_CODES.R)
private object Api30HapticsHelper {
    fun clickEffect(scale: Float): VibrationEffect = VibrationEffect.startComposition()
        .addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, scale)
        .compose()
}

/**
 * API 30+ 组合原语细腻触感反馈，老机型（含 Android 9）安全回退单脉冲并静默容错。
 */
class TfHaptics(context: Context) {
    private val vibrator: Vibrator? = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Api31HapticsHelper.getDefaultVibrator(context)
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    }.getOrNull()

    fun lightTick() {
        val v = vibrator ?: return
        if (!runCatching { v.hasVibrator() }.getOrDefault(false)) return
        runCatching {
            when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> v.vibrate(Api31HapticsHelper.lowTickEffect())
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> v.vibrate(Api30HapticsHelper.clickEffect(0.38f))
                else -> v.vibrate(VibrationEffect.createOneShot(10L, 45))
            }
        }
    }

    fun mediumClick() {
        val v = vibrator ?: return
        if (!runCatching { v.hasVibrator() }.getOrDefault(false)) return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                v.vibrate(Api30HapticsHelper.clickEffect(0.72f))
            } else {
                v.vibrate(VibrationEffect.createOneShot(16L, 85))
            }
        }
    }
}

/**
 * 按内存与 Android API 级别自动划分高/中/低三档性能配置。
 */
object DeviceTierDetector {
    fun detect(context: Context): PerformanceTier {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        am?.getMemoryInfo(memInfo)
        val totalGb = memInfo.totalMem / (1024.0 * 1024.0 * 1024.0)
        return when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && totalGb >= 7.0 -> PerformanceTier.High
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && totalGb >= 4.0 -> PerformanceTier.Balanced
            else -> PerformanceTier.Low
        }
    }
}
