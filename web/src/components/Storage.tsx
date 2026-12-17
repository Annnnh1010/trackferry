import { useCallback, useEffect, useState, type ReactNode } from 'react';
import { api, ApiError, type AcquireDirInfo, type SpaceKind, type StorageStatus } from '../api';
import { timeAgo } from '../copy';
import { Pick } from './Pick';
import { SourceIcon } from './SourceIcon';
import { sourceDisplayName } from '../route';
import { DiskIcon, openSetting, Setting, type Light } from './Setting';
import './storage.css';

export function size(bytes: number) {
  const mb = bytes / 2 ** 20;
  if (mb < 1) return bytes ? '不到 1 MB' : '0 MB';
  return mb < 1024 ? `${Math.round(mb)} MB` : `${+(mb / 1024).toFixed(1)} GB`;
}

/** The cache's limit that is none. */
export const NO_LIMIT = -1;

type Part = SpaceKind | 'songs' | 'saved';
type Place = 'data' | 'cache';
const placeName: Record<Place, string> = { data: '数据目录', cache: '缓存目录' };
const parts: Record<Part, { name: string; what: string }> = {
  songs: { name: '线上听过的歌', what: '音箱放满 20 秒的线上歌整首存一份，下次直接从这里放。关掉会清掉已存的' },
  mp3: { name: '转码的文件', what: '无损歌转成的 MP3 / AAC，下次直接用；清掉只是要重新转' },
  covers: { name: '线上封面', what: '线上的歌、补全来的专辑封面图片，原图存一份，页面和音箱都从这里取' },
  thumbs: { name: '曲库小封面', what: '曲库页列表用的缩小图，从歌曲文件里的封面做出来；清掉后翻到时再做' },
  db: { name: '数据库', what: '设置、播放记录、曲库目录、收藏和歌单都在这一个文件里。不是缓存，不算进上限，不能清' },
  saved: { name: '转存的歌', what: '从音乐服务器转存进曲库的歌，是你自己的文件，不算缓存，不会被清理' },
};

const GB = 1024;
const limits = [512, GB, 2 * GB, 4 * GB, 5 * GB, 10 * GB, 20 * GB, 50 * GB];

/**
 * 数据目录里存了哪些东西、各占多少、放在哪块盘：线上听过的歌、转码、封面、缩略图、数据库。
 * 除数据库外都是缓存，共用一个上限：超了先删最久没用的，不分是哪一种。
 * 最上面一条按种类分色的总量条；下面是两块盘各剩多少；再往下每种一行，能清的、能换位置的就地改。
 */
const goTo = (id: string) => { openSetting(id); requestAnimationFrame(() => document.getElementById(`set-${id}`)?.scrollIntoView({ behavior: 'smooth', block: 'start' })); };

