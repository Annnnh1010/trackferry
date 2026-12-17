import { useCallback, useEffect, useState, type FormEvent } from 'react';
import {
  api,
  ApiError,
  type Alarm,
  type AlarmDraft,
  type AlarmEndMode,
  type AlarmPreviewItem,
  type AlarmRepeat,
  type CalendarStatus,
  type ChartPlatform,
  type Device,
  type ListInfo,
  type MusicServer,
  type OnlineSong,
  type Track,
} from '../api';
import { deviceTitle } from '../copy';
import { useSession } from '../session';
import { Notice } from './Notice';
import { Pick } from './Pick';
import { AlarmGrantsSheet } from './FamilyMembers';
import { Sheet } from './Sheet';
import { useToast } from './Toast';
import './alarms.css';

const REPEAT_OPTIONS: { value: AlarmRepeat; label: string }[] = [
  { value: 'cn_workday', label: '法定工作日（含调休）' },
  { value: 'cn_restday', label: '法定休息日' },
  { value: 'cn_holiday', label: '仅法定节假日' },
  { value: 'weekdays', label: '自定义星期' },
  { value: 'once', label: '仅响一次' },
];

const WEEKDAYS = [
  { bit: 1 << 1, label: '一' },
  { bit: 1 << 2, label: '二' },
  { bit: 1 << 3, label: '三' },
  { bit: 1 << 4, label: '四' },
  { bit: 1 << 5, label: '五' },
  { bit: 1 << 6, label: '六' },
  { bit: 1 << 0, label: '日' },
];

type SourceTab = 'favorites' | 'list' | 'chart' | 'single';

const SOURCE_OPTIONS: { value: SourceTab; label: string }[] = [
  { value: 'favorites', label: '我的收藏' },
  { value: 'list', label: '歌单' },
  { value: 'chart', label: '平台榜单' },
  { value: 'single', label: '指定单曲' },
];

const PLATFORM_NAMES: Record<string, string> = {
  netease: '网易云',
  kuwo: '酷我',
  kugou: '酷狗',
  migu: '咪咕',
  qq: 'QQ 音乐',
};

const END_OPTIONS: { value: AlarmEndMode; label: string }[] = [
  { value: 'once', label: '整首播完即停' },
  { value: 'repeat_count', label: '循环指定次数' },
  { value: 'duration', label: '按时长播放' },
];

const HOURS = Array.from({ length: 24 }, (_, i) => ({ value: i, label: pad2(i) }));
const MINUTES = Array.from({ length: 60 }, (_, i) => ({ value: i, label: pad2(i) }));

function pad2(n: number) {
  return String(n).padStart(2, '0');
}

function repeatSummary(a: Alarm) {
  if (a.repeat_kind === 'cn_workday') return '法定工作日 · 含调休';
  if (a.repeat_kind === 'cn_restday') return '法定休息日';
  if (a.repeat_kind === 'cn_holiday') return '法定节假日';
  if (a.repeat_kind === 'once') return '仅响一次';
  const names = WEEKDAYS.filter((d) => (a.weekdays_mask & d.bit) !== 0).map((d) => d.label);
  if (names.length === 7) return '每天';
  if (names.length === 0) return '未选日期';
  return `周${names.join('、')}`;
}

function endSummary(a: Alarm) {
  if (a.end_mode === 'repeat_count') return `循环 ${a.end_value} 次`;
  if (a.end_mode === 'duration') return `最多 ${a.end_value} 分钟`;
  return '播完即停';
}

function defaultDraft(devices: Device[]): AlarmDraft {
  const first = devices.find((d) => d.in_account && d.mode !== 'off') ?? devices.find((d) => d.in_account) ?? devices[0];
  return {
    name: '早安音乐',
    enabled: true,
    device_id: first?.device_id ?? '',
    hour: 7,
    minute: 30,
    repeat_kind: 'cn_workday',
    weekdays_mask: 0b0111110,
    source_kind: 'favorites',
    source_ref: '{}',
    source_label: '我的收藏',
    shuffle: true,
    end_mode: 'once',
    end_value: 1,
    volume: 35,
    restore_volume: true,
    conflict_mode: 'interrupt',
    fallback_tone: true,
  };
}

