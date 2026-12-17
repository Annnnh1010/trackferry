import { useEffect, useMemo, useState, type CSSProperties } from 'react';
import { api, ApiError, type ChartPlatform, type ChartView, type Collection, type Device, type ListEntry, type ListInfo, type ListSummary, type Track } from '../api';
import { EntryMenu } from '../components/EntryMenu';
import { Cover } from '../components/Cover';
import { More, useGrow } from '../components/More';
import { Notice } from '../components/Notice';
import { Play, usePlayOn } from '../components/Play';
import { length, singer, singers } from '../copy';
import { Singers } from '../components/Singers';
import { SourceIcon } from '../components/SourceIcon';
import { href, type Place } from '../nav';
import { songPicture, useBackdrop } from '../stage/Stage';
import { lookFor } from './Search';
import { sourceDisplayName, sourceTooltip } from '../route';
import { useFit } from '../fit';
import { localPlayer } from '../experience';

type Nav = (p: Place, from?: Element | null) => void;
type Detail = { list: ListInfo; entries: ListEntry[]; tracks: Track[]; summary: ListSummary };
type Show = 'all' | 'library';

const LAST = 'trackferry.charts';

function ago(ms?: number) {
  if (!ms) return '';
  const m = Math.round((Date.now() - ms) / 60000);
  return m < 1 ? '刚刚' : m < 60 ? `${m} 分钟前` : `${Math.round(m / 60)} 小时前`;
}

/** Where to start: the address, else where one was last, else 网易云热歌榜. */
function start(at?: string): [string, string] {
  let [p, k] = (at ?? '').split('/');
  if (!p) try { [p, k] = (localStorage.getItem(LAST) ?? '').split('/'); } catch { /* none kept */ }
  return [p || 'netease', k || ''];
}

const coverOf = (e: ListEntry) => e.track?.cover ?? e.cover;
const two = (n: number) => String(n).padStart(2, '0');
const search = (e: ListEntry, navigate: Nav) => { lookFor(`${e.title} ${e.artist}`.trim()); navigate({ page: 'search' }); };

/** The big button of the song in focus: the chart from it, or a search for one no platform has. */
function Act({ e, from, devices, navigate }: { e: ListEntry; from: Collection; devices: Device[]; navigate: Nav }) {
  if (e.state !== 'missing') return <Play what={{ collection: from, ref: e.ref }} title={e.title} devices={devices} />;
  return (
    <button type="button" className="play-btn bd-find" aria-label={`去搜${e.title}`} title="去搜一下" onClick={() => search(e, navigate)}>
      <svg viewBox="0 0 20 20" width="15" height="15" aria-hidden="true"><circle cx="8.5" cy="8.5" r="6" fill="none" stroke="currentColor" strokeWidth="2" /><path d="M13 13l5 5" stroke="currentColor" strokeWidth="2" strokeLinecap="round" /></svg>
    </button>
  );
}

function Who({ e, navigate }: { e: ListEntry; navigate: Nav }) {
  if (!singer(e.artist) || !e.track) return <span className="bd-who">{singers(e.artist).join(' / ') || '没有歌手信息'}{e.why && <em className="why"> · {e.why}，放的时候跳过</em>}</span>;
  return <Singers className="bd-who" name={e.artist} to={(a) => href({ page: 'library', kind: 'artist', id: a })} go={(a) => navigate({ page: 'library', kind: 'artist', id: a })} />;
}

const Title = ({ e }: { e: ListEntry }) => <b className="bd-title">{e.title}</b>;

