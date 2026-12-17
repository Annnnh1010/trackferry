import type { Candidate, Layer, LayerName, LayerState, Route, RunOutcome, TakeoverRun } from './api';

export const stops: LayerName[] = ['library', 'kuwo', 'kugou', 'migu', 'netease', 'xiaomi'];
const builtIn: Record<string, string> = { library: '曲库', kuwo: '酷我', kugou: '酷狗', migu: '咪咕', netease: '网易云', xiaomi: '小爱' };
/** Names of the music servers people added, learnt from whatever lists the platforms. */
const named: Record<string, string> = {};
/** The software each of those servers runs, for its logo: navidrome, gonic… */
const brands: Record<string, string> = {};
/** 用户给某台服务器换上的角标图（data URL），没换就用服务器软件的徽标。 */
const badges: Record<string, string> = {};
/** 服务器开没开：列平台的回答里带着。 */
const serverOn: Record<string, boolean> = {};
export const SERVERS_NAMED = 'tf-servers-named';
/** whole：list 是全部服务器，没在里面的服务器已经删了，忘掉它的名字和角标。 */
export function learnSources(list: { source: string; label?: string; brand?: string; badge?: string; enabled?: boolean }[], whole = false) {
  let changed = false;
  if (whole) {
    const kept = new Set(list.map((s) => s.source));
    for (const k of new Set([...Object.keys(named), ...Object.keys(badges), ...Object.keys(serverOn)])) {
      if (!isServer(k) || kept.has(k)) continue;
      delete named[k]; delete badges[k]; delete serverOn[k]; delete brands[k]; changed = true;
    }
  }
  for (const s of list) {
    if (typeof s.enabled === 'boolean' && serverOn[s.source] !== s.enabled) { serverOn[s.source] = s.enabled; changed = true; }
    if (s.badge !== undefined) {
      const v = s.badge;
      if ((badges[s.source] ?? '') !== v) { if (v) badges[s.source] = v; else delete badges[s.source]; changed = true; }
    }
    if (s.label && named[s.source] !== s.label) { named[s.source] = s.label; changed = true; }
    const b = s.brand?.toLowerCase();
    if (b && brands[s.source] !== b) { brands[s.source] = b; changed = true; }
  }
  if (changed) dispatchEvent(new Event(SERVERS_NAMED));
}
export const brandOf = (source: string): string | undefined => brands[source];
export const badgeOf = (source: string): string | undefined => badges[source];
export const isServer = (name: string) => name.startsWith('subsonic-');

/** 转存到曲库从哪几台下：一台写「名字」，几台写「名字」等 N 台，还不知道时写音乐服务器。 */
export function serversSaid(): string {
  const on = Object.keys(named).filter((k) => isServer(k) && serverOn[k] !== false);
  if (!on.length) return '音乐服务器';
  return on.length === 1 ? `「${named[on[0]]}」` : `「${named[on[0]]}」等 ${on.length} 台`;
}
/** What a platform is called: built in, or the name given to a server. */
export const stopLabel = new Proxy(builtIn, {
  get: (t, k) => typeof k !== 'string' ? undefined : t[k] ?? named[k] ?? (isServer(k) ? '我的服务器' : k),
}) as Record<LayerName, string>;

/** 来源分类的标准展示名称。 */
export const originLabels: Record<string, string> = {
  qq: 'QQ 音乐',
  qishui: '汽水音乐',
  netease: '网易云',
  kuwo: '酷我',
  kugou: '酷狗',
  migu: '咪咕',
  bili: '哔哩哔哩',
  ytm: 'YouTube Music',
  apple: 'Apple Music',
  deezer: 'Deezer',
  qianqian: '千千音乐',
  xiami: '虾米',
};

/** 校验后端下发的标准来源分类标识；前端遵守不透明 ID 契约，不拆解条目键值。 */
export function resolveOrigin(_source?: string, origin?: string, _key?: string): string | undefined {
  if (!origin) return undefined;
  const k = origin.trim().toLowerCase();
  return k in originLabels ? k : undefined;
}

/** 优先展示条目来源分类名称（例如 QQ 音乐、汽水音乐），否则回退为音源或服务器名称。 */
export function sourceDisplayName(source?: string, origin?: string, key?: string): string {
  const up = resolveOrigin(source, origin, key);
  if (up && originLabels[up]) return originLabels[up];
  if (!source) return '';
  return (stopLabel as Record<string, string>)[source] ?? source;
}

/** 悬停提示文案：同时指明来源分类与所经由的服务器。 */
export function sourceTooltip(source?: string, origin?: string, key?: string): string {
  const up = resolveOrigin(source, origin, key);
  if (up && originLabels[up] && source && isServer(source)) {
    return `${originLabels[up]}（经 ${stopLabel[source as LayerName]}）`;
  }
  const label = sourceDisplayName(source, origin, key);
  return label ? `来源：${label}` : '';
}

const stateLabel: Record<LayerState, string> = {
  hit: '有', miss: '没有', ambiguous: '同名', restricted: '会员', error: '出错', timeout: '超时', disabled: '已关', open: '暂停', skipped: '', asking: '在问',
};

/** How a stop looks on the line. */
export type StopLook = 'arrived' | 'passed' | 'trouble' | 'idle';

export interface Stop {
  name: LayerName;
  label: string;
  look: StopLook;
  /** The line is travelled up to and including this stop. */
  reached: boolean;
  note: string;
}

