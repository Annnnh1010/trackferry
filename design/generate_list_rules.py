#!/usr/bin/env python3
"""从 design/list-rules.json 生成各端的播放列表规则代码（常量、「接下来」排法和共用用例）。

各端只用生成的这一份，不自己写页数、续歌数、循环接不接；design/parity/check_list_rules.py 会核对。
用法：python3 design/generate_list_rules.py        重新生成
      python3 design/generate_list_rules.py --check 只核对，不写
"""

from __future__ import annotations

import json
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SOURCE = ROOT / "design" / "list-rules.json"
HEAD = "由 design/generate_list_rules.py 从 design/list-rules.json 生成，不要手改。"


def camel(name: str) -> str:
    return "".join(p.capitalize() for p in name.split("_"))


def upper(name: str) -> str:
    return name.upper()


def go(data: dict) -> str:
    rules = data["rules"]
    lines = [f"// Package listrules {HEAD}", "package listrules", "", "const ("]
    for k, v in rules.items():
        lines.append(f"\t// {camel(k)}：{v['about']}")
        lines.append(f"\t{camel(k)} = {v['value']}")
    lines += [")", "", "// WrapModes：" + data["wrap_about"]]
    lines.append("var WrapModes = []string{" + ", ".join(json.dumps(m) for m in data["wrap_modes"]) + "}")
    lines += [
        "",
        "// Upcoming 是「接下来」按顺序列出的位置：count 首、正放第 pos 首、播放模式 mode。",
        "func Upcoming(count, pos int, mode string) []int {",
        "\tout := []int{}",
        "\tif count <= 0 || pos >= count {",
        "\t\treturn out",
        "\t}",
        "\tfor i := max(pos+1, 0); i < count; i++ {",
        "\t\tout = append(out, i)",
        "\t}",
        "\tfor _, m := range WrapModes {",
        "\t\tif m == mode {",
        "\t\t\tfor i := 0; i < pos; i++ {",
        "\t\t\t\tout = append(out, i)",
        "\t\t\t}",
        "\t\t\tbreak",
        "\t\t}",
        "\t}",
        "\treturn out",
        "}",
        "",
        "// Case 是各端共用的一条核对用例。",
        "type Case struct {",
        "\tCount, Pos int",
        "\tMode       string",
        "\tWant       []int",
        "}",
        "",
        "// Cases 各端测试都要逐条跑过。",
        "var Cases = []Case{",
    ]
    for c in data["cases"]:
        want = ", ".join(str(x) for x in c["want"])
        lines.append(f"\t{{{c['count']}, {c['pos']}, {json.dumps(c['mode'])}, []int{{{want}}}}},")
    lines += ["}", ""]
    return "\n".join(lines)


def ts(data: dict) -> str:
    rules = data["rules"]
    lines = [f"// {HEAD}", ""]
    for k, v in rules.items():
        lines.append(f"/** {v['about']} */")
        lines.append(f"export const QUEUE_{upper(k)} = {v['value']};")
    lines += [
        f"/** {data['wrap_about']} */",
        "export const QUEUE_WRAP_MODES: readonly string[] = [" + ", ".join(json.dumps(m) for m in data["wrap_modes"]) + "];",
        "",
        "/** 「接下来」按顺序列出的位置：count 首、正放第 pos 首、播放模式 mode。 */",
        "export function upcoming(count: number, pos: number, mode: string): number[] {",
        "  const out: number[] = [];",
        "  if (count <= 0 || pos >= count) return out;",
        "  for (let i = Math.max(pos + 1, 0); i < count; i++) out.push(i);",
        "  if (QUEUE_WRAP_MODES.includes(mode)) for (let i = 0; i < pos; i++) out.push(i);",
        "  return out;",
        "}",
        "",
        "/** 各端共用的核对用例，测试逐条跑过。 */",
        "export const QUEUE_CASES: readonly { count: number; pos: number; mode: string; want: number[] }[] = [",
    ]
    for c in data["cases"]:
        lines.append(f"  {{ count: {c['count']}, pos: {c['pos']}, mode: {json.dumps(c['mode'])}, want: {json.dumps(c['want'])} }},")
    lines += ["];", ""]
    return "\n".join(lines)


