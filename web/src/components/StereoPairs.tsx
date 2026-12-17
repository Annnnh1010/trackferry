import { useEffect, useMemo, useRef, useState, type KeyboardEvent } from 'react';
import { api, ApiError, type Device, type StereoPair, type StereoPlayAPI, type TakeoverRun } from '../api';
import { deviceTitle, isOnline } from '../copy';
import { outcome } from '../route';
import { Notice } from './Notice';
import { RunSteps } from './Run';
import { Sheet } from './Sheet';
import { useToast } from './Toast';

type TestAPI = Exclude<StereoPlayAPI, ''>;
type TestSource = 'stereo_tone' | 'library';
type PickSlot = 'lead' | 'peer' | null;

export const STEREO_ROUTES: { value: TestAPI; title: string; method: string; hint: string; badge?: string }[] = [
  {
    value: 'url',
    title: '直推地址',
    method: 'player_play_url',
    badge: '推荐先试',
    hint: '小爱 Pro（LX06）、Sound / Sound Pro 等立体声常用',
  },
  {
    value: 'music_type',
    title: '音乐模式',
    method: 'player_play_music · MUSIC',
    hint: '带正式音乐标识，部分固件可启用灯效与更稳播控',
  },
  {
    value: 'music',
    title: '标准模式',
    method: 'player_play_music',
    hint: '默认单机接管接口，适合作为对照排查',
  },
];

export function stereoRouteLabel(playAPI: StereoPlayAPI): string {
  const found = STEREO_ROUTES.find((r) => r.value === playAPI);
  return found ? `${found.title}（${found.method}）` : '未实测';
}

export function stereoRoleOf(deviceID: string, pairs: StereoPair[]): { text: string; active: boolean } | null {
  for (const p of pairs) {
    if (p.lead_device_id === deviceID) {
      return {
        text: p.verified ? `立体声 · 主推（${p.name}）` : `立体声 · 待确认（${p.name}）`,
        active: p.verified,
      };
    }
    if (p.peer_device_id === deviceID) {
      return {
        text: p.verified ? `立体声 · 跟随「${p.lead_name}」` : `立体声 · 待确认（${p.name}）`,
        active: p.verified,
      };
    }
  }
  return null;
}

