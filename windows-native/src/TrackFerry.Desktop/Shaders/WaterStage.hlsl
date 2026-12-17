// TrackFerry Windows 11 水面光影 Pixel Shader (HLSL ps_5_0)
// 严格对照 web/src/stage/shader.ts 移植：大气梯度、明月/日轮、水面透视折射、6 路交互波纹、
// 封面动态主色与次色融合、光柱反射，完整区分夜渡深青 / 玄墨纯黑 / 晨雾青 / 暖宣纸四套主题。
// 编译命令示例：fxc /T ps_5_0 /E PSMain /Fo WaterStage.cso WaterStage.hlsl

cbuffer WaterStageConstants : register(b0)
{
    float2 uRes;          // 视口逻辑尺寸 (px)
    float  uT;            // 累积动画时间 (s)
    float  uH;            // 水平线 Y 坐标 (px)

    float  uLight;        // 0 = 深色主题 (Night/Obsidian), 1 = 浅色主题 (Mist/Paper)
    float  uSkyMix;       // 封面氛围色融入天穹权重
    float  uStoneOn;      // 明月/日轮可见度 (0..1)
    float  uObj;          // 封面光晕与波纹能量系数

    float3 uBase;         // 主题底色 (RGB 0..1)
    float  uPad0;

    float3 uPrimary;      // 当前曲目封面主色 (RGB 0..1)
    float  uPad1;

    float3 uSecondary;    // 当前曲目封面次色 (RGB 0..1)
    float  uPad2;

    float2 uStone;        // 明月/日轮中心位置 (px)
    float2 uFocusCenter;  // 封面中心位置 (px)

    float4 uRip[6];       // 交互波纹数组: xy = 中心位置(px), z = 激发时刻(s), w = 强度(0..1)
};

struct PSInput
{
    float4 Position : SV_POSITION;
    float2 TexCoord : TEXCOORD0;
};

// 日间底色偏暖（暖宣纸）时返回 1，避免冷青罩在纸色上发灰
float WarmFactor()
{
    return smoothstep(0.0, 0.04, uBase.r - uBase.b);
}

float3 SaturateColor(float3 c, float s)
{
    float l = dot(c, float3(0.30, 0.59, 0.11));
    return max(lerp(float3(l, l, l), c, s), 0.0);
}

float HashNoise(float2 p)
{
    return frac(sin(dot(p, float2(12.9898, 78.233))) * 43758.5453);
}

// 依据封面主次色与慢速流体扭曲生成天空大气色
float3 SampleAir(float2 px)
{
    float2 u = px / max(uRes, float2(1.0, 1.0));
    float t = uT * 0.045;
    u += 0.13 * float2(
        sin(u.y * 2.6 + t * 2.1) + 0.5 * sin(u.y * 5.1 - t * 1.7),
        cos(u.x * 2.2 - t * 1.6) + 0.5 * sin(u.x * 4.4 + t * 1.9)
    );
    u = lerp(float2(0.5, 0.5), u, 0.72);

    float diag = saturate(u.x * 0.65 + u.y * 0.35);
    float3 raw = lerp(uPrimary, uSecondary, smoothstep(0.15, 0.85, diag));

    float3 c = SaturateColor(raw, 1.55);
    float l = dot(c, float3(0.30, 0.59, 0.11));
    c *= 0.52 / (0.16 + l * 1.15); // 将极亮/极暗封面拉到统一曝光
    float3 darkAir = c * uSkyMix + uBase;

    // 日间（晨雾青 / 暖宣纸）：只借封面色相做淡彩，明度贴合高亮底色
    float3 vivid = SaturateColor(raw, 1.70);
    float rl = dot(vivid, float3(0.30, 0.59, 0.11));
    float3 hue = (vivid - float3(rl, rl, rl)) / max(rl + 0.22, 0.32);
    float3 dayAir = saturate(uBase + hue * uSkyMix * lerp(0.62, 0.30, WarmFactor()));

    return lerp(darkAir, dayAir, uLight);
}

// 绘制天穹、封面背光晕、海平线泛光以及明月 / 珍珠白日轮
float3 RenderSky(float2 px)
{
    float3 c = SampleAir(px);
    float y = px.y / max(uH, 1.0);
    float3 darkSky = c * lerp(0.50, 1.06, smoothstep(-0.1, 1.0, y));

    float3 tint = lerp(float3(0.875, 0.94, 0.975), float3(0.975, 0.94, 0.88), WarmFactor());
    float3 daySky = lerp(c * tint, lerp(c, float3(1.0, 1.0, 1.0), 0.62), pow(smoothstep(-0.15, 1.0, y), 1.35));
    c = lerp(darkSky, daySky, uLight);

    // 封面背后大气光晕
    float2 m = (px - uFocusCenter) / max(min(uRes.x, uRes.y) * 0.32, 1.0);
    float3 midGlow = SampleAir(uFocusCenter) * 0.55 * uObj;
    c += midGlow * exp(-dot(m, m) * 1.5) * (1.0 - uLight * 0.82);

    // 海平线辉光
    c += lerp(SampleAir(float2(px.x, uH)) * 0.35, float3(0.18, 0.18, 0.18), uLight) * exp(-abs(px.y - uH) / 44.0);

    // 明月（深色）与晴空珍珠白日轮（浅色）
    if (uStoneOn > 0.001)
    {
        float2 s = px - uStone;
        float r = length(s);
        float core = smoothstep(10.0, 5.2, length(s * float2(0.92, 1.18)));
        float halo = 0.32 * exp(-r / 20.0) + 0.12 * exp(-r / 68.0);
        float3 darkStone = c + float3(0.96, 0.74, 0.30) * uStoneOn * (1.25 * core + halo);
        float3 dayStone = c + float3(1.0, 0.90, 0.68) * uStoneOn * (0.65 * halo)
                            + float3(1.0, 0.99, 0.96) * uStoneOn * (0.95 * core);
        c = lerp(darkStone, min(dayStone, float3(1.0, 1.0, 1.0)), uLight);
    }

    return c;
}

