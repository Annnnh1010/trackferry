package com.trackferry.nativeapp.stage

import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.input.pointer.pointerInput
import com.trackferry.nativeapp.design.LocalPalette
import com.trackferry.nativeapp.design.ThemePreset
import com.trackferry.nativeapp.model.ArtworkPalette
import com.trackferry.nativeapp.model.PerformanceTier

private data class RipplePoint(val x: Float, val y: Float, val bornTime: Float)

/**
 * 精确对齐 `web/src/stage/shader.ts` 与 PWA 真实截图的 AGSL 水面着色器（API 33+）：
 * - 夜渡深青：清透深青水面梯度、左侧柔和月影光柱、水面横向波光、封面正下方水波折射倒影；
 * - 玄墨纯黑：克制暗室底色、静谧水线微光；
 * - 晨雾青 / 暖宣纸：通透柔白日光水面与淡淡水纹，绝不暗沉发灰。
 */
private const val WATER_AGSL = """
uniform float2 uRes;
uniform float uT;
uniform float uH;
uniform float uLight;
uniform float uSkyMix;
uniform float3 uBase;
uniform float3 uCoverA;
uniform float3 uCoverB;
uniform float2 uStone;
uniform float2 uCoverCenter;
uniform float3 uRip0;
uniform float3 uRip1;
uniform float3 uRip2;

float warm() {
    return smoothstep(0.0, 0.04, uBase.r - uBase.b);
}

float3 sat(float3 c, float s) {
    float l = dot(c, float3(0.3, 0.59, 0.11));
    return max(mix(float3(l), c, s), 0.0);
}

float hash(float2 p) {
    return fract(sin(dot(p, float2(12.9898, 78.233))) * 43758.5453);
}

float3 air(float2 px) {
    float2 u = px / max(uRes, float2(1.0));
    float t = uT * 0.045;
    float2 drift = 0.13 * float2(
        sin(u.y * 2.6 + t * 2.1) + 0.5 * sin(u.y * 5.1 - t * 1.7),
        cos(u.x * 2.2 - t * 1.6) + 0.5 * sin(u.x * 4.4 + t * 1.9)
    );
    float2 m = clamp(mix(float2(0.5), u + drift, 0.72), 0.0, 1.0);
    float3 raw = mix(uCoverA, uCoverB, smoothstep(0.12, 0.88, m.y * 0.65 + m.x * 0.35));
    float3 c = sat(raw, 1.52);
    float l = dot(c, float3(0.3, 0.59, 0.11));
    c *= 0.54 / (0.16 + l * 1.12);
    float3 darkAir = c * uSkyMix + uBase;

    float3 vivid = sat(raw, 1.68);
    float rl = dot(vivid, float3(0.3, 0.59, 0.11));
    float3 hue = (vivid - float3(rl)) / max(rl + 0.22, 0.32);
    float3 dayAir = clamp(uBase + hue * uSkyMix * mix(0.60, 0.28, warm()), 0.0, 1.0);
    return mix(darkAir, dayAir, uLight);
}

float3 sky(float2 px) {
    float3 c = air(px);
    float y = px.y / max(uH, 1.0);
    float3 darkSky = c * mix(0.56, 1.12, smoothstep(-0.1, 1.0, y));
    float3 daySky = mix(
        c * mix(float3(0.895, 0.955, 0.985), float3(0.985, 0.955, 0.90), warm()),
        mix(c, float3(1.0), 0.66),
        pow(smoothstep(-0.15, 1.0, y), 1.30)
    );
    c = mix(darkSky, daySky, uLight);

    // 封面周边微弱氛围光晕
    float2 cm = (px - uCoverCenter) / max(uRes.x * 0.28, 1.0);
    c += air(uCoverCenter) * 0.42 * exp(-dot(cm, cm) * 1.6) * (1.0 - uLight * 0.85);

    // 水天线柔光雾带
    c += mix(air(float2(px.x, uH)) * 0.42, float3(1.0) * 0.22, uLight) * exp(-abs(px.y - uH) / 48.0);

    // 左侧明月 / 晴昼日轮
    float2 s = px - uStone;
    float r = length(s);
    float core = smoothstep(9.5, 4.8, length(s * float2(0.92, 1.18)));
    float halo = 0.36 * exp(-r / 18.0) + 0.14 * exp(-r / 68.0);
    float3 darkStone = c + float3(0.96, 0.78, 0.36) * (1.28 * core + halo);
    float3 dayStone = c + float3(1.0, 0.92, 0.72) * (0.60 * halo) + float3(1.0, 0.99, 0.96) * (0.92 * core);
    c = mix(darkStone, min(dayStone, float3(1.0)), uLight);
    return c;
}

float2 addRipple(float2 px, float3 rip) {
    float age = uT - rip.z;
    if (rip.z < 0.0 || age < 0.0 || age > 4.8) return float2(0.0);
    float2 q = px - rip.xy;
    q.y *= 2.8;
    float r = length(q);
    float f = age * 155.0;
    float ring = sin((r - f) * 0.085) * exp(-pow((r - f) / 76.0, 2.0)) * exp(-age * 0.78) * smoothstep(0.0, 0.1, age);
    return normalize(q + float2(0.001, 0.001)) * ring * 4.6;
}

half4 main(float2 px) {
    float3 c;
    if (px.y < uH) {
        c = sky(px);
    } else {
        float d = px.y - uH;
        float dn = d / max(uRes.y - uH, 1.0);
        float z = 1.0 / (dn + 0.055);
        float2 w = float2((px.x - uRes.x * 0.5) / max(uRes.y, 1.0) * z * 1.6, z);
        float t = uT;
        float2 n = float2(0.0);
        n.x += sin(w.x * 3.1 + w.y * 1.3 + t * 0.9) * 0.50
             + sin(w.x * 7.3 - w.y * 2.1 - t * 1.25) * 0.26
             + sin(w.x * 13.7 + w.y * 4.4 + t * 1.8) * 0.12;
        n.y += sin(w.y * 5.2 - t * 1.35 + w.x * 0.8) * 0.60
             + sin(w.y * 9.6 - t * 2.0 - w.x * 2.6) * 0.30
             + sin(w.y * 17.0 - t * 2.7 + w.x * 5.0) * 0.14;
        n += addRipple(px, uRip0);
        n += addRipple(px, uRip1);
        n += addRipple(px, uRip2);

        float amp = mix(0.9, 15.0, pow(dn, 0.75));
        float2 rp = float2(px.x + n.x * amp * 0.85, min(uH - d * 1.02 + n.y * amp * 1.15, uH - 0.5));
        c = sky(rp);

        float fres = mix(mix(0.88, 0.82, uLight), mix(0.45, 0.44, uLight), smoothstep(0.0, 0.9, dn));
        float3 edge = air(float2(px.x, uH));
        float3 darkWater = c * fres + air(float2(px.x, uH * 0.45)) * 0.14;
        float3 deep = air(float2(px.x, uH * 0.5)) * mix(float3(0.82, 0.915, 0.935), float3(0.94, 0.90, 0.83), warm());
        float3 dayWater = mix(deep, c * float3(0.985, 0.995, 1.0), fres);
        c = mix(darkWater, dayWater, uLight);

        // 封面正下方水波折射色彩倒影
        float coverDx = (px.x + n.x * amp * 0.9 - uCoverCenter.x) / max(uRes.x * 0.18, 1.0);
        float coverRefl = exp(-coverDx * coverDx * 1.8) * exp(-dn * 5.2) * (0.45 + 0.55 * max(n.y, 0.0));
        float3 coverTint = mix(uCoverA, uCoverB, clamp(dn * 3.2, 0.0, 1.0));
        c = mix(
            c + sat(coverTint, 1.35) * coverRefl * 0.24,
            mix(c, mix(c, coverTint, 0.18), coverRefl * 0.45),
            uLight
        );

        // 左侧月影 / 日光水面拉长波光光柱
        float beam = exp(-abs(px.x + n.x * amp * 1.25 - uStone.x) / (9.0 + dn * 28.0))
                   * exp(-dn * 2.65)
                   * (0.36 + 0.48 * max(n.y, 0.0));
        c = mix(
            c + float3(0.96, 0.80, 0.40) * beam * 1.08,
            min(c + float3(1.0, 0.97, 0.88) * beam * 0.82, float3(1.0)),
            uLight
        );

        // 水面横向波光闪动
        c += mix(edge * 0.96, float3(1.0) * 0.48, uLight) * pow(max(n.y * 0.66, 0.0), 5.0) * (1.0 - dn * 0.88);

        // 纵深衰减：深色底部沉静，浅色保持通透柔亮
        c *= mix(1.0, mix(0.56, 0.94, uLight), pow(dn, 0.88));

        // 水天线边缘镜面高光
        c += mix(edge * 0.58, float3(1.0) * 0.52, uLight) * exp(-d / 1.8);
    }

    float2 vig = (px / max(uRes, float2(1.0)) - 0.5) * float2(1.0, 0.85);
    c *= 1.0 - mix(0.14, 0.0, uLight) * pow(length(vig) * 1.35, 2.4);
    c += (hash(px + fract(uT)) - 0.5) * mix(0.012, 0.004, uLight);
    return half4(half3(clamp(c, 0.0, 1.0)), 1.0);
}
"""

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
@Composable
private fun Api33WaterStageCanvas(
    elapsedSecProvider: () -> Float,
    isDark: Boolean,
    skyMix: Float,
    baseR: Float,
    baseG: Float,
    baseB: Float,
    artwork: ArtworkPalette,
    ripples: List<RipplePoint>,
) {
    val shader = remember { runCatching { RuntimeShader(WATER_AGSL) }.getOrNull() }
    val brush = remember(shader) { shader?.let { ShaderBrush(it) } }
    if (shader == null || brush == null) return

    Canvas(modifier = Modifier.fillMaxSize()) {
        val w = size.width.coerceAtLeast(1f)
        val h = size.height.coerceAtLeast(1f)
        val waterLine = h * 0.185f

        shader.setFloatUniform("uRes", w, h)
        shader.setFloatUniform("uT", elapsedSecProvider())
        shader.setFloatUniform("uH", waterLine)
        shader.setFloatUniform("uLight", if (isDark) 0f else 1f)
        shader.setFloatUniform("uSkyMix", skyMix)
        shader.setFloatUniform("uBase", baseR, baseG, baseB)
        shader.setFloatUniform("uCoverA", artwork.primary.red, artwork.primary.green, artwork.primary.blue)
        shader.setFloatUniform("uCoverB", artwork.secondary.red, artwork.secondary.green, artwork.secondary.blue)
        shader.setFloatUniform("uStone", w * 0.032f, waterLine - 14f)
        shader.setFloatUniform("uCoverCenter", w * 0.145f, waterLine - 34f)

        val r0 = ripples.getOrNull(0)
        val r1 = ripples.getOrNull(1)
        val r2 = ripples.getOrNull(2)
        shader.setFloatUniform("uRip0", r0?.x ?: 0f, r0?.y ?: 0f, r0?.bornTime ?: -10f)
        shader.setFloatUniform("uRip1", r1?.x ?: 0f, r1?.y ?: 0f, r1?.bornTime ?: -10f)
        shader.setFloatUniform("uRip2", r2?.x ?: 0f, r2?.y ?: 0f, r2?.bornTime ?: -10f)

        drawRect(brush = brush)
    }
}

