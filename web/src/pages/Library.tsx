import { lookFor } from './Search';
import { useEffect, useRef, useState, type CSSProperties } from 'react';
import { createPortal } from 'react-dom';
import { api, ApiError, shelfList, type ShelfPage, type Album, type Artist, type CatalogPage, type Collection, type Device, type FeiniuInfo, type LibraryStatus, type ListEntry, type ListInfo, type ListSummary, type Missing, type NeteaseMineList, type Playlist, type PlaylistListening, type PlaylistSource, type Shelf, type Track, type UserRecord } from '../api';
import { useSession } from '../session';
import { useOnNow } from '../onNow';
import { Cover } from '../components/Cover';
import { AcquireQueue, acquireChanged, downloadIcon, useAcquire } from '../components/Acquire';
import { EditableListCover, ListCover } from '../components/ListCover';
import { ListSourcePicker, NewList } from '../components/AddTo';
import { Heart, listsChanged, useListsChanged } from '../components/Heart';
import { More, useGrow } from '../components/More';
import { Notice } from '../components/Notice';
import { Play, PlaybackTarget, usePlayOn } from '../components/Play';
import { EntryMenu } from '../components/EntryMenu';
import { TrackMenu } from '../components/TrackMenu';
import { Sheet } from '../components/Sheet';
import { Pick } from '../components/Pick';
import { SourceIcon } from '../components/SourceIcon';
import { useToast } from '../components/Toast';
import type { ListPlayback } from '../playback';
import { day, length } from '../copy';
import { Singers } from '../components/Singers';
import { catalogSort, href, type CatalogKind, type CatalogSort, type Place } from '../nav';
import { songPicture, useBackdrop } from '../stage/Stage';
import './library-catalog.css';
import { sourceDisplayName, sourceTooltip } from '../route';
import { useServersSaid } from '../servers-said';
import { localPlayer } from '../experience';
import { QueueButton, RandomButton } from '../local-player/PlayerTools';

type Nav = (p: Place, from?: Element | null) => void;

export function Library({ place, devices, navigate }: { place: Place; devices: Device[]; navigate: Nav }) {
  if (place.kind === 'missing' && !localPlayer()) return <MissingPage navigate={navigate} />;
  const props = { devices, navigate };
  if (place.kind === 'artists' || place.kind === 'albums' || place.kind === 'tracks') return <Catalog kind={place.kind} place={place} {...props} />;
  return <>
    {(!localPlayer() || place.kind) && <div className="library-output">{localPlayer() ? <QueueButton /> : <PlaybackTarget devices={devices} />}</div>}
    {place.kind === 'album' ? <AlbumPage key={place.id} id={place.id!} {...props} />
      : place.kind === 'artist' ? <ArtistPage key={place.id} name={place.id!} {...props} />
      : place.kind === 'favorites' ? <FavoritesPage {...props} />
      : place.kind === 'playlist' ? (fixed(place.id!) ? <FixedListPage key={place.id} id={place.id!} {...props} /> : <PlaylistPage key={place.id} guid={place.id!} {...props} />)
      : place.kind === 'playlists' ? <PlaylistsPage {...props} />
      : <Front {...props} />}
  </>;
}

// Coming back from an album or a singer should find the same page; a new visit gets a new draw, if the last is some minutes old.
let keptShelf: Shelf | null = null;
let keepNext = false;
// What was last known shows at once while it is asked for again.
let keptLib: LibraryStatus | null = null, keptFn: FeiniuInfo | null = null, keptAt = 0;
const DRAW = 10 * 60_000;
const keptAlbums = new Map<string, Album>();
const keep = (as: Album[] | null | undefined) => as?.forEach((a) => keptAlbums.set(a.id, a));

function open(a: Album, e: React.MouseEvent, navigate: Nav) {
  keptAlbums.set(a.id, a);
  e.preventDefault();
  navigate({ page: 'library', kind: 'album', id: a.id }, e.currentTarget.querySelector('img'));
}

function Tile({ a, navigate, big = false }: { a: Album; navigate: Nav; big?: boolean }) {
  return (
    <a className="tile" href={href({ page: 'library', kind: 'album', id: a.id })} onClick={(e) => {
      if (plainClick(e)) open(a, e, navigate);
    }}>
      <Cover cover={a.cover} title={a.name} artist={a.artist} size={big ? 1024 : 600} lookup={false} />
      <b>{a.name}</b>{a.artist && <small>{a.artist}</small>}
    </a>
  );
}

function plainClick(e: React.MouseEvent) {
  return !e.defaultPrevented && e.button === 0 && !e.metaKey && !e.ctrlKey && !e.shiftKey && !e.altKey;
}

function ArtistTile({ artist, navigate }: { artist: Artist; navigate: Nav }) {
  const place: Place = { page: 'library', kind: 'artist', id: artist.name };
  return (
    <a className="artist-tile" href={href(place)} onClick={(e) => {
      if (!plainClick(e)) return;
      e.preventDefault();
      navigate(place, e.currentTarget.querySelector('img'));
    }}>
      <Cover cover={artist.cover} title={artist.name} />
      <b>{artist.name}</b><small className="num">{artist.tracks.toLocaleString('zh-CN')} 首</small>
    </a>
  );
}

function Wall({ albums, navigate }: { albums: Album[]; navigate: Nav }) {
  const rows = [0, 1, 2].map((r) => albums.filter((_, i) => i % 3 === r));
  return (
    <div className="wall">
      {rows.map((row, r) => (
        <div key={r} className="wall-row" style={{ '--len': row.length, '--dir': r % 2 ? 'reverse' : 'normal' } as CSSProperties}>
          {[...row, ...row].map((a, i) => (
            <a key={i} href={`#/library/album/${a.id}`} tabIndex={i < row.length ? 0 : -1} aria-hidden={i >= row.length || undefined} aria-label={`${a.name}，${a.artist}`} onClick={(e) => open(a, e, navigate)}>
              <Cover cover={a.cover} title={a.name} artist={a.artist} size={600} lookup={false} />
              <span><b>{a.name}</b><small>{a.artist}</small></span>
            </a>
          ))}
        </div>
      ))}
    </div>
  );
}

function Tracks({ tracks, from, devices, numbered = false, showAlbum = false, paged = false, by, navigate }: { tracks: Track[]; from: ListPlayback; devices: Device[]; numbered?: boolean; paged?: boolean; showAlbum?: boolean; by?: string; navigate: Nav }) {
  const on = useOnNow(devices);
  return (
    <ol className={`tracks ${paged ? 'paged' : ''}`}>
      {tracks.map((t, i) => {
        const what = { ...from, start: t.id };
        return (
          <li key={t.id} className={on.has(t.id) ? 'on-now' : undefined} aria-current={on.has(t.id) || undefined}>
            <span className="track-lead">
              {numbered ? <span className="num track-no">{i + 1}</span> : <Cover cover={t.cover} title={t.title} artist={t.artist} />}
              <Play what={what} title={t.title} devices={devices} />
            </span>
            <span className="track-name">
              <b>{on.get(t.id) && <em className="eq" aria-hidden="true"><u /><u /><u /></em>}{t.title}</b>
              <small>
                <Singers name={t.artist} besides={by} to={(a) => `#/library/artist/${encodeURIComponent(a)}`} go={(a) => navigate({ page: 'library', kind: 'artist', id: a })} />
                {showAlbum && t.album && (t.album_id ? <a href={`#/library/album/${t.album_id}`} onClick={(e) => { e.preventDefault(); navigate({ page: 'library', kind: 'album', id: t.album_id }); }}>{t.album}</a> : <span>{t.album}</span>)}
              </small>
            </span>
            <span className="track-tech num">{t.format.toUpperCase()}{t.bits > 16 && t.format !== 'mp3' ? ` ${t.bits}bit` : ''}{t.sample_rate > 48000 ? ` ${t.sample_rate / 1000}k` : ''}</span>
            <Heart trackID={t.id} title={t.title} on={!!t.favorite} />
            <span className="num track-len">{length(t.duration_ms)}</span>
            <TrackMenu track={t} from={what} devices={devices} navigate={navigate} />
          </li>
        );
      })}
    </ol>
  );
}

const more = (p: Place, text: string, navigate: Nav) => <a className="shelf-more" href={href(p)} onClick={(e) => { e.preventDefault(); navigate(p); }}>{text}</a>;

/** Songs of one shelf on the front: pages of four on a phone, to be swiped; six rows on a desktop. */
const FEW = 12;

function Favorites({ devices, navigate }: { devices: Device[]; navigate: Nav }) {
  const [fav, setFav] = useState<Awaited<ReturnType<typeof api.favorites>> | null>(null);
  const load = () => { api.favorites().then(setFav).catch(() => {}); };
  useEffect(load, []);
  useListsChanged(load);
  if (!fav) return null;
  const collection = { source: 'favorites' as const };
  return (
    <section className="shelf">
      <header className="shelf-head">
        <a className="favorite-shelf-title" href={href({ page: 'library', kind: 'favorites' })} onClick={(e) => { e.preventDefault(); navigate({ page: 'library', kind: 'favorites' }); }}>
          <ListCover id="favorites" title="我的收藏" /><h2>收藏的<small className="num">{fav.total}</small></h2>
        </a>
        {fav.total > 0 && <Play what={{ collection }} title="收藏" devices={devices} label="播放收藏" />}
        {more({ page: 'library', kind: 'favorites' }, '看全部', navigate)}
      </header>
      {fav.entries?.some((e) => !e.track)
        ? <MixedEntries entries={fav.entries.slice(0, FEW)} collection={collection} devices={devices} navigate={navigate} />
        : <Tracks tracks={(fav.tracks ?? []).slice(0, FEW)} from={{ collection }} devices={devices} showAlbum paged navigate={navigate} />}
    </section>
  );
}

const listHref = (l: Playlist): Place => ({ page: 'library', kind: 'playlist', id: l.guid });

function CreatePlaylist({ navigate, sources, initial }: { navigate: Nav; sources?: PlaylistSource[]; initial?: string }) {
  const [open, setOpen] = useState(false);
  const close = () => setOpen(false);
  const title = (sources?.filter((item) => item.can_create).length ?? 0) > 1 ? '新建歌单' : '新建本地歌单';
  return <>
    <button type="button" className="btn btn-small btn-quiet" aria-haspopup="dialog" onClick={() => setOpen(true)}>{title}</button>
    {open && <Sheet title={title} onClose={close}>
      <NewList sources={sources} initial={initial} onCancel={close} onMade={(l) => { close(); navigate(listHref(l)); }} />
    </Sheet>}
  </>;
}

