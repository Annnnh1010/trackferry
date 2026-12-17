#!/usr/bin/env python3
"""核对播放列表在各端是同一套规则（design/list-rules.json）。

1. 各端的 ListRules 代码确实是 design/generate_list_rules.py 生成的，没人手改。
2. 各端没有另写一份：页数、单曲跟多少首、剩几首再续、推送带多少首、「接下来」绕不绕回，
   都只能用生成的 ListRules，写死数字或自己拼列表的老写法在这里拦下。
"""

from __future__ import annotations

import re
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]

# (目录, 文件后缀, 正则, 说的话)：这些写法出现就说明某一端又在自己算
FORBIDDEN = [
    ("internal", ".go", r"\bconst\s+(queuePage|afterRandom|fullList|afterwards|trackPageSize)\b", "Go 里另写了列表页数或跟歌数，改用 listrules"),
    ("internal", ".go", r"\b(Following|Draw|Random|RandomIDs|RandomFavoriteIDs)\([^)]*,\s*\d{2,}\)", "抽随机歌的首数写死了，改用 listrules.Follow"),
    ("internal", ".go", r"\bd\.Random\(\d+\)|\bd\.Draw\(\d+\)", "抽随机歌的首数写死了，改用 listrules.Follow"),
    ("web/src", ".ts", r"\b(SENT_MOST|STEP|KEPT_BEHIND)\s*=\s*\d", "网页写死了列表数字，改用 listRules.ts"),
    ("web/src", ".tsx", r"\b(SENT_MOST|STEP)\s*=\s*\d", "网页写死了列表数字，改用 listRules.ts"),
    ("web/src", ".ts", r"songs\.length\s*-\s*s\.i\s*>\s*\d", "网页按剩几首零碎续歌，各端约定单曲开播一次跟上 QUEUE_FOLLOW 首"),
    ("web/src", ".tsx", r"mode\s*[!=]==\s*'(loop|one)'\s*\?\s*\[\.\.\.pending", "网页自己拼「接下来」，改用 upcoming()"),
    ("android-native/app/src/main", ".kt", r"\b(PAGE_SIZE|QUEUE_PAGE)\s*=\s*\d", "手机写死了列表页数，改用 ListRules"),
    ("android-native/app/src/main", ".kt", r"cur\.queue\.size\s*<=\s*\d", "手机按剩几首续歌，各端约定单曲开播一次跟上 ListRules.FOLLOW 首"),
    ("android-native/app/src/main", ".kt", r"val after = \(\(playback\.currentIndex \+ 1\)", "手机自己拼「接下来」，改用 ListRules.upcoming"),
    ("android-tv/app/src/main", ".kt", r"\bMAX_QUEUE\s*=\s*\d", "电视写死了队列上限，改用 ListRules.MAX_QUEUE"),
    ("android-tv/app/src/main", ".kt", r"mediaItemCount\s*-\s*player\.currentMediaItemIndex\s*>\s*\d", "电视按剩几首零碎续歌，各端约定单曲开播一次跟上 ListRules.FOLLOW 首"),
    ("windows-native/src", ".cs", r"\bQueuePageSize\s*=\s*\d", "Windows 写死了列表页数，改用 ListRules.Page"),
    ("windows-native/src", ".cs", r"\(from \+ k\) % n", "Windows 自己拼「接下来」，改用 ListRules.Upcoming"),
    # 随机是真打乱列表（design/list-rules.json 的 shuffle_about），不许再播放时跳着放
    ("native-core/crates", ".rs", r"fn shuffle_next|Feistel", "核心又按随机跳着放了，随机要真打乱列表（arrange）"),
    ("android-native/app/src/main", ".kt", r"candidates\.random\(\)|shuffleModeEnabled\s*=\s*true", "手机随机跳着放了，随机要真打乱列表（PlaybackStore.arrange）"),
    ("android-tv/app/src/main", ".kt", r"shuffleModeEnabled\s*=", "电视另开了 ExoPlayer 的随机，随机要走 TvOrder 真打乱列表"),
    ("windows-native/src", ".cs", r"Random\.Shared\.Next\(count", "Windows 随机跳着放了，随机要真打乱列表（ArrangeLocal）"),
    ("internal", ".go", r"rand\.IntN\(n\s*-\s*1\)", "服务端随机跳着放了，随机要真打乱列表"),
]

SKIP_PARTS = {"node_modules", "build", "bin", "obj", "dist", ".gradle"}


def scan() -> list[str]:
    problems = []
    for folder, suffix, pattern, say in FORBIDDEN:
        rx = re.compile(pattern)
        for path in (ROOT / folder).rglob(f"*{suffix}"):
            if SKIP_PARTS & set(path.relative_to(ROOT).parts) or path.name.endswith("_test.go") or path.stem in ("ListRules", "listRules", "rules", "TvOrder"):
                continue
            for n, line in enumerate(path.read_text(encoding="utf-8", errors="replace").splitlines(), 1):
                if rx.search(line):
                    problems.append(f"  {path.relative_to(ROOT)}:{n}：{say}")
    return problems


def main() -> int:
    bad = False
    generated = subprocess.run([sys.executable, str(ROOT / "design/generate_list_rules.py"), "--check"])
    bad |= generated.returncode != 0
    problems = scan()
    if problems:
        print("✗ 有一端没按 design/list-rules.json 的同一套列表规则：", file=sys.stderr)
        print("\n".join(problems), file=sys.stderr)
        bad = True
    if bad:
        return 1
    print("✓ 各端播放列表规则一致（design/list-rules.json）")
    return 0


if __name__ == "__main__":
    sys.exit(main())