export function StereoPairsSection({
  devices,
  pairs,
  streamReady,
  linked,
  onChanged,
}: {
  devices: Device[];
  pairs: StereoPair[];
  streamReady: boolean;
  linked: boolean;
  onChanged: () => void;
}) {
  const [editing, setEditing] = useState<StereoPair | 'new' | null>(null);
  const [deleting, setDeleting] = useState<string | null>(null);
  const [toast, say] = useToast();

  const present = useMemo(() => devices.filter((d) => d.in_account), [devices]);
  const usedIDs = useMemo(() => {
    const set = new Set<string>();
    for (const p of pairs) {
      set.add(p.lead_device_id);
      set.add(p.peer_device_id);
    }
    return set;
  }, [pairs]);
  const freeCount = present.filter((d) => !usedIDs.has(d.device_id)).length;

  if (present.length < 2 && pairs.length === 0) return null;

  const remove = async (p: StereoPair) => {
    setDeleting(p.id);
    try {
      await api.deleteStereoPair(p.id);
      say({ tone: 'ok', text: `已解散「${p.name}」，两台音箱恢复独立接管` });
      onChanged();
    } catch (e) {
      say({ tone: 'bad', text: (e as ApiError).message });
    } finally {
      setDeleting(null);
    }
  };

  return (
    <section className="stereo-sec" aria-label="立体声组合">
      <div className="stereo-head">
        <div className="stereo-title-group">
          <div className="stereo-title-row">
            <h2>立体声组合</h2>
            <span className="stereo-exp">实验性</span>
          </div>
          <p className="stereo-sub">
            仅用于已在米家 / 小爱音箱 App 组成原生立体声的两台音箱（不做双推）。组合后逐条试听，只有亲耳确认满意的方案才会启用。
          </p>
        </div>
        {freeCount >= 2 && (
          <button type="button" className="btn btn-small btn-primary" onClick={() => setEditing('new')} disabled={!linked}>
            新建组合
          </button>
        )}
      </div>

      {pairs.length === 0 ? (
        <div className="stereo-empty">
          <p>还没有立体声组合。若两台音箱已在小米端组成原生立体声，但点歌时只有应答那一只出声，可在这里配对并逐条实测。</p>
        </div>
      ) : (
        <ul className="stereo-list">
          {pairs.map((p) => {
            const needTakeover = p.lead_mode !== 'takeover' || p.peer_mode !== 'takeover';
            return (
              <li key={p.id} className={`stereo-card ${p.verified ? 'stereo-card-on' : ''}`}>
                <div className="stereo-card-top">
                  <div className="stereo-card-head">
                    <b>{p.name}</b>
                    <span className={`tag ${p.verified ? 'tag-ok' : 'tag-warn'}`}>
                      {p.verified ? `已启用 · ${STEREO_ROUTES.find((r) => r.value === p.play_api)?.title ?? p.play_api}` : '待实测确认'}
                    </span>
                  </div>
                  <div className="stereo-card-actions">
                    <button type="button" className="btn btn-small" onClick={() => setEditing(p)}>
                      测试与编辑
                    </button>
                    <button
                      type="button"
                      className="btn btn-small btn-quiet"
                      disabled={deleting === p.id}
                      onClick={() => void remove(p)}
                    >
                      {deleting === p.id ? '解散中…' : '解散'}
                    </button>
                  </div>
                </div>

                <div className="stereo-pair-flow">
                  <div className="stereo-node stereo-node-lead">
                    <span className="stereo-role">主推音箱</span>
                    <strong>{p.lead_name}</strong>
                    <small>{p.lead_hardware || '未知型号'} · {p.lead_online ? '在线' : '离线'}</small>
                  </div>
                  <span className="stereo-link" aria-hidden="true">⇄</span>
                  <div className="stereo-node">
                    <span className="stereo-role">配对音箱</span>
                    <strong>{p.peer_name}</strong>
                    <small>{p.peer_hardware || '未知型号'} · {p.peer_online ? '在线' : '离线'}</small>
                  </div>
                </div>

                <p className="stereo-card-foot">
                  {p.verified
                    ? `推流已锁定为 ${stereoRouteLabel(p.play_api)}；对「${p.peer_name}」说话点歌也会自动归并到「${p.lead_name}」出声。`
                    : '尚未实测确认，当前仍按普通单机运行；点击「测试与编辑」逐条试听并确认满意方案。'}
                </p>
                {needTakeover && (
                  <p className="stereo-card-warn">
                    提示：请将两台音箱都设为「接管」，保证喊任一只音箱都能接管并归并到主推音箱。
                  </p>
                )}
              </li>
            );
          })}
        </ul>
      )}

      {editing !== null && (
        <StereoLabSheet
          devices={present}
          pairs={pairs}
          initial={editing === 'new' ? null : editing}
          streamReady={streamReady}
          onClose={() => setEditing(null)}
          onSaved={(msg) => {
            setEditing(null);
            say({ tone: 'ok', text: msg });
            onChanged();
          }}
        />
      )}
      {toast}
    </section>
  );
}

