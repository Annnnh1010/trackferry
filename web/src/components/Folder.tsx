import { useCallback, useEffect, useState } from 'react';
import { api, ApiError, reportOf, songsIn, type LibrarySources, type LibraryStatus, type MusicFolder, type RootReport } from '../api';
import { SOURCES_CHANGED, sourcesChanged } from './Feiniu';
import { Notice } from './Notice';
import { Pick } from './Pick';
import { Setting, type Light } from './Setting';
import { SourceIcon } from './SourceIcon';
import { clock, day } from '../copy';

const n = (value: number) => value.toLocaleString('zh-CN');
const scanIntervals = [
  { value: 15, label: '每 15 分钟' },
  { value: 30, label: '每 30 分钟' },
  { value: 60, label: '每 1 小时' },
  { value: 180, label: '每 3 小时' },
  { value: 360, label: '每 6 小时' },
  { value: 720, label: '每 12 小时' },
  { value: 1440, label: '每 24 小时' },
  { value: 0, label: '关' },
];

/** The mounted music folder: a source of the library, alone or with music servers. */
export function FolderCard({ onLight }: { onLight: (l: Light) => void }) {
  const [lib, setLib] = useState<LibraryStatus | null>(null);
  const [folder, setFolder] = useState<MusicFolder | null>(null);
  const [use, setUse] = useState<LibrarySources | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [flip, setFlip] = useState<boolean | null>(null);

  const load = useCallback(async () => {
    try {
      const l = await api.library();
      setLib({ ...l.library, every_minutes: l.every_minutes });
      setFolder(l.folder ?? null);
      setUse(l.use ?? null);
      setError(null);
    } catch (e) {
      setError((e as ApiError).message);
    }
  }, []);
  const running = lib?.running ?? false;
  useEffect(() => {
    load();
    const t = setInterval(() => { if (!document.hidden) load(); }, running ? 1500 : 20000);
    return () => clearInterval(t);
  }, [load, running]);
  useEffect(() => {
    addEventListener(SOURCES_CHANGED, load);
    return () => removeEventListener(SOURCES_CHANGED, load);
  }, [load]);

  const packaged = use?.folder_why === 'packaged';
  const notDocker = use?.folder_why === 'not_docker';
  const serving = !!use?.folder;
  const missing = !folder || folder.error === 'missing' || use?.folder_why === 'missing';
  const empty = !missing && folder!.readable && folder!.top_level_entries === 0;
  const last = reportOf(lib?.last, 'files');
  const report = running && reportOf(lib?.progress, 'files') || last;
  const many = (use?.order.length ?? 0) > 1;
  const own = many ? songsIn(last) : lib?.tracks ?? 0;
  const roots = report?.roots ?? [];
  const affected = roots.filter((root) => root.unreadable > 0 || root.damaged > 0 || root.error).length;
  const light: Light | null = !lib || !use ? null
    : !serving ? 'off'
    : missing || empty ? 'warn'
    : !folder!.readable ? 'bad'
    : affected > 0 || !folder!.read_only ? 'warn' : 'ok';
  useEffect(() => { if (light) onLight(light); }, [light, onLight]);

  if (!lib || !use) return <Setting id="folder" icon={<SourceIcon name="folder" />} title="音乐文件夹">{error ? <Notice tone="error" title={error} /> : <span className="spinner" />}</Setting>;
  const scan = async () => {
    setBusy(true);
    try { await api.scanLibrary(); await load(); } catch (e) { setError((e as ApiError).message); } finally { setBusy(false); }
  };
  const forget = async () => {
    if (!confirm(`把曲库里来自文件夹的 ${n(own)} 首歌清掉？文件夹挂回来后重新扫描会再读进来。`)) return;
    setBusy(true);
    try { await api.forgetEmpty(); await load(); } catch (e) { setError((e as ApiError).message); } finally { setBusy(false); }
  };
  const every = async (m: number) => {
    setLib((x) => x && { ...x, every_minutes: m });
    try { await api.setEvery(m); } catch (e) { setError((e as ApiError).message); }
  };
  const toggle = async (next: boolean) => {
    setError(null);
    setFlip(next);
    setBusy(true);
    try {
      await api.setLibrarySource('folder', next);
      await load();
      sourcesChanged();
    } catch (e) {
      setError((e as ApiError).message);
    } finally {
      setFlip(null);
      setBusy(false);
    }
  };
  const on = flip ?? serving;
  // 开不了的三种情况，各说各的原因；开关灰掉，原因就写在标题下面。文件夹可以和服务器一起开。
  const locked = packaged || notDocker || missing;
  const state = packaged ? '应用包里用不了'
    : notDocker ? '仅限 Docker'
    : missing ? '没有挂载'
    : !serving ? '已关'
    : !folder!.readable ? '读不了'
    : empty ? '目录是空的'
    : running ? '正在扫描'
    : `${n(own)} 首`;
  const says = packaged ? '飞牛应用包读不到 NAS 上的文件夹，曲库请用上面的音乐服务器'
    : notDocker ? '音乐文件夹只在 Docker 部署里能用：在 compose.yaml 里挂上音乐文件夹后打开'
    : missing ? '只有 Docker 部署、在 compose.yaml 里挂上音乐文件夹后才能打开'
    : !serving ? '打开后扫描挂进来的音乐文件夹，读标签、封面和歌词'
    : !folder!.readable ? '目录在，但程序没有读取权限'
    : empty ? '已经挂上，放歌进去就会扫到'
    : undefined;
  const none = use.order.length === 0;

  return (
    <Setting id="folder" icon={<SourceIcon name="folder" />} title="音乐文件夹" light={light ?? 'off'} state={state} says={says}
      toggle={{ on, onToggle: toggle, disabled: locked && !on, busy: busy && flip !== null, label: on ? '关掉音乐文件夹' : '用音乐文件夹当曲库' }}
      aside={<>
        {missing && !packaged && !notDocker && (
          <details className="howto howto-fold">
            <summary>怎么挂载音乐文件夹</summary>
            <p>在 compose.yaml 的 volumes 里加一行（改成你的路径，末尾的 <code>:ro</code> 别删），再执行 <code>docker compose up -d</code>：</p>
            <pre>{'- /vol1/1000/Music:/music:ro'}</pre>
            <p className="hint">有几个文件夹就分别挂到 /music 下的不同名字，比如 /vol2/1000/Live:/music/现场:ro，每个会单独统计。</p>
          </details>
        )}
        {none && <p className="st-note">曲库的来源都关着：曲库现在是空的，点歌只会去线上找。</p>}
        {error && <p className="field-error" role="alert">{error}</p>}
      </>}>
      {serving && empty && own > 0 && lib.empty_since ? (
        <Notice tone="warn" title={`曲库里还留着 ${n(own)} 首文件夹里的歌`}>
          <p>{day(lib.empty_since)} {clock(lib.empty_since).slice(0, 5)} 起这个文件夹就读不到歌了。可能是网络共享掉线，所以先不删；连续 24 小时都是空的才自动清掉。确实不要了可以现在清。</p>
          <div className="notice-actions"><button className="btn btn-small" disabled={busy || running} onClick={forget}>现在清掉</button></div>
        </Notice>
      ) : null}
      {serving && folder && !missing && !empty && (
        <>
          {!folder.readable && <Notice tone="error" title="程序读不了这个文件夹"><p>{folder.error}。确认挂载的目录对容器的运行身份（PUID/PGID）可读。</p></Notice>}
          {folder.readable && !folder.read_only && <Notice tone="warn" title="挂载成了可写"><p>TrackFerry 不会改动你的音乐，但建议在挂载路径末尾加上 :ro。</p></Notice>}
          <div className="folder-scan">
            <div className="folder-toolbar">
              <div className="folder-interval">
                <span>自动扫描</span>
                <Pick label="自动扫描" value={lib.every_minutes ?? 360} choices={scanIntervals} onPick={every} />
              </div>
              {folder.readable && (
                <button type="button" className="btn" disabled={running || busy} onClick={scan}>
                  {running ? <><span className="spinner spinner-tiny" />正在扫描</> : '立即扫描'}
                </button>
              )}
            </div>
            <div className="folder-meta num">
              {running && <span>已读 {n(many ? songsIn(report) : lib.seen)} 首</span>}
              <span>{many ? '合并曲库共 ' : ''}{n(lib.artists)} 位歌手</span>
              {!running && last?.finished_ms ? <span>最近扫描 {day(last.finished_ms)} {clock(last.finished_ms).slice(0, 5)}</span> : null}
              {!running && last && last.added > 0 ? <span>新读到 {n(last.added)} 首</span> : null}
            </div>
          </div>
          {last?.error && <p className="field-error">{last.error}</p>}
          <div className="folder-details">
            {roots.length > 0 && <ScanDetails roots={roots} affected={affected} />}
            <details className="st-more">
              <summary>文件夹信息</summary>
              <dl className="kv">
                <div><dt>容器里的路径</dt><dd className="mono">{folder.path}</dd></div>
                <div><dt>读取内容</dt><dd>曲目标签、内嵌封面、同目录的封面图片和 .lrc 歌词</dd></div>
                <div><dt>支持格式</dt><dd>MP3、FLAC、M4A、AAC、OGG、WAV</dd></div>
                <div><dt>专辑分组</dt><dd>按专辑名分。同名专辑看专辑艺术家，没写就看是否在同一文件夹。</dd></div>
                <div><dt>自动扫描</dt><dd>只读新增或改过的文件。目录读不了时，会保留该目录已收录的歌曲。</dd></div>
              </dl>
            </details>
          </div>
        </>
      )}
    </Setting>
  );
}

