import { useEffect, useState } from 'react';
import { api, ApiError, sources, type OnlineOutcome, type OnlineSong, type ShelfPage, type OnlineShelf } from '../api';

export type OnlineFound = { songs: OnlineSong[]; sources: OnlineOutcome[]; page?: number; more?: boolean };
export const isDown = (s: OnlineOutcome) => s.state === 'error' || s.state === 'open';
const ONLINE_KEPT = 5 * 60_000;
const keptOnline = new Map<string, { at: number; turn: number; res: OnlineFound }>();
/** What the online sources answered a short while ago. */
function answered(q: string) {
  const k = keptOnline.get(q);
  return k && k.turn === sources.turn && Date.now() - k.at < ONLINE_KEPT ? k.res : null;
}

/** Songs the online sources know for q. They are asked only when the listener says so: asked is
    what for, and a higher turn asks again. */
export function useOnline(q: string, asked: string, turn: number) {
  const [res, setRes] = useState<OnlineFound | null>(() => answered(q));
  const [busy, setBusy] = useState(false);
  const [paging, setPaging] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const keep = (k: string, r: OnlineFound) => {
    if (r.sources.some(isDown)) return;
    if (keptOnline.size >= 30) keptOnline.delete(keptOnline.keys().next().value!);
    keptOnline.set(k, { at: Date.now(), turn: sources.turn, res: r });
  };
  useEffect(() => {
    let on = true;
    const had = q ? answered(q) : null;
    setRes(had);
    setError(null);
    setBusy(false);
    setPaging(false);
    if (!q || had || asked !== q) return;
    setBusy(true);
    api.searchOnline(q).then((r) => {
      keep(q, r);
      if (on) { setRes(r); setBusy(false); }
    }, (e) => { if (on) { setError((e as ApiError).message); setBusy(false); } });
    return () => { on = false; };
  }, [q, asked, turn]);
  /** The next page from every platform, added below; a song already shown is not repeated. */
  const more = async () => {
    if (!res?.more || paging) return;
    const at = q;
    setPaging(true);
    setError(null);
    try {
      const r = await api.searchOnline(at, (res.page ?? 1) + 1);
      const seen = new Set(res.songs.map((s) => s.key));
      const next = { ...res, songs: [...res.songs, ...r.songs.filter((s) => !seen.has(s.key))], page: r.page, more: r.more && r.songs.some((s) => !seen.has(s.key)) };
      keep(at, next);
      setRes((x) => (x === res ? next : x));
    } catch (e) {
      setError((e as ApiError).message);
    } finally {
      setPaging(false);
    }
  };
  return { res, busy, error, paging, more, down: res?.sources.filter(isDown) ?? [] };
}

const keptShelves = new Map<string, { at: number; res: ShelfPage }>();

/** Albums or artists found online for q, a page at a time; asked only once the songs were. */
export function useShelves(kind: 'album' | 'artist', q: string, asked: boolean) {
  const k = `${kind}\u0000${q}`;
  const had = () => { const x = keptShelves.get(k); return x && Date.now() - x.at < ONLINE_KEPT ? x.res : null; };
  const [res, setRes] = useState<ShelfPage | null>(had);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const keep = (r: ShelfPage) => {
    if (keptShelves.size >= 30) keptShelves.delete(keptShelves.keys().next().value!);
    keptShelves.set(k, { at: Date.now(), res: r });
  };
  useEffect(() => {
    let on = true;
    const now = had();
    setRes(now);
    setError(null);
    setBusy(false);
    if (!q || !asked || now) return;
    setBusy(true);
    api.onlineShelves(kind, q).then((r) => { keep(r); if (on) setRes(r); }, (e) => { if (on) setError((e as ApiError).message); }).finally(() => { if (on) setBusy(false); });
    return () => { on = false; };
  }, [k, asked]); // eslint-disable-line react-hooks/exhaustive-deps
  /** The next page, added below; one already shown is not repeated. */
  const more = async () => {
    if (!res?.more || busy) return;
    setBusy(true);
    setError(null);
    try {
      const r = await api.onlineShelves(kind, q, res.page + 1);
      // the same album from two platforms is shown once, as the server does within a page
      const keys = (x: OnlineShelf) => [`${x.source}:${x.id}`, `${x.name}\u0000${(x.artist ?? '').split('/')[0]}`.toLowerCase().replace(/\s+/g, '')];
      const seen = new Set(res.items.flatMap(keys));
      const next = { ...r, items: [...res.items, ...r.items.filter((x) => !keys(x).some((k) => seen.has(k)))] };
      keep(next);
      setRes(next);
    } catch (e) {
      setError((e as ApiError).message);
    } finally {
      setBusy(false);
    }
  };
  return { res, busy, error, more };
}