/** A song of the chart: a tap plays the chart from it; one no platform has goes to a search. */
function Row({ e, rank, from, devices, navigate, onLook, onPlay, busy, failed }: { e: ListEntry; rank: number; from: Collection; devices: Device[]; navigate: Nav; onLook: () => void; onPlay: () => void; busy: boolean; failed: boolean }) {
  // 平台上的歌写出它来自哪个平台、经哪台服务器；只知道歌名的放的时候再找
  const src = e.state === 'online' && !e.by_name && e.source ? { source: e.source, origin: e.origin, key: e.key } : null;
  const state = failed || e.why ? 'failed' : e.state;
  const tap = (x: React.MouseEvent) => {
    if ((x.target as Element).closest('a, button')) return;
    if (e.state === 'missing') search(e, navigate); else onPlay();
  };
  return (
    <li className={`bd-row is-${state} ${busy ? 'is-busy' : ''} ${rank <= 3 ? `bd-top bd-top${rank}` : ''}`} style={{ '--d': `${Math.min(rank, 14) * 35}ms` } as CSSProperties} onMouseEnter={onLook} onClick={tap}>
      <span className="bd-rank num">{busy ? <span className="spinner spinner-tiny" /> : two(rank)}</span>
      <Cover cover={coverOf(e)} title={e.title} artist={e.artist} />
      <button type="button" className="bd-name" onClick={() => { onLook(); if (e.state === 'missing') search(e, navigate); else onPlay(); }} aria-label={`从《${e.title}》开始放`}><Title e={e} /><span className="bd-who">{singers(e.artist).join(' / ') || '没有歌手信息'}</span></button>
      <span className={`bd-state bd-st-${state}`} title={e.why || (src ? sourceTooltip(src.source, src.origin, src.key) : undefined)}>
        {state === 'library' ? '曲库' : state === 'failed' ? '放不了' : state === 'missing' ? '没找到' : src ? <span className="entry-src"><SourceIcon name={src.source} origin={src.origin} keyHint={src.key} /><span>{sourceDisplayName(src.source, src.origin, src.key)}</span></span> : ''}
      </span>
      <span className="num bd-len">{length(e.track?.duration_ms ?? e.duration_ms)}</span>
      <EntryMenu e={e} from={e.state === 'missing' ? null : { collection: from, ref: e.ref }} devices={devices} navigate={navigate} />
    </li>
  );
}

