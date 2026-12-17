import { useCallback, useEffect, useRef, useState, type ReactNode } from 'react';
import { api, ApiError, type AcquireOverview, type AcquireSongReq, type AcquireTask } from '../api';
import { sourceDisplayName, sourceTooltip } from '../route';
import { listsChanged } from './Heart';
import { SourceIcon } from './SourceIcon';
import { useToast } from './Toast';
import { Sheet } from './Sheet';
import { size } from './Storage';
import { timeAgo } from '../copy';

export const ACQUIRE_CHANGED = 'trackferry:acquire-changed';
export const acquireChanged = () => dispatchEvent(new Event(ACQUIRE_CHANGED));

const activeStates = new Set(['queued', 'downloading', 'tagging', 'scanning']);
export const isTaskActive = (t: AcquireTask) => activeStates.has(t.status);

/** 订阅转存概览状态；当存在进行中任务时自动轮询，并在任务完成入库时通知列表刷新。 */
export function useAcquire(enabled = true) {
  const [overview, setShown] = useState<AcquireOverview | null>(null);
  const prevActive = useRef(0);
  // 每次拿到新状态都换号：发出去时的号已经旧了的轮询回来就不用，免得盖掉刚改的设置。
  const seq = useRef(0);
  const setOverview = useCallback((v: AcquireOverview | null | ((cur: AcquireOverview | null) => AcquireOverview | null)) => { seq.current++; setShown(v); }, []);

  const load = useCallback(async () => {
    const mine = ++seq.current;
    try {
      const next = await api.acquire();
      if (mine !== seq.current) return;
      const curActive = next.tasks.filter(isTaskActive).length;
      if (prevActive.current > 0 && curActive < prevActive.current) {
        listsChanged();
      }
      prevActive.current = curActive;
      setShown(next);
    } catch {
      /* 忽略瞬时刷新错误 */
    }
  }, []);

  useEffect(() => {
    if (!enabled) return;
    void load();
    const onEvt = () => { void load(); };
    addEventListener(ACQUIRE_CHANGED, onEvt);
    return () => removeEventListener(ACQUIRE_CHANGED, onEvt);
  }, [enabled, load]);

  const hasActive = (overview?.tasks ?? []).some(isTaskActive);
  useEffect(() => {
    if (!enabled || !hasActive) return;
    const timer = setInterval(() => {
      if (!document.hidden) void load();
    }, 2400);
    return () => clearInterval(timer);
  }, [enabled, hasActive, load]);

  return { overview, setOverview, reload: load, hasActive };
}

export const downloadIcon = (
  <svg viewBox="0 0 20 20" width="18" height="18" fill="none" stroke="currentColor" strokeWidth="1.65" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
    <path d="M10 3.2v9.2M6.4 9.2 10 12.8l3.6-3.6M3.8 15.8h12.4" />
  </svg>
);

/** 舞台播放区与列表快捷“转存到曲库”按钮。 */
export function AcquireButton({ song }: { song: AcquireSongReq }) {
  const [busy, setBusy] = useState(false);
  const [done, setDone] = useState(false);
  const [toast, say] = useToast();

  useEffect(() => {
    setDone(false);
  }, [song.key, song.title, song.artist]);

  const submit = async () => {
    if (busy) return;
    setBusy(true);
    try {
      const r = await api.enqueueAcquire([song]);
      setDone(true);
      acquireChanged();
      const first = r.tasks[0];
      if (first?.status === 'existed') {
        say({ tone: 'ok', text: `《${song.title || '这首歌'}》曲库里已经有了` });
      } else {
        say({ tone: 'ok', text: `《${song.title || '这首歌'}》已加入转存队列` });
      }
    } catch (e) {
      say({ tone: 'bad', text: (e as ApiError).message });
    } finally {
      setBusy(false);
    }
  };

  return (
    <>
      <button
        type="button"
        className={`heart acq-btn ${done ? 'on' : ''}`}
        disabled={busy}
        onClick={submit}
        aria-label={`把${song.title || '这首歌'}转存到曲库`}
        title={done ? '已加入转存队列' : '转存到曲库'}
      >
        {busy ? <span className="spinner spinner-tiny" /> : done ? (
          <svg viewBox="0 0 20 20" width="18" height="18" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
            <path d="M4.2 10.5 8.2 14.5 15.8 6.2" />
          </svg>
        ) : downloadIcon}
      </button>
      {toast}
    </>
  );
}

