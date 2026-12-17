import { useEffect, useMemo, useRef, useState, type CSSProperties } from 'react';
import type { Partner } from '../api';
import { hueOf, PartnerFace } from '../components/PartnerFace';
import { useFunding } from '../components/useFunding';
import fish from '../assets/brand/fish-mark.webp';
import laozuArt from '../assets/brand/laozu.webp';
import qrWX from '../assets/brand/qr-wx.webp';
import { qqGroup } from '../copy';
import type { Place } from '../nav';
import './partners.css';

/** Yuan from fen, with fen only when there are any. */
const fen = (n: number) => {
  const cents = n % 100 !== 0;
  return `¥${(n / 100).toLocaleString('zh-CN', { minimumFractionDigits: cents ? 2 : 0, maximumFractionDigits: cents ? 2 : 0 })}`;
};
const day = (s?: string) => (s ? s.slice(0, 10).replaceAll('-', '.') : '');
const no = (n: number) => `No.${String(n).padStart(3, '0')}`;

/** Titles by what someone has put in, all of them worth wearing. */
const tiers = [
  { at: 20000, key: 'lead', name: '领航' },
  { at: 8800, key: 'helm', name: '掌舵' },
  { at: 3000, key: 'guard', name: '护航' },
  { at: 0, key: 'crew', name: '同舟' },
] as const;
const tierOf = (amount: number) => tiers.find((t) => amount >= t.at)!;
const FOUNDERS = 50; // the first ones aboard keep a mark of their own
const PAGE_SIZE = 12; // cards per page on the wall, keeping long lists fast and browsable

/** Build compact pagination items like [1, '…', 4, 5, 6, '…', 12]. */
function pageWindow(current: number, total: number): Array<number | '…'> {
  if (total <= 7) return Array.from({ length: total }, (_, i) => i + 1);
  const out: Array<number | '…'> = [1];
  const left = Math.max(2, current - 1);
  const right = Math.min(total - 1, current + 1);
  if (left > 2) out.push('…');
  for (let p = left; p <= right; p++) out.push(p);
  if (right < total - 1) out.push('…');
  out.push(total);
  return out;
}

interface Mate extends Partner { rank: number; boarded: number; tier: (typeof tiers)[number] }

function useCount(to: number) {
  const [v, setV] = useState(0);
  const at = useRef(0); // a new total counts on from the one shown, not from zero
  useEffect(() => {
    if (matchMedia('(prefers-reduced-motion: reduce)').matches) { at.current = to; setV(to); return; }
    let raf = 0;
    const start = performance.now(), from = at.current;
    const step = (t: number) => {
      const k = Math.min(1, (t - start) / 1600);
      at.current = from + (to - from) * (1 - Math.pow(1 - k, 4));
      setV(at.current);
      if (k < 1) raf = requestAnimationFrame(step);
    };
    raf = requestAnimationFrame(step);
    return () => cancelAnimationFrame(raf);
  }, [to]);
  return v;
}

/** Three rings round the light, seen from a little above: the top three closest, everyone else further out, empty seats waiting. */
const RINGS = [
  { from: 0, seats: 3, radius: .25, speed: 1 / 70 },
  { from: 3, seats: 8, radius: .36, speed: -1 / 120 },
  { from: 11, seats: 12, radius: .47, speed: 1 / 190 },
];
const FLAT = .34; // how squashed the rings look from this angle

