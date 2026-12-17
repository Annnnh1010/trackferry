import { useEffect, useLayoutEffect, useRef, useState } from 'react';
import { api, type Device, type Session } from '../api';
import { here, hereRates, useHere, useSleepUntil, sleepAfter } from '../here';
import { Home } from '../pages/Home';
import { Library } from '../pages/Library';
import { Search, resetSearch } from '../pages/Search';
import { Charts } from '../pages/Charts';
import { About } from '../pages/Account';
import { Partners } from '../pages/Partners';
import { ModeRow, ModeSheet, type ModeActions } from '../pages/Experience';
import { useBackdrop } from '../stage/Stage';
import { href, readPlace, type Place } from '../nav';
import { allowedPlace, modePage, playerScope } from '../experience';
import { Brand } from '../components/Mark';
import { ThemeButton } from '../components/ThemeButton';
import { HereSaid } from '../components/HereSaid';
import { DeskBar, Dock } from '../components/Dock';
import { FerryBar } from '../components/FerryBar';
import { HereQueue } from '../components/Queue';
import { Sheet } from '../components/Sheet';
import { MyAccountCard } from '../components/MyAccount';
import { EQPicker } from '../components/Speaker';
import { Recent, icon } from './PlayerTools';
import '../pages/settings.css';
import './listen.css';

const devices: Device[] = [];
const tabs = [['home', '此刻'], ['search', '搜索'], ['library', '曲库'], ['charts', '榜单'], ['more', '更多']] as const;
const settings = [
  ['history', '最近播放', '在这台设备上听过的歌', 'M12 7v5l4 2M4 9a8 8 0 1 1 0 6M4 4v5h5'],
  ['player', '播放设置', '睡眠定时、歌词大小', 'M4 6h7m5 0h4M4 18h4m5 0h7M16 6a2.5 2.5 0 1 1-5 0 2.5 2.5 0 1 1 5 0M13 18a2.5 2.5 0 1 1-5 0 2.5 2.5 0 1 1 5 0'],
  ['quality', '音质与音效', '播放音质、均衡器', 'M4 9v6M8 5v14M12 2v20M16 6v12M20 10v4'],
  ['account', '我的账号', '个人资料、登录设备', 'M16 8a4 4 0 1 1-8 0 4 4 0 1 1 8 0M4 21a8 6 0 0 1 16 0'],
  ['about', '关于', 'TrackFerry', 'M12 11v6M12 7v.5M22 12a10 10 0 1 1-20 0 10 10 0 1 1 20 0'],
] as const;
type Panel = typeof settings[number][0] | 'timer' | 'queue' | 'mode';
const about: Place = { page: 'more', id: 'about' };
const musicHref = (place: Place) => place.page === 'more' && place.id === 'about' ? '#/more/about' : href(place);

function readMusicPlace(): Place {
  if (location.hash === musicHref(about)) return about;
  const place = readPlace();
  if (allowedPlace(place)) return place;
  if (!modePage()) history.replaceState(null, '', '#/home');
  return { page: 'home' };
}

function More({ show }: { show: (name: Panel) => void }) {
  useBackdrop();
  return <div className="more-page">
    <div className="more-head"><h1>更多</h1><ThemeButton variant="pill" /></div>
    <ul>{settings.map(([key, label, hint, path]) => <li key={key}>
      <a href={`#/${key}`} data-spec={key === 'player' ? 'listen.more.settings' : undefined}
        onClick={(event) => { event.preventDefault(); show(key); }}>
        {icon(path)}<span><b>{label}</b><small>{hint}</small></span>
        <svg viewBox="0 0 8 14" width="8" height="14" aria-hidden="true"><path d="M1 1l6 6-6 6" fill="none" stroke="currentColor" strokeWidth="1.8" /></svg>
      </a>
    </li>)}</ul>
  </div>;
}