const statusMeta: Record<AcquireTask['status'], { label: string; tone: string }> = {
  queued: { label: '排队中', tone: '' },
  downloading: { label: '转存中', tone: 'warn' },
  tagging: { label: '写标签', tone: 'warn' },
  scanning: { label: '同步曲库', tone: 'warn' },
  done: { label: '已入库', tone: 'ok' },
  existed: { label: '曲库已有', tone: 'ok' },
  failed: { label: '没下成', tone: 'bad' },
};

type Filter = 'all' | 'active' | 'failed' | 'done';
const filters: { id: Filter; label: string; has: (t: AcquireTask) => boolean }[] = [
  { id: 'all', label: '全部', has: () => true },
  { id: 'active', label: '处理中', has: isTaskActive },
  { id: 'failed', label: '没下成', has: (t) => t.status === 'failed' },
  { id: 'done', label: '已入库', has: (t) => t.status === 'done' || t.status === 'existed' },
];

/** 正在处理的排在前面，其余按最近变动。 */
const byRecent = (tasks: AcquireTask[]) => [...tasks].sort((a, b) => Number(isTaskActive(b)) - Number(isTaskActive(a)) || b.updated_ms - a.updated_ms);

/**
 * 转存队列，供设置页与缺歌清单页共用。页面上只放一行概况和最近几首；
 * 点“查看全部”弹出完整列表（可按状态筛选），列表里点一首再弹出这首的详情。
 */
export function AcquireQueue({ tasks, onClear, onRetry }: { tasks: AcquireTask[]; onClear?: () => void; onRetry?: (id: string) => void }) {
  const [list, setList] = useState(false);
  const [shown, setShown] = useState<string | null>(null);
  if (!tasks.length) return null;
  const count = (f: Filter) => tasks.filter(filters.find((x) => x.id === f)!.has).length;
  const active = count('active'), failed = count('failed'), done = count('done');
  const recent = byRecent(tasks).slice(0, 3);
  const detail = shown ? tasks.find((t) => t.id === shown) : undefined;

  return (
    <section className="acq-queue" aria-label="转存队列">
      <header className="acq-queue-head">
        <b>转存队列</b>
        <span className="acq-counts num">
          {active > 0 && <em className="is-active"><span className="spinner spinner-tiny" />{active} 处理中</em>}
          {failed > 0 && <em className="is-failed">{failed} 没下成</em>}
          {done > 0 && <em className="is-done">{done} 已入库</em>}
        </span>
      </header>
      <ul className="acq-list">
        {recent.map((t) => <TaskRow key={t.id} t={t} onOpen={() => setShown(t.id)} />)}
      </ul>
      <button type="button" className="acq-all" onClick={() => setList(true)}>查看全部 {tasks.length} 首<svg viewBox="0 0 16 16" width="12" height="12" aria-hidden="true"><path d="M6 3.5 10.5 8 6 12.5" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round" /></svg></button>
      {list && <QueueSheet tasks={tasks} onClose={() => setList(false)} onOpen={setShown} onClear={onClear} onRetry={onRetry} />}
      {detail && <TaskSheet t={detail} onClose={() => setShown(null)} onRetry={onRetry} />}
    </section>
  );
}

function TaskRow({ t, onOpen }: { t: AcquireTask; onOpen: () => void }) {
  const st = statusMeta[t.status] ?? { label: t.status, tone: '' };
  const srcLabel = t.source ? sourceDisplayName(t.source, t.origin, t.key) : '';
  return (
    <li className={`acq-item is-${t.status}`}>
      <button type="button" className="acq-task" onClick={onOpen} aria-label={`${t.title}，${st.label}，看详情`}>
        <span className="acq-lead">{t.source ? <SourceIcon name={t.source} origin={t.origin} keyHint={t.key} /> : downloadIcon}</span>
        <span className="acq-main">
          <b>{t.title}{t.artist && <small> · {t.artist}</small>}</b>
          <small>{t.status === 'failed' && t.message ? t.message : [srcLabel, t.format?.toUpperCase(), t.bytes ? size(t.bytes) : ''].filter(Boolean).join(' · ') || timeAgo(new Date(t.updated_ms).toISOString())}</small>
        </span>
        <span className={`tag ${st.tone ? `tag-${st.tone}` : ''}`}>{isTaskActive(t) && <span className="spinner spinner-tiny" />}{st.label}</span>
      </button>
    </li>
  );
}