function Orbit({ mates, onPick }: { mates: Mate[]; onPick: (m: Mate) => void }) {
  const box = useRef<HTMLDivElement>(null);
  const slots = useMemo(() => RINGS.flatMap(({ from, seats }, r) => {
    const who = mates.slice(from, RINGS[r + 1]?.from ?? from + seats);
    const n = Math.max(seats, who.length);
    // People spread evenly round the ring; the gaps between them are seats still free.
    const at = new Map(who.map((m, i) => [Math.round((i * n) / Math.max(who.length, 1)), m]));
    return Array.from({ length: n }, (_, i) => ({ r, a: i / n + r * .07, m: at.get(i) }));
  }), [mates]);

  // Each frame puts every face on its ring: nearer ones bigger, brighter, in front of the fish.
  useEffect(() => {
    const el = box.current;
    if (!el) return;
    const sats = [...el.querySelectorAll<HTMLElement>('.pt-sat')];
    const still = matchMedia('(prefers-reduced-motion: reduce)').matches;
    let w = el.clientWidth, raf = 0, seen = true;
    const t0 = performance.now();
    const draw = (t: number) => sats.forEach((s, i) => {
      const { r, a } = slots[i];
      const th = (a + t * RINGS[r].speed) * Math.PI * 2;
      const R = w * RINGS[r].radius;
      const k = (Math.sin(th) + 1) / 2; // 0 at the back, 1 at the front
      s.style.transform = `translate(${(Math.cos(th) * R).toFixed(1)}px, ${(Math.sin(th) * R * FLAT).toFixed(1)}px) scale(${(.7 + .3 * k).toFixed(3)})`;
      s.style.zIndex = String(Math.round(k * 200));
      s.style.setProperty('--k', k.toFixed(3));
    });
    const tick = (now: number) => { draw((now - t0) / 1000); if (seen) raf = requestAnimationFrame(tick); };
    const ro = new ResizeObserver(() => { w = el.clientWidth; if (still) draw(0); });
    const io = new IntersectionObserver(([e]) => {
      seen = e.isIntersecting;
      cancelAnimationFrame(raf);
      if (seen && !still) raf = requestAnimationFrame(tick);
    });
    draw(0);
    ro.observe(el);
    io.observe(el);
    return () => { cancelAnimationFrame(raf); ro.disconnect(); io.disconnect(); };
  }, [slots]);

  return (
    <div className="pt-orbit" ref={box}>
      <div className="pt-pool" aria-hidden="true" />
      {RINGS.map((ring, r) => <div key={r} className="pt-ring" data-ring={r} style={{ '--r': ring.radius } as CSSProperties} aria-hidden="true" />)}
      <div className="pt-core" aria-hidden="true"><img src={fish} alt="" width={150} height={150} /></div>
      {slots.map(({ r, m }, i) => (
        <span key={i} className="pt-sat" data-ring={r}>
          {m ? (
            <button type="button" className="pt-star" style={{ '--h': hueOf(m.id) } as CSSProperties} onClick={() => onPick(m)} aria-label={`${m.name}，${fen(m.amount)}`}>
              <PartnerFace p={m} size={r === 0 ? 64 : r === 1 ? 48 : 38} />
            </button>
          ) : <i className="pt-seat" aria-hidden="true" />}
        </span>
      ))}
    </div>
  );
}

function Podium({ top, onPick }: { top: Mate[]; onPick: (m: Mate) => void }) {
  const order = top.length === 3 ? [top[1], top[0], top[2]] : top;
  return (
    <ol className="pt-podium">
      {order.map((m) => (
        <li key={m.id} data-place={m.rank} style={{ '--h': hueOf(m.id) } as CSSProperties}>
          <button type="button" onClick={() => onPick(m)} aria-label={`第 ${m.rank} 名 ${m.name}，${fen(m.amount)}`}>
            {m.rank === 1 && <svg className="pt-crown" viewBox="0 0 48 28" aria-hidden="true"><path d="M4 24 2 6l12 9L24 2l10 13 12-9-2 18z" /><path d="M4 26h40" /></svg>}
            <span className="pt-halo"><PartnerFace p={m} size={m.rank === 1 ? 132 : 104} /></span>
            <span className="pt-medal num">{m.rank}</span>
            <b className="pt-name">{m.name}</b>
            <em className="num">{fen(m.amount)}</em>
            {m.message && <q>{m.message}</q>}
            <span className="pt-step"><small>{m.tier.name} · {no(m.boarded)}</small></span>
          </button>
        </li>
      ))}
    </ol>
  );
}