export function AlarmsPanel({
  devices,
  createTick,
  onCount,
  onRescan,
}: {
  devices: Device[];
  createTick: number;
  onCount?: (n: number) => void;
  onRescan?: () => void;
}) {
  const [alarms, setAlarms] = useState<Alarm[]>([]);
  const [cal, setCal] = useState<CalendarStatus>({ years: [] });
  const [calBusy, setCalBusy] = useState(false);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [editing, setEditing] = useState<Alarm | 'new' | null>(null);
  const [busyId, setBusyId] = useState<number | null>(null);
  const [grantsOpen, setGrantsOpen] = useState(false);
  const [toast, say] = useToast();
  const { canSettings, canManageSpeakerAlarm } = useSession();

  const presentDevices = devices.filter((d) => d.in_account && canManageSpeakerAlarm(d.device_id));

  useEffect(() => {
    if (createTick > 0 && presentDevices.length > 0) setEditing('new');
  }, [createTick, presentDevices.length]);

  const refreshCal = async () => {
    setCalBusy(true);
    try {
      const st = await api.refreshCalendar();
      setCal(st);
      if (!st.error) say({ tone: 'ok', text: '法定调休日历已是最新' });
      void load();
    } catch (e) {
      say({ tone: 'bad', text: (e as ApiError).message });
    } finally {
      setCalBusy(false);
    }
  };

  const load = useCallback(async () => {
    try {
      const r = await api.alarms();
      const list = r.alarms ?? [];
      setAlarms(list);
      onCount?.(list.length);
      setCal(r.calendar ?? { years: r.years ?? [] });
      setError(null);
    } catch (e) {
      setError((e as ApiError).message);
    } finally {
      setLoading(false);
    }
  }, [onCount]);

  useEffect(() => {
    void load();
    const t = setInterval(() => { if (!document.hidden) void load(); }, 4000);
    return () => clearInterval(t);
  }, [load]);

  const toggle = async (a: Alarm, enabled: boolean) => {
    setBusyId(a.id);
    try {
      await api.updateAlarm(a.id, { ...a, enabled });
      await load();
    } catch (e) {
      say({ tone: 'bad', text: (e as ApiError).message });
    } finally {
      setBusyId(null);
    }
  };

  const act = async (id: number, kind: 'test' | 'stop' | 'snooze') => {
    setBusyId(id);
    try {
      if (kind === 'test') {
        await api.testAlarm(id);
        say({ tone: 'ok', text: '正在向音箱推送试听…' });
      } else if (kind === 'stop') {
        await api.stopAlarm(id);
        say({ tone: 'ok', text: '已停止闹钟' });
      } else {
        await api.snoozeAlarm(id);
        say({ tone: 'ok', text: '已延后 5 分钟再次响铃' });
      }
      await load();
    } catch (e) {
      say({ tone: 'bad', text: (e as ApiError).message });
    } finally {
      setBusyId(null);
    }
  };

  return (
    <div className="alarms-wrap">
      {error && <Notice tone="error" title={error} />}

      {loading ? (
        <p className="muted"><span className="spinner spinner-tiny" />正在加载…</p>
      ) : alarms.length === 0 ? (
        <div className="empty">
          {presentDevices.length === 0 ? (
            <>
              <p>{canSettings ? '请先关联小米账号并同步音箱，再创建音乐闹钟。' : '目前没有授权给你管理闹钟的音箱，请管理员在「家庭成员」中分配。'}</p>
              {canSettings && onRescan && <button type="button" className="btn btn-primary" onClick={onRescan}>关联小米账号</button>}
            </>
          ) : (
            <>
              <p>还没有音乐闹钟。可按中国法定工作日自动叫醒，直接选用收藏、歌单、榜单或 Subsonic 单曲。</p>
              <button type="button" className="btn btn-primary" onClick={() => setEditing('new')}>新建闹钟</button>
            </>
          )}
        </div>
      ) : (
        <ul className="alarm-list">
          {alarms.map((a) => {
            const isRinging = a.active?.status === 'ringing';
            const isSnoozed = a.active?.status === 'snoozed';
            const editable = a.can_edit !== false && canManageSpeakerAlarm(a.device_id);
            return (
              <li key={a.id} className={`alarm-card ${a.enabled ? '' : 'off'} ${isRinging ? 'ringing' : ''}`}>
                {a.active && (
                  <div className="alarm-active-bar">
                    <span>
                      {isRinging
                        ? `正在响铃${a.active.current_label ? ` · ${a.active.current_label}` : ''}${a.active.round > 1 ? `（第 ${a.active.round} 轮）` : ''}`
                        : `已延后，将在 ${a.active.snooze_until ? new Date(a.active.snooze_until).toLocaleTimeString('zh-CN', { hour: '2-digit', minute: '2-digit' }) : '5 分钟后'} 再次响铃`}
                    </span>
                    <div className="alarm-active-acts">
                      {isRinging && (
                        <button type="button" className="btn btn-small" disabled={busyId === a.id} onClick={() => void act(a.id, 'snooze')}>延后 5 分钟</button>
                      )}
                      <button type="button" className="btn btn-small btn-primary" disabled={busyId === a.id} onClick={() => void act(a.id, 'stop')}>立即停止</button>
                    </div>
                  </div>
                )}

                <div className="alarm-clock">
                  <span className="alarm-time">{pad2(a.hour)}:{pad2(a.minute)}</span>
                  <span className="alarm-repeat">{repeatSummary(a)}</span>
                </div>

                <div className="alarm-mid">
                  <div className="alarm-title">
                    <b>{a.name}</b>
                    {a.device_name && <span className="alarm-pill">{a.device_name}</span>}
                    {a.created_by_name && <span className="alarm-pill">{a.created_by_name}建的</span>}
                    {isRinging && <span className="alarm-pill ring">响铃中</span>}
                    {isSnoozed && <span className="alarm-pill ring">延后中</span>}
                    {!a.active && a.last_status === 'failed' && <span className="alarm-pill bad" title={a.last_error}>上次失败</span>}
                    {!a.active && a.last_status === 'skipped' && <span className="alarm-pill">上次跳过</span>}
                  </div>
                  <div className="alarm-meta">
                    <span>音源：{a.source_label || a.source_kind}</span>
                    <span>{endSummary(a)}</span>
                    <span>{a.volume > 0 ? `音量 ${a.volume}%${a.restore_volume ? '（结束后恢复）' : ''}` : '沿用当前音量'}</span>
                  </div>
                  {a.last_error && a.last_status === 'failed' && (
                    <small className="field-error">上次原因：{a.last_error}</small>
                  )}
                  {a.calendar_warning && <small className="field-error">{a.calendar_warning}</small>}
                  {a.enabled && a.next && a.next.length > 0 && (
                    <div className="alarm-next">
                      {a.next.map((it) => (
                        <span key={`${it.date}-${it.time}`}>
                          {it.date.slice(5)} {it.weekday}
                          {it.note && <em>{it.note}</em>}
                        </span>
                      ))}
                    </div>
                  )}
                </div>

                <div className="alarm-side">
                  {editable ? (
                    <>
                      <button type="button" className="btn btn-small btn-quiet" disabled={busyId === a.id} onClick={() => void act(a.id, 'test')}>试听</button>
                      <button type="button" className="btn btn-small" disabled={busyId === a.id} onClick={() => setEditing(a)}>编辑</button>
                      <label className="switch">
                        <input
                          type="checkbox"
                          role="switch"
                          checked={a.enabled}
                          disabled={busyId === a.id}
                          onChange={(e) => void toggle(a, e.target.checked)}
                          aria-label={`启用闹钟 ${a.name}`}
                        />
                        <span />
                      </label>
                    </>
                  ) : (
                    <span className="muted">{a.enabled ? '已开启 · 只读' : '已关闭 · 只读'}</span>
                  )}
                </div>
              </li>
            );
          })}
        </ul>
      )}

      <p className="spk-foot muted">
        独立于小爱自带闹钟，需 NAS 与音箱在线；响铃时说「停止播放」或「关闭闹钟」即可停播，不触发随机连播。
      </p>
      {canSettings && (
        <p className="spk-foot muted alarm-cal">
          <span>家庭成员只能在你授权的音箱上设闹钟；响铃时谁都能停止、延后。</span>
          <button type="button" className="btn btn-small" onClick={() => setGrantsOpen(true)}>谁能设闹钟</button>
        </p>
      )}
      {grantsOpen && <AlarmGrantsSheet speakers={devices.filter((d) => d.in_account)} onClose={() => setGrantsOpen(false)} />}
      <p className="spk-foot muted alarm-cal">
        <span>
          {cal.years.length > 0 ? <>法定调休日历：已有 {cal.years.join(' / ')} 年</> : <>还没拿到法定调休日历，法定工作日闹钟暂按普通周一到周五响</>}
          {cal.checked_at && <>，{new Date(cal.checked_at).toLocaleString('zh-CN', { month: 'numeric', day: 'numeric', hour: '2-digit', minute: '2-digit' })} 查过</>}
          。数据来自开源项目 holiday-cn，跟着国务院放假通知自动更新。
          {cal.error && <small className="field-error">上次更新没成功：{cal.error}</small>}
        </span>
        {canSettings && (
          <button type="button" className="btn btn-small" disabled={calBusy} onClick={refreshCal}>
            {calBusy ? '更新中…' : '立即更新'}
          </button>
        )}
      </p>

      {editing && (
        <AlarmEditor
          initial={editing === 'new' ? defaultDraft(presentDevices) : editing}
          editingId={editing === 'new' ? null : editing.id}
          devices={presentDevices}
          onClose={() => setEditing(null)}
          onSaved={async () => {
            setEditing(null);
            await load();
            say({ tone: 'ok', text: editing === 'new' ? '已创建音乐闹钟' : '已保存闹钟修改' });
          }}
          onDeleted={async () => {
            setEditing(null);
            await load();
            say({ tone: 'ok', text: '已删除闹钟' });
          }}
        />
      )}
      {toast}
    </div>
  );
}

