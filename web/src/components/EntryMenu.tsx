import { useState } from 'react';
import { api, type Device, type ListEntry, type OnlineSong, type Single } from '../api';
import { length, singer, singers } from '../copy';
import { connected } from '../ear';
import { useTarget } from '../outputs';
import { onlineHere, trackHere } from '../here';
import type { Place } from '../nav';
import { playOn, type Playback } from '../playback';
import { sourceDisplayName, sourceTooltip } from '../route';
import { useServersSaid } from '../servers-said';
import { localPlayer } from '../experience';
import { acquireChanged, downloadIcon } from './Acquire';
import { AddToSheet } from './AddTo';
import { Heart, listsChanged } from './Heart';
import { Sheet } from './Sheet';
import { SourceIcon } from './SourceIcon';
import { SpeakerChip } from './SpeakerChip';
import { useTVOutputs } from '../tv';
import { useToast } from './Toast';
import { lookFor } from '../pages/Search';

const icon = (d: string) => <svg viewBox="0 0 24 24" width="22" height="22" fill="none" stroke="currentColor" strokeWidth="1.7" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true"><path d={d} /></svg>;

/** The online song a list entry stands for, when the library does not have it. */
export function entryOnline(e: ListEntry): OnlineSong | null {
  return e.state === 'online' && e.key ? { key: e.key, source: (e.source ?? 'kuwo') as OnlineSong['source'], origin: e.origin, title: e.title, artist: e.artist, album: e.album, duration_ms: e.duration_ms ?? 0, restricted: false, cover: e.cover } : null;
}

/** The entry on its own, to put after the song that is on or at the end. */
function alone(e: ListEntry): Playback | null {
  if (e.track) return { single: { source: 'track', track_id: e.track.id }, song: trackHere(e.track) };
  const o = entryOnline(e);
  if (!o) return null;
  const single: Single = { source: 'online', id: o.key, title: e.title, artist: e.artist };
  return { single, song: onlineHere(o) };
}

