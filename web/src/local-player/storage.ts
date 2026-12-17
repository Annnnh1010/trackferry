import type { HereSong } from '../here';
import type { PlayMode } from '../api';
import type { Place } from '../nav';

export interface Source { place: Place; name: string; scroll: number; query?: string; kind?: string; side?: string }
export interface HistoryItem { song: HereSong; time: number }
export interface Snapshot {
  songs: HereSong[]; i: number; at: number; list: string; drift: boolean; mode: PlayMode; volume: number;
  source?: Source; playlist_id?: string;
}
type Position = Omit<Snapshot, 'songs'> & { revision: string; owner: string; schema: 1; current?: string };
let opened: Promise<IDBDatabase> | undefined;

function database() {
  return opened ??= new Promise<IDBDatabase>((resolve, reject) => {
    const request = indexedDB.open('trackferry-listen', 1);
    request.onupgradeneeded = () => request.result.createObjectStore('player');
    request.onsuccess = () => resolve(request.result);
    request.onerror = () => reject(request.error);
    request.onblocked = () => reject(new Error('播放器存储不可用'));
  });
}

function read<Value>(store: IDBObjectStore, key: string) {
  return new Promise<Value | undefined>((resolve, reject) => {
    const request = store.get(key);
    request.onsuccess = () => resolve(request.result);
    request.onerror = () => reject(request.error);
  });
}

export async function readPlayer(scope: string) {
  const db = await database();
  const store = db.transaction('player').objectStore('player');
  const [position, queue, history] = await Promise.all([
    read<Position>(store, scope),
    read<{ revision: string; songs: HereSong[] }>(store, scope + '/queue'),
    read<HistoryItem[]>(store, scope + '/history'),
  ]);
  const valid = position?.schema === 1 && queue?.revision === position.revision && Array.isArray(queue.songs) &&
    queue.songs[position.i]?.key === position.current && ['loop', 'shuffle', 'order', 'one'].includes(position.mode);
  return {
    history: Array.isArray(history) ? history : [],
    snapshot: valid && position && queue ? { ...position, songs: queue.songs } : undefined,
  };
}

export function safeSong(song: HereSong): HereSong {
  const { key, n, track_id, online, title, artist, album, cover, duration_ms, source, origin, automatic } = song;
  return { key, n, track_id, online, title, artist, album, cover, duration_ms, source, origin, automatic };
}

export function addHistory(entries: HistoryItem[], song: HereSong, now: number) {
  const previous = entries[0]?.song;
  const same = previous && (song.track_id ? previous.track_id === song.track_id : !!song.online && previous.online === song.online);
  return [{ song: safeSong(song), time: now }, ...entries.slice(same ? 1 : 0)].slice(0, 200);
}

export class PlayerStore {
  private revision = '';
  private written?: HereSong[];
  private owner = '';
  private claimed = false;
  private scope: string;
  private failed: () => void;
  constructor(scope: string, failed: () => void) { this.scope = scope; this.failed = failed; }

  claim() {
    this.owner = `${Date.now()}-${Math.random()}`;
    this.claimed = true;
  }

  async save(state: Snapshot) {
    if (!this.owner) return;
    const owner = this.owner, claim = this.claimed;
    this.claimed = false;
    try {
      const db = await database();
      if (owner !== this.owner) return;
      const previous = await read<Position>(db.transaction('player').objectStore('player'), this.scope);
      if (!claim && previous?.owner !== owner) return;
      const tx = db.transaction('player', 'readwrite');
      const store = tx.objectStore('player');
      tx.onabort = () => { this.written = undefined; this.claimed ||= claim; this.failed(); };
      const { songs, ...position } = state;
      if (this.written !== songs || previous?.revision !== this.revision) {
        this.revision = `${owner}/${Date.now()}-${Math.random()}`;
        store.put({ revision: this.revision, songs: songs.map(safeSong) }, this.scope + '/queue');
        this.written = songs;
      }
      store.put({ ...position, schema: 1, current: songs[state.i]?.key, owner, revision: this.revision } satisfies Position, this.scope);
    } catch { this.failed(); }
  }

  async history(song: HereSong | null) {
    try {
      const db = await database();
      const key = this.scope + '/history';
      const old = await read<HistoryItem[]>(db.transaction('player').objectStore('player'), key);
      const store = db.transaction('player', 'readwrite').objectStore('player');
      store.put(song ? addHistory(old ?? [], song, Date.now()) : [], key);
    } catch { this.failed(); }
  }
}