function ListTile({ l, devices, navigate, sub }: { l: Playlist & { coverId?: string }; devices: Device[]; navigate: Nav; sub?: string }) {
  return (
    <li className="list-tile">
      <a className="tile" href={href(listHref(l))} onClick={(e) => { e.preventDefault(); navigate(listHref(l)); }}><ListCover id={l.guid} cover={l.coverId} title={l.name} /><b>{l.name}</b>{(sub ?? l.from) && <small>{sub ?? l.from}</small>}</a>
      <Play what={{ collection: { source: 'playlist', id: l.guid } }} title={`歌单${l.name}`} devices={devices} />
    </li>
  );
}

function Playlists({ devices, navigate }: { devices: Device[]; navigate: Nav }) {
  const [data, setData] = useState<Awaited<ReturnType<typeof api.playlists>> | null>(null);
  const [error, setError] = useState<string | null>(null);
  const load = () => { api.playlists('all').then((r) => { setData(r); setError(null); }).catch((e) => setError((e as ApiError).message)); };
  useEffect(load, []);
  useListsChanged(load);
  if (!data) return error ? <p className="muted">{error}</p> : null;
  const lists = data.playlists;
  return (
    <section className="shelf">
      <header className="shelf-head"><h2>歌单<small className="num">{lists.length}</small></h2><CreatePlaylist navigate={navigate} sources={data.sources} />{more({ page: 'library', kind: 'playlists' }, '看全部', navigate)}</header>
      <ul className="rail list-rail">{lists.slice(0, 12).map((l) => <ListTile key={l.guid} l={l} devices={devices} navigate={navigate} />)}</ul>
    </section>
  );
}

/** A Latin name in Chinese text gets a space on each side. */
const pad = (name: string) => /^[A-Za-z]/.test(name) ? ` ${name} ` : name;

function PlaylistsPage({ devices, navigate }: { devices: Device[]; navigate: Nav }) {
  useEffect(() => { keepNext = true; }, []);
  useBackdrop();
  const [data, setData] = useState<Awaited<ReturnType<typeof api.playlists>> | null>(null);
  const [source, setSource] = useState('all');
  const [loaded, setLoaded] = useState('');
  const [q, setQ] = useState('');
  const [error, setError] = useState<string | null>(null);
  const { shown, grow } = useGrow();
  const [revision, refresh] = useState(0);
  useEffect(() => {
    let current = true;
    setError(null);
    api.playlists(source).then((r) => { if (current) { setData(r); setLoaded(source); } }, (e: Error) => { if (current) setError(e.message); });
    return () => { current = false; };
  }, [source, revision]);
  useListsChanged(() => refresh((n) => n + 1));
  const lists = loaded === source ? data?.playlists : undefined;
  const hit = lists?.filter((l) => l.name.toLowerCase().includes(q.trim().toLowerCase())) ?? [];
  return (
    <article className="artist">
      <Back navigate={navigate} />
      <header className="list-head"><h1>歌单</h1>{lists && <span className="num">{lists.length} 个</span>}<CreatePlaylist navigate={navigate} sources={data?.sources} initial={source} /></header>
      {(data?.sources?.length ?? 0) > 1 && <ListSourcePicker sources={[{ id: 'all', name: '全部歌单' }, ...data!.sources!]} value={source} onChange={(value) => { setSource(value); setQ(''); }} />}
      {error && <Notice tone="error" title={error} />}
      {!!data?.unavailable?.length && loaded === source && <Notice tone="warn" title={`${data.unavailable.map((entry) => entry.name).join('、')}的歌单暂时读不到`} />}
      {!lists && !error && <div className="boot"><span className="spinner" /></div>}
      {lists && lists.length > 12 && <Filter q={q} setQ={setQ} label="找歌单" />}
      {lists?.length === 0 && <p className="muted">{source === 'all' ? '还没有歌单。' : source === 'local' ? '还没有本地歌单。' : '这个曲库还没有歌单。'}</p>}
      {lists && lists.length > 0 && !hit.length && <p className="muted">没有叫这个名字的歌单。</p>}
      <ul className="list-grid">{hit.slice(0, shown).map((l) => <ListTile key={l.guid} l={l} devices={devices} navigate={navigate} />)}</ul>
      {hit.length > shown && <More onMore={grow} />}
      {(source === 'all' || source === 'local') && <NeteaseShelf devices={devices} navigate={navigate} all />}
    </article>
  );
}

function Filter({ q, setQ, label }: { q: string; setQ: (q: string) => void; label: string }) {
  return <label className="filter"><svg viewBox="0 0 20 20" width="17" height="17" aria-hidden="true"><circle cx="8.5" cy="8.5" r="6" fill="none" stroke="currentColor" strokeWidth="1.8" /><path d="M13 13l5 5" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" /></svg><input type="search" value={q} onChange={(e) => setQ(e.target.value)} placeholder={label} aria-label={label} autoComplete="off" /></label>;
}

const within = (ts: Track[], q: string) => { const k = q.trim().toLowerCase(); return k ? ts.filter((t) => `${t.title} ${t.artist} ${t.album}`.toLowerCase().includes(k)) : ts; };

function FavoritesPage({ devices, navigate }: { devices: Device[]; navigate: Nav }) {
  useEffect(() => { keepNext = true; }, []);
  useBackdrop();
  const [fav, setFav] = useState<Awaited<ReturnType<typeof api.favorites>> | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [sources, setSources] = useState<PlaylistSource[]>([]);
  const [source, setSource] = useState('');
  const request = useRef(0);
  /** limit: how many to read at once; a change reads again as many as are shown, so the page stays where it is. */
  const load = async (from: number, limit = 0) => {
    const token = ++request.current;
    setBusy(true);
    try {
      const r = await api.favorites(from, source, limit);
      if (token !== request.current) return;
      setSources(r.sources ?? []);
      setFav((old) => {
        if (!from || !old) return r;
        const refs = new Set((old.entries ?? []).map((e) => e.ref));
        const ids = new Set((old.tracks ?? []).map((t) => t.id));
        return { ...r, tracks: [...(old.tracks ?? []), ...(r.tracks ?? []).filter((t) => !ids.has(t.id))], entries: r.entries ? [...(old.entries ?? []), ...r.entries.filter((e) => !refs.has(e.ref))] : undefined };
      });
      setError(null);
    } catch (e) { if (token === request.current) setError((e as ApiError).message); } finally { if (token === request.current) setBusy(false); }
  };
  useEffect(() => { void load(0); return () => { request.current++; }; }, [source]);
  const total = fav?.total ?? 0;
  const loaded = fav?.entries?.length ?? fav?.tracks?.length ?? 0;
  useListsChanged(() => { void load(0, Math.max(loaded, 60)); });
  const collection = { source: 'favorites' as const, id: source || undefined };
  return (
    <article className="artist">
      <Back navigate={navigate} />
      <header className="fixed-head list-overview">
        <EditableListCover id="favorites" title="我的收藏" />
        <div><div className="list-head"><h1>收藏的</h1>{fav && <span className="num">{total.toLocaleString('zh-CN')} 首</span>}{total > 0 && <Play what={{ collection }} title="收藏" devices={devices} label="播放收藏" />}</div></div>
      </header>
      {sources.length > 1 && <ListSourcePicker label="收藏来源" sources={[{ id: '', name: '全部收藏' }, ...sources]} value={source} onChange={(value) => { if (source !== value) { setFav(null); setError(null); setSource(value); } }} />}
      {error && <Notice tone="error" title={error} />}
      {!!fav?.unavailable?.length && <Notice tone="warn" title={`${fav.unavailable.map((item) => item.name).join('、')}的收藏暂时读不到`} />}
      {fav?.entries && (sources.length > 1 || fav.entries.some((e) => !e.track))
        ? <MixedEntries entries={fav.entries} collection={collection} devices={devices} navigate={navigate} />
        : fav ? <Tracks tracks={fav.tracks ?? []} from={{ collection }} devices={devices} showAlbum navigate={navigate} /> : !error && <div className="boot"><span className="spinner" /></div>}
      {fav && loaded < total && <More busy={busy} onMore={() => load(loaded)} />}
      {fav && total === 0 && <p className="muted">还没有收藏。</p>}
    </article>
  );
}

/** 歌单和曲库专辑共用的「顺序与进度」。album 时文案说专辑。 */
function RandomRule({ id, excluded, listening, onChanged, album }: { id: string; excluded: boolean; listening?: PlaylistListening; onChanged?: () => void; album?: boolean }) {
  const noun = album ? '专辑' : '歌单';
  const [on, setOn] = useState(excluded);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const change = async (patch: Partial<PlaylistListening>) => {
    if (!listening || busy) return;
    setBusy(true);
    setError('');
    try { await api.setPlaylistListening(id, { ...listening, ...patch }); onChanged?.(); }
    catch (e) { setError((e as Error).message); }
    finally { setBusy(false); }
  };
  useEffect(() => { setOn(excluded); }, [excluded]);
  const switchTo = async (next: boolean) => {
    setBusy(true);
    setError('');
    try { setOn((await api.setRandomExcluded(id, next)).random_excluded); }
    catch (e) { setError((e as Error).message); }
    finally { setBusy(false); }
  };
  return <details className="st-more playlist-listening" open={listening?.ordered || listening?.remember || undefined}>
    <summary>{listening ? '顺序与进度' : '随机播放设置'}</summary>
    <label className="playlist-random-rule">
      <span><b>其中的曲目不参与音乐随机</b><small>适合故事、有声书等{noun}。主动播放这张{noun}照常。</small></span>
      <span className="switch"><input type="checkbox" role="switch" checked={on} disabled={busy} onChange={(e) => switchTo(e.target.checked)} aria-label="其中的曲目不参与音乐随机" /><span /></span>
    </label>
    {listening && <>
      <label className="playlist-random-rule">
        <span><b>按顺序播放一次</b><small>播放到这张{noun}的最后一首就停。</small></span>
        <span className="switch"><input type="checkbox" role="switch" checked={listening.ordered} disabled={busy} onChange={(e) => change({ ordered: e.target.checked })} /><span /></span>
      </label>
      <label className="playlist-random-rule">
        <span><b>跨设备记住播放进度</b><small>记住上次的曲目和位置，听完一集就从下一集继续。</small></span>
        <span className="switch"><input type="checkbox" role="switch" checked={listening.remember} disabled={busy} onChange={(e) => change({ remember: e.target.checked })} /><span /></span>
      </label>
      <div className="playlist-random-rule"><b>曲目排序</b><Pick label="曲目排序" value={listening.by_title ? 'title' : 'source'} onPick={(value) => { if (!busy) void change({ by_title: value === 'title' }); }} choices={[{ value: 'source' as const, label: `${noun}原顺序` }, { value: 'title' as const, label: '按名称和集数' }]} /></div>
    </>}
    {error && <p className="field-error" role="alert">{error}</p>}
  </details>;
}