float4 PSMain(PSInput input) : SV_TARGET
{
    float2 px = input.TexCoord * uRes;
    float3 c;

    if (px.y < uH)
    {
        c = RenderSky(px);
    }
    else
    {
        float d = px.y - uH;
        float dn = d / max(uRes.y - uH, 1.0);
        float z = 1.0 / (dn + 0.055);
        float2 w = float2((px.x - uRes.x * 0.5) / max(uRes.y, 1.0) * z * 1.6, z);
        float t = uT;

        // 三层叠加自然海面波浪法线
        float2 n = float2(0.0, 0.0);
        n.x += sin(w.x * 3.1 + w.y * 1.3 + t * 0.90) * 0.50
             + sin(w.x * 7.3 - w.y * 2.1 - t * 1.25) * 0.26
             + sin(w.x * 13.7 + w.y * 4.4 + t * 1.80) * 0.12;
        n.y += sin(w.y * 5.2 - t * 1.35 + w.x * 0.8) * 0.60
             + sin(w.y * 9.6 - t * 2.00 - w.x * 2.6) * 0.30
             + sin(w.y * 17.0 - t * 2.70 + w.x * 5.0) * 0.14;

        // 6 路交互点击扩散波纹
        [unroll]
        for (int i = 0; i < 6; i++)
        {
            float age = uT - uRip[i].z;
            if (age > 0.0 && age < 5.0 && uRip[i].w > 0.01)
            {
                float2 q = px - uRip[i].xy;
                q.y *= 2.9;
                float r = length(q);
                float f = age * 150.0;
                float ring = sin((r - f) * 0.085) * exp(-pow((r - f) / 78.0, 2.0))
                           * exp(-age * 0.75) * smoothstep(0.0, 0.1, age) * uRip[i].w;
                n += normalize(q + float2(0.001, 0.001)) * ring * 5.0;
            }
        }

        float amp = lerp(0.8, 15.0, pow(dn, 0.75));
        float2 rp = float2(px.x + n.x * amp * 0.85, min(uH - d * 1.02 + n.y * amp * 1.15, uH - 0.5));
        c = RenderSky(rp);

        // 菲涅尔反射与深水体混合
        float fres = lerp(lerp(0.86, 0.80, uLight), lerp(0.42, 0.40, uLight), smoothstep(0.0, 0.9, dn));
        float3 edge = SampleAir(float2(px.x, uH));
        float3 darkWater = c * fres + SampleAir(float2(px.x, uH * 0.4)) * 0.10;
        float3 deepTint = lerp(float3(0.77, 0.875, 0.895), float3(0.90, 0.855, 0.775), WarmFactor());
        float3 deep = SampleAir(float2(px.x, uH * 0.5)) * deepTint;
        float3 dayWater = lerp(deep, c * float3(0.975, 0.99, 1.0), fres);
        c = lerp(darkWater, dayWater, uLight);

        // 月光 / 日轮垂直光柱倒影
        float beam = uStoneOn * exp(-abs(px.x + n.x * amp * 1.2 - uStone.x) / (7.0 + dn * 26.0))
                   * exp(-dn * 3.0) * (0.32 + 0.44 * max(n.y, 0.0));
        c = lerp(c + float3(0.96, 0.76, 0.34) * beam, min(c + float3(1.0, 0.96, 0.86) * beam * 0.85, float3(1.0, 1.0, 1.0)), uLight);

        // 波峰微光与水线高光
        c += lerp(edge * 0.9, float3(0.42, 0.42, 0.42), uLight) * pow(max(n.y * 0.62, 0.0), 6.0) * (1.0 - dn);
        c *= lerp(1.0, lerp(0.66, 0.93, uLight), dn);
        c += lerp(edge * 0.5, float3(1.0, 1.0, 1.0) * (0.38 + 0.24 * uObj), uLight) * exp(-d / 1.5);
    }

    // 暗角与细微胶片抖动防色带
    float2 v = (px / max(uRes, float2(1.0, 1.0)) - 0.5) * float2(1.0, 0.85);
    c *= 1.0 - lerp(0.17, 0.0, uLight) * pow(length(v) * 1.35, 2.4);
    c += (HashNoise(px + frac(uT)) - 0.5) * lerp(0.020, 0.005, uLight);

    return float4(saturate(c), 1.0);
}
