package com.trackferry.nativeapp.stage

import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import coil.compose.AsyncImage
import coil.request.CachePolicy
import coil.request.ImageRequest
import com.trackferry.nativeapp.design.DesignTokens
import com.trackferry.nativeapp.design.LocalPalette
import com.trackferry.nativeapp.model.ArtworkPalette
import com.trackferry.nativeapp.ui.LocalTabActive

/** 封面请求所携带的 Bearer 设备鉴权令牌，由根容器从 `ServerConfig.deviceToken` 提供。 */
val LocalCoverAuthToken = staticCompositionLocalOf { "" }

/**
 * 零延迟高品质封面组件：
 * - 当 `coverUrl` 非空时，通过 Coil `AsyncImage` 携带 `Authorization: Bearer <token>` 异步加载真实网络封面，
 *   开启 280ms crossfade 及内存/磁盘缓存；
 * - 加载中、加载失败或无图时无缝兜底展示原版 TrackFerry 艺术水花封面，0ms 首帧即呈现。
 */
@Composable
fun CoverArtwork(
    artwork: ArtworkPalette,
    size: Dp,
    cornerRadius: Dp,
    modifier: Modifier = Modifier,
    hideArtwork: Boolean = false,
    coverUrl: String? = null,
) {
    val palette = LocalPalette.current
    val context = LocalContext.current
    val authToken = LocalCoverAuthToken.current

    Box(
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(cornerRadius))
            .background(if (hideArtwork) palette.elevated2 else artwork.secondary),
    ) {
        if (!hideArtwork) {
            // 底层无缝兜底：加载中或加载失败时呈现原版艺术水花封面
            Canvas(modifier = Modifier.fillMaxSize()) {
                drawArtisticCover(artwork)
            }

            if (!coverUrl.isNullOrBlank()) {
                val targetPx = when {
                    size <= DesignTokens.Layout.dockOrbSizeDp -> 160
                    size <= DesignTokens.Layout.playerCoverDp * 2 -> 320
                    else -> 640
                }
                val enableCrossfade = size > DesignTokens.Layout.dockOrbSizeDp
                val request = remember(context, coverUrl, authToken, targetPx, enableCrossfade) {
                    ImageRequest.Builder(context)
                        .data(coverUrl)
                        .size(targetPx)
                        .apply {
                            if (enableCrossfade) crossfade(220) else crossfade(false)
                        }
                        .memoryCachePolicy(CachePolicy.ENABLED)
                        .diskCachePolicy(CachePolicy.ENABLED)
                        .apply {
                            if (authToken.isNotBlank()) {
                                addHeader("Authorization", "Bearer $authToken")
                            }
                        }
                        .build()
                }
                AsyncImage(
                    model = request,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        } else {
            Canvas(modifier = Modifier.fillMaxSize()) {
                drawCircle(
                    color = palette.ink3.copy(alpha = 0.25f),
                    radius = this.size.minDimension * 0.24f,
                    center = Offset(this.size.width * 0.5f, this.size.height * 0.5f),
                )
            }
        }
    }
}

/**
 * Android 13+ AGSL 水面封面倒影着色器：
 * 模拟 PWA WebGL 水面着色器的真实波光倒影：
 * - 越远离水线（v 越大），横向水波涟漪扰动振幅越大（双频率流动正弦波）
 * - 横向 3 点柔和波光模糊，柔化倒影锐利边缘
 * - 顶部贴合水线、底部按幂函数平滑衰减到 0 完全融入水面（彻底消除硬切底边）
 */
private const val WATER_REFLECTION_AGSL = """
uniform shader content;
uniform float2 size;
uniform float time;

half4 main(float2 fragCoord) {
    float2 uv = fragCoord / max(size, float2(1.0));
    float v = clamp(uv.y, 0.0, 1.0);
    // 对齐 web/src/stage/shader.ts:100-120：贴水线处高反射清晰接缝，越往下水波横向折光越灵动
    float z = 1.0 / (v + 0.14);
    float w1 = sin(z * 2.1 - time * 1.45 + uv.x * 3.2);
    float w2 = sin(z * 4.4 + time * 1.9 - uv.x * 5.6) * 0.45;
    float w3 = sin(v * 38.0 - time * 2.3) * 0.28;
    float amp = mix(0.6, 8.5, pow(v, 0.85));
    float dx = (w1 + w2 + w3) * amp;
    float dy = (w2 * 0.7 + sin(uv.x * 11.0 + time * 1.2) * 0.3) * amp * 0.42;

    float spread = 0.4 + v * 2.2;
    float2 p0 = clamp(fragCoord + float2(dx, dy), float2(0.0), size - float2(1.0));
    float2 pL = clamp(p0 + float2(-spread, 0.0), float2(0.0), size - float2(1.0));
    float2 pR = clamp(p0 + float2(spread, 0.0), float2(0.0), size - float2(1.0));

    half4 c = content.eval(p0) * 0.60 + content.eval(pL) * 0.20 + content.eval(pR) * 0.20;
    // 近水线清晰反射（~0.82），中段保留饱满倒影，最底边柔和归零无硬切边
    float fres = mix(0.84, 0.22, smoothstep(0.0, 0.88, v));
    float bottomFade = 1.0 - smoothstep(0.68, 1.0, v);
    float alpha = fres * bottomFade;
    float shimmer = 1.0 + 0.06 * w1 * (1.0 - v * 0.5);
    return half4(c.rgb * alpha * shimmer, c.a * alpha);
}
"""

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private object Api33ReflectionShader {
    fun create(): Any? = runCatching { RuntimeShader(WATER_REFLECTION_AGSL) }.getOrNull()

    fun buildEffect(holder: Any?, width: Float, height: Float, time: Float): androidx.compose.ui.graphics.RenderEffect? {
        val shader = holder as? RuntimeShader ?: return null
        if (width <= 1f || height <= 1f) return null
        return runCatching {
            shader.setFloatUniform("size", width, height)
            shader.setFloatUniform("time", time)
            RenderEffect.createRuntimeShaderEffect(shader, "content").asComposeRenderEffect()
        }.getOrNull()
    }
}

/**
 * 带有真实水波涟漪与自然渐隐消散的播放器封面倒影（对齐 PWA `web/src/stage/shader.ts`）：
 * - API 33+：原生 AGSL 水波涟漪着色器（双频横向水波扰动 + 柔和模糊 + 底部完全消散，零硬底边）；
 * - API < 33：`CompositingStrategy.Offscreen + BlendMode.DstIn` 指数透明渐隐消散，同样零硬底边。
 */
@Composable
fun ReflectedPlayerCover(
    artwork: ArtworkPalette,
    coverSize: Dp,
    cornerRadius: Dp,
    hideArtwork: Boolean,
    modifier: Modifier = Modifier,
    coverUrl: String? = null,
) {
    val tabActive = LocalTabActive.current
    val waveTimeState = if (tabActive && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        rememberInfiniteTransition(label = "CoverReflectionWave").animateFloat(
            initialValue = 0f,
            targetValue = 62.83185f,
            animationSpec = infiniteRepeatable(tween(24_000, easing = LinearEasing), RepeatMode.Restart),
            label = "ReflectionTime",
        )
    } else null
    // 外层仅持 Any?，彻底隔离 RuntimeShader/RenderEffect 引用，避免 Android 9 ART 类验证异常
    val reflectionShaderHolder: Any? = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Api33ReflectionShader.create()
        } else null
    }

    Column(modifier = modifier) {
        CoverArtwork(
            artwork = artwork,
            size = coverSize,
            cornerRadius = cornerRadius,
            hideArtwork = hideArtwork,
            coverUrl = coverUrl,
        )
        // 水面自然波光倒影：先用完整 coverSize 上下镜像（确保原图底边 100% 严丝合缝贴齐水面顶部），再施加 AGSL 水波折射与渐隐
        Box(
            modifier = Modifier
                .width(coverSize)
                .height(coverSize * 0.90f)
                .graphicsLayer {
                    clip = true
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && reflectionShaderHolder != null) {
                        val fx = Api33ReflectionShader.buildEffect(
                            holder = reflectionShaderHolder,
                            width = size.width,
                            height = size.height,
                            time = waveTimeState?.value ?: 0f,
                        )
                        if (fx != null) {
                            renderEffect = fx
                        } else {
                            compositingStrategy = CompositingStrategy.Offscreen
                        }
                    } else {
                        compositingStrategy = CompositingStrategy.Offscreen
                    }
                }
                .drawWithContent {
                    drawContent()
                    // API < 33 兜底（同样近水线清晰、底部完全透明消散）
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || reflectionShaderHolder == null) {
                        drawRect(
                            brush = Brush.verticalGradient(
                                0.00f to Color.Black.copy(alpha = 0.78f),
                                0.35f to Color.Black.copy(alpha = 0.48f),
                                0.72f to Color.Black.copy(alpha = 0.16f),
                                1.00f to Color.Transparent,
                            ),
                            blendMode = BlendMode.DstIn,
                        )
                    }
                },
        ) {
            Box(
                modifier = Modifier
                    .size(coverSize)
                    .graphicsLayer { scaleY = -1f },
            ) {
                CoverArtwork(
                    artwork = artwork,
                    size = coverSize,
                    cornerRadius = cornerRadius,
                    hideArtwork = hideArtwork,
                    coverUrl = coverUrl,
                )
            }
        }
    }
}