function PlaylistPage({ guid, devices, navigate }: { guid: string; devices: Device[]; navigate: Nav }) {
  useEffect(() => { keepNext = true; }, []);
  useBackdrop();
  const { isAdmin } = useSession();
  const [list, setList] = useState<Awaited<ReturnType<typeof api.playlist>> | null>(null);
  const { shown, grow } = useGrow();
  const [q, setQ] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [editing, setEditing] = useState<'rename' | 'delete' | 'managers' | null>(null);
  const [newName, setNewName] = useState('');
  const [saving, setSaving] = useState(false);
  const [editError, setEditError] = useState('');
  const [allUsers, setAllUsers] = useState<UserRecord[]>([]);
  const [pickedMgrs, setPickedMgrs] = useState<number[]>([]);
  const collection = { source: 'playlist' as const, id: guid };
  const from = { collection }; // 继续播放也不指定哪一首：服务端按记住的进度接，那首放不了会顺着往下找
  const live = useRef(0);
  const load = () => {
    const token = ++live.current; // 先问的后答时不要盖掉新的
    api.playlist(guid).then((r) => { if (token === live.current) { setList(r); setError(null); } }).catch((e) => token === live.current && setError((e as ApiError).message));
  };
  useEffect(() => {
    load();
    const onShow = () => { if (document.visibilityState === 'visible') load(); };
    document.addEventListener('visibilitychange', onShow);
    return () => { live.current++; document.removeEventListener('visibilitychange', onShow); };
  }, [guid]);
  useListsChanged(load);
  const key = q.trim().toLowerCase();
  // 一直按条目列：每一行都带着它在歌单里的位置，才能从歌单里移除。
  const mixed = (list?.entries ?? []).filter((e) => !key || `${e.title} ${e.artist} ${e.album ?? ''}`.toLowerCase().includes(key));
  const canManage = list?.can_manage !== false && (!localPlayer() || !list?.read_only);
  const openManagers = () => {
    setEditError('');
    setPickedMgrs((list?.managers ?? []).map((m) => m.id));
    setEditing('managers');
    api.users().then((r) => setAllUsers((r.users ?? []).filter((u) => u.role === 'member' && !u.disabled))).catch((e) => setEditError((e as ApiError).message));
  };
  const edit = async () => {
    if (saving || !editing) return;
    setSaving(true);
    setEditError('');
    try {
      if (editing === 'delete') {
        await api.deleteList(guid);
        listsChanged();
        navigate({ page: 'library', kind: 'playlists' });
      } else if (editing === 'managers') {
        const r = await api.setListManagers(guid, pickedMgrs);
        setList((old) => old && { ...old, managers: r.managers });
        setEditing(null);
        listsChanged();
      } else {
        const renamed = await api.renameList(guid, newName);
        setList((old) => old && { ...old, name: renamed.name });
        setEditing(null);
        listsChanged();
      }
    } catch (e) { setEditError((e as Error).message); }
    finally { setSaving(false); }
  };
  return (
    <article className="artist">
      <Back navigate={navigate} />
      {error && <Notice tone="error" title={error} />}
      {!list && !error && <div className="boot"><span className="spinner" /></div>}
      {list && <>
        <header className="fixed-head list-overview">
          {canManage ? <EditableListCover id={guid} cover={list.coverId} title={list.name} /> : <ListCover id={guid} cover={list.coverId} title={list.name} size={600} />}
          <div>
            <p className="fixed-kind">{list.local ? 'TrackFerry 本地歌单' : list.from || '曲库歌单'}</p>
            <div className="list-head"><h1>{list.name}</h1><span className="num">{list.total.toLocaleString('zh-CN')} 首</span>{list.total > 0 && <Play what={from} title={`歌单${list.name}`} devices={devices} label={list.resume ? '继续播放' : '播放歌单'} />}</div>
            {list.managers && list.managers.length > 0 && (
              <p className="list-managers-badge muted">由 {list.managers.map((m) => m.name).join('、')} 管理</p>
            )}
            {list.resume && <div className="fixed-acts"><small className="muted">上次听到第 {list.resume.index + 1} 首 · {list.resume.title} · {length(list.resume.position_ms)}</small><Play what={{ ...from, ref: list.entries.find((e) => e.state !== 'missing')?.ref }} title={`从头播放${list.name}`} devices={devices} label="从头播放" /></div>}
            <div className="fixed-acts">
              {list.local && canManage && (
                <>
                  <button type="button" className="btn btn-quiet btn-small" onClick={() => { setNewName(list.name); setEditError(''); setEditing('rename'); }}>重命名</button>
                  <button type="button" className="btn btn-quiet btn-small" onClick={() => { setEditError(''); setEditing('delete'); }}>删除歌单</button>
                </>
              )}
              {isAdmin && !localPlayer() && (
                <button type="button" className="btn btn-quiet btn-small" onClick={openManagers}>管理者</button>
              )}
            </div>
          </div>
        </header>
        {editing && <Sheet title={editing === 'delete' ? '删除歌单' : editing === 'managers' ? '歌单管理者' : '重命名歌单'} onClose={() => { if (!saving) setEditing(null); }}>
          <form className="new-list" onSubmit={(e) => { e.preventDefault(); void edit(); }}>
            {editing === 'delete' ? <p>删除「{list.name}」？里面的歌曲会留在曲库和收藏中。</p>
              : editing === 'managers' ? (
                <>
                  <p className="muted">勾选可以删歌、改名、删歌单的家庭成员；不勾选任何成员时所有人都能删改。{!list.local && '注意：该歌单存在曲库服务器上，在对方 App 中直接删歌无法拦截。'}</p>
                  {allUsers.length === 0 ? <p className="muted">还没有家庭成员，请先在「设置 → 家庭成员」添加。</p> : (
                    <div className="check-grid">
                      {allUsers.map((u) => (
                        <label key={u.id} className="check-item" title={`${u.display_name}（${u.username}）`}>
                          <input
                            type="checkbox"
                            checked={pickedMgrs.includes(u.id)}
                            disabled={saving}
                            onChange={(e) => setPickedMgrs((prev) => e.target.checked ? Array.from(new Set([...prev, u.id])) : prev.filter((id) => id !== u.id))}
                          />
                          <span>{u.display_name}（{u.username}）</span>
                        </label>
                      ))}
                    </div>
                  )}
                </>
              )
              : <label>歌单名称<input value={newName} maxLength={40} onChange={(e) => setNewName(e.target.value)} disabled={saving} /></label>}
            {editError && <p className="field-error" role="alert">{editError}</p>}
            <div className="new-list-actions">
              <button type="button" className="btn btn-small btn-quiet" disabled={saving} onClick={() => setEditing(null)}>取消</button>
              <button type="submit" className={`btn btn-small ${editing === 'delete' ? 'btn-danger' : 'btn-primary'}`} disabled={saving || (editing === 'rename' && !newName.trim())}>{saving ? '正在处理' : editing === 'delete' ? '确认删除' : editing === 'managers' ? '保存管理者' : '保存名称'}</button>
            </div>
          </form>
        </Sheet>}
        {canManage && <RandomRule id={guid} excluded={!!list.random_excluded} listening={list.listening} onChanged={load} />}
        {list.entries.some((e) => e.why) && <Notice tone="info" title={`有 ${list.entries.filter((e) => e.why).length} 首刚试过放不了，放的时候会自动跳过`}>多是会员歌，或者平台下架了，别家也找不到。半天后会再试；点那一首可以去搜别的版本，补进曲库也能放。</Notice>}
        {list.total > 30 && <Filter q={q} setQ={setQ} label="在这个歌单里找" />}
        <MixedEntries entries={mixed.slice(0, shown)} collection={collection} devices={devices} navigate={navigate} list={canManage ? { id: guid, name: list.name } : undefined} />
        {q.trim() && !mixed.length && <p className="muted">这个歌单里没有找到。</p>}
        {shown < mixed.length && <More onMore={grow} />}
        {list.total === 0 && <p className="muted">这个歌单还是空的。</p>}
      </>}
    </article>
  );
}

