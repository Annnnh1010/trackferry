import { flushSync } from 'react-dom';

export type Page = 'welcome' | 'home' | 'search' | 'flow' | 'say' | 'library' | 'speakers' | 'account' | 'more' | 'tv' | 'charts' | 'partners';
export type CatalogKind = 'artists' | 'albums' | 'tracks';
export type CatalogSort = 'name' | 'tracks' | 'added';
export interface Place {
  page: Page;
  kind?: 'album' | 'artist' | CatalogKind | 'playlist' | 'favorites' | 'playlists' | 'missing';
  id?: string;
  catalogPage?: number;
  sort?: CatalogSort;
}

export function catalogSort(kind: CatalogKind, sort?: string): CatalogSort {
  if (kind === 'tracks') return sort === 'name' ? 'name' : 'added';
  return sort === 'name' || sort === 'tracks' ? sort : kind === 'artists' ? 'tracks' : 'added';
}

export function isLibraryCatalog(place: Place | null) {
  return place?.page === 'library' && (place.kind === 'artists' || place.kind === 'albums' || place.kind === 'tracks');
}

const pages: Page[] = ['welcome', 'home', 'search', 'flow', 'say', 'library', 'speakers', 'account', 'more', 'tv', 'charts', 'partners'];

export function readPlace(): Place | null {
  const hash = location.hash.replace(/^#\/?/, '');
  const catalog = /^library\/(artists|albums|tracks)(?:\?(.*))?$/.exec(hash);
  if (catalog) {
    const kind = catalog[1] as CatalogKind;
    const query = new URLSearchParams(catalog[2]);
    const rawPage = query.get('page') ?? '';
    const page = Number(rawPage);
    return { page: 'library', kind, catalogPage: /^\d+$/.test(rawPage) && Number.isSafeInteger(page) && page > 0 ? page : 1, sort: catalogSort(kind, query.get('sort') ?? undefined) };
  }
  const [p, kind, ...rest] = hash.split('/');
  const page = p === 'commands' ? 'home' : (p as Page);
  if (!pages.includes(page)) return null;
  // 榜单 had been under 曲库: those links still lead there.
  if (page === 'library' && kind === 'charts') return { page: 'charts', id: /^[a-z]+$/.test(rest[0] ?? '') ? rest[0] : undefined };
  if (page === 'charts') {
    const at = [kind, rest[0]].filter((x) => x && /^[a-z0-9]+$/.test(x)).join('/');
    return at ? { page, id: at } : { page };
  }
  if (page === 'library' && (kind === 'album' || kind === 'artist' || kind === 'playlist') && rest.length) {
    try { return { page, kind, id: decodeURIComponent(rest.join('/')) }; } catch { return { page }; }
  }
  if (page === 'library' && (kind === 'missing' || kind === 'favorites' || kind === 'playlists')) return { page, kind };
  if (page === 'tv' && /^[a-f0-9]{32}$/.test(kind ?? '')) return { page: 'home', id: kind };
  if (page === 'flow' && /^r?\d+$/.test(kind ?? '')) return { page, id: kind };
  return { page };
}

export function href(p: Place) {
  if (p.page === 'flow' && p.id) return `#/flow/${p.id}`;
  if (p.page === 'charts' && p.id) return `#/charts/${p.id}`; // 平台/榜单，都是小写字母
  if (p.page === 'library' && (p.kind === 'artists' || p.kind === 'albums' || p.kind === 'tracks')) {
    const query = new URLSearchParams();
    const sort = catalogSort(p.kind, p.sort);
    if (sort !== catalogSort(p.kind)) query.set('sort', sort);
    if (p.catalogPage && p.catalogPage > 1) query.set('page', String(p.catalogPage));
    return `#/library/${p.kind}${query.size ? `?${query}` : ''}`;
  }
  return `#/${p.page}${p.kind ? `/${p.kind}${p.id ? `/${encodeURIComponent(p.id)}` : ''}` : ''}`;
}

type VT = Document & { startViewTransition?: (f: () => void) => { finished: Promise<void>; ready: Promise<void>; updateCallbackDone: Promise<void> } };

/** Runs a state change as a view transition; `from` morphs into the element named "hero". */
export function morph(change: () => void, from?: Element | null) {
  const d = document as VT;
  const el = from as HTMLElement | null | undefined;
  // On a phone a transition freezes the whole screen to photograph it; only a cover that flies is worth that.
  // The press is painted first, then the page changes.
  if (!el && matchMedia('(max-width: 760px)').matches && !document.hidden) {
    let done = false;
    const go = () => { if (!done) { done = true; flushSync(change); } };
    requestAnimationFrame(() => setTimeout(go));
    setTimeout(go, 80); // frames may be held back
    return;
  }
  if (!d.startViewTransition || document.hidden || matchMedia('(prefers-reduced-motion: reduce)').matches) return change();
  if (el) el.style.viewTransitionName = 'hero';
  const t = d.startViewTransition(() => {
    if (el) el.style.viewTransitionName = '';
    flushSync(change);
  });
  for (const p of [t.ready, t.finished, t.updateCallbackDone]) p.catch(() => {});
}