export function StorageCard({ onLight }: { onLight: (l: Light) => void }) {
  const [s, setS] = useState<StorageStatus | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [sure, setSure] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [saved, setSaved] = useState<AcquireDirInfo | null>(null);
  const load = useCallback(() => api.storage().then(setS).catch((e) => setError((e as ApiError).message)), []);
  useEffect(() => { load(); api.acquire().then((o) => setSaved(o.status)).catch(() => {}); }, [load]);
  const songs = s?.songs ?? null;
  const light: Light | null = !s ? null : songs?.fallback ? 'warn' : 'ok';
  useEffect(() => { if (light) onLight(light); }, [light, onLight]);

  const run = async (by: Promise<unknown>) => {
    setBusy(true);
    try {
      await by;
      setSure(null);
      setError(null);
      await load();
    } catch (e) {
      setError((e as ApiError).message);
    } finally {
      setBusy(false);
    }
  };
  const clear = (kind: SpaceKind | 'songs', has: boolean): ReactNode => !has ? null : sure === kind
    ? <span className="kept-sure"><button className="btn btn-small btn-danger" disabled={busy} onClick={() => run(api.clearStorage(kind))}>确定清空</button><button className="btn btn-small btn-quiet" onClick={() => setSure(null)}>取消</button></span>
    : <button className="btn btn-small btn-quiet" onClick={() => setSure(kind)}>清空</button>;

  if (!s) return <Setting id="storage" icon={<DiskIcon />} title="缓存与空间">{error ? <p className="field-error">{error}</p> : <span className="spinner" />}</Setting>;

  const n = (v: number) => v.toLocaleString('zh-CN');
  const off = !songs || !songs.on;
  const last = songs?.last;
  const limit = s.limit_mb > 0 ? s.limit_mb * 2 ** 20 : 0;
  const limitChoices = [...new Set([...limits, ...(s.limit_mb > 0 ? [s.limit_mb] : [])])].sort((a, b) => a - b);
  const cached: { kind: Part; bytes: number }[] = [
    ...(songs ? [{ kind: 'songs' as Part, bytes: songs.bytes }] : []),
    ...s.parts.filter((p) => p.kind !== 'db').map((p) => ({ kind: p.kind as Part, bytes: p.bytes })),
  ];
  const scale = Math.max(limit, s.used_bytes, 1);
  const pct = limit ? Math.min(100, Math.round(s.used_bytes / limit * 100)) : 0;
  const db = s.parts.find((p) => p.kind === 'db');
  const mp3 = s.parts.find((p) => p.kind === 'mp3');
  const pkg = s.cache_dir?.by === 'package';
  const mount = s.cache_dir?.by === 'mount';
  // 不能在这页换的，说清楚为什么、去哪换
  const fixed = (kind: Part): string => {
    if (kind === 'db') return '固定在数据目录';
    if (pkg) return '跟着飞牛应用设置里的缓存目录';
    if (s.packaged) return '在飞牛应用设置里选了缓存目录后放到那里';
    if (kind === 'covers' || kind === 'thumbs') return '固定在数据目录';
    return mount ? '固定在数据目录' : '给容器挂 /cache 后能选';
  };
  const songsAt: Place = s.songs_place?.place ?? 'data';
  const missed: Place = songsAt === 'cache' ? 'data' : 'cache';
  const savedPlace = saved?.places?.find((p) => p.id === saved.place);
  // 两块盘上各放了什么
  const holds = (at: Place) => [
    ...(at === 'data' ? ['数据库和设置'] : []),
    ...(songs && songsAt === at ? [parts.songs.name] : []),
    ...s.parts.filter((p) => p.kind !== 'db' && p.place === at).map((p) => parts[p.kind as Part].name),
  ];
  const tip = pkg
    ? '听过的歌、转码的文件可以在下面选放缓存目录还是数据目录；封面跟着缓存目录。要换缓存目录：应用中心 → TrackFerry → 应用设置，改完重启应用。'
    : s.packaged
      ? '缓存现在和数据库放在一起。想放到别的盘：应用中心 → TrackFerry → 应用设置里选缓存目录，并在「授权目录」给它读写，重启应用。'
      : mount
        ? '听过的歌、转码的文件可以在下面选放缓存目录还是数据目录；封面和数据库固定在数据目录。'
        : '缓存现在和数据库放在一起。想放到别的盘：给容器挂一个目录到 /cache，重启后听过的歌、转码的文件就能选放哪。';

  return (
    <Setting id="storage" icon={<DiskIcon />} title="缓存与空间" light={light ?? 'off'} state={limit ? `${pct}%` : size(s.used_bytes)}
      says={songs?.fallback ? `${placeName[missed]}写不进去，听过的歌暂时存在${placeName[songsAt]}` : `缓存用了 ${size(s.used_bytes)}，${s.limit_mb === NO_LIMIT ? '不限大小' : `上限 ${size(limit)}`}`}>

      <div className="sto-sum">
      <div className="sto-hero">
        <div className="sto-total">
          <span className="sto-big num">{size(s.used_bytes)}</span>
          <span className="sto-of">{limit ? <>共 {size(limit)} 上限 · 已用 <b className="num">{pct}%</b></> : '不限大小，磁盘只剩 1 GB 时不再存新的'}</span>
        </div>
        <Pick label="缓存上限" value={s.limit_mb} onPick={(mb) => run(api.setCacheLimit(mb))}
          choices={[...limitChoices, NO_LIMIT].map((m) => ({ value: m, label: m === NO_LIMIT ? '不限' : `上限 ${size(m * 2 ** 20)}` }))} />
      </div>
      <div className="sto-bar" role="img" aria-label={cached.map((c) => `${parts[c.kind].name} ${size(c.bytes)}`).join('，')}>
        {cached.map((c) => c.bytes > 0 && <i key={c.kind} className={`sto-c-${c.kind}`} style={{ width: `${c.bytes / scale * 100}%` }} title={`${parts[c.kind].name} ${size(c.bytes)}`} />)}
      </div>
      <ul className="sto-legend">
        {cached.map((c) => <li key={c.kind}><i className={`sto-c-${c.kind}`} />{parts[c.kind].name}<span className="num">{size(c.bytes)}</span></li>)}
      </ul>
      <p className="sto-rule">这几样共用一个上限，超了先删最久没用的，不分是哪一种；十分钟内刚用过的不删。数据库不算在内。</p>
      </div>

      <div className="sto-disks">
        <Disk name="数据目录" path={s.data.dir} free={s.data.free_bytes} total={s.data.disk_bytes} state="ok" note={holds('data').join('、')} />
        {s.cache_dir
          ? <Disk name="缓存目录" path={s.cache_dir.dir} free={s.cache_dir.free_bytes} total={s.cache_dir.disk_bytes} state={songs?.fallback && missed === 'cache' ? 'bad' : 'ok'}
              note={(missed === 'cache' && songs?.fallback) || holds('cache').join('、') || '现在没放东西'} />
          : songs?.fallback
            ? <Disk name="缓存目录" path="/cache" state="bad" note={songs.fallback} />
            : null}
      </div>
      <p className="sto-where">{tip}</p>

      <ul className="sto-parts">
        {songs && (
          <Row kind="songs" sum={off ? '不存' : `${n(songs.songs)} 首 · ${size(songs.bytes)}`} where={songs.folder} at={songsAt}
            how={s.songs_place?.can_cache ? undefined : fixed('songs')}
            acts={<>
              <label className="switch"><input type="checkbox" role="switch" checked={!off} disabled={busy} aria-label="听过的歌留一份" onChange={(e) => run(api.setCacheSongs(e.target.checked))} /><span /></label>
              {s.songs_place?.can_cache && <Pick label="听过的歌放在" value={s.songs_place.place} onPick={(v) => run(api.setSongsPlace(v))}
                choices={[{ value: 'cache', label: '放缓存目录' }, { value: 'data', label: '放数据目录' }]} />}
              {clear('songs', songs.songs > 0)}
            </>}>
            {!off && songs.by && Object.keys(songs.by).length > 0 && (
              <ul className="sto-by" aria-label="各来源存了多少">
                {Object.entries(songs.by).sort((a, b) => b[1].bytes - a[1].bytes).map(([src, t]) => (
                  <li key={src}><SourceIcon name={src} /><span>{sourceDisplayName(src)}</span><span className="num">{n(t.songs)} 首 · {size(t.bytes)}</span></li>
                ))}
              </ul>
            )}
            {s.songs_place?.can_cache && <p className="sto-fine">换地方后，原来存的歌会删掉，再听到时重新存。</p>}
            {!off && <p className={`sto-last ${last && !last.ok ? 'warn' : ''}`}>{last ? `最近一次（${timeAgo(new Date(last.at_ms).toISOString())}）：${last.ok ? `存下了《${last.title}》` : `《${last.title}》没存，${last.reason}`}` : '这次启动后还没有要存的歌'}</p>}
            {!off && <p className="sto-fine">缓存的歌只供家里自己听，请勿传播。版权归词曲作者、唱片公司和平台所有，请支持正版。</p>}
          </Row>
        )}
        {mp3 && (
          <Row kind="mp3" sum={`${n(mp3.files)} 个 · ${size(mp3.bytes)}`} where={mp3.path} at={mp3.place}
            how={mp3.movable ? undefined : fixed('mp3')}
            acts={<>
              {mp3.movable && <Pick label="转码的文件放在" value={mp3.place} onPick={(v) => run(api.setTranscodePlace(v))}
                choices={[{ value: 'cache', label: '放缓存目录' }, { value: 'data', label: '放数据目录' }]} />}
              {mp3.clearable && clear('mp3', mp3.files > 0)}
            </>}>
            {mp3.movable && <p className="sto-fine">换地方后，原来转好的会删掉，用到时再转。</p>}
          </Row>
        )}
        {s.parts.filter((p) => p.kind === 'covers' || p.kind === 'thumbs').map((p) => (
          <Row key={p.kind} kind={p.kind} sum={`${n(p.files)} 个 · ${size(p.bytes)}`} where={p.path} at={p.place} how={fixed(p.kind)} acts={p.clearable ? clear(p.kind, p.files > 0) : null} />
        ))}
        {savedPlace && saved && (
          <Row kind="saved" sum={`${n(saved.downloaded_files)} 首 · ${size(saved.downloaded_bytes)}`} where={saved.effective_dir || savedPlace.root} label={savedPlace.label}
            how="在「转存」里选" acts={<button type="button" className="btn btn-small btn-quiet" onClick={() => goTo('acquire')}>去转存设置</button>} />
        )}
        {db && <Row kind="db" sum={size(db.bytes)} where={db.path} at="data" how={fixed('db')} acts={null} />}
      </ul>
      {error && <p className="field-error">{error}</p>}
    </Setting>
  );
}

