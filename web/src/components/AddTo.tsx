
import { useEffect, useRef, useState, type FormEvent } from 'react';
import { api, ApiError, type ListInfo, type PlaylistSource, type SongRef, type WriteTarget } from '../api';
import { acquireChanged } from './Acquire';
import { listsChanged } from './Heart';
import { Sheet } from './Sheet';
import { useToast } from './Toast';
import { WriteResults } from './WriteResults';
import { useServersSaid } from '../servers-said';
import { localPlayer } from '../experience';

const listIcon = <svg viewBox="0 0 20 20" width="20" height="20" aria-hidden="true"><path d="M2 5h11M2 10h11M2 15h7M15.5 11v7M12 14.5h7" fill="none" stroke="currentColor" strokeWidth="1.6" strokeLinecap="round" /></svg>;
const plusIcon = <svg viewBox="0 0 20 20" width="20" height="20" aria-hidden="true"><path d="M10 3.5v13M3.5 10h13" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" /></svg>;

/** Asks for a name and makes a playlist kept here; the name field opens focused. */
const local = { id: 'local', name: 'TrackFerry 本地', can_create: true };

export function NewList({ onMade, onCancel, sources = [local], initial = 'local', busyText = '正在新建' }: { onMade: (l: ListInfo) => Promise<void> | void; onCancel: () => void; sources?: PlaylistSource[]; initial?: string; busyText?: string }) {
  const [name, setName] = useState('');
  const [source, setSource] = useState(initial);
  const destinations = sources.filter((entry) => entry.can_create);
  const destination = destinations.find((entry) => entry.id === source) ?? local;
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const field = useRef<HTMLInputElement>(null);
  useEffect(() => { field.current?.focus(); }, []);
  const make = async (e: FormEvent) => {
    e.preventDefault();
    if (!name.trim() || busy) return;
    setBusy(true);
    setError(null);
    try {
      const l = await api.createList(name, destination.id);
      listsChanged();
      await onMade(l);
    } catch (x) {
      setError((x as ApiError).message);
      setBusy(false);
    }
  };
  return (
    <form className="new-list" onSubmit={make}>
      <label>歌单名称
        <input ref={field} value={name} maxLength={destination.id === 'feiniu' ? 32 : 40} onChange={(e) => { setName(e.target.value); setError(null); }} placeholder="输入歌单名称" aria-label="新歌单的名字" enterKeyHint="done" autoComplete="off" disabled={busy} />
      </label>
      {destinations.length > 1 ? <div>
        <span className="muted">保存到</span>
        <ListSourcePicker sources={destinations} value={destination.id} onChange={setSource} label="保存到" disabled={busy} />
      </div> : <p className="muted">保存在 {destination.name}。</p>}
      {error && <p className="field-error" role="alert">{error}</p>}
      <div className="new-list-actions">
        <button type="button" className="btn btn-small btn-quiet" disabled={busy} onClick={onCancel}>取消</button>
        <button type="submit" className="btn btn-small btn-primary" disabled={busy || !name.trim() || destination.id === 'feiniu' && [...name.trim()].length > 32}>{busy ? <><span className="spinner spinner-tiny" />{busyText}</> : '创建歌单'}</button>
      </div>
    </form>
  );
}

export function ListSourcePicker({ sources, value, onChange, label = '歌单来源', disabled = false }: { sources: PlaylistSource[]; value: string; onChange: (source: string) => void; label?: string; disabled?: boolean }) {
  if (sources.length < 2) return null;
  return <div className="kind-chips" role="group" aria-label={label}>
    {sources.map((source) => <button key={source.id} type="button" aria-pressed={value === source.id} disabled={disabled} onClick={() => onChange(source.id)}>{source.name}</button>)}
  </div>;
}

