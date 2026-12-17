import { useEffect, useState } from 'react';
import { api } from '../api';
import { day, clock, length } from '../copy';
import fish from '../assets/brand/fish.webp';
import { openPlayerSheet, resolveSourceAction } from '../experience';
import { clearRecent, here, hereSong, listHere, playHere, playbackSource, useHere, useRecent, useSleepUntil, useSource } from '../here';
import { upcoming } from '../listRules';
import type { Place } from '../nav';
import { Cover } from '../components/Cover';
import { useToast } from '../components/Toast';
import { lookFor, restoreSearch } from '../pages/Search';

type Navigate = { navigate: (place: Place) => void };
export const icon = (path: string) => <svg viewBox="0 0 24 24" width="22" height="22" aria-hidden="true" fill="none"
  stroke="currentColor" strokeWidth="1.7" strokeLinecap="round" strokeLinejoin="round"><path d={path} /></svg>;
const notes = icon('M4 6h10M4 11h8M4 16h5M19 4v12a3 3 0 1 1-3-3h3M19 4l3 1');
const clockIcon = icon('M12 7v5l4 2M4 9a8 8 0 1 1 0 6M4 4v5h5');

const shuffleIcon = icon('M3 6h3c5 0 6 12 11 12h4m-3-3 3 3-3 3M3 18h3c2 0 3-1 4-3m4-6c1-2 2-3 4-3h3m-3-3 3 3-3 3');
const sourceIcon = icon('M4 5v14M9 5v14M14 6l3-1 4 13-3 1z');
const albumIcon = icon('M12 3.5a8.5 8.5 0 1 1 0 17 8.5 8.5 0 0 1 0-17zM12 9.6a2.4 2.4 0 1 1 0 4.8 2.4 2.4 0 0 1 0-4.8z');
const artistIcon = icon('M12 12a4 4 0 1 0 0-8 4 4 0 0 0 0 8zM5 20a7 7 0 0 1 14 0');

export function SourceChip({ navigate }: Navigate) {
  const source = useSource();
  const current = hereSong(useHere());
  const [busy, setBusy] = useState(false);
  const [toast, say] = useToast();
  const action = resolveSourceAction(current, source);
  const label = action.kind === 'random' && busy ? '正在准备…' : action.label;
  const glyph = action.kind === 'random' ? shuffleIcon
    : action.kind === 'album' || (action.kind === 'search' && action.by === 'album') ? albumIcon
      : action.kind === 'artist' || (action.kind === 'search' && action.by === 'artist') ? artistIcon
        : sourceIcon;
  return <>
    <button type="button" className="chip chip-bare" data-spec="listen.home.source" title={label} aria-label={label} disabled={busy} onClick={async () => {
      if (action.kind === 'random') {
        setBusy(true);
        try { if (await listHere({ source: 'library_random' })) playbackSource(); }
        catch (err) { say({ tone: 'bad', text: (err as Error).message }); }
        finally { setBusy(false); }
        return;
      }
      if (action.kind === 'search') {
        lookFor(action.query);
        navigate({ page: 'search' });
        return;
      }
      if (action.kind === 'source' && action.restoreSearch && source) restoreSearch(source);
      navigate(action.place);
    }}>{glyph}<b>{label}</b></button>
    {toast}
  </>;
}

export function TimerButton() {
  const until = useSleepUntil();
  return <button type="button" data-spec="listen.home.timer" aria-label="睡眠定时" title="睡眠定时" aria-pressed={!!until}
    className={`foot-btn${until ? ' on' : ''}`} onClick={() => openPlayerSheet('timer')}>
    {icon('M20.5 14.8A9 9 0 0 1 9.2 3.5a9 9 0 1 0 11.3 11.3ZM15 5h5l-5 5h5')}
  </button>;
}

export function HistoryButton({ search = false }: { search?: boolean }) {
  return <button type="button" data-spec={search ? 'listen.search.history' : 'listen.home.history'} aria-label="最近播放" title="最近播放"
    className={search ? 'chip glass' : 'foot-btn'} onClick={() => openPlayerSheet('history')}>{clockIcon}{search && <b>最近播放</b>}</button>;
}

export function QueueButton({ bar = false }: { bar?: boolean }) {
  const current = hereSong(useHere());
  if (!current) return null;
  return <button type="button" data-spec={bar ? 'listen.bar.queue' : undefined} className={bar ? 'nowbar-btn nowbar-switch' : 'chip glass'}
    aria-label="播放列表" onClick={() => openPlayerSheet('queue')}>{notes}{!bar && <b>播放列表</b>}</button>;
}

