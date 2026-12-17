import { useEffect, useState } from 'react';
import { api, ApiError, type AcquireLayout, type AcquireOverview, type AcquireSettings } from '../api';
import { AcquireQueue, acquireChanged, downloadIcon, isTaskActive, useAcquire } from './Acquire';
import { Pick } from './Pick';
import { Setting, type Light } from './Setting';
import { size } from './Storage';
import { SourceIcon } from './SourceIcon';
import './acquire.css';

const layouts: { value: AcquireLayout; label: string; sample: string }[] = [
  { value: 'flat', label: '歌手 - 歌名', sample: '周杰伦 - 晴天.flac' },
  { value: 'title_first', label: '歌名 - 歌手', sample: '晴天 - 周杰伦.flac' },
  { value: 'artist_dir', label: '歌手 / 歌手 - 歌名', sample: '周杰伦/周杰伦 - 晴天.flac' },
  { value: 'nested', label: '歌手 / 专辑 / 歌手 - 歌名', sample: '周杰伦/叶惠美/周杰伦 - 晴天.flac' },
  { value: 'track_nested', label: '歌手 / 专辑 / 曲号 - 歌名', sample: '周杰伦/叶惠美/03 - 晴天.flac' },
];

/** 一行开关：标题加一句说明。 */
function Toggle({ on, busy, onChange, title, says }: { on: boolean; busy: boolean; onChange: (v: boolean) => void; title: string; says: string }) {
  return (
    <label className="acq-opt">
      <span><b>{title}</b><small>{says}</small></span>
      <span className="switch"><input type="checkbox" role="switch" checked={on} disabled={busy} onChange={(e) => onChange(e.target.checked)} aria-label={title} /><span /></span>
    </label>
  );
}

/** 两三个选项里挑一个，选项旁边写清楚会怎样。 */
function Choose<T extends string>({ value, busy, onPick, label, choices }: { value: T; busy: boolean; onPick: (v: T) => void; label: string; choices: { value: T; label: string }[] }) {
  return (
    <div className="segmented acq-seg" role="radiogroup" aria-label={label}>
      {choices.map((c) => (
        <button key={c.value} type="button" role="radio" aria-checked={value === c.value} className={`seg ${value === c.value ? 'on' : ''}`} disabled={busy} onClick={() => onPick(c.value)}>{c.label}</button>
      ))}
    </div>
  );
}

/**
 * 转存：把 Subsonic 服务器上找到的歌存进曲库目录，写好标签、封面和歌词，
 * 再通知曲库服务器扫描；收藏和曲库歌单里的在线歌在入库后写回服务器。
 */
