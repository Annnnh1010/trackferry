import { useEffect, useLayoutEffect, useRef, useState, type RefObject } from 'react';
import { api, ApiError, type SongTech, type SongVersion } from '../api';
import { length, singer } from '../copy';
import { useHere } from '../here';
import { isServer, onlineFrom, resolveOrigin, sourceDisplayName, sourceTooltip, stopLabel } from '../route';
import { Sheet } from './Sheet';
import { ServerLogo, SourceIcon } from './SourceIcon';

/** mp3: the speaker got this lossless song converted to 320k MP3, which is what it plays.
 * kbps: the 音质 this browser plays the library at (0: the file as it is). */
export interface QualityRef { track?: number; online?: string; title: string; artist: string; mp3?: boolean; kbps?: number; codec?: string }

/** The web player's 音质 and how to change it. */
export interface RateChoice { value: number; rates: readonly number[]; pick: (kbps: number) => void; /** asked as AAC (#55); MP3 where nothing can make it */ codec?: string }

const tierName: Record<SongTech['tier'], string> = { hires: '高解析', lossless: '无损', high: '高品质', standard: '标准', '': '' };

/** The quality the song really plays at; a tap lists the other copies there are and plays one from here. */
/** The label told shortly, for a narrow screen: FLAC 24/96 for FLAC 24bit 96kHz. */
const short = (t: SongTech) => (t.tier === "hires" || t.tier === "lossless") && t.bits && t.sample_rate ? `${t.format.toUpperCase()} ${t.bits}/${+(t.sample_rate / 1000).toFixed(1)}` : t.label;
const Label = ({ tech, text = tech.label }: { tech: SongTech; text?: string }) => {
  const s = text === tech.label ? short(tech) : text;
  return s === text ? <span>{text}</span> : <span className="q-label"><i>{text}</i><i>{s}</i></span>;
};

/** Where the song comes from: the platform of an online song, or where the library keeps it. */
function From({ online, source, onlineKey, tech, tight }: { online: boolean; source?: string; onlineKey?: string; tech: SongTech | null; tight: boolean }) {
  if (online && !source) return null; // found by name: the platform is known once it plays
  if (!online && !tech) return null; // asked with its quality, so it does not change a moment later
  const upstream = resolveOrigin(source, tech?.upstream, onlineKey);
  const [icon, name, tip] = source
    ? [
        <SourceIcon name={source as Parameters<typeof SourceIcon>[0]['name']} origin={upstream} keyHint={onlineKey} />,
        sourceDisplayName(source, upstream, onlineKey),
        sourceTooltip(source, upstream, onlineKey),
      ]
    : tech?.origin === 'server' ? [<ServerLogo brand={tech.brand} />, tech.origin_name, `来源：${tech.origin_name}`]
    : tech?.origin === 'feiniu' ? [<SourceIcon name="feiniu" />, tech.origin_name, `来源：${tech.origin_name}`]
    : tech?.origin === 'folder' ? [<SourceIcon name="folder" />, tech.origin_name, `来源：${tech.origin_name}`]
    : [<SourceIcon name="library" />, '曲库', '来源：曲库'];
  return <span className={`tech-from ${tight ? 'tight' : ''}`} title={tip}>{icon}<span>{name}</span></span>;
}

/** A source's name is shown whole or not at all: where the line is too short for it and the
 *  quality, only its mark is left (the name stays in the tooltip). */
function useWhole(pill: RefObject<HTMLElement | null>, deps: unknown[]) {
  const [tight, setTight] = useState(false);
  useLayoutEffect(() => {
    const el = pill.current, line = el?.parentElement;
    if (!el || !line) return;
    const check = () => {
      const from = el.querySelector<HTMLElement>('.tech-from'), name = from?.querySelector<HTMLElement>('span');
      if (!from || !name) { setTight(false); return; }
      const gap = 6, rest = [...el.children].filter((c) => c !== from && c.tagName !== 'SMALL');
      const others = rest.reduce((n, c) => n + (c as HTMLElement).offsetWidth + parseFloat(getComputedStyle(c).marginLeft || '0'), 0);
      const mark = from.offsetWidth - name.offsetWidth - (from.classList.contains('tight') ? 0 : gap);
      const need = mark + gap + name.scrollWidth + (rest.length ? parseFloat(getComputedStyle(from).marginRight || '0') + others : 0);
      setTight(need > line.clientWidth + .5);
    };
    check();
    const ro = new ResizeObserver(check);
    ro.observe(line);
    return () => ro.disconnect();
  }, deps); // eslint-disable-line react-hooks/exhaustive-deps
  return tight;
}

