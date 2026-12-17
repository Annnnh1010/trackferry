import { useCallback, useEffect, useState } from 'react';
import { api, ApiError, reportOf, songsIn, type LibraryKind, type LibrarySources, type LibraryStatus } from '../api';
import { SOURCES_CHANGED, sourcesChanged } from './Feiniu';
import { Setting, type Light } from './Setting';
import { ServerLogo, SourceIcon } from './SourceIcon';
import './servers.css';

type Source = LibraryKind | 'files';

/**
 * 开着不止一个曲库来源时的先后：同一首歌几处都有，曲库里只显示一份，用排在前面的那份放；
 * 它连不上就换下一份。只开一个时这张卡只说明，不用排。
 */
export function LibraryOrderCard({ onLight }: { onLight: (l: Light) => void }) {
  const [use, setUse] = useState<LibrarySources | null>(null);
  const [lib, setLib] = useState<LibraryStatus | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const load = useCallback(async () => {
    try {
      const l = await api.library();
      setUse(l.use ?? null);
      setLib(l.library);
    } catch (e) {
      setError((e as ApiError).message);
    }
  }, []);
  useEffect(() => { load(); }, [load]);
  useEffect(() => {
    addEventListener(SOURCES_CHANGED, load);
    return () => removeEventListener(SOURCES_CHANGED, load);
  }, [load]);
  const order = use?.order ?? [];
  const light: Light | null = !use ? null : order.length > 1 ? 'ok' : 'off';
  useEffect(() => { if (light) onLight(light); }, [light, onLight]);

  const icon = <SourceIcon name="library" />;
  if (!use || !lib) return <Setting id="order" icon={icon} title="来源顺序">{error ? <p className="field-error">{error}</p> : <span className="spinner" />}</Setting>;

  const nameOf = (k: Source) => k === 'files' ? '音乐文件夹' : use.servers.find((s) => s.kind === k)?.name ?? k;
  const n = (v: number) => v.toLocaleString('zh-CN');
  const own = (k: Source) => songsIn(reportOf(lib.last, k));
  const sum = order.reduce((a, k) => a + own(k), 0);
  const merged = order.length > 1 && !lib.running && sum > lib.tracks ? sum - lib.tracks : 0;
  const move = async (i: number, d: -1 | 1) => {
    const next = [...order];
    [next[i], next[i + d]] = [next[i + d], next[i]];
    setError(null);
    setBusy(true);
    setUse({ ...use, order: next });
    try {
      const r = await api.setLibraryOrder(next);
      setUse(r.sources);
      sourcesChanged();
    } catch (e) {
      setError((e as ApiError).message);
      load();
    } finally {
      setBusy(false);
    }
  };

  const state = order.length === 0 ? '没有开着的来源' : order.length === 1 ? `只开了${nameOf(order[0])}` : `${order.length} 个来源`;
  const says = order.length > 1
    ? `同一首歌几处都有时只显示一份，放排在前面的；它连不上就换下一份${merged ? `。现在合并了 ${n(merged)} 首重复的` : ''}`
    : '上面的曲库可以同时开。开了不止一个，就在这里排先后';

  return (
    <Setting id="order" icon={icon} title="来源顺序" light={light ?? 'off'} state={state} says={says}>
      {order.length > 1 ? (
        <>
          <ol className="lib-order">
            {order.map((k, i) => (
              <li key={k}>
                <span className="lib-order-n num">{i + 1}</span>
                {k === 'files' ? <SourceIcon name="folder" /> : k === 'feiniu' ? <SourceIcon name="feiniu" /> : <ServerLogo brand={k} />}
                <b>{nameOf(k)}</b>
                <small className="num">{lib.last ? `${n(own(k))} 首` : ''}</small>
                <span className="lib-order-move">
                  <button type="button" className="btn btn-quiet btn-small" disabled={busy || i === 0} aria-label={`把${nameOf(k)}往前挪`} onClick={() => move(i, -1)}>↑</button>
                  <button type="button" className="btn btn-quiet btn-small" disabled={busy || i === order.length - 1} aria-label={`把${nameOf(k)}往后挪`} onClick={() => move(i, 1)}>↓</button>
                </span>
              </li>
            ))}
          </ol>
          <dl className="kv">
            <div><dt>判断重复</dt><dd>歌名、歌手相同，时长相差 3 秒以内；同一个来源里的两份不算重复</dd></div>
            <div><dt>收藏</dt><dd>{use.servers.some((s) => s.on) ? '点收藏，每个有这首歌的服务器都会记上；文件夹里的歌记在这台 NAS 上' : '记在这台 NAS 上'}</dd></div>
            <div><dt>歌单</dt><dd>收藏和歌单存在服务器上时，各服务器的歌单都列出来；往歌单里加歌，加的是那个服务器上的那份</dd></div>
          </dl>
        </>
      ) : null}
      {error && <p className="field-error" role="alert">{error}</p>}
    </Setting>
  );
}
