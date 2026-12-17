import { useEffect, useRef, useState, type CSSProperties, type ReactNode } from 'react';
import type { Funding as FundingData, Partner } from '../api';
import fish from '../assets/brand/fish-mark.webp';
import { PartnerFace } from './PartnerFace';
import { useFunding } from './useFunding';
import './funding.css';

/** A wave across w, twice over so it can slide by half and loop without a seam. */
function wave(w: number, h: number, amp: number, n: number) {
  const mid = h * .42, step = w / (n * 2);
  let d = `M0 ${mid}`;
  for (let i = 0; i < n * 2; i++) d += ` q ${step / 2} ${i % 2 ? amp : -amp} ${step} 0`;
  return `${d} V${h} H0 Z`;
}

/** Phone and desktop glyphs for the milestones not reached yet. */
const devices = [
  <svg key="a" viewBox="0 0 24 24" width="22" height="22" fill="none" stroke="currentColor" strokeWidth="1.7" strokeLinecap="round" strokeLinejoin="round"><rect x="2.5" y="4" width="13" height="9.5" rx="1.5" /><path d="M6 17h6" /><rect x="15.5" y="8" width="6" height="12" rx="1.5" /><path d="M18 17.5h1" /></svg>,
  <svg key="b" viewBox="0 0 24 24" width="22" height="22" fill="none" stroke="currentColor" strokeWidth="1.7" strokeLinecap="round" strokeLinejoin="round"><rect x="7" y="2.5" width="10" height="19" rx="2.6" /><path d="M10.5 5h3" /><path d="M11 18.5h2" /></svg>,
];

/** Yuan, with fen only when there are any: ¥500, ¥68.88. */
const yuan = (v: number, cents = !Number.isInteger(Math.round(v * 100) / 100)) =>
  `¥${(cents ? v : Math.round(v)).toLocaleString('zh-CN', { minimumFractionDigits: cents ? 2 : 0, maximumFractionDigits: cents ? 2 : 0 })}`;

/** The way in to 同路人: a boarding ticket, with a stub that tears a little when you reach for it. */
function PartnersDoor({ list, backers }: { list: Partner[]; backers: number }) {
  const total = Math.max(backers, list.length);
  const faces = list.slice(0, 6);
  const named = list.slice(0, 2).map((p) => p.name).join('、');
  const rest = total - Math.min(2, list.length);
  return (
    <a className="fund-door" href="#/partners" aria-label={`同路人名单，${total} 位`}>
      <span className="fund-door-main">
        <span className="fund-door-faces" aria-hidden="true">
          {faces.map((p, i) => <span key={p.id} style={{ '--i': i } as CSSProperties}><PartnerFace p={p} size={44} /></span>)}
        </span>
        <span className="fund-door-text">
          <small>TRACKFERRY · 登船名单</small>
          <b>同路人</b>
          <em>{named ? `${named}${rest > 0 ? `，和另外 ${rest} 位` : ''}，名字都留在船上` : '名字都留在船上'}</em>
        </span>
      </span>
      <span className="fund-door-stub">
        <small>已登船</small>
        <b className="num">{total}</b>
        <span className="fund-door-code" aria-hidden="true">{Array.from({ length: 18 }, (_, i) => <i key={i} style={{ width: (i * 7) % 3 === 0 ? 2 : 1 }} />)}</span>
        <span className="fund-door-go">查看名单<svg viewBox="0 0 24 24" width="14" height="14" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true"><path d="M5 12h14M13 6l6 6-6 6" /></svg></span>
      </span>
    </a>
  );
}

/** Counts up to the number once it is on screen. */
function useCount(to: number) {
  const [v, setV] = useState(0);
  const ref = useRef<HTMLElement>(null);
  const at = useRef(0); // a new total counts on from the one shown, not from zero
  useEffect(() => {
    const el = ref.current;
    if (!el || matchMedia('(prefers-reduced-motion: reduce)').matches) { at.current = to; setV(to); return; }
    let raf = 0;
    const run = () => {
      const start = performance.now(), from = at.current;
      const step = (t: number) => {
        const k = Math.min(1, (t - start) / 1400);
        at.current = from + (to - from) * (1 - Math.pow(1 - k, 4));
        setV(at.current);
        if (k < 1) raf = requestAnimationFrame(step);
      };
      raf = requestAnimationFrame(step);
    };
    const seen = new IntersectionObserver(([e]) => { if (e.isIntersecting) { run(); seen.disconnect(); } }, { threshold: .4 });
    seen.observe(el);
    return () => { seen.disconnect(); cancelAnimationFrame(raf); };
  }, [to]);
  return [v, ref] as const;
}

function source(f: FundingData) {
  const when = f.fetched_ms ? new Date(f.fetched_ms).toLocaleString('zh-CN', { month: 'numeric', day: 'numeric', hour: '2-digit', minute: '2-digit' }) : '';
  switch (f.from) {
    case 'self': return '实时';
    case 'github': return '来自 GitHub';
    case 'mirror': return '来自 GitHub 镜像';
    case 'saved': return `网络不通，显示 ${when} 读到的`;
    default: return '网络不通，显示这个版本自带的';
  }
}

