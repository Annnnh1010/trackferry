import { useCallback, useEffect, useState } from 'react';
import { api, ApiError, type CacheStatus, type FillStatus, type LXStatus, type Quality, type SourceHealth } from '../api';
import { clock } from '../copy';
import { size } from './Storage';
import { openSetting, Setting, WavesIcon, type Light } from './Setting';
import { Netease } from './Netease';
import { SourceIcon } from './SourceIcon';
import { ms, stopLabel } from '../route';

/** 洛雪脚本认的平台代号，说成人话；一个都不认时只说得含糊些。 */
const lxPlatform: Record<string, string> = { kw: '酷我', kg: '酷狗', mg: '咪咕', wy: '网易云', tx: 'QQ音乐' };
const covered = (keys?: string[]) => {
  const names = (keys ?? []).map((k) => lxPlatform[k] ?? k);
  return names.length ? names.join('、') : '平台';
};

export function Sources({ onLight }: { onLight: (l: Light) => void }) {
  const [sources, setSources] = useState<SourceHealth[]>([]);
  const [error, setError] = useState<string | null>(null);
  const [quality, setQuality] = useState<Quality | null>(null);
  const [fill, setFill] = useState<FillStatus | null>(null);
  const [lx, setLX] = useState<LXStatus | null>(null);
  const load = useCallback(() => api.library().then((r) => { setSources(r.sources ?? []); setQuality(r.quality ?? null); setFill(r.fill ?? null); setLX(r.lx ?? null); }).catch((e) => setError((e as ApiError).message)), []);
  useEffect(() => { load(); }, [load]);
  const set = async (s: SourceHealth, on: boolean) => {
    try {
      setSources((await api.setSource(s.source, on)).sources);
      setError(null);
    } catch (e) {
      setError((e as ApiError).message);
    }
  };
  const [cache, setCache] = useState<CacheStatus | null>(null);
  useEffect(() => { api.cache().then(setCache).catch(() => {}); }, []); // not there: nothing to show
  const on = sources.filter((s) => s.enabled).length;
  const down = (s: SourceHealth) => s.enabled && (s.open_until_ms ?? 0) > Date.now();
  const light: Light | null = !sources.length ? null : sources.some(down) ? 'warn' : on ? 'ok' : 'off';
  useEffect(() => { if (light) onLight(light); }, [light, onLight]);
  return (
    <Setting id="sources" icon={<WavesIcon />} title="在线音源" says="曲库没有的歌到这里找，排在前面的优先" light={light ?? 'off'} state={sources.length ? on ? `启用 ${on} 个` : '都关着' : undefined}>
      <ul className="sources">
        {sources.map((s, i) => {
          const all = s.ok + s.failed;
          return (
            <li key={s.source} className={s.enabled ? '' : 'off'}>
              <span className="source-no num">{i + 1}</span>
              <SourceIcon name={s.source} />
              <span className="source-state"><b>{stopLabel[s.source]}</b>{s.source === 'netease' && s.enabled && !down(s) && !s.last_error ? <Netease /> : <small>{!s.enabled ? '已关闭' : down(s) ? <span className="bad">连续失败，{clock(s.open_until_ms!).slice(0, 5)} 后再试</span> : s.last_at_ms ? `上次 ${clock(s.last_at_ms).slice(0, 5)}` : '启动后还没用过'}{s.last_error && s.enabled ? `，${s.last_error}` : ''}</small>}</span>
              <span className="source-time num">{s.enabled && s.last_at_ms ? ms(s.last_ms) : ''}</span>
              <span className="source-rate">{all > 0 && <><i><i style={{ width: `${s.ok / all * 100}%` }} /></i><small className="num">{s.ok} / {all}</small></>}</span>
              <label className="switch"><input type="checkbox" role="switch" checked={s.enabled} onChange={(e) => set(s, e.target.checked)} aria-label={`使用${stopLabel[s.source]}`} /><span /></label>
            </li>
          );
        })}
        {lx && (lx.ready || lx.error) && ( // 没配 lx_source 时整行都不出现，不给不用它的人添一条
          <li className={lx.ready && lx.on ? '' : 'off'}>
            <span className="source-no num" aria-hidden="true" />
            <SourceIcon name="lx" />
            <span className="source-state"><b>洛雪音源</b><small>{!lx.ready ? <span className="bad">没起来：{lx.error}</span>
              : lx.on ? `${lx.name ?? '自定义脚本'}：${covered(lx.platforms)}压着不给的歌，问它要地址`
                : '关着：只用平台自己给的地址'}</small></span>
            <span className="source-time num" />
            <span className="source-rate" />
            <label className="switch"><input type="checkbox" role="switch" checked={lx.on} disabled={!lx.ready} aria-label="使用洛雪音源" onChange={async (e) => {
              const on = e.target.checked;
              try { setLX((await api.setLX(on)).lx); setError(null); } catch (err) { setError((err as ApiError).message); }
            }} /><span /></label>
          </li>
        )}
      </ul>
      {quality && (
        <div className="kept">
          <div><b>在线音质</b><small>{quality === 'high' ? '要最高' : '省流量'}。和本机播放器、音箱的音质放在一起，在“音质”里改</small></div>
          <button className="btn btn-small btn-quiet" onClick={() => { openSetting('quality'); requestAnimationFrame(() => document.getElementById('set-quality')?.scrollIntoView({ behavior: 'smooth', block: 'start' })); }}>去改</button>
        </div>
      )}
      {fill && (
        <div className="kept">
          <div><b>补全封面和歌词</b><small>{fill.on
            ? `到开着的平台上找同一首的封面和歌词${fill.running ? `，正在找，还剩 ${fill.left.toLocaleString('zh-CN')} 张专辑` : fill.missing ? `，还有 ${fill.missing.toLocaleString('zh-CN')} 首没有封面` : '，曲库都有封面了'}`
            : '关着：缺的封面显示占位图'}</small></div>
          <label className="switch"><input type="checkbox" role="switch" checked={fill.on} aria-label="补全封面和歌词" onChange={async (e) => {
            const on = e.target.checked;
            try { setFill((await api.setFill(on)).fill); } catch (err) { setError((err as ApiError).message); }
          }} /><span /></label>
        </div>
      )}
      {cache && (
        <div className="kept">
          <div><b>听过的歌留一份</b><small>{cache.on ? <>已存 <span className="num">{cache.songs}</span> 首，{size(cache.bytes)}{cache.fallback ? '；选的位置写不进去，暂放在另一处' : ''}</> : '关着：每次都从线上取'}</small></div>
          <span className="kept-acts">
          <button className="btn btn-small btn-quiet" onClick={() => { openSetting('storage'); requestAnimationFrame(() => document.getElementById('set-storage')?.scrollIntoView({ behavior: 'smooth', block: 'start' })); }}>去看看</button>
          <label className="switch"><input type="checkbox" role="switch" checked={cache.on} aria-label="听过的歌留一份" onChange={async (e) => {
            const on = e.target.checked;
            try { setCache(await api.setCacheSongs(on)); } catch (err) { setError((err as ApiError).message); }
          }} /><span /></label>
          </span>
        </div>
      )}
      {error && <p className="field-error">{error}</p>}
    </Setting>
  );
}