private fun DrawScope.drawArtisticCover(art: ArtworkPalette) {
    val w = size.width
    val h = size.height
    drawRect(
        brush = Brush.linearGradient(
            colors = listOf(art.primary, art.secondary),
            start = Offset(0f, 0f),
            end = Offset(w, h),
        )
    )
    // 柔光氛围球
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(art.accent.copy(alpha = 0.42f), Color.Transparent),
            center = Offset(w * 0.72f, h * 0.28f),
            radius = w * 0.75f,
        ),
        radius = w * 0.75f,
        center = Offset(w * 0.72f, h * 0.28f),
    )

    // 莲瓣 / 鱼尾光翼图案（对齐参照截图中的品牌美学）
    val pivot = Offset(w * (0.28f + (art.styleId % 3) * 0.08f), h * 0.58f)
    val baseAngle = -42f + (art.styleId % 4) * 10f
    for (i in 0 until 5) {
        val angle = baseAngle + i * 24f
        val petalLen = w * (0.64f - i * 0.05f)
        val petalW = w * 0.16f
        rotate(degrees = angle, pivot = pivot) {
            val path = Path().apply {
                moveTo(pivot.x, pivot.y)
                quadraticTo(
                    pivot.x + petalLen * 0.48f,
                    pivot.y - petalW,
                    pivot.x + petalLen,
                    pivot.y,
                )
                quadraticTo(
                    pivot.x + petalLen * 0.48f,
                    pivot.y + petalW,
                    pivot.x,
                    pivot.y,
                )
                close()
            }
            drawPath(
                path = path,
                brush = Brush.linearGradient(
                    colors = listOf(
                        art.accent.copy(alpha = 0.78f - i * 0.10f),
                        Color.White.copy(alpha = 0.22f),
                    ),
                    start = pivot,
                    end = Offset(pivot.x + petalLen, pivot.y),
                ),
            )
        }
    }

    // 微小气泡点缀
    drawCircle(Color.White.copy(alpha = 0.26f), radius = w * 0.032f, center = Offset(w * 0.22f, h * 0.26f))
    drawCircle(Color.White.copy(alpha = 0.18f), radius = w * 0.02f, center = Offset(w * 0.30f, h * 0.18f))
    drawCircle(art.accent.copy(alpha = 0.30f), radius = w * 0.025f, center = Offset(w * 0.18f, h * 0.78f))
}
