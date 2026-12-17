import { useEffect, useState, type FormEvent } from 'react';
import { api, ApiError, type NetworkCheckResult, type NetworkDeviceStatus, type NetworkState, type NetworkVerifyStart } from '../api';
import { here } from '../here';
import { qr } from '../qr';
import { LinkIcon, Setting, type Light } from './Setting';
import { Sheet } from './Sheet';
import './connection-card.css';

type WizardStep = 'input' | 'check' | 'done';

function stripProto(u: string) {
  return u.replace(/^https?:\/\//, '');
}

function deviceStatusLabel(st: NetworkDeviceStatus['status']) {
  if (st === 'ready') return { text: '已就绪', tone: 'ok' };
  if (st === 'need_update') return { text: '需要更新', tone: 'warn' };
  return { text: '在家打开一次', tone: '' };
}

function VerifyQR({ url }: { url: string }) {
  let grid: boolean[][] | null = null;
  try {
    grid = qr(url);
  } catch {
    grid = null;
  }
  if (!grid) {
    return (
      <div className="conn-qr-box">
        <p>网址较长，请关闭手机 Wi-Fi 后用手机浏览器直接打开：</p>
        <code className="mono">{url}</code>
      </div>
    );
  }
  const n = grid.length;
  return (
    <div className="conn-qr-box">
      <svg className="conn-qr-svg" viewBox={`0 0 ${n} ${n}`} role="img" aria-label="手机流量验证二维码">
        <rect width={n} height={n} fill="#fff" />
        {grid.map((row, y) =>
          row.map((on, x) => (on ? <rect key={`${x}-${y}`} x={x} y={y} width={1} height={1} fill="#111" /> : null)),
        )}
      </svg>
      <b>关掉手机 Wi-Fi，再扫一下</b>
      <p>手机打开后，这里会自动变成「可以用」，不需要登录。</p>
    </div>
  );
}

/**
 * 统一的「连接」设置卡片（支持在家/在外双地址、双检、手机扫码验证、设备就绪状态与单地址极简视图）。
 * 界面只使用「在家」「在外」，不出现 LAN/WAN/反代/回源。
 */
export function ConnectionCard({ onLight }: { onLight?: (l: Light) => void }) {
  const [net, setNet] = useState<NetworkState | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  // 编辑在家地址弹窗
  const [editHome, setEditHome] = useState(false);
  const [homeDraft, setHomeDraft] = useState('');
  const [homeErr, setHomeErr] = useState<string | null>(null);

  // 查看已登录手机和电脑列表
  const [showDevices, setShowDevices] = useState(false);

  // 「在外面也想听？」/ 修改在外地址向导
  const [wizardOpen, setWizardOpen] = useState(false);
  const [step, setStep] = useState<WizardStep>('input');
  const [awayDraft, setAwayDraft] = useState('');
  const [showHelp, setShowHelp] = useState(false);
  const [checkRes, setCheckRes] = useState<NetworkCheckResult | null>(null);
  const [verifySess, setVerifySess] = useState<NetworkVerifyStart | null>(null);
  const [phoneVerified, setPhoneVerified] = useState(false);
  const [allowHttp, setAllowHttp] = useState(false);
  const [wizardErr, setWizardErr] = useState<string | null>(null);

  // 删除在外地址确认
  const [confirmDeleteAway, setConfirmDeleteAway] = useState(false);

  const load = async () => {
    try {
      const n = await api.network();
      setNet(n);
      here.setRouteContext(n.current_route, n.has_both);
      setError(null);
    } catch (e) {
      setError((e as ApiError).message);
    }
  };

  useEffect(() => {
    void load();
  }, []);

  // 指示灯
  const light: Light = !net ? 'off' : (!net.home_url && !net.away_url) ? 'warn' : (net.away_url && !net.away_verified) ? 'warn' : 'ok';
  useEffect(() => {
    if (net) onLight?.(light);
  }, [net, light, onLight]);

  // 手机扫码验证轮询
  useEffect(() => {
    if (!wizardOpen || !verifySess || phoneVerified) return;
    const timer = window.setInterval(async () => {
      try {
        const st = await api.networkVerifyStatus(verifySess.id);
        if (st.verified) {
          setPhoneVerified(true);
        } else if (st.expired) {
          setVerifySess(null);
          setWizardErr('二维码已过期，请重新生成。');
        }
      } catch {
        // 忽略偶发抖动
      }
    }, 2000);
    return () => window.clearInterval(timer);
  }, [wizardOpen, verifySess, phoneVerified]);

  // 完成页或展开设备列表时定时刷新设备同步状态
  useEffect(() => {
    if (!(wizardOpen && step === 'done') && !showDevices) return;
    const timer = window.setInterval(() => {
      void load();
    }, 3000);
    return () => window.clearInterval(timer);
  }, [wizardOpen, step, showDevices]);

  const openAwayWizard = () => {
    setAwayDraft(net?.away_url || net?.prefill_away || '');
    setStep('input');
    setShowHelp(false);
    setCheckRes(null);
    setVerifySess(null);
    setPhoneVerified(false);
    setAllowHttp(false);
    setWizardErr(null);
    setWizardOpen(true);
  };

  const runCheck = async (e?: FormEvent) => {
    e?.preventDefault();
    const raw = awayDraft.trim();
    if (!raw || busy) return;
    setBusy(true);
    setWizardErr(null);
    setCheckRes(null);
    setVerifySess(null);
    setPhoneVerified(false);
    setAllowHttp(false);
    try {
      const res = await api.checkNetwork(raw);
      setCheckRes(res);
      setAwayDraft(res.url);
      setStep('check');
      if (res.status === 'unreachable') {
        const started = await api.startNetworkVerify(res.url);
        setVerifySess(started);
      }
    } catch (err) {
      setWizardErr((err as ApiError).message);
    } finally {
      setBusy(false);
    }
  };

  const startOptionalPhoneVerify = async () => {
    if (!checkRes || busy) return;
    setBusy(true);
    setWizardErr(null);
    try {
      const started = await api.startNetworkVerify(checkRes.url);
      setVerifySess(started);
      setPhoneVerified(false);
    } catch (err) {
      setWizardErr((err as ApiError).message);
    } finally {
      setBusy(false);
    }
  };

  const saveAway = async (forceUnverified = false) => {
    if (!checkRes || busy) return;
    setBusy(true);
    setWizardErr(null);
    try {
      const next = await api.saveAwayURL({
        url: checkRes.url,
        client_ok: phoneVerified ? true : checkRes.client_ok,
        stream_ok: checkRes.stream_ok,
        verified: phoneVerified || checkRes.can_save,
        verify_id: phoneVerified && verifySess ? verifySess.id : undefined,
        allow_http: allowHttp,
        force_unverified: forceUnverified,
      });
      setNet(next);
      here.setRouteContext(next.current_route, next.has_both);
      setStep('done');
    } catch (err) {
      setWizardErr((err as ApiError).message);
    } finally {
      setBusy(false);
    }
  };

  const saveHome = async (urlToSave: string) => {
    if (busy) return;
    setBusy(true);
    setError(null);
    setHomeErr(null);
    try {
      const next = await api.saveHomeURL(urlToSave);
      setNet(next);
      here.setRouteContext(next.current_route, next.has_both);
      setEditHome(false);
    } catch (err) {
      const msg = (err as ApiError).message;
      if (editHome) setHomeErr(msg);
      else setError(msg);
    } finally {
      setBusy(false);
    }
  };

  const removeAway = async () => {
    if (busy) return;
    setBusy(true);
    setError(null);
    try {
      const next = await api.deleteAwayURL();
      setNet(next);
      here.setRouteContext(next.current_route, next.has_both);
      setConfirmDeleteAway(false);
    } catch (err) {
      setError((err as ApiError).message);
    } finally {
      setBusy(false);
    }
  };

  const devices = net?.devices ?? [];
  const readyCount = devices.filter((d) => d.status === 'ready').length;
  const hasBoth = !!net?.has_both;
  const singleAddr = net?.home_url || net?.away_url || '';
  const stateSummary = !net
    ? undefined
    : hasBoth
      ? `现在走：${net.current_route === 'away' ? '在外' : '在家'}`
      : singleAddr
        ? stripProto(singleAddr)
        : '还没设置';

  const says = hasBoth
    ? `在家 ${stripProto(net!.home_url)} · 在外 ${stripProto(net!.away_url)}`
    : singleAddr
      ? `这台设备现在走：${net?.current_route === 'away' ? '在外' : '在家'}`
      : '填上地址后，音箱、手机和电脑就能连接这台 TrackFerry';

  return (
    <Setting id="connection" icon={<LinkIcon />} title="连接" light={light} state={stateSummary} says={says}>
      {net && (
        <>
          <div className="conn-rows">
            {!hasBoth ? (
              <>
                {net.can_edit ? (
                  <button
                    type="button"
                    className="conn-row conn-row-btn"
                    onClick={() => {
                      setHomeDraft(net.home_url || (typeof window !== 'undefined' ? window.location.origin : ''));
                      setEditHome(true);
                    }}
                  >
                    <span className="conn-row-left">
                      <b>地址</b>
                      <small className="mono">{singleAddr ? stripProto(singleAddr) : '还没有设置'}</small>
                    </span>
                    <span className="conn-row-right">
                      {net.away_url && !net.away_verified && <span className="conn-tag warn">还没验证</span>}
                      <span>›</span>
                    </span>
                  </button>
                ) : (
                  <div className="conn-row">
                    <span className="conn-row-left">
                      <b>这台设备现在走</b>
                      <small>{net.current_route === 'away' ? '在外' : '在家'}</small>
                    </span>
                  </div>
                )}

                {net.can_edit && !net.away_url && (
                  <button type="button" className="conn-row conn-row-btn" onClick={openAwayWizard}>
                    <span className="conn-row-left">
                      <b>在外面也想听？</b>
                      <small>填一个在外网址，出门自动切换并省流量</small>
                    </span>
                    <span className="conn-row-right">›</span>
                  </button>
                )}

                {net.can_edit && net.away_url && (
                  <button type="button" className="conn-row conn-row-btn" onClick={openAwayWizard}>
                    <span className="conn-row-left">
                      <b>在外</b>
                      <small className="mono">{stripProto(net.away_url)}</small>
                    </span>
                    <span className="conn-row-right">
                      {!net.away_verified && <span className="conn-tag warn">还没验证</span>}
                      {net.away_verified && !net.away_client_ok && <span className="conn-tag warn">仅音箱</span>}
                      <span>修改 ›</span>
                    </span>
                  </button>
                )}
              </>
            ) : (
              <>
                {net.can_edit ? (
                  <button
                    type="button"
                    className="conn-row conn-row-btn"
                    onClick={() => {
                      setHomeDraft(net.home_url);
                      setEditHome(true);
                    }}
                  >
                    <span className="conn-row-left">
                      <b>在家</b>
                      <small className="mono">{stripProto(net.home_url)}</small>
                    </span>
                    <span className="conn-row-right">›</span>
                  </button>
                ) : (
                  <div className="conn-row">
                    <span className="conn-row-left">
                      <b>在家</b>
                      <small className="mono">{stripProto(net.home_url)}</small>
                    </span>
                  </div>
                )}

                {net.can_edit ? (
                  <button type="button" className="conn-row conn-row-btn" onClick={openAwayWizard}>
                    <span className="conn-row-left">
                      <b>在外</b>
                      <small className="mono">{stripProto(net.away_url)}</small>
                    </span>
                    <span className="conn-row-right">
                      {!net.away_verified && <span className="conn-tag warn">还没验证</span>}
                      {net.away_verified && !net.away_client_ok && <span className="conn-tag warn">仅音箱</span>}
                      {net.away_verified && net.away_client_ok && !net.away_stream_ok && <span className="conn-tag warn">仅手机电脑</span>}
                      <span>›</span>
                    </span>
                  </button>
                ) : (
                  <div className="conn-row">
                    <span className="conn-row-left">
                      <b>在外</b>
                      <small className="mono">{stripProto(net.away_url)}</small>
                    </span>
                  </div>
                )}

                <div className="conn-row">
                  <span className="conn-row-left">
                    <b>这台设备现在走</b>
                  </span>
                  <span className="conn-row-right">
                    <span className="conn-tag ok">{net.current_route === 'away' ? '在外' : '在家'}</span>
                  </span>
                </div>

                {net.can_edit && (
                  <button type="button" className="conn-row conn-row-btn" onClick={() => setShowDevices((v) => !v)}>
                    <span className="conn-row-left">
                      <b>手机和电脑</b>
                      <small>{devices.length === 0 ? '还没有登录的手机或电脑' : `${readyCount} / ${devices.length} 台已就绪`}</small>
                    </span>
                    <span className="conn-row-right">{showDevices ? '收起' : '查看 ›'}</span>
                  </button>
                )}
              </>
            )}
          </div>

          {showDevices && net.can_edit && devices.length > 0 && (
            <div className="conn-devices">
              {devices.map((d) => {
                const badge = deviceStatusLabel(d.status);
                return (
                  <div className="conn-dev" key={d.id}>
                    <span>{d.name}</span>
                    <span className={`conn-tag ${badge.tone}`}>{badge.text}</span>
                  </div>
                );
              })}
            </div>
          )}

          {net.can_edit && net.away_in_use && (
            <div className="conn-banner">
              <span>新网址还没验证，各设备先继续用 <code className="mono">{stripProto(net.away_in_use)}</code></span>
              <button type="button" className="btn" onClick={openAwayWizard}>去验证</button>
            </div>
          )}

          {net.can_edit && net.suggest_home_url && (
            <div className="conn-banner">
              <span>家里的音箱现在绕外网取歌，改用 <code className="mono">{stripProto(net.suggest_home_url)}</code></span>
              <button type="button" className="btn btn-primary" disabled={busy} onClick={() => saveHome(net.suggest_home_url!)}>使用</button>
            </div>
          )}

          {net.can_edit && net.ip_changed_url && (
            <div className="conn-banner">
              <span>在家地址似乎已不是本机当前 IP，建议改用 <code className="mono">{stripProto(net.ip_changed_url)}</code></span>
              <button type="button" className="btn btn-primary" disabled={busy} onClick={() => saveHome(net.ip_changed_url!)}>更新</button>
            </div>
          )}

          {net.can_edit && net.away_url && (
            <div className="conn-acts" style={{ marginTop: 10 }}>
              {!confirmDeleteAway ? (
                <button type="button" className="btn btn-quiet" onClick={() => setConfirmDeleteAway(true)}>删除在外地址</button>
              ) : (
                <div className="confirm" style={{ width: '100%' }}>
                  <p>{net.using_away ? '你现在就在用它，删除后这台设备会断开。' : '删除后，在外面就打不开了。'}</p>
                  <div className="conn-acts">
                    <button type="button" className="btn btn-danger" disabled={busy} onClick={removeAway}>确认删除</button>
                    <button type="button" className="btn btn-quiet" onClick={() => setConfirmDeleteAway(false)}>取消</button>
                  </div>
                </div>
              )}
            </div>
          )}
        </>
      )}

      {error && <p className="field-error" role="alert">{error}</p>}

      {editHome && (
        <Sheet onClose={() => { setEditHome(false); setHomeErr(null); }} title="在家地址">
          <form
            className="conn-wizard"
            onSubmit={(e) => {
              e.preventDefault();
              void saveHome(homeDraft);
            }}
          >
            <p>填家里局域网里打开 TrackFerry 的地址，例如 <code className="mono">http://192.168.1.10:18561</code>。</p>
            <div className="conn-field">
              <input
                value={homeDraft}
                onChange={(e) => { setHomeDraft(e.target.value); setHomeErr(null); }}
                placeholder="http://192.168.1.10:18561"
                spellCheck={false}
                autoCapitalize="off"
                inputMode="url"
                aria-invalid={homeErr ? true : undefined}
                aria-describedby={homeErr ? 'conn-home-err' : undefined}
              />
              <button type="submit" className="btn btn-primary" disabled={busy || !homeDraft.trim()}>保存</button>
            </div>
            {homeErr && <p id="conn-home-err" className="field-error" role="alert">{homeErr}</p>}
          </form>
        </Sheet>
      )}

      {wizardOpen && (
        <Sheet
          onClose={() => setWizardOpen(false)}
          title={
            step !== 'done'
              ? '在外面也想听'
              : net?.away_in_use || !net?.away_verified
                ? '已保存，还没验证'
                : !net?.away_client_ok && net?.away_stream_ok
                  ? '已保存（仅音箱可用）'
                  : '设好了'
          }
        >
          <div className="conn-wizard">
            {step === 'input' && (
              <form className="conn-wizard" onSubmit={runCheck}>
                <h3>在外面用哪个网址打开 TrackFerry？</h3>
                <p>例如 <code className="mono">https://music.example.com</code>。没写协议时会先试 HTTPS，不通再试 HTTP。</p>
                <div className="conn-field">
                  <input
                    value={awayDraft}
                    onChange={(e) => { setAwayDraft(e.target.value); setWizardErr(null); }}
                    placeholder="https://music.example.com"
                    spellCheck={false}
                    autoCapitalize="off"
                    inputMode="url"
                    autoFocus
                  />
                  <button type="submit" className="btn btn-primary" disabled={busy || !awayDraft.trim()}>
                    {busy ? '正在检测…' : '检测并继续'}
                  </button>
                </div>
                <button type="button" className="link" style={{ alignSelf: 'flex-start' }} onClick={() => setShowHelp((v) => !v)}>
                  还没有？看看怎么准备 ›
                </button>
                {showHelp && (
                  <div className="conn-help">
                    <b>准备一个在外也能访问的网址，只需三步：</b>
                    <ol>
                      <li>给家里的 NAS 配好外网访问方式（公网域名、DDNS 或内网穿透）。</li>
                      <li>将整个网址转发到这台 TrackFerry 的端口（例如 18561），不要只转首页，否则外地音箱拿不到歌。</li>
                      <li>强烈建议开启 HTTPS 加密，避免在外登录时密码被看到。</li>
                    </ol>
                  </div>
                )}
              </form>
            )}

            {step === 'check' && checkRes && (
              <>
                <div className={`conn-verdict ${phoneVerified || checkRes.status === 'both_ok' ? (checkRes.insecure_http ? 'warn' : 'ok') : checkRes.status === 'other_service' ? 'bad' : 'warn'}`}>
                  <b>{phoneVerified ? '手机已经打开，可以用' : checkRes.message}</b>
                </div>

                {checkRes.insecure_http && checkRes.status !== 'other_service' && (
                  <label className="conn-check-row">
                    <input type="checkbox" checked={allowHttp} onChange={(e) => setAllowHttp(e.target.checked)} />
                    <span>我知道这个网址没有 HTTPS 加密，密码可能被看到，仍要保存</span>
                  </label>
                )}

                {verifySess && !phoneVerified && <VerifyQR url={verifySess.verify_url} />}

                <div className="conn-acts">
                  {(phoneVerified || checkRes.can_save) && (
                    <button
                      type="button"
                      className="btn btn-primary"
                      disabled={busy || (!!checkRes.insecure_http && !allowHttp)}
                      onClick={() => saveAway(false)}
                    >
                      {busy ? '正在保存…' : '保存'}
                    </button>
                  )}

                  {checkRes.status === 'unreachable' && !phoneVerified && (
                    <button
                      type="button"
                      className="btn"
                      disabled={busy || (!!checkRes.insecure_http && !allowHttp)}
                      onClick={() => saveAway(true)}
                    >
                      仍然保存
                    </button>
                  )}

                  {checkRes.can_save && !verifySess && !phoneVerified && (
                    <button type="button" className="btn btn-quiet" disabled={busy} onClick={startOptionalPhoneVerify}>
                      用手机流量再验证一次
                    </button>
                  )}

                  <button type="button" className="btn btn-quiet" disabled={busy} onClick={() => setStep('input')}>
                    换个网址
                  </button>
                </div>
              </>
            )}

            {step === 'done' && (
              <>
                {net?.away_in_use && <p>手机、电脑和音箱先继续用 <code className="mono">{stripProto(net.away_in_use)}</code>。从新网址打开一次后自动换过去。</p>}
                {!net?.away_in_use && !net?.away_verified && (
                  <p>已记下新网址，还没完成外网验证。用手机流量或外网打开一次这个网址后会自动生效。</p>
                )}
                {net?.away_verified && !net?.away_client_ok && net?.away_stream_ok && (
                  <p>这个网址只开放了取歌路径，外地音箱可以用它取歌；手机和电脑暂不能直接连接（需转发整个站点路径）。</p>
                )}
                {net?.away_verified && net?.away_client_ok && (
                  <p>
                    {net?.away_stream_ok ? '' : '手机和电脑在外面可用；音箱取歌路径暂不可用。'}
                    {net?.can_transcode
                      ? '在家听原文件，在外最高 320k，会自动切换。手机和电脑出门前，在家打开一次 TrackFerry 就能用。'
                      : '会自动切换。现在转不了码，在外也放原文件，比较费流量。装带 ffmpeg 的镜像，或连接飞牛/Navidrome/Jellyfin/Emby 即可开启转码。'}
                  </p>
                )}

                {net?.away_client_ok && devices.length > 0 && (
                  <div className="conn-devices">
                    {devices.map((d) => {
                      const badge = deviceStatusLabel(d.status);
                      return (
                        <div className="conn-dev" key={d.id}>
                          <span>{d.name}</span>
                          <span className={`conn-tag ${badge.tone}`}>{badge.text}</span>
                        </div>
                      );
                    })}
                  </div>
                )}

                <div className="conn-acts">
                  <button type="button" className="btn btn-primary" onClick={() => setWizardOpen(false)}>完成</button>
                </div>
              </>
            )}

            {wizardErr && <p className="field-error" role="alert">{wizardErr}</p>}
          </div>
        </Sheet>
      )}
    </Setting>
  );
}