function ScanDetails({ roots, affected }: { roots: RootReport[]; affected: number }) {
  const [query, setQuery] = useState('');
  const term = query.trim().toLowerCase();
  const filtered = term ? roots.filter((root) => (root.name || '根目录').toLowerCase().includes(term)) : roots;

  return (
    <details className="st-more">
      <summary>
        <span>扫描明细</span>
        <small>{n(roots.length)} 个目录</small>
        {affected > 0 && <small className="folder-warning">{n(affected)} 个需检查</small>}
      </summary>
      {roots.length > 8 && (
        <input className="folder-search" type="search" aria-label="搜索目录" placeholder="搜索目录"
          value={query} onChange={(event) => setQuery(event.target.value)} />
      )}
      {filtered.length > 0 ? (
        <div className="folder-roots" role="region" aria-label="已扫描目录" tabIndex={0} key={term}>
          <ul role="list">
            {filtered.map((root) => (
              <li key={root.name}>
                <div className="folder-root">
                  <b>{root.name || '根目录'}</b>
                  <span className="num">{n(root.tracks)} 首</span>
                </div>
                {root.by_name > 0 && <small>{n(root.by_name)} 首没有标签，按文件名认</small>}
                {root.unreadable > 0 && <small className="folder-warning">{n(root.unreadable)} 个没有读取权限</small>}
                {root.damaged > 0 && <small className="folder-warning">{n(root.damaged)} 个内容认不出</small>}
                {root.error && <small className="folder-warning">{root.error}</small>}
                {!!root.samples?.length && (
                  <details className="folder-samples">
                    <summary>查看问题路径</summary>
                    <ul>{root.samples.map((path) => <li key={path} className="mono">{path}</li>)}</ul>
                  </details>
                )}
              </li>
            ))}
          </ul>
        </div>
      ) : <p role="status">没有匹配的目录</p>}
    </details>
  );
}
