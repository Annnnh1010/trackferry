#!/usr/bin/env python3
"""TrackFerry 跨端设计令牌生成器。

从 design/tokens.json 读取唯一设计基准，自动生成：
1. Android Jetpack Compose 令牌 (Kotlin)
2. Windows WinUI 3 令牌 (C# 与 XAML)
"""

from __future__ import annotations

import json
import math
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
TOKENS_PATH = ROOT / "design" / "tokens.json"


def hex_to_kotlin(argb: str) -> str:
    return f"Color(0x{argb.lstrip('#').upper()})"


def hex_to_cs_argb(argb: str) -> str:
    h = argb.lstrip("#").upper()
    a, r, g, b = int(h[0:2], 16), int(h[2:4], 16), int(h[4:6], 16), int(h[6:8], 16)
    return f"Color.FromArgb({a}, {r}, {g}, {b})"


def spring_stiffness(response: float) -> float:
    return round((2.0 * math.pi / response) ** 2, 2)


def generate_kotlin(data: dict) -> str:
    themes = data["themes"]
    layout = data["layout"]
    motion = data["motion"]
    glass = data["glass"]
    icons = data["icons"]

    lines = [
        "// 自动生成自 design/tokens.json，请勿手改；修改请运行 python3 design/generate.py",
        "package com.trackferry.nativeapp.design",
        "",
        "import androidx.compose.runtime.Immutable",
        "import androidx.compose.ui.graphics.Color",
        "import androidx.compose.ui.unit.dp",
        "import androidx.compose.ui.unit.sp",
        "",
        "enum class ThemePreset(val key: String, val label: String, val isDark: Boolean) {",
    ]
    for key, t in themes.items():
        enum_name = key.capitalize()
        lines.append(
            f'    {enum_name}("{key}", "{t["label"]}", {str(t["isDark"]).lower()}),'
        )
    lines += [
        "}",
        "",
        "@Immutable",
        "data class TrackFerryPalette(",
        "    val preset: ThemePreset,",
        "    val isDark: Boolean,",
        "    val bg: Color,",
        "    val waterTop: Color,",
        "    val waterBot: Color,",
        "    val ink: Color,",
        "    val inkBright: Color,",
        "    val ink2: Color,",
        "    val ink3: Color,",
        "    val inkInv: Color,",
        "    val inkOnStone: Color,",
        "    val stone: Color,",
        "    val stoneHi: Color,",
        "    val stoneSoft: Color,",
        "    val stoneDeep: Color,",
        "    val ok: Color,",
        "    val bad: Color,",
        "    val danger: Color,",
        "    val heart: Color,",
        "    val teal: Color,",
        "    val peach: Color,",
        "    val line: Color,",
        "    val lineSoft: Color,",
        "    val panel: Color,",
        "    val elevated: Color,",
        "    val elevated2: Color,",
        "    val sheetSolid: Color,",
        "    val glassFill: Color,",
        "    val glassTopHighlight: Color,",
        "    val glassRimStart: Color,",
        "    val glassRimMid: Color,",
        "    val glassRimEnd: Color,",
        "    val lensRest: Color,",
        "    val lensMove: Color,",
        "    val scrimPlayer: Color,",
        ")",
        "",
        "object DesignTokens {",
    ]

    color_fields = [
        "bg", "waterTop", "waterBot", "ink", "inkBright", "ink2", "ink3", "inkInv",
        "inkOnStone", "stone", "stoneHi", "stoneSoft", "stoneDeep", "ok", "bad",
        "danger", "heart", "teal", "peach", "line", "lineSoft", "panel", "elevated",
        "elevated2", "sheetSolid", "glassFill", "glassTopHighlight", "glassRimStart",
        "glassRimMid", "glassRimEnd", "lensRest", "lensMove", "scrimPlayer",
    ]
    for key, t in themes.items():
        enum_name = key.capitalize()
        lines.append(f"    val {enum_name}Palette = TrackFerryPalette(")
        lines.append(f"        preset = ThemePreset.{enum_name},")
        lines.append(f"        isDark = {str(t['isDark']).lower()},")
        for f in color_fields:
            lines.append(f"        {f} = {hex_to_kotlin(t[f])},")
        lines.append("    )")
        lines.append("")

    lines.append("    fun paletteFor(preset: ThemePreset): TrackFerryPalette = when (preset) {")
    for key in themes:
        enum_name = key.capitalize()
        lines.append(f"        ThemePreset.{enum_name} -> {enum_name}Palette")
    lines += [
        "    }",
        "",
        "    object Layout {",
    ]
    for k, v in layout.items():
        lines.append(f"        val {k} = {v}.dp")
    lines += [
        "    }",
        "",
        "    object Glass {",
        f"        val blurRadius = {glass['blurRadiusDp']}.dp",
        f"        val sheetBlurRadius = {glass['sheetBlurRadiusDp']}.dp",
        f"        const val saturation = {glass['saturation']}f",
        f"        val borderWidth = {glass['borderWidthDp']}.dp",
        "    }",
        "",
        "    object Motion {",
    ]
    for k, v in motion.items():
        if isinstance(v, dict):
            stiff = spring_stiffness(v["response"])
            damp = v["dampingFraction"]
            lines.append(f"        const val {k}Stiffness = {stiff}f")
            lines.append(f"        const val {k}Damping = {damp}f")
        else:
            lines.append(f"        const val {k} = {v}")
    lines += [
        "    }",
        "",
        "    object Icons {",
    ]
    for k, v in icons.items():
        lines.append(f'        const val {k} = "{v}"')
    lines += [
        "    }",
        "",
        "    object TypeSize {",
    ]
    for k, v in data["typography"]["scale"].items():
        lines.append(f"        val {k} = {v['size']}.sp")
        lines.append(f"        val {k}LineHeight = {v['lineHeight']}.sp")
    lines += [
        "    }",
        "}",
        "",
    ]
    return "\n".join(lines)


