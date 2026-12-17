import { useCallback, useEffect, useState, type FormEvent } from 'react';
import { api, ApiError, reportOf, songsIn, type FeiniuDiscovery, type FeiniuInfo, type LibraryStatus } from '../api';
import { Notice } from './Notice';
import { Pick } from './Pick';
import { Setting, type Light } from './Setting';
import { SourceIcon } from './SourceIcon';
import { clock, day, timeAgo } from '../copy';

/** Both source cards listen: flipping one changes what the other may do. */
export const SOURCES_CHANGED = 'tf-sources';
export const sourcesChanged = () => window.dispatchEvent(new Event(SOURCES_CHANGED));

/** Connects 飞牛音乐, where the library lives. */
export function FeiniuCard({ onLight }: { onLight: (l: Light) => void }) {
  const [info, setInfo] = useState<FeiniuInfo | null>(null);
  const [lib, setLib] = useState<LibraryStatus | null>(null);
  const [editing, setEditing] = useState(false);
  const [address, setAddress] = useState<string | null>(null);
  const [search, setSearch] = useState<FeiniuDiscovery | 'looking' | 'failed'>('looking');
  const [searchTurn, setSearchTurn] = useState(0);
  const [user, setUser] = useState('');
  const [pw, setPw] = useState('');
  const [code, setCode] = useState('');
  const [gate, setGate] = useState(false);
  const [busy, setBusy] = useState(false);
  const [confirm, setConfirm] = useState(false);
  // 打开开关时还没连上：先展开连接表单，连上后服务器自己把开关记成开。
  const [connecting, setConnecting] = useState(false);
  // 开关的乐观值：点下去立刻动，服务器回话后以服务器为准。
  const [flip, setFlip] = useState<boolean | null>(null);
  const [error, setError] = useState<string | null>(null);
  const found = typeof search === 'object' ? search : null;
  const servers = found?.servers ?? [];
  const httpBase = found?.http_base;
  const base = address ?? (info?.feiniu.base || (servers.length === 1 ? servers[0].base : ''));
  const target = base.trim();

  const load = useCallback(async () => {
    try {
      const [f, l] = await Promise.all([api.feiniu(), api.library()]);
      setInfo(f);
      setLib({ ...l.library, every_minutes: l.every_minutes });
    } catch (e) {
      setError((e as ApiError).message);
    }
  }, []);
  const running = lib?.running ?? false;
  useEffect(() => {
    load();
    const t = setInterval(() => { if (!document.hidden) load(); }, running ? 1200 : 15000);
    return () => clearInterval(t);
  }, [load, running]);
  useEffect(() => {
    addEventListener(SOURCES_CHANGED, load);
    return () => removeEventListener(SOURCES_CHANGED, load);
  }, [load]);

  const act = async (f: () => Promise<unknown>) => {
    setBusy(true);
    setError(null);
    try {
      await f();
      await load();
      return true;
    } catch (e) {
      setError((e as ApiError).message);
      if ((e as ApiError).code === 'feiniu_gate') setGate(true);
      return false;
    } finally {
      setBusy(false);
    }
  };
  const submit = async (e: FormEvent) => {
    e.preventDefault();
    if (!target || busy) return;
    if (await act(() => api.linkFeiniu(target, user.trim(), pw, code.trim()))) {
      closeForm();
      sourcesChanged();
    }
  };

  const closeForm = () => {
    setEditing(false);
    setConnecting(false);
    setAddress(null);
    setPw('');
    setCode('');
    setGate(false);
    setError(null);
    setSearch('looking');
  };
  const chooseAddress = (next: string) => {
    if (next === base) return;
    setAddress(next);
    setGate(false);
    setCode('');
    setError(null);
  };

  const wantsForm = !!info && (editing || connecting || info.feiniu.expired);
  useEffect(() => {
    if (!wantsForm) return;
    const controller = new AbortController();
    setSearch('looking');
    api.discoverFeiniu(controller.signal).then(
      (result) => { if (!controller.signal.aborted) setSearch(result); },
      () => { if (!controller.signal.aborted) setSearch('failed'); },
    );
    return () => controller.abort();
  }, [wantsForm, searchTurn]);

  const every = async (h: number) => {
    setLib((x) => x && { ...x, every_minutes: h });
    try { await api.setEvery(h); } catch (e) { setError((e as ApiError).message); }
  };
  const serving = !!info?.use?.feiniu;
  const light: Light | null = !info ? null : info.feiniu.expired ? 'bad' : serving ? 'ok' : 'off';
  useEffect(() => { if (light) onLight(light); }, [light, onLight]);

  if (!info || !lib) return <Setting id="feiniu" icon={<SourceIcon name="feiniu" />} title="飞牛音乐">{error ? <Notice tone="error" title={error} /> : <span className="spinner" />}</Setting>;
  const f = info.feiniu;
  const on = flip ?? (serving || connecting);
  const savedCode = f.code && target === f.base;
  const asksCode = gate || savedCode || !!code || servers.some((s) => s.gate && s.base === target);
  const searchMessage = search === 'looking' ? '正在查找飞牛音乐，也可以直接填地址。'
    : search === 'failed' ? '自动查找失败，可以直接填地址连接。'
    : httpBase ? '发现了局域网 HTTP 地址。确认网络可信后，可以用它连接。'
    : found?.reason === 'unavailable' ? '有地址响应了，但音乐接口暂时不可用。请确认飞牛音乐已启动。'
    : found?.reason === 'unexpected' ? '收到的响应无法确认是飞牛音乐。请核对飞牛系统的地址和端口。'
    : found?.relay ? '通过中转也没找到飞牛音乐。可以试试填写 NAS 的局域网地址。'
    : '未自动找到飞牛音乐。确认应用已启动后，可以填写 NAS 的地址。';
  const n = (v: number) => v.toLocaleString('zh-CN');
  const last = reportOf(lib.last, 'feiniu');
  // 不止一个来源开着时，这张卡只数飞牛自己读进来的歌（几处都有的歌合并前的数）。
  const many = (info.use?.order.length ?? 0) > 1;
  const own = many ? songsIn(last) : lib.tracks;
  const seen = many ? songsIn(reportOf(lib.progress, 'feiniu')) : lib.seen;
  const toggle = async (next: boolean) => {
    setError(null);
    if (next && !f.linked) { setConnecting(true); return; } // 还没连：先连，连上就是开
    if (!next && connecting && !f.linked) { closeForm(); return; }
    setFlip(next);
    setBusy(true);
    try {
      await api.setLibrarySource('feiniu', next);
      setConnecting(false);
      await load();
      sourcesChanged();
    } catch (e) {
      setError((e as ApiError).message);
    } finally {
      setFlip(null);
      setBusy(false);
    }
  };
  const state = connecting && !f.linked ? '连上后打开'
    : !f.linked ? '未连接'
    : f.expired ? '登录已失效'
    : !serving ? '已关，账号还连着'
    : running ? '正在同步'
    : `${n(own)} 首`;
  const says = connecting && !f.linked ? '选一台飞牛或填写地址，再用飞牛音乐里的账号登录'
    : f.linked ? <>{f.server || '飞牛'} · {f.user}{!serving && '。关着时曲库不从这里读，再打开不用重新登录'}</>
    : '打开后它的歌、封面、歌词、收藏和歌单都进曲库；可以和别的曲库一起开';

  return (
    <Setting id="feiniu" icon={<SourceIcon name="feiniu" />} title="飞牛音乐" light={light ?? 'off'} state={state} says={says}
      toggle={{ on, onToggle: toggle, busy, label: on ? '关掉飞牛音乐' : '用飞牛音乐当曲库', expand: wantsForm || confirm, canExpand: f.linked }}
      actions={f.linked && !wantsForm ? <>{serving && <button className="btn" disabled={running || busy} onClick={() => act(api.scanLibrary)}>{running ? <><span className="spinner spinner-tiny" />正在同步</> : '立即同步'}</button>}<button className="btn btn-quiet" onClick={() => { setConfirm(false); setEditing(true); }}>换个用户</button><button className="btn btn-quiet" disabled={busy} onClick={() => setConfirm((v) => !v)}>断开</button></> : undefined}>
        {f.expired && <Notice tone="error" title="飞牛音乐的登录已失效"><p>重新登录后继续使用，曲库不用重建。</p></Notice>}
        {confirm && !wantsForm && (
          <div className="confirm">
            <p>会删掉保存的登录，曲库里只来自飞牛的歌下次同步时清掉。飞牛里的内容不受影响。</p>
            <div className="card-actions"><button className="btn btn-danger" disabled={busy} onClick={async () => { if (await act(api.unlinkFeiniu)) { setConfirm(false); sourcesChanged(); } }}>{busy ? '正在断开…' : '确认断开'}</button><button className="btn btn-quiet" disabled={busy} onClick={() => setConfirm(false)}>取消</button></div>
          </div>
        )}
        {f.linked && serving && !wantsForm && (
          <>
            <dl className="tally">
              <div><dd className="num">{n(running ? seen : own)}</dd><dt>{running ? '首已读' : '首歌'}</dt></div>
              <div><dd className="num">{n(lib.artists)}</dd><dt>位歌手</dt></div>
              {!running && last?.finished_ms ? <div><dd className="num">{clock(last.finished_ms).slice(0, 5)}</dd><dt>{day(last.finished_ms)}同步</dt></div> : null}
              {!running && last?.skipped ? <div><dd className="num">{n(last.skipped)}</dd><dt>首音箱放不了</dt></div> : null}
            </dl>
            {(last?.roots.length ?? 0) > 1 && <div className="shares" aria-label="目录">{last!.roots.map((x) => <span key={x.name} style={{ flexGrow: x.tracks }}><b>{x.name || '根目录'}</b><small className="num">{n(x.tracks)}</small></span>)}</div>}
            <div className="kept"><div><b>自动同步</b><small>飞牛里新加的歌、收藏和歌单隔多久读一次，没变化时几乎不费资源</small></div>
              <Pick label="自动同步" value={lib.every_minutes ?? 360} choices={[5, 15, 30, 60, 180, 360, 720, 1440].map((m) => ({ value: m, label: m < 60 ? `每 ${m} 分钟` : `每 ${m / 60} 小时` })).concat({ value: 0, label: '关' })} onPick={every} /></div>
            {!running && last?.skipped_by && <Skipped by={last.skipped_by} some={last.skipped_some} />}
            {last?.error && <p className="field-error">{last.error}</p>}
            <dl className="kv">
              <div><dt>地址</dt><dd className="mono">{f.base}</dd></div>
              {f.version && <div><dt>版本</dt><dd className="num">{f.version}</dd></div>}
              {f.linked_at && <div><dt>连接</dt><dd>{timeAgo(f.linked_at)}</dd></div>}
            </dl>
          </>
        )}
        {f.linked && !serving && !wantsForm && f.base && (
          <dl className="kv">
            <div><dt>地址</dt><dd className="mono">{f.base}</dd></div>
          </dl>
        )}
        {wantsForm && (
          <form className="form" onSubmit={submit}>
            <div className="finder">
              {servers.length > 0 ? (
                <ul aria-label="找到的飞牛音乐">{servers.map((s) => (
                  <li key={s.base}><button type="button" disabled={busy} aria-pressed={target === s.base} onClick={() => chooseAddress(s.base)}><b>{s.name || '飞牛音乐'}</b><span>{s.gate ? '需要访问码' : s.version}</span><small>{s.base}</small></button></li>
                ))}</ul>
              ) : <p role="status">{search === 'looking' && <span className="radar" aria-hidden="true" />}{searchMessage}</p>}
              {search !== 'looking' && <span className="finder-act"><button type="button" className="link" disabled={busy} onClick={() => setSearchTurn((turn) => turn + 1)}>重新查找</button>
                {httpBase && target !== httpBase ? <button type="button" className="link" disabled={busy} onClick={() => chooseAddress(httpBase)}>填入局域网 HTTP 地址</button>
                  : !target && info.suggested && <button type="button" className="link" disabled={busy} onClick={() => chooseAddress(info.suggested)}>填入建议地址</button>}</span>}
            </div>
            <label className="field"><span>飞牛地址</span><input value={base} onChange={(e) => chooseAddress(e.target.value)} placeholder="https://192.168.1.10:8443" inputMode="url" autoCapitalize="off" spellCheck={false} aria-describedby="feiniu-address-hint" disabled={busy} required /></label>
            <p id="feiniu-address-hint" className="hint">{/^http:\/\//i.test(target) ? '如果飞牛没有跳转到 HTTPS，登录凭据和会话会通过未加密的连接传输。请只在可信局域网使用。' : '粘贴打开飞牛音乐的完整地址。使用 HTTP 80 端口时，可填 http://192.168.1.10:80。'}</p>
            <label className="field"><span>用户名</span><input value={user} onChange={(e) => setUser(e.target.value)} autoComplete="off" autoCapitalize="off" spellCheck={false} required /></label>
            <label className="field"><span>密码</span><input type="password" value={pw} onChange={(e) => setPw(e.target.value)} autoComplete="off" required /></label>
            {asksCode
              ? <label className="field"><span>访问码</span><input type="password" value={code} onChange={(e) => setCode(e.target.value)} autoComplete="off" placeholder={savedCode ? '没改过就留空' : '飞牛设置的访问码'} /></label>
              : <p className="hint"><button type="button" className="link" disabled={busy} onClick={() => setGate(true)}>填写访问码</button></p>}
            <div className="card-actions"><button className="btn btn-primary" disabled={busy || !target || !user.trim() || !pw}>{busy ? <><span className="spinner spinner-tiny" />正在连接</> : '连接'}</button>{(editing || connecting) && <button type="button" className="btn btn-quiet" disabled={busy} onClick={closeForm}>取消</button>}</div>
            <p className="hint">密码只用于登录，不保存。{asksCode && '访问码存在这台飞牛上，通行过期后自动再验。'}平时用飞牛账号授权登录的用户，要先在飞牛音乐里设过密码。</p>
          </form>
        )}
        {error && <p className="field-error" role="alert">{error}</p>}
    </Setting>
  );
}

const skipWhy: Record<string, string> = {
  cue: 'CUE 分轨：整轨文件配 cue 切出来的歌，音箱只能从头放整个文件。拆成一首一个文件后再同步',
  format: '格式不支持：只收 mp3、flac、m4a、aac、ogg、wav',
  dts: 'DTS 编码：音箱放不出声',
};
const broken = (who: string) => `${who}没给出这首歌的文件和歌名，在${who}里重新扫描一次再同步`;

/** Why songs of a server were left out, with a few of each. */
export function Skipped({ by, some, who = '飞牛' }: { by: Record<string, number>; some?: Record<string, string[]>; who?: string }) {
  return (
    <ul className="skipped">
      {Object.entries(by).map(([why, count]) => (
        <li key={why}><b className="num">{count} 首</b>{why === 'broken' ? broken(who) : skipWhy[why] ?? why}{some?.[why]?.length ? <small>例如 {some[why].join('、')}</small> : null}</li>
      ))}
    </ul>
  );
}