def kotlin(data: dict, package: str) -> str:
    rules = data["rules"]
    lines = [f"// {HEAD}", f"package {package}", "", "object ListRules {"]
    for k, v in rules.items():
        lines.append(f"    /** {v['about']} */")
        lines.append(f"    const val {upper(k)} = {v['value']}")
    lines += [
        f"    /** {data['wrap_about']} */",
        "    val WRAP_MODES: Set<String> = setOf(" + ", ".join(json.dumps(m) for m in data["wrap_modes"]) + ")",
        "",
        "    /** 「接下来」按顺序列出的位置：count 首、正放第 pos 首、播放模式 mode。 */",
        "    fun upcoming(count: Int, pos: Int, mode: String): List<Int> {",
        "        if (count <= 0 || pos >= count) return emptyList()",
        "        val out = ArrayList<Int>(count)",
        "        for (i in maxOf(pos + 1, 0) until count) out.add(i)",
        "        if (mode in WRAP_MODES) for (i in 0 until pos) out.add(i)",
        "        return out",
        "    }",
        "",
        "    data class Case(val count: Int, val pos: Int, val mode: String, val want: List<Int>)",
        "",
        "    /** 各端共用的核对用例，测试逐条跑过。 */",
        "    val CASES: List<Case> = listOf(",
    ]
    for c in data["cases"]:
        want = ", ".join(str(x) for x in c["want"])
        lines.append(f"        Case({c['count']}, {c['pos']}, {json.dumps(c['mode'])}, listOf({want})),")
    lines += ["    )", "}", ""]
    return "\n".join(lines)


def csharp(data: dict) -> str:
    rules = data["rules"]
    lines = [f"// {HEAD}", "namespace TrackFerry.CoreBridge.State;", "", "public static class ListRules", "{"]
    for k, v in rules.items():
        lines.append(f"    /// <summary>{v['about']}</summary>")
        lines.append(f"    public const int {camel(k)} = {v['value']};")
    lines += [
        f"    /// <summary>{data['wrap_about']}</summary>",
        "    public static readonly IReadOnlyList<string> WrapModes = [" + ", ".join(json.dumps(m) for m in data["wrap_modes"]) + "];",
        "",
        "    /// <summary>「接下来」按顺序列出的位置：count 首、正放第 pos 首、播放模式 mode。</summary>",
        "    public static List<int> Upcoming(int count, int pos, string mode)",
        "    {",
        "        var output = new List<int>();",
        "        if (count <= 0 || pos >= count) return output;",
        "        for (var i = Math.Max(pos + 1, 0); i < count; i++) output.Add(i);",
        "        if (WrapModes.Contains(mode)) for (var i = 0; i < pos; i++) output.Add(i);",
        "        return output;",
        "    }",
        "",
        "    /// <summary>各端共用的核对用例，测试逐条跑过。</summary>",
        "    public static readonly IReadOnlyList<(int Count, int Pos, string Mode, int[] Want)> Cases =",
        "    [",
    ]
    for c in data["cases"]:
        want = ", ".join(str(x) for x in c["want"])
        lines.append(f"        ({c['count']}, {c['pos']}, {json.dumps(c['mode'])}, [{want}]),")
    lines += ["    ];", "}", ""]
    return "\n".join(lines)


def outputs() -> dict[str, str]:
    data = json.loads(SOURCE.read_text(encoding="utf-8"))
    return {
        "internal/listrules/rules.go": go(data),
        "web/src/listRules.ts": ts(data),
        "android-native/app/src/main/java/com/trackferry/nativeapp/core/ListRules.kt": kotlin(data, "com.trackferry.nativeapp.core"),
        "android-tv/app/src/main/java/com/trackferry/tv/ListRules.kt": kotlin(data, "com.trackferry.tv"),
        "windows-native/src/TrackFerry.CoreBridge/State/ListRules.cs": csharp(data),
    }


def main() -> int:
    check = "--check" in sys.argv[1:]
    stale = []
    for rel, want in outputs().items():
        path = ROOT / rel
        if check:
            if not path.exists() or path.read_text(encoding="utf-8") != want:
                stale.append(rel)
            continue
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(want, encoding="utf-8")
    if stale:
        print("✗ 这些播放列表规则代码和 design/list-rules.json 对不上：", file=sys.stderr)
        for rel in stale:
            print("  " + rel, file=sys.stderr)
        print("  运行 python3 design/generate_list_rules.py 重新生成；要改规则请改 list-rules.json", file=sys.stderr)
        return 1
    if not check:
        print(f"✓ 已生成 {len(outputs())} 个文件")
    return 0


if __name__ == "__main__":
    sys.exit(main())