def generate_csharp(data: dict) -> str:
    themes = data["themes"]
    layout = data["layout"]
    motion = data["motion"]

    lines = [
        "// 自动生成自 design/tokens.json，请勿手改；修改请运行 python3 design/generate.py",
        "using Windows.UI;",
        "",
        "namespace TrackFerry.Desktop.Design;",
        "",
        "public enum ThemePreset",
        "{",
    ]
    for key in themes:
        lines.append(f"    {key.capitalize()},")
    lines += [
        "}",
        "",
        "public sealed record TrackFerryPalette(",
        "    ThemePreset Preset,",
        "    string Label,",
        "    bool IsDark,",
        "    Color Bg,",
        "    Color WaterTop,",
        "    Color WaterBot,",
        "    Color Ink,",
        "    Color Ink2,",
        "    Color Ink3,",
        "    Color Stone,",
        "    Color StoneHi,",
        "    Color Ok,",
        "    Color Bad,",
        "    Color Heart,",
        "    Color Teal,",
        "    Color Line,",
        "    Color Panel,",
        "    Color Elevated,",
        "    Color SheetSolid,",
        "    Color GlassFill,",
        "    Color GlassRimStart",
        ");",
        "",
        "public static class DesignTokens",
        "{",
    ]
    for key, t in themes.items():
        name = key.capitalize()
        lines += [
            f"    public static readonly TrackFerryPalette {name} = new(",
            f'        ThemePreset.{name}, "{t["label"]}", {str(t["isDark"]).lower()},',
            f"        {hex_to_cs_argb(t['bg'])}, {hex_to_cs_argb(t['waterTop'])}, {hex_to_cs_argb(t['waterBot'])},",
            f"        {hex_to_cs_argb(t['ink'])}, {hex_to_cs_argb(t['ink2'])}, {hex_to_cs_argb(t['ink3'])},",
            f"        {hex_to_cs_argb(t['stone'])}, {hex_to_cs_argb(t['stoneHi'])},",
            f"        {hex_to_cs_argb(t['ok'])}, {hex_to_cs_argb(t['bad'])}, {hex_to_cs_argb(t['heart'])}, {hex_to_cs_argb(t['teal'])},",
            f"        {hex_to_cs_argb(t['line'])}, {hex_to_cs_argb(t['panel'])}, {hex_to_cs_argb(t['elevated'])},",
            f"        {hex_to_cs_argb(t['sheetSolid'])}, {hex_to_cs_argb(t['glassFill'])}, {hex_to_cs_argb(t['glassRimStart'])}",
            "    );",
            "",
        ]
    lines += [
        "    public static TrackFerryPalette ForPreset(ThemePreset preset) => preset switch",
        "    {",
    ]
    for key in themes:
        name = key.capitalize()
        lines.append(f"        ThemePreset.{name} => {name},")
    lines += [
        "        _ => Night,",
        "    };",
        "",
        "    public const double SidebarWidth = 248;",
        "    public const double NowPlayingBarHeight = 84;",
        f"    public const double Gutter = {layout['gutterDp']};",
        f"    public const double EaseOutMs = {motion['easeOutMs']};",
        "}",
        "",
    ]
    return "\n".join(lines)