function Timer({ close }: { close: () => void }) {
  const until = useSleepUntil();
  const [now, setNow] = useState(Date.now);
  useEffect(() => {
    if (!until) return;
    const timer = setInterval(() => setNow(Date.now()), 1000);
    return () => clearInterval(timer);
  }, [until]);
  return <div className="picks">
    {until > 0 && <button onClick={() => { sleepAfter(0); close(); }}>
      <span><b>取消定时</b><small>还剩 {Math.max(1, Math.ceil((until - now) / 60000))} 分钟</small></span>
    </button>}
    {[15, 30, 45, 60].map((minutes) => <button key={minutes} onClick={() => { sleepAfter(minutes); close(); }}>
      <b>{minutes} 分钟后暂停</b>
    </button>)}
  </div>;
}

function Quality() {
  const player = useHere();
  const [transcode, setTranscode] = useState(false);
  useEffect(() => { api.library().then((data) => setTranscode(!!(data.ffmpeg || data.server_mp3))).catch(() => {}); }, []);
  return <>
    <div className="picks">{hereRates.filter((rate) => !rate || transcode).map((rate) =>
      <button key={rate} aria-pressed={player.kbps === rate} onClick={() => here.quality(rate)}>
        <b>{rate ? `${rate} kbps` : '原文件'}</b>
      </button>)}</div>
    {player.canEQ && <EQPicker value={player.eq} onPick={here.eq} />}
  </>;
}

function DeviceName({ reload }: { reload: () => void }) {
  const [name, setName] = useState<string>();
  const [draft, setDraft] = useState('');
  const [saving, setSaving] = useState(false);
  const [editing, setEditing] = useState(false);
  const [message, setMessage] = useState('');
  useEffect(() => { api.me().then((data) => setName(data.name)).catch((err) => setMessage(err.message)); }, []);
  return <>
    {!editing ? <button className="listen-row" disabled={name === undefined && !message}
      onClick={() => { setDraft(name ?? ''); setEditing(true); setMessage(''); }}>
      设备名称<small>{name ?? (message ? '重新设置' : '正在读取…')}</small>
    </button> : <form className="form" onSubmit={async (event) => {
      event.preventDefault();
      if (saving || !draft.trim()) return;
      setSaving(true);
      try { setName((await api.rename(draft.trim())).name); setEditing(false); setMessage('设备名称已保存'); reload(); }
      catch (error) { setMessage((error as Error).message); }
      finally { setSaving(false); }
    }}>
      <label className="field">设备名称<input autoFocus value={draft} required maxLength={20} onChange={(event) => setDraft(event.target.value)} /></label>
      <div className="card-actions">
        <button className="btn btn-primary" disabled={saving || !draft.trim() || draft.trim() === name}>保存</button>
        <button type="button" className="btn btn-quiet" disabled={saving} onClick={() => { setEditing(false); if (name !== undefined) setMessage(''); }}>取消</button>
      </div>
    </form>}
    {message && <p role="status">{message}</p>}
  </>;
}

function PlayerSettings({ timer, mode }: { timer: () => void; mode?: () => void }) {
  const [size, setSize] = useState(() => localStorage.getItem('trackferry.lyrics.size') ?? '');
  return <div className="picks">
    {mode && <ModeRow listening onClick={mode} />}
    <button onClick={timer}><b>睡眠定时</b></button>
    {[['small','小'], ['','中'], ['large','大']].map(([value, text]) => <button key={value} aria-pressed={size === value}
      onClick={() => { setSize(value); localStorage.setItem('trackferry.lyrics.size', value); }}><b>歌词大小 · {text}</b></button>)}
  </div>;
}

function AboutPage({ build, back }: { build: Session['build']; back: () => void }) {
  useBackdrop();
  return <div className="settings listen-about">
    <header className="page-head"><button className="chip glass" onClick={back}>{icon('M15 5l-7 7 7 7')}更多</button><h1>关于</h1></header>
    <About build={build} />
  </div>;
}

