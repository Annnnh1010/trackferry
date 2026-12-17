import { api, type Collection, type HereListed, type OnlineSong, type Single } from './api';
import { HERE } from './ear';
import { remoteEnabled } from './experience';
import { localPlayer } from './experience';
import { hereNow, playbackSource } from './here';
import { readPlace, type Place } from './nav';
import { commandTV, tvID } from './tv';
import { setTook } from './took';
import { QUEUE_PUSH_MOST } from './listRules';
import { cancelPendingList, listHere, playHere, playListHere, playOnlineHere, type HereSong } from './here';

type Snapshot = { list: string; tracks: HereListed[]; playlistID?: string; ordered?: boolean };
export type ListPlayback =
  | { collection: Collection; start?: number; ref?: string; at?: number; snapshot?: Snapshot }
  /** whole: 点的是一整页（「全部歌曲」），只放这一页；否则是随手翻到的几首，放完接着随机 */
  | { picks: Snapshot & { whole?: boolean }; start?: number };
/** Online songs that belong together, in their order: an artist's or an album's, from a typed search. */
export type OnlinePlayback = { online: { list: string; songs: OnlineSong[] }; start: number };
/** A row of songs as a page shows them, of the library and online: a search's. */
export type RowPlayback = { rows: { list: string; songs: HereListed[] }; start: number };
export type Playback = ListPlayback | OnlinePlayback | RowPlayback | { single: Single; song: Omit<HereSong, 'n'> };

let sending: AbortController | undefined;

/** A speaker or a television takes at most this many songs of a row at once. */
const SENT_MOST = QUEUE_PUSH_MOST;
/** The part of a long row sent to a speaker or a television: from the song tapped on, as many as
 * it takes; near the end, the ones before it fill up. start is where the tapped one is in it. */
function windowed<T>(songs: T[], start: number): { songs: T[]; start: number } {
  if (songs.length <= SENT_MOST) return { songs, start };
  const from = Math.max(0, Math.min(start, songs.length - SENT_MOST));
  return { songs: songs.slice(from, from + SENT_MOST), start: start - from };
}

/** The same selection drives both outputs. A newer play supersedes an unresolved one. */
export async function playOn(output: string, what: Playback, how: 'now' | 'next' | 'last' = 'now'): Promise<'started' | 'queued' | undefined> {
  if (output !== HERE && !remoteEnabled()) return;
  sending?.abort();
  setTook();
  sending = undefined;
  cancelPendingList();
  if (output === HERE) {
    if (localPlayer() && how === 'now') playbackSource();
    if ('online' in what) { playOnlineHere(what.online.list, what.online.songs, what.start); return 'started'; }
    if ('rows' in what) { playListHere(what.rows.list, what.rows.songs.map((x, i) => ({ ...x, ref: String(i) })), String(what.start)); return 'started'; }
    if ('single' in what) return playHere(what.song, how) ? 'queued' : 'started';
    if ('picks' in what) playListHere(what.picks.list, what.picks.tracks, what.start, !what.picks.whole);
    else if (what.snapshot) playListHere(what.snapshot.list, what.snapshot.tracks, what.ref ?? what.start, false, { playlistID: what.snapshot.playlistID, ordered: what.snapshot.ordered, position: what.at });
    else if (!await listHere(what.collection, what.ref ?? what.start, what.at)) return;
    if (localPlayer()) {
      const origin = readPlace();
      let place: Place | undefined = origin ?? undefined;
      const selection = 'collection' in what ? what.collection : null;
      if (origin?.page !== 'charts') {
        if (selection?.source === 'album' || selection?.source === 'playlist') place = { page: 'library', kind: selection.source, id: selection.id };
        if (selection?.source === 'artist') place = { page: 'library', kind: 'artist', id: selection.name };
        if (selection?.source === 'favorites') place = { page: 'library', kind: 'favorites' };
      }
      if (selection?.source !== 'library_random' && place && (place.page === 'library' || place.page === 'charts')) {
        playbackSource({ place, name: hereNow().list || (place.page === 'charts' ? '榜单' : '曲库'), scroll: scrollY });
      }
    }
    return 'started';
  }

  if ('online' in what) { const w = windowed(what.online.songs, what.start); what = { online: { ...what.online, songs: w.songs }, start: w.start }; }
  if ('rows' in what) { const w = windowed(what.rows.songs, what.start); what = { rows: { ...what.rows, songs: w.songs }, start: w.start }; }
  const controller = new AbortController();
  sending = controller;
  try {
    const tv = tvID(output);
    if (tv) {
      if ('online' in what) {
        await commandTV(tv, { action: 'load', drift: false, list: what.online.list, items: what.online.songs.map((x) => ({ online: x.key, title: x.title, artist: x.artist })), index: what.start }, controller.signal);
      } else if ('rows' in what) {
        await commandTV(tv, { action: 'load', drift: false, list: what.rows.list, items: what.rows.songs.map((x) => (x.id ? { id: x.id } : { online: x.online, title: x.title, artist: x.artist })), index: what.start }, controller.signal);
      } else if ('single' in what) {
        const item = what.single.source === 'track' ? { id: what.single.track_id } : { online: what.single.id, title: what.song.title, artist: what.song.artist };
        await commandTV(tv, { action: how === 'now' ? 'load' : 'insert', items: [item], drift: how === 'now' ? true : undefined, queue_mode: how === 'now' ? undefined : how }, controller.signal);
      } else {
        const selection = 'picks' in what ? { source: 'picks', name: what.picks.whole ? what.picks.list : undefined, track_ids: what.picks.tracks.map((t) => t.id) } : {
          source: what.collection.source,
          source_id: 'id' in what.collection ? what.collection.id : undefined,
          name: 'name' in what.collection ? what.collection.name : undefined,
          only: 'only' in what.collection ? what.collection.only : undefined,
          order: 'order' in what.collection ? what.collection.order : undefined,
        };
        await commandTV(tv, { action: 'load', ...selection, track_id: what.start, ref: 'collection' in what ? what.ref : undefined, position_ms: 'collection' in what ? what.at : undefined }, controller.signal);
      }
      return how === 'now' ? 'started' : 'queued';
    }
    if ('online' in what || 'rows' in what) {
      const r = await api.play(output, 'online' in what
        ? { source: 'songs', list: what.online.list, songs: what.online.songs.map((x) => ({ key: x.key, title: x.title, artist: x.artist })), start: what.start }
        : { source: 'songs', list: what.rows.list, songs: what.rows.songs.map((x) => (x.id ? { track_id: x.id, title: x.title, artist: x.artist } : { key: x.online, title: x.title, artist: x.artist })), start: what.start }, controller.signal);
      if (controller.signal.aborted) return;
      setTook(r.took);
    } else if ('single' in what && how !== 'now') {
      const r = await api.queueSong(output, what.single, how, controller.signal);
      if (controller.signal.aborted) return;
      if (r.queued) return 'queued';
    } else {
      const send = 'single' in what ? what.single
        : { ...('collection' in what ? { ...what.collection, ref: what.ref, position_ms: what.at } : { source: 'picks' as const, name: what.picks.whole ? what.picks.list : undefined, track_ids: what.picks.tracks.map((t) => t.id) }), track_id: what.start };
      const r = await api.play(output, send, controller.signal);
      if (controller.signal.aborted) return;
      setTook(r.took);
    }
    return 'started';
  } catch (error) {
    if (!controller.signal.aborted) throw error;
  } finally {
    if (sending === controller) sending = undefined;
  }
}

export function cancelRemotePlay() {
  sending?.abort();
  sending = undefined;
  cancelPendingList();
}
