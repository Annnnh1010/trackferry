import { lazy, Suspense, useCallback, useEffect, useRef, useState } from 'react';
import { api, ApiError, setUnauthorizedHandler, type Account as AccountT, type Device, type Session, type SyncInfo } from './api';
import { buildSessionInfo, SessionProvider } from './session';
import { href, isLibraryCatalog, morph, readPlace, type Page, type Place } from './nav';
import { Stage } from './stage/Stage';
import { Login, Setup } from './pages/Auth';
import { Home } from './pages/Home';
import { Brand } from './components/Mark';
import { DeskBar, Dock } from './components/Dock';
import { ThemeButton } from './components/ThemeButton';
import { FerryBar } from './components/FerryBar';
import { Fish } from './components/Fish';
import { HereSaid } from './components/HereSaid';
import { Signature } from './components/Signature';
import { LegacyNativeAppNotice } from './components/AppsDownload';
import { lookAt } from './ear';
import { TVPresence } from './components/TVPresence';
import { monitorTV, tvTarget } from './tv';
import { seedPublicURL } from './publicurl';
import { changed, experienceVersion, holdRemote, localPlayer, modePage, readExperience } from './experience';
import { setRemoteLiveEnabled } from './live';
import { bindPlayer, here } from './here';
import { cancelRemotePlay } from './playback';

const ExperiencePage = lazy(() => import('./pages/Experience'));
const LocalPlayer = lazy(() => import('./local-player/LocalPlayer'));
const identitySignal = 'trackferry.identity.changed';
function broadcastChange() {
  if ('BroadcastChannel' in window) {
    const channel = new BroadcastChannel(identitySignal);
    channel.postMessage('refresh');
    channel.close();
  } else {
    try { localStorage.setItem(identitySignal, String(Date.now())); } catch { /* unavailable */ }
  }
}

// Pages arrive on their own, right after the first one is up.
const load = {
  tv: () => import('./components/TVDevices'), welcome: () => import('./pages/Onboarding'), flow: () => import('./pages/FlowPage'), say: () => import('./pages/Say'),
  search: () => import('./pages/Search'), more: () => import('./pages/More'), library: () => import('./pages/Library'), speakers: () => import('./pages/Speakers'), account: () => import('./pages/Account'),
  charts: () => import('./pages/Charts'), partners: () => import('./pages/Partners'),
};
type Loaded = { [K in keyof typeof load]?: Awaited<ReturnType<(typeof load)[K]>> };
const got: Loaded = {};
const reloaded = () => { try { return Number(sessionStorage.getItem('trackferry.reloaded')); } catch { return Date.now(); } };
const ready = async (p: Page) => {
  if (p === 'home' || got[p]) return;
  try { (got as Record<string, unknown>)[p] = await load[p](); } catch {
    // A newer build replaced the files; once, so that being offline does not loop.
    if (Date.now() - reloaded() > 30000) { try { sessionStorage.setItem('trackferry.reloaded', String(Date.now())); } catch { return; } location.reload(); }
  }
};

const tabs: { page: Page; label: string }[] = [
  { page: 'home', label: '此刻' },
  { page: 'search', label: '搜索' },
  { page: 'library', label: '曲库' },
  { page: 'charts', label: '榜单' },
  { page: 'flow', label: '流转' },
  { page: 'say', label: '怎么说' },
  { page: 'speakers', label: '音箱' },
  { page: 'tv', label: '电视' },
  { page: 'account', label: '设置' },
];

interface Data {
  account: AccountT;
  devices: Device[];
  takeoverSupported: boolean;
}

export default function App() {
  return <Stage><Inner /></Stage>;
}

