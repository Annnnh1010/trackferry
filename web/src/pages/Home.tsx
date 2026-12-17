import { useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState, useSyncExternalStore, type FormEvent, type ReactNode } from 'react';
import type { Command, Device, LayerName, ObserverStatus, Route, TakeoverRun } from '../api';
import { api, ApiError } from '../api';
import { useSession } from '../session';
import { localPlayer } from '../experience';
import { DesktopList, HistoryButton, RandomButton, SourceChip, TimerButton } from '../local-player/PlayerTools';
import { Cover } from '../components/Cover';
import { AcquireButton } from '../components/Acquire';
import { AddTo } from '../components/AddTo';
import { SpeakerChip } from '../components/SpeakerChip';
import { Fish } from '../components/Fish';
import { TVButtons, useTVItems } from '../components/TVButtons';
import { SwitchOutput } from '../components/SwitchOutput';
import { activeTV, commandTV, tvPosition, tvTarget } from '../tv';
import { Heart } from '../components/Heart';
import { LyricSheet, Progress, useSeek, useWords } from '../components/Lyrics';
import { Bubbles, BUBBLES, bubblesOn, TalkSheet, useTalk } from '../components/Comments';
import { Notice } from '../components/Notice';
import { Play, PlaybackTarget } from '../components/Play';
import { useToast } from '../components/Toast';
import { useTarget } from '../outputs';
import { tookNote } from '../took';
import { SourceIcon } from '../components/SourceIcon';
import { Sheet } from '../components/Sheet';
import { Quality, type QualityRef } from '../components/Quality';
import type { SongVersion } from '../api';
import { swapOn } from '../handoff';
import { connected, HERE } from '../ear';
import { startFerry } from '../ferry';
import { useEar } from '../outputs';
import { here, hereName, hereRates, hereSong, hereSounding, onlineHere, routeHere, useHere } from '../here';
import { playOn, type Playback } from '../playback';
import { onSpeaker, phaseText, sounding, useLive, type Flow, type Sounding } from '../live';
import { Buttons, HereButtons, watchText } from '../components/Speaker';
import { clock, day, deviceTitle, length, singer } from '../copy';
import type { Place } from '../nav';
import { isServer, learnSources, line, ms, onlineFrom, outcome, pushed, resolveOrigin, sourceDisplayName, stopLabel, tally } from '../route';
import { fishPicture, playingPicture, useWater } from '../stage/Stage';

const PAGE = 50;
/** Rows of the log shown at once. */
const ROWS = 12;
/** Who a row belongs to, for the log's filter. */
const kindOf = (c: Scene) => c.command?.intent_kind === 'favorite' ? 'favorite' : !c.route || c.route.decision === 'native' ? 'xiaomi' : c.route.source ?? 'library';
/** 内置的几类排在前面，自己加的服务器等按出现的顺序跟在后面。 */
const kinds = ['library', 'kuwo', 'kugou', 'migu', 'netease', 'xiaomi', 'favorite'];
const kindLabel = (k: string) => k === 'favorite' ? '收藏' : k === 'xiaomi' ? '小爱' : stopLabel[k as keyof typeof stopLabel];
/** What is on the water: a recorded request, or one just tried. */
interface Scene { key: string; said: string; asked?: string; route: Route | null; command?: Command; run?: TakeoverRun; device?: string; deviceId?: string; at?: number }

const sceneOf = (c: Command, runs: TakeoverRun[]): Scene => ({ key: `c${c.id}`, said: c.query, route: c.route, command: c, run: runs.find((r) => r.kind === 'command' && r.command_id === c.id), device: c.device_name, deviceId: c.device_id, at: c.upstream_ms });
const sceneOfPush = (r: TakeoverRun): Scene => ({ key: `r${r.id}`, said: '', route: pushed(r), run: r, device: r.device_name, deviceId: r.device_id, at: r.started_ms });

const HIDE_VOICE_HINT_KEY = 'tf-hide-voice-hint';
function readHideVoiceHint() {
  try { return localStorage.getItem(HIDE_VOICE_HINT_KEY) === '1'; } catch { return false; }
}

const narrow = matchMedia('(max-width: 760px)');
/** A phone in the hand: one screen, the log in a sheet. */
const usePhone = () => useSyncExternalStore((f) => { narrow.addEventListener('change', f); return () => narrow.removeEventListener('change', f); }, () => narrow.matches);

const sentBy = (r: Route | null, by?: string) => by ? [`${by} 点的`, r?.list && `连播${r.list}`].filter(Boolean).join('　') : r?.list ? `连播${r.list}` : '从曲库推送';

function title(s: Scene) {
  if (s.route && s.route.decision !== 'native' && s.route.title) return s.route.title;
  return s.asked || s.command?.intent_title || s.said;
}

/** The newest request, unless it left the song on the speaker playing. */
/** The browser that put a pushed song on, as the live flow of its run tells. */
const byOf = (flows: Flow[], run?: number) => (run ? flows.find((f) => f.run?.id === run)?.by : undefined);

function headline(items: Scene[], flows: Flow[]): Scene | null {
  const first = items.findIndex((x) => x.route && x.route.decision !== 'native');
  const top = items[0] ?? null;
  if (!top || first <= 0) return top;
  const song = items[first];
  if (sounding(flows, song.run?.id)) return song;
  return top.command?.intent_kind === 'favorite' && top.deviceId === song.deviceId ? song : top;
}

function HeartMark() {
  return <svg viewBox="0 0 20 18" width="20" height="18" aria-hidden="true"><path d="M10 16.6S1.4 11.6 1.4 5.9C1.4 3.3 3.4 1.4 5.8 1.4c1.8 0 3.3 1 4.2 2.6.9-1.6 2.4-2.6 4.2-2.6 2.4 0 4.4 1.9 4.4 4.5 0 5.7-8.6 10.7-8.6 10.7z" fill="currentColor" /></svg>;
}

