#!/usr/bin/env python3
"""核对各端的令牌代码是不是 design/generate.py 从当前 tokens.json 生成的，手改或忘了重新生成都会报出来。"""
import importlib.util
import json
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
spec = importlib.util.spec_from_file_location("generate", ROOT / "design/generate.py")
gen = importlib.util.module_from_spec(spec)
spec.loader.exec_module(gen)

data = json.loads((ROOT / "design/tokens.json").read_text(encoding="utf-8"))
outputs = {
    "android-native/app/src/main/java/com/trackferry/nativeapp/design/DesignTokens.kt": gen.generate_kotlin(data),
    "windows-native/src/TrackFerry.Desktop/Design/DesignTokens.cs": gen.generate_csharp(data),
    "windows-native/src/TrackFerry.Desktop/Design/ThemeResources.xaml": gen.generate_xaml(data),
}
stale = []
for rel, want in outputs.items():
    p = ROOT / rel
    if p.exists() and p.read_text(encoding="utf-8") != want:
        stale.append(rel)
if stale:
    print("✗ 这些令牌代码和 design/tokens.json 对不上（手改了，或改了 tokens 没重新生成）：", file=sys.stderr)
    for rel in stale:
        print("  " + rel, file=sys.stderr)
    print("  运行 python3 design/generate.py 重新生成；要改数值请改 tokens.json", file=sys.stderr)
    sys.exit(1)
print(f"✓ 各端令牌代码与 tokens.json 一致（{len(outputs)} 个文件）")