function Inner() {
  const [session, setSession] = useState<Session | null>(null);
  const [modeRoute, setModeRoute] = useState(() => modePage() ? location.hash : '');
  const checking = useRef(0);
  const active = useRef<Session | null>(null);
  const full = !!session?.authenticated && session.experience?.mode !== 'local_player' && !modeRoute;
  const [fatal, setFatal] = useState<string | null>(null);
  const [data, setData] = useState<Data | null>(null);
  const [place, setPlace] = useState<Place | null>(readPlace());
  const shown = useRef(place);
  useEffect(() => { shown.current = place; }, [place]);
  const [, arrived] = useState(0);
  const [pairing, setPairing] = useState(false);
  useEffect(() => { if (full && place?.page === 'home' && place.id) lookAt(tvTarget(place.id)); }, [place, full]);
  useEffect(() => { if (place) ready(place.page).then(() => arrived((n) => n + 1)); }, [place?.page]); // eslint-disable-line react-hooks/exhaustive-deps
  const [scanOnAccount, setScanOnAccount] = useState(false);

  const loadSession = useCallback(async () => {
    const check = ++checking.current;
    try {
      let next: Session;
      try { next = readExperience(await api.session()); }
      catch (error) {
        if (check !== checking.current || error instanceof ApiError) throw error;
        next = readExperience(await api.session());
      }
      if (check !== checking.current) return;
      const old = active.current;
      const local = next.authenticated && next.experience?.mode === 'local_player';
      if (old?.user?.id !== next.user?.id || old?.server_id !== next.server_id || local || !next.authenticated) {
        setData(null);
        setPairing(false);
        cancelRemotePlay();
      }
      if (modePage() && next.authenticated) {
        if (next.experience && !next.experience.can_change_mode) {
          history.replaceState(null, '', '#/home');
          setPlace({ page: 'home' });
        } else if (location.hash.endsWith('/members') && (local || !next.can?.settings)) {
          history.replaceState(null, '', '#/experience');
        }
      }
      setRemoteLiveEnabled(next.authenticated && !local && !modePage());
      active.current = next;
      const restored = bindPlayer(next);
      await restored;
      if (next.authenticated) {
        void api.network().then((n) => here.setRouteContext(n.current_route, n.has_both)).catch(() => {});
      }
      if (check !== checking.current) return;
      setModeRoute(modePage() ? location.hash : '');
      setFatal(null);
      setSession(next);
    } catch (e) {
      if (check !== checking.current) return;
      if (localPlayer() && e instanceof ApiError && e.status === 0) return;
      holdRemote(true);
      setRemoteLiveEnabled(false);
      setFatal((e as ApiError).message);
    }
  }, []);

  const canSettings = session ? (session.can?.settings ?? true) : true;
  const canManageAnyAlarm = session
    ? (session.can?.alarm_devices === '*' || (Array.isArray(session.can?.alarm_devices) && session.can!.alarm_devices.length > 0))
    : true;

  const loadData = useCallback(async (admin: boolean) => {
    const version = experienceVersion();
    const [x, d] = await Promise.all([
      admin ? api.xiaomi() : Promise.resolve({ account: { linked: true, relink_required: false } as AccountT }),
      api.devices(),
    ]);
    if (version === experienceVersion() && !localPlayer() && !modePage())
      setData({ account: x.account, devices: d.devices, takeoverSupported: d.takeover_supported });
    return { account: x.account, devices: d.devices };
  }, []);

  useEffect(() => {
    setUnauthorizedHandler(() => {
      checking.current++;
      active.current = null;
      void bindPlayer(null);
      setRemoteLiveEnabled(false);
      setData(null);
      setSession((old) => old ? { ...old, authenticated: false, experience: undefined } : null);
    });
    loadSession();
    const onPop = () => {
      if (modePage() || localPlayer()) return;
      const p = readPlace();
      // A plain link (#/partners) arrives here too: another page starts at its top, as navigate's do.
      const moved = (shown.current?.page ?? 'home') !== (p?.page ?? 'home');
      const change = () => { setPlace(p); if (moved) scrollTo(0, 0); };
      ready(p?.page ?? 'home').then(() => {
        if (isLibraryCatalog(p)) change();
        else morph(change);
      });
    };
    const refresh = () => { void loadSession(); };
    const onHash = () => {
      const route = modePage() ? location.hash : '';
      setModeRoute((old) => {
        if (old && !route && !localPlayer()) queueMicrotask(onPop);
        return route;
      });
      if (route && active.current?.authenticated) refresh();
    };
    const onPage = (event: PageTransitionEvent) => { if (event.persisted) refresh(); };
    const onVisible = () => { if (!document.hidden && localPlayer()) refresh(); };
    const channel = 'BroadcastChannel' in window ? new BroadcastChannel(identitySignal) : null;
    const onStorage = (event: StorageEvent) => { if (event.key === identitySignal) refresh(); };
    if (channel) channel.onmessage = refresh;
    window.addEventListener('popstate', onPop);
    window.addEventListener('hashchange', onHash);
    window.addEventListener(changed, refresh);
    window.addEventListener('storage', onStorage);
    window.addEventListener('online', refresh);
    window.addEventListener('pageshow', onPage);
    document.addEventListener('visibilitychange', onVisible);
    return () => {
      checking.current++;
      channel?.close();
      window.removeEventListener('popstate', onPop);
      window.removeEventListener('hashchange', onHash);
      window.removeEventListener(changed, refresh);
      window.removeEventListener('storage', onStorage);
      window.removeEventListener('online', refresh);
      window.removeEventListener('pageshow', onPage);
      document.removeEventListener('visibilitychange', onVisible);
    };
  }, [loadSession]);

  useEffect(() => {
    if (!session?.authenticated || !full) return;
    let valid = true;
    const admin = session.can?.settings ?? true;
    loadData(admin)
      .then(({ account, devices }) => {
        if (!valid || readPlace()) return;
        // Fresh install: walk through the setup. Otherwise land on the stage.
        let skipped = false;
        try { skipped = localStorage.getItem('trackferry.skip-xiaomi') === '1'; } catch { /* no storage: ask again */ }
        const p: Place = { page: admin && !account.linked && devices.length === 0 && !skipped ? 'welcome' : 'home' };
        history.replaceState(null, '', href(p));
        setPlace(p);
      })
      .catch((e) => { if (valid && e.name !== 'AbortError') setFatal((e as ApiError).message); });
    return () => { valid = false; };
  }, [full, session?.authenticated, session?.user?.id, session?.server_id, session?.can?.settings, loadData]);

  const navigate = useCallback((p: Place, from?: Element | null, scan = false) => {
    const direct = !from && (isLibraryCatalog(p) || isLibraryCatalog(readPlace()));
    const change = () => {
      setScanOnAccount(scan);
      setPlace(p);
      scrollTo(0, 0);
    };
    if (location.hash !== href(p)) history.pushState(null, '', href(p));
    void ready(p.page).then(() => {
      if (direct) change();
      else morph(change, from);
    });
  }, []);
  useEffect(() => {
    if (!data) return;
    const t = setTimeout(() => (Object.keys(load) as (keyof typeof load)[]).forEach((p) => load[p]().then((m) => { (got as Record<string, unknown>)[p] = m; }, () => {})), 1200);
    return () => clearTimeout(t);
  }, [!data]); // eslint-disable-line react-hooks/exhaustive-deps
  const relink = useCallback(() => navigate({ page: 'account' }, null, true), [navigate]);
  const refresh = useCallback(async () => { await loadData(canSettings); }, [loadData, canSettings]);

  useEffect(() => { if (full && canSettings) return monitorTV(); }, [full, canSettings]);
  useEffect(() => { if (full && canSettings) seedPublicURL(); }, [full, canSettings]);

  const [scrolled, setScrolled] = useState(false);
  useEffect(() => {
    const f = () => setScrolled(scrollY > 24);
    addEventListener('scroll', f, { passive: true });
    return () => removeEventListener('scroll', f);
  }, []);

  if (fatal) {
    return (
      <main className="auth">
        <div className="auth-card">
          <h1>打不开管理页</h1>
          <p className="lead">{fatal}</p>
          <button className="btn btn-primary btn-block" onClick={() => { setFatal(null); loadSession(); }}>重试</button>
        </div>
      </main>
    );
  }
  if (!session) return <div className="boot"><Fish mood="searching" /></div>;
  if (session.setup_required) return <Setup onDone={loadSession} />;
  if (!session.authenticated) return <Login onDone={loadSession} multiUser={!!session.multi_user} />;
  const logout = async () => {
    await api.logout().catch(() => {});
    checking.current++;
    active.current = null;
    setRemoteLiveEnabled(false);
    await bindPlayer(null);
    broadcastChange();
    setData(null);
    setSession({ ...session, authenticated: false, experience: undefined });
  };
  const done = (saved: boolean) => {
    history.replaceState(null, '', '#/home');
    setPlace({ page: 'home' });
    if (saved) broadcastChange();
    void loadSession();
  };
  const modeActions = { saved: () => done(true), reload: loadSession };
  if (!full) {
    return <SessionProvider session={session}>
      <Suspense fallback={<div className="boot"><Fish mood="searching" /></div>}>
        {modeRoute ? <ExperiencePage session={session} members={modeRoute.endsWith('/members')} done={done} reload={loadSession} />
          : <LocalPlayer key={`${session.server_id}/${session.user?.id}`} session={session} logout={logout} modeActions={modeActions} />}
      </Suspense>
    </SessionProvider>;
  }
  if (!data || !place) return <div className="boot"><Fish mood="searching" /></div>;
  const onDevices = (devices: Device[], sync?: SyncInfo) =>
    setData((d) => (d ? { ...d, devices, account: sync ? { ...d.account, last_sync: sync, relink_required: sync.outcome === 'relink_required' } : d.account } : d));
  const needsAttention = canSettings && (data.account.relink_required || !data.account.linked);
  const visibleTabs = tabs.filter((t) => {
    if (canSettings) return true;
    if (t.page === 'flow' || t.page === 'tv') return false;
    if (t.page === 'speakers' && !canManageAnyAlarm) return false;
    return true;
  });
  const _info = buildSessionInfo(session);
  void _info;

  return (
    <SessionProvider session={session}>
    <div className={`shell at-${place.page}`}>
      <header className={`topbar ${scrolled ? 'solid' : ''}`}>
        <a className="brand" href="#/home" aria-label="TrackFerry" onClick={(e) => { e.preventDefault(); navigate({ page: 'home' }); }}><Brand /></a>
        {canSettings && <TVPresence place={place} navigate={navigate} pairing={pairing} setPairing={setPairing} />}
        {place.page !== 'welcome' && (
          <>
          {(['flow', 'say', 'speakers', 'account', 'tv', 'partners'] as Page[]).includes(place.page) && <button type="button" className="crumb glass" onClick={() => navigate({ page: place.page === 'partners' ? 'account' : 'more' })}><svg viewBox="0 0 10 16" width="10" height="16" aria-hidden="true"><path d="M8.5 1.5 2 8l6.5 6.5" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" /></svg>{place.page === 'partners' ? '设置' : '更多'}</button>}
          <nav className="tabs" aria-label="主导航">
            {visibleTabs.map((t) => (
              <a key={t.page} href={href(t)} aria-current={place.page === t.page ? 'page' : undefined} onClick={(e) => { e.preventDefault(); navigate({ page: t.page }); }}>
                {t.page === 'speakers' && !canSettings ? '闹钟' : t.label}{t.page === 'account' && needsAttention && <span className="dot" aria-label="需要处理" />}
              </a>
            ))}
            <ThemeButton variant="tab" />
          </nav>
          </>
        )}
      </header>
      <main className="content">
        <LegacyNativeAppNotice onOpenProxy={() => navigate({ page: 'account' })} />
        {place.page === 'welcome' && got.welcome && (
          <got.welcome.Onboarding
            initialStep={data.account.linked && !data.account.relink_required ? 1 : 0}
            onFinish={async () => { await refresh(); navigate({ page: 'home' }); }}
          />
        )}
        {place.page === 'home' && <Home devices={data.devices} navigate={navigate} onRelink={relink} />}
        {place.page === 'search' && got.search && <got.search.Search devices={data.devices} navigate={navigate} />}
        {place.page === 'more' && got.more && <got.more.More navigate={navigate} dot={needsAttention} />}
        {place.page === 'flow' && (canSettings ? (got.flow && <got.flow.FlowPage key={place.id ?? ''} id={place.id} devices={data.devices} />) : <div className="empty"><p>这需要管理员来做。</p></div>)}
        {place.page === 'say' && got.say && <got.say.Say navigate={navigate} />}
        {place.page === 'library' && got.library && <got.library.Library place={place} devices={data.devices} navigate={navigate} />}
        {place.page === 'speakers' && got.speakers && <got.speakers.Speakers account={data.account} devices={data.devices} takeoverSupported={data.takeoverSupported} onDevices={onDevices} onRescan={relink} />}
        {place.page === 'charts' && got.charts && <got.charts.Charts at={place.id} devices={data.devices} navigate={navigate} />}
        {place.page === 'partners' && got.partners && <got.partners.Partners navigate={navigate} />}
        {place.page === 'tv' && (canSettings ? (got.tv && <got.tv.TVDevices onPair={() => setPairing(true)} />) : <div className="empty"><p>这需要管理员来做。</p></div>)}
        {place.page === 'account' && got.account && (
          <got.account.Account key={String(scanOnAccount)} account={data.account} devices={data.devices} build={session.build} startScanning={scanOnAccount} onChanged={refresh} onLogout={logout} modeActions={modeActions} />
        )}
      </main>
      <HereSaid />
      <FerryBar />
      {place.page !== 'welcome' && <Dock page={place.page} devices={data.devices} navigate={navigate} dot={needsAttention} />}
      <DeskBar page={place.page} devices={data.devices} navigate={navigate} />
      {place.page !== 'account' && place.page !== 'search' && place.page !== 'more' && <footer className="colophon"><Signature /></footer>}
    </div>
    </SessionProvider>
  );
}
