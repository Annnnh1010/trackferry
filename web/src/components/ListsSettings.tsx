import { useEffect, useState } from 'react';
import { api, type ListsHome } from '../api';
import { listsChanged } from './Heart';
import { NotesIcon, Setting } from './Setting';

const choices: { id: ListsHome['home']; says: string }[] = [
  { id: 'local', says: '存在这台 NAS 上，曲库的歌、在线的歌都能放；榜单存成歌单也用它' },
  { id: 'server', says: '语音点歌单找服务器上的，只放得进服务器自己有的歌' },
];
const tick = <svg viewBox="0 0 16 12" width="14" height="11" aria-hidden="true"><path d="M1.5 6.5l4 4 9-9" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" /></svg>;

const homeName = (h: ListsHome['home']) => h === 'local' ? 'TrackFerry' : '曲库服务器';

/**
 * 收藏和歌单的默认位置。收藏总是同时记在 TrackFerry 和有这首歌的曲库里；这里定的是语音点歌单找哪边的歌单，
 * 以及榜单存成歌单、导入歌单这些「建一张新的」落在哪。
 */
export function ListsSettings() {
  const [data, setData] = useState<ListsHome | null>(null);
  const [next, setNext] = useState<ListsHome['home'] | null>(null);
  const [busy, setBusy] = useState<'' | 'home' | 'copy'>('');
  const [error, setError] = useState('');
  const [copied, setCopied] = useState('');

  useEffect(() => { api.listsHome().then(setData).catch((e: Error) => setError(e.message)); }, []);

  const save = async () => {
    if (!next || busy) return;
    setBusy('home');
    setError('');
    try {
      const result = await api.setListsHome(next);
      setData((current) => current && { ...current, home: result.home });
      setNext(null);
      listsChanged();
    } catch (e) {
      setError((e as Error).message);
    } finally {
      setBusy('');
    }
  };

  const copy = async () => {
    if (busy) return;
    setBusy('copy');
    setError('');
    setCopied('');
    try {
      const c = await api.copyLists();
      setCopied(c.favorites + c.lists + c.songs === 0 ? '没有新的可复制，本地已经都有了' : `复制好了：收藏 ${c.favorites} 首，新歌单 ${c.lists} 张，歌单里的歌 ${c.songs} 首`);
      listsChanged();
    } catch (e) {
      setError((e as Error).message);
    } finally {
      setBusy('');
    }
  };

  return (
    <Setting id="lists" icon={<NotesIcon />} title="收藏和歌单" state={data ? homeName(data.home) : undefined} light={data ? 'ok' : 'off'}
      says="新歌单默认建在哪；收藏两边都会记">
      {data && <>
        <div className="home-pick" role="radiogroup" aria-label="歌单默认放在哪">
          {choices.map((c) => {
            const off = c.id === 'server' && !data.feiniu;
            return <button key={c.id} type="button" role="radio" aria-checked={data.home === c.id} disabled={!!busy || off} onClick={() => setNext(data.home === c.id ? null : c.id)}>
              <span><b>{homeName(c.id)}</b><small>{off ? '还没有开着的曲库服务器' : c.says}</small></span>
              {data.home === c.id && tick}
            </button>;
          })}
        </div>
        {next && <div className="confirm">
          <p>改成默认用{homeName(next)}？两边已有的收藏和歌单都不动，曲库页里照样能按来源看到。</p>
          <div className="card-actions">
            <button className="btn btn-small" type="button" disabled={!!busy} onClick={save}>{busy === 'home' ? '正在切换' : '确认切换'}</button>
            <button className="btn btn-small btn-quiet" type="button" disabled={!!busy} onClick={() => setNext(null)}>取消</button>
          </div>
        </div>}
        {data.feiniu && <div className="card-actions">
          <button className="btn btn-small btn-quiet" type="button" disabled={!!busy} onClick={copy}>{busy === 'copy' ? <><span className="spinner spinner-tiny" />正在复制</> : '把曲库服务器上的复制一份过来'}</button>
        </div>}
        {copied && <p className="hint" role="status">{copied}</p>}
      </>}
      {error && <p className="field-error" role="alert">{error}</p>}
    </Setting>
  );
}
