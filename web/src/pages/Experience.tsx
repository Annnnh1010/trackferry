import { useEffect, useState } from 'react';
import { api, type Session, type UserRecord } from '../api';
import { holdRemote, type Mode, type Policy } from '../experience';
import { Sheet } from '../components/Sheet';
import { WavesIcon } from '../components/Setting';
import { useBackdrop } from '../stage/Stage';
import './experience.css';

const policies: [Policy, string, string][] = [
  ['local_only', '仅纯听模式', '只能在各自登录的手机、电脑或网页上听歌'],
  ['switchable', '允许自由切换', '每台设备可以单独选择使用模式'],
];
const modes: [Mode, string, string][] = [
  ['local_player', '纯听模式', '只在这台设备上听歌'],
  ['home_control', '全功能模式', '使用账号已获授权的全部功能'],
];

export function ModeRow({ listening = false, onClick }: { listening?: boolean; onClick: () => void }) {
  return <button type="button" id={listening ? undefined : 'set-experience'}
    className={listening ? 'experience-row' : 'st st-nofold experience-row'} aria-haspopup="dialog" onClick={onClick}>
    {!listening && <WavesIcon />}<b>使用模式</b>
    <span>{listening ? '纯听模式' : '全功能模式'}</span>
    <svg viewBox="0 0 10 16" width="10" height="16" aria-hidden="true">
      <path d="M2 2l6 6-6 6" fill="none" stroke="currentColor" strokeWidth="1.7" strokeLinecap="round" strokeLinejoin="round" />
    </svg>
  </button>;
}

function Choices<Value extends string>({ options, current, onSelect, busy }: {
  options: [Value, string, string][]; current: Value; onSelect: (next: Value) => void; busy: boolean;
}) {
  return <div className="picks">{options.map(([key, label, hint]) =>
    <button type="button" data-spec={key === 'local_player' ? 'listen.mode.local' : undefined} key={key}
      aria-pressed={current === key} disabled={busy} onClick={() => onSelect(key)}>
      <span><b>{label}</b><small>{hint}</small></span>
    </button>)}</div>;
}

export function Members({ close }: { close: () => void }) {
  const [users, setUsers] = useState<UserRecord[]>();
  const [selected, select] = useState<UserRecord | 'new'>();
  const [policy, setPolicy] = useState<Policy>('local_only');
  const [confirm, setConfirm] = useState(false);
  const [busy, setBusy] = useState(false);
  const [notice, setNotice] = useState('');
  const [error, setError] = useState('');
  const load = async () => {
    setError('');
    try { setUsers((await api.experienceMembers()).users); }
    catch (err) { setError((err as Error).message); }
  };
  useEffect(() => { void load(); }, []);
  const edit = (user?: UserRecord | 'new') => {
    select(user);
    setPolicy(user && user !== 'new' ? user.experience_policy ?? 'switchable' : 'local_only');
    setConfirm(false);
    setNotice('');
    setError('');
  };
  const save = async (form: HTMLFormElement) => {
    if (!selected || busy) return;
    if (selected !== 'new' && policy === 'local_only' && !confirm) { setConfirm(true); return; }
    setBusy(true);
    setError('');
    try {
      const fields = new FormData(form);
      const updated = selected === 'new'
        ? await api.addExperienceMember({ username: String(fields.get('login')).trim(), display_name: String(fields.get('name')).trim(),
          password: String(fields.get('initial')), experience_policy: policy })
        : await api.setExperiencePolicy(selected.id, policy);
      if (updated.experience_policy !== policy) throw new Error('请更新服务端后重试');
      edit();
      setNotice(selected === 'new' ? '成员已添加' : policy === 'local_only' ? '已设为仅纯听模式' : '已允许自由切换，各设备仍保持纯听模式');
      await load();
    } catch (err) { setError((err as Error).message); }
    finally { setBusy(false); }
  };
  return <Sheet title={selected === 'new' ? '添加成员' : selected?.display_name ?? '成员播放权限'}
    className="experience-sheet" onClose={() => { if (!busy) { if (selected) edit(); else close(); } }}>
    {error && <p role="alert" className="field-error">{error} {!selected && <button className="link" onClick={load}>重试</button>}</p>}
    {notice && <p role="status">{notice}</p>}
    {selected ? <form className="form" onSubmit={(event) => { event.preventDefault(); void save(event.currentTarget); }}>
      {selected === 'new' && <>
        <label className="field">用户名<input name="login" required maxLength={20} autoComplete="off" pattern="\S+" /></label>
        <label className="field">显示名<input name="name" maxLength={20} autoComplete="off" /></label>
        <label className="field">初始密码<input name="initial" required type="password" minLength={8} autoComplete="new-password" /></label>
      </>}
      <Choices options={policies} current={policy} onSelect={(value) => { setPolicy(value); setConfirm(false); }} busy={busy} />
      {confirm && <p role="status">该成员所有已登录设备将切换到纯听模式，家里正在播放的音乐会继续。</p>}
      <div className="card-actions">
        <button type="button" className="btn btn-quiet" disabled={busy} onClick={() => confirm ? setConfirm(false) : edit()}>取消</button>
        <button className="btn btn-primary" disabled={busy || (selected !== 'new' && policy === selected.experience_policy)}>
          {busy ? '正在保存…' : confirm ? '确认' : '保存'}</button>
      </div>
    </form> : <div className="picks">
      {!users && !error && <p>正在读取成员…</p>}
      {users?.map((user) => <button key={user.id} disabled={user.role === 'admin' || busy} onClick={() => edit(user)}>
        <span><b>{user.display_name}{user.disabled && ' · 已停用'}</b><small>{user.role === 'admin' ? '管理员 · 允许自由切换' :
          policies.find(([key]) => key === user.experience_policy)?.[1]}</small></span>
      </button>)}
      {users && <button onClick={() => edit('new')}><b>添加成员</b></button>}
    </div>}
  </Sheet>;
}