@Composable
fun WaterStageBackground(
    artwork: ArtworkPalette,
    isActive: Boolean,
    performanceTier: PerformanceTier,
    modifier: Modifier = Modifier,
    enableRippleTap: Boolean = true,
) {
    val palette = LocalPalette.current
    var elapsedSec by remember { mutableFloatStateOf(0f) }
    val ripples = remember { mutableStateListOf<RipplePoint>() }

    val useAgsl = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && performanceTier != PerformanceTier.Low

    LaunchedEffect(isActive, performanceTier, useAgsl) {
        if (!isActive || !useAgsl || performanceTier.waterFps <= 0) return@LaunchedEffect
        val minFrameNanos = 1_000_000_000L / performanceTier.waterFps.coerceAtLeast(15)
        var lastNanos = 0L
        while (true) {
            withFrameNanos { frameNanos ->
                if (lastNanos == 0L) {
                    lastNanos = frameNanos
                } else if (frameNanos - lastNanos >= minFrameNanos) {
                    val dt = ((frameNanos - lastNanos) / 1_000_000_000f).coerceIn(0f, 0.08f)
                    elapsedSec += dt
                    lastNanos = frameNanos
                }
            }
        }
    }

    val tapModifier = if (enableRippleTap && useAgsl) {
        Modifier.pointerInput(Unit) {
            detectTapGestures { offset ->
                if (ripples.size >= 3) ripples.removeAt(0)
                ripples.add(RipplePoint(offset.x, offset.y, elapsedSec))
            }
        }
    } else Modifier

    // 严格对齐 web/src/theme.ts 的 shader 参数
    val (baseR, baseG, baseB, skyMix) = remember(palette.preset) {
        when (palette.preset) {
            ThemePreset.Night -> floatArrayOf(0.045f, 0.115f, 0.135f, 0.74f)
            ThemePreset.Obsidian -> floatArrayOf(0.012f, 0.016f, 0.022f, 0.38f)
            ThemePreset.Mist -> floatArrayOf(0.925f, 0.960f, 0.956f, 0.24f)
            ThemePreset.Paper -> floatArrayOf(0.969f, 0.953f, 0.922f, 0.22f)
        }
    }

    Box(modifier = modifier.fillMaxSize().then(tapModifier)) {
        if (useAgsl) {
            @Suppress("NewApi")
            Api33WaterStageCanvas(
                elapsedSecProvider = { elapsedSec },
                isDark = palette.isDark,
                skyMix = skyMix,
                baseR = baseR,
                baseG = baseG,
                baseB = baseB,
                artwork = artwork,
                ripples = ripples,
            )
        } else {
            // API < 33 或省电档位：细腻双层深青 / 晨雾渐变 + 水天线微光 + 左侧柔和光晕
            Canvas(modifier = Modifier.fillMaxSize()) {
                val topBlend = if (palette.isDark) {
                    Color(
                        red = (palette.waterTop.red * 0.62f + artwork.primary.red * 0.38f).coerceIn(0f, 1f),
                        green = (palette.waterTop.green * 0.62f + artwork.primary.green * 0.38f).coerceIn(0f, 1f),
                        blue = (palette.waterTop.blue * 0.62f + artwork.primary.blue * 0.38f).coerceIn(0f, 1f),
                        alpha = 1f,
                    )
                } else {
                    palette.waterTop
                }
                drawRect(
                    brush = Brush.verticalGradient(
                        0f to topBlend,
                        0.22f to if (palette.isDark) palette.waterTop else Color.White.copy(alpha = 0.85f),
                        0.58f to palette.waterBot,
                        1f to palette.bg,
                    )
                )
                val waterlineY = size.height * 0.185f
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            (if (palette.isDark) palette.stone else Color.White).copy(alpha = if (palette.isDark) 0.28f else 0.55f),
                            Color.Transparent,
                        ),
                        center = Offset(size.width * 0.04f, waterlineY - 10f),
                        radius = size.width * 0.32f,
                    ),
                    radius = size.width * 0.32f,
                    center = Offset(size.width * 0.04f, waterlineY - 10f),
                )
                drawLine(
                    color = (if (palette.isDark) palette.teal else Color.White).copy(alpha = if (palette.isDark) 0.28f else 0.65f),
                    start = Offset(0f, waterlineY),
                    end = Offset(size.width, waterlineY),
                    strokeWidth = 2f,
                )
            }
        }
    }
}