/** How far the tips have carried the native apps, with the QQ group and the tip jar folded below. */
export function Funding({ crew }: { crew: ReactNode }) {
  const { f, failed } = useFunding();
  const [open, setOpen] = useState(false);
  const [shown, numRef] = useCount(f?.raised ?? 0);
  const goals = f?.goals ?? [];
  const top = goals.at(-1)?.at ?? 1;
  const p = f ? Math.min(1, f.raised / top) : 0;
  const next = goals.find((g) => g.at > (f?.raised ?? 0));
  return (
    <section className="fund" data-bare={failed || undefined} aria-label="原生客户端赞赏进度">
      {!failed && <>
      <div className="fund-head">
        <span className="fund-kicker">下一程 · 原生客户端</span>
        <h3>安卓和 Windows 已经上船，<br />下一站：iOS 与 Mac。</h3>
        <p>第一档攒满了，谢谢每一位同路人。安卓和 Windows 原生端已经做出来，正在公测；iOS 和 Mac 接着按赞赏开工，攒到就开。</p>
      </div>

      <div className="fund-sum">
        <b className="num" ref={numRef}>{yuan(shown, !!f && !Number.isInteger(f.raised))}</b>
        <span>
          <small>已经攒下{f?.backers ? `，来自 ${f.backers} 位朋友` : ''}</small>
          {f && (next ? <em>离「{next.title}」还差 <b className="num">{yuan(next.at - f.raised)}</b></em> : <em>全部解锁，开工！</em>)}
        </span>
        {f && next && <span className="fund-pct" title={`「${next.title}」的进度`}><small>这一程</small><b className="num">{Math.floor((f.raised / next.at) * 100)}%</b></span>}
        <button type="button" className="fund-cta" onClick={() => { setOpen(true); setTimeout(() => document.querySelector('.fund-crew')?.scrollIntoView({ behavior: 'smooth', block: 'start' }), 60); }}>
          <svg viewBox="0 0 24 24" width="18" height="18" fill="currentColor" aria-hidden="true"><path d="M12 20.5s-7.5-4.4-7.5-10.2A4.3 4.3 0 0 1 12 7.6a4.3 4.3 0 0 1 7.5 2.7c0 5.8-7.5 10.2-7.5 10.2z" /></svg>
          赞赏一程
        </button>
      </div>

      <div className="fund-river" role="progressbar" aria-valuemin={0} aria-valuemax={top} aria-valuenow={f?.raised ?? 0} aria-valuetext={f ? `已攒 ${yuan(f.raised)}，目标 ${yuan(top)}` : '正在读取'}
        style={{ '--p': `${Math.max(p * 100, f ? 3 : 0)}%` } as CSSProperties}>
        <div className="fund-sea">
          <div className="fund-light" />
          <svg className="fund-wave fund-wave-back" viewBox="0 0 2400 60" preserveAspectRatio="none" aria-hidden="true"><path d={wave(2400, 60, 14, 9)} /></svg>
          <svg className="fund-wave fund-wave-front" viewBox="0 0 2400 60" preserveAspectRatio="none" aria-hidden="true"><path d={wave(2400, 60, 10, 6)} /></svg>
          <div className="fund-sparks" aria-hidden="true">{Array.from({ length: 14 }, (_, i) => <i key={i} style={{ '--i': i } as CSSProperties} />)}</div>
        </div>
        <div className="fund-route" aria-hidden="true"><i /></div>
        <div className="fund-swimmer" aria-hidden="true"><span className="fund-ripple" /><span className="fund-ripple" /><img src={fish} alt="" width={64} height={64} /></div>
        {goals.map((g, i) => {
          const reached = !!f && f.raised >= g.at;
          return (
            <span key={g.at} className="fund-dock" data-reached={reached || undefined} data-next={(!reached && g === next) || undefined} style={{ left: `${(g.at / top) * 100}%` }}>
              <span className="fund-badge">{reached ? <svg viewBox="0 0 24 24" width="22" height="22" fill="none" stroke="currentColor" strokeWidth="2.2" strokeLinecap="round" strokeLinejoin="round"><path d="M5 12.5l4.5 4.5L19 7.5" /></svg> : devices[i % devices.length]}</span>
              <b className="num">{g.was ? <><s>{yuan(g.was)}</s> </> : null}{yuan(g.at)}</b>
              <small>{g.title}</small>
            </span>
          );
        })}
      </div>

      <ol className="fund-goals">
        {goals.map((g, i) => {
          const reached = !!f && f.raised >= g.at;
          const doing = !reached && g === next;
          return (
            <li key={g.at} data-state={reached ? 'open' : doing ? 'next' : 'wait'}>
              <span className="fund-step num">{String(i + 1).padStart(2, '0')}</span>
              <div>
                <b>{g.title}</b>
                {g.detail && <p>{g.detail}</p>}
                {g.was ? <p className="fund-moved"><s className="num">{yuan(g.was)}</s>{g.why && <span>{g.why}</span>}</p> : null}
              </div>
              <em>{reached ? '已解锁' : doing && f ? `还差 ${yuan(g.at - f.raised)}` : `${yuan(g.at)} 开启`}</em>
            </li>
          );
        })}
      </ol>

      {!!f?.partners?.length && <PartnersDoor list={f.partners} backers={f.backers ?? 0} />}

      {f && <p className="fund-src"><span className="fund-dot" data-live={f.from === 'self' || f.from === 'github' || f.from === 'mirror' || undefined} />{source(f)}{f.updated && (f.from === 'self' ? ` · 最近一笔 ${f.updated}` : ` · 作者 ${f.updated} 更新`)}{f.note && ` · ${f.note}`}</p>}
      </>}

      <div className="fund-crew" data-open={open || undefined}>
        <button type="button" className="fund-toggle" aria-expanded={open} onClick={() => setOpen((v) => !v)}>
          <span><b>加群聊聊</b><small>QQ 交流群 · 微信老祖群</small></span>
          <svg viewBox="0 0 24 24" width="20" height="20" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true"><path d="M6 9l6 6 6-6" /></svg>
        </button>
        <div className="fund-fold"><div>{open && crew}</div></div>
      </div>
    </section>
  );
}