/** 第一层：所有任务，按状态筛选。 */
function QueueSheet({ tasks, onClose, onOpen, onClear, onRetry }: { tasks: AcquireTask[]; onClose: () => void; onOpen: (id: string) => void; onClear?: () => void; onRetry?: (id: string) => void }) {
  const [f, setF] = useState<Filter>('all');
  const has = filters.find((x) => x.id === f)!.has;
  const shown = byRecent(tasks.filter(has));
  const failed = tasks.filter((t) => t.status === 'failed');
  const finished = tasks.filter((t) => !isTaskActive(t)).length;
  return (
    <Sheet title={`转存队列 · ${tasks.length} 首`} className="acq-sheet" onClose={onClose}
      footer={(finished > 0 && onClear) || (failed.length > 0 && onRetry) ? (
        <div className="acq-sheet-foot">
          {failed.length > 0 && onRetry && <button type="button" className="btn btn-small" onClick={() => onRetry('')}>重试 {failed.length} 首没下成的</button>}
          {finished > 0 && onClear && <button type="button" className="btn btn-small btn-quiet" onClick={onClear}>清理已完成</button>}
        </div>
      ) : undefined}>
      <div className="acq-filters" role="tablist" aria-label="按状态看">
        {filters.map((x) => {
          const n = tasks.filter(x.has).length;
          return <button key={x.id} type="button" role="tab" aria-selected={f === x.id} disabled={!n && x.id !== 'all'} onClick={() => setF(x.id)}>{x.label}<small className="num">{n}</small></button>;
        })}
      </div>
      {shown.length ? <ul className="acq-list">{shown.map((t) => <TaskRow key={t.id} t={t} onOpen={() => onOpen(t.id)} />)}</ul> : <p className="acq-none">这里没有歌</p>}
    </Sheet>
  );
}

/** 第二层：一首歌从哪来、存到哪、走到哪一步、为什么没成。 */
function TaskSheet({ t, onClose, onRetry }: { t: AcquireTask; onClose: () => void; onRetry?: (id: string) => void }) {
  const st = statusMeta[t.status] ?? { label: t.status, tone: '' };
  const at = (ms: number) => `${new Date(ms).toLocaleString('zh-CN', { month: 'numeric', day: 'numeric', hour: '2-digit', minute: '2-digit', hour12: false })} · ${timeAgo(new Date(ms).toISOString())}`;
  const rows: [string, ReactNode][] = [];
  if (t.source) rows.push(['来源', <span className="acq-src"><SourceIcon name={t.source} origin={t.origin} keyHint={t.key} />{sourceTooltip(t.source, t.origin, t.key) || sourceDisplayName(t.source, t.origin, t.key)}</span>]);
  if (t.format || t.bytes) rows.push(['文件', [t.format?.toUpperCase(), t.bytes ? size(t.bytes) : ''].filter(Boolean).join(' · ')]);
  if (t.saved_path) rows.push(['存在', <code>{t.saved_path}</code>]);
  if (t.message) rows.push([t.status === 'failed' ? '原因' : '说明', t.message]);
  if (t.track_id) rows.push(['曲库', '已经是曲库里的歌']);
  const after = [t.want_favorites?.length ? `点亮 ${t.want_favorites.length} 处收藏` : '', t.want_playlists?.length ? `写进 ${t.want_playlists.length} 个歌单` : ''].filter(Boolean);
  if (after.length) rows.push(['入库后', after.join('，')]);
  rows.push(['加入', at(t.created_ms)]);
  if (t.updated_ms !== t.created_ms) rows.push(['最近变动', at(t.updated_ms)]);
  const steps: AcquireTask['status'][] = ['queued', 'downloading', 'tagging', 'scanning', 'done'];
  const now = t.status === 'existed' ? steps.length : t.status === 'failed' ? -1 : steps.indexOf(t.status);
  return (
    <Sheet title="转存详情" className="acq-sheet" onClose={onClose}
      footer={t.status === 'failed' && onRetry ? <div className="acq-sheet-foot"><button type="button" className="btn btn-primary" onClick={() => { onRetry(t.id); onClose(); }}>重试这首</button></div> : undefined}>
      <div className="acq-detail-head">
        <b>{t.title}</b>
        <small>{[t.artist, t.album].filter(Boolean).join(' · ')}</small>
        <span className={`tag ${st.tone ? `tag-${st.tone}` : ''}`}>{isTaskActive(t) && <span className="spinner spinner-tiny" />}{st.label}</span>
      </div>
      {t.status !== 'failed' && t.status !== 'existed' && (
        <ol className="acq-steps" aria-label="进度">
          {steps.map((s, i) => <li key={s} className={i < now || t.status === 'done' ? 'ok' : i === now ? 'now' : ''}>{statusMeta[s].label}</li>)}
        </ol>
      )}
      <dl className="acq-facts">
        {rows.map(([k, v], i) => <div key={i}><dt>{k}</dt><dd>{v}</dd></div>)}
      </dl>
    </Sheet>
  );
}