/** source: an online song's platform; a library song's is asked with its quality. */
export function Quality({ song, onPick, rate, source, onFrom }: { song: QualityRef; onPick?: (v: SongVersion) => Promise<void> | void; rate?: RateChoice; source?: string; /** 告诉外面这首歌实际从哪个音源放（曲库歌为 library） */ onFrom?: (source: string) => void }) {
  const [tech, setTech] = useState<SongTech | null>(null);
  const [open, setOpen] = useState(false);
  const key = song.track ? `t${song.track}` : song.online ?? '';
  useEffect(() => {
    setTech(null);
    if (!key) return;
    const ctl = new AbortController();
    let tries = 0, t: ReturnType<typeof setTimeout> | undefined;
    const kbps = song.track ? song.kbps : undefined;
    const read = () => api.tech({ track: song.track, online: song.online, kbps, codec: song.codec }, ctl.signal).then((x) => {
      setTech(x);
      // An online song's bit rate is known once its stream has been fetched; a smaller copy
      // once it has been made, a few seconds after the song is asked for.
      const making = kbps && !x.from && (x.tier === 'hires' || x.tier === 'lossless' || (x.kbps ?? 0) > kbps * 1.1);
      if ((!x.known && song.online || making) && ++tries < 6) t = setTimeout(read, 3000);
    }, () => {});
    read();
    return () => { ctl.abort(); clearTimeout(t); };
  }, [key, song.kbps, song.codec]); // eslint-disable-line react-hooks/exhaustive-deps
  const pill = useRef<HTMLElement>(null);
  // 在线歌的平台以键里写的为准：播放路线可能还停在上一首，键却总是这首自己的。
  // 后端说了别家代放时，以实际放的那家为准。
  const keyed = !song.track && song.online ? onlineFrom(song.online) ?? '' : '';
  const playedFrom = song.track ? 'library' : tech?.source || keyed || source || '';
  useEffect(() => { if (playedFrom) onFrom?.(playedFrom); }, [playedFrom]); // eslint-disable-line react-hooks/exhaustive-deps
  const tight = useWhole(pill, [tech, playedFrom, key]);
  if (!key) return null;
  const converted = tech && song.mp3 && (tech.tier === 'hires' || tech.tier === 'lossless');
  const from = <From online={!song.track && !!song.online} source={song.track ? undefined : playedFrom || undefined} onlineKey={song.online} tech={tech} tight={tight} />;
  if (!tech) return <span ref={pill} className="tech-pill">{from}</span>;
  const [tier, title, body] = tech.from
    ? [tech.tier, `原文件 ${tech.from}，本机按选的音质放 ${tech.label}；点开换音质或版本`, <><b>转码</b><Label tech={tech} /><small>原 {tech.from}</small></>]
    : converted
    ? ['high', `原文件 ${tech.label}，转成 320k MP3 给音箱；点开换一个版本`, <><b>转码</b><span>MP3 320k</span><small>原 {tech.label}</small></>]
    : [tech.tier, tech.known ? '换一个版本' : '播放后才读得到码率；点开换一个版本', <>{tech.tier === 'hires' || tech.tier === 'lossless' ? <b>{tierName[tech.tier]}</b> : null}<Label tech={tech} /></>];
  return (
    <>
      <button ref={pill as RefObject<HTMLButtonElement>} type="button" className={`tech-pill quality q-${tier || 'plain'}`} onClick={() => setOpen(true)} aria-haspopup="dialog" title={title}>{from}{body}</button>
      {open && <Versions song={song} current={key} onPick={onPick} rate={rate} onClose={() => setOpen(false)} />}
    </>
  );
}