function Crossing({ scene, trying, activeSources }: { scene: Scene | null; trying: boolean; activeSources?: LayerName[] }) {
  const water = useWater();
  const refs = useRef<(HTMLLIElement | null)[]>([]);
  const rawStops = line(scene?.route ?? null);
  const st = useMemo(() => {
    if (!activeSources) return rawStops;
    const activeSet = new Set(activeSources);
    const hasHub = rawStops.some((s) => isServer(s.name)) || activeSources.some(isServer);
    let list = rawStops;
    if (hasHub) {
      // 确保已启用的 Subsonic 服务器即使尚未产生本轮路由也出现在航线上，并收起已停用且未经过的内置平台
      const present = new Set(list.map((s) => s.name));
      const extraHubs = activeSources.filter((n) => isServer(n) && !present.has(n)).map((name) => ({
        name,
        label: stopLabel[name],
        look: 'idle' as const,
        reached: false,
        note: '',
      }));
      if (extraHubs.length) {
        list = [list[0], ...extraHubs, ...list.slice(1)];
      }
      list = list.filter((s) => s.name === 'library' || s.name === 'xiaomi' || isServer(s.name) || activeSet.has(s.name) || s.look !== 'idle');
    }
    return list;
  }, [rawStops, activeSources]);
  const key = scene?.key;
  const end = st.findIndex((s) => s.look === 'arrived');
  useEffect(() => {
    if (!water) return;
    const xs = () => refs.current.slice(0, end + 1).map((el) => { const b = el!.getBoundingClientRect(); return b.left + b.width / 2; });
    if (end < 0 || !key || !refs.current[0]?.offsetParent) { // not shown on a phone
      water.ferry([]); return; }
    water.ferry(xs());
    const again = () => water.ferry(xs(), true);
    addEventListener('resize', again);
    return () => { removeEventListener('resize', again); water.ferry([]); };
  }, [water, key, end, st.length]);
  return (
    <ol style={{ '--stops': st.length } as React.CSSProperties} className={`crossing ${st.length > 5 ? 'many ' : ''}${trying ? 'trying' : ''}`} aria-label={end >= 0 ? `由${st[end].label}播放` : undefined}>
      {st.map((s, i) => {
        const up = s.look === 'arrived' && isServer(s.name) ? resolveOrigin(s.name, scene?.route?.origin) : undefined;
        const label = up ? sourceDisplayName(s.name, up) : s.label;
        const subNote = up ? [s.label, s.note].filter(Boolean).join(' · ') : s.note;
        return (
          <li key={s.name} ref={(el) => { refs.current[i] = el; }} className={`stop stop-${s.look}`} style={{ '--i': i } as React.CSSProperties}>
            <b><SourceIcon name={s.name} origin={up} /><span>{label}</span></b><small className="num">{subNote}</small>
          </li>
        );
      })}
    </ol>
  );
}

// What was last known shows at once while it is asked for again.
let known: { obs: ObserverStatus; cmds: Command[]; runs: TakeoverRun[]; more: boolean } | null = null;

type HomeProps = { devices: Device[]; navigate: (p: Place) => void; onRelink: () => void };

/** How a song of a record is played again: from the library, or the same online song. */
function again(r?: Route | null): Playback | null {
  if (!r || r.decision === 'native') return null;
  if (r.track_id) return { single: { source: 'track', track_id: r.track_id }, song: routeHere(r) };
  if (r.online && r.source && r.source !== 'library') return { single: { source: 'online', id: r.online, title: r.title, artist: r.artist },
    song: onlineHere({ key: r.online, source: r.source, origin: r.origin, title: r.title ?? '', artist: r.artist ?? '', album: r.album, cover: r.cover, duration_ms: r.duration_ms ?? 0, restricted: false }) };
  return null;
}

