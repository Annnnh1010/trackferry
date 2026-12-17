import { useCallback, useEffect, useRef, useState, type FormEvent } from 'react';
import { api, ApiError, reportOf, songsIn, type LibrarySources, type LibraryStatus, type MediaKind, type MediaReport, type MediaStep, type MediaView } from '../api';
import { clock, day, timeAgo } from '../copy';
import { ms } from '../route';
import { SOURCES_CHANGED, Skipped, sourcesChanged } from './Feiniu';
import { Notice } from './Notice';
import { Pick } from './Pick';
import { useCount } from './Servers';
import { Setting, type Light } from './Setting';
import { ServerLogo } from './SourceIcon';
import './servers.css';

/** The servers that provide the library as 飞牛音乐 does, each with the port it listens on out of the box. */
const PRESET: Record<MediaKind, { name: string; port: number; token: string; key?: string }> = {
  navidrome: { name: 'Navidrome', port: 4533, token: '密码只用来算出一个令牌，不保存；改了密码，令牌就跟着失效。' },
  jellyfin: { name: 'Jellyfin', port: 8096, token: '密码只用来换 Jellyfin 发的访问令牌，不保存；在 Jellyfin 控制台的「设备」里能看到并随时撤销。',
    key: '在 Jellyfin 控制台 → 高级 → API 密钥里新建一把，名字写 TrackFerry 好认。密钥只存在这台机器上，不用了就在那里撤销；断开连接不会撤销它。' },
  emby: { name: 'Emby', port: 8096, token: '密码只用来换 Emby 发的访问令牌，不保存；在 Emby 控制台的「设备」里能看到并随时撤销。',
    key: '在 Emby 控制台 → 高级 → API 密钥里新建一把，名字写 TrackFerry 好认。密钥只存在这台机器上，不用了就在那里撤销；断开连接不会撤销它。' },
};

const stepName: Record<MediaStep, string> = { address: '地址', connect: '连接', signin: '登录', library: '曲库' };
const order: MediaStep[] = ['address', 'connect', 'signin', 'library'];

/** What to check when a step fails. */
const fix = (kind: MediaKind): Partial<Record<MediaStep, string>> => ({
  address: `地址要像 http://192.168.1.10:${PRESET[kind].port}，或者服务器的域名。`,
  connect: 'TrackFerry 在容器里时，localhost 指的是容器自己：填服务器在局域网里的地址和端口。反向代理加了子路径的，把子路径也写上。',
  signin: `用在 ${PRESET[kind].name} 网页上登录的用户名和密码。只开了单点登录、没有本地密码的账号接不进来。`,
  library: '登录成功了，但读不到歌：等服务器扫完曲库，或者看看这个账号有没有音乐库的权限。',
});

type Probe = { state: 'idle' } | { state: 'asking' } | { state: 'done'; report: MediaReport; shown: number };