function Front({ devices, navigate }: { devices: Device[]; navigate: Nav }) {
  // 飞牛音乐的连接状态只有管理员能读；成员不去请求，页面照样显示曲库
  const { canSettings } = useSession();
  const [shelf, setShelf] = useState<Shelf | null>(() => (keepNext || Date.now() - keptAt < DRAW ? keptShelf : null));
  const fresh = useRef(!shelf);
  const [drawing, setDrawing] = useState(false);
  useEffect(() => { keepNext = false; }, []);
  const [lib, setLib] = useState<LibraryStatus | null>(keptLib);
  const [fn, setFn] = useState<FeiniuInfo | null>(localPlayer() ? null : keptFn);
  const [error, setError] = useState<string | null>(null);
  const lead = shelf?.newest?.find((a) => a.cover) ?? shelf?.wall?.[0];
  useBackdrop(lead ? songPicture({ title: lead.name, artist: lead.artist, cover: lead.cover }) : undefined);

  const [lack, setLack] = useState(0);
  useEffect(() => { if (!localPlayer()) api.missing().then((r) => setLack(r.songs.length)).catch(() => {}); }, []);

  const running = lib?.running ?? false;
  useEffect(() => {
    let on = true;
    const load = async () => {
      try {
        const [l, f] = await Promise.all([
          api.library(),
          !localPlayer() && canSettings ? api.feiniu().catch(() => null) : Promise.resolve(null),
        ]);
        if (!on) return;
        setLib(keptLib = l.library);
        setFn(keptFn = f);
        if (!l.library.running) {
          const s = await api.shelf();
          if (!on) return;
          // Every draw differs; keep the one already on screen.
          if (fresh.current || !keptShelf || keptShelf.albums !== s.albums) {
            fresh.current = false; keptShelf = s; keptAt = Date.now(); setShelf(s); }
          keep(s.newest); keep(s.wall);
        }
        setError(null);
      } catch (e) {
        if (on) setError((e as ApiError).message);
      }
    };
    load();
    const t = setInterval(() => { if (!document.hidden) load(); }, running ? 1500 : 30000);
    return () => { on = false; clearInterval(t); };
  }, [running, canSettings]);

  const redraw = async () => {
    setDrawing(true);
    try {
      const s = await api.shelf();
      keptShelf = s;
      keptAt = Date.now();
      setShelf(s);
      keep(s.newest); keep(s.wall);
      setError(null);
    } catch (e) {
      setError((e as ApiError).message);
    } finally {
      setDrawing(false);
    }
  };

  if (!lib || (!localPlayer() && canSettings && !fn && !error)) return error ? <Notice tone="error" title={error} /> : <div className="boot"><span className="spinner" /></div>;
  const n = (v: number) => v.toLocaleString('zh-CN');
  const title = <h1><span className="num">{n(running ? Math.max(lib.seen, lib.tracks) : lib.tracks)}</span> 首歌</h1>;
  const artists = shelf?.artists ?? [];
  const newest = shelf?.newest ?? [];
  // Without the wall, 换一批 only redraws the picks, so it sits in their heading instead of floating alone.
  const wall = !!shelf?.wall && shelf.wall.length > 11;
  const picks = !!shelf?.picks?.length;
  const pills = <>
            {!localPlayer() && lack > 0 && <a className="pill" href="#/library/missing" onClick={(e) => { e.preventDefault(); navigate({ page: 'library', kind: 'missing' }); }}><svg viewBox="0 0 18 18" width="16" height="16" aria-hidden="true"><circle cx="9" cy="9" r="7.2" fill="none" stroke="currentColor" strokeWidth="1.6" strokeDasharray="3.4 2.25" /><circle cx="9" cy="9" r="1.8" fill="currentColor" /></svg>缺歌<span className="num">{lack}</span></a>}
            {shelf && <button className="pill" disabled={drawing} onClick={redraw}>{drawing ? <span className="spinner spinner-tiny" /> : <svg viewBox="0 0 18 18" width="16" height="16" aria-hidden="true"><path d="M15.5 9a6.5 6.5 0 1 1-2-4.7M15.5 1.5v4h-4" fill="none" stroke="currentColor" strokeWidth="1.6" /></svg>}换一批</button>}
  </>;

  // 曲库的来源，按先后：飞牛音乐、Navidrome、Jellyfin、Emby、音乐文件夹，可以同时开几个。
  const names = (fn?.use?.order ?? []).map((k) => k === 'files' ? '音乐文件夹' : fn?.use?.servers.find((x) => x.kind === k)?.name ?? k);
  const from = names.length ? names.join('、') : fn?.use ? undefined : fn?.feiniu.linked ? '飞牛音乐' : undefined;
  const syncing = names.filter((x) => x !== '音乐文件夹');

  return (
    <div className="library">
      <header className="lib-head">
        {localPlayer() ? <div className="listen-library-title">{title}{lib.tracks > 0 && <RandomButton />}</div> : title}
        <p className="lib-sub">{running ? (localPlayer() ? '正在读取曲库' : syncing.length ? `正在从${pad(syncing.join('、'))}同步` : '正在扫描音乐文件夹') : <>{shelf && shelf.albums > 0 && <>{n(shelf.albums)} 张专辑，</>}{n(lib.artists)} 位歌手{from ? <>，来自{pad(from)}</> : !localPlayer() && lib.tracks > 0 && <>，来自音乐文件夹</>}</>}</p>
        <a className="lib-search glass" href="#/search" onClick={(e) => { e.preventDefault(); navigate({ page: 'search' }); }}>
          <svg viewBox="0 0 20 20" width="19" height="19" aria-hidden="true"><circle cx="8.5" cy="8.5" r="6" fill="none" stroke="currentColor" strokeWidth="1.8" /><path d="M13 13l5 5" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" /></svg>
          <span>歌名、歌手、专辑</span>
        </a>
      </header>
      {error && <Notice tone="error" title={error} />}
      {!localPlayer() && fn?.feiniu.expired ? (
        <Notice tone="error" title="飞牛音乐的登录已失效">
          <div className="notice-actions"><button className="btn btn-small" onClick={() => navigate({ page: 'account' })}>重新登录</button></div>
        </Notice>
      ) : !from && !running && lib.tracks === 0 && (
        <Notice tone="warn" title="曲库还是空的">
          <p>{localPlayer() ? '曲库里还没有歌，可以去搜索已接入的音乐。' : canSettings ? '连接飞牛音乐、Navidrome、Jellyfin 或 Emby，或者把音乐文件夹只读挂载到容器的 /music。' : '请管理员在设置里连接曲库。'}</p>
          {!localPlayer() && canSettings && <div className="notice-actions"><button className="btn btn-small" onClick={() => navigate({ page: 'account' })}>去设置</button></div>}
        </Notice>
      )}

        <>
          {wall && <Wall albums={shelf!.wall!} navigate={navigate} />}
          {(shelf || (!localPlayer() && lack > 0)) && (wall || !picks) && <div className="redraw">{pills}</div>}
          <Favorites devices={devices} navigate={navigate} />
          <Playlists devices={devices} navigate={navigate} />
          {shelf?.picks && shelf.picks.length > 0 && (
            <section className="shelf">{wall ? <h2>随手翻到的</h2> : <div className="shelf-head"><h2>随手翻到的</h2><div className="redraw">{pills}</div></div>}<Tracks key={shelf.picks[0].id} tracks={shelf.picks} from={{ picks: { list: '随手翻到的', tracks: shelf.picks } }} devices={devices} showAlbum paged navigate={navigate} /></section>
          )}
          {!!shelf?.albums && (
            <section className="shelf">
              <header className="shelf-head">
                <h2>{newest.length ? '新到的专辑' : '专辑'}</h2>
                <CatalogMore kind="albums" navigate={navigate} />
              </header>
              {newest.length > 0 && <div className="newest">{newest.slice(0, 15).map((a, i) => <Tile key={a.id} a={a} navigate={navigate} big={i === 0} />)}</div>}
            </section>
          )}
          {lib.artists > 0 && (
            <section className="shelf">
              <header className="shelf-head"><h2>歌手</h2><CatalogMore kind="artists" navigate={navigate} /></header>
              {artists.length > 0 && <ul className="artists">{artists.map((artist) =>
                <li key={artist.name}><ArtistTile artist={artist} navigate={navigate} /></li>)}</ul>}
            </section>
          )}
          {lib.tracks > 0 && !running && <AllSongs total={lib.tracks} devices={devices} navigate={navigate} />}
        </>

    </div>
  );
}

const catalogNames = { artists: '歌手', albums: '专辑', tracks: '歌曲' } as const;
const catalogUnits = { artists: '位歌手', albums: '张专辑', tracks: '首歌' } as const;
const catalogSortsOf = (kind: CatalogKind) => kind === 'artists' ? ['tracks', 'name'] as const : kind === 'tracks' ? ['added', 'name'] as const : ['added', 'tracks', 'name'] as const;
const catalogSortLabels: Record<CatalogSort, string> = { added: '最近收录', tracks: '歌曲数最多', name: '名称顺序' };

/**
 * 曲库最下方的「全部歌曲」：滚到附近才去要第一页，一页 50 首，翻页只换这 50 首；
 * 几万首的曲库也只有一页在页面上，播放也只排这一页。
 */
function AllSongs({ total, devices, navigate }: { total: number; devices: Device[]; navigate: Nav }) {
  const box = useRef<HTMLElement>(null);
  const [near, setNear] = useState(false);
  const [sort, setSort] = useState<'added' | 'name'>('added');
  const [page, setPage] = useState(1);
  const [retry, setRetry] = useState(0);
  const [result, setResult] = useState<{ key: string; data?: CatalogPage<Track>; error?: string }>();
  const key = `${sort}/${page}/${retry}`;
  const { data, error } = result?.key === key ? result : {};
  const shown = useRef<CatalogPage<Track> | undefined>(undefined);
  if (data) shown.current = data;
  useEffect(() => {
    const el = box.current;
    if (!el || near) return;
    if (typeof IntersectionObserver === 'undefined') { setNear(true); return; }
    const io = new IntersectionObserver((seen) => { if (seen.some((x) => x.isIntersecting)) setNear(true); }, { rootMargin: '600px 0px' });
    io.observe(el);
    return () => io.disconnect();
  }, [near]);
  useEffect(() => {
    if (!near) return;
    const controller = new AbortController();
    api.tracks(page, sort, controller.signal).then(
      (d) => { if (!controller.signal.aborted) setResult({ key, data: d }); },
      (e: Error) => { if (!controller.signal.aborted) setResult({ key, error: e instanceof ApiError && e.status === 404 ? '当前服务端还不支持全部歌曲，更新服务端后可重试。' : e.message }); },
    );
    return () => controller.abort();
  }, [near, page, sort, key]);
  const view = data ?? shown.current;
  const turn = (next: number) => {
    setPage(next);
    box.current?.scrollIntoView({ block: 'start', behavior: 'smooth' });
  };
  return (
    <section className="shelf all-songs" ref={box} aria-busy={near && !data && !error}>
      <header className="shelf-head">
        <h2>全部歌曲 <span className="num all-songs-count">{(view?.total ?? total).toLocaleString('zh-CN')}</span></h2>
        <Play what={{ collection: { source: 'library_random' } }} title="曲库随机歌曲" devices={devices} label="随机播放" />
        <div className="all-songs-tools">
          <div className="all-songs-sort" role="group" aria-label="全部歌曲排序">
            {(['added', 'name'] as const).map((option) => <button key={option} type="button" aria-pressed={option === sort}
              onClick={() => { if (option !== sort) { setSort(option); setPage(1); } }}>{option === 'added' ? '最近收录' : '歌名'}</button>)}
          </div>
          <CatalogMore kind="tracks" navigate={navigate} />
        </div>
      </header>
      {error && <div className="catalog-state catalog-error" role="alert"><p>{error}</p><button className="btn" onClick={() => setRetry((v) => v + 1)}>重试</button></div>}
      {!view && !error && <div className="catalog-state muted" role="status"><span className="spinner spinner-tiny" aria-hidden="true" />正在加载歌曲…</div>}
      {view && view.items.length > 0 && <div className={data ? undefined : 'all-songs-stale'}>
        <Tracks key={`${view.page}/${sort}`} tracks={view.items} from={{ picks: { list: '全部歌曲', tracks: view.items, whole: true } }} devices={devices} showAlbum navigate={navigate} />
      </div>}
      {view && view.pages > 1 && (
        <nav className="catalog-pager" aria-label="全部歌曲分页">
          <button className="btn" disabled={view.page <= 1} onClick={() => turn(view.page - 1)}><Chevron back />上一页</button>
          <form key={view.page} className="catalog-jump" onSubmit={(e) => {
            e.preventDefault();
            const value = Number(new FormData(e.currentTarget).get('page'));
            if (Number.isInteger(value) && value >= 1 && value <= view.pages && value !== view.page) turn(value);
          }}>
            <input type="number" name="page" aria-label="跳转到页码" inputMode="numeric" min={1} max={view.pages} defaultValue={view.page} required />
            <span className="num">/ {view.pages}</span>
            <button className="btn" type="submit">跳转</button>
          </form>
          <button className="btn" disabled={view.page >= view.pages} onClick={() => turn(view.page + 1)}>下一页<Chevron /></button>
        </nav>
      )}
    </section>
  );
}