function Card({ m, onPick }: { m: Mate; onPick: (m: Mate) => void }) {
  const tilt = (e: React.PointerEvent<HTMLButtonElement>) => {
    if (e.pointerType !== 'mouse') return;
    const r = e.currentTarget.getBoundingClientRect();
    e.currentTarget.style.setProperty('--rx', `${((e.clientY - r.top) / r.height - .5) * -8}deg`);
    e.currentTarget.style.setProperty('--ry', `${((e.clientX - r.left) / r.width - .5) * 10}deg`);
    e.currentTarget.style.setProperty('--mx', `${((e.clientX - r.left) / r.width) * 100}%`);
  };
  const rest = (e: React.PointerEvent<HTMLButtonElement>) => { e.currentTarget.style.removeProperty('--rx'); e.currentTarget.style.removeProperty('--ry'); };
  return (
    <li className="pt-card" data-tier={m.tier.key} style={{ '--h': hueOf(m.id) } as CSSProperties}>
      <button type="button" onClick={() => onPick(m)} onPointerMove={tilt} onPointerLeave={rest}>
        <span className="pt-card-face"><PartnerFace p={m} size={56} /></span>
        <span className="pt-card-who">
          <b>{m.name}</b>
          <small><i data-tier={m.tier.key}>{m.tier.name}</i>{m.boarded <= FOUNDERS && <i data-founder>元老</i>}<span className="num">{no(m.boarded)}</span></small>
          {m.first_at && <span className="pt-card-at num">{day(m.first_at)} 上船{(m.count ?? 1) > 1 ? ` · 共 ${m.count} 笔` : ''}</span>}
        </span>
        <em className="num">{fen(m.amount)}</em>
        {m.message && <q>{m.message}</q>}
      </button>
    </li>
  );
}

/** The boarding pass: one person, the whole screen. */
function Pass({ m, of, onClose }: { m: Mate; of: number; onClose: () => void }) {
  const ref = useRef<HTMLDialogElement>(null);
  useEffect(() => { const d = ref.current; if (d && !d.open) d.showModal(); }, []);
  return (
    <dialog ref={ref} className="pt-pass-dlg" onClose={onClose} onClick={(e) => { if (e.target === e.currentTarget) ref.current?.close(); }}>
      <article className="pt-pass" data-tier={m.tier.key} style={{ '--h': hueOf(m.id) } as CSSProperties}>
        <header><span>TRACKFERRY · 登船证</span><span className="num">{no(m.boarded)}</span></header>
        <div className="pt-pass-face"><PartnerFace p={m} size={168} /></div>
        <h2>{m.name}</h2>
        <p className="pt-pass-tags"><i data-tier={m.tier.key}>{m.tier.name}</i>{m.boarded <= FOUNDERS && <i data-founder>元老</i>}{m.rank <= 3 && <i data-top>心意榜第 {m.rank}</i>}</p>
        {m.message && <blockquote>「{m.message}」</blockquote>}
        <dl>
          <div><dt>累计心意</dt><dd className="num">{fen(m.amount)}</dd></div>
          <div><dt>心意榜</dt><dd className="num">{m.rank}<small> / {of}</small></dd></div>
          <div><dt>上船</dt><dd className="num">{day(m.first_at)}</dd></div>
          <div><dt>次数</dt><dd className="num">{m.count ?? 1}</dd></div>
        </dl>
        <footer><span>这一程有你</span><span className="pt-pass-code" aria-hidden="true">{Array.from({ length: 28 }, (_, i) => <i key={i} style={{ height: `${30 + ((m.id * 7 + i * 13) % 70)}%` }} />)}</span></footer>
        <button type="button" className="pt-pass-x" aria-label="关上" onClick={() => ref.current?.close()}>
          <svg viewBox="0 0 24 24" width="20" height="20" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round"><path d="M6 6l12 12M18 6 6 18" /></svg>
        </button>
      </article>
    </dialog>
  );
}