function AlarmEditor({
  initial,
  editingId,
  devices,
  onClose,
  onSaved,
  onDeleted,
}: {
  initial: AlarmDraft;
  editingId: number | null;
  devices: Device[];
  onClose: () => void;
  onSaved: () => Promise<void>;
  onDeleted: () => Promise<void>;
}) {
  const [form, setForm] = useState<AlarmDraft>({ ...initial });
  const [preview, setPreview] = useState<AlarmPreviewItem[]>([]);
  const [calWarn, setCalWarn] = useState('');
  const [playlists, setPlaylists] = useState<ListInfo[]>([]);
  const [chartOpts, setChartOpts] = useState<{ platform: string; key: string; label: string }[]>([]);
  const [subNames, setSubNames] = useState<Record<string, string>>({});
  const [searchQ, setSearchQ] = useState('');
  const [searching, setSearching] = useState(false);
  const [libHits, setLibHits] = useState<Track[]>([]);
  const [onlineHits, setOnlineHits] = useState<OnlineSong[]>([]);
  const [prepState, setPrepState] = useState<'idle' | 'preparing' | 'ready' | 'error'>(
    initial.source_kind === 'track' || initial.source_kind === 'online' ? 'ready' : 'idle',
  );
  const [prepMsg, setPrepMsg] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const sourceTab: SourceTab = form.source_kind === 'track' || form.source_kind === 'online' ? 'single' : form.source_kind;

  const { canSettings: canReadServers } = useSession(); // 曲库服务器名字只给管理员读
  useEffect(() => {
    api.playlists().then((r) => setPlaylists(r.playlists ?? [])).catch(() => {});
    api.charts().then((r) => {
      const flat = (r.platforms ?? []).flatMap((p: ChartPlatform) =>
        (p.charts ?? []).map((c) => ({ platform: c.platform || p.key, key: c.key, label: `${p.name} · ${c.title}` })),
      );
      setChartOpts(flat);
    }).catch(() => {});
    if (canReadServers) api.servers().then((r) => {
      const map: Record<string, string> = {};
      for (const sv of (r.servers ?? []) as MusicServer[]) {
        map[sv.source] = sv.name;
      }
      setSubNames(map);
    }).catch(() => {});
  }, [canReadServers]);

  const sourceDisplayName = (src: string) => subNames[src] || PLATFORM_NAMES[src] || src;

  useEffect(() => {
    let alive = true;
    api.previewAlarm({
      hour: form.hour,
      minute: form.minute,
      repeat_kind: form.repeat_kind,
      weekdays_mask: form.weekdays_mask,
    }).then((r) => {
      if (!alive) return;
      setPreview(r.items ?? []);
      setCalWarn(r.warning ?? '');
    }).catch(() => {});
    return () => { alive = false; };
  }, [form.hour, form.minute, form.repeat_kind, form.weekdays_mask]);

  const toggleDay = (bit: number) => {
    setForm((f) => ({ ...f, weekdays_mask: f.weekdays_mask ^ bit }));
  };

  const runSearch = async () => {
    const q = searchQ.trim();
    if (!q) return;
    setSearching(true);
    setError(null);
    try {
      const [lr, or] = await Promise.allSettled([
        api.searchLibrary(q),
        api.searchOnline(q, 1),
      ]);
      setLibHits(lr.status === 'fulfilled' ? (lr.value.tracks ?? []) : []);
      setOnlineHits(or.status === 'fulfilled' ? (or.value.songs ?? []) : []);
    } catch (e) {
      setError((e as ApiError).message);
    } finally {
      setSearching(false);
    }
  };

  const pickSingle = async (kind: 'track' | 'online', refObj: Record<string, unknown>, label: string) => {
    const refStr = JSON.stringify(refObj);
    setForm((f) => ({ ...f, source_kind: kind, source_ref: refStr, source_label: label }));
    setError(null);
    if (kind === 'track') {
      setPrepState('ready');
      setPrepMsg('曲库曲目已就绪，可直接保存');
      return;
    }
    setPrepState('preparing');
    setPrepMsg('正在核验并缓存音源到本地，确保响铃稳定可用…');
    try {
      const r = await api.prepareAlarm({ source_kind: kind, source_ref: refStr });
      setPrepState('ready');
      setPrepMsg(r.detail || '音源已缓存就绪');
    } catch (e) {
      setPrepState('error');
      setPrepMsg((e as ApiError).message);
    }
  };

  const changeSourceTab = (tab: SourceTab) => {
    setLibHits([]);
    setOnlineHits([]);
    setPrepState('idle');
    setPrepMsg('');
    if (tab === 'favorites') {
      setForm((f) => ({ ...f, source_kind: 'favorites', source_ref: '{}', source_label: '我的收藏' }));
    } else if (tab === 'list') {
      const first = playlists[0];
      setForm((f) => ({
        ...f,
        source_kind: 'list',
        source_ref: first ? JSON.stringify({ list_id: first.guid }) : '{}',
        source_label: first ? `歌单：${first.name}` : '',
      }));
    } else if (tab === 'chart') {
      const c = chartOpts[0];
      setForm((f) => ({
        ...f,
        source_kind: 'chart',
        source_ref: c ? JSON.stringify({ platform: c.platform, chart_key: c.key }) : '{}',
        source_label: c ? c.label : '',
      }));
    } else {
      setForm((f) => ({ ...f, source_kind: 'track', source_ref: '{}', source_label: '' }));
    }
  };

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    let parsedRef: Record<string, unknown> = {};
    try { parsedRef = JSON.parse(form.source_ref || '{}'); } catch { parsedRef = {}; }
    if (sourceTab === 'single') {
      if (form.source_kind === 'track' && !parsedRef.track_id) {
        setError('请先搜索并选定一首单曲');
        return;
      }
      if (form.source_kind === 'online' && !parsedRef.key && !parsedRef.title) {
        setError('请先搜索并选定一首单曲');
        return;
      }
      if (prepState === 'preparing') {
        setError('正在准备与缓存音源，请稍候完成后再保存');
        return;
      }
      if (prepState === 'error') {
        setError('当前所选音源未能准备成功，请重试或换一首歌');
        return;
      }
    }
    if (form.source_kind === 'list' && !parsedRef.list_id) {
      setError('请先选择一张歌单');
      return;
    }
    if (form.source_kind === 'chart' && (!parsedRef.platform || !parsedRef.chart_key)) {
      setError('请先选择平台榜单');
      return;
    }
    setBusy(true);
    setError(null);
    try {
      if (editingId == null) {
        await api.createAlarm(form);
      } else {
        await api.updateAlarm(editingId, form);
      }
      await onSaved();
    } catch (err) {
      setError((err as ApiError).message);
    } finally {
      setBusy(false);
    }
  };

  const remove = async () => {
    if (editingId == null) return;
    setBusy(true);
    try {
      await api.deleteAlarm(editingId);
      await onDeleted();
    } catch (err) {
      setError((err as ApiError).message);
      setBusy(false);
    }
  };

  let curRef: Record<string, unknown> = {};
  try { curRef = JSON.parse(form.source_ref || '{}'); } catch { curRef = {}; }

  return (
    <Sheet title={editingId == null ? '新建音乐闹钟' : '编辑音乐闹钟'} onClose={onClose} className="alarm-sheet">
      <form className="alarm-form" onSubmit={submit}>
        <div className="alarm-time-row">
          <label className="alarm-field">
            <span>闹钟名称</span>
            <input type="text" value={form.name} maxLength={32} required onChange={(e) => setForm((f) => ({ ...f, name: e.target.value }))} />
          </label>
          <div className="alarm-field">
            <span>响铃时间</span>
            <div className="alarm-time-picks">
              <Pick label="小时" value={form.hour} choices={HOURS} onPick={(h) => setForm((f) => ({ ...f, hour: h }))} />
              <span className="alarm-time-sep" aria-hidden="true">:</span>
              <Pick label="分钟" value={form.minute} choices={MINUTES} onPick={(m) => setForm((f) => ({ ...f, minute: m }))} />
            </div>
          </div>
        </div>

        <div className="alarm-field">
          <span>目标音箱</span>
          <Pick
            label="目标音箱"
            value={form.device_id}
            choices={devices.map((d) => ({ value: d.device_id, label: `${deviceTitle(d)}（${d.hardware}）` }))}
            onPick={(v) => setForm((f) => ({ ...f, device_id: v }))}
          />
        </div>

        <div className="alarm-field">
          <span>重复规则</span>
          <div className="alarm-chips">
            {REPEAT_OPTIONS.map((opt) => (
              <button
                key={opt.value}
                type="button"
                className={`alarm-chip ${form.repeat_kind === opt.value ? 'on' : ''}`}
                onClick={() => setForm((f) => ({ ...f, repeat_kind: opt.value }))}
              >
                {opt.label}
              </button>
            ))}
          </div>
          {form.repeat_kind === 'weekdays' && (
            <div className="alarm-days">
              {WEEKDAYS.map((d) => (
                <button
                  key={d.label}
                  type="button"
                  className={`alarm-day ${(form.weekdays_mask & d.bit) !== 0 ? 'on' : ''}`}
                  onClick={() => toggleDay(d.bit)}
                >
                  {d.label}
                </button>
              ))}
            </div>
          )}
          <div className="alarm-preview">
            <small>接下来预计响铃日期</small>
            {calWarn && <small className="field-error">{calWarn}</small>}
            {preview.length > 0 ? (
              <div className="alarm-preview-list">
                {preview.map((p) => (
                  <span key={`${p.date}-${p.time}`} className="alarm-preview-item">
                    {p.date} {p.weekday} {p.time}
                    {p.note && <em>{p.note}</em>}
                  </span>
                ))}
              </div>
            ) : (
              <small className="muted">当前规则下暂无匹配的响铃日期</small>
            )}
          </div>
        </div>

        <div className="alarm-field">
          <span>响铃音源</span>
          <div className="alarm-chips">
            {SOURCE_OPTIONS.map((opt) => (
              <button
                key={opt.value}
                type="button"
                className={`alarm-chip ${sourceTab === opt.value ? 'on' : ''}`}
                onClick={() => changeSourceTab(opt.value)}
              >
                {opt.label}
              </button>
            ))}
          </div>

          {form.source_kind === 'list' && (
            playlists.length > 0 ? (
              <Pick
                label="选择歌单"
                value={String(curRef.list_id ?? playlists[0]?.guid ?? '')}
                choices={playlists.map((p) => ({ value: p.guid, label: `${p.name}（${p.trackCount} 首）` }))}
                onPick={(v) => {
                  const picked = playlists.find((p) => p.guid === v);
                  setForm((f) => ({
                    ...f,
                    source_ref: JSON.stringify({ list_id: v }),
                    source_label: picked ? `歌单：${picked.name}` : '',
                  }));
                }}
              />
            ) : (
              <small className="muted">还没有可用歌单</small>
            )
          )}

          {form.source_kind === 'chart' && (
            chartOpts.length > 0 ? (
              <Pick
                label="选择平台榜单"
                value={curRef.platform && curRef.chart_key ? `${String(curRef.platform)}:${String(curRef.chart_key)}` : `${chartOpts[0].platform}:${chartOpts[0].key}`}
                choices={chartOpts.map((c) => ({ value: `${c.platform}:${c.key}`, label: c.label }))}
                onPick={(v) => {
                  const [platform, chart_key] = v.split(':');
                  const found = chartOpts.find((c) => c.platform === platform && c.key === chart_key);
                  setForm((f) => ({
                    ...f,
                    source_ref: JSON.stringify({ platform, chart_key }),
                    source_label: found?.label ?? v,
                  }));
                }}
              />
            ) : (
              <small className="muted">正在读取平台榜单…</small>
            )
          )}

          {sourceTab === 'single' && (
            <>
              <div className="alarm-search-box">
                <input
                  type="text"
                  placeholder="同时搜索曲库、Subsonic 与在线单曲…"
                  value={searchQ}
                  onChange={(e) => setSearchQ(e.target.value)}
                  onKeyDown={(e) => { if (e.key === 'Enter') { e.preventDefault(); void runSearch(); } }}
                />
                <button type="button" className="btn btn-small" disabled={searching} onClick={() => void runSearch()}>
                  {searching ? '搜索中…' : '搜索'}
                </button>
              </div>
              {form.source_label && (
                <div className="alarm-prep-line">
                  <small className={prepState === 'error' ? 'field-error' : prepState === 'ready' ? 'ok-text' : 'muted'}>
                    {prepState === 'preparing' && <span className="spinner spinner-tiny" />}
                    已选：{form.source_label}{prepMsg ? ` · ${prepMsg}` : ''}
                  </small>
                </div>
              )}
              {(libHits.length > 0 || onlineHits.length > 0) && (
                <div className="alarm-hits">
                  {libHits.slice(0, 8).map((t) => (
                    <button
                      key={`lib-${t.id}`}
                      type="button"
                      className={`alarm-hit ${form.source_kind === 'track' && curRef.track_id === t.id ? 'picked' : ''}`}
                      onClick={() => void pickSingle('track', { track_id: t.id, title: t.title, artist: t.artist }, `${t.title}${t.artist ? ` - ${t.artist}` : ''}`)}
                    >
                      <span className="alarm-hit-main">
                        <b>{t.title}</b>
                        <small>{[t.artist, t.album].filter(Boolean).join(' · ')}</small>
                      </span>
                      <span className="alarm-pill ok">曲库</span>
                    </button>
                  ))}
                  {onlineHits.slice(0, 10).map((s) => (
                    <button
                      key={`on-${s.key}`}
                      type="button"
                      className={`alarm-hit ${form.source_kind === 'online' && curRef.key === s.key ? 'picked' : ''}`}
                      onClick={() => void pickSingle('online', { source: s.source, key: s.key, title: s.title, artist: s.artist }, `${s.title}${s.artist ? ` - ${s.artist}` : ''}（${sourceDisplayName(s.source)}）`)}
                    >
                      <span className="alarm-hit-main">
                        <b>{s.title}</b>
                        <small>{[s.artist, s.album].filter(Boolean).join(' · ')}</small>
                      </span>
                      <span className="alarm-pill">{sourceDisplayName(s.source)}</span>
                    </button>
                  ))}
                </div>
              )}
            </>
          )}
        </div>

        <div className="alarm-grid-2">
          <div className="alarm-field">
            <span>结束方式</span>
            <Pick
              label="结束方式"
              value={form.end_mode}
              choices={END_OPTIONS}
              onPick={(v) => setForm((f) => ({ ...f, end_mode: v, end_value: v === 'duration' ? 10 : v === 'repeat_count' ? 3 : 1 }))}
            />
          </div>
          {form.end_mode !== 'once' ? (
            <label className="alarm-field">
              <span>{form.end_mode === 'repeat_count' ? '循环次数（1–20）' : '最长分钟数（1–60）'}</span>
              <input
                type="number"
                min={1}
                max={form.end_mode === 'repeat_count' ? 20 : 60}
                value={form.end_value}
                onChange={(e) => setForm((f) => ({ ...f, end_value: Math.max(1, Number(e.target.value) || 1) }))}
              />
            </label>
          ) : (
            <label className="alarm-field">
              <span>响铃音量（0 沿用当前）</span>
              <input
                type="number"
                min={0}
                max={100}
                value={form.volume}
                onChange={(e) => setForm((f) => ({ ...f, volume: Math.max(0, Math.min(100, Number(e.target.value) || 0)) }))}
              />
            </label>
          )}
        </div>

        {form.end_mode !== 'once' && (
          <label className="alarm-field">
            <span>响铃音量（0 表示沿用音箱当前音量）</span>
            <input
              type="number"
              min={0}
              max={100}
              value={form.volume}
              onChange={(e) => setForm((f) => ({ ...f, volume: Math.max(0, Math.min(100, Number(e.target.value) || 0)) }))}
            />
          </label>
        )}

        <div className="alarm-grid-2">
          <div className="alarm-check">
            <span><b>响铃后恢复原音量</b><small>停止后还回原来的音量</small></span>
            <label className="switch"><input type="checkbox" role="switch" checked={form.restore_volume} onChange={(e) => setForm((f) => ({ ...f, restore_volume: e.target.checked }))} /><span /></label>
          </div>
          <div className="alarm-check">
            <span><b>拉取失败时兜底</b><small>回退曲库随机或提示音</small></span>
            <label className="switch"><input type="checkbox" role="switch" checked={form.fallback_tone} onChange={(e) => setForm((f) => ({ ...f, fallback_tone: e.target.checked }))} /><span /></label>
          </div>
          <div className="alarm-check">
            <span><b>正在播放时跳过</b><small>音箱在播歌时不打断</small></span>
            <label className="switch"><input type="checkbox" role="switch" checked={form.conflict_mode === 'skip'} onChange={(e) => setForm((f) => ({ ...f, conflict_mode: e.target.checked ? 'skip' : 'interrupt' }))} /><span /></label>
          </div>
          {(form.source_kind === 'favorites' || form.source_kind === 'list' || form.source_kind === 'chart') && (
            <div className="alarm-check">
              <span><b>随机挑一首</b><small>每次响铃换不同的歌</small></span>
              <label className="switch"><input type="checkbox" role="switch" checked={form.shuffle} onChange={(e) => setForm((f) => ({ ...f, shuffle: e.target.checked }))} /><span /></label>
            </div>
          )}
        </div>

        {error && <p className="field-error" role="alert">{error}</p>}

        <div className="alarm-form-foot">
          {editingId != null && (
            <button type="button" className="btn btn-small btn-danger" disabled={busy} onClick={() => void remove()}>删除</button>
          )}
          <div className="alarm-form-foot-r">
            <button type="button" className="btn btn-small btn-quiet" onClick={onClose}>取消</button>
            <button type="submit" className="btn btn-small btn-primary" disabled={busy || (sourceTab === 'single' && prepState === 'preparing')}>
              {busy ? '正在保存…' : prepState === 'preparing' ? '等待缓存就绪…' : '保存闹钟'}
            </button>
          </div>
        </div>
      </form>
    </Sheet>
  );
}