def generate_xaml(data: dict) -> str:
    themes = data["themes"]
    lines = [
        '<!-- 自动生成自 design/tokens.json，请勿手改 -->',
        '<ResourceDictionary xmlns="http://schemas.microsoft.com/winfx/2006/xaml/presentation"',
        '                    xmlns:x="http://schemas.microsoft.com/winfx/2006/xaml">',
        '    <ResourceDictionary.ThemeDictionaries>',
    ]
    for xaml_key, theme_key in [("Dark", "night"), ("Light", "mist")]:
        t = themes[theme_key]
        lines += [
            f'        <ResourceDictionary x:Key="{xaml_key}">',
            f'            <Color x:Key="TfBgColor">{t["bg"]}</Color>',
            f'            <Color x:Key="TfWaterTopColor">{t["waterTop"]}</Color>',
            f'            <Color x:Key="TfInkColor">{t["ink"]}</Color>',
            f'            <Color x:Key="TfInk2Color">{t["ink2"]}</Color>',
            f'            <Color x:Key="TfInk3Color">{t["ink3"]}</Color>',
            f'            <Color x:Key="TfStoneColor">{t["stone"]}</Color>',
            f'            <Color x:Key="TfHeartColor">{t["heart"]}</Color>',
            f'            <Color x:Key="TfOkColor">{t["ok"]}</Color>',
            f'            <Color x:Key="TfBadColor">{t["bad"]}</Color>',
            f'            <Color x:Key="TfElevatedColor">{t["elevated"]}</Color>',
            f'            <Color x:Key="TfPanelColor">{t["panel"]}</Color>',
            f'            <SolidColorBrush x:Key="TfBgBrush" Color="{{StaticResource TfBgColor}}" />',
            f'            <SolidColorBrush x:Key="TfInkBrush" Color="{{StaticResource TfInkColor}}" />',
            f'            <SolidColorBrush x:Key="TfInk2Brush" Color="{{StaticResource TfInk2Color}}" />',
            f'            <SolidColorBrush x:Key="TfInk3Brush" Color="{{StaticResource TfInk3Color}}" />',
            f'            <SolidColorBrush x:Key="TfStoneBrush" Color="{{StaticResource TfStoneColor}}" />',
            f'            <SolidColorBrush x:Key="TfHeartBrush" Color="{{StaticResource TfHeartColor}}" />',
            f'            <SolidColorBrush x:Key="TfElevatedBrush" Color="{{StaticResource TfElevatedColor}}" />',
            f'            <SolidColorBrush x:Key="TfPanelBrush" Color="{{StaticResource TfPanelColor}}" />',
            '        </ResourceDictionary>',
        ]
    lines += [
        '    </ResourceDictionary.ThemeDictionaries>',
        '</ResourceDictionary>',
        '',
    ]
    return "\n".join(lines)


def main() -> None:
    data = json.loads(TOKENS_PATH.read_text(encoding="utf-8"))
    outputs = [
        (ROOT / "android-native/app/src/main/java/com/trackferry/nativeapp/design/DesignTokens.kt", generate_kotlin(data)),
        (ROOT / "windows-native/src/TrackFerry.Desktop/Design/DesignTokens.cs", generate_csharp(data)),
        (ROOT / "windows-native/src/TrackFerry.Desktop/Design/ThemeResources.xaml", generate_xaml(data)),
    ]
    for path, content in outputs:
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(content, encoding="utf-8")
        print(f"generated: {path.relative_to(ROOT)} ({len(content.splitlines())} lines)")


if __name__ == "__main__":
    main()