/** 同路人: everyone who tipped, given the room they deserve. */
export function Partners({ navigate, backLabel = '设置' }: { navigate: (p: Place) => void; backLabel?: string }) {
  const { f, failed } = useFunding(true);
  const [q, setQ] = useState('');
  const [by, setBy] = useState<'amount' | 'boarded'>('amount');
  const [page, setPage] = useState(1);
  const [pick, setPick] = useState<Mate | null>(null);
  const [join, setJoin] = useState(false);
  const joinRef = useRef<HTMLDivElement>(null);
  const wallHeadRef = useRef<HTMLDivElement>(null);

  const mates = useMemo<Mate[]>(() => {
    const list = f?.partners ?? [];
    const firsts = [...list].sort((a, b) => (a.first_at ?? '').localeCompare(b.first_at ?? '') || a.id - b.id);
    const boarded = new Map(firsts.map((p, i) => [p.id, i + 1]));
    return list.map((p, i) => ({ ...p, rank: i + 1, boarded: boarded.get(p.id) ?? i + 1, tier: tierOf(p.amount) }));
  }, [f]);
  const total = Math.max(f?.backers ?? 0, mates.length);
  const raised = useCount(f?.raised ?? 0);
  const latest = useMemo(() => [...mates].sort((a, b) => (b.last_at ?? '').localeCompare(a.last_at ?? '')).slice(0, 16), [mates]);
  const top = mates.slice(0, 3);
  const wall = useMemo(() => {
    const k = q.trim().toLowerCase();
    let list = k ? mates.filter((m) => m.name.toLowerCase().includes(k) || m.message?.toLowerCase().includes(k)) : mates.slice(top.length);
    if (by === 'boarded') list = [...list].sort((a, b) => a.boarded - b.boarded);
    return list;
  }, [mates, q, by, top.length]);

  useEffect(() => setPage(1), [q, by]);
  const totalPages = Math.max(1, Math.ceil(wall.length / PAGE_SIZE));
  const safePage = Math.min(page, totalPages);
  const pageItems = useMemo(() => {
    const start = (safePage - 1) * PAGE_SIZE;
    return wall.slice(start, start + PAGE_SIZE);
  }, [wall, safePage]);
  const turnPage = (next: number) => {
    const target = Math.max(1, Math.min(totalPages, next));
    if (target === safePage) return;
    setPage(target);
    wallHeadRef.current?.scrollIntoView({ behavior: 'smooth', block: 'start' });
  };

  const back = () => navigate({ page: 'account' });
  return (
    <div className="pt">
      <div className="pt-sky" aria-hidden="true"><i /><i /><i /></div>
      <nav className="pt-top">
        <button type="button" className="pt-back glass" onClick={back}>
          <svg viewBox="0 0 24 24" width="18" height="18" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round"><path d="M15 6l-6 6 6 6" /></svg>{backLabel}
        </button>
        <a className="pt-claim glass" href="https://tfapi.iuio.de/claim" target="_blank" rel="noreferrer">
          <svg viewBox="0 0 24 24" width="15" height="15" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round"><path d="M12 20h9" /><path d="M16.5 3.5a2.1 2.1 0 0 1 3 3L7 19l-4 1 1-4Z" /></svg>
          凭单号修改我的名片
        </a>
      </nav>

      <header className="pt-hero">
        <div className="pt-hero-text">
          <span className="pt-kicker">HALL OF FERRY · 同路人</span>
          <h1>是他们，<br />把 TrackFerry<br />渡向<span>下一程</span>。</h1>
          <p>每一笔心意都记在船上。名字按心意从多到少排，上船的先后也一直留着。</p>
          {f && (
            <div className="pt-stats">
              <div><b className="num">{fen(Math.round(raised * 100))}</b><small>一起攒下</small></div>
              <div><b className="num">{total}</b><small>位同路人</small></div>
              {f.updated && <div><b className="num">{day(f.updated)}</b><small>最近一笔</small></div>}
            </div>
          )}
        </div>
        {mates.length > 0 && <Orbit mates={mates} onPick={setPick} />}
      </header>

      {failed && <p className="pt-empty">名单暂时读不到，等一下再来看。</p>}
      {f && mates.length === 0 && !failed && <p className="pt-empty">第一个名字，还在等一个人。</p>}

      {top.length > 0 && (
        <section className="pt-sec" aria-label="心意榜前三">
          <h2 className="pt-h"><span>心意榜</span><small>最亮的三盏灯</small></h2>
          <Podium top={top} onPick={setPick} />
        </section>
      )}

      {latest.length > 2 && (
        <section className="pt-ticker" aria-label="最近上船">
          <span className="pt-ticker-tag">最近上船</span>
          <div className="pt-ticker-run"><div>
            {[...latest, ...latest].map((m, i) => (
              <button key={`${m.id}-${i}`} type="button" onClick={() => setPick(m)} tabIndex={i < latest.length ? 0 : -1} aria-hidden={i >= latest.length || undefined}>
                <PartnerFace p={m} size={24} /><b>{m.name}</b><small className="num">{day(m.last_at).slice(5)}</small>
              </button>
            ))}
          </div></div>
        </section>
      )}

      {mates.length > top.length && (
        <section className="pt-sec" aria-label="全部同路人">
          <div className="pt-wall-head" ref={wallHeadRef}>
            <h2 className="pt-h"><span>光荣墙</span><small>{total} 位，一个不落</small></h2>
            <div className="pt-tools">
              {mates.length > 12 && (
                <label className="pt-search">
                  <svg viewBox="0 0 24 24" width="16" height="16" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round"><circle cx="11" cy="11" r="6.5" /><path d="M16 16l4.5 4.5" /></svg>
                  <input type="search" value={q} onChange={(e) => setQ(e.target.value)} placeholder="找找自己" aria-label="按名字或留言找" />
                </label>
              )}
              <div className="pt-seg" role="group" aria-label="排序">
                <button type="button" aria-pressed={by === 'amount'} onClick={() => setBy('amount')}>按金额</button>
                <button type="button" aria-pressed={by === 'boarded'} onClick={() => setBy('boarded')}>按上船时间</button>
              </div>
            </div>
          </div>
          <ul className="pt-wall">
            {pageItems.map((m) => <Card key={m.id} m={m} onPick={setPick} />)}
          </ul>
          {totalPages > 1 && (
            <nav className="pt-pager" aria-label="光荣墙分页">
              <button type="button" className="pt-page-step" disabled={safePage <= 1} onClick={() => turnPage(safePage - 1)}>上一页</button>
              <div className="pt-page-nums">
                {pageWindow(safePage, totalPages).map((item, idx) =>
                  item === '…'
                    ? <span key={`gap-${idx}`} className="pt-page-gap" aria-hidden="true">…</span>
                    : <button key={item} type="button" className="num" aria-current={item === safePage ? 'page' : undefined} onClick={() => turnPage(item)}>{item}</button>,
                )}
              </div>
              <span className="pt-page-summary num">{safePage} / {totalPages}</span>
              <button type="button" className="pt-page-step" disabled={safePage >= totalPages} onClick={() => turnPage(safePage + 1)}>下一页</button>
            </nav>
          )}
          {q && wall.length === 0 && <p className="pt-empty">没找到「{q}」。名字可能打了码，试试留言里的字。</p>}
          {total > mates.length && <p className="pt-note">另有 {total - mates.length} 位没有出现在名单上，心意一样记着。</p>}
        </section>
      )}

      <section className="pt-join" data-open={join || undefined}>
        <b>下一个名字，可以是你。</b>
        <button type="button" className="pt-join-btn" aria-expanded={join} onClick={() => {
          setJoin((v) => !v);
          if (!join) setTimeout(() => joinRef.current?.scrollIntoView({ behavior: 'smooth', block: 'center' }), 420);
        }}>
          <svg viewBox="0 0 24 24" width="18" height="18" fill="currentColor" aria-hidden="true"><path d="M12 20.5s-7.5-4.4-7.5-10.2A4.3 4.3 0 0 1 12 7.6a4.3 4.3 0 0 1 7.5 2.7c0 5.8-7.5 10.2-7.5 10.2z" /></svg>
          {join ? '收起' : '上船'}
        </button>
        <div className="pt-fold"><div>
          <div className="pt-ticket" ref={joinRef}>
            <figure className="pt-qr">
              <img src={qrWX} alt="微信赞赏二维码" width={333} height={333} loading="lazy" />
              <figcaption>微信扫一扫</figcaption>
            </figure>
            <ol className="pt-steps">
              <li><b>扫码赞赏</b><small>多少都是心意，不设门槛。赞赏满 <b>¥20</b> 可凭单号自助进「微信老祖群」，和同好深聊音箱玩法、需求优先琢磨。</small></li>
              <li><b>留一句话</b><small>想留在船上的名字和想说的话，写在赞赏留言里；忘了写也没关系，登船后随时能凭单号改。</small></li>
              <li>
                <b>登船与进群</b>
                <small>
                  记上之后你会出现在这面墙上，还有一张专属登船证；凭收款单号可免费改一次头像与留名，满 ¥20 直接领 7 天老祖群码，或先来 QQ 群（<span className="num" style={{ userSelect: 'all' }}>126231567</span>）唠嗑。
                </small>
                <div className="pt-step-acts">
                  <a className="pt-qq-badge pt-laozu-badge" href="https://tfapi.iuio.de/claim" target="_blank" rel="noreferrer" aria-label="前往自助页修改登船证或领取老祖群二维码">
                    <span className="pt-qq-ico">
                      <img src={laozuArt} alt="" width={18} height={12} />
                      老祖群 · 登船证
                    </span>
                    <span className="pt-qq-go">
                      自助入群 / 改名片
                      <svg className="pt-qq-arr" viewBox="0 0 16 16" aria-hidden="true"><path d="M6 3.5 10.5 8 6 12.5" /></svg>
                    </span>
                  </a>
                  <a className="pt-qq-badge" href={qqGroup} target="_blank" rel="noreferrer" aria-label="一键加入 QQ 交流群">
                    <span className="pt-qq-ico">
                      <svg viewBox="0 0 24 24" aria-hidden="true"><path d="M21.395 15.035a39.548 39.548 0 0 0-.803-2.264l-1.079-2.695c.001-.032.014-.562.014-.836C19.526 4.632 17.351 0 12 0S4.474 4.632 4.474 9.241c0 .274.013.804.014.836l-1.08 2.695a38.97 38.97 0 0 0-.802 2.264c-1.021 3.283-.69 4.643-.438 4.673.54.065 2.103-2.472 2.103-2.472 0 1.469.756 3.387 2.394 4.771-.612.188-1.363.479-1.845.835-.434.32-.379.646-.301.778.343.578 5.883.369 7.482.189 1.6.18 7.14.389 7.483-.189.078-.132.132-.458-.3-.778-.483-.356-1.234-.646-1.846-.836 1.637-1.384 2.393-3.302 2.393-4.771 0 0 1.563 2.537 2.103 2.472.251-.03.581-1.39-.438-4.673z" /></svg>
                      QQ 交流群
                    </span>
                    <span className="pt-qq-go">
                      一键加群
                      <svg className="pt-qq-arr" viewBox="0 0 16 16" aria-hidden="true"><path d="M6 3.5 10.5 8 6 12.5" /></svg>
                    </span>
                  </a>
                </div>
              </li>
            </ol>
          </div>
        </div></div>
      </section>

      {pick && <Pass key={pick.id} m={pick} of={total} onClose={() => setPick(null)} />}
    </div>
  );
}