export function Charts({ at, devices, navigate }: { at?: string; devices: Device[]; navigate: Nav }) {
  const [first] = useState(() => start(at));
  const [ps, setPs] = useState<ChartPlatform[] | null>(null);
  const [plat, setPlat] = useState(first[0]);
  const [key, setKey] = useState(first[1]);
  const [views, setViews] = useState<Record<string, ChartView[]>>({});
  const [d, setD] = useState<Detail | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [show, setShow] = useState<Show>('all');
  const [look, setLook] = useState(0); // the row the pointer is on: its cover stands on the left
  const [busy, setBusy] = useState(false);
  const [said, setSaid] = useState<{ text: string; to?: Place } | null>(null);
  const { shown, grow } = useGrow();
  const player = usePlayOn(devices);
  const [pressed, setPressed] = useState('');
  const [failed, setFailed] = useState<Set<string>>(new Set());
  const [tries, setTry] = useState(0); // “再试一次”：同一张榜再读一遍

  useEffect(() => { api.charts().then((r) => setPs(r.platforms)).catch((e) => setError((e as ApiError).message)); }, [tries]);
  const p = ps?.find((x) => x.key === plat) ?? ps?.[0];
  const charts = p?.charts ?? [];
  const k = charts.some((c) => c.key === key) ? key : charts[0]?.key ?? '';
  const id = p && k ? `chart:${p.key}:${k}` : '';

  // How many of each chart the library has: read once per platform.
  useEffect(() => {
    if (!p || views[p.key]) return;
    api.chartsOf(p.key).then((r) => setViews((v) => ({ ...v, [p.key]: r.charts }))).catch(() => {});
  }, [p?.key]);

  useEffect(() => {
    if (!id) return;
    let live = true;
    setD(null); setError(null); setSaid(null); setShow('all'); setLook(0); setFailed(new Set());
    api.listDetail(id).then((r) => { if (live) setD(r); }).catch((e) => { if (live) setError((e as ApiError).message); });
    const there = `${p!.key}/${k}`;
    history.replaceState(null, '', href({ page: 'charts', id: there }));
    try { localStorage.setItem(LAST, there); } catch { /* not kept */ }
    return () => { live = false; };
  }, [id, tries]);

  const top = d?.entries[0];
  useBackdrop(top ? songPicture({ title: top.title, artist: top.artist, cover: coverOf(top) }) : undefined);

  const rows = useMemo(() => {
    const all = (d?.entries ?? []).map((e, i) => ({ e, rank: i + 1 }));
    return show === 'library' ? all.filter(({ e }) => e.state === 'library') : all;
  }, [d, show]);

  const save = async () => {
    if (!p || !k) return;
    setBusy(true); setSaid(null);
    try {
      const r = await api.chartSave(p.key, k);
      setSaid({ text: `存好了：歌单“${r.list.name}”，${r.added} 首`, to: { page: 'library', kind: 'playlist', id: r.list.guid } });
    } catch (e) { setSaid({ text: (e as ApiError).message }); } finally { setBusy(false); }
  };

  const title = charts.find((c) => c.key === k)?.title ?? '';
  const s = d?.summary;
  const counts = views[p?.key ?? ''];
  const f = d?.entries[look];
  const from: Collection = show === 'library' ? { source: 'playlist', id, only: 'library' } : { source: 'playlist', id };
  const dead = d ? d.entries.filter((e) => e.why).length : 0;
  const plays = s ? s.library + s.online : 0;
  const none = s ? s.total - plays : 0;
  const playFrom = async (e: ListEntry) => {
    if (player.busy) return;
    setPressed(e.ref);
    const ok = await player.go({ collection: from, ref: e.ref });
    setPressed('');
    if (!ok) setFailed((x) => new Set(x).add(e.ref));
  };

  const platsFit = useFit<HTMLElement>(), chartsFit = useFit<HTMLElement>();
  return (
    <article className="board">
      <header className="bd-head">
        {ps && (
          <nav ref={platsFit} className="bd-plats" aria-label="平台">
            {ps.map((x) => <button key={x.key} type="button" aria-pressed={x.key === p?.key} onClick={() => { setPlat(x.key); setKey(''); }}><SourceIcon name={x.key} /><span className="bd-plat-name">{x.name}</span></button>)}
          </nav>
        )}
        {charts.length > 0 && (
          <nav ref={chartsFit} className="bd-charts" aria-label="榜单">
            {charts.map((c) => {
              const v = counts?.find((x) => x.key === c.key);
              const mine = v && !v.error ? v.summary.library : 0;
              return (
                <button key={c.key} type="button" aria-pressed={c.key === k} onClick={() => setKey(c.key)}>
                  {c.title}{mine > 0 && <small className="num" title={`曲库有 ${mine} 首`}>{mine}</small>}
                </button>
              );
            })}
          </nav>
        )}
      </header>

      {error && (
        <div className="bd-fail" role="alert">
          <span className="bd-fail-icon" aria-hidden="true"><svg viewBox="0 0 24 24" width="26" height="26" fill="none" stroke="currentColor" strokeWidth="1.6" strokeLinecap="round" strokeLinejoin="round"><path d="M4 18h16M7 14l3-4 3 3 4-6" /><path d="M17 4l3 3M20 4l-3 3" /></svg></span>
          <b>{p ? `${p.name}的${title || '榜单'}这会儿没读出来` : '榜单这会儿没读出来'}</b>
          <small>{error}</small>
          <span className="bd-fail-acts">
            <button type="button" className="btn btn-small" onClick={() => setTry((n) => n + 1)}>再试一次</button>
            {ps && ps.length > 1 && <small>也可以先看看别的平台</small>}
          </span>
        </div>
      )}
      {!d && !error && <div className="bd-wait"><span className="spinner" /><small>正在读{p?.name ?? ''}{title}</small></div>}

      {d && s && (
        <div className="bd-sheet">
          <aside className="bd-side">
            {f && (
              <div className="bd-focus">
                <figure key={f.ref + look}>
                  <Cover cover={coverOf(f)} title={f.title} artist={f.artist} size={600} eager />
                  <span className="bd-focus-no num">{look + 1}</span>
                </figure>
                <div className="bd-focus-say">
                  <span className="bd-name"><Title e={f} /><Who e={f} navigate={navigate} /></span>
                  <Act e={f} from={from} devices={devices} navigate={navigate} />
                </div>
              </div>
            )}
            <dl className="bd-stats num">
              <div><dt>在榜</dt><dd>{s.total}</dd></div>
              <div className="bd-stat-mine"><dt>曲库有</dt><dd>{s.library}</dd></div>
              {s.online - s.by_name > 0 && <div title="平台上有，放的时候才知道能不能完整放；会员歌放不了会自动跳过"><dt>平台有</dt><dd>{s.online - s.by_name}</dd></div>}
              {s.by_name > 0 && <div title="只知道歌名，放的时候到开着的音源上找"><dt>按歌名找</dt><dd>{s.by_name}</dd></div>}
              {none > 0 && <div className="bd-stat-none"><dt>放不了</dt><dd>{none}</dd></div>}
            </dl>
            <div className="bd-acts">
              {plays > 0 && <Play what={{ collection: from }} title={show === 'library' ? `${title}里曲库有的歌` : title} devices={devices} label={show === 'library' ? `播放这 ${s.library} 首` : plays < s.total ? `播放 ${plays} 首` : `播放全榜 ${plays} 首`} ordered="按名次" />}
              <button type="button" className="btn btn-small btn-line" disabled={busy} onClick={save}>{busy ? '正在存…' : '存成歌单'}</button>
            </div>
            <p className="bd-when num">{p?.name} · {ago(d.list.synced_ms)}更新{!localPlayer() && s.library < s.total && <> · <a href={`/api/lists/${encodeURIComponent(id)}/missing.csv`} download>导出曲库没有的</a></>}</p>
            {p && !p.plays && <p className="bd-when">QQ 音乐的歌这里放不了：曲库没有的，按歌名到开着的平台上找。</p>}
            {dead > 0 && <p className="bd-when">{dead} 首刚试过放不了（多是会员歌，别家也没有），放的时候自动跳过，半天后再试；点一下去搜别的版本。</p>}
            {none - dead > 0 && <p className="bd-when">{none - dead} 首在开着的音源上都没找到，放的时候跳过；点一下去搜。</p>}
            {said && <Notice tone="info" title={said.text}>{said.to && <div className="notice-actions"><button className="btn btn-small" onClick={() => navigate(said.to!)}>去看看</button></div>}</Notice>}
          </aside>

          <section className="bd-main">
            <div className="bd-filter">
              {([['all', '全榜'], ['library', '只看曲库有的']] as [Show, string][]).map(([v, l]) => (
                <button key={v} type="button" aria-pressed={show === v} onClick={() => setShow(v)}>{l}</button>
              ))}
            </div>
            <ol key={id + show} className="bd-list">
              {rows.slice(0, shown).map(({ e, rank }) => <Row key={rank} e={e} rank={rank} from={from} devices={devices} navigate={navigate} onLook={() => setLook(rank - 1)} onPlay={() => playFrom(e)} busy={pressed === e.ref} failed={failed.has(e.ref)} />)}
            </ol>
            {shown < rows.length && <More onMore={grow} />}
            {player.toast}
            {!rows.length && <p className="muted bd-none">{show === 'library' ? '这张榜上的歌，曲库里一首都还没有。' : '没有。'}</p>}
          </section>
        </div>
      )}
    </article>
  );
}