/** Navidrome, Jellyfin or Emby as the library: on a par with 飞牛音乐, one card each. */
export function LibraryServerCard({ kind, onLight }: { kind: MediaKind; onLight: (l: Light) => void }) {
  const p = PRESET[kind];
  const [view, setView] = useState<MediaView | null>(null);
  const [use, setUse] = useState<LibrarySources | null>(null);
  const [lib, setLib] = useState<LibraryStatus | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [flip, setFlip] = useState<boolean | null>(null);
  const [connecting, setConnecting] = useState(false);
  const [editing, setEditing] = useState(false);
  const [confirm, setConfirm] = useState(false);
  const [url, setUrl] = useState('');
  const [user, setUser] = useState('');
  const [pw, setPw] = useState('');
  const [reveal, setReveal] = useState(false);
  const [byKey, setByKey] = useState(false);
  const [probe, setProbe] = useState<Probe>({ state: 'idle' });

  const load = useCallback(async () => {
    try {
      const [s, l] = await Promise.all([api.libraryServers(), api.library()]);
      setView(s.libraries.find((v) => v.kind === kind) ?? null);
      setUse(s.sources);
      setLib({ ...l.library, every_minutes: l.every_minutes });
    } catch (e) {
      setError((e as ApiError).message);
    }
  }, [kind]);
  const serving = !!use?.servers.find((s) => s.kind === kind)?.on;
  const running = serving && (lib?.running ?? false);
  useEffect(() => {
    load();
    const t = setInterval(() => { if (!document.hidden) load(); }, running ? 1200 : 15000);
    return () => clearInterval(t);
  }, [load, running]);
  useEffect(() => {
    addEventListener(SOURCES_CHANGED, load);
    return () => removeEventListener(SOURCES_CHANGED, load);
  }, [load]);

  // The steps come in one after another, as if walked.
  const done = useRef(false);
  useEffect(() => {
    if (probe.state !== 'done') return;
    if (probe.shown < probe.report.steps.length) {
      const t = setTimeout(() => setProbe((x) => x.state === 'done' ? { ...x, shown: x.shown + 1 } : x), probe.shown ? 160 : 40);
      return () => clearTimeout(t);
    }
    if (probe.report.ok && !done.current) {
      done.current = true;
      // 让人看清四步都过了，再收起表单。
      const t = setTimeout(() => { setConnecting(false); setEditing(false); setProbe({ state: 'idle' }); sourcesChanged(); load(); }, 1100);
      return () => clearTimeout(t);
    }
  }, [probe, load]);
  // While asking, the steps light up in turn so the wait reads as work.
  const [tick, setTick] = useState(0);
  useEffect(() => {
    if (probe.state !== 'asking') return;
    setTick(0);
    const t = setInterval(() => setTick((x) => x + 1), 420);
    return () => clearInterval(t);
  }, [probe.state]);

  const light: Light | null = !view || !use ? null : view.linked && view.error ? 'warn' : serving ? 'ok' : 'off';
  useEffect(() => { if (light) onLight(light); }, [light, onLight]);

  const icon = <ServerLogo brand={kind} />;
  if (!view || !use || !lib) return <Setting id={kind} icon={icon} title={p.name}>{error ? <Notice tone="error" title={error} /> : <span className="spinner" />}</Setting>;

  const n = (v: number) => v.toLocaleString('zh-CN');
  const form = editing || connecting;
  const on = flip ?? (serving || connecting);
  const last = reportOf(lib.last, kind);
  // 不止一个来源开着时，这张卡只数它自己读进来的歌（几处都有的歌合并前的数）。
  const many = use.order.length > 1;
  const own = many ? songsIn(last) : lib.tracks;
  const seen = many ? songsIn(reportOf(lib.progress, kind)) : lib.seen;

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    if (probe.state === 'asking') return;
    setError(null);
    done.current = false;
    setProbe({ state: 'asking' });
    try {
      const r = await api.linkLibraryServer(kind, { url: url.trim() || view.url || '', user: user.trim(), ...(byKey && p.key ? { key: pw.trim() } : { password: pw }) });
      setProbe({ state: 'done', report: r.report, shown: 0 });
    } catch (err) {
      setProbe({ state: 'idle' });
      setError((err as ApiError).message);
    } finally {
      setPw('');
    }
  };
  const toggle = async (next: boolean) => {
    setError(null);
    if (next && !view.linked) { openForm(true); return; } // 还没连：先连，连上就是开
    if (!next && connecting && !view.linked) { setConnecting(false); setProbe({ state: 'idle' }); return; }
    setFlip(next);
    setBusy(true);
    try {
      await api.setLibraryServer(kind, next);
      await load();
      sourcesChanged();
    } catch (e) {
      setError((e as ApiError).message);
    } finally {
      setFlip(null);
      setBusy(false);
    }
  };
  const openForm = (first: boolean) => {
    setUrl(view.url ?? '');
    setUser(view.user ?? '');
    setPw('');
    setByKey(!!view.key);
    setProbe({ state: 'idle' });
    if (first) setConnecting(true);
    else setEditing(true);
  };
  const unlink = async () => {
    setBusy(true);
    setError(null);
    try {
      await api.unlinkLibraryServer(kind);
      setConfirm(false);
      await load();
      sourcesChanged();
    } catch (e) {
      setError((e as ApiError).message);
    } finally {
      setBusy(false);
    }
  };
  const every = async (m: number) => {
    setLib((x) => x && { ...x, every_minutes: m });
    try { await api.setEvery(m); } catch (e) { setError((e as ApiError).message); }
  };

  const state = connecting && !view.linked ? '连上后打开'
    : !view.linked ? '未连接'
    : !serving ? '已关，账号还连着'
    : view.error ? '连不上'
    : running ? '正在同步'
    : `${n(own)} 首`;
  const says = connecting && !view.linked ? `填 ${p.name} 的地址和账号，连上就用它当曲库`
    : view.linked ? <>{view.server_name || p.name} · {view.user}{view.key && ' · API 密钥'}{!serving && '。关着时曲库不从这里读，再打开不用重新登录'}</>
    : '打开后它的歌、封面、歌词、收藏和歌单都进曲库；可以和别的曲库一起开';

  return (
    <Setting id={kind} icon={icon} title={p.name} light={light ?? 'off'} state={state} says={says}
      toggle={{ on, onToggle: toggle, busy: busy && flip !== null, label: on ? `关掉 ${p.name}` : `用 ${p.name} 当曲库`, expand: form || confirm, canExpand: view.linked }}
      actions={view.linked && !form ? <>{serving && <button className="btn" disabled={running || busy} onClick={async () => { setBusy(true); try { await api.scanLibrary(); await load(); } catch (e) { setError((e as ApiError).message); } finally { setBusy(false); } }}>{running ? <><span className="spinner spinner-tiny" />正在同步</> : '立即同步'}</button>}<button className="btn btn-quiet" onClick={() => { setConfirm(false); openForm(false); }}>换个用户</button><button className="btn btn-quiet" disabled={busy} onClick={() => setConfirm((v) => !v)}>断开</button></> : undefined}>
      {confirm && !form && (
        <div className="confirm">
          <p>断开后删除保存的令牌{serving && `，曲库里 ${p.name} 的歌随之清掉`}。{p.name} 里的内容不受影响，再连上会重新读回来。</p>
          <div className="card-actions"><button className="btn btn-danger" disabled={busy} onClick={unlink}>{busy ? '正在断开…' : '确认断开'}</button><button className="btn btn-quiet" disabled={busy} onClick={() => setConfirm(false)}>取消</button></div>
        </div>
      )}
      {view.linked && serving && !form && (
        <>
          {view.error && <Notice tone="warn" title={`${p.name} 刚才没有应答`}><p>{view.error}。服务器恢复后自动接上，不用重新登录。</p></Notice>}
          <dl className="tally">
            <div><dd className="num">{n(running ? seen : own)}</dd><dt>{running ? '首已读' : '首歌'}</dt></div>
            <div><dd className="num">{n(lib.artists)}</dd><dt>位歌手</dt></div>
            {!running && last?.finished_ms ? <div><dd className="num">{clock(last.finished_ms).slice(0, 5)}</dd><dt>{day(last.finished_ms)}同步</dt></div> : null}
            {!running && last?.skipped ? <div><dd className="num">{n(last.skipped)}</dd><dt>首音箱放不了</dt></div> : null}
          </dl>
          <div className="kept"><div><b>自动同步</b><small>{p.name} 里新加的歌、收藏和歌单隔多久读一次</small></div>
            <Pick label="自动同步" value={lib.every_minutes ?? 360} choices={[5, 15, 30, 60, 180, 360, 720, 1440].map((m) => ({ value: m, label: m < 60 ? `每 ${m} 分钟` : `每 ${m / 60} 小时` })).concat({ value: 0, label: '关' })} onPick={every} /></div>
          {!running && last?.skipped_by && <Skipped by={last.skipped_by} some={last.skipped_some} who={p.name} />}
          {last?.error && <p className="field-error">{last.error}</p>}
          <dl className="kv">
            <div><dt>地址</dt><dd className="mono">{view.url}</dd></div>
            {view.server_version && <div><dt>版本</dt><dd className="num">{view.server_version}</dd></div>}
            {view.linked_ms ? <div><dt>连接</dt><dd>{timeAgo(new Date(view.linked_ms).toISOString())}</dd></div> : null}
          </dl>
        </>
      )}
      {view.linked && !serving && !form && view.url && (
        <dl className="kv">
          <div><dt>地址</dt><dd className="mono">{view.url}</dd></div>
        </dl>
      )}
      {form && <ConnectForm kind={kind} url={url} setUrl={setUrl} user={user} setUser={setUser} pw={pw} setPw={setPw} reveal={reveal} setReveal={setReveal} byKey={byKey && !!p.key} setByKey={(b) => { setByKey(b); setPw(''); setProbe({ state: 'idle' }); }}
        probe={probe} tick={tick} linked={view.linked} onSubmit={submit}
        onCancel={() => { setEditing(false); setConnecting(false); setProbe({ state: 'idle' }); setError(null); }} />}
      {error && <p className="field-error" role="alert">{error}</p>}
    </Setting>
  );
}

