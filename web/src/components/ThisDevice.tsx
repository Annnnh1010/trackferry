import { useEffect, useState, type FormEvent } from 'react';
import { api, type ApiError } from '../api';
import { DARK_PRESETS, LIGHT_PRESETS, setThemeMode, setThemePreset, useTheme, type ThemeMode } from '../theme';
import { PhoneIcon, Setting } from './Setting';

const MODES: readonly { value: ThemeMode; label: string }[] = [
  { value: 'system', label: '跟随系统' },
  { value: 'light', label: '浅色' },
  { value: 'dark', label: '深色' },
];

/** What this browser is called, and how it looks on this device. */
export function ThisDevice() {
  const [name, setName] = useState('');
  const [draft, setDraft] = useState('');
  const [msg, setMsg] = useState<{ ok: boolean; text: string } | null>(null);
  const [busy, setBusy] = useState(false);
  const [unread, setUnread] = useState('');
  const theme = useTheme();
  useEffect(() => {
    api.me().then((m) => { setName(m.name); setDraft(m.name); setUnread(m.name ? '' : '服务器没给这台设备起名字，在下面填一个保存即可'); },
      (err: ApiError) => setUnread(err.status === 404 ? '服务器还是旧版本，升级后才有设备名字' : `读不到这台设备的名字：${err.message}`));
  }, []);
  const save = async (e: FormEvent) => {
    e.preventDefault();
    setBusy(true);
    setMsg(null);
    try {
      const m = await api.rename(draft);
      setName(m.name);
      setDraft(m.name);
      setMsg({ ok: true, text: '已改名' });
    } catch (err) {
      setMsg({ ok: false, text: (err as ApiError).message });
    } finally {
      setBusy(false);
    }
  };
  const modeHint = theme.mode === 'system'
    ? `当前随系统为「${theme.preset.label}」`
    : `当前固定为「${theme.preset.label}」`;
  return (
    <Setting id="me" icon={<PhoneIcon />} title="这台设备" state={name || undefined} light="ok"
      says="每台设备各有名字与外观。往音箱送歌时会写上是哪台设备点的">
      <form className="st-row" onSubmit={save}>
        <span><b>名字</b><small>{name ? '最多 20 个字' : unread || '正在读取名字…'}</small></span>
        <div className="device-row">
          <input value={draft} onChange={(e) => { setDraft(e.target.value); setMsg(null); }} maxLength={20} placeholder="比如：客厅 iPad" aria-label="这台设备的名字" enterKeyHint="done" required />
          <button className="btn" disabled={busy || !draft.trim() || draft.trim() === name}>{busy ? '保存中' : '保存'}</button>
        </div>
      </form>
      {msg && <p className={msg.ok ? 'ok-text' : 'field-error'}>{msg.text}</p>}
      <div className="st-row theme-row">
        <span><b>外观</b><small>{modeHint}</small></span>
        <div className="segmented" role="radiogroup" aria-label="外观模式">
          {MODES.map((m) => (
            <button key={m.value} type="button" role="radio" aria-checked={theme.mode === m.value}
              className={`seg${theme.mode === m.value ? ' on' : ''}`}
              onClick={() => setThemeMode(m.value)}>{m.label}</button>
          ))}
        </div>
      </div>
      <div className="st-row theme-row">
        <span><b>日间主题</b><small>浅色模式或白天跟随系统时使用</small></span>
        <div className="theme-presets" role="radiogroup" aria-label="日间主题">
          {LIGHT_PRESETS.map((p) => (
            <button key={p.id} type="button" role="radio" aria-checked={theme.lightPreset === p.id}
              className={`theme-chip${theme.lightPreset === p.id ? ' on' : ''}`}
              onClick={() => setThemePreset('light', p.id)}>
              <i className="theme-dots" aria-hidden="true">
                {p.swatches.map((c, i) => <u key={i} style={{ background: c }} />)}
              </i>
              <span><b>{p.label}</b><small>{p.note}</small></span>
            </button>
          ))}
        </div>
      </div>
      <div className="st-row theme-row">
        <span><b>夜间主题</b><small>深色模式或夜晚跟随系统时使用</small></span>
        <div className="theme-presets" role="radiogroup" aria-label="夜间主题">
          {DARK_PRESETS.map((p) => (
            <button key={p.id} type="button" role="radio" aria-checked={theme.darkPreset === p.id}
              className={`theme-chip${theme.darkPreset === p.id ? ' on' : ''}`}
              onClick={() => setThemePreset('dark', p.id)}>
              <i className="theme-dots" aria-hidden="true">
                {p.swatches.map((c, i) => <u key={i} style={{ background: c }} />)}
              </i>
              <span><b>{p.label}</b><small>{p.note}</small></span>
            </button>
          ))}
        </div>
      </div>
      <div className="kept"><div><b>各台设备自己记着的</b><small>外观主题、播放位置、本机列表、音效和歌词字号只在这台设备上；设置、收藏和歌单全家共用</small></div></div>
    </Setting>
  );
}
