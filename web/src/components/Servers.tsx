import { useCallback, useEffect, useMemo, useRef, useState, type FormEvent } from 'react';
import { api, ApiError, type MediaView, type MusicServer, type MusicServers, type ServerDraft, type ServerReport, type ServerStep, type StorageStatus } from '../api';
import { size } from './Storage';
import { clock, timeAgo } from '../copy';
import { ms } from '../route';
import { openSetting, Setting, type Light } from './Setting';
import { Sheet } from './Sheet';
import { ServerLogo } from './SourceIcon';
import './servers.css';

/** Servers that speak the Subsonic API, with the port each listens on out of the box. */
const KINDS = [
  { name: 'Navidrome', port: 4533, brand: 'navidrome' },
  { name: 'Gonic', port: 4747, brand: 'gonic' },
  { name: 'Airsonic', port: 4040, brand: 'airsonic' },
  { name: 'Funkwhale', port: 5000, brand: 'funkwhale' },
  { name: 'LMS', port: 5082, brand: '' },
];

const stepName: Record<ServerStep, string> = { address: '地址', connect: '连接', signin: '登录', library: '曲库', search: '搜歌' };
const order: ServerStep[] = ['address', 'connect', 'signin', 'library', 'search'];

/** What to check when a step fails. */
const fix: Partial<Record<ServerStep, string>> = {
  address: '地址要像 http://192.168.1.10:4533，或者服务器的域名。',
  connect: 'TrackFerry 在容器里时，localhost 指的是容器自己：填服务器在局域网里的地址和端口。反向代理加了子路径的，把子路径也写上。',
  signin: '用在服务器网页上登录的用户名和密码。只开了单点登录、没有设本地密码的账号接不进来。',
  search: '服务器连上了，但搜索没有回应：等它扫完曲库再试。',
};

/** The root the server will be asked at, as the server cleans it: shown while it is typed. */
function rootOf(raw: string): string | null {
  let s = raw.trim();
  if (!s) return null;
  if (!s.includes('://')) s = 'http://' + s;
  try {
    const u = new URL(s);
    if ((u.protocol !== 'http:' && u.protocol !== 'https:') || !u.hostname || u.username) return null;
    let p = u.pathname.replace(/\/+$/, '');
    if (/\/rest$/i.test(p)) p = p.slice(0, -5);
    return `${u.protocol}//${u.host}${p}`;
  } catch {
    return null;
  }
}

const KNOWN_SERVER_BRANDS: Record<string, string> = {
  navidrome: 'Navidrome',
  gonic: 'Gonic',
  airsonic: 'Airsonic',
  'airsonic-advanced': 'Airsonic-Advanced',
  funkwhale: 'Funkwhale',
  lms: 'LMS',
  ampache: 'Ampache',
  subsonic: 'Subsonic',
  supysonic: 'Supysonic',
  'nextcloud music': 'Nextcloud Music',
};

const kindName = (t?: string) => KNOWN_SERVER_BRANDS[t?.trim().toLowerCase() ?? ''] ?? '';

/** Counts up to n once it shows, for the number of songs a server holds. */
export function useCount(n: number) {
  const [v, setV] = useState(0);
  useEffect(() => {
    if (!n || matchMedia('(prefers-reduced-motion: reduce)').matches) { setV(n); return; }
    let raf = 0;
    const start = performance.now();
    const tick = (t: number) => {
      const f = Math.min(1, (t - start) / 900);
      setV(Math.round(n * (1 - (1 - f) ** 3)));
      if (f < 1) raf = requestAnimationFrame(tick);
    };
    raf = requestAnimationFrame(tick);
    return () => cancelAnimationFrame(raf);
  }, [n]);
  return v;
}

