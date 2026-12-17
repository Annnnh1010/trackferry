import type { Session } from './api.ts';
import type { Place } from './nav.ts';

export type Policy = 'local_only' | 'switchable';
export type Mode = 'home_control' | 'local_player';
export interface Experience { policy: Policy; mode: Mode; can_change_mode: boolean }
export type State = { mode: Mode | 'legacy' | 'unconfirmed'; can_change_mode: boolean };
export const changed = 'trackferry:experience-changed';
export const notifyExperience = () => dispatchEvent(new Event(changed));

export function resolveExperience(input: { confirmed: boolean; known: boolean; present: boolean; value?: unknown }): State {
  if ([input.confirmed, input.known, input.present].some((flag) => typeof flag !== 'boolean')) throw new TypeError('播放权限格式错误');
  const value = input.value as Partial<Experience> | undefined;
  if (input.confirmed) {
    if (!input.present && !input.known && value == null) return { mode: 'legacy', can_change_mode: false };
    if (input.present && value?.policy === 'local_only') return { mode: 'local_player', can_change_mode: false };
    if (input.present && value?.policy === 'switchable' && value.can_change_mode === true &&
        (value.mode === 'home_control' || value.mode === 'local_player')) return { mode: value.mode, can_change_mode: true };
  }
  return { mode: 'unconfirmed', can_change_mode: false };
}

const instanceKey = 'trackferry.experience.instance';
let instance = '';
export function readExperience(session: Session): Session {
  if (!session.authenticated) return session;
  try { instance ||= localStorage.getItem(instanceKey) ?? ''; } catch { /* session only */ }
  const present = Object.hasOwn(session, 'experience');
  const server = session.server_id;
  const confirmed = !!session.user && session.user.id > 0 && !!session.user.name &&
    ['member', 'admin'].includes(session.user.role) && typeof session.can?.settings === 'boolean' &&
    (!present || typeof server === 'string' && !!server.trim());
  const result = resolveExperience({ confirmed, known: !!instance && (!server || server === instance), present, value: session.experience });
  if (result.mode === 'unconfirmed') throw new Error('暂时无法确认播放权限');
  if (result.mode === 'legacy') return session;
  instance = server!;
  try { localStorage.setItem(instanceKey, instance); } catch { /* session only */ }
  return { ...session, experience: { ...session.experience!, mode: result.mode, can_change_mode: result.can_change_mode } };
}

export function allowedPlace(place: Place | null): place is Place {
  return !!place && ['home', 'library', 'search', 'charts', 'more', 'account', 'partners'].includes(place.page)
    && place.kind !== 'missing' && !(place.page === 'home' && place.id);
}

export function modePage() {
  return /^#\/experience(?:\/members)?$/.test(location.hash);
}

let scope = '';
let playbackOwner = '';
let generation = 0;
let changing = false;
export const playerScope = () => scope;
export const localPlayer = () => !!scope;
export const experienceVersion = () => generation;
export const remoteEnabled = () => !scope && !changing;
export function holdRemote(value: boolean) { changing = value; }
export function bindIdentityScope(session: Session | null) {
  const owner = session?.authenticated && session.user ? `${session.server_id ?? 'legacy'}:${session.user.id}` : '';
  const next = session?.experience?.mode === 'local_player' ? owner : '';
  const previous = scope;
  const sameUser = !!owner && owner === playbackOwner;
  const reset = !!playbackOwner && !sameUser;
  if (owner !== playbackOwner || previous !== next) generation++;
  scope = next;
  playbackOwner = owner;
  changing = false;
  return { previous, next, sameUser, reset };
}

export const openPlayerSheet = (name: 'queue' | 'history' | 'timer') =>
  dispatchEvent(new CustomEvent('trackferry:player-sheet', { detail: name }));

export type SourceAction =
  | { kind: 'source'; label: string; place: Place; restoreSearch?: boolean }
  | { kind: 'album'; label: string; place: Place }
  | { kind: 'artist'; label: string; place: Place }
  | { kind: 'search'; label: string; query: string; by: 'artist' | 'album' }
  | { kind: 'random'; label: string };

/** 纯听左下角智能上下文胶囊：明确来源列表 → 本地专辑/歌手或在线搜索 → 空态「随机听听」。 */
export function resolveSourceAction(
  current: { artist?: string; album?: string; album_id?: string; online?: string } | null | undefined,
  source?: { place: Place; name: string },
): SourceAction {
  const hasExplicitSource = !!source && !(source.place.page === 'library' && !source.place.kind);
  if (current && hasExplicitSource) {
    return {
      kind: 'source',
      label: source.name || '曲库',
      place: source.place,
      restoreSearch: source.place.page === 'search',
    };
  }
  if (current) {
    const album = (current.album ?? '').trim();
    const artist = (current.artist ?? '').trim();
    if (!current.online) {
      if (current.album_id && album) {
        return { kind: 'album', label: album, place: { page: 'library', kind: 'album', id: current.album_id } };
      }
      if (artist) {
        return { kind: 'artist', label: artist, place: { page: 'library', kind: 'artist', id: artist } };
      }
      if (album) {
        return { kind: 'search', label: album, query: album, by: 'album' };
      }
    } else {
      if (artist) {
        return { kind: 'search', label: artist, query: artist, by: 'artist' };
      }
      if (album) {
        return { kind: 'search', label: album, query: album, by: 'album' };
      }
    }
  }
  return { kind: 'random', label: '随机听听' };
}