export function RandomButton({ idle = false }: { idle?: boolean }) {
  const [count, setCount] = useState<number>();
  const [busy, setBusy] = useState(false);
  const [toast, say] = useToast();
  useEffect(() => {
    if (!idle) return;
    let live = true;
    const read = () => api.library().then(({ library }) => { if (live) setCount(library.running && !library.tracks ? undefined : library.tracks); })
      .catch(() => { if (live) setCount(0); });
    void read();
    const refresh = setInterval(() => { if (live && !document.hidden && !count) void read(); }, 15000);
    return () => { live = false; clearInterval(refresh); };
  }, [idle, count === undefined]);
  if (idle && !count) return <span className="muted">{count === 0 ? '曲库里还没有歌' : '正在读取曲库'}</span>;
  return <>
    <button className={idle ? 'link' : 'chip glass'} aria-label={busy ? '正在准备…' : '随机播放'} data-spec={idle ? undefined : 'listen.library.random'} disabled={busy} onClick={async () => {
      setBusy(true);
      try { if (await listHere({ source: 'library_random' })) playbackSource(); }
      catch (err) { say({ tone: 'bad', text: (err as Error).message }); }
      finally { setBusy(false); }
    }}>{!idle && icon('M3 6h3c5 0 6 12 11 12h4m-3-3 3 3-3 3M3 18h3c2 0 3-1 4-3m4-6c1-2 2-3 4-3h3m-3-3 3 3-3 3')}<b>{busy ? '正在准备…' : '随机播放'}</b></button>
    {toast}
  </>;
}

function EmptyList({ library, history = false }: { library: () => void; history?: boolean }) {
  return <div className="listen-empty" data-spec={history ? 'listen.history.empty' : undefined}>
    <img src={fish} alt="" draggable={false} />
    <b>{history ? '还没有播放记录' : '接下来想听什么？'}</b>
    <p>{history ? '在这台设备上听过的歌会留在这里' : '从曲库选一首，加入播放列表'}</p>
    <button type="button" className="chip glass" onClick={library}>去曲库选歌{icon('M9 5l7 7-7 7')}</button>
  </div>;
}

export function Recent({ navigate, close, preview = false }: Navigate & { close: () => void; preview?: boolean }) {
  const recent = useRecent();
  const player = useHere();
  const current = hereSong(player);
  const [confirm, setConfirm] = useState(false);
  const entries = preview ? recent.slice(0, 5) : recent;
  if (!entries.length) return preview ? null : <EmptyList history library={() => { close(); navigate({ page: 'library' }); }} />;
  const active = entries.findIndex(({ song }) => song.key === current?.key);
  return <section className={`listen-recent${preview ? ' preview' : ''}`}>
    {preview && <header className="search-head"><h2>最近播放</h2>
      <button type="button" className="shelf-more" onClick={() => openPlayerSheet('history')}>查看全部</button></header>}
    {entries.map(({ song, time }, index) => <div key={`${time}-${song.key}`}>
      {!preview && (!index || day(time) !== day(entries[index - 1].time)) &&
        <header className="listen-day"><h3>{day(time)}</h3>
          {!index && (confirm ? <div>
            <button onClick={() => setConfirm(false)}>取消</button>
            <button className="remove" onClick={() => { clearRecent(); setConfirm(false); }}>确认清空</button>
          </div> : <button onClick={() => setConfirm(true)}>清空记录</button>)}
        </header>}
      <button type="button" className="listen-track" data-spec={!index ? 'listen.history.first' : undefined}
        aria-current={active === index || undefined} aria-label={`播放${song.title}，${song.artist}`} onClick={() => {
          playHere({ ...song, automatic: false });
          playbackSource();
          close();
        }}>
        <Cover cover={song.cover} title={song.title} artist={song.artist} />
        <span><b>{song.title}</b><small>{[song.artist, song.album].filter(Boolean).join(' · ') || length(song.duration_ms)}</small></span>
        {active === index && player.on && <em className="eq" aria-hidden="true"><u /><u /><u /></em>}
        <time className="num" dateTime={new Date(time).toISOString()}>{clock(time).slice(0, 5)}</time>
      </button>
    </div>)}
  </section>;
}

export function DesktopList({ navigate }: Navigate) {
  const [history, setHistory] = useState(false);
  const player = useHere();
  const entries = upcoming(player.songs.length, player.i, player.mode).slice(0, 12);
  const [query, setQuery] = useState('');
  return <section className="log">
    <div className="log-bar"><div role="group" aria-label="播放记录">{['接下来', '最近播放'].map((text, index) =>
      <button key={text} aria-pressed={history === !!index} onClick={() => setHistory(!!index)}>{text}</button>)}</div></div>
    {history ? <Recent navigate={navigate} close={() => setHistory(false)} /> : <div className="listen-recent">
      {entries.map((index) => {
        const song = player.songs[index];
        return <button className="listen-track" key={song.key} onClick={() => here.jump(song.key)}>
          <Cover cover={song.cover} title={song.title} artist={song.artist} /><span><b>{song.title}</b><small>{song.artist}</small></span>
          <time className="num">{length(song.duration_ms)}</time>
        </button>;
      })}
      {!entries.length && <EmptyList library={() => navigate({ page: 'library' })} />}
    </div>}
    <form className="ask" onSubmit={(event) => { event.preventDefault(); lookFor(query.trim()); navigate({ page: 'search' }); }}>
      <input aria-label="搜索音乐" placeholder="歌名、歌手、专辑" value={query} onChange={(event) => setQuery(event.target.value)} />
      <button aria-label="搜索">{icon('M17 17l4 4M18 10a8 8 0 1 1-16 0 8 8 0 1 1 16 0')}</button>
    </form>
  </section>;
}