export type ModeActions = { saved: () => void; reload: () => Promise<void> };

export default function ExperiencePage({ session, done, reload, members }: {
  session: Session; done: (changed: boolean) => void; reload: () => Promise<void>; members: boolean;
}) {
  useBackdrop();
  if (members && session.experience?.mode === 'home_control' && session.user?.role === 'admin' && session.can?.settings)
    return <Members close={() => { location.hash = '/experience'; }} />;
  return <ModeSheet session={session} saved={() => done(true)} close={() => done(false)} reload={reload} standalone />;
}

export function ModeSheet({ session, saved, close, reload, standalone }: ModeActions & {
  session: Session; close: () => void; standalone?: boolean;
}) {
  const current = session.experience;
  const [chosen, choose] = useState<Mode>(current?.mode ?? 'home_control');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const admin = standalone && current?.mode === 'home_control' && session.user?.role === 'admin' && session.can?.settings;
  const save = async () => {
    if (busy || !current?.can_change_mode || current.mode === chosen) return;
    setBusy(true);
    holdRemote(true);
    try {
      const result = await api.setExperience(chosen, AbortSignal.timeout(12_000));
      if (result.experience?.mode !== chosen) throw new Error('暂时无法确认播放权限');
      saved();
    } catch (err) {
      setError((err as Error).name === 'TimeoutError' ? '暂时无法确认，点此重试' : (err as Error).message);
      await reload();
      setBusy(false);
    }
  };
  return <Sheet title="使用模式" className="experience-sheet" onClose={() => { if (!busy) close(); }}>
    {current ? <>
      <Choices options={modes} current={chosen} onSelect={choose} busy={busy} />
      {admin && <div className="picks"><button disabled={busy} onClick={() => { location.hash = '/experience/members'; }}>
        <span><b>成员播放权限</b><small>选择每个成员能使用的模式</small></span>
      </button></div>}
      {error && <p className="field-error" role="alert">{error}</p>}
      <div className="card-actions">
        <button className="btn btn-quiet" disabled={busy} onClick={close}>取消</button>
        <button className="btn btn-primary" data-spec="listen.mode.save" disabled={busy || chosen === current.mode} onClick={save}>{busy ? '正在保存…' : '保存'}</button>
      </div>
    </> : <p>请先更新服务端</p>}
  </Sheet>;
}