export function Home({ devices, navigate, onRelink }: HomeProps) {
  const listen = localPlayer();
  const water = useWater();
  const [obs, setObs] = useState<ObserverStatus | null>(listen ? null : known?.obs ?? null);
  const [cmds, setCmds] = useState<Command[] | null>(listen ? [] : known?.cmds ?? null);
  const [runs, setRuns] = useState<TakeoverRun[]>(listen ? [] : known?.runs ?? []);
  const [more, setMore] = useState(listen ? false : known?.more ?? false);
  const [activeSources, setActiveSources] = useState<LayerName[] | undefined>(undefined);
  const [error, setError] = useState<string | null>(null);
  const [card, setCard] = useState<Scene | null>(null);
  const [said, say] = useToast();
  const [tried, setTried] = useState<Scene | null>(null);
  const [text, setText] = useState('');
  const [trying, setTrying] = useState(false);
  const [page, setPage] = useState(0);
  const [kind, setKind] = useState('');
  const [ear, setEar] = useEar(devices, true);
  const local = ear === HERE;
  const tv = activeTV(ear);
  const playback = tv?.playback;
  const [queueRead, setQueueRead] = useState(0);
  const television = useTVItems(tv, queueRead);
  const tvItems = television?.items;
  const tvPositionRef = useRef(playback);
  tvPositionRef.current = playback;
  const readTVPosition = useRef(() => tvPositionRef.current ? tvPosition(tvPositionRef.current) : 0).current;
  const speakerFilter = local || tv ? '' : ear;
  const h = useHere(), mineHere = hereSong(h);
  const phone = usePhone();
  const [history, setHistory] = useState(false);
  const [hideVoiceHint, setHideVoiceHint] = useState(readHideVoiceHint);
  const [dismissModal, setDismissModal] = useState(false);
  const [dontAskAgain, setDontAskAgain] = useState(true);
  const many = connected(devices).length > 1;
  const [big, setBig] = useState(false);
  const [loading, setLoading] = useState(false);
  const loadingMore = useRef(false);
  const log = useRef<HTMLDivElement>(null);
  const raft = useRef<HTMLDivElement>(null);

  const { canSettings } = useSession();
  // 定时刷新和播放引起的刷新会叠在一起；只用最后发出的那次，先发后到的丢掉。
  const asked = useRef(0);
  useEffect(() => { asked.current = 0; return () => { asked.current = -1; }; }, []);
  const refresh = useCallback(async () => {
    if (asked.current < 0) return;
    if (!canSettings) {
      setCmds((cur) => cur ?? []);
      return;
    }
    const mine = ++asked.current;
    try {
      const [o, c, r, srcs] = await Promise.all([api.observer(), api.commands(0, PAGE), api.takeoverRuns(200), api.sources().catch(() => null)]);
      if (mine !== asked.current) return;
      if (srcs?.sources) {
        learnSources(srcs.sources);
        setActiveSources(srcs.sources.filter((s) => s.enabled).map((s) => s.source as LayerName));
      }
      setObs(o);
      setRuns(r.runs ?? []);
      setError(null);
      known = { obs: o, cmds: c.commands, runs: r.runs ?? [], more: c.commands.length === PAGE };
      setCmds((cur) => {
        if (!cur || cur.length <= PAGE) {
          setMore(c.commands.length === PAGE);
          return c.commands;
        }
        const ids = new Set(c.commands.map((x) => x.id));
        return [...c.commands, ...cur.filter((x) => !ids.has(x.id) && x.id < (c.commands.at(-1)?.id ?? 0))];
      });
    } catch (e) {
      if (mine === asked.current) setError((e as ApiError).message);
    }
  }, [canSettings]);
  useEffect(() => {
    if (listen) return;
    refresh();
    const t = setInterval(() => { if (!document.hidden) refresh(); }, 8000);
    return () => clearInterval(t);
  }, [refresh, listen]);
  const flows = useLive().flows;
  const beat = flows.filter((f) => f.kind !== 'try').at(-1);
  useEffect(() => { if (beat) refresh(); }, [beat?.id, !!beat?.route, beat?.run?.steps?.length, beat?.done, refresh]); // eslint-disable-line react-hooks/exhaustive-deps

  // Requests, and songs sent from the library, newest first.
  const items = useMemo(() => {
    const list = (cmds ?? []).map((c) => sceneOf(c, runs));
    const oldest = more ? list.at(-1)?.at ?? 0 : 0;
    return [...list, ...runs.filter((r) => r.kind === 'push' && r.song && r.started_ms >= oldest).map(sceneOfPush)].sort((x, y) => y.at! - x.at!);
  }, [cmds, runs, more]);
  const mine = useMemo(() => speakerFilter ? items.filter((x) => x.deviceId === speakerFilter) : items, [items, speakerFilter]);
  const locally = useMemo<Scene | null>(() => mineHere && { key: `h${mineHere.key}`, said: '', route: { preview: false, decision: 'local', source: mineHere.online ? onlineFrom(mineHere.online, mineHere.source) : 'library', origin: mineHere.origin, online: mineHere.online, ms: 0, layers: [], track_id: mineHere.track_id, title: mineHere.title, artist: mineHere.artist, album: mineHere.album, cover: mineHere.cover, duration_ms: mineHere.duration_ms } as unknown as Route }, [mineHere]);
  const tvTrack = playback ? tvItems?.[playback.index] : undefined;
  const tvTitle = tvTrack?.title || playback?.current.title;
  const onTV: Scene | null = tv && playback && tvTitle ? {
    key: `tv/${tv.id}/${playback.entry}`,
    said: '',
    route: {
      preview: false, decision: 'local', source: tvTrack?.id || !(tvTrack?.online || playback.current.online) ? 'library' : onlineFrom(tvTrack?.online || playback.current.online) as Route['source'], ms: 0, layers: [],
      track_id: tvTrack?.id || playback.current.id, title: tvTitle, artist: tvTrack?.artist ?? playback.current.artist,
      album: tvTrack?.album, cover: tvTrack?.cover, duration_ms: playback.duration_ms || tvTrack?.duration_ms,
    },
  } : null;
  // A new request takes the stage, if its speaker is the one being looked at.
  const top = tv ? onTV?.key : local ? locally?.key : mine[0]?.key;
  const was = useRef({ ear, top });
  useEffect(() => {
    if (was.current.ear !== ear || (was.current.top && was.current.top !== top)) { setTried(null); setPage(0); }
    was.current = { ear, top };
  }, [ear, top]);
  const scene: Scene | null = tv ? onTV : tried ?? (local ? locally : headline(mine, flows));
  const isHere = local && !!scene && scene === locally;
  const kept = tv ? undefined : mine.find((x) => x.command?.intent_kind === 'favorite');

  const native = !scene?.route || scene.route.decision === 'native';
  const pic = native ? fishPicture : playingPicture(scene.route!, 1024);
  const ready = listen || !!tv || !!obs && !!cmds;
  useEffect(() => { if (ready) water?.show(pic); }, [water, pic.src, ready]); // eslint-disable-line react-hooks/exhaustive-deps

  const onlineKey = native ? undefined : isHere ? hereSong(h)?.online : tv ? tvTrack?.online || playback?.current.online : scene?.run?.song?.online;
  const words = useWords(native ? undefined : scene?.route?.track_id || undefined, onlineKey);
  const sung = native ? null : scene?.route;
  const talkSong = useMemo(() => (sung?.title ? { title: sung.title, artist: singer(sung.artist) ?? '', online: onlineKey || undefined } : null), [sung?.title, sung?.artist, onlineKey]);
  const talk = useTalk(talkSong);
  const [bubbles, setBubbles_] = useState(bubblesOn);
  const setBubbles = (on: boolean) => { setBubbles_(on); try { localStorage.setItem(BUBBLES, on ? '1' : '0'); } catch { /* for this visit only */ } };
  // The sheet of comments: closed, open, or open at one of them.
  const [reading, setReading] = useState<{ at?: number } | null>(null);
  useEffect(() => { setReading(null); }, [talkSong?.title, talkSong?.artist]);
  const wide = big && !!words;
  useEffect(() => {
    if (!wide) return;
    const f = (e: KeyboardEvent) => { if (e.key === 'Escape') setBig(false); };
    addEventListener('keydown', f);
    return () => removeEventListener('keydown', f);
  }, [wide]);

  const tvSound: Sounding | null = onTV && playback ? {
    phase: playback.phase === 'playing' ? 'playing' : playback.phase === 'buffering' ? 'resuming' : 'paused',
    at: playback.position_ms, since: playback.at_ms, seek: playback.seekable, read: readTVPosition,
  } : null;
  const heard = tv ? tvSound : isHere ? hereSounding(h) : sounding(flows, scene?.run?.id);
  const heardOn = scene?.deviceId;
  const speakerRun = scene?.run?.id;
  const far = useSeek(speakerRun ?? scene?.key, tv && playback?.seekable
    ? (ms, signal) => commandTV(tv.id, { action: 'seek', position_ms: Math.round(ms), revision: playback.revision, entry: playback.entry }, signal)
    : !isHere && heard?.seek && heardOn && speakerRun
      ? (ms, signal) => api.press(heardOn, 'seek', { position: Math.round(ms), run_id: speakerRun }, signal) : null);
  const now = heard, seek = isHere ? (heard?.seek ? here.seek : undefined) : far.seek;
  // What is on screen, to say its real quality and offer the other copies there are.
  const hs = isHere ? hereSong(h) : null, rs = !isHere && !tv && heard ? scene?.run?.song : undefined;
  const qref: QualityRef | null = hs ? { track: hs.track_id, online: hs.online, title: hs.title, artist: hs.artist, kbps: h.kbps, codec: h.codec }
    : rs && (rs.track_id || rs.online) ? { track: rs.track_id || undefined, online: rs.online, title: rs.title, artist: rs.artist, mp3: rs.mp3 }
    : tv && playback && (tvTrack?.id || tvTrack?.online || playback.current.id || playback.current.online)
      ? { track: tvTrack?.id || playback.current.id || undefined, online: tvTrack?.online || playback.current.online, title: tvTitle ?? '', artist: tvTrack?.artist ?? playback.current.artist ?? '' } : null;
  const swap = isHere ? (v: SongVersion) => here.swap(v.online
      ? { key: v.online, online: v.online, source: v.source as Exclude<SongVersion['source'], 'library'>, origin: v.origin ?? v.tech.upstream, title: v.title, artist: v.artist, duration_ms: v.duration_ms }
      : { key: `t${v.track_id}`, track_id: v.track_id, title: v.title, artist: singer(v.artist), album: v.album, cover: v.cover, duration_ms: v.duration_ms })
    : tv || (rs && heardOn) ? (v: SongVersion) => swapOn(tv ? tvTarget(tv.id) : heardOn!, v.online ? { online: v.online, title: v.title, artist: v.artist } : { id: v.track_id }) : undefined;

  // The raft is laid out by CSS; the water draws what stands on it.
  useLayoutEffect(() => {
    if (!water || !ready) return;
    const set = (hard: boolean) => {
      const b = raft.current?.getBoundingClientRect();
      if (!b) return;
      const r = native ? null : { x: b.left, y: b.top, w: b.width, h: b.height };
      if (hard) water.nudge(r, b.bottom - 2);
      else water.place(r, b.bottom - 2);
    };
    set(false);
    const onScroll = () => set(true);
    const onSize = () => set(true);
    addEventListener('scroll', onScroll, { passive: true });
    addEventListener('resize', onSize);
    return () => { removeEventListener('scroll', onScroll); removeEventListener('resize', onSize); };
  }, [water, ready, native, wide, many, !!words, scene?.key, !!now, obs?.paused, error]);

  const touch = (e: React.PointerEvent) => { if (water && e.clientY > water.waterline) water.ripple(e.clientX, e.clientY); };
  const last = useRef(0);
  const trail = (e: React.PointerEvent) => {
    if (e.pointerType === 'mouse' && e.timeStamp - last.current > 420) { last.current = e.timeStamp; touch(e); }
  };

  const tryIt = async (e: FormEvent) => {
    e.preventDefault();
    const said = text.trim();
    if (!said) return;
    setTrying(true);
    setError(null);
    try {
      const r = await api.tryRoute(said);
      setTried({ key: `t${Date.now()}`, said, asked: r.intent.title, route: r.route });
    } catch (err) {
      setError((err as ApiError).message);
    } finally {
      setTrying(false);
    }
  };
  const loadMore = async () => {
    if (!cmds?.length || loadingMore.current) return;
    loadingMore.current = true;
    setLoading(true);
    try {
      const r = await api.commands(cmds[cmds.length - 1].id, PAGE);
      setCmds((cur) => [...(cur ?? []), ...r.commands.filter((x) => !cur?.some((y) => y.id === x.id))]);
      setMore(r.commands.length === PAGE);
    } catch (e) {
      setError((e as ApiError).message);
    } finally {
      loadingMore.current = false;
      setLoading(false);
    }
  };
  const shown = items.filter((c) => (!kind || kindOf(c) === kind) && (!speakerFilter || c.deviceId === speakerFilter));
  const lastPage = Math.max(0, Math.ceil(shown.length / ROWS) - 1);
  const at = Math.min(page, lastPage);
  // A page that needs older records fetches them, and one ahead so that 更早 is known.
  const short = !tv && (!phone || history) && more && shown.length <= (page + 1) * ROWS;
  useEffect(() => { if (short && !loading && !error) loadMore(); }, [short, loading, error, cmds?.length]); // eslint-disable-line react-hooks/exhaustive-deps
  const turn = (n: number) => {
    setPage(n);
    if (phone) { log.current?.closest('.sheet-body')?.scrollTo({ top: 0 }); return; }
    const top = log.current?.getBoundingClientRect().top ?? 0;
    if (top < 0) scrollTo({ top: scrollY + top - 88 });
  };
  const pick = (c: Scene) => setCard(c);
  // Played again from its card: the card and the log close, the page shows what now plays.
  const played = (where: string, speaker: boolean) => {
    setCard(null);
    setHistory(false);
    setTried(null);
    scrollTo({ top: 0, behavior: 'smooth' });
    if (speaker) say({ tone: 'ok', text: `已送往${where}${tookNote()}` });
  };

  // 这首歌实际从哪个音源放的，音质标签读到后告诉这里，歌词来源就不用重复写。
  const [playedFrom, setPlayedFrom] = useState('');
  useEffect(() => { setPlayedFrom(''); }, [qref?.track, qref?.online]);
  if (!ready) return error ? <Notice tone="error" title={error} /> : <div className="boot"><span className="spinner" /></div>;

  const n = tally(mine.filter((c) => day(c.at!) === '今天' && c.command?.intent_kind !== 'favorite' && c.command?.intent_kind !== 'control').map((c) => c.route));
  const days: { label: string; items: Scene[] }[] = [];
  for (const c of shown.slice(at * ROWS, (at + 1) * ROWS)) {
    const label = day(c.at!);
    if (days.at(-1)?.label !== label) days.push({ label, items: [] });
    days.at(-1)!.items.push(c);
  }
  const ownDevice = tv?.name ?? (local ? hereName : '');
  const t = scene ? title(scene) : listen ? '今天听点什么？' : ownDevice ? `在${ownDevice}上听` : '说一声就来';
  const r = scene?.route;
  const flowOf: Place = { page: 'flow', id: scene?.command ? String(scene.command.id) : scene?.run ? `r${scene.run.id}` : undefined };
  const speakers = connected(devices);
  const deck = ownDevice ? undefined : speakers.find((d) => d.device_id === (speakerFilter || (now && scene?.deviceId))) ?? speakers.find((d) => onSpeaker(flows, d.device_id)) ?? speakers.find((d) => d.device_id === scene?.deviceId) ?? speakers[0];
  const o = scene?.run && outcome(scene.run);
  const total = isHere ? h.total || r?.duration_ms : r?.duration_ms;
  const where = isHere ? '' : scene?.at ? `${scene.device || '音箱'} ${day(scene.at) === '今天' ? '' : `${day(scene.at)} `}${clock(scene.at).slice(0, 5)}` : '试一句';

  const alerts: { tone: 'error' | 'warn' | 'info'; text: string; act?: string; go?: () => void; dismissible?: boolean }[] = tv ? [] : [
    ...(error ? [{ tone: 'error' as const, text: error }] : []),
    ...(obs?.paused === 'relink_required' ? [{ tone: 'error' as const, text: '小米登录已失效，听不到点歌', act: '重新登录', go: onRelink }] : []),
    ...(!hideVoiceHint && obs?.paused === 'unlinked' ? [{ tone: 'warn' as const, text: '还没有关联小米账号，听不到点歌', act: '关联账号', go: onRelink, dismissible: true }] : []),
    ...(!hideVoiceHint && obs?.paused === 'off' ? [{ tone: 'info' as const, text: '听歌识别已关闭，说话点歌没反应，从这里送歌照常', act: '去打开', go: () => navigate({ page: 'account' }), dismissible: true }] : []),
    ...(obs?.paused === 'sleep' ? [{ tone: 'info' as const, text: '在睡眠时段，说话点歌没反应，从这里送歌照常' }] : []),
    ...(!hideVoiceHint && obs && !obs.paused && obs.devices.length === 0 ? [{ tone: 'info' as const, text: '还没有音箱在听', act: '去选音箱', go: () => navigate({ page: 'speakers' }), dismissible: true }] : []),
  ];
  const confirmDismissHint = () => {
    setHideVoiceHint(true);
    if (dontAskAgain) {
      try { localStorage.setItem(HIDE_VOICE_HINT_KEY, '1'); } catch { /* 隐私模式忽略 */ }
    }
    setDismissModal(false);
  };
  const sign = (d: string) => <svg viewBox="0 0 24 24" width="22" height="22" fill="none" stroke="currentColor" strokeWidth="1.7" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true"><path d={d} /></svg>;
  const tail = <>
    {listen ? <TimerButton /> : tv ? <SwitchOutput key={ear} source={tvTarget(tv.id)} devices={devices} /> : isHere ? <SwitchOutput key={ear} source={HERE} devices={devices} /> : deck ? <SwitchOutput key={ear} source={deck.device_id} devices={devices} /> : null}
    {scene && !tv && !isHere && <button type="button" className="foot-btn foot-flow" onClick={() => navigate(flowOf)} aria-label="看它怎么走" title="流转">{sign('M4 7h7c3 0 3 10 6 10h3M4 17h5M16 7h4M17.5 4.5 20 7l-2.5 2.5M17.5 14.5 20 17l-2.5 2.5')}</button>}
    {talk && <button type="button" className={`foot-btn foot-talk ${bubbles ? 'on' : ''}`} aria-pressed={bubbles} onClick={() => setBubbles(!bubbles)} aria-label={bubbles ? '收起热评气泡' : '飘出热评气泡'} title={bubbles ? '收起热评' : '热评'}>{sign('M5 5.5h14a1.5 1.5 0 0 1 1.5 1.5v8.5a1.5 1.5 0 0 1-1.5 1.5h-7.5L7 20.5V17H5a1.5 1.5 0 0 1-1.5-1.5V7A1.5 1.5 0 0 1 5 5.5ZM8 10h8M8 13h5')}</button>}
    {listen ? <HistoryButton /> : phone && !tv && <button type="button" className="foot-btn" onClick={() => { setPage(0); setHistory(true); }} aria-haspopup="dialog" aria-label="点歌记录" title="点歌记录">{sign('M12 7.5V12l3 2M4.6 9.5A8 8 0 1 1 4 12M4 5.5v4.2h4.2')}</button>}
  </>;
  const chip = listen ? <SourceChip navigate={navigate} /> : <>
    <SpeakerChip devices={devices} value={ear} onChange={setEar} title="播放设备" bare={ownDevice || (deck ? deviceTitle(deck) : hereName)} televisions />
  </>;
  const record: ReactNode = <>
        <ul className="ears">
          {obs?.devices.filter((w) => !many || w.state === 'error').map((w) => <li key={w.device_id} className={w.state === 'listening' ? 'on-dot' : w.state === 'error' ? 'bad-dot' : 'off-dot'}>{w.name} {watchText[w.state]}{w.error && <span className="muted">{w.error}</span>}</li>)}
        </ul>
        <div className="log-bar" ref={log}>
          <div role="group" aria-label="由谁放">
            <button type="button" aria-pressed={!kind} onClick={() => { setKind(''); setPage(0); }}>全部</button>
            {[...new Set<string>([...kinds, ...items.map(kindOf)])].filter((k) => k === kind || items.some((c) => kindOf(c) === k)).map((k) => <button key={k} type="button" aria-pressed={kind === k} onClick={() => { setKind(kind === k ? '' : k); setPage(0); }}>{k === 'favorite' ? <HeartMark /> : <SourceIcon name={k} />}{kindLabel(k)}</button>)}
          </div>
          {many && (
            <div role="group" aria-label="哪台音箱">
              {connected(devices).map((d) => <button key={d.device_id} type="button" aria-pressed={ear === d.device_id} onClick={() => setEar(d.device_id)}>{deviceTitle(d)}</button>)}
            </div>
          )}
        </div>
        {days.map((d) => (
          <div key={d.label} className="log-day">
            <h2>{d.label}<small className="num">{d.label === '今天' && Object.entries(n).filter(([, v]) => v > 0).map(([k, v]) => `${stopLabel[k as LayerName]} ${v}`).join('　')}</small></h2>
            <ul>
              {d.items.map((c) => {
                const nat = !c.route || c.route.decision === 'native';
                const out = c.run && outcome(c.run);
                const on = card?.key === c.key;
                const playing = sounding(flows, c.run?.id);
                return (
                  <li key={c.key} className={on ? 'on' : ''}>
                    <button type="button" onClick={() => pick(c)} aria-current={on || undefined}>
                      <span className="log-time num">{clock(c.at!).slice(0, 5)}</span>
                      {nat ? <span className="cover nat-cover">{c.command?.intent_kind === 'favorite' ? <HeartMark /> : <SourceIcon name="xiaomi" />}</span> : <Cover cover={c.route!.cover} title={c.route!.title ?? c.said} artist={c.route!.artist} />}
                      <span className="log-main">
                        <b>{nat ? c.said : c.route!.title}</b>
                        <small>{nat ? (c.route?.reason || '由小爱处理') : [singer(c.route!.artist), c.said ? `“${c.said}”` : sentBy(c.route, byOf(flows, c.run?.id))].filter(Boolean).join('　')}</small>
                      </span>
                      <span className="log-end"><i>{playing ? <span className="tag tag-ok">{phaseText[playing.phase]}</span> : out && out.tone !== 'ok' && out.text !== '已播放' && <span className={`tag tag-${out.tone}`}>{out.text}</span>}</i><span>{c.device}</span><b>{c.command?.intent_kind === 'favorite' ? '收藏' : <><SourceIcon name={nat ? 'xiaomi' : c.route!.source ?? 'library'} origin={nat ? undefined : c.route!.origin} keyHint={nat ? undefined : (c.run?.song?.online ?? c.route!.online)} />{nat ? '小爱' : sourceDisplayName(c.route!.source ?? 'library', c.route!.origin, c.run?.song?.online ?? c.route!.online)}</>}</b></span>
                    </button>
                  </li>
                );
              })}
            </ul>
          </div>
        ))}
        {shown.length === 0 && <p className="log-none">{loading || more ? '正在翻更早的记录' : kind || ear ? '没有这样的记录' : '还没有记录'}</p>}
        {(lastPage > 0 || more) && (
          <nav className="pager" aria-label="翻页">
            <button type="button" disabled={at === 0} onClick={() => turn(at - 1)}>较新</button>
            <span className="num" aria-live="polite">{at + 1}{more ? '' : ` / ${lastPage + 1}`}</span>
            <button type="button" disabled={at >= lastPage} onClick={() => turn(at + 1)}>{at >= lastPage && loading ? '在翻' : '更早'}</button>
          </nav>
        )}
  </>;

  return (
    <div className="home">
      <section className={`scene ${words ? 'player' : ''} ${wide ? 'player-wide' : ''} ${many ? 'with-spks' : ''} ${scene ? '' : 'idle'}`} onPointerDown={touch} onPointerMove={trail}>
        {phone && alerts.length > 0 && <div className="scene-alerts">{alerts.map((a) => <div key={a.text} className={`scene-alert ${a.tone}`} role={a.tone === 'error' ? 'alert' : 'status'}><span>{a.text}</span><div className="scene-alert-acts">{a.act && <button type="button" onClick={a.go}>{a.act}</button>}{a.dismissible && <button type="button" className="scene-alert-x" aria-label="关闭提示" onClick={() => setDismissModal(true)}><svg viewBox="0 0 14 14" width="12" height="12" aria-hidden="true"><path d="M2.5 2.5l9 9M11.5 2.5l-9 9" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" /></svg></button>}</div></div>)}</div>}
        <div className="raft" ref={raft}>{native && <Fish water mood={trying ? 'searching' : 'idle'} />}</div>
        <div className="words">
          <div className="title" key={`t${scene?.key}`}>
          <p className="said">{listen ? isHere ? h.waiting ? '正在缓冲…' : h.on ? '正在播放' : `上次听到 ${length(h.at) || '0:00'}` : '从曲库或搜索里选一首' : isHere ? [`在${hereName}放`, h.list].filter(Boolean).join('　') : onTV ? `在${tv!.name}放` : scene ? <>{scene.said ? `“${scene.said}”` : sentBy(scene.route, byOf(flows, scene.run?.id))}<span>{where}</span></> : ownDevice ? '从曲库或搜索里选一首' : '对音箱说“小爱同学，播放晴天”'}</p>
          <h1 style={{ '--n': Math.max(3, [...t].reduce((a, c) => a + (c.charCodeAt(0) < 256 ? 0.55 : 1), 0)) } as React.CSSProperties}>{t}</h1>
          {!scene && (listen ? <div className="listen-idle"><RandomButton idle /><button className="link" onClick={() => navigate({ page: 'library' })}>去曲库</button></div>
            : <button className="link say-link" onClick={() => navigate({ page: ownDevice ? 'search' : 'say' })}>{ownDevice ? '去找歌' : '看看都能怎么说'}</button>)}
          {r && !native && <p className="by">{[singer(r.artist), singer(r.album)].filter(Boolean).join('　')}</p>}
          {qref && !native && <p className="by tech-line"><Quality key={qref.track ?? qref.online} song={qref} source={r?.source} onFrom={setPlayedFrom} onPick={swap} rate={isHere ? { value: h.kbps, rates: hereRates, pick: here.quality, codec: h.codec } : undefined} /></p>}
          {r && native && <p className="by">{r.reason || '由小爱处理'}</p>}
          {r && !native && (r.track_id || r.online) ? <div className="acts">
            <Heart key={`h${r.track_id || r.online}/${kept?.key}`} trackID={r.track_id} online={r.online} title={t} />
            <AddTo song={r.track_id ? { track_id: r.track_id } : { key: r.online! }} title={t} />
            {!listen && !r.track_id && r.online && <AcquireButton song={{ key: r.online, title: t, artist: singer(r.artist), album: singer(r.album) }} />}
          </div> : null}
          </div>
          {words && <LyricSheet key={`l${scene?.key}`} words={words} now={now} big={wide} seek={now ? seek : undefined} own={playedFrom} />}
          {(now || words) && <div className="transport" key={`p${scene?.key}`}>
            {now ? <Progress now={now} total={total} seek={seek} aim={isHere ? h.seeking : far.aim} buffered={isHere ? h.buffered : undefined} estimated={!tv && !isHere} waiting={isHere ? h.waiting : tv ? playback?.phase === 'buffering' : now.phase === 'resuming'} /> : <span />}
            {words && <button type="button" className="expand" aria-pressed={wide} aria-label={wide ? '收起歌词' : '放大歌词'} onClick={() => setBig(!big)}><svg viewBox="0 0 24 24" width="22" height="22" aria-hidden="true"><path d={wide ? 'M9 4v5H4M15 20v-5h5M4 4l5 5M20 20l-5-5' : 'M4 9V4h5M20 15v5h-5M4 4l6 6M20 20l-6-6'} fill="none" stroke="currentColor" strokeWidth="1.7" strokeLinecap="round" strokeLinejoin="round" /></svg></button>}
          </div>}
          {/* Stays while songs change: its list may be open. */}
          {tv ? <TVButtons key={tv.id} device={tv} items={tvItems} queueError={television?.error} onQueue={() => { if (!tvItems) setQueueRead((n) => n + 1); }} foot={chip} tail={tail} />
            : local ? <HereButtons foot={chip} tail={tail} /> : deck ? <Buttons key={deck.device_id} device={deck} foot={chip} tail={tail} /> : <div className="deck-foot"><span className="foot-who">{chip}</span><span className="foot-acts">{tail}</span></div>}
        </div>
        {talk && bubbles && <Bubbles key={`b${talkSong?.title}/${talkSong?.artist}`} page={talk} paused={!!reading} onOpen={(id) => setReading({ at: id })} />}
        {!listen && !tv && <Crossing scene={scene} trying={trying} activeSources={activeSources} />}
        {!listen && !tv && <div className="below">
          <div className="verdict" key={scene?.key}>
            {o ? <span className={`tag tag-${now ? (now.phase === 'playing' ? 'ok' : 'warn') : o.tone}`}>{now ? phaseText[now.phase] : o.text}</span> : scene && !isHere && !native && <span className="tag">{scene.command ? (r?.preview ? '只记录，没有出声' : '没有接管') : `${sourceDisplayName(r!.source ?? 'library', r!.origin)}，${ms(r!.ms)} 找到`}</span>}
            {r && !native && r.duration_ms ? <span className="num">{length(r.duration_ms)}</span> : null}
            {scene && r && !isHere && <button className="link" onClick={() => navigate(flowOf)}>看它怎么走</button>}
            {kept && scene && kept.deviceId === scene.deviceId && kept.at! > scene.at! && kept.key !== scene.key && !tried ? <span className="kept-note"><HeartMark />{kept.route?.reason}</span> : null}
            {r?.basis?.some((f) => f.name === '选它') && !tried ? <span className="muted more">{r.basis.find((f) => f.name === '选它')!.text}</span> : null}
            {r?.others?.length ? <span className="muted more">也有{r.others.join('、')}的版本</span> : null}
            {!native && !isHere && again(r) ? <><Play key={r!.track_id ?? r!.online} what={again(r)!} title={t} devices={devices} /><PlaybackTarget devices={devices} /></> : null}
          </div>
          <div className="recent">
            {mine.slice(0, 7).map((c) => {
              const nat = !c.route || c.route.decision === 'native';
              const name = nat ? c.said : c.route!.title ?? c.said;
              return <button key={c.key} type="button" aria-label={name} aria-current={scene?.key === c.key || undefined} onClick={() => pick(c)}>{nat ? <span className="cover nat-cover"><SourceIcon name="xiaomi" /></span> : <Cover cover={c.route!.cover} title={name} artist={c.route!.artist} />}</button>;
            })}
          </div>
          <form className="ask" onSubmit={tryIt}>
            <input value={text} onChange={(e) => setText(e.target.value)} placeholder="试一句，比如 播放周杰伦的晴天" aria-label="试一句点歌" maxLength={100} />
            <button disabled={trying || !text.trim()} aria-label="看谁来放">{trying ? <span className="spinner spinner-tiny" /> : <svg viewBox="0 0 18 14" width="18" height="14" aria-hidden="true"><path d="M1 7h15M10 1l6 6-6 6" fill="none" stroke="currentColor" strokeWidth="2" /></svg>}</button>
          </form>
        </div>}
      </section>

      {listen && !phone && <DesktopList navigate={navigate} />}
      {!listen && !tv && !phone && <section className="log">
        {alerts.length > 0 && <div className="alerts">{alerts.map((a) => <Notice key={a.text} tone={a.tone} title={a.text}>{(a.act || a.dismissible) && <div className="notice-actions">{a.act && <button className="btn btn-small" onClick={a.go}>{a.act}</button>}{a.dismissible && <button className="btn btn-quiet btn-small" onClick={() => setDismissModal(true)}>关闭</button>}</div>}</Notice>)}</div>}
        {record}
      </section>}
      {/* One sheet at a time: a record takes the place of the log and gives it back when closed. */}
      {!tv && phone && history && !card && <Sheet title="点歌记录" onClose={() => setHistory(false)}><div className="log">{record}</div></Sheet>}
      {card && <RecordCard key={card.key} scene={card} devices={devices} navigate={navigate} onClose={() => setCard(null)} onPlayed={played} />}
      {reading && talk && talkSong && <TalkSheet song={talkSong} page={talk} start={reading.at} onClose={() => setReading(null)} />}
      {dismissModal && (
        <Sheet title="关闭语音提示" className="hint-dismiss-sheet" onClose={() => setDismissModal(false)}>
          <div className="hint-dismiss">
            <p>如果平时只在网页、手机或电视上听歌，不使用小爱语音点歌，可以关闭这条提示。之后随时仍可在「音箱」页开启语音接管。</p>
            <label className="hint-dismiss-check">
              <input type="checkbox" checked={dontAskAgain} onChange={(e) => setDontAskAgain(e.target.checked)} />
              <span>不再提示</span>
            </label>
            <div className="hint-dismiss-acts">
              <button type="button" className="btn btn-quiet" onClick={() => setDismissModal(false)}>取消</button>
              <button type="button" className="btn btn-primary" onClick={confirmDismissHint}>关闭提示</button>
            </div>
          </div>
        </Sheet>
      )}
      {said}
      {far.toast}
    </div>
  );
}

/** One record of the log, opened from it: what was asked, what came of it, and playing it again. */
function RecordCard({ scene, devices, navigate, onClose, onPlayed }: { scene: Scene; devices: Device[]; navigate: (p: Place) => void; onClose: () => void; onPlayed: (where: string, speaker: boolean) => void }) {
  const r = scene.route;
  const native = !r || r.decision === 'native';
  const what = again(r);
  const [shown] = useTarget(devices);
  const speakers = connected(devices);
  // Again where it was asked for, when that speaker is still here; else where this page plays.
  const [target, setTarget] = useState(() => speakers.some((d) => d.device_id === scene.deviceId) ? scene.deviceId! : shown);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const tv = activeTV(target);
  const speaker = speakers.find((d) => d.device_id === target);
  const where = tv?.name ?? (speaker ? deviceTitle(speaker) : hereName);
  const out = scene.run && outcome(scene.run);
  const name = native ? scene.said : r!.title ?? scene.said;
  const play = async () => {
    setBusy(true);
    setError('');
    const ferry = target !== HERE ? startFerry({ to: where, title: name, stage: `正在渡往 ${where}…` }) : null;
    try {
      if (await playOn(target, what!)) {
        ferry?.done(`已送往 ${where}${tookNote()}`);
        onPlayed(where, false);
      } else {
        ferry?.fail();
      }
    } catch (e) {
      const msg = (e as Error).message;
      ferry?.fail(msg);
      setError(msg);
    } finally {
      setBusy(false);
    }
  };
  const look = () => {
    const w = [r?.title, singer(r?.artist ?? '')].filter(Boolean).join(' ');
    void import('./Search').then((m) => { m.lookFor(w); navigate({ page: 'search' }); });
  };
  return (
    <Sheet title="这条点歌" onClose={onClose} className="record-card">
      <div className="rc-song">
        {native ? <span className="cover nat-cover"><SourceIcon name="xiaomi" /></span> : <Cover cover={r!.cover} title={name} artist={r!.artist} />}
        <span><b>{name}</b>{!native && r!.artist && <small>{singer(r!.artist)}</small>}</span>
      </div>
      <dl className="rc-facts">
        <div><dt>什么时候</dt><dd>{scene.at ? `${day(scene.at)} ${clock(scene.at).slice(0, 5)}` : ''}{scene.device ? `，${scene.device}` : ''}</dd></div>
        {scene.said && <div><dt>说的是</dt><dd>“{scene.said}”</dd></div>}
        <div><dt>结果</dt><dd>{native ? (r?.reason || '由小爱处理') : [`${sourceDisplayName(r!.source ?? 'library', r!.origin, scene.run?.song?.online ?? r!.online)}找到${r!.ms ? `，${ms(r!.ms)}` : ''}`, out && out.text].filter(Boolean).join('，')}</dd></div>
      </dl>
      {what ? <>
        <button type="button" className="btn rc-play" disabled={busy} onClick={play}>
          {busy ? <span className="spinner spinner-tiny" /> : <svg viewBox="0 0 12 14" width="12" height="14" aria-hidden="true"><path d="M1 1l10 6-10 6z" fill="currentColor" /></svg>}
          在{where}再放一次
        </button>
        {error && <p className="rc-error" role="alert">{error}</p>}
      </> : native ? <p className="muted rc-none">这句是小爱自己处理的，没有可以重放的歌。</p>
        : <><p className="muted rc-none">这条记录没存下能重放的版本。</p><button type="button" className="btn rc-play" onClick={look}>去搜这首</button></>}
      <div className="rc-more">
        {what ? <SpeakerChip devices={devices} value={target} onChange={setTarget} title="换地方" bare="换地方" say="换地方" televisions inline /> : <span />}
        {(scene.command || scene.run) && <button type="button" className="link" onClick={() => navigate({ page: 'flow', id: scene.command ? String(scene.command.id) : `r${scene.run!.id}` })}>看它怎么走</button>}
      </div>
    </Sheet>
  );
}