export function AcquireCard({ onLight }: { onLight: (l: Light) => void }) {
  const { overview, setOverview } = useAcquire(true);
  const [busy, setBusy] = useState(false);
  const [acting, setActing] = useState<'' | 'scan' | 'retry'>('');
  const [err, setErr] = useState<string | null>(null);
  const [note, setNote] = useState<string | null>(null);
  const [subdir, setSubdir] = useState<string | null>(null);

  const status = overview?.status;
  const light: Light = !status ? 'off' : status.ready ? 'ok' : status.mounted && !status.writable ? 'bad' : status.mounted ? 'warn' : 'off';
  useEffect(() => { if (overview) onLight(light); }, [overview, light, onLight]);

  if (!overview || !status) {
    return <Setting id="acquire" icon={downloadIcon} title="转存" says="把音乐服务器上的歌存进自己的曲库" />;
  }
  const { settings, tasks } = overview;
  const failed = tasks.filter((t) => t.status === 'failed').length;
  const active = tasks.filter(isTaskActive).length;

  const update = async (patch: Partial<AcquireSettings>) => {
    if (busy) return;
    setBusy(true);
    setErr(null);
    const was = settings;
    const next: AcquireSettings = { ...settings, ...patch };
    setOverview((cur: AcquireOverview | null) => cur && { ...cur, settings: next });
    try {
      setOverview(await api.saveAcquireSettings(next));
    } catch (e) {
      setOverview((cur: AcquireOverview | null) => cur && { ...cur, settings: was });
      setErr((e as ApiError).message);
    } finally {
      setBusy(false);
    }
  };
  const saveSubdir = () => {
    if (subdir === null) return;
    const v = subdir.trim();
    setSubdir(null);
    if (v !== settings.subdir) void update({ subdir: v });
  };
  const scan = async () => {
    setActing('scan');
    setErr(null);
    setNote(null);
    try {
      const r = await api.scanAcquire();
      setOverview(r.overview);
      setNote('已通知曲库服务器扫描，新歌一般几十秒内出现在曲库里');
    } catch (e) {
      setErr((e as ApiError).message);
    } finally {
      setActing('');
    }
  };
  const retry = async (id = '') => {
    setActing('retry');
    setErr(null);
    setNote(null);
    try {
      const r = await api.retryAcquire(id);
      setOverview(r.overview);
      acquireChanged();
    } catch (e) {
      setErr((e as ApiError).message);
    } finally {
      setActing('');
    }
  };
  const clear = async () => {
    try { setOverview((await api.clearAcquireTasks()).overview); } catch (e) { setErr((e as ApiError).message); }
  };

  const state = status.ready ? (active ? `${active} 首处理中` : '可用') : !status.place ? '没选位置' : !status.mounted ? '没挂载' : !status.writable ? '写不进去' : '没有可用服务器';
  const sample = (layouts.find((l) => l.value === settings.layout)?.sample ?? '').replace(/\.flac$/, settings.prefer_quality === 'high' ? '.mp3' : '.flac');
  const shownDir = subdir ?? settings.subdir;

  return (
    <Setting id="acquire" icon={downloadIcon} title="转存" light={light} state={state}
      says={status.ready ? `存到 ${status.effective_dir || status.dir}` : '把音乐服务器上的歌存进自己的曲库'}
      actions={status.ready ? <button className="btn" disabled={!!acting} onClick={() => void scan()}>{acting === 'scan' ? <><span className="spinner spinner-tiny" />通知中</> : '扫描曲库'}</button> : undefined}>

      <section className="acq-group" aria-labelledby="acq-g0">
        <h3 id="acq-g0">存到哪里</h3>
        <div className="acq-places" role="radiogroup" aria-labelledby="acq-g0">
          {(status.places ?? []).map((p) => {
            const on = status.place === p.id;
            const tag = !p.writable ? '写不进去' : on ? '正在用' : '可以用';
            return (
              <button key={p.id} type="button" role="radio" aria-checked={on} className={`acq-place ${on ? 'on' : ''} ${p.mounted && p.writable ? '' : 'dim'}`}
                disabled={busy || !p.mounted} onClick={() => { if (!on) void update({ place: p.id }); }}>
                <span className="acq-place-head"><b>{p.label}</b><em className={`tag ${!p.writable ? 'tag-bad' : on ? 'tag-ok' : ''}`}>{tag}</em></span>
                <span className="mono">{p.root}</span>
                <small>{p.says}</small>
                {p.free_bytes ? <small className="num acq-place-free">这块盘剩 {size(p.free_bytes)}</small> : null}
              </button>
            );
          })}
        </div>
        <p className="acq-hint-quiet">只列出已经有的目录。换位置后，之前转存的歌留在原处，曲库照样认得。</p>
      </section>

      <div className="acq-status">
        <div className="acq-stat">
          <small>从这里转存</small>
          {status.from?.length ? (
            <span className="acq-targets">{status.from.map((f) => <span key={f.source} className="acq-target" title={f.name}><SourceIcon name={f.source} brand={f.type} />{f.name}</span>)}</span>
          ) : <span className="muted">还没有打开的音乐服务器</span>}
        </div>
        <div className="acq-stat">
          <small>已存入</small>
          <b className="num">{status.downloaded_files.toLocaleString('zh-CN')} 首</b>
          <span className="muted num">{size(status.downloaded_bytes)}</span>
        </div>
        <div className="acq-stat">
          <small>入库后扫描</small>
          {status.targets.length ? (
            <span className="acq-targets">{status.targets.map((t) => <span key={t.kind} className="acq-target" title={t.name}><SourceIcon name={t.kind === 'files' ? 'library' : t.kind} />{t.name}</span>)}</span>
          ) : <span className="muted">没有开着的曲库</span>}
        </div>
      </div>

      {!status.ready && status.error && <p className="acq-hint">{status.error}</p>}

      <section className="acq-group" aria-labelledby="acq-g1">
        <h3 id="acq-g1">什么时候转存</h3>
        <Toggle on={settings.auto_favorite} busy={busy} onChange={(v) => void update({ auto_favorite: v })}
          title="收藏在线歌时转存" says="点红心或对音箱说“收藏这首歌”时一并转存，扫描完点亮曲库服务器上的红心" />
        <Toggle on={settings.auto_playlist} busy={busy} onChange={(v) => void update({ auto_playlist: v })}
          title="加入曲库歌单时转存" says="在线歌加进曲库服务器的歌单时，先转存再写进去" />
        <Toggle on={settings.auto_scan} busy={busy} onChange={(v) => void update({ auto_scan: v })}
          title="存好后通知曲库扫描" says="关掉后要等曲库服务器自己定时扫描，或在这里手动点“扫描曲库”" />
      </section>

      <section className="acq-group" aria-labelledby="acq-g2">
        <h3 id="acq-g2">存成什么样</h3>
        <div className="acq-row">
          <span><b>音质</b><small>{settings.prefer_quality === 'lossless' ? '服务器有 FLAC 等无损文件时存无损，没有再存 MP3' : '统一存 320k MP3，省空间'}</small></span>
          <Choose value={settings.prefer_quality} busy={busy} label="音质" onPick={(v) => void update({ prefer_quality: v })}
            choices={[{ value: 'lossless', label: '无损优先' }, { value: 'high', label: '320k MP3' }]} />
        </div>
        <div className="acq-row">
          <span><b>曲库里已经有</b><small>{settings.duplicate_policy === 'skip' ? '同名同歌手的歌已在曲库里就不再转存' : '曲库里只有 MP3 时，再转存一份无损的换上'}</small></span>
          <Choose value={settings.duplicate_policy} busy={busy} label="曲库里已经有" onPick={(v) => void update({ duplicate_policy: v })}
            choices={[{ value: 'skip', label: '跳过' }, { value: 'upgrade', label: '升级无损' }]} />
        </div>
        <div className="acq-row">
          <span><b>文件名和文件夹</b><small className="mono">{[shownDir, sample].filter(Boolean).join('/')}</small></span>
          <Pick value={settings.layout} label="文件名和文件夹" choices={layouts} onPick={(v) => void update({ layout: v })} />
        </div>
        <label className="acq-row acq-subdir">
          <span><b>放进子文件夹</b><small>留空直接放在上面选的位置；最多三层，例如“TrackFerry/新歌”</small></span>
          <input value={shownDir} placeholder="不用子文件夹" maxLength={120} disabled={busy} spellCheck={false} autoCapitalize="off"
            onChange={(e) => setSubdir(e.target.value)} onBlur={saveSubdir} onKeyDown={(e) => { if (e.key === 'Enter') (e.target as HTMLInputElement).blur(); }} />
        </label>
      </section>

      <section className="acq-group" aria-labelledby="acq-g3">
        <h3 id="acq-g3">一起写进去</h3>
        <Toggle on={settings.embed_tags} busy={busy} onChange={(v) => void update({ embed_tags: v })}
          title="歌名、歌手、专辑" says="写进音频文件的标签，曲库服务器按它归类" />
        <Toggle on={settings.embed_cover} busy={busy} onChange={(v) => void update({ embed_cover: v })}
          title="封面" says="把服务器返回的封面大图嵌进文件里" />
        <Toggle on={settings.save_album_cover} busy={busy} onChange={(v) => void update({ save_album_cover: v })}
          title="专辑文件夹放 cover.jpg" says="只在按专辑分文件夹时生效，方便别的播放器认封面" />
        <Toggle on={settings.embed_lyrics} busy={busy} onChange={(v) => void update({ embed_lyrics: v })}
          title="歌词" says="带时间轴的歌词嵌进文件，播放器里能跟着滚动" />
        <Toggle on={settings.lrc} busy={busy} onChange={(v) => void update({ lrc: v })}
          title="同名 .lrc 文件" says="在歌旁边再放一份歌词文件，给不读内嵌歌词的播放器用" />
      </section>

      <p className="acq-hint-quiet">只从你自己接入的标准 Subsonic 服务器同步文件到本机曲库（比如把另一处住处 NAS 里的自建曲库存回这台机器）。存入的音频仅限个人与家庭自用，请勿传播；版权归词曲作者、唱片公司与原平台所有，请支持正版。</p>
      {err && <p className="field-error" role="alert">{err}</p>}
      {note && <p className="acq-note" role="status">{note}</p>}
      {failed > 0 && (
        <div className="acq-retry">
          <span>{failed} 首没下成</span>
          <button className="btn btn-small" disabled={!!acting} onClick={() => void retry()}>{acting === 'retry' ? <><span className="spinner spinner-tiny" />重试中</> : '全部重试'}</button>
        </div>
      )}
      <AcquireQueue tasks={tasks} onClear={() => void clear()} onRetry={(id) => void retry(id)} />
    </Setting>
  );
}