function Chevron({ back = false }: { back?: boolean }) {
  return <svg viewBox="0 0 16 16" width="16" height="16" aria-hidden="true"><path d={back ? 'M10 3 5 8l5 5' : 'm6 3 5 5-5 5'} fill="none" stroke="currentColor" strokeWidth="1.6" strokeLinecap="round" strokeLinejoin="round" /></svg>;
}

function CatalogLink({ to, navigate, children, className, label, current }: { to: Place; navigate: Nav; children: React.ReactNode; className?: string; label?: string; current?: boolean }) {
  return <a className={className} href={href(to)} aria-label={label} aria-current={current ? 'page' : undefined} onClick={(e) => {
    if (!plainClick(e)) return;
    e.preventDefault();
    if (!current) navigate(to);
  }}>{children}</a>;
}

function CatalogMore({ kind, navigate }: { kind: CatalogKind; navigate: Nav }) {
  return <CatalogLink to={{ page: 'library', kind }} navigate={navigate} className="shelf-more catalog-more" label={`看全部${catalogNames[kind]}`}>
    看全部<Chevron />
  </CatalogLink>;
}

function Catalog({ kind, place, devices, navigate }: { kind: CatalogKind; place: Place; devices: Device[]; navigate: Nav }) {
  useEffect(() => { keepNext = true; }, []);
  useBackdrop();
  const title = catalogNames[kind];
  const sort = catalogSort(kind, place.sort);
  const page = place.catalogPage ?? 1;
  const key = `${kind}/${sort}/${page}`;
  const heading = useRef<HTMLHeadingElement>(null);
  const sortButton = useRef<HTMLButtonElement>(null);
  const [sortOpen, setSortOpen] = useState(false);
  const [retry, setRetry] = useState(0);
  const [result, setResult] = useState<{ key: string; data?: CatalogPage<Album | Artist | Track>; error?: string }>();
  const { data, error } = result?.key === key ? result : {};
  useEffect(() => {
    const controller = new AbortController();
    (api[kind] as (page: number, sort: CatalogSort, signal: AbortSignal) => Promise<CatalogPage<Album | Artist | Track>>)(page, sort, controller.signal).then(
      (data) => { if (!controller.signal.aborted) setResult({ key, data }); },
      (error: Error) => {
        if (!controller.signal.aborted) setResult({ key, error: error instanceof ApiError && error.status === 404
          ? '当前服务端还不支持完整目录。更新服务端后可重试。' : error.message });
      },
    );
    return () => controller.abort();
  }, [kind, page, sort, key, retry]);

  const target = (catalogPage: number): Place => ({ page: 'library', kind, sort, catalogPage });
  const turn = (next: Place) => {
    heading.current?.focus({ preventScroll: true });
    navigate(next);
  };
  const closeSort = () => {
    setSortOpen(false);
    requestAnimationFrame(() => sortButton.current?.focus({ preventScroll: true }));
  };
  return (
    <article className="artist catalog">
      <div className="catalog-top">
        <CatalogLink to={{ page: 'library' }} navigate={navigate} className="back"><Chevron back />曲库</CatalogLink>
        {localPlayer() ? <QueueButton /> : <PlaybackTarget devices={devices} />}
      </div>
      <header className="catalog-head">
        <h1 ref={heading} tabIndex={-1}>全部{title}</h1>
        {data && <span className="num catalog-count" role="status">{data.total.toLocaleString('zh-CN')} {catalogUnits[kind]}</span>}
        {kind === 'tracks' && <Play what={{ collection: { source: 'library_random' } }} title="曲库随机歌曲" devices={devices} label="随机播放" />}
      </header>
      <div className="catalog-bar">
        <nav className="catalog-switch" aria-label="曲库目录">
          {(['artists', 'albums', 'tracks'] as const).map((item) =>
            <CatalogLink key={item} to={{ page: 'library', kind: item }} current={kind === item} navigate={turn}>{catalogNames[item]}</CatalogLink>)}
        </nav>
        <button ref={sortButton} type="button" className="catalog-sort" aria-haspopup="dialog" aria-expanded={sortOpen}
          aria-label={`${title}排序，当前${catalogSortLabels[sort]}`} onClick={() => setSortOpen(true)}>
          <svg viewBox="0 0 20 20" width="18" height="18" fill="none" stroke="currentColor" strokeWidth="1.5" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
            <path d="M3 5h9M3 9h6M3 13h4M15 5v10m-3-3 3 3 3-3" />
          </svg>
          {catalogSortLabels[sort]}
        </button>
      </div>
      {sortOpen && <Sheet title={`${title}排序`} className="catalog-sort-sheet" onClose={closeSort}>
        <ul className="catalog-sort-options">
          {catalogSortsOf(kind).map((option) =>
            <li key={option}><button type="button" aria-pressed={option === sort} onClick={() => {
              closeSort();
              if (option !== sort) navigate({ page: 'library', kind, sort: option });
            }}>
              {catalogSortLabels[option]}
              {option === sort && <svg viewBox="0 0 16 16" width="16" height="16" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true"><path d="m3 8 3 3 7-7" /></svg>}
            </button></li>)}
        </ul>
      </Sheet>}
      {error && <div className="catalog-state catalog-error" role="alert">
        <p>{error}</p>
        <button className="btn" onClick={() => { setResult(undefined); setRetry((value) => value + 1); }}>重试</button>
      </div>}
      {!data && !error && <div className="catalog-state muted" role="status"><span className="spinner spinner-tiny" aria-hidden="true" />正在加载{title}…</div>}
      {data?.total === 0 && <p className="catalog-state muted">曲库里还没有{title}。</p>}
      {data && data.total > 0 && kind === 'tracks' && (
        <Tracks key={`${key}`} tracks={data.items as Track[]} from={{ picks: { list: '全部歌曲', tracks: data.items as Track[], whole: true } }} devices={devices} showAlbum navigate={navigate} />
      )}
      {data && data.total > 0 && kind !== 'tracks' && (
        <ul className={`catalog-grid ${kind === 'artists' ? 'catalog-artists' : ''}`} aria-label={title}>
          {(data.items as (Album | Artist)[]).map((item) => 'id' in item
            ? <li key={item.id}><Tile a={item} navigate={navigate} /></li>
            : <li key={item.name}><ArtistTile artist={item} navigate={navigate} /></li>)}
        </ul>
      )}
      {data && data.pages > 1 && (
        <nav className="catalog-pager" aria-label={`${title}分页`}>
          {data.page > 1 ? <CatalogLink to={target(data.page - 1)} navigate={turn} className="btn"><Chevron back />上一页</CatalogLink>
            : <button className="btn" disabled><Chevron back />上一页</button>}
          <form key={data.page} className="catalog-jump" onSubmit={(e) => {
            e.preventDefault();
            const value = Number(new FormData(e.currentTarget).get('page'));
            if (Number.isInteger(value) && value >= 1 && value <= data.pages && value !== data.page) turn(target(value));
          }}>
            <input type="number" name="page" aria-label="跳转到页码" inputMode="numeric" min={1} max={data.pages} defaultValue={data.page} required />
            <span className="num">/ {data.pages}</span>
            <button className="btn" type="submit">跳转</button>
          </form>
          {data.page < data.pages ? <CatalogLink to={target(data.page + 1)} navigate={turn} className="btn">下一页<Chevron /></CatalogLink>
            : <button className="btn" disabled>下一页<Chevron /></button>}
        </nav>
      )}
    </article>
  );
}

function Back({ navigate }: { navigate: Nav }) {
  return <button className="back" onClick={() => (history.length > 1 ? history.back() : navigate({ page: 'library' }))}><svg viewBox="0 0 18 14" width="18" height="14" aria-hidden="true"><path d="M17 7H2M8 1L2 7l6 6" fill="none" stroke="currentColor" strokeWidth="2" /></svg>曲库</button>;
}

/** How an album's songs are listed (#54), kept on this device: the album's own order, or by title. */
function AlbumPage({ id, devices, navigate }: { id: string; devices: Device[]; navigate: Nav }) {
  useEffect(() => { keepNext = true; }, []);
  const { shown, grow } = useGrow();
  const [album, setAlbum] = useState<Album | null>(keptAlbums.get(id) ?? null);
  const [data, setData] = useState<Awaited<ReturnType<typeof api.album>> | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [sorting, setSorting] = useState(false);
  useBackdrop(album ? songPicture({ title: album.name, artist: album.artist, cover: album.cover }) : undefined);
  const live = useRef(0);
  const load = () => {
    const token = ++live.current;
    api.album(id).then((r) => { if (token === live.current) { setAlbum(r.album); setData(r); setError(null); } }).catch((e) => token === live.current && setError((e as ApiError).message));
  };
  useEffect(() => {
    load();
    const onShow = () => { if (document.visibilityState === 'visible') load(); };
    document.addEventListener('visibilitychange', onShow);
    return () => { live.current++; document.removeEventListener('visibilitychange', onShow); };
  }, [id]);
  const tracks = data?.tracks ?? null;
  const listening = data?.listening;
  const byTitle = !!listening?.by_title;
  // 排序跟着专辑记在服务器上，按顺序播放和接着播放在各台设备上才是同一个顺序。
  const flip = async () => {
    if (!listening || sorting) return;
    setSorting(true);
    try { await api.setPlaylistListening(`libalbum:${id}`, { ...listening, by_title: !byTitle }); load(); }
    catch (e) { setError((e as Error).message); }
    finally { setSorting(false); }
  };
  if (!album) return <>{error ? <><Back navigate={navigate} /><Notice tone="error" title={error} /></> : <div className="boot"><span className="spinner" /></div>}</>;
  const total = tracks?.reduce((a, t) => a + t.duration_ms, 0) ?? 0;
  const from = { collection: { source: 'album' as const, id }, snapshot: tracks ? { list: `专辑“${album.name}”`, tracks, playlistID: listening?.remember ? `libalbum:${id}` : undefined, ordered: listening?.ordered } : undefined };
  const resume = data?.resume;
  return (
    <article className="album">
      <div className="album-side">
        <Back navigate={navigate} />
        <Cover className="hero" cover={album.cover} title={album.name} artist={album.artist} size={1024} eager />
      </div>
      <div className="album-main">
        <h1>{album.name}</h1>
        <p className="album-by"><Singers name={album.artist} to={(a) => `#/library/artist/${encodeURIComponent(a)}`} go={(a) => navigate({ page: 'library', kind: 'artist', id: a })} /><span className="num">{album.tracks} 首{total > 0 && `，${Math.round(total / 60000)} 分钟`}</span><Play what={from} title={album.name} devices={devices} label={resume ? '继续播放' : '播放专辑'} />
          {(tracks?.length ?? 0) > 1 && listening && <button type="button" className="catalog-sort album-order" onClick={flip} disabled={sorting} aria-label={`曲目排序，当前${byTitle ? '按标题' : '专辑顺序'}，点一下改为${byTitle ? '专辑顺序' : '按标题'}`}>
            <svg viewBox="0 0 20 20" width="18" height="18" fill="none" stroke="currentColor" strokeWidth="1.5" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true"><path d="M3 5h9M3 9h6M3 13h4M15 5v10m-3-3 3 3 3-3" /></svg>
            {byTitle ? '按标题' : '专辑顺序'}
          </button>}
        </p>
        {resume && tracks && <div className="fixed-acts"><small className="muted">上次听到第 {resume.index + 1} 首 · {resume.title} · {length(resume.position_ms)}</small><Play what={{ ...from, start: tracks[0]?.id }} title={`从头播放${album.name}`} devices={devices} label="从头播放" /></div>}
        {error && <Notice tone="error" title={error} />}
        {data && <RandomRule id={`libalbum:${id}`} excluded={!!data.random_excluded} listening={listening} onChanged={load} album />}
        {tracks && <Tracks tracks={tracks.slice(0, shown)} from={from} devices={devices} numbered by={album.artist} navigate={navigate} />}
        {tracks && shown < tracks.length && <More onMore={grow} />}
      </div>
    </article>
  );
}

function ArtistPage({ name, devices, navigate }: { name: string; devices: Device[]; navigate: Nav }) {
  useEffect(() => { keepNext = true; }, []);
  const [tracks, setTracks] = useState<Track[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const { shown, grow } = useGrow();
  const [q, setQ] = useState('');
  const hit = within(tracks ?? [], q);
  const from = { collection: { source: 'artist' as const, name }, snapshot: tracks ? { list: `${name}的歌`, tracks } : undefined };
  useEffect(() => {
    api.artist(name).then((r) => setTracks(r.tracks ?? [])).catch((e) => setError((e as ApiError).message));
  }, [name]);
  const albums = new Map<string, Album>();
  for (const t of tracks ?? []) {
    if (!t.album_id || !t.album) continue;
    const a = albums.get(t.album_id) ?? { id: t.album_id, name: t.album, artist: t.artist, cover: '', tracks: 0, added_ms: 0 };
    a.tracks++;
    a.cover ||= t.cover ?? '';
    albums.set(t.album_id, a);
  }
  const list = [...albums.values()].sort((a, b) => b.tracks - a.tracks);
  const lead = list.find((a) => a.cover);
  useBackdrop(tracks ? songPicture({ title: name, cover: lead?.cover }) : undefined);
  return (
    <article className="artist">
      <Back navigate={navigate} />
      <header className="artist-head">
        <Cover key={lead?.cover} className="hero" cover={lead?.cover} title={name} size={600} eager />
        <div><h1>{name}</h1>{tracks && <p className="album-by"><span className="num">{tracks.length.toLocaleString('zh-CN')} 首，{list.length} 张专辑</span>{tracks.length > 0 && <Play what={from} title={`${name}的歌`} devices={devices} label="播放这位歌手" />}</p>}</div>
      </header>
      {error && <Notice tone="error" title={error} />}
      {list.length > 0 && <section className="shelf"><h2>专辑</h2><div className="rail">{list.map((a) => <Tile key={a.id} a={a} navigate={navigate} />)}</div></section>}
      {tracks && tracks.length > 0 && (
        <section className="shelf"><h2>歌曲</h2>{tracks.length > 30 && <Filter q={q} setQ={setQ} label={`在${name}的歌里找`} />}
          <Tracks tracks={hit.slice(0, shown)} from={from} devices={devices} showAlbum by={name} navigate={navigate} />
          {q.trim() && !hit.length && <p className="muted">没有找到。</p>}
          {shown < hit.length && <More onMore={grow} />}
        </section>
      )}
      {tracks && tracks.length === 0 && <p className="muted">曲库里没有这位歌手的歌。</p>}
    </article>
  );
}

function MissingPage({ navigate }: { navigate: Nav }) {
  const said = useServersSaid();
  useEffect(() => { keepNext = true; }, []);
  const { shown, grow } = useGrow();
  const [songs, setSongs] = useState<Missing[] | null>(null);
  const [gone, setGone] = useState<Missing | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [batchBusy, setBatchBusy] = useState(false);
  const [busyKey, setBusyKey] = useState('');
  const [toast, say] = useToast();
  const { overview: acq, setOverview: setAcq } = useAcquire(true);

  const loadMissing = () => {
    api.missing().then((r) => setSongs(r.songs)).catch((e) => setError((e as ApiError).message));
  };
  useEffect(loadMissing, []);
  useListsChanged(loadMissing);

  useEffect(() => {
    if (!gone) return;
    const t = setTimeout(() => setGone(null), 8000);
    return () => clearTimeout(t);
  }, [gone]);
  const take = async (s: Missing, back = false) => {
    setError(null);
    if (!back) setSongs((l) => l?.filter((x) => x !== s) ?? null);
    try {
      setSongs((await api.dismissMissing(s.title, s.artist, back)).songs);
      setGone(back ? null : s);
    } catch (e) {
      setError((e as ApiError).message);
      api.missing().then((r) => setSongs(r.songs), () => {});
    }
  };
  const fillOne = async (s: Missing) => {
    const k = `${s.title}\n${s.artist}`;
    if (busyKey) return;
    setBusyKey(k);
    try {
      const r = await api.enqueueAcquire([{ title: s.title, artist: s.artist }]);
      setAcq(r.overview);
      acquireChanged();
      say({ tone: 'ok', text: `《${s.title}》已加入转存队列` });
    } catch (e) {
      say({ tone: 'bad', text: (e as ApiError).message });
    } finally {
      setBusyKey('');
    }
  };
  const fillAll = async () => {
    if (batchBusy) return;
    setBatchBusy(true);
    try {
      const r = await api.enqueueMissing(50);
      setAcq(r.overview);
      acquireChanged();
      say({ tone: 'ok', text: r.queued ? `${r.queued} 首缺歌已加入转存队列` : '没有要补的缺歌' });
    } catch (e) {
      say({ tone: 'bad', text: (e as ApiError).message });
    } finally {
      setBatchBusy(false);
    }
  };
  const clearDone = async () => {
    try {
      const r = await api.clearAcquireTasks();
      setAcq(r.overview);
    } catch (e) {
      say({ tone: 'bad', text: (e as ApiError).message });
    }
  };
  return (
    <article className="artist">
      <Back navigate={navigate} />
      <header className="lack-head">
        <div><h1>缺歌清单</h1><p>最近在线放过、曲库还没有的歌。补进曲库后自动消失。</p></div>
        {!!songs?.length && (
          <div className="lack-acts">
            {acq?.status.ready && (
              <button type="button" className="btn btn-primary" disabled={batchBusy} onClick={() => void fillAll()}>
                {batchBusy ? <><span className="spinner spinner-tiny" />正在排队</> : `经${said}全部补齐`}
              </button>
            )}
            <a className="btn" href="/api/library/missing.csv" download>导出表格</a>
          </div>
        )}
      </header>
      {error && <Notice tone="error" title={error} />}
      {acq && acq.tasks.length > 0 && <AcquireQueue tasks={acq.tasks} onClear={() => void clearDone()} />}
      {!songs && !error && <div className="boot"><span className="spinner" /></div>}
      {songs?.length === 0 && <p className="muted">点过的歌，曲库里都有。</p>}
      {!!songs?.length && (
        <ol className="hits lacks">
          {[...songs].sort((a, b) => b.plays - a.plays || b.last_ms - a.last_ms).slice(0, shown).map((s) => {
            const k = `${s.title}\n${s.artist}`;
            return (
              <li key={`${s.title} ${s.artist} ${s.last_ms}`}>
                <button type="button" className="hit" onClick={() => { lookFor(`${s.title} ${s.artist}`.trim()); navigate({ page: 'search' }); }} aria-label={`在线找${s.title}`}>
                  <i><Cover title={s.title} artist={s.artist} /></i>
                  <span><b>{s.title}</b><small>{[s.artist || '没有歌手信息', s.plays > 0 && `放过 ${s.plays} 次`, s.last_ms > 0 && day(s.last_ms), s.lists?.length && `在网易云歌单${s.lists.map((l) => `“${l}”`).join('')}里`].filter(Boolean).join('　')}</small></span>
                </button>
                {acq?.status.ready && (
                  <button type="button" className="lack-dl" disabled={!!busyKey} onClick={() => void fillOne(s)} aria-label={`转存《${s.title}》到曲库`} title="转存到曲库">
                    {busyKey === k ? <span className="spinner spinner-tiny" /> : downloadIcon}
                  </button>
                )}
                <button type="button" className="lack-x" onClick={() => take(s)} aria-label={`移除${s.title}`} title="移除"><svg viewBox="0 0 16 16" width="13" height="13" aria-hidden="true"><path d="M2 2l12 12M14 2L2 14" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" /></svg></button>
              </li>
            );
          })}
        </ol>
      )}
      {!!songs && shown < songs.length && <More onMore={grow} />}
      {gone && createPortal(<button type="button" className="play-state ok" onClick={() => take(gone, true)}><span role="status">已移除《{gone.title}》，点这里撤销</span></button>, document.body)}
      {toast}
    </article>
  );
}

/** A list that is not kept here: a 网易云 playlist copied over, or a chart. */
const fixed = (id: string) => id.startsWith('mirror:') || id.startsWith('chart:') || id.startsWith('album:') || id.startsWith('artist:');

/** An online artist's albums, newest first, a page at a time: each opens as its own page. */
function OnlineAlbums({ source, id, navigate }: { source: string; id: string; navigate: Nav }) {
  const [p, setP] = useState<ShelfPage | null>(null);
  const [busy, setBusy] = useState(false);
  // 换了歌手，上一位还在路上的那页就不要了。
  const live = useRef(0);
  const page = async (n: number) => {
    const mine = live.current;
    setBusy(true);
    try {
      const r = await api.onlineArtistAlbums(source, id, n);
      if (mine !== live.current) return;
      setP((had) => had && n > 1 ? { ...r, items: [...had.items, ...r.items.filter((x) => !had.items.some((y) => y.id === x.id))] } : r);
    } catch { if (n === 1 && mine === live.current) setP({ items: [], total: 0, more: false, page: 1 }); } finally { if (mine === live.current) setBusy(false); }
  };
  useEffect(() => { live.current++; setP(null); void page(1); }, [source, id]); // eslint-disable-line react-hooks/exhaustive-deps
  if (!p?.items.length) return null;
  return (
    <section className="shelf">
      <h2>专辑{p.total > 0 && <small className="num">{p.total}</small>}</h2>
      <div className="rail">
        {p.items.map((a) => {
          const to: Place = { page: 'library', kind: 'playlist', id: shelfList(a) };
          return <a key={a.id} className="tile" href={href(to)} onClick={(e) => { e.preventDefault(); navigate(to); }}>
            <Cover cover={a.cover} title={a.name} artist={a.artist} lookup={false} />
            <b>{a.name}</b><small>{[a.released_ms ? new Date(a.released_ms).getFullYear() : '', a.songs ? `${a.songs} 首` : ''].filter(Boolean).join(' · ')}</small>
          </a>;
        })}
        {p.more && <button type="button" className="tile rail-more" disabled={busy} onClick={() => void page(p.page + 1)}>{busy ? <span className="spinner spinner-tiny" /> : '加载更多'}</button>}
      </div>
    </section>
  );
}
const n = (v: number) => v.toLocaleString('zh-CN');

function ago(ms?: number) {
  if (!ms) return '';
  const m = Math.round((Date.now() - ms) / 60000);
  return m < 1 ? '刚刚' : m < 60 ? `${m} 分钟前` : m < 24 * 60 ? `${Math.round(m / 60)} 小时前` : day(ms);
}

/** 共 100 首 · 曲库有 12 · 平台有 60 · 按歌名找 20 · 暂时放不了 8 */
function SumLine({ s }: { s: ListSummary }) {
  return (
    <p className="list-sum num">
      <span>共 {n(s.total)} 首</span>
      <span className="sum-lib">曲库有 {n(s.library)}</span>
      {s.online - s.by_name > 0 && <span className="sum-on" title="放的时候才知道能不能完整放，放不了的自动跳过">平台有 {n(s.online - s.by_name)}</span>}
      {s.by_name > 0 && <span className="sum-on" title="只知道歌名，放的时候到开着的音源上找">按歌名找 {n(s.by_name)}</span>}
      {s.missing > 0 && <span className="sum-miss">暂时放不了 {n(s.missing)}</span>}
    </p>
  );
}

/** How much of a list the library has, as a bar. */
function Meter({ s }: { s: ListSummary }) {
  const w = (v: number) => `${s.total ? (v / s.total) * 100 : 0}%`;
  return <span className="list-meter" aria-hidden="true"><i className="m-lib" style={{ width: w(s.library) }} /><i className="m-on" style={{ width: w(s.online) }} /></span>;
}

function NeteaseShelf({ devices, navigate, all = false }: { devices: Device[]; navigate: Nav; all?: boolean }) {
  const [lists, setLists] = useState<ListInfo[] | null>(null);
  const [linked, setLinked] = useState(false);
  const [adding, setAdding] = useState(false);
  const load = () => api.neteaseLists().then((r) => { setLists(r.lists); setLinked(r.linked); }).catch(() => setLists([]));
  useEffect(() => { load(); }, []);
  if (!lists || localPlayer() && !lists.length) return null;
  // On the front only once there is something, or an account to take from.
  if (!all && !lists.length && !linked) return null;
  const sub = (l: ListInfo) => l.sync_error ? '上次没刷新成' : `${n(l.trackCount)} 首`;
  return (
    <section className="shelf">
      <header className="shelf-head">
        <h2>网易云歌单{lists.length > 0 && <small className="num">{lists.length}</small>}</h2>
        {!localPlayer() && <button type="button" className="shelf-more" onClick={() => setAdding((v) => !v)} aria-expanded={adding}>{adding ? '收起' : '添加'}</button>}
      </header>
      {adding && <FollowNetease linked={linked} onDone={(l) => { load(); if (l) navigate(listHref(l)); }} />}
      {lists.length === 0 && !adding && <p className="muted">把网易云的歌单同步过来：只读，每天自动刷新，曲库有的歌放曲库的。</p>}
      {lists.length > 0 && (all
        ? <ul className="list-grid">{lists.map((l) => <ListTile key={l.guid} l={l} sub={sub(l)} devices={devices} navigate={navigate} />)}</ul>
        : <ul className="rail list-rail">{lists.slice(0, 12).map((l) => <ListTile key={l.guid} l={l} sub={sub(l)} devices={devices} navigate={navigate} />)}</ul>)}
    </section>
  );
}

function FollowNetease({ linked, onDone }: { linked: boolean; onDone: (l?: ListInfo) => void }) {
  const [link, setLink] = useState('');
  const [busy, setBusy] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [mine, setMine] = useState<NeteaseMineList[] | null>(null);
  useEffect(() => { if (linked) api.neteaseMine().then((r) => setMine(r.lists)).catch((e) => setError((e as ApiError).message)); }, [linked]);
  const follow = async (what: { link: string } | { liked: true }, key: string, open: boolean) => {
    setBusy(key); setError(null);
    try {
      const l = await api.neteaseFollow(what);
      if ('link' in what) setLink('');
      setMine((m) => m?.map((x) => (x.id === key || (key === 'liked' && x.liked) ? { ...x, followed: l.guid } : x)) ?? null);
      onDone(open ? l : undefined);
    } catch (e) { setError((e as ApiError).message); } finally { setBusy(''); }
  };
  return (
    <div className="follow glass">
      <form className="follow-link" onSubmit={(e) => { e.preventDefault(); if (link.trim()) follow({ link: link.trim() }, 'link', true); }}>
        <input type="text" value={link} onChange={(e) => setLink(e.target.value)} placeholder="网易云歌单的分享链接或 ID" aria-label="网易云歌单的分享链接或 ID" autoComplete="off" />
        <button className="btn btn-small" disabled={!link.trim() || !!busy}>{busy === 'link' ? <span className="spinner spinner-tiny" /> : '同步'}</button>
      </form>
      {error && <p className="follow-error" role="alert">{error}</p>}
      {linked ? (
        <>
          <p className="follow-note">已连接的网易云账号里的歌单：</p>
          {!mine && !error && <div className="boot"><span className="spinner" /></div>}
          {mine && <ul className="follow-mine">{mine.map((m) => (
            <li key={m.id}>
              <Cover cover={m.cover} title={m.name} />
              <span><b>{m.liked ? '我喜欢的音乐' : m.name}</b><small className="num">{n(m.count)} 首{!m.mine && m.owner ? `　${m.owner}` : ''}</small></span>
              {m.followed ? <span className="follow-done">已同步</span>
                : <button type="button" className="btn btn-quiet btn-small" disabled={!!busy} onClick={() => follow(m.liked ? { liked: true } : { link: m.id }, m.liked ? 'liked' : m.id, false)}>{busy === (m.liked ? 'liked' : m.id) ? <span className="spinner spinner-tiny" /> : '同步'}</button>}
            </li>
          ))}</ul>}
        </>
      ) : <p className="follow-note">在设置里连上网易云账号，就能直接从账号里挑，也能同步“我喜欢的音乐”。</p>}
      <p className="follow-note">只从网易云单向同步，每天刷新一次；这里只能看、不能改。</p>
    </div>
  );
}

const stateWord = (e: ListEntry, failed = false) => failed || e.why ? '放不了' : e.state === 'library' ? '曲库' : e.state === 'online' ? '' : '没找到';

function MixedEntries({ entries, collection, devices, navigate, list }: { entries: ListEntry[]; collection: Collection; devices: Device[]; navigate: Nav; list?: { id: string; name: string } }) {
  const player = usePlayOn(devices);
  const current = useOnNow(devices);
  const [pressed, setPressed] = useState('');
  // 只知道歌名的歌和榜单一样去核对：找到的显示原始平台和经过的服务器
  return <>
    <ol className="entries">{entries.map((e, i) => (
      <EntryRow key={e.ref} e={e} i={i} from={collection} devices={devices} navigate={navigate} list={list} ranked={false} current={current.get(e.track?.id ?? 0)} busy={pressed === e.ref} failed={false} onPlay={async () => {
        if (player.busy) return;
        setPressed(e.ref);
        try { await player.go({ collection, ref: e.ref }); } finally { setPressed(''); }
      }} />
    ))}</ol>
    {player.toast}
  </>;
}

/** A song of a synced list or a chart: a tap plays the list from it; one no platform has goes to a search. */
function EntryRow({ e, i, from, devices, ranked, navigate, onPlay, busy, failed, current, list }: { e: ListEntry; i: number; from: Collection; devices: Device[]; ranked: boolean; navigate: Nav; onPlay: () => void; busy: boolean; failed: boolean; current?: boolean; list?: { id: string; name: string } }) {
  const t = e.track;
  const src = e.state === 'online' && e.source && !e.by_name ? { source: e.source, origin: e.origin, key: e.key } : null;
  const state = failed || e.why ? 'failed' : e.state;
  const look = () => { lookFor(`${e.title} ${e.artist}`.trim()); navigate({ page: 'search' }); };
  const tap = (x: React.MouseEvent) => { if (!(x.target as Element).closest('a, button')) { if (e.state === 'missing') look(); else onPlay(); } };
  return (
    <li className={`entry is-${state} ${busy ? 'is-busy' : ''} ${current !== undefined ? 'on-now' : ''}`} aria-current={current !== undefined || undefined} onClick={tap}>
      {ranked && <span className="entry-rank num">{busy ? <span className="spinner spinner-tiny" /> : i + 1}</span>}
      <i className="entry-cover"><Cover cover={t?.cover ?? e.cover} title={e.title} artist={e.artist} /></i>
      <span className="entry-name">
        <button type="button" className="entry-play" onClick={() => (e.state === 'missing' ? look() : onPlay())} aria-label={`从《${e.title}》开始放`}><b>{current && <em className="eq" aria-hidden="true"><u /><u /><u /></em>}{e.title}</b></button>
        <small><Singers name={e.artist} to={(a) => `#/library/artist/${encodeURIComponent(a)}`} go={(a) => { if (!t) { look(); return; } navigate({ page: 'library', kind: 'artist', id: a }); }} />{e.locations?.length ? ` · ${e.locations.map((place) => place.name).join('、')}` : ''}{e.why && <em className="why"> · {e.why}，放的时候跳过</em>}</small>
      </span>
      <span className={`entry-state st-${state}`} title={e.why || (src ? sourceTooltip(src.source, src.origin, src.key) : undefined)}>
        {!failed && !e.why && src ? (
          <span className="entry-src">
            <SourceIcon name={src.source} origin={src.origin} keyHint={src.key} />
            <span>{sourceDisplayName(src.source, src.origin, src.key)}</span>
          </span>
        ) : stateWord(e, failed)}
      </span>
      <span className="num entry-len">{length(t?.duration_ms ?? e.duration_ms)}</span>
      <EntryMenu e={e} from={e.state === 'missing' ? null : { collection: from, ref: e.ref }} devices={devices} navigate={navigate} list={list} />
    </li>
  );
}

function FixedListPage({ id, devices, navigate }: { id: string; devices: Device[]; navigate: Nav }) {
  useEffect(() => { keepNext = true; }, []);
  const [d, setD] = useState<Awaited<ReturnType<typeof api.listDetail>> | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState('');
  const [said, setSaid] = useState<{ text: string; to?: Place } | null>(null);
  const [q, setQ] = useState('');
  const { shown, grow } = useGrow();
  const player = usePlayOn(devices);
  const [pressed, setPressed] = useState('');
  const [failed, setFailed] = useState<Set<string>>(new Set());
  const [only, setOnly] = useState(false);
  const chart = id.startsWith('chart:');
  // 搜索页点开的在线专辑、歌手：只读，读的是平台此刻的样子，不用同步也不能删。
  const shelf = id.startsWith('album:') ? 'album' : id.startsWith('artist:') ? 'artist' : null;
  const live = chart || !!shelf;
  const from: Collection = only ? { source: 'playlist', id, only: 'library' } : { source: 'playlist', id };
  const playFrom = async (e: ListEntry) => {
    if (player.busy) return;
    setPressed(e.ref);
    const ok = await player.go({ collection: from, ref: e.ref });
    setPressed('');
    if (!ok) setFailed((x) => new Set(x).add(e.ref));
  };
  const load = () => api.listDetail(id).then((r) => { setD(r); setError(null); }).catch((e) => setError((e as ApiError).message));
  useEffect(() => { load(); }, [id]);
  useBackdrop(d?.list.coverId ? songPicture({ title: d.list.name, cover: d.list.coverId }) : undefined);
  const sync = async () => {
    setBusy('sync'); setSaid(null);
    try { await api.listSync(id); await load(); setSaid({ text: '刷新好了' }); } catch (e) { setSaid({ text: (e as ApiError).message }); await load(); } finally { setBusy(''); }
  };
  const drop = async () => {
    if (!confirm(`不再同步“${d?.list.name}”？只删掉这里的副本，网易云那边不动。`)) return;
    setBusy('drop');
    try { await api.deleteList(id); navigate({ page: 'library', kind: 'playlists' }); } catch (e) { setSaid({ text: (e as ApiError).message }); setBusy(''); }
  };
  const save = async () => {
    const [, p, k] = id.split(':');
    setBusy('save'); setSaid(null);
    try { const r = await api.chartSave(p, k); setSaid({ text: `存好了：歌单“${r.list.name}”，${r.added} 首`, to: listHref(r.list) }); } catch (e) { setSaid({ text: (e as ApiError).message }); } finally { setBusy(''); }
  };
  const k = q.trim().toLowerCase();
  const all = (d?.entries ?? []).map((e, i) => ({ e, i })).filter(({ e }) => (!only || e.state === 'library') && (!k || `${e.title} ${e.artist} ${e.album ?? ''}`.toLowerCase().includes(k)));
  // 刚试过放不了的留在原位，标出来；在线哪里都没有的收到最后。
  const can = all.filter(({ e }) => e.state !== 'missing' || e.why), cannot = all.filter(({ e }) => e.state === 'missing' && !e.why);
  const dead = (d?.entries ?? []).filter((e) => e.why).length;
  const l = d?.list, s = d?.summary;
  return (
    <article className="artist">
      <Back navigate={navigate} />
      {error && <Notice tone="error" title={error} />}
      {!d && !error && <div className="boot"><span className="spinner" /></div>}
      {l && s && <>
        <header className="fixed-head">
          {shelf ? <section className={`list-art ${shelf === 'artist' ? 'is-artist' : ''}`}><Cover className={shelf === 'artist' ? 'round' : undefined} cover={l.coverId} title={l.name} artist={l.from} size={600} lookup={false} /></section>
            : !chart && <EditableListCover id={l.guid} cover={l.coverId} title={l.name} />}
          <div>
            <p className="fixed-kind">{shelf === 'album' ? `在线专辑${l.from ? ` · ${l.from}` : ''}` : shelf === 'artist' ? '在线歌手 · 最热的在前' : chart ? '榜单 · 只读' : `网易云${l.liked ? ' · 我喜欢的音乐' : ''} · 只读`}</p>
            <h1>{l.name}</h1>
            <SumLine s={s} />
            <Meter s={s} />
            <p className="fixed-when">{shelf ? `曲目来自${sourceDisplayName(l.source, undefined, id.split(':').slice(2).join(':')) || '在线平台'}；曲库有的放曲库的，放不了的换一家在线音源` : chart ? `${ago(l.synced_ms)}读的，半小时更新一次` : `${l.synced_ms ? `${ago(l.synced_ms)}同步` : '还没同步'}，每天自动刷新`}</p>
            <div className="fixed-acts">
              {s.library + s.online > 0 && <Play what={{ collection: from }} title={l.name} devices={devices} label={only ? `播放这 ${s.library} 首` : `${chart ? '播放全榜' : '播放全部'} ${s.library + s.online} 首`} ordered={chart ? '按名次' : shelf === 'artist' ? '按热度' : '按顺序'} />}
              {s.library > 0 && s.library < s.library + s.online && <button type="button" className="btn btn-quiet btn-small" aria-pressed={only} onClick={() => setOnly(!only)}>{only ? '看全部' : '只看曲库有的'}</button>}
              {!localPlayer() && !live && <button type="button" className="btn btn-quiet btn-small" disabled={!!busy} onClick={sync}>{busy === 'sync' ? <span className="spinner spinner-tiny" /> : '现在刷新'}</button>}
              {chart && <button type="button" className="btn btn-quiet btn-small" disabled={!!busy} onClick={save}>{busy === 'save' ? <span className="spinner spinner-tiny" /> : '存成歌单'}</button>}
              {!localPlayer() && s.library < s.total && <a className="btn btn-quiet btn-small" href={`/api/lists/${encodeURIComponent(id)}/missing.csv`} download>导出曲库没有的</a>}
              {!localPlayer() && !live && <button type="button" className="btn btn-quiet btn-small" disabled={!!busy} onClick={drop}>不再同步</button>}
            </div>
          </div>
        </header>
        {!live && <RandomRule id={l.guid} excluded={!!d?.random_excluded} />}
        {shelf === 'artist' && <OnlineAlbums source={id.split(':')[1]} id={id.split(':').slice(2).join(':')} navigate={navigate} />}
        {shelf === 'artist' && <h2 className="fixed-songs">热门歌曲</h2>}
        {l.sync_error && <Notice tone="warn" title="上次刷新没成，先用着之前同步的">{l.sync_error}</Notice>}
        {said && <Notice tone="info" title={said.text}>{said.to && <div className="notice-actions"><button className="btn btn-small" onClick={() => navigate(said.to!)}>去看看</button></div>}</Notice>}
        {dead > 0 && <Notice tone="info" title={`有 ${dead} 首刚试过放不了，放的时候会自动跳过`}>多是会员歌，或者平台下架了，别家也找不到。半天后会再试；点那一首可以去搜别的版本，补进曲库也能放。</Notice>}
        {s.total > 30 && <Filter q={q} setQ={setQ} label="在这里面找" />}
        <ol className="entries">{can.slice(0, shown).map(({ e, i }) => <EntryRow key={i} e={e} i={i} from={from} ranked={chart} devices={devices} navigate={navigate} onPlay={() => playFrom(e)} busy={pressed === e.ref} failed={failed.has(e.ref)} />)}</ol>
        {player.toast}
        {shown < can.length && <More onMore={grow} />}
        {cannot.length > 0 && (
          <details className="entries-out">
            <summary>暂时放不了的 <span className="num">{cannot.length}</span> 首</summary>
            <p className="muted">在线的平台都找不到能放的版本。补进曲库就能放，或者点放大镜去搜一下。</p>
            <ol className="entries">{cannot.map(({ e, i }) => <EntryRow key={i} e={e} i={i} from={from} ranked={chart} devices={devices} navigate={navigate} onPlay={() => playFrom(e)} busy={false} failed={false} />)}</ol>
          </details>
        )}
        {k && !all.length && <p className="muted">没有找到。</p>}
      </>}
    </article>
  );
}
