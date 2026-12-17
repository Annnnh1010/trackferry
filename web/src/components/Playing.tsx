import { useEffect, useState } from 'react';
import { api, ApiError, type Playing as Prefs } from '../api';
import { Pick } from './Pick';
import { Setting, NotesIcon } from './Setting';

const hours = [1, 2, 3, 4, 6, 8, 12, 24];

/** How songs follow one another. */
export function Playing() {
  const [p, setP] = useState<Prefs | null>(null);
  const [error, setError] = useState<string | null>(null);
  useEffect(() => { api.playing().then(setP).catch((e) => setError((e as ApiError).message)); }, []);
  const set = async (next: Partial<Prefs>) => {
    const was = p;
    if (p) setP({ ...p, ...next });
    try {
      setP(await api.setPlaying(next));
      setError(null);
    } catch (e) {
      setP(was);
      setError((e as ApiError).message);
    }
  };
  return (
    <Setting id="playing" icon={<NotesIcon />} title="连续播放" says="放完接着放什么，音箱、本机、电视和投放都一样">
      {p && <>
        <div className="kept">
          <div><b>单曲播完</b><small>手动排入队列的歌曲先播；标记了排除的歌单曲目不会被自动抽中。</small></div>
          <Pick label="单曲播完" value={p.single ? 'random' : 'stop'} onPick={(value) => set({ single: value === 'random' })}
            choices={[{ value: 'stop' as const, label: '播完停止' }, { value: 'random' as const, label: '继续随机放音乐' }]} />
        </div>
        {p.single && <div className="kept">
          <div><b>随机音乐来源</b><small>音乐收藏里没有可抽的歌曲时，从音乐曲库补上。</small></div>
          <Pick label="随机音乐来源" value={p.pool} onPick={(pool) => set({ pool })} choices={[{ value: 'library' as const, label: '音乐曲库' }, { value: 'favorites' as const, label: '音乐收藏' }]} />
        </div>}
        <div className="kept"><div><b>按列表播放</b><small>歌单、专辑、歌手和收藏按自己的队列继续，到尾按当前播放模式停止或循环。</small></div></div>
        <div className="kept">
          <div><b>音箱自动续播时长</b><small>达到时限后，播放完正在放的这一首。</small></div>
          <Pick label="最长放多久" value={p.hours} onPick={(h) => set({ hours: h })}
            choices={[...new Set([...hours, ...(p.hours ? [p.hours] : [])])].sort((a, b) => a - b).map((h) => ({ value: h, label: `${h} 小时` })).concat({ value: 0, label: '不限' })} />
        </div>
      </>}
      {error && <p className="field-error">{error}</p>}
    </Setting>
  );
}