function Versions({ song, current, onPick, rate, onClose }: { song: QualityRef; current: string; onPick?: (v: SongVersion) => Promise<void> | void; rate?: RateChoice; onClose: () => void }) {
  const [list, setList] = useState<SongVersion[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState<string | null>(null);
  const [fresh, setFresh] = useState(0);
  useEffect(() => {
    const ctl = new AbortController();
    setList(null);
    api.versions(song.title, song.artist, fresh > 0, ctl.signal).then((x) => { setList(x.versions); setError(null); }, (e) => { if (!ctl.signal.aborted) setError((e as ApiError).message); });
    return () => ctl.abort();
  }, [song.title, song.artist, fresh]);
  const keyOf = (v: SongVersion) => v.track_id ? `t${v.track_id}` : v.online ?? '';
  const pick = async (v: SongVersion) => {
    if (!onPick) return;
    setBusy(keyOf(v));
    try { await onPick(v); onClose(); } catch (e) { setError((e as Error).message); } finally { setBusy(null); }
  };
  return (
    <Sheet title="换个版本" onClose={onClose} className="versions">
      {rate && <RatePicker rate={rate} />}
      <p className="hint">每个版本都实际取过一次，标的是真实格式和码率。{onPick ? '点一下从当前进度接着放，后面排着的歌不变。' : '等这首开始播放后才能换。'}</p>
      {!list && !error && <p className="hint"><span className="spinner spinner-tiny" />正在问曲库和各个平台</p>}
      {error && <p className="field-error" role="alert">{error}</p>}
      {list && list.length === 0 && <p className="hint">曲库和平台都没有同名同歌手的版本</p>}
      {list && list.length > 0 && (
        <ul className="version-list">
          {list.map((v) => {
            const k = keyOf(v), on = k === current;
            const up = resolveOrigin(v.source, v.origin ?? v.tech.upstream, v.online);
            const platformName = v.source === 'library'
              ? stopLabel.library
              : up && isServer(v.source)
                ? `${sourceDisplayName(v.source, up, v.online)}（${stopLabel[v.source]}）`
                : sourceDisplayName(v.source, up, v.online);
            return (
              <li key={`${k}:${v.source}:${up ?? ''}`}>
                <button type="button" disabled={on || !!v.error || !onPick || busy !== null} aria-current={on || undefined} onClick={() => pick(v)}>
                  <SourceIcon name={v.source} origin={up} keyHint={v.online} />
                  <span className="v-main"><b>{[v.title, singer(v.artist)].filter(Boolean).join(' · ')}</b><small>{[platformName, v.album, v.duration_ms ? length(v.duration_ms) : '', v.error].filter(Boolean).join(' · ')}</small></span>
                  <span className={`quality q-${v.tech.tier || 'plain'}`}>{v.error ? '放不了' : v.tech.label || '—'}</span>
                  {on ? <i className="v-now">在放</i> : busy === k ? <span className="spinner spinner-tiny" /> : null}
                </button>
              </li>
            );
          })}
        </ul>
      )}
      {list && <button type="button" className="link" onClick={() => setFresh((n) => n + 1)}>重新查一遍</button>}
    </Sheet>
  );
}

/** The web player's 音质: smaller copies for a slow or far connection, chosen per browser. */
function RatePicker({ rate }: { rate: RateChoice }) {
  const h = useHere();
  const scopeNote = h.hasBothRoutes
    ? (h.route === 'away' ? '出门时用这个音质，回家会换回来' : '在家时用这个音质')
    : '只管这台设备上的网页播放器';
  return (
    <section className="rate-pick" aria-label="本机音质">
      <div className="rate-head"><b>本机音质</b><small>{scopeNote}</small></div>
      <div className="segmented rate-seg" role="radiogroup">
        {rate.rates.map((k) => (
          <button key={k} type="button" role="radio" aria-checked={k === rate.value} className={`seg${k === rate.value ? ' on' : ''}`} onClick={() => rate.pick(k)}>
            {k ? `${k}k` : '原文件'}
          </button>
        ))}
      </div>
      <p className="hint">{rate.value
        ? `曲库里比 ${rate.value}k 大的歌，转成 ${rate.value}k ${rate.codec === 'aac' ? 'AAC（没有 ffmpeg 时仍是 MP3）' : 'MP3 '}再放，第一次要等几秒；在线的歌照原样放。`
        : '照原文件放，无损就是无损。在外网、流量或网速不够时，选个小一点的码率，同一首歌接着放不断。'}</p>
    </section>
  );
}
