// 由 design/generate_list_rules.py 从 design/list-rules.json 生成，不要手改。

/** 「接下来」一次显示多少首，点「更多」再加这么多 */
export const QUEUE_PAGE = 60;
/** 「全部歌曲」一页多少首，各端一样 */
export const QUEUE_LIBRARY_PAGE = 50;
/** 单曲开播时一次跟上多少首随机歌；之后按播放模式往下放，不再零碎续加 */
export const QUEUE_FOLLOW = 500;
/** 把不在曲库里的一串在线歌推到音箱或电视时，从选中那首起最多带多少首 */
export const QUEUE_PUSH_MOST = 200;
/** 一个播放列表最多多少首 */
export const QUEUE_MAX_QUEUE = 20000;
/** 「接下来」先列当前之后的歌；只有列表循环时，才把当前之前的歌接在后面。随机放完一轮会重新打乱，所以不接。 */
export const QUEUE_WRAP_MODES: readonly string[] = ["loop"];

/** 「接下来」按顺序列出的位置：count 首、正放第 pos 首、播放模式 mode。 */
export function upcoming(count: number, pos: number, mode: string): number[] {
  const out: number[] = [];
  if (count <= 0 || pos >= count) return out;
  for (let i = Math.max(pos + 1, 0); i < count; i++) out.push(i);
  if (QUEUE_WRAP_MODES.includes(mode)) for (let i = 0; i < pos; i++) out.push(i);
  return out;
}

/** 各端共用的核对用例，测试逐条跑过。 */
export const QUEUE_CASES: readonly { count: number; pos: number; mode: string; want: number[] }[] = [
  { count: 0, pos: 0, mode: "loop", want: [] },
  { count: 1, pos: 0, mode: "loop", want: [] },
  { count: 5, pos: 2, mode: "loop", want: [3, 4, 0, 1] },
  { count: 5, pos: 2, mode: "shuffle", want: [3, 4] },
  { count: 5, pos: 2, mode: "one", want: [3, 4] },
  { count: 5, pos: 2, mode: "order", want: [3, 4] },
  { count: 5, pos: 4, mode: "loop", want: [0, 1, 2, 3] },
  { count: 5, pos: 4, mode: "order", want: [] },
  { count: 3, pos: -1, mode: "loop", want: [0, 1, 2] },
  { count: 3, pos: 7, mode: "loop", want: [] },
];