function ConnectForm({ kind, url, setUrl, user, setUser, pw, setPw, reveal, setReveal, byKey, setByKey, probe, tick, linked, onSubmit, onCancel }: {
  kind: MediaKind; url: string; setUrl: (s: string) => void; user: string; setUser: (s: string) => void; pw: string; setPw: (s: string) => void;
  reveal: boolean; setReveal: (b: boolean) => void; byKey: boolean; setByKey: (b: boolean) => void; probe: Probe; tick: number; linked: boolean; onSubmit: (e: FormEvent) => void; onCancel: () => void;
}) {
  const p = PRESET[kind];
  const here = typeof location !== 'undefined' ? location.hostname : '';
  const quick = here ? `http://${here}:${p.port}` : '';
  const report = probe.state === 'done' ? probe.report : null;
  const walked = probe.state === 'done' && probe.shown >= probe.report.steps.length;
  const failed = report && !report.ok ? report.steps.find((s) => !s.ok) : undefined;
  const asking = probe.state === 'asking';
  const songs = useCount(walked && report?.ok ? Number(report.steps.find((s) => s.name === 'library')?.detail?.match(/^\d+/)?.[0] ?? 0) : 0);
  const steps = order.map((name, i) => {
    const got = report?.steps.find((s) => s.name === name);
    const at = report ? report.steps.findIndex((s) => s.name === name) : -1;
    const visible = !!got && probe.state === 'done' && at < probe.shown;
    const state = visible ? (got!.ok ? 'ok' : 'bad') : asking ? (i === Math.min(tick, 3) ? 'busy' : i < tick ? 'busy-done' : 'wait') : 'wait';
    return { name, state, detail: visible ? got!.detail ?? '' : '', ms: visible ? got!.ms : 0 };
  });
  // 用密钥时用户名可不填：服务器只有一个用户就用他。
  const ready = !!url.trim() && (byKey ? !!pw.trim() : !!user.trim() && !!pw);
  const secret = (
    <label className="field srv-pw"><span>{byKey ? 'API 密钥' : '密码'}</span>
      <span className="srv-pw-in">
        <input type={reveal ? 'text' : 'password'} value={pw} onChange={(e) => setPw(e.target.value)} autoComplete="new-password" spellCheck={false} disabled={asking} className={byKey ? 'mono' : undefined} />
        <button type="button" className="srv-eye" aria-pressed={reveal} aria-label={reveal ? `隐藏${byKey ? '密钥' : '密码'}` : `显示${byKey ? '密钥' : '密码'}`} onClick={() => setReveal(!reveal)}>
          <svg viewBox="0 0 24 24" width="18" height="18" fill="none" stroke="currentColor" strokeWidth="1.6" strokeLinecap="round" aria-hidden="true"><path d="M2.5 12s3.5-6.5 9.5-6.5S21.5 12 21.5 12 18 18.5 12 18.5 2.5 12 2.5 12z" /><circle cx="12" cy="12" r="2.8" />{reveal && <path d="M4 20 20 4" />}</svg>
        </button>
      </span>
    </label>
  );
  const name = <label className="field"><span>用户名{byKey && <small> 可不填</small>}</span><input value={user} onChange={(e) => setUser(e.target.value)} placeholder={byKey ? '用哪个用户的收藏和歌单' : ''} autoCapitalize="off" spellCheck={false} autoComplete="off" disabled={asking} /></label>;

  return (
    <form className="form lib-srv-form" onSubmit={onSubmit} autoComplete="off">
      <label className="field">
        <span>地址</span>
        <input value={url} onChange={(e) => setUrl(e.target.value)} placeholder={`http://192.168.1.10:${p.port}`} inputMode="url" autoCapitalize="off" spellCheck={false} disabled={asking} />
        <small className="srv-root">{`${p.name} 网页的地址，带端口（默认 ${p.port}）；反向代理有子路径的，子路径也写上`}</small>
      </label>
      {quick && url.trim() !== quick && (
        <div className="srv-quick" aria-label={`${p.name} 也在这台 NAS 上`}>
          <small>也装在这台 NAS 上？</small>
          <button type="button" onClick={() => setUrl(quick)} disabled={asking}><ServerLogo brand={kind} /><b>{p.name}</b><span className="num">:{p.port}</span></button>
        </div>
      )}
      {p.key && (
        <div className="segmented lib-srv-how" role="radiogroup" aria-label="怎么连接">
          <button type="button" className={`seg ${!byKey ? 'on' : ''}`} role="radio" aria-checked={!byKey} onClick={() => setByKey(false)} disabled={asking}>账号密码</button>
          <button type="button" className={`seg ${byKey ? 'on' : ''}`} role="radio" aria-checked={byKey} onClick={() => setByKey(true)} disabled={asking}>API 密钥</button>
        </div>
      )}
      <div className="srv-pair">{byKey ? <>{secret}{name}</> : <>{name}{secret}</>}</div>
      {probe.state !== 'idle' && (
        <section className={`srv-probe ${probe.state} ${report ? (report.ok ? 'is-ok' : 'is-bad') : ''}`} aria-live="polite">
          <ol className="srv-steps">
            {steps.map((s) => (
              <li key={s.name} className={s.state}>
                <i aria-hidden="true">{s.state === 'ok' ? <svg viewBox="0 0 16 16"><path d="M3.5 8.5l3 3 6-7" /></svg> : s.state === 'bad' ? <svg viewBox="0 0 16 16"><path d="M4.5 4.5l7 7M11.5 4.5l-7 7" /></svg> : null}</i>
                <b>{stepName[s.name]}</b>
                <span>{s.name === 'library' && s.state === 'ok' && songs ? `${songs.toLocaleString('zh-CN')} 首` : s.detail}</span>
                {s.ms > 0 && <small className="num">{ms(s.ms)}</small>}
              </li>
            ))}
          </ol>
          {walked && failed && <p className="srv-why">{fix(kind)[failed.name] ?? failed.detail}</p>}
          {walked && report?.ok && <p className="srv-wait">连上了，正在把 {p.name} 设成曲库</p>}
        </section>
      )}
      <div className="card-actions">
        <button className="btn btn-primary" disabled={!ready || asking || (probe.state === 'done' && !!report?.ok)}>{asking ? <><span className="spinner spinner-tiny" />正在连接</> : report && !report.ok ? '再试一次' : '连接'}</button>
        <button type="button" className="btn btn-quiet" onClick={onCancel} disabled={asking}>取消</button>
      </div>
      <p className="hint">{byKey ? p.key : p.token}{linked && ' 换用户后，收藏和歌单跟着新账号走。'}</p>
    </form>
  );
}
