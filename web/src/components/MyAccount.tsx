import { useCallback, useEffect, useState, type FormEvent, type ReactNode } from 'react';
import { api, ApiError, type UserDevice } from '../api';
import { useSession } from '../session';
import { LockIcon, Setting } from './Setting';
import { timeAgo } from '../copy';

const platformText = (d: UserDevice) => {
  if (d.kind === 'web') return '网页浏览器';
  if (d.platform === 'desktop') return '桌面客户端';
  if (d.platform === 'phone') return '手机客户端';
  if (d.platform === 'tv') return '电视客户端';
  return '原生客户端';
};

export function MyAccountCard({ onLogout, playerOptions }: { onLogout: () => void; playerOptions?: (reload: () => void) => ReactNode }) {
  const { user, isAdmin } = useSession();
  const [devicesOpen, setDevicesOpen] = useState(false);
  const [devicesError, setDevicesError] = useState('');
  const [pwOpen, setPwOpen] = useState(false);
  const [cur, setCur] = useState('');
  const [next, setNext] = useState('');
  const [msg, setMsg] = useState<{ ok: boolean; text: string } | null>(null);
  const [busy, setBusy] = useState(false);
  const [devices, setDevices] = useState<UserDevice[]>([]);
  const [loadingDevs, setLoadingDevs] = useState(false);
  const [kicking, setKicking] = useState('');

  const loadDevices = useCallback(async () => {
    setLoadingDevs(true);
    setDevicesError('');
    try {
      const r = await api.meDevices();
      setDevices(r.devices ?? []);
    } catch (error) {
      setDevicesError((error as Error).message);
    } finally {
      setLoadingDevs(false);
    }
  }, []);

  useEffect(() => {
    void loadDevices();
  }, [loadDevices]);

  const submitPassword = async (e: FormEvent) => {
    e.preventDefault();
    setBusy(true);
    setMsg(null);
    try {
      await api.changePassword(cur, next);
      setMsg({ ok: true, text: '密码已修改。你的其他设备和浏览器已退出登录。' });
      setCur('');
      setNext('');
      setPwOpen(false);
      void loadDevices();
    } catch (err) {
      setMsg({ ok: false, text: (err as ApiError).message });
    } finally {
      setBusy(false);
    }
  };

  const kick = async (d: UserDevice) => {
    const key = `${d.kind}:${d.id}`;
    setKicking(key);
    setMsg(null);
    try {
      await api.kickMeDevice(d.kind, d.id);
      if (d.current) {
        onLogout();
        return;
      }
      setMsg({ ok: true, text: `已将「${d.name}」踢下线` });
      void loadDevices();
    } catch (err) {
      setMsg({ ok: false, text: (err as ApiError).message });
    } finally {
      setKicking('');
    }
  };

  const title = user ? `我的账号 · ${user.name}` : '我的账号';
  const says = user
    ? `${user.role === 'admin' ? '管理员' : '家庭成员'}${user.username ? `（${user.username}）` : ''} · ${devices.length} 台设备在线`
    : '修改密码后，你的其他浏览器和客户端会退出登录';

  const security = <>
      {msg && <p className={msg.ok ? 'ok-text' : 'field-error'} role="alert">{msg.text}</p>}
      {pwOpen && (
        <form className="form inline-form" onSubmit={submitPassword}>
          <label className="field">
            <span>当前密码</span>
            <input type="password" value={cur} onChange={(e) => setCur(e.target.value)} autoComplete="current-password" required />
          </label>
          <label className="field">
            <span>新密码（至少 8 位）</span>
            <input type="password" value={next} onChange={(e) => setNext(e.target.value)} autoComplete="new-password" minLength={8} required />
          </label>
          <div className="card-actions">
            <button type="submit" className="btn btn-primary" disabled={busy}>{busy ? '正在保存…' : '保存新密码'}</button>
            <button type="button" className="btn btn-quiet" disabled={busy} onClick={() => { setPwOpen(false); setCur(''); setNext(''); setMsg(null); }}>取消</button>
          </div>
        </form>
      )}
  </>;
  const deviceList = <div className="st-sub">
        <div className="st-sub-head">
          <strong>我的设备</strong>
          <small className="muted">点击踢下线会立即作废该设备的登录状态</small>
        </div>
        {playerOptions && devicesError ? <p role="alert">{devicesError} <button className="link" onClick={loadDevices}>重试</button></p> : loadingDevs && devices.length === 0 ? (
          <p className="muted">正在读取设备…</p>
        ) : devices.length === 0 ? (
          <p className="muted">暂无在线设备</p>
        ) : (
          <ul className="kv-list">
            {devices.map((d) => {
              const key = `${d.kind}:${d.id}`;
              return (
                <li key={key} className="kv-list-row">
                  <div>
                    <strong>{d.name}</strong>
                    {d.current && <span className="pill">当前设备</span>}
                    <small className="muted">
                      {platformText(d)}
                      {d.last_seen_at ? ` · 最近活跃 ${timeAgo(d.last_seen_at)}` : d.created_at ? ` · 登录于 ${timeAgo(d.created_at)}` : ''}
                    </small>
                  </div>
                  <button
                    type="button"
                    className="btn btn-small btn-quiet"
                    disabled={kicking === key}
                    onClick={() => void kick(d)}
                  >
                    {kicking === key ? '处理中…' : d.current ? '退出' : '踢下线'}
                  </button>
                </li>
              );
            })}
          </ul>
        )}
      </div>;

  if (playerOptions) return <div className="listen-account">
    <div className="listen-identity">
      <span aria-hidden="true">{Array.from(user?.name || user?.username || '我')[0]}</span>
      <div><strong>{user?.name}</strong><small>{isAdmin ? '管理员' : '家庭成员'}{user?.username && ` · ${user.username}`}</small></div>
    </div>
    {playerOptions(loadDevices)}
    {!pwOpen && <button className="listen-row" onClick={() => { setPwOpen(true); setDevicesOpen(false); setMsg(null); }}>修改密码</button>}
    {security}
    <button className="listen-row" aria-expanded={devicesOpen} onClick={() => setDevicesOpen(!devicesOpen)}>
      登录设备<small>{devicesError ? '读取失败' : loadingDevs ? '正在读取…' : `${devices.length} 台`}</small>
    </button>
    {devicesOpen && deviceList}
    <button className="listen-logout" onClick={onLogout}>退出登录</button>
  </div>;

  return (
    <Setting
      id="password"
      icon={<LockIcon />}
      title={title}
      state={user ? (user.role === 'admin' ? '管理员' : '成员') : undefined}
      says={says}
      actions={
        <>
          {!pwOpen && <button type="button" className="btn" onClick={() => setPwOpen(true)}>修改密码</button>}
          <button type="button" className="btn btn-quiet" onClick={onLogout}>退出登录</button>
        </>
      }
    >
      {user && (
        <dl className="kv">
          <div><dt>显示名</dt><dd>{user.name}{!isAdmin && <small className="muted">（由管理员修改）</small>}</dd></div>
          {user.username && <div><dt>用户名</dt><dd className="mono">{user.username}</dd></div>}
        </dl>
      )}
      {security}
      {deviceList}
    </Setting>
  );
}