/** The playlists, to put a song in: one of the library or an online one. A new one can be made here. */
export function AddToSheet({ song, title, onClose, say }: { song: SongRef; title: string; onClose: () => void; say: ReturnType<typeof useToast>[1] }) {
  const said = useServersSaid();
  const [data, setData] = useState<Awaited<ReturnType<typeof api.playlists>> | null>(null);
  const [source, setSource] = useState('all');
  const [error, setError] = useState('');
  const [making, setMaking] = useState(false);
  const [busy, setBusy] = useState(false);
  const [canRemoteAcquire, setCanRemoteAcquire] = useState(false);
  const [report, setReport] = useState<{ name: string; targets: WriteTarget[] } | null>(null);
  const online = !song.track_id;
  useEffect(() => {
    let live = true;
    if (!online) {
      api.playlists('all').then((r) => { if (live) setData(r); }, (e: Error) => { if (live) setError(e.message); });
      return () => { live = false; };
    }
    Promise.all([
      localPlayer() ? Promise.resolve(null) : api.acquire().catch(() => null),
      api.playlists('all').catch(() => api.playlists('local')),
    ]).then(([acq, pl]) => {
      if (!live) return;
      const remoteOK = !!(acq?.status.ready && acq.settings.auto_playlist);
      setCanRemoteAcquire(remoteOK);
      if (remoteOK) {
        setData(pl);
      } else {
        setData({
          ...pl,
          playlists: pl.playlists.filter((p) => p.local),
          sources: (pl.sources ?? [local]).filter((s) => s.id === 'local'),
        });
      }
    }, (e: Error) => { if (live) setError(e.message); });
    return () => { live = false; };
  }, [online]);
  const put = async (name: string, ids: string[], previous?: WriteTarget[]) => {
    if (busy) return;
    setBusy(true);
    setError('');
    try {
      const r = localPlayer() ? { targets: await Promise.all(ids.map(async (id): Promise<WriteTarget> => {
        try {
          const response = await api.addToPlaylist(id, song.track_id ? { track_id: song.track_id } : { key: song.key! });
          return { id, name, status: response.queued ? 'queued' : response.changed ? 'changed' : 'unchanged' };
        } catch (err) { return { id, name, status: 'failed', message: (err as Error).message }; }
      })) } : await api.addToPlaylists(ids, song);
      const targets = [...(previous ?? []).filter((target) => !ids.includes(target.id)), ...r.targets];
      const changed = targets.filter((target) => target.status === 'changed').length;
      const queued = targets.filter((target) => target.status === 'queued').length;
      if (queued > 0) acquireChanged();
      if (targets.some((target) => target.status === 'failed' || target.status === 'skipped')) {
        setMaking(false);
        setReport({ name, targets });
        return;
      }
      onClose();
      if (changed) listsChanged();
      if (queued > 0 && changed > 0) {
        say({ tone: 'ok', text: `已加入本地歌单，正在转存，入库后同步到「${name}」` });
      } else if (queued > 0) {
        say({ tone: 'ok', text: `正在转存《${title}》到曲库，入库后自动加入「${name}」` });
      } else {
        say({ tone: 'ok', text: changed ? `已加入${targets.length > 1 ? `${targets.length} 张` : ''}「${name}」歌单` : `「${name}」里已经有这首歌` });
      }
    } catch (e) {
      setMaking(false);
      setError((e as Error).message);
    } finally {
      setBusy(false);
    }
  };
  const locations = data?.sources ?? [local];
  const selected = data?.playlists.filter((item) => !item.read_only && (source === 'all' || source === (item.local ? 'local' : item.guid.split('~')[0]))) ?? [];
  const groups = new Map<string, ListInfo[]>();
  for (const item of selected) {
    const key = item.name.trim().replace(/\s+/g, ' ').toLowerCase();
    groups.set(key, [...(groups.get(key) ?? []), item]);
  }
  const failed = report?.targets.filter((target) => target.status === 'failed').map((target) => target.id) ?? [];
  const close = () => { if (busy) return; if (report?.targets.some((t) => t.status === 'changed')) listsChanged(); onClose(); };
  return (
    <Sheet title={report ? `加入「${report.name}」的结果` : `把《${title}》加入`} onClose={close}>
      {error && <p className="field-error" role="alert">{error}</p>}
      {report ? <>
        <WriteResults targets={report.targets} />
        {failed.length > 0 && <div className="card-actions"><button type="button" className="btn btn-small" disabled={busy} onClick={() => put(report.name, failed, report.targets)}>重试失败的位置</button></div>}
      </> : <>
        {online && <p className="sheet-note">{canRemoteAcquire ? `选曲库服务器的歌单时，先经${said}转存再加入。` : '在线歌曲可加入 TrackFerry 本地歌单。'}</p>}
        {(!online || canRemoteAcquire) && locations.length > 1 && !making && <ListSourcePicker sources={[{ id: 'all', name: '全部歌单' }, ...locations]} value={source} onChange={setSource} disabled={busy} />}
        {(data?.unavailable?.length ?? 0) > 0 && <p className="sheet-note">{data!.unavailable!.map((entry) => entry.name).join('、')}的歌单暂时读不到。</p>}
        {!data && !error && <p className="center"><span className="spinner" /></p>}
        {making ? <NewList busyText="正在新建并加入" sources={online && !canRemoteAcquire ? [local] : locations} initial={source === 'all' ? 'local' : source} onCancel={() => setMaking(false)} onMade={(l) => put(l.name, [l.guid])} /> : data && <div className="picks">
          <button type="button" className="pick-new" disabled={busy} onClick={() => setMaking(true)}><i>{plusIcon}</i><span><b>{(online && !canRemoteAcquire) || locations.length < 2 ? '新建本地歌单' : '新建歌单'}</b><small>建好就把这首放进去</small></span></button>
          {[...groups.values()].flatMap((items) => {
            // 每张歌单单独一行，点哪张进哪张；几个曲库里有完全同名的，再多给一行「全都加」，要用户明确选。
            const rows = items.map((item) => <button key={item.guid} type="button" disabled={busy} onClick={() => put(item.name, [item.guid])}>
              <i>{listIcon}</i><span><b>{item.name}</b><small>{`${locations.length > 1 ? `${item.from || local.name} · ` : ''}${item.trackCount} 首`}</small></span>
            </button>);
            if (items.length > 1) rows.push(<button key={`all:${items[0].guid}`} type="button" className="pick-all" disabled={busy} onClick={() => put(items[0].name, items.map((item) => item.guid))}>
              <i>{listIcon}</i><span><b>{items[0].name}（全部 {items.length} 张）</b><small>{items.map((item) => item.from || local.name).join('、')}都加一份</small></span>
            </button>);
            return rows;
          })}
          {groups.size === 0 && source !== 'all' && source !== 'local' && <p className="sheet-note">这个曲库还没有歌单。</p>}
        </div>}
      </>}
    </Sheet>
  );
}

/** Puts a song into a playlist. */
export function AddTo({ song, title }: { song: SongRef; title: string }) {
  const [open, setOpen] = useState(false);
  const [toast, say] = useToast();
  return (
    <>
      <button type="button" className="heart" onClick={() => setOpen(true)} aria-haspopup="dialog" aria-label={`把${title}加入歌单`} title="加入歌单">
        <svg viewBox="0 0 20 20" width="19" height="19" aria-hidden="true"><path d="M2 4.5h13M2 10h9M2 15.5h7M15.5 10.5v8M11.5 14.5h8" fill="none" stroke="currentColor" strokeWidth="1.6" strokeLinecap="round" /></svg>
      </button>
      {open && <AddToSheet song={song} title={title} onClose={() => setOpen(false)} say={say} />}
      {toast}
    </>
  );
}