function StereoLabSheet({
  devices,
  pairs,
  initial,
  streamReady,
  onClose,
  onSaved,
}: {
  devices: Device[];
  pairs: StereoPair[];
  initial: StereoPair | null;
  streamReady: boolean;
  onClose: () => void;
  onSaved: (message: string) => void;
}) {
  const occupiedByOthers = useMemo(() => {
    const set = new Set<string>();
    for (const p of pairs) {
      if (initial && p.id === initial.id) continue;
      set.add(p.lead_device_id);
      set.add(p.peer_device_id);
    }
    return set;
  }, [pairs, initial]);

  const available = useMemo(
    () => devices.filter((d) => !occupiedByOthers.has(d.device_id)),
    [devices, occupiedByOthers],
  );

  const [name, setName] = useState(initial?.name ?? '');
  const [leadID, setLeadID] = useState(initial?.lead_device_id ?? available[0]?.device_id ?? '');
  const [peerID, setPeerID] = useState(
    initial?.peer_device_id ?? available.find((d) => d.device_id !== (initial?.lead_device_id ?? available[0]?.device_id))?.device_id ?? '',
  );
  const [pickingSlot, setPickingSlot] = useState<PickSlot>(null);
  const [source, setSource] = useState<TestSource>('stereo_tone');
  const [runsByAPI, setRunsByAPI] = useState<Partial<Record<TestAPI, TakeoverRun>>>({});
  const [testingAPI, setTestingAPI] = useState<TestAPI | null>(null);
  const [savingAPI, setSavingAPI] = useState<TestAPI | null>(null);
  const [deleting, setDeleting] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [ready, setReady] = useState(streamReady);
  const pairGenRef = useRef(0);
  const optionRefs = useRef<(HTMLButtonElement | null)[]>([]);

  const leadDev = available.find((d) => d.device_id === leadID) ?? devices.find((d) => d.device_id === leadID);
  const peerDev = available.find((d) => d.device_id === peerID) ?? devices.find((d) => d.device_id === peerID);

  const runningKey = useMemo(
    () =>
      Object.values(runsByAPI)
        .filter((r): r is TakeoverRun => Boolean(r && r.outcome === 'running'))
        .map((r) => r.id)
        .sort((a, b) => a - b)
        .join(','),
    [runsByAPI],
  );

  // #22：串行 setTimeout 轮询（避免慢请求重叠）+ 35 秒截止 + 连续 3 次找不到/失败自动解除卡死
  useEffect(() => {
    if (!runningKey) return;
    let alive = true;
    let timer: ReturnType<typeof setTimeout> | undefined;
    const startedAt = Date.now();
    let missStreak = 0;

    const markTimedOut = (reason: string) => {
      setRunsByAPI((prev) => {
        const next: Partial<Record<TestAPI, TakeoverRun>> = { ...prev };
        let changed = false;
        for (const k of Object.keys(prev) as TestAPI[]) {
          const cur = prev[k];
          if (cur && cur.outcome === 'running') {
            next[k] = { ...cur, outcome: 'dispatched', detail: reason };
            changed = true;
          }
        }
        return changed ? next : prev;
      });
    };

    const tick = async () => {
      if (!alive) return;
      if (Date.now() - startedAt > 35_000) {
        markTimedOut('等待测试结果超时，请点击「再试」重新测试。');
        return;
      }
      if (!document.hidden) {
        try {
          const res = await api.takeoverRuns(30);
          if (!alive) return;
          setReady(res.stream_ready);
          let foundAny = false;
          setRunsByAPI((prev) => {
            let changed = false;
            const next: Partial<Record<TestAPI, TakeoverRun>> = { ...prev };
            for (const key of Object.keys(prev) as TestAPI[]) {
              const cur = prev[key];
              if (!cur || cur.outcome !== 'running') continue;
              const fresh = res.runs.find((x) => x.id === cur.id);
              if (fresh) {
                foundAny = true;
                if (fresh.outcome !== cur.outcome || fresh.detail !== cur.detail || (fresh.steps?.length ?? 0) !== (cur.steps?.length ?? 0)) {
                  next[key] = fresh;
                  changed = true;
                }
              }
            }
            return changed ? next : prev;
          });
          missStreak = foundAny ? 0 : missStreak + 1;
        } catch {
          missStreak++;
        }
        if (missStreak >= 3) {
          markTimedOut('暂时读不到测试结果（可能已被新记录挤出或网络中断），请点击「再试」。');
          return;
        }
      }
      if (alive) {
        timer = setTimeout(() => { void tick(); }, 700);
      }
    };
    timer = setTimeout(() => { void tick(); }, 700);
    return () => {
      alive = false;
      if (timer) clearTimeout(timer);
    };
  }, [runningKey]);

  const swap = () => {
    pairGenRef.current++;
    setLeadID(peerID);
    setPeerID(leadID);
    setPickingSlot(null);
    setRunsByAPI({});
    setTestingAPI(null);
    setError(null);
  };

  const selectForSlot = (slot: 'lead' | 'peer', id: string) => {
    pairGenRef.current++;
    if (slot === 'lead') {
      if (id === peerID) setPeerID(leadID);
      setLeadID(id);
    } else {
      if (id === leadID) setLeadID(peerID);
      setPeerID(id);
    }
    setPickingSlot(null);
    setRunsByAPI({});
    setTestingAPI(null);
    setError(null);
  };

  const onPickerKey = (e: KeyboardEvent<HTMLButtonElement>, idx: number) => {
    if (e.key === 'Escape') {
      e.preventDefault();
      setPickingSlot(null);
      return;
    }
    let next = idx;
    if (e.key === 'ArrowDown') next = (idx + 1) % available.length;
    else if (e.key === 'ArrowUp') next = (idx - 1 + available.length) % available.length;
    else if (e.key === 'Home') next = 0;
    else if (e.key === 'End') next = available.length - 1;
    else return;
    e.preventDefault();
    optionRefs.current[next]?.focus();
  };

  const runTest = async (playAPI: TestAPI) => {
    if (!leadID || !peerID || leadID === peerID) {
      setError('请先选择两台不同的音箱');
      return;
    }
    const gen = pairGenRef.current;
    setPickingSlot(null);
    setTestingAPI(playAPI);
    setError(null);
    try {
      const run = await api.testStereoPair({
        device_id: leadID,
        peer_device_id: peerID,
        play_api: playAPI,
        source,
      });
      if (pairGenRef.current !== gen) return;
      setRunsByAPI((prev) => ({ ...prev, [playAPI]: run }));
    } catch (e) {
      if (pairGenRef.current !== gen) return;
      setError((e as ApiError).message);
    } finally {
      if (pairGenRef.current === gen) {
        setTestingAPI(null);
      }
    }
  };

  const confirmRoute = async (playAPI: TestAPI) => {
    if (!leadID || !peerID || leadID === peerID) {
      setError('请先选择两台不同的音箱');
      return;
    }
    setSavingAPI(playAPI);
    setError(null);
    try {
      const finalName = name.trim() || `${leadDev ? deviceTitle(leadDev) : '客厅'} 立体声`;
      await api.saveStereoPair({
        id: initial?.id,
        name: finalName,
        lead_device_id: leadID,
        peer_device_id: peerID,
        play_api: playAPI,
        verified: true,
      });
      onSaved(`已启用「${finalName}」（${STEREO_ROUTES.find((r) => r.value === playAPI)?.title}）`);
    } catch (e) {
      setError((e as ApiError).message);
    } finally {
      setSavingAPI(null);
    }
  };

  const remove = async () => {
    if (!initial) return;
    setDeleting(true);
    setError(null);
    try {
      await api.deleteStereoPair(initial.id);
      onSaved(`已解散「${initial.name}」`);
    } catch (e) {
      setError((e as ApiError).message);
    } finally {
      setDeleting(false);
    }
  };

  const anyRunning = Boolean(runningKey) || testingAPI !== null;
  const samePairAsInitial = Boolean(
    initial && initial.lead_device_id === leadID && initial.peer_device_id === peerID,
  );

  return (
    <Sheet title={initial ? `立体声测试 · ${initial.name}` : '新建立体声组合'} onClose={onClose} className="stereo-sheet">
      <div className="stereo-banner">
        <span className="stereo-exp">实验性</span>
        <p>
          仅用于<strong>已在米家 / 小爱音箱 App 组成原生立体声</strong>的两台音箱（不做双推）。请逐条试听，亲耳听到双边出声后再点「满意，启用这个方案」。
        </p>
      </div>

      {!ready && (
        <Notice tone="error" title="还没填取歌地址">
          <p>先在「设置 → 取歌地址」确认音箱可访问的局域网地址，才能发送测试音。</p>
        </Notice>
      )}
      {error && <Notice tone="error" title={error} />}

      {/* 步骤 1：双槽主副配对台 + 点槽展开自研音箱列表（绝不使用原生 <select>） */}
      <section className="stereo-step">
        <div className="stereo-step-head">
          <span className="stereo-step-num">1</span>
          <div>
            <h3>选择主副音箱</h3>
            <p className="muted">点左侧或右侧卡片切换音箱；若 3 条路线都只响一只，点中间对调主副再试。</p>
          </div>
        </div>

        <div className="stereo-slot-deck">
          <button
            type="button"
            className={`stereo-slot stereo-slot-lead ${pickingSlot === 'lead' ? 'open' : ''}`}
            disabled={anyRunning}
            aria-expanded={pickingSlot === 'lead'}
            onClick={() => setPickingSlot((s) => (s === 'lead' ? null : 'lead'))}
          >
            <span className="stereo-slot-top">
              <span className="stereo-role">主推 · 接收推流</span>
              <svg className="stereo-chevron" viewBox="0 0 12 8" width="11" height="7" aria-hidden="true"><path d="M1.5 1.5 6 6l4.5-4.5" fill="none" stroke="currentColor" strokeWidth="1.6" strokeLinecap="round" strokeLinejoin="round" /></svg>
            </span>
            <strong>{leadDev ? deviceTitle(leadDev) : '请选择音箱'}</strong>
            <small>{leadDev ? `${leadDev.hardware || '未知型号'} · ${isOnline(leadDev) ? '在线' : '离线'}` : '点击选择'}</small>
          </button>

          <button
            type="button"
            className="stereo-swap-icon"
            onClick={swap}
            disabled={anyRunning || !leadID || !peerID}
            title="对调主推与配对音箱"
            aria-label="对调主推与配对音箱"
          >
            ⇄
          </button>

          <button
            type="button"
            className={`stereo-slot ${pickingSlot === 'peer' ? 'open' : ''}`}
            disabled={anyRunning}
            aria-expanded={pickingSlot === 'peer'}
            onClick={() => setPickingSlot((s) => (s === 'peer' ? null : 'peer'))}
          >
            <span className="stereo-slot-top">
              <span className="stereo-role">配对 · 语音转主推</span>
              <svg className="stereo-chevron" viewBox="0 0 12 8" width="11" height="7" aria-hidden="true"><path d="M1.5 1.5 6 6l4.5-4.5" fill="none" stroke="currentColor" strokeWidth="1.6" strokeLinecap="round" strokeLinejoin="round" /></svg>
            </span>
            <strong>{peerDev ? deviceTitle(peerDev) : '请选择音箱'}</strong>
            <small>{peerDev ? `${peerDev.hardware || '未知型号'} · ${isOnline(peerDev) ? '在线' : '离线'}` : '点击选择'}</small>
          </button>
        </div>

        {pickingSlot !== null && (
          <div className="stereo-picker-drawer" role="listbox" aria-label={pickingSlot === 'lead' ? '选择主推音箱' : '选择配对音箱'}>
            <div className="stereo-picker-head">
              <span>{pickingSlot === 'lead' ? '选择主推音箱（接收推流）' : '选择配对音箱（语音转主推）'}</span>
              <button type="button" className="stereo-picker-close" onClick={() => setPickingSlot(null)}>收起</button>
            </div>
            <ul className="stereo-picker-list">
              {available.map((d, idx) => {
                const isSelected = pickingSlot === 'lead' ? d.device_id === leadID : d.device_id === peerID;
                const isOther = pickingSlot === 'lead' ? d.device_id === peerID : d.device_id === leadID;
                return (
                  <li key={d.device_id}>
                    <button
                      ref={(el) => { optionRefs.current[idx] = el; }}
                      type="button"
                      role="option"
                      aria-selected={isSelected}
                      className={`stereo-picker-item ${isSelected ? 'selected' : ''}`}
                      onKeyDown={(e) => onPickerKey(e, idx)}
                      onClick={() => selectForSlot(pickingSlot, d.device_id)}
                    >
                      <span className="stereo-picker-name">
                        <b>{deviceTitle(d)}</b>
                        <small>{d.hardware || '未知型号'} · {isOnline(d) ? '在线' : '离线'}</small>
                      </span>
                      <span className="stereo-picker-right">
                        {isOther && <span className="stereo-picker-hint">{pickingSlot === 'lead' ? '当前配对（选此将对调）' : '当前主推（选此将对调）'}</span>}
                        {isSelected && <svg viewBox="0 0 14 10" width="14" height="10" aria-hidden="true"><path d="M1.5 5 5 8.5l7.5-7" fill="none" stroke="currentColor" strokeWidth="1.9" strokeLinecap="round" strokeLinejoin="round" /></svg>}
                      </span>
                    </button>
                  </li>
                );
              })}
            </ul>
          </div>
        )}

        <label className="stereo-field">
          <span>组合名称（可选）</span>
          <input
            type="text"
            value={name}
            maxLength={32}
            placeholder={leadDev ? `${deviceTitle(leadDev)} 立体声` : '例如：客厅立体声'}
            onChange={(e) => setName(e.target.value)}
          />
        </label>
      </section>

      {/* 步骤 2：试听音频 */}
      <section className="stereo-step">
        <div className="stereo-step-head">
          <span className="stereo-step-num">2</span>
          <div>
            <h3>选择试听音频</h3>
            <p className="muted">推荐测试音：先左 2 秒 → 再右 2 秒 → 双边合奏 2 秒（循环两轮）。</p>
          </div>
        </div>
        <div className="segmented stereo-src-seg" role="group" aria-label="试听音频">
          <button
            type="button"
            className={`seg ${source === 'stereo_tone' ? 'on' : ''}`}
            aria-pressed={source === 'stereo_tone'}
            onClick={() => setSource('stereo_tone')}
          >
            左右声道测试音
          </button>
          <button
            type="button"
            className={`seg ${source === 'library' ? 'on' : ''}`}
            aria-pressed={source === 'library'}
            onClick={() => setSource('library')}
          >
            曲库随机一首
          </button>
        </div>
      </section>

      {/* 步骤 3：逐条实测并确认 */}
      <section className="stereo-step">
        <div className="stereo-step-head">
          <span className="stereo-step-num">3</span>
          <div>
            <h3>逐条试听并启用</h3>
            <p className="muted">专项测试严格固定接口，不会自动切换，也不会改写单机记录。</p>
          </div>
        </div>

        <div className="stereo-routes">
          {STEREO_ROUTES.map((route) => {
            const run = runsByAPI[route.value];
            const isTesting = testingAPI === route.value || run?.outcome === 'running';
            const isActiveSaved = Boolean(samePairAsInitial && initial?.verified && initial?.play_api === route.value);
            const runOutcome = run ? outcome(run) : null;
            const runAudible = Boolean(run && (run.outcome === 'confirmed' || run.outcome === 'fetched'));
            const canConfirm = Boolean(
              leadID && peerID && leadID !== peerID && runAudible && !isTesting,
            );
            return (
              <div key={route.value} className={`stereo-route ${isActiveSaved ? 'stereo-route-active' : ''}`}>
                <div className="stereo-route-top">
                  <div className="stereo-route-meta">
                    <div className="stereo-route-title">
                      <b>{route.title}</b>
                      {route.badge && <span className="stereo-chip">{route.badge}</span>}
                      {isActiveSaved && <span className="tag tag-ok">当前启用</span>}
                    </div>
                    <code className="stereo-method">{route.method}</code>
                    <small>{route.hint}</small>
                  </div>
                  <div className="stereo-route-actions">
                    <button
                      type="button"
                      className="btn btn-small"
                      disabled={!ready || anyRunning || !leadID || !peerID || leadID === peerID}
                      onClick={() => void runTest(route.value)}
                    >
                      {isTesting ? <><span className="spinner spinner-tiny" />试听中…</> : run ? '再试' : '试听'}
                    </button>
                  </div>
                </div>

                {run && runOutcome && (
                  <div className="stereo-route-result">
                    <div className="stereo-route-status">
                      <span className={`tag tag-${runOutcome.tone}`}>
                        {run.outcome === 'running' && <span className="spinner spinner-tiny" />}
                        {run.outcome === 'confirmed' || run.outcome === 'fetched'
                          ? '音箱已取流，请听双边是否同时出声'
                          : runOutcome.text}
                      </span>
                      {canConfirm && (
                        <button
                          type="button"
                          className="btn btn-small btn-primary"
                          disabled={savingAPI !== null}
                          onClick={() => void confirmRoute(route.value)}
                        >
                          {savingAPI === route.value ? '保存中…' : isActiveSaved ? '更新名称' : '满意，启用这个方案'}
                        </button>
                      )}
                    </div>
                    <details className="stereo-route-details" open={run.outcome === 'dispatched' || run.outcome === 'failed'}>
                      <summary>查看推流步骤与诊断</summary>
                      <RunSteps run={run} />
                    </details>
                  </div>
                )}

                {!run && isActiveSaved && (
                  <div className="stereo-route-result">
                    <div className="stereo-route-status">
                      <span className="muted">当前组合正在使用这条路线。</span>
                      <button
                        type="button"
                        className="btn btn-small"
                        disabled={savingAPI !== null}
                        onClick={() => void confirmRoute(route.value)}
                      >
                        {savingAPI === route.value ? '保存中…' : '保存名称'}
                      </button>
                    </div>
                  </div>
                )}
              </div>
            );
          })}
        </div>
      </section>

      <footer className="stereo-sheet-foot">
        {initial ? (
          <button type="button" className="btn btn-small btn-quiet" disabled={deleting || savingAPI !== null} onClick={() => void remove()}>
            {deleting ? '解散中…' : '解散此组合'}
          </button>
        ) : (
          <span className="muted">只有点击「满意，启用这个方案」才会正式生效。</span>
        )}
        <button type="button" className="btn btn-small" onClick={onClose}>
          关闭
        </button>
      </footer>
    </Sheet>
  );
}
