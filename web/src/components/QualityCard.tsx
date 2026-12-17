import { useEffect, useState, type ReactNode } from 'react';
import { api, ApiError, type Device, type MusicServer, type Quality } from '../api';
import { deviceTitle } from '../copy';
import { here, hereRates, useHere } from '../here';
import { useSession } from '../session';
import { NotesIcon, openSetting, Setting } from './Setting';
import { SourceIcon } from './SourceIcon';

/** 谁能把歌转小：有 ffmpeg 都能；没有时只有曲库服务器（飞牛、Navidrome、Jellyfin、Emby）能转自己的歌；都没有就只能放原文件。 */
type Conv = 'all' | 'servers' | 'none';

/**
 * 音质放在一处，按歌从哪来分三块：曲库、在线音源、Subsonic 服务器。每一行左边说是什么、右边一组分段按钮。
 * 转不了码时，转不了的选项灰掉，块底一句话说明。
 */
export function QualityCard() {
  const h = useHere();
  const [quality, setQuality] = useState<Quality | null>(null);
  const [conv, setConv] = useState<Conv | null>(null);
  const [lib, setLib] = useState<{ cast: boolean; ffmpeg: boolean; server: boolean } | null>(null);
  const [devices, setDevices] = useState<Device[] | null>(null);
  const { canSettings } = useSession(); // 曲库服务器列表只有管理员能读，成员页面不去请求
  const [servers, setServers] = useState<MusicServer[] | null>(null);
  const [busy, setBusy] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  useEffect(() => {
    api.library().then((r) => { setQuality(r.quality ?? null); setConv(convOf(r.ffmpeg, r.server_mp3)); setLib({ cast: !!r.cast_mp3, ffmpeg: !!r.ffmpeg, server: !!r.server_mp3 }); }).catch(() => {});
    api.network().then((n) => here.setRouteContext(n.current_route, n.has_both)).catch(() => {});
    api.devices().then((r) => setDevices(r.devices)).catch(() => {});
    if (canSettings) api.servers().then((r) => setServers(r.servers)).catch(() => {});
  }, [canSettings]);
  const run = async (key: string, f: () => Promise<void>) => {
    setBusy(key);
    try { await f(); setError(null); } catch (e) { setError((e as ApiError).message); } finally { setBusy(null); }
  };
  const pickQuality = (q: Quality) => run('quality', async () => setQuality((await api.setQuality(q)).quality));
  const pickCast = (mp3: boolean) => run('cast', async () => { const r = await api.setCastMP3(mp3); setLib((l) => l && { ...l, cast: r.cast_mp3 }); });
  const setMP3 = (d: Device, on: boolean) => run(d.device_id, async () => {
    const next = await api.setMP3(d.device_id, on);
    setDevices((ds) => ds && ds.map((x) => x.device_id === next.device_id ? next : x));
  });
  const serverPrefs = (s: MusicServer, prefs: { mp3?: boolean; cast_mp3?: boolean }) => run(s.id, async () => setServers((await api.keepServer(s.id, prefs)).servers));
  const go = (id: string) => { openSetting(id); requestAnimationFrame(() => document.getElementById(`set-${id}`)?.scrollIntoView({ behavior: 'smooth', block: 'start' })); };

  // 和音箱卡片里一样：开着的音箱，且转得了、或已经打开、或型号放不了无损，才出现开关。
  const noFLAC = (d: Device) => d.notes?.some((n) => n.kind === 'flac') ?? false;
  const speakers = (devices ?? []).filter((d) => d.in_account && d.mode !== 'off' && (d.can_mp3 || d.server_mp3 || d.mp3 || noFLAC(d)));
  const converting = speakers.filter((d) => d.mp3).length;
  const kbps = conv === 'none' ? 0 : h.kbps;
  const canCast = !!lib && (lib.ffmpeg || lib.server);
  const says = [
    kbps ? `网页${h.hasBothRoutes ? (h.route === 'away' ? '（在外）' : '（在家）') : ''} ${kbps}k${lib?.ffmpeg && h.codec === 'aac' ? ' AAC' : ''}` : `网页${h.hasBothRoutes ? (h.route === 'away' ? '（在外）' : '（在家）') : ''}原文件`,
    lib?.cast ? '投屏 MP3' : '',
    converting ? `${converting} 台音箱转 MP3` : '',
    quality === 'standard' ? '线上省流量' : '',
  ].filter(Boolean).join(' · ');

  return (
    <Setting id="quality" icon={<NotesIcon />} title="音质" says={says}>
      <section className="q-tile">
        <header><b>曲库</b><em>音乐文件夹、飞牛、Navidrome、Jellyfin、Emby</em></header>
        {h.hasBothRoutes ? (
          <Row
            title={h.route === 'away' ? '网页播放（当前：在外）' : '网页播放（当前：在家）'}
            hint={kbps ? `当前网址超过 ${kbps}k 先转小再放（浏览器按不同网址独立保存）` : '当前网址照原文件放（浏览器按不同网址独立保存）'}
          >
            <Seg label="当前网址的网页播放码率" value={kbps} onPick={(k) => here.setRouteQuality(h.route, k)}
              options={hereRates.map((k) => ({ value: k, label: k ? <>{k}<small>k</small></> : '原文件', off: k !== 0 && conv === 'none' }))} />
          </Row>
        ) : (
          <Row title="网页播放" hint={kbps ? `比 ${kbps}k 大的先转小再放` : '只管这台设备的浏览器'}>
            <Seg label="网页播放的码率" value={kbps} onPick={(k) => here.quality(k)}
              options={hereRates.map((k) => ({ value: k, label: k ? <>{k}<small>k</small></> : '原文件', off: k !== 0 && conv === 'none' }))} />
          </Row>
        )}
        {kbps > 0 && lib && (
          <Row title="转成" hint={!lib.ffmpeg ? 'AAC 要 ffmpeg 来转，现在都转 MP3' : h.codec === 'aac' ? 'AAC，同样码率比 MP3 好听，浏览器都能放' : 'MP3，哪里都能放'}>
            <Seg label="网页播放转码的格式" value={lib.ffmpeg ? h.codec : 'mp3'} onPick={(c) => here.codec(c)}
              options={[{ value: 'mp3' as const, label: 'MP3' }, { value: 'aac' as const, label: 'AAC', off: !lib.ffmpeg }]} />
          </Row>
        )}
        {lib && (
          <Row title="投屏" hint={lib.cast ? '无损歌先转成 320k MP3' : '电视或投放设备放不了 FLAC 时选 MP3'}>
            <Seg label="投屏时无损歌的格式" value={lib.cast} busy={busy === 'cast'} onPick={pickCast}
              options={[{ value: false, label: '原文件' }, { value: true, label: 'MP3', off: !canCast && !lib.cast }]} />
          </Row>
        )}
        {speakers.map((d) => (
          <Row key={d.device_id} title={deviceTitle(d)} hint={d.mp3 ? '无损歌先转成 320k MP3' : noFLAC(d) ? '这个型号可能放不了无损' : '音箱放无损不出声时打开'}>
            <label className="switch"><input type="checkbox" role="switch" checked={d.mp3} disabled={busy === d.device_id} onChange={(e) => void setMP3(d, e.target.checked)} aria-label={`${deviceTitle(d)}无损转 MP3`} /><span /></label>
          </Row>
        ))}
        {conv === 'none' && <p>没找到 ffmpeg，也没连上曲库服务器：转不了码，都放原文件。</p>}
        {conv === 'servers' && <p>没找到 ffmpeg：曲库服务器里的歌由服务器自己转，音乐文件夹里的照原文件放。</p>}
      </section>

      {quality && (
        <section className="q-tile">
          <header><b>在线音源</b><em>酷我、网易云等平台</em></header>
          <Row title="音质" hint={quality === 'high' ? '免费接口多是 128k，网易云会员可到 320k' : '一律 128k，起播快；音乐服务器的歌也给 MP3'}>
            <Seg label="在线音源的音质" value={quality} busy={busy === 'quality'} onPick={pickQuality}
              options={[{ value: 'high', label: '要最高' }, { value: 'standard', label: '省流量' }]} />
          </Row>
        </section>
      )}

      {servers && (
        <section className="q-tile">
          <header><b>音乐服务器</b>{servers.length > 0 && <button type="button" className="link" onClick={() => go('servers')}>管理服务器</button>}</header>
          {servers.length === 0 && (
            <Row title="还没加服务器" hint="加了之后，投屏和存到本机的格式在这里选">
              <button type="button" className="link" onClick={() => go('servers')}>去添加</button>
            </Row>
          )}
          {servers.map((s) => (
            <div key={s.id} className="q-server">
              <b className="q-name"><SourceIcon name={s.source} />{s.name}</b>
              <Row title="投屏" hint={s.cast_mp3 ? 'MP3，哪台设备都认得' : '原文件，取不到时给 MP3'}>
                <Seg label={`${s.name}投屏的格式`} value={s.cast_mp3} busy={busy === s.id} onPick={(v) => serverPrefs(s, { cast_mp3: v })}
                  options={[{ value: false, label: '原文件' }, { value: true, label: 'MP3' }]} />
              </Row>
              {s.keep
                ? (
                  <Row title="存到本机" hint={s.keep_mp3 ? '存 MP3，哪台设备都能放' : '存原文件，放不了无损的设备另取 MP3'}>
                    <Seg label={`${s.name}存到本机的格式`} value={s.keep_mp3} busy={busy === s.id} onPick={(v) => serverPrefs(s, { mp3: v })}
                      options={[{ value: false, label: '原文件' }, { value: true, label: 'MP3' }]} />
                  </Row>
                )
                : <Row title="存到本机" hint="没打开，听过的歌不存"><button type="button" className="link" onClick={() => go('servers')}>去打开</button></Row>}
            </div>
          ))}
        </section>
      )}

      <p className="q-foot">每首歌实际的格式和码率，在“此刻”页歌名下面。</p>
      {error && <p className="field-error" role="alert">{error}</p>}
    </Setting>
  );
}

function Row({ title, hint, children }: { title: ReactNode; hint: ReactNode; children: ReactNode }) {
  return (
    <div className="q-row">
      <span><b>{title}</b><small>{hint}</small></span>
      {children}
    </div>
  );
}

function Seg<T extends string | number | boolean>({ label, value, options, onPick, busy }: { label: string; value: T; options: { value: T; label: ReactNode; off?: boolean }[]; onPick: (v: T) => unknown; busy?: boolean }) {
  return (
    <div className="q-seg" role="radiogroup" aria-label={label}>
      {options.map((o) => (
        <button key={String(o.value)} type="button" role="radio" aria-checked={o.value === value} className={o.value === value ? 'on' : ''} disabled={o.off || busy} onClick={() => { if (o.value !== value) void onPick(o.value); }}>{o.label}</button>
      ))}
    </div>
  );
}

function convOf(ffmpeg: boolean | undefined, server: boolean | undefined): Conv {
  if (ffmpeg) return 'all';
  return server ? 'servers' : 'none';
}
