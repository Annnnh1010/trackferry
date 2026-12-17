import { useEffect, useRef, useState } from 'react';
import type { Device } from '../api';
import { aiJSON, send } from './ai-api';

type Summary = { id: number; session: number; turn: number; at: number; device: string; title: string; stage: string; note: string; elapsed_ms: number };
type Session = { id: number; at: number; device: string; title: string; active: boolean; turns: Summary[] };
type ActiveSession = { device: string; session: number };
type Page = { items: Session[]; active_sessions?: ActiveSession[]; anchor: number; page: number; pages: number; total: number };
type Details = Summary & {
  question?: string;
  models?: { model: string; protocol: string; ms: number; tool_mode: boolean; text?: string; error?: string; calls?: { intent: string; candidates: { title: string; artist?: string; version?: string }[]; destination?: string; question?: string }[] }[];
  speech?: { at: number; kind: string; voice?: string; text: string }[];
  events: { at: number; stage: string; note: string }[];
};

const date = new Intl.DateTimeFormat('zh-CN', { month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit', second: '2-digit', hour12: false });
const ms = (n: number) => n < 1000 ? `${n} ms` : `${(n / 1000).toFixed(2)} 秒`;
const voiceNames: Record<string,string> = { xiaoai: '小爱原声', mimo: '小米 MiMo', kokoro: 'Kokoro', speech: '语音服务', azure: 'Azure Speech', minimax: 'MiniMax', volc: '豆包语音' };

export function AIHistory({ devices }: { devices: Device[] }) {
  const [location, setLocation] = useState({ page: 1, anchor: 0 });
  const [page, setPage] = useState<Page>();
  const [error, setError] = useState('');
  const [refresh, setRefresh] = useState(0);
  const [confirming, setConfirming] = useState<ActiveSession>();
  const [ending, setEnding] = useState(false);
  const [session, setSession] = useState<number>();
  const [expanded, setExpanded] = useState<number>();
  const list = useRef<HTMLDivElement>(null);
  const deviceName = (id: string) => { const d = devices.find((x) => x.device_id === id); return d ? d.alias || d.name || d.hardware : '音箱'; };

  useEffect(() => {
    const abort = new AbortController();
    let loading = false;
    const load = async () => {
      if (loading) return;
      loading = true;
      try {
        const v = await aiJSON<Page>('GET', `/history?page=${location.page}&anchor=${location.anchor}`, undefined, abort.signal);
        if (!abort.signal.aborted) {
          setPage(v);
          setConfirming((current) => current && v.active_sessions?.some((x) => x.device === current.device && x.session === current.session) ? current : undefined);
          setError('');
        }
      } catch (e) { if (!abort.signal.aborted) setError((e as Error).message); }
      finally { loading = false; }
    };
    void load();
    const timer = setInterval(() => { if (!document.hidden) void load(); }, 3500);
    return () => { abort.abort(); clearInterval(timer); };
  }, [location, refresh]);

  const go = (number: number) => {
    if (!page) return;
    setExpanded(undefined);
    setSession(undefined);
    setPage(undefined);
    setLocation({ page: number, anchor: page.anchor });
    list.current?.scrollIntoView({ block: 'nearest' });
  };
  const latest = () => {
    setExpanded(undefined);
    setSession(undefined);
    setLocation({ page: 1, anchor: 0 });
    setRefresh((x) => x + 1);
  };
  const end = async () => {
    if (!confirming || ending) return;
    setEnding(true);
    try {
      await send('DELETE', `/session/${encodeURIComponent(confirming.device)}?session=${confirming.session}`);
      setConfirming(undefined);
      setRefresh((x) => x + 1);
    }
    catch (e) { setError((e as Error).message); }
    finally { setEnding(false); }
  };

  return <div className="ai-history" ref={list}>
    {page?.active_sessions?.map((active) => <div className="ai-active" key={active.session}>
      <span><i className="ai-history-dot" />{deviceName(active.device)} · AI 模式中</span>
      {confirming?.session !== active.session && <button className="btn btn-small" type="button" disabled={ending} onClick={() => setConfirming(active)}>结束问答</button>}
      {confirming?.session === active.session && <div className="ai-end-confirm">
        <span>结束这次会话？</span>
        <button className="btn btn-small" type="button" disabled={ending} onClick={() => setConfirming(undefined)}>继续问答</button>
        <button className="btn btn-small btn-danger" type="button" disabled={ending} onClick={() => void end()}>{ending ? '正在结束…' : '确认结束'}</button>
      </div>}
    </div>)}
    <div className="ai-history-head"><span>{page ? `最近 ${page.total} 次 AI 会话` : error ? '记录未加载' : '正在读取…'}</span><button type="button" className="btn btn-small" onClick={latest}>刷新最新</button></div>
    {error && <p className="ai-warn" role="alert">{error}</p>}
    {page && (page.items.length ? <ol className="ai-records">{page.items.map((group) => <li key={group.id}>
      <button type="button" className="ai-record-toggle" aria-expanded={session === group.id} onClick={() => { setSession(session === group.id ? undefined : group.id); setExpanded(undefined); }}>
        <span className="ai-record-title"><strong>{group.title}</strong><small>{deviceName(group.device)} · <time dateTime={new Date(group.at).toISOString()}>{date.format(group.at)}</time></small></span>
        <span className="ai-record-stage">{group.active && <span><i className="ai-history-dot" />会话中</span>}<small>{group.turns.length} 条记录</small></span>
        <Chevron />
      </button>
      {session === group.id && <ol className="ai-session-turns">{group.turns.map((item) => <li key={item.id}>
        <button type="button" className="ai-record-toggle" aria-expanded={expanded === item.id} onClick={() => setExpanded(expanded === item.id ? undefined : item.id)}>
          <span className="ai-record-title"><strong>{item.title}</strong><small>{item.title === '进入 AI 模式' ? '主动唤醒' : `会话记录 ${item.turn}`} · <time dateTime={new Date(item.at).toISOString()}>{date.format(item.at)}</time></small></span>
          <span className={`ai-record-stage ${item.stage.includes('失败') || item.stage.includes('未送达') ? 'ai-warn' : ''}`}>{item.stage}<small>{ms(item.elapsed_ms)}</small></span>
          <Chevron />
        </button>
        {expanded === item.id && <HistoryDetail id={item.id} revision={`${item.elapsed_ms}-${item.stage}`} />}
      </li>)}</ol>}
    </li>)}</ol> : <p className="ai-empty-log">还没有运行记录。对已启用的音箱说进入口令即可试用。</p>)}
    {page && page.pages > 1 && <nav className="ai-pagination" aria-label="运行记录分页"><button type="button" className="btn btn-small" disabled={page.page === 1} onClick={() => go(page.page - 1)}>上一页</button><span aria-live="polite">第 {page.page} / {page.pages} 页</span><button type="button" className="btn btn-small" disabled={page.page === page.pages} onClick={() => go(page.page + 1)}>下一页</button></nav>}
  </div>;
}

function Chevron() {
  return <svg viewBox="0 0 12 8" width="12" height="8" fill="none" stroke="currentColor" strokeWidth="1.5" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true"><path d="M1.5 1.5 6 6l4.5-4.5" /></svg>;
}

function HistoryDetail({ id, revision }: { id: number; revision: string }) {
  const [item, setItem] = useState<Details>();
  const [error, setError] = useState('');
  const [retry, setRetry] = useState(0);
  useEffect(() => {
    const abort = new AbortController();
    aiJSON<Details>('GET', `/history/${id}`, undefined, abort.signal)
      .then((v) => { if (!abort.signal.aborted) { setItem(v); setError(''); } })
      .catch((e: Error) => { if (!abort.signal.aborted) setError(e.message); });
    return () => abort.abort();
  }, [id, revision, retry]);

  if (error) return <div className="ai-record-details"><p className="ai-warn" role="alert">{error}</p><button type="button" className="btn btn-small" onClick={() => setRetry(retry + 1)}>重试</button></div>;
  if (!item) return <p className="ai-record-details" role="status">正在读取这轮详情…</p>;
  return <div className="ai-record-details">
    {item.question && <section><h4>语音识别</h4><p className="ai-record-text">{item.question}</p></section>}
    <section><h4>模型回复</h4>
      {item.models?.length ? item.models.map((model, i) => <div className="ai-model-trace" key={i}>
        <p className="ai-meta-line">{model.model} · {model.protocol} · {ms(model.ms)}{model.calls?.length ? ' · 调用了找歌工具' : ''}</p>
        {model.error && <p className="ai-warn">{model.error}</p>}
        {model.text && <p className="ai-record-text">{model.text}</p>}
        {model.calls?.map((call, index) => <div className="ai-record-text" key={index}><strong>曲库查询 · {call.intent}</strong>{call.candidates.map((song, n) => <div key={n}>{[song.title, song.artist, song.version].filter(Boolean).join(' · ')}</div>)}{call.destination && <div>目标设备 {call.destination}</div>}{call.question && <div>{call.question}</div>}</div>)}
      </div>) : <p className="ai-note">这一轮没有模型回答。</p>}
    </section>
    {item.speech?.length ? <section><h4>音箱播报</h4>{item.speech.map((speech, i) => <div className="ai-model-trace" key={i}>
      <p className="ai-meta-line">{voiceNames[speech.kind] ?? speech.kind}{speech.voice && ` · ${speech.voice}`} · {ms(Math.max(0, speech.at - item.at))}</p><p className="ai-record-text">{speech.text}</p>
    </div>)}</section> : null}
    <section><h4>每一步</h4><ol className="ai-trace">{item.events.map((e, i) => <li key={`${e.at}-${i}`}><time>+{ms(Math.max(0, e.at - item.at))}</time><strong>{e.stage}</strong><span>{e.note}</span></li>)}</ol></section>
  </div>;
}