/** What else can be done with a song of a list: play the list from it, put it next or last, keep it. */
export function EntryMenu({ e, from, devices, navigate, list }: { e: ListEntry; from: Playback | null; devices: Device[]; navigate: (p: Place) => void;
  /** The playlist the song is shown in, when songs can be taken out of it. */
  list?: { id: string; name: string } }) {
  const said = useServersSaid();
  const [open, setOpen] = useState(false);
  const [adding, setAdding] = useState(false);
  const [target, setTarget] = useTarget(devices);
  const [toast, say] = useToast();
  const tvs = useTVOutputs();
  const one = alone(e);
  const song = e.track ? { track_id: e.track.id } : e.key && e.state === 'online' ? { key: e.key, title: e.title, artist: e.artist, album: e.album } : null;
  const send = async (how: 'now' | 'next' | 'last') => {
    const what = how === 'now' ? from : one;
    setOpen(false);
    if (!what) return;
    say(null);
    try {
      const result = await playOn(target, what, how);
      if (result === 'queued') say({ tone: 'ok', text: `《${e.title}》已排到${how === 'next' ? '下一首' : '队尾'}` });
    } catch (x) { say({ tone: 'bad', text: (x as Error).message }); }
  };
  const drop = async () => {
    if (!list) return;
    setOpen(false);
    say({ tone: 'busy', text: `正在从「${list.name}」里移除` });
    try {
      const r = await api.removeFromList(list.id, e.ref);
      say({ tone: 'ok', text: r.changed ? `已从「${list.name}」里移除《${e.title}》` : `「${list.name}」里已经没有这首了` });
      listsChanged();
    } catch (x) { say({ tone: 'bad', text: (x as Error).message }); }
  };
  const look = () => { setOpen(false); lookFor(`${e.title} ${e.artist}`.trim()); navigate({ page: 'search' }); };
  const download = async () => {
    setOpen(false);
    try {
      const r = await api.enqueueAcquire([{ key: e.key, title: e.title, artist: e.artist, album: e.album }]);
      acquireChanged();
      if (r.tasks[0]?.status === 'existed') say({ tone: 'ok', text: `《${e.title}》曲库里已经有了` });
      else say({ tone: 'ok', text: `《${e.title}》已加入转存队列` });
    } catch (x) {
      say({ tone: 'bad', text: (x as Error).message });
    }
  };
  return (
    <>
      <button type="button" className="track-more" onClick={(x) => { x.stopPropagation(); setOpen(true); }} aria-haspopup="dialog" aria-label={`${e.title}，更多操作`}><svg viewBox="0 0 20 20" width="20" height="20" fill="currentColor" aria-hidden="true"><circle cx="4" cy="10" r="1.7" /><circle cx="10" cy="10" r="1.7" /><circle cx="16" cy="10" r="1.7" /></svg></button>
      {open && (
        <Sheet title={e.title} className="track-menu-sheet" onClose={() => setOpen(false)}>
          <p className="sheet-by">
            {[singer(e.artist), length(e.track?.duration_ms ?? e.duration_ms)].filter(Boolean).join('　')}
            {e.state === 'library' ? '　曲库有' : e.state === 'online' && e.source ? <>　<span className="hit-src" title={sourceTooltip(e.source, e.origin, e.key)}><SourceIcon name={e.source} origin={e.origin} keyHint={e.key} />{sourceDisplayName(e.source, e.origin, e.key)}</span></> : e.state === 'online' ? '　在线' : '　暂时放不了'}
            {song && <Heart trackID={song.track_id} online={song.key} title={e.title} />}
          </p>
          {!localPlayer() && (connected(devices).length > 0 || tvs.some((item) => item.online)) && <div className="track-menu-output"><SpeakerChip devices={devices} value={target} onChange={setTarget} title="播放到" showTitle televisions inline /></div>}
          {from && one && (
            <div className="send">
              <button type="button" onClick={() => send('now')}><svg viewBox="0 0 24 24" width="22" height="22" fill="currentColor" aria-hidden="true"><path d="M8 5.2v13.6L19 12z" /></svg>从这首开始</button>
              <button type="button" onClick={() => send('next')}>{icon('M4 7h10M4 12h7M4 17h7M15 11.5v7l5.5-3.5z')}下一首放</button>
            </div>
          )}
          <div className="picks plain">
            {one && <button type="button" onClick={() => send('last')}><i>{icon('M4 6h16M4 11h16M4 16h6M17 14v7M13.5 17.5h7')}</i><span><b>放到队尾</b></span></button>}
            {song && <button type="button" onClick={() => { setOpen(false); setAdding(true); }}><i>{icon('M4 7h14M4 12h9M4 17h8M18 12v8M14 16h8')}</i><span><b>加入歌单</b></span></button>}
            {!localPlayer() && !e.track && <button type="button" onClick={() => void download()}><i>{downloadIcon}</i><span><b>转存到曲库</b><small>经{said}转存进曲库</small></span></button>}
            {e.track?.album_id && <button type="button" onClick={() => { setOpen(false); navigate({ page: 'library', kind: 'album', id: e.track!.album_id! }); }}><i>{icon('M12 3.5a8.5 8.5 0 1 1 0 17 8.5 8.5 0 0 1 0-17zM12 9.6a2.4 2.4 0 1 1 0 4.8 2.4 2.4 0 0 1 0-4.8z')}</i><span><b>看专辑</b><small>{e.track.album}</small></span></button>}
            {e.track && singers(e.artist).map((a) => <button key={a} type="button" onClick={() => { setOpen(false); navigate({ page: 'library', kind: 'artist', id: a }); }}><i>{icon('M12 4a4 4 0 1 1 0 8 4 4 0 0 1 0-8zM4.5 20c1-4.4 4-6 7.5-6s6.5 1.6 7.5 6')}</i><span><b>看歌手</b><small>{a}</small></span></button>)}
            {list && <button type="button" className="pick-danger" onClick={drop}><i>{icon('M4 7h16M9 7V4.5h6V7M6.5 7l1 13h9l1-13M10 11v5.5M14 11v5.5')}</i><span><b>从这个歌单移除</b><small>{list.name}</small></span></button>}
            {!e.track && <button type="button" onClick={look}><i>{icon('M10.5 4a6.5 6.5 0 1 1 0 13 6.5 6.5 0 0 1 0-13zM15.5 15.5L20 20')}</i><span><b>去搜一下</b><small>{e.state === 'missing' ? '在线的平台都没找到能放的' : '换个版本'}</small></span></button>}
          </div>
        </Sheet>
      )}
      {adding && song && <AddToSheet song={song} title={e.title} onClose={() => setAdding(false)} say={say} />}
      {toast}
    </>
  );
}