/** The music servers people added: Navidrome and the like, asked as one of the online platforms. */
export function ServersCard({ onLight }: { onLight: (l: Light) => void }) {
  const [data, setData] = useState<MusicServers | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [editing, setEditing] = useState<MusicServer | 'new' | null>(null);
  const [dropping, setDropping] = useState<string | null>(null);
  const [busy, setBusy] = useState<string | null>(null);
  // 多台服务器时每台折起来，只留头部和一行摘要；点名字展开这一台的设置
  const [opened, setOpened] = useState<Set<string>>(new Set());
  const fold = (id: string) => setOpened((o) => { const n = new Set(o); if (n.has(id)) n.delete(id); else n.add(id); return n; });
  // 听过的歌存在哪、每台存了多少，跟“缓存与空间”读同一份。
  const [store, setStore] = useState<StorageStatus | null>(null);
  // 轮询发出去以后又改过（开关、角标、保存），它带回来的旧列表就不用了。
  const seq = useRef(0);
  const take = useCallback((d: MusicServers) => { seq.current++; setData(d); }, []);
  const load = useCallback(() => {
    api.storage().then(setStore).catch(() => {});
    const mine = ++seq.current;
    return api.servers().then((d) => { if (mine === seq.current) { setData(d); setError(null); } }).catch((e) => mine === seq.current && setError((e as ApiError).message));
  }, []);
  // 曲库里连着的服务器：同一台既当曲库又加在这里，就是多问一遍。
  const [libs, setLibs] = useState<{ view: MediaView; on: boolean }[]>([]);
  useEffect(() => {
    api.libraryServers().then((r) => setLibs(r.libraries.filter((v) => v.linked).map((v) => ({ view: v, on: !!r.sources.servers.find((x) => x.kind === v.kind)?.on })))).catch(() => {});
  }, []);
  const twin = (s: MusicServer) => { const r = rootOf(s.url); return r ? libs.find((l) => rootOf(l.view.url ?? '') === r && (l.view.user ?? '') === s.user) : undefined; };
  useEffect(() => {
    load();
    const t = setInterval(() => { if (!document.hidden) load(); }, 20000);
    return () => clearInterval(t);
  }, [load]);

  const servers = data?.servers ?? [];
  const down = (s: MusicServer) => s.health.enabled && ((s.health.open_until_ms ?? 0) > Date.now() || !!s.health.last_error);
  const on = servers.filter((s) => s.health.enabled).length;
  const light: Light = !servers.length ? 'off' : servers.some(down) ? 'warn' : on ? 'ok' : 'off';
  useEffect(() => { if (data) onLight(light); }, [data, light, onLight]);

  const flip = async (s: MusicServer, next: boolean) => {
    setBusy(s.id);
    seq.current++;
    setData((d) => d && { ...d, servers: d.servers.map((x) => x.id === s.id ? { ...x, health: { ...x.health, enabled: next } } : x) });
    try { await api.setSource(s.source, next); await load(); } catch (e) { setError((e as ApiError).message); await load(); } finally { setBusy(null); }
  };
  const audioPrefs = async (s: MusicServer, prefs: Parameters<typeof api.keepServer>[1]) => {
    setBusy(s.id);
    setError(null);
    try { take(await api.keepServer(s.id, prefs)); api.storage().then(setStore).catch(() => {}); } catch (e) { setError((e as ApiError).message); await load(); } finally { setBusy(null); }
  };
  const setBadge = async (s: MusicServer, badge: string) => {
    setBusy(s.id);
    setError(null);
    try { take(await api.setServerBadge(s.id, badge)); } catch (e) { setError((e as ApiError).message); } finally { setBusy(null); }
  };
  const drop = async (s: MusicServer) => {
    setBusy(s.id);
    try { take(await api.deleteServer(s.id)); setDropping(null); } catch (e) { setError((e as ApiError).message); } finally { setBusy(null); }
  };
  const full = !!data && servers.length >= data.max;
  const goSetting = (id: string) => { openSetting(id); requestAnimationFrame(() => document.getElementById(`set-${id}`)?.scrollIntoView({ behavior: 'smooth', block: 'start' })); };

  return (
    <Setting id="servers" icon={<ServerLogo brand="subsonic" />} title="Subsonic 服务器" light={light}
      state={servers.length ? (on ? `${on} 台在用` : '都关着') : undefined}
      says={servers.length ? '算作在线音源一起问，排在所有平台前面' : 'Gonic、Airsonic 这类服务器上的歌，不当曲库也能搜、能点、能放'}
>
      {!data ? (error ? <p className="field-error">{error}</p> : <span className="spinner" />) : !servers.length ? (
        <div className="srv-empty">
          <div className="srv-kinds" aria-label="支持的服务器">{KINDS.map((k, i) => <span key={k.name} style={{ animationDelay: `${i * 70}ms` }}>{k.brand && <ServerLogo brand={k.brand} />}{k.name}</span>)}<span className="srv-more" style={{ animationDelay: `${KINDS.length * 70}ms` }}><ServerLogo brand="subsonic" />及其他 Subsonic 服务器</span></div>
          <ul className="srv-points">
            <li><b>不进曲库，点歌时现搜</b><span>曲库里没有的歌，和在线音源一起问，排在各平台前面</span></li>
            <li><b>能放原文件</b><span>浏览器和放得了无损的音箱拿原文件，其余由服务器转成 MP3</span></li>
            <li><b>填地址和账号就行</b><span>先连上试一遍，能搜到歌才加进来</span></li>
          </ul>
          <p className="srv-aside">Navidrome、Jellyfin、Emby 想整个当曲库用，到上面的“曲库”里连。</p>
          <div className="card-actions"><button className="btn btn-primary" onClick={() => setEditing('new')}>添加服务器</button></div>
        </div>
      ) : (
        <ul className="srv-list">
          {servers.map((s, i) => {
            const h = s.health, all = h.ok + h.failed;
            const paused = h.enabled && (h.open_until_ms ?? 0) > Date.now();
            let host = s.url;
            try { host = new URL(s.url).host + new URL(s.url).pathname.replace(/\/$/, ''); } catch { /* shown as kept */ }
            const kept = store?.songs?.by?.[s.source];
            const isOpen = servers.length === 1 || opened.has(s.id);
            const cacheOff = !!store?.songs && !store.songs.on;
            const keptAt = store?.songs_place ? (store.songs_place.place === 'cache' ? '缓存目录' : '数据目录') : '';
            return (
              <li key={s.id} className={`srv ${h.enabled ? '' : 'off'} ${dropping === s.id ? 'dropping' : ''}`} style={{ animationDelay: `${i * 60}ms` }}>
                <div className="srv-head">
                  <BadgePicker server={s} busy={busy === s.id} onPick={(badge) => setBadge(s, badge)} />
                  <button type="button" className="srv-main" aria-expanded={isOpen} aria-controls={`srv-body-${s.id}`} onClick={() => fold(s.id)} disabled={servers.length === 1}>
                    <b>{s.name}{s.type && kindName(s.type) !== s.name && <em>{kindName(s.type)}</em>}</b>
                    <small><span className="mono">{host}</span> · {s.user}{s.server_version && ` · ${s.server_version}`}{s.password && ' · 存了密码'}</small>
                    {servers.length > 1 && <svg className="srv-chev" viewBox="0 0 20 20" width="16" height="16" aria-hidden="true"><path d="M6 8l4 4 4-4" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round" /></svg>}
                  </button>
                  <label className="switch"><input type="checkbox" role="switch" checked={h.enabled} disabled={busy === s.id} onChange={(e) => flip(s, e.target.checked)} aria-label={`使用${s.name}`} /><span /></label>
                </div>
                <div className="srv-state">
                  <small className={`srv-health ${!h.enabled ? '' : paused || h.last_error ? 'bad' : h.last_at_ms ? 'ok' : ''}`}>
                    <i aria-hidden="true" />
                    {!h.enabled ? '关着，不问它' : paused ? `连续失败，${clock(h.open_until_ms!).slice(0, 5)} 后再试` : h.last_error ? `上次出错：${h.last_error}` : h.last_at_ms ? `${timeAgo(new Date(h.last_at_ms).toISOString())}用过 · ${ms(h.last_ms)}` : `${timeAgo(new Date(s.added_ms).toISOString())}加入，还没搜过`}
                  </small>
                  {all > 0 && <span className="srv-rate" title={`成功 ${h.ok} 次，共 ${all} 次`}><i><i style={{ width: `${h.ok / all * 100}%` }} /></i><small className="num">成功 {Math.round(h.ok / all * 100)}%</small></span>}
                </div>
                {!isOpen && <p className="srv-sum">{[s.keep ? (kept?.songs ? `存本机 ${kept.songs.toLocaleString('zh-CN')} 首` : '存本机') : '不存本机', s.keep && (s.keep_mp3 ? '存 MP3' : '存原文件'), s.cast_mp3 ? '投屏 MP3' : '投屏原文件'].filter(Boolean).join(' · ')}</p>}
                {isOpen && (
                  <div className="srv-body" id={`srv-body-${s.id}`}>
                  {twin(s) && <p className="srv-twin">和曲库里的 {twin(s)!.view.name} 是同一台、同一个账号{twin(s)!.on ? '：它的歌已经都在曲库里，点歌先问曲库，这里再问一遍找不到别的，可以移除' : '；曲库里它关着，这里照常问'}</p>}
                  <ul className="srv-opts">
                    <li>
                      <span className="srv-opt-text">
                        <b>听过的存到本机</b>
                        <small>{!s.keep ? '不存，每次都从服务器取' : cacheOff ? '「缓存与空间」里线上歌留一份关着，打开后才会存' : `音箱放过约 20 秒整首存下，${kept?.songs ? `已存 ${kept.songs.toLocaleString('zh-CN')} 首 · ${size(kept.bytes)}` : '还没存过'}`}</small>
                      </span>
                      <label className="switch"><input type="checkbox" role="switch" checked={s.keep} disabled={busy === s.id} onChange={(e) => audioPrefs(s, { keep: e.target.checked })} aria-label={`${s.name}听过的歌存到本机`} /><span /></label>
                    </li>
                    {s.keep && (
                      <li className="srv-opt-where">
                        <span className="srv-opt-text">
                          <b>存在{keptAt}</b>
                          <small>和线上平台的歌共用缓存上限，超了先删最久没听的</small>
                        </span>
                        {(cacheOff || store?.songs_place?.can_cache) && <button type="button" className="btn btn-small btn-quiet" onClick={() => goSetting('storage')}>{cacheOff ? '去打开' : '换位置'}</button>}
                        <code>{store?.songs?.folder ?? '…'}</code>
                      </li>
                    )}
                    {s.keep && (
                      <li>
                        <span className="srv-opt-text"><b>存成</b><small>原文件更占地方；存不了的改存 MP3</small></span>
                        <Seg label={`${s.name}存成`} on={s.keep_mp3} busy={busy === s.id} onPick={(mp3) => audioPrefs(s, { mp3 })} />
                      </li>
                    )}
                    <li>
                      <span className="srv-opt-text"><b>投屏</b><small>投到电视和投放设备时用原文件还是 MP3</small></span>
                      <Seg label={`${s.name}投屏`} on={s.cast_mp3} busy={busy === s.id} onPick={(cast_mp3) => audioPrefs(s, { cast_mp3 })} />
                    </li>
                  </ul>
                  <div className="srv-acts">
                    <button className="btn btn-small btn-quiet" onClick={() => setEditing(s)}>编辑地址和账号</button>
                    <button className="btn btn-small btn-quiet srv-drop" onClick={() => setDropping(dropping === s.id ? null : s.id)}>移除</button>
                  </div>
                  {dropping === s.id && (
                    <div className="srv-confirm">
                      <p>移除后不再问「{s.name}」，保存的令牌或密码一并删掉。服务器上的歌不受影响；收藏和歌单里它的歌会显示为暂时放不了。</p>
                      <span><button className="btn btn-small btn-danger" disabled={busy === s.id} onClick={() => drop(s)}>移除</button><button className="btn btn-small btn-quiet" onClick={() => setDropping(null)}>取消</button></span>
                    </div>
                  )}
                  </div>
                )}
              </li>
            );
          })}
          {!full && <li className="srv-add"><button type="button" onClick={() => setEditing('new')}><span aria-hidden="true">+</span>再加一台服务器</button></li>}
        </ul>
      )}
      {data && (
        <details className="st-more srv-note">
          <summary>账号和密码怎么存{full && `（最多加 ${data.max} 台，已满）`}</summary>
          <p>能用令牌的只存令牌；标着“存了密码”的只能存密码。都放在 NAS 的私有目录里，页面上不显示。</p>
          <p>搜歌只发歌名和歌手。歌经 TrackFerry 中转给音箱和浏览器，服务器地址和账号不会交给它们。</p>
        </details>
      )}
      {error && data && <p className="field-error" role="alert">{error}</p>}
      {editing && <ServerSheet server={editing === 'new' ? null : editing} onClose={() => setEditing(null)} onSaved={(d) => { take(d); setEditing(null); }} />}
    </Setting>
  );
}

/** 原文件还是 MP3，两个并排的按钮；on 为 MP3。 */
function Seg({ label, on, busy, onPick }: { label: string; on: boolean; busy: boolean; onPick: (mp3: boolean) => void }) {
  return (
    <span className="srv-seg" role="radiogroup" aria-label={label}>
      {[false, true].map((v) => <button key={String(v)} type="button" role="radio" aria-checked={on === v} disabled={busy} onClick={() => { if (on !== v) onPick(v); }}>{v ? 'MP3' : '原文件'}</button>)}
    </span>
  );
}

type Probe = { state: 'idle' } | { state: 'asking'; at: number } | { state: 'done'; report: ServerReport; shown: number };

/** Adds a server or changes one: tried as it is typed, added only once it answers. */
/** 把选的图（含 SVG）裁成正方形、缩到 96×96，转成 PNG；太大就改存 JPEG。 */
async function badgeFrom(file: File): Promise<string> {
  const isSVG = file.type === 'image/svg+xml' || /\.svg$/i.test(file.name);
  if (!file.type.startsWith('image/') && !isSVG) throw new Error('要选一张图片');
  // 用 data URL 而不是 blob URL，避免被 CSP 的 img-src 'self' data: 拦截
  const url = await new Promise<string>((ok, bad) => {
    const r = new FileReader();
    r.onload = () => ok(String(r.result || ''));
    r.onerror = () => bad(new Error('这张图读不出来，换一张试试'));
    r.readAsDataURL(file);
  });
  const img = await new Promise<HTMLImageElement>((ok, bad) => {
    const i = new Image();
    i.onload = () => ok(i);
    i.onerror = () => bad(new Error('这张图读不出来，换一张试试'));
    i.src = url;
  });
  const w = img.naturalWidth || (isSVG ? 96 : 0);
  const h = img.naturalHeight || (isSVG ? 96 : 0);
  const side = Math.min(w, h);
  if (!side) throw new Error('这张图读不出来，换一张试试');
  const c = document.createElement('canvas');
  c.width = c.height = 96;
  const g = c.getContext('2d')!;
  g.imageSmoothingQuality = 'high';
  g.drawImage(img, (w - side) / 2, (h - side) / 2, side, side, 0, 0, 96, 96);
  let out = c.toDataURL('image/png');
  if (out.length > 40000) out = c.toDataURL('image/jpeg', .88);
  return out;
}

/** 服务器徽标，点一下换成自己的图；换过的可以还原成服务器软件的徽标。 */
function BadgePicker({ server, busy, onPick }: { server: MusicServer; busy: boolean; onPick: (badge: string) => void }) {
  const input = useRef<HTMLInputElement>(null);
  const [err, setErr] = useState<string | null>(null);
  const pick = async (f?: File) => {
    if (!f) return;
    setErr(null);
    try { onPick(await badgeFrom(f)); } catch (e) { setErr((e as Error).message); }
  };
  return (
    <span className="srv-badge">
      <button type="button" className="srv-badge-btn" disabled={busy} onClick={() => input.current?.click()} title="换角标：在线歌的来源图标右下角显示的就是它" aria-label={`换「${server.name}」的角标`}>
        <ServerLogo brand={server.type} source={server.source} />
        <i aria-hidden="true"><svg viewBox="0 0 16 16" width="9" height="9"><path d="M2.5 11.2 10.4 3.3l2.3 2.3-7.9 7.9H2.5z" fill="currentColor" /></svg></i>
      </button>
      {server.badge && <button type="button" className="link srv-badge-reset" disabled={busy} onClick={() => onPick('')}>还原</button>}
      {err && <small className="bad" role="alert">{err}</small>}
      <input ref={input} type="file" accept="image/png,image/jpeg,image/webp,image/gif,image/svg+xml" hidden onChange={(e) => { void pick(e.target.files?.[0]); e.target.value = ''; }} />
    </span>
  );
}

function ServerSheet({ server, onClose, onSaved }: { server: MusicServer | null; onClose: () => void; onSaved: (d: MusicServers) => void }) {
  const [d, setD] = useState<ServerDraft>({ name: server?.name ?? '', url: server?.url ?? '', user: server?.user ?? '', password: '' });
  const [reveal, setReveal] = useState(false);
  const [probe, setProbe] = useState<Probe>({ state: 'idle' });
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const abort = useRef<AbortController | null>(null);
  const root = rootOf(d.url);
  const ready = !!root && !!d.user.trim() && (!!d.password || !!server);
  // Only a change of where or as whom asks the server again; a new name does not.
  const key = `${root}\n${d.user.trim()}\n${d.password}`;
  const unchanged = !!server && root === server.url && d.user.trim() === server.user && !d.password;
  // 只有地址、账号、密码变了才重试；名字改了不重试，但试的时候要带上最新的名字。
  const latest = useRef(d);
  latest.current = d;

  const run = useCallback(async () => {
    abort.current?.abort();
    const c = new AbortController();
    abort.current = c;
    setError(null);
    setProbe({ state: 'asking', at: performance.now() });
    try {
      const report = await api.tryServer(latest.current, server?.id, c.signal);
      if (!c.signal.aborted) setProbe({ state: 'done', report, shown: 0 });
    } catch (e) {
      if (!c.signal.aborted) { setProbe({ state: 'idle' }); setError((e as ApiError).message); }
    }
  }, [key, server?.id]);

  // Tried by itself once everything is filled in and typing stops.
  useEffect(() => {
    if (!ready || unchanged) { abort.current?.abort(); setProbe({ state: 'idle' }); return; }
    const t = setTimeout(run, 850);
    return () => clearTimeout(t);
  }, [key, ready, unchanged, run]);
  useEffect(() => () => abort.current?.abort(), []);

  // The steps come in one after another, as if walked.
  useEffect(() => {
    if (probe.state !== 'done' || probe.shown >= probe.report.steps.length) return;
    const t = setTimeout(() => setProbe((p) => p.state === 'done' ? { ...p, shown: p.shown + 1 } : p), probe.shown ? 150 : 40);
    return () => clearTimeout(t);
  }, [probe]);

  // While asking, the steps light up in turn so the wait reads as work.
  const [tick, setTick] = useState(0);
  useEffect(() => {
    if (probe.state !== 'asking') return;
    setTick(0);
    const t = setInterval(() => setTick((x) => x + 1), 420);
    return () => clearInterval(t);
  }, [probe.state]);

  const report = probe.state === 'done' ? probe.report : null;
  const settled = probe.state === 'done' && probe.shown >= probe.report.steps.length;
  const failed = report && !report.ok ? report.steps.find((s) => !s.ok) : undefined;

  const save = async (e?: FormEvent) => {
    e?.preventDefault();
    if (!ready || saving) return;
    setSaving(true);
    setError(null);
    try {
      onSaved(await api.saveServer(d, server?.id));
    } catch (err) {
      const x = err as ApiError & { report?: ServerReport };
      setError(x.message);
    } finally {
      setSaving(false);
    }
  };

  const here = typeof location !== 'undefined' ? location.hostname : '';
  const steps = order.map((name, i) => {
    const got = report?.steps.find((s) => s.name === name);
    const shownIdx = report ? report.steps.findIndex((s) => s.name === name) : -1;
    const visible = !!got && probe.state === 'done' && shownIdx < probe.shown;
    const state = visible ? (got!.ok ? 'ok' : 'bad') : probe.state === 'asking' ? (i === Math.min(tick, 4) ? 'busy' : i < tick ? 'busy-done' : 'wait') : 'wait';
    return { name, state, detail: visible ? got!.detail : '', ms: visible ? got!.ms : 0 };
  });
  const canSave = ready && (unchanged || (settled && !!report?.ok));
  const songs = useCount(settled && report?.info?.songs ? report.info.songs : 0);

  return (
    <Sheet title={server ? `编辑「${server.name}」` : '添加音乐服务器'} className="srv-sheet" onClose={() => { if (!saving) onClose(); }}
      footer={<footer className="srv-foot">
        <button type="button" className="btn btn-quiet" disabled={!ready || probe.state === 'asking' || unchanged} onClick={run}>{probe.state === 'asking' ? <><span className="spinner spinner-tiny" />正在试</> : report ? '再试一次' : '试一下'}</button>
        <button type="submit" form="srv-form" className="btn btn-primary" disabled={!canSave || saving}>{saving ? <><span className="spinner spinner-tiny" />正在保存</> : server ? '保存' : '加入音源'}</button>
      </footer>}>
      <form id="srv-form" className="srv-form" onSubmit={save} autoComplete="off">
        <label className="field">
          <span>地址</span>
          <input value={d.url} onChange={(e) => setD({ ...d, url: e.target.value })} placeholder="http://192.168.1.10:4533" inputMode="url" autoCapitalize="off" spellCheck={false} autoFocus={!server} />
          <small className="srv-root">{d.url.trim() ? root ? <>会问 <span className="mono">{root}/rest</span></> : <span className="bad">要以 http:// 或 https:// 开头，后面是地址和端口</span> : '服务器网页的地址，带端口；反向代理有子路径的，子路径也写上'}</small>
        </label>
        {!server && here && (
          <div className="srv-quick" aria-label="服务器也在这台 NAS 上">
            <small>也装在这台 NAS 上？</small>
            {KINDS.slice(0, 3).map((k) => {
              const u = `http://${here}:${k.port}`;
              return <button type="button" key={k.name} aria-pressed={rootOf(d.url) === u} onClick={() => setD({ ...d, url: u })}><ServerLogo brand={k.brand} /><b>{k.name}</b><span className="num">:{k.port}</span></button>;
            })}
          </div>
        )}
        <div className="srv-pair">
          <label className="field"><span>用户名</span><input value={d.user} onChange={(e) => setD({ ...d, user: e.target.value })} autoCapitalize="off" spellCheck={false} autoComplete="off" /></label>
          <label className="field srv-pw"><span>密码</span>
            <span className="srv-pw-in">
              <input type={reveal ? 'text' : 'password'} value={d.password} onChange={(e) => setD({ ...d, password: e.target.value })} placeholder={server ? '不改就留空' : ''} autoComplete="new-password" />
              <button type="button" className="srv-eye" aria-pressed={reveal} aria-label={reveal ? '隐藏密码' : '显示密码'} onClick={() => setReveal(!reveal)}>
                <svg viewBox="0 0 24 24" width="18" height="18" fill="none" stroke="currentColor" strokeWidth="1.6" strokeLinecap="round" aria-hidden="true"><path d="M2.5 12s3.5-6.5 9.5-6.5S21.5 12 21.5 12 18 18.5 12 18.5 2.5 12 2.5 12z" /><circle cx="12" cy="12" r="2.8" />{reveal && <path d="M4 20 20 4" />}</svg>
              </button>
            </span>
          </label>
        </div>
        <label className="field"><span>名字 <small>可不填</small></span><input value={d.name} maxLength={24} onChange={(e) => setD({ ...d, name: e.target.value })} placeholder={report?.name || server?.name || '比如：书房的 Navidrome'} /></label>

        <section className={`srv-probe ${probe.state} ${unchanged ? 'still' : ''} ${report ? (report.ok ? 'is-ok' : 'is-bad') : ''}`} aria-live="polite">
          {!unchanged && <ol className="srv-steps">
            {steps.map((s) => (
              <li key={s.name} className={s.state}>
                <i aria-hidden="true">{s.state === 'ok' ? <svg viewBox="0 0 16 16"><path d="M3.5 8.5l3 3 6-7" /></svg> : s.state === 'bad' ? <svg viewBox="0 0 16 16"><path d="M4.5 4.5l7 7M11.5 4.5l-7 7" /></svg> : null}</i>
                <b>{stepName[s.name]}</b>
                <span>{s.detail}</span>
                {s.ms > 0 && <small className="num">{ms(s.ms)}</small>}
              </li>
            ))}
          </ol>}
          {probe.state === 'idle' && !unchanged && <p className="srv-wait">{ready ? '停下输入就开始试' : '填好地址、用户名和密码，就自动连上试一遍'}</p>}
          {unchanged && <p className="srv-wait">地址和账号没改，只改名字不用再试</p>}
          {settled && failed && <p className="srv-why">{fix[failed.name] ?? failed.detail}</p>}
          {settled && report?.ok && report.info && <Identity report={report} songs={songs} />}
        </section>
        {error && <p className="field-error" role="alert">{error}</p>}
      </form>
    </Sheet>
  );
}

/** Who answered: what kind of server, how big, and a few of its songs. */
function Identity({ report, songs }: { report: ServerReport; songs: number }) {
  const i = report.info!;
  const kind = kindName(i.type) || 'Subsonic';
  const tags = useMemo(() => [`接口 ${i.api}`, i.open_subsonic && 'OpenSubsonic', i.token ? '令牌登录' : '密码登录'].filter(Boolean) as string[], [i]);
  return (
    <div className="srv-id">
      <div className="srv-id-head">
        <div className="srv-id-who">
          <ServerLogo brand={i.type} />
          <div>
            <small>连上了</small>
            <b>{kind}{i.server_version && <span className="num"> {i.server_version}</span>}</b>
            <span className="srv-tags">{tags.map((t) => <em key={t}>{t}</em>)}</span>
          </div>
        </div>
        {i.songs ? <div className="srv-count"><b className="num">{songs.toLocaleString('zh-CN')}</b><small>{i.scanning ? '首，还在扫描' : '首歌'}</small></div> : null}
      </div>
      {report.samples.length > 0 && (
        <ul className="srv-samples" aria-label="服务器里的几首歌">
          {report.samples.map((s, n) => (
            <li key={n} style={{ animationDelay: `${200 + n * 90}ms` }}>
              <b>{s.title}</b><span>{[s.artist, s.album].filter(Boolean).join(' · ')}</span>{s.note && <small>{s.note}</small>}
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}