/** 一块盘：路径、剩多少、挂没挂上。 */
function Disk({ name, path, free, total, state, note }: { name: string; path: string; free?: number; total?: number; state: 'ok' | 'bad'; note: string }) {
  const used = total ? 1 - (free ?? 0) / total : 0;
  return (
    <div className={`sto-disk is-${state}`}>
      <div className="sto-disk-head"><b>{name}</b><em className={`tag ${state === 'ok' ? 'tag-ok' : 'tag-bad'}`}>{state === 'ok' ? '在用' : '写不进去'}</em></div>
      <code>{path}</code>
      {total ? <>
        <span className="sto-disk-meter"><i style={{ width: `${Math.min(100, used * 100)}%` }} /></span>
        <small className="num">剩 {size(free ?? 0)}，共 {size(total)}</small>
      </> : null}
      <small>{note}</small>
    </div>
  );
}

/** 一种存的东西：名字、多少、在哪，说明折起来，能做的事放右边。 */
function Row({ kind, sum, where, at, label, how, acts, children }: { kind: Part; sum: string; where: string; at?: Place; label?: string; how?: string; acts: ReactNode; children?: ReactNode }) {
  const tag = label ?? (at ? placeName[at] : '');
  return (
    <li className="sto-part">
      <div className="sto-part-head">
        <i className={`sto-dot sto-c-${kind}`} aria-hidden="true" />
        <b>{parts[kind].name}</b>
        {tag && <em className={`sto-at ${at === 'cache' ? 'is-cache' : ''}`}>{tag}</em>}
        <span className="num">{sum}</span>
      </div>
      <details className="sto-what">
        <summary>这是什么 · <code>{where}</code></summary>
        <p>{parts[kind].what}。</p>
      </details>
      {children}
      {how && <p className="sto-fine sto-how">{how}</p>}
      {acts && <div className="sto-acts">{acts}</div>}
    </li>
  );
}
