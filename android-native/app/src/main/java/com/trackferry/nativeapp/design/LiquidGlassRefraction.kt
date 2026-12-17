package com.trackferry.nativeapp.design

import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.toArgb

/**
 * Android 13+（API 33+）原生 AGSL 液态柔光玻璃光学折射引擎：
 * 严格还原 `web/src/stage/bend.ts` 与参考图「柔光玻璃」光学质感：
 * 1. 基于圆角矩形 SDF 的真实球面凸透镜折射位移 `bend = 1 - sqrt(1 - e^2)`；
 * 2. 边缘微弱 RGB 棱镜色散（R×1.07 / G×1.00 / B×0.93）；
 * 3. 水晶高透色彩饱和度增强（1.48×），杜绝灰闷塑料感；
 * 4. 柔和费涅尔曲面内反射光带（贴合弧面自然过渡，告别生硬死白描边）。
 */
internal object LiquidGlassRefraction {

    private const val AGSL_LIQUID_LENS = """
        uniform shader content;
        uniform float2 resolution;
        uniform float cornerRadius;
        uniform float rimWidth;
        uniform float maxDisp;
        uniform float isDark;
        uniform float tintAlpha;
        layout(color) uniform half4 surfaceColor;

        float sdRoundBox(float2 p, float2 b, float r) {
            float2 q = abs(p) - b + float2(r);
            return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
        }

        half4 main(float2 fragCoord) {
            float2 halfSize = max(resolution * 0.5, float2(1.0));
            float r = min(cornerRadius, min(halfSize.x, halfSize.y));
            float2 p = fragCoord - halfSize;

            // 圆角矩形有向距离与外法线（精确对齐 bend.ts lensMap）
            float2 q = abs(p) - halfSize + float2(r);
            float2 m = max(q, 0.0);
            float l = length(m);
            float d = l + min(max(q.x, q.y), 0.0) - r;

            float2 n = float2(0.0);
            if (l > 0.001) {
                n = m / l;
            } else if (q.x > q.y) {
                n = float2(1.0, 0.0);
            } else {
                n = float2(0.0, 1.0);
            }
            n.x *= (p.x < 0.0) ? -1.0 : 1.0;
            n.y *= (p.y < 0.0) ? -1.0 : 1.0;

            float b = max(rimWidth, 1.0);
            float e = 1.0 - clamp(-d / b, 0.0, 1.0);
            // 球面凸透镜精确弯折曲线
            float bend = 1.0 - sqrt(max(0.0, 1.0 - e * e));
            float2 disp = -n * bend * maxDisp;

            // 边缘微弱 RGB 色散采样，并安全钳制在纹理边界内防黑边
            float2 uvR = clamp(fragCoord + disp * 1.07, float2(0.5), resolution - float2(0.5));
            float2 uvG = clamp(fragCoord + disp, float2(0.5), resolution - float2(0.5));
            float2 uvB = clamp(fragCoord + disp * 0.93, float2(0.5), resolution - float2(0.5));

            half4 sR = content.eval(uvR);
            half4 sG = content.eval(uvG);
            half4 sB = content.eval(uvB);
            float3 rgb = float3(sR.r, sG.g, sB.b)
                + surfaceColor.rgb * (1.0 - float3(sR.a, sG.a, sB.a));

            // 1.48x 晶体色彩饱和度增强，透出鲜活通透色彩
            float lum = dot(rgb, float3(0.2126, 0.7152, 0.0722));
            rgb = clamp(mix(float3(lum), rgb, 1.48), 0.0, 1.0);

            // 极轻液态玻璃底韵 + 顶部柔和曲面高光（绝不发闷）
            float yNorm = clamp(fragCoord.y / max(resolution.y, 1.0), 0.0, 1.0);
            float topGlow = pow(max(0.0, 1.0 - yNorm * 2.2), 2.0);

            rgb = mix(rgb, surfaceColor.rgb, tintAlpha);
            rgb += float3(1.0) * (topGlow * ((isDark > 0.5) ? 0.09 : 0.18));

            // 费涅尔柔和内折射高光（左上/右下对角自然渐变，无锯齿无死白边）
            float edgeGlow = pow(e, 3.2);
            float diag = clamp(dot(normalize(n + float2(0.0001)), normalize(float2(-0.68, -0.73))), -1.0, 1.0);
            float spec = 0.28 + 0.72 * max(diag, -diag * 0.65);
            float rimStrength = (isDark > 0.5) ? 0.28 : 0.62;
            rgb = clamp(rgb + float3(1.0) * (edgeGlow * spec * rimStrength), 0.0, 1.0);

            return half4(half3(rgb), 1.0);
        }
    """

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    fun createEffect(
        widthPx: Float,
        heightPx: Float,
        cornerRadiusPx: Float,
        isDark: Boolean,
        tintAlpha: Float,
        surfaceColor: Color,
    ): androidx.compose.ui.graphics.RenderEffect? {
        if (widthPx < 4f || heightPx < 4f) return null
        return runCatching {
            val shader = RuntimeShader(AGSL_LIQUID_LENS)
            val rimWidth = minOf(widthPx * 0.5f, heightPx * 0.5f, 72f)
            val maxDisp = rimWidth * 0.58f
            shader.setFloatUniform("resolution", widthPx, heightPx)
            shader.setFloatUniform("cornerRadius", cornerRadiusPx.coerceAtLeast(1f))
            shader.setFloatUniform("rimWidth", rimWidth)
            shader.setFloatUniform("maxDisp", maxDisp)
            shader.setFloatUniform("isDark", if (isDark) 1f else 0f)
            shader.setFloatUniform("tintAlpha", tintAlpha.coerceIn(0f, 0.85f))
            shader.setColorUniform("surfaceColor", surfaceColor.toArgb())
            RenderEffect.createRuntimeShaderEffect(shader, "content").asComposeRenderEffect()
        }.getOrNull()
    }
}