export default function LocalPlayer({ session, logout, modeActions }: { session: Session; logout: () => Promise<void>; modeActions: ModeActions }) {
  const [place, setPlace] = useState(() => { resetSearch(playerScope()); return readMusicPlace(); });
  const [panels, setPanels] = useState<Panel[]>(() => place.page === 'account' ? ['account'] : []);
  const positions = useRef(new Map<string, number>());
  const panel = panels.at(-1);
  const show = (name: Panel) => setPanels((list) => [...list, name]);
  const close = () => setPanels((list) => list.slice(0, -1));
  const mode = session.experience?.can_change_mode ? () => show('mode') : undefined;
  useEffect(() => { if (panel === 'mode' && !session.experience?.can_change_mode) setPanels([]); }, [panel, session.experience?.can_change_mode]);
  useEffect(() => {
    const pop = () => { if (!modePage()) { setPlace(readMusicPlace()); setPanels([]); } };
    const open = (event: Event) => show((event as CustomEvent<Panel>).detail);
    addEventListener('popstate', pop);
    addEventListener('trackferry:player-sheet', open);
    return () => { removeEventListener('popstate', pop); removeEventListener('trackferry:player-sheet', open); };
  }, []);
  useLayoutEffect(() => {
    const top = positions.current.get(musicHref(place)) ?? 0;
    scrollTo(0, top);
    if (scrollY >= top - 1) return;
    const observer = new ResizeObserver(() => {
      if (document.documentElement.scrollHeight - innerHeight < top - 1) return;
      observer.disconnect();
      scrollTo(0, top);
    });
    observer.observe(document.body);
    const stop = () => observer.disconnect();
    const timeout = setTimeout(stop, 3000);
    const events = ['touchmove', 'wheel', 'keydown'];
    events.forEach((event) => addEventListener(event, stop, { passive: true }));
    return () => { stop(); clearTimeout(timeout); events.forEach((event) => removeEventListener(event, stop)); };
  }, [place]);
  const navigate = (next: Place) => {
    positions.current.set(musicHref(place), scrollY);
    const target: Place = allowedPlace(next) ? next : { page: 'home' };
    if (location.hash !== musicHref(target)) history.pushState(null, '', musicHref(target));
    setPanels([]);
    setPlace(target);
  };
  return <div className={`shell listen at-${place.page}`}>
    <header className="topbar">
      <a className="brand" href="#/home" aria-label="TrackFerry" onClick={(event) => { event.preventDefault(); navigate({ page: 'home' }); }}><Brand /></a>
      <nav className="tabs" aria-label="主导航">{tabs.map(([page, title]) =>
        <a key={page} aria-current={place.page === page ? 'page' : undefined} href={href({ page })}
          onClick={(event) => { event.preventDefault(); navigate({ page }); }}>{title}</a>)}
        <ThemeButton variant="tab" />
      </nav>
    </header>
    <main className="content">
      {place.page === 'home' && <Home devices={devices} navigate={navigate} onRelink={() => navigate({ page: 'more' })} />}
      {place.page === 'search' && <Search devices={devices} navigate={navigate} />}
      {place.page === 'library' && <Library place={place} devices={devices} navigate={navigate} />}
      {place.page === 'charts' && <Charts at={place.id} devices={devices} navigate={navigate} />}
      {place.page === 'partners' && <Partners navigate={() => navigate(about)} backLabel="关于" />}
      {place.page === 'more' && place.id === 'about' ? <AboutPage build={session.build} back={() => navigate({ page: 'more' })} />
        : (place.page === 'more' || place.page === 'account') && <More show={(key) => key === 'about' ? navigate(about) : show(key)} />}
    </main>
    <HereSaid />
    <FerryBar />
    <Dock page={place.page} devices={devices} navigate={navigate} dot={false} />
    <DeskBar page={place.page} devices={devices} navigate={navigate} />
    {panel === 'mode' ? mode && <ModeSheet session={session} close={close} {...modeActions} />
      : panel === 'queue' ? <HereQueue onClose={close} /> : panel && <Sheet key={panel} className="listen-sheet"
      title={settings.find(([key]) => key === panel)?.[1] ?? '睡眠定时'} onClose={close}>
      {panel === 'history' && <Recent navigate={navigate} close={close} />}
      {panel === 'timer' && <Timer close={close} />}
      {panel === 'player' && <PlayerSettings timer={() => show('timer')} mode={mode} />}
      {panel === 'quality' && <Quality />}
      {panel === 'account' && <MyAccountCard onLogout={logout} playerOptions={(reload) => <>
        {mode && <ModeRow listening onClick={mode} />}
        <DeviceName reload={reload} />
      </>} />}
    </Sheet>}
  </div>;
}
