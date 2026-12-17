import { api, type PlayMode, type QueueScope, type TVRef, type TVTrack } from './api';
import { HERE } from './ear';
import { correctHere, hereSong, hereNow, hereTransfer, receiveHere } from './here';
import { onSpeaker, type Flow } from './live';
import { commandTV, tvID, tvPosition } from './tv';
import { setTook } from './took';

export function checkedSpeaker(flows: Flow[], id: string) {
  const f = onSpeaker(flows, id);
  return (f?.run?.song?.track_id || f?.run?.song?.online) && (f.player?.phase === 'paused' || f.player?.phase === 'playing' && f.player.ours) ? f : null;
}

export async function sendToSpeaker(speaker: string, items: TVRef[], index: number, at: number, scope: QueueScope & { mode: PlayMode }, signal?: AbortSignal) {
  if (items.some((item) => !item.id && !item.online)) throw new Error('队列里有一首歌说不清是哪首');
  setTook((await api.speakerReceive(speaker, items, index, Math.round(at), scope, signal)).took);
}

/** What one output plays, ready to be moved; release pauses it once the target plays. */
export interface Taken extends QueueScope { source: string; refs: TVRef[]; tracks?: TVTrack[]; index: number; at: number; mode: PlayMode; playing: boolean; read: number; release: (signal?: AbortSignal) => Promise<void> }

const refOf = (t: TVTrack): TVRef => (t.online ? { online: t.online, title: t.title, artist: t.artist } : { id: t.id });

/** Reads what source plays: HERE, a speaker, or a television (tv:…). */
export async function take(source: string, signal?: AbortSignal): Promise<Taken> {
  const read = Date.now();
  if (source === HERE) {
    const t = hereTransfer();
    if (!t) throw new Error('等本机开始播放后再切换');
    return { source, refs: t.items, index: t.index, at: t.position_ms, mode: t.mode, drift: t.drift, list: t.list, playlist_id:t.playlist_id, session_ms:t.session_ms, playing: true, read, release: async () => { if (!t.pauseIfCurrent()) throw new Error('本机已经换了歌，两边可能都在放'); } };
  }
  const tv = tvID(source);
  if (tv) {
    const { playback: p, items } = await api.tvSnapshot(tv, signal);
    if (!items[p.index] || p.phase === 'buffering') throw new Error('电视还没有可接续的播放');
    // tvPosition counts up to this moment, so the time the answer took is not counted twice.
    return { source, refs: items.map(refOf), tracks: items, index: p.index, at: tvPosition(p), mode: p.mode, drift: p.drift ?? false, list: p.list, playlist_id:p.playlist_id, session_ms:p.session_ms, playing: p.phase === 'playing', read: Date.now(), release: (s) => commandTV(tv, { action: 'pause', revision: p.revision, entry: p.entry }, s) };
  }
  const asked = Date.now();
  const s = await api.speakerHandoff(source, signal);
  // The server reads the position while answering: halfway between asking and the answer.
  return { source, refs: s.items, tracks: s.tracks, index: s.index, at: s.position_ms, mode: s.mode, drift: s.drift ?? false, list: s.list, playlist_id:s.playlist_id, session_ms:s.session_ms, playing: true, read: asked + (Date.now() - asked) / 2, release: (sig) => api.speakerHandoffPause(source, s.run_id, sig) };
}

const sameSong = (a?: TVRef, b?: TVRef) => !!a && !!b && (a.id ? a.id === b.id : !!a.online && a.online === b.online);

/**
 * Moves what was taken to target; the source pauses only once the target plays.
 * To HERE it must be called inside the tap that asked for it, so taken has to be read before.
 */
export async function give(taken: Taken, target: string, signal: AbortSignal) {
  const { refs, tracks, index, mode, drift, list } = taken;
  const scope = { mode, drift, list, playlist_id:taken.playlist_id, session_ms:taken.playlist_id ? Date.now() : undefined };
  const at = Math.max(0, taken.at + (taken.playing ? Date.now() - taken.read : 0));
  if (target === HERE) {
    if (!tracks) throw new Error('本机已经在放了');
    await receiveHere(tracks, index, at, scope, signal, () => taken.release(signal));
    const released = Date.now(), key = hereSong(hereNow())?.key;
    // Self-healing: the source now stands where it stopped; this device follows if it is far off.
    // The pause takes a moment to show there, so it is looked at a few times before giving up.
    // Only a television says whether it has stopped; a speaker is taken to have stopped where asked.
    if (key && tvID(taken.source)) void (async () => {
      for (let n = 0; n < 6 && !signal.aborted; n++) {
        const again = await take(taken.source, signal).catch(() => null);
        if (again && !again.playing) {
          if (again.index === index && sameSong(again.refs[index], refs[index])) correctHere(index, again.at + (Date.now() - released), key);
          break;
        }
        await new Promise((r) => setTimeout(r, 500));
      }
    })();
    return;
  }
  const tv = tvID(target);
  if (tv) await commandTV(tv, { action: 'load', items: refs, index, position_ms: Math.round(at), ...scope }, signal);
  else await sendToSpeaker(target, refs, index, at, scope, signal);
  if (!signal.aborted) await taken.release(signal);
}

/**
 * Plays another copy of the song a speaker or television is on: the rest of its list stays,
 * and it goes on from the moment it is at. The queue and position are read fresh, not kept.
 */
export async function swapOn(target: string, ref: TVRef, signal?: AbortSignal) {
  const t = await take(target, signal);
  if (!t.refs[t.index]) throw new Error('那边已经不在放这首了');
  const at = Math.round(Math.max(0, t.at + (t.playing ? Date.now() - t.read : 0)));
  const refs = t.refs.map((r, i) => (i === t.index ? ref : r));
  const scope = { mode: t.mode, drift: t.drift, list: t.list, playlist_id:t.playlist_id, session_ms:t.playlist_id ? Date.now() : undefined };
  const tv = tvID(target);
  if (tv) await commandTV(tv, { action: 'load', items: refs, index: t.index, position_ms: at, ...scope }, signal);
  else await sendToSpeaker(target, refs, t.index, at, scope, signal);
}