/** Turns a decision into the four stops drawn for it. Stops never asked stay idle. */
export function line(route: Route | null): Stop[] {
  const by = new Map<LayerName, Layer>(route?.layers.map((l) => [l.name, l]));
  const end: LayerName | null = !route ? null : route.decision === 'native' ? 'xiaomi' : (route.source ?? 'library');
  // The music servers people added hold their own music: they stand right after the library,
  // in the order asked, when this route asked them.
  const servers = (route?.layers ?? []).map((l) => l.name).filter(isServer);
  if (end && isServer(end) && !servers.includes(end)) servers.push(end);
  const all: LayerName[] = [stops[0], ...servers, ...stops.slice(1)];
  const endAt = end ? all.indexOf(end) : -1;
  return all.map((name, i) => {
    const l = by.get(name);
    let look: StopLook = 'idle';
    if (name === end) look = 'arrived';
    else if (l?.state === 'miss' || l?.state === 'hit' || l?.state === 'ambiguous' || l?.opinion) look = 'passed';
    else if (l && l.state !== 'skipped' && l.state !== 'disabled') look = 'trouble';
    let note = l ? stateLabel[l.state] : '';
    if (l?.opinion) note = '问原唱';
    else if (name === 'xiaomi') note = '';
    else if (l && (l.state === 'hit' || l.state === 'miss')) note = l.ms >= 10 ? ms(l.ms) : l.state === 'miss' ? '没有' : '';
    return { name, label: stopLabel[name], look, reached: i <= endAt, note };
  });
}

export function ms(v: number) {
  return v < 1000 ? `${Math.max(0, Math.round(v))} ms` : `${(v / 1000).toFixed(1)} s`;
}

export function layerSays(l: Layer) {
  if (l.detail) return l.detail;
  switch (l.state) {
    case 'hit': return '命中';
    case 'miss': return '没有这首歌';
    case 'ambiguous': return '有同名歌曲，分不清';
    case 'restricted': return '只有会员或试听版本';
    case 'timeout': return '超时没答上来';
    case 'error': return '出错了';
    case 'disabled': return '已关闭';
    case 'open': return '连续失败，暂停使用';
    case 'asking': return '正在问';
    default: return '没有查';
  }
}

export function song(r: { title?: string; artist?: string } | Candidate) {
  return r.artist ? `${r.title} · ${r.artist}` : (r.title ?? '');
}

const outcomes: Record<RunOutcome, { text: string; tone: 'ok' | 'warn' | 'bad' | '' }> = {
  running: { text: '正在接管', tone: '' },
  confirmed: { text: '已播放', tone: 'ok' },
  fetched: { text: '已取流，未确认', tone: 'warn' },
  dispatched: { text: '已下发，未确认', tone: 'warn' },
  failed: { text: '接管失败', tone: 'bad' },
  cancelled: { text: '被新口令取代', tone: '' },
};

export function outcome(run: TakeoverRun) {
  if (run.outcome === 'cancelled' && run.detail === '按了停止') return { text: '已停止', tone: '' as const };
  return outcomes[run.outcome] ?? { text: run.outcome, tone: '' as const };
}

const stepNames: Record<string, string> = {
  status: '读取状态', mute: '静音', stop1: '停止小爱', stop2: '再停一次', wait: '等小爱说完', play: '推送音频', fetched: '音箱取流',
  foreign: '小爱抢回，再停', replay: '重新推送', confirmed: '确认在播', restore: '恢复音量', cancelled: '被新口令取代',
  ended: '放完', paused: '停了', continued: '又响了', talked: '有人和小爱说话', resume: '接着放', stopped: '停下了', released: '让给小爱', seek: '换到另一处',
};
export const stepLabel = (s: string) => stepNames[s] ?? s;

/** When the speaker was really playing our audio, relative to the start of the run. */
export function landedAt(run: TakeoverRun) {
  const steps = run.steps ?? [];
  return steps.find((s) => s.step === 'confirmed')?.at_ms ?? steps.find((s) => s.step === 'fetched')?.at_ms;
}

/** Counts where requests ended. */
export function tally(routes: (Route | null)[]) {
  const n: Record<string, number> = { library: 0, kuwo: 0, kugou: 0, migu: 0, netease: 0, xiaomi: 0 };
  for (const r of routes) {
    if (!r) continue;
    const k = r.decision === 'native' ? 'xiaomi' : (r.source ?? 'library');
    n[k] = (n[k] ?? 0) + 1;
  }
  return n as Record<LayerName, number>;
}

/** A song sent from the library, as if it had been asked for. */
/** The platform an online song is from: what it says, or else the start of its key (netease:…).
 *  A song found by name says nothing until it is played. */
export function onlineFrom(key?: string, source?: string): string | undefined {
  if (source) return source;
  const [p] = (key ?? '').split(':');
  return key?.includes(':') && p !== 'name' ? p : undefined;
}

export function pushed(run?: TakeoverRun | null): Route | null {
  const s = run?.song;
  const src = s ? (s.online ? onlineFrom(s.online, s.source) : 'library') : undefined;
  return s ? { preview: false, decision: 'local', source: src, origin: resolveOrigin(src, s.origin), online: s.online, ms: 0, layers: [], track_id: s.track_id, list: s.list, title: s.title, artist: s.artist, album: s.album, cover: s.cover, duration_ms: s.duration_ms } as unknown as Route : null;
}
