import { useCallback, useEffect, useMemo, useState, type FormEvent, type ReactNode } from 'react';
import { api, ApiError, type Device, type ListInfo, type UserDevice, type UserRecord } from '../api';
import { deviceTitle, timeAgo } from '../copy';
import { Setting } from './Setting';
import { Sheet } from './Sheet';
import { useSession } from '../session';
import { Members } from '../pages/Experience';
import './family.css';

const PeopleIcon = () => (
  <svg viewBox="0 0 24 24" width="22" height="22" fill="none" stroke="currentColor" strokeWidth="1.7" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
    <path d="M16 19v-1.5a3.5 3.5 0 0 0-3.5-3.5h-5A3.5 3.5 0 0 0 4 17.5V19" />
    <circle cx="10" cy="8.5" r="3.2" />
    <path d="M20 19v-1.5a3.5 3.5 0 0 0-2.5-3.35M14.5 5.4a3.2 3.2 0 0 1 0 6.2" />
  </svg>
);

type Msg = { ok: boolean; text: string } | null;

function Switch({ on, disabled, label, onChange }: { on: boolean; disabled?: boolean; label: string; onChange: (v: boolean) => void }) {
  return (
    <label className="switch">
      <input type="checkbox" role="switch" checked={on} disabled={disabled} aria-label={label} onChange={(e) => onChange(e.target.checked)} />
      <span />
    </label>
  );
}

function errText(err: unknown) {
  return err instanceof ApiError ? err.message : '出错了，请稍后再试';
}


/* ---------------- 设置页里的卡片：只做摘要和入口 ---------------- */

export function FamilyMembersCard({ devices }: { devices: Device[] }) {
  const { session, isAdmin, canSettings } = useSession();
  const [permissions, setPermissions] = useState(false);
  const canSetMode = isAdmin && canSettings && session?.experience?.mode === 'home_control';
  const [users, setUsers] = useState<UserRecord[]>([]);
  const [loaded, setLoaded] = useState(false);
  const [open, setOpen] = useState<View | null>(null);

  const load = useCallback(async () => {
    try {
      const r = await api.users();
      setUsers(r.users ?? []);
    } catch {
      /* 弹窗里会再读一次并报错 */
    } finally {
      setLoaded(true);
    }
  }, []);

  useEffect(() => { void load(); }, [load]);

  const members = users.filter((u) => u.role === 'member');

  return (
    <Setting
      id="family"
      icon={<PeopleIcon />}
      title="家庭成员"
      state={members.length > 0 ? `${members.length + 1} 人` : '仅管理员'}
      says={canSetMode ? '管理家庭账号、成员播放权限、歌单和闹钟' : '给家人各开一个账号：可以听歌、收藏、推歌；管哪些歌单、在哪几台音箱上设闹钟由你决定；系统设置只有管理员能动'}
      actions={<button type="button" className="btn btn-primary" onClick={() => setOpen({ kind: 'home' })}>管理家庭成员</button>}
    >
      {canSetMode && <button type="button" className="fam-summary" onClick={() => setPermissions(true)}>
        <span className="fam-summary-text"><b>成员播放权限</b><small>仅纯听模式或允许自由切换</small></span>
      </button>}
      {canSetMode && permissions && <Members close={() => { setPermissions(false); void load(); }} />}
      {loaded && (
        <button type="button" className="fam-summary" onClick={() => setOpen({ kind: 'home' })}>
          <span className="fam-summary-text">
            <b>{users.map((u) => u.display_name).join('、') || '管理员'}</b>
            <small>{members.length === 0 ? '还没有成员，点这里添加' : `${members.filter((u) => u.disabled).length ? `${members.filter((u) => u.disabled).length} 人已停用 · ` : ''}点这里管理账号、歌单、闹钟和设备`}</small>
          </span>
        </button>
      )}
      {open && <FamilyManager devices={devices} initial={open} onClose={() => { setOpen(null); void load(); }} />}
    </Setting>
  );
}

/* ---------------- 管理大弹窗：左边成员，右边详情 ---------------- */

type View = { kind: 'home' } | { kind: 'user'; id: number } | { kind: 'add' } | { kind: 'grants' };

function FamilyManager({ devices, initial, onClose }: { devices: Device[]; initial: View; onClose: () => void }) {
  const [users, setUsers] = useState<UserRecord[] | null>(null);
  const [playlists, setPlaylists] = useState<ListInfo[]>([]);
  const [view, setView] = useState<View>(initial);
  const [msg, setMsg] = useState<Msg>(null);
  const speakers = devices.filter((d) => d.in_account);

  const load = useCallback(async () => {
    try {
      const [uRes, pRes] = await Promise.all([
        api.users(),
        api.playlists('all').catch(() => ({ playlists: [] as ListInfo[] })),
      ]);
      setUsers(uRes.users ?? []);
      setPlaylists((pRes.playlists ?? []).filter((l) => !l.read_only));
    } catch (err) {
      setUsers((cur) => cur ?? []);
      setMsg({ ok: false, text: errText(err) });
    }
  }, []);

  useEffect(() => { void load(); }, [load]);

  const list = users ?? [];
  const members = list.filter((u) => u.role === 'member');
  const current = view.kind === 'user' ? list.find((u) => u.id === view.id) ?? null : null;
  const go = (v: View) => { setMsg(null); setView(v); };

  // 宽屏上打开时直接选中第一个成员（没有成员就进添加），不留空白右栏
  useEffect(() => {
    if (users && view.kind === 'home' && window.matchMedia('(min-width: 761px)').matches) {
      setView(members[0] ? { kind: 'user', id: members[0].id } : list[0] ? { kind: 'user', id: list[0].id } : { kind: 'add' });
    }
    // 只在第一次读到成员时选
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [users === null]);

  const navItem = (active: boolean, onClick: () => void, children: ReactNode, extra = '') => (
    <button type="button" className={`fam-nav-item${active ? ' on' : ''}${extra}`} aria-current={active ? 'true' : undefined} onClick={onClick}>{children}</button>
  );

  return (
    <Sheet title="家庭成员" className="fam-sheet fam-manager" onClose={onClose}>
      <div className={`fam-shell${view.kind === 'home' ? ' at-home' : ''}`}>
        <nav className="fam-nav" aria-label="成员">
          {users === null ? (
            <p className="muted fam-empty">正在读取成员…</p>
          ) : (
            <>
              <div className="fam-nav-group">
                {list.map((u) => navItem(view.kind === 'user' && view.id === u.id, () => go({ kind: 'user', id: u.id }), (
                  <>
                    <span className="fam-nav-text">
                      <b>{u.display_name}{u.role === 'admin' && u.display_name !== '管理员' && <em className="tag admin">管理员</em>}{u.disabled && <em className="tag off">停用</em>}</b>
                      <small>{u.role === 'admin' ? '全部权限' : `${u.list_ids.length} 个歌单 · ${u.alarm_devices.length} 台闹钟音箱`}</small>
                    </span>
                  </>
                ), u.disabled ? ' off' : ''))}
              </div>
              <div className="fam-nav-group fam-nav-tools">
                {navItem(view.kind === 'add', () => go({ kind: 'add' }), (
                  <><span className="fam-nav-icon" aria-hidden="true"><svg viewBox="0 0 24 24" width="18" height="18" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round"><path d="M12 5v14M5 12h14" /></svg></span><span className="fam-nav-text"><b>添加成员</b><small>给家人开一个账号</small></span></>
                ))}
                {navItem(view.kind === 'grants', () => go({ kind: 'grants' }), (
                  <><span className="fam-nav-icon" aria-hidden="true"><svg viewBox="0 0 24 24" width="18" height="18" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round"><circle cx="12" cy="13" r="7" /><path d="M12 9.5v3.8l2.4 1.4M5 4.5 2.8 6.7M19 4.5l2.2 2.2" /></svg></span><span className="fam-nav-text"><b>闹钟授权</b><small>音箱 × 成员一张表</small></span></>
                ))}
              </div>
            </>
          )}
        </nav>

        <section className="fam-main" aria-live="polite">
          {view.kind !== 'home' && (
            <button type="button" className="fam-back" onClick={() => go({ kind: 'home' })}>
              <svg viewBox="0 0 16 16" width="14" height="14" aria-hidden="true"><path d="M10 3 5 8l5 5" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round" /></svg>
              全部成员
            </button>
          )}
          {msg && <p className={`fam-msg ${msg.ok ? 'ok-text' : 'field-error'}`} role="status">{msg.text}</p>}

          {view.kind === 'add' && (
            <AddMemberPane onCreated={async (u) => { await load(); go({ kind: 'user', id: u.id }); setMsg({ ok: true, text: `已添加 ${u.display_name}，接着给他分配歌单和闹钟音箱` }); }} />
          )}
          {view.kind === 'grants' && <GrantsPane members={members} speakers={speakers} onChanged={load} />}
          {view.kind === 'user' && current && (
            <MemberPane
              key={current.id}
              user={current}
              users={list}
              playlists={playlists}
              speakers={speakers}
              onChanged={load}
              onDeleted={async (text) => { await load(); go({ kind: 'home' }); setMsg({ ok: true, text }); }}
            />
          )}
          {view.kind === 'user' && !current && users !== null && <p className="muted fam-empty">这个成员已经不在了。</p>}
        </section>
      </div>
    </Sheet>
  );
}

/* ---------------- 添加成员 ---------------- */

function AddMemberPane({ onCreated }: { onCreated: (u: UserRecord) => void | Promise<void> }) {
  const [username, setUsername] = useState('');
  const [name, setName] = useState('');
  const [password, setPassword] = useState('');
  const [show, setShow] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const userOk = /^[^\s]{1,20}$/.test(username.trim());
  const ready = userOk && password.length >= 8 && !busy;

  const submit = async (e?: FormEvent) => {
    e?.preventDefault();
    if (!ready) return;
    setBusy(true);
    setError(null);
    try {
      const u = await api.createUser({ username: username.trim(), display_name: name.trim() || username.trim(), password });
      await onCreated(u);
    } catch (err) {
      setError(errText(err));
      setBusy(false);
    }
  };

  return (
    <form className="fam-form" onSubmit={submit}>
      <div className="fam-hero">
        <div>
          <b>{name.trim() || username.trim() || '添加成员'}</b>
          <small>{username.trim() ? `登录时填「${username.trim()}」` : '填好下面三项，家人就能在各端登录'}</small>
        </div>
      </div>
      <label className="field">
        <span>用户名</span>
        <input value={username} onChange={(e) => setUsername(e.target.value)} maxLength={20} placeholder="如 mama" autoComplete="off" />
        <small className={username && !userOk ? 'field-error' : 'muted'}>登录用，1–20 个字，不能有空格。以后可以在资料里改。</small>
      </label>
      <label className="field">
        <span>显示名</span>
        <input value={name} onChange={(e) => setName(e.target.value)} maxLength={20} placeholder="如 妈妈（不填就用用户名）" />
      </label>
      <label className="field">
        <span>初始密码</span>
        <div className="fam-pwd">
          <input type={show ? 'text' : 'password'} value={password} onChange={(e) => setPassword(e.target.value)} minLength={8} autoComplete="new-password" />
          <button type="button" className="btn btn-small btn-quiet" onClick={() => setShow((v) => !v)}>{show ? '隐藏' : '显示'}</button>
        </div>
        <small className={password && password.length < 8 ? 'field-error' : 'muted'}>至少 8 位。告诉家人后，他们可以在「我的账号」里自己改。</small>
      </label>
      <p className="muted fam-note">新成员默认能听歌、收藏、推歌、用全家共用的歌单；管哪些歌单、在哪几台音箱上设闹钟，添加后接着勾选。</p>
      {error && <p className="field-error" role="alert">{error}</p>}
      <div className="fam-actions">
        <button type="submit" className="btn btn-primary" disabled={!ready}>{busy ? '正在添加…' : '添加成员'}</button>
      </div>
    </form>
  );
}

/* ---------------- 单个成员 ---------------- */

type Tab = 'profile' | 'lists' | 'alarms' | 'devices';

function MemberPane({ user: u, users, playlists, speakers, onChanged, onDeleted }: {
  user: UserRecord;
  users: UserRecord[];
  playlists: ListInfo[];
  speakers: Device[];
  onChanged: () => Promise<void>;
  onDeleted: (text: string) => Promise<void>;
}) {
  const isMember = u.role === 'member';
  const [tab, setTab] = useState<Tab>('profile');
  const [busy, setBusy] = useState(false);
  const [msg, setMsg] = useState<Msg>(null);
  const [devs, setDevs] = useState<UserDevice[] | null>(null);

  const run: Run = async (fn, ok) => {
    setBusy(true);
    setMsg(null);
    try {
      await fn();
      if (ok) setMsg({ ok: true, text: ok });
      await onChanged();
    } catch (err) {
      setMsg({ ok: false, text: errText(err) });
    } finally {
      setBusy(false);
    }
  };

  const loadDevices = useCallback(async () => {
    try {
      const r = await api.userDevices(u.id);
      setDevs(r.devices ?? []);
    } catch {
      setDevs([]);
    }
  }, [u.id]);

  useEffect(() => { void loadDevices(); }, [loadDevices]);

  const tabs: { value: Tab; label: string; count?: number }[] = [
    { value: 'profile', label: '资料' },
    ...(isMember ? [
      { value: 'lists' as Tab, label: '歌单', count: u.list_ids.length },
      { value: 'alarms' as Tab, label: '闹钟音箱', count: u.alarm_devices.length },
    ] : []),
    { value: 'devices', label: '设备', count: devs?.length ?? u.device_count },
  ];

  return (
    <div className="fam-member">
      <div className="fam-hero">
        <div>
          <b>
            <span>{u.display_name}</span>
            {/* 显示名就叫「管理员」时不再重复挂同名标签 */}
            {!(u.role === 'admin' && u.display_name === '管理员') && <em className={u.role === 'admin' ? 'tag admin' : 'tag'}>{u.role === 'admin' ? '管理员' : '成员'}</em>}
            {u.disabled && <em className="tag off">已停用</em>}
          </b>
          <small>
            <span>用户名 <span className="mono">{u.username}</span></span>
            {u.created_at && <span>{timeAgo(u.created_at)} 加入</span>}
          </small>
        </div>
      </div>

      <div className="fam-tabs" role="tablist" aria-label="成员设置">
        {tabs.map((t) => (
          <button key={t.value} type="button" role="tab" aria-selected={tab === t.value} onClick={() => { setTab(t.value); setMsg(null); }}>
            {t.label}{t.count !== undefined && <small>{t.count}</small>}
          </button>
        ))}
      </div>

      {msg && <p className={`fam-msg ${msg.ok ? 'ok-text' : 'field-error'}`} role="status">{msg.text}</p>}

      <div className="fam-pane" role="tabpanel" key={tab}>
        {tab === 'profile' && <ProfilePane u={u} busy={busy} run={run} onDeleted={onDeleted} afterSecurity={loadDevices} />}
        {tab === 'lists' && <ListsPane u={u} users={users} playlists={playlists} busy={busy} run={run} />}
        {tab === 'alarms' && <AlarmsPane u={u} speakers={speakers} busy={busy} run={run} />}
        {tab === 'devices' && <DevicesPane u={u} devs={devs} busy={busy} run={run} reload={loadDevices} />}
      </div>
    </div>
  );
}

type Run = (fn: () => Promise<unknown>, ok?: string) => Promise<void>;

function ProfilePane({ u, busy, run, onDeleted, afterSecurity }: { u: UserRecord; busy: boolean; run: Run; onDeleted: (t: string) => Promise<void>; afterSecurity: () => Promise<void> }) {
  const [name, setName] = useState(u.display_name);
  const [login, setLogin] = useState(u.username);
  const [pwd, setPwd] = useState('');
  const [show, setShow] = useState(false);
  const [confirmDel, setConfirmDel] = useState(false);
  const isMember = u.role === 'member';

  return (
    <div className="fam-sections">
      <section className="fam-sec">
        <h3>显示名</h3>
        <p className="muted">家里看到的名字，比如歌单「由谁管理」。</p>
        <div className="fam-inline">
          <input value={name} onChange={(e) => setName(e.target.value)} maxLength={20} aria-label="显示名" />
          <button type="button" className="btn" disabled={busy || !name.trim() || name.trim() === u.display_name}
            onClick={() => void run(() => api.updateUser(u.id, { display_name: name.trim() }), '显示名已保存')}>保存</button>
        </div>
      </section>

      <section className="fam-sec">
        <h3>用户名</h3>
        <p className="muted">
          {isMember
            ? '登录时填的名字，不区分大小写。改了以后已登录的设备不受影响，下次登录用新的。'
            : '登录时填的名字，不区分大小写。有了家庭成员后，管理员登录也要填它；别用 admin 这种好猜的名字。'}
        </p>
        <div className="fam-inline">
          <input className="mono" value={login} onChange={(e) => setLogin(e.target.value.replace(/\s/g, ''))} maxLength={20}
            aria-label="用户名" autoCapitalize="none" autoCorrect="off" spellCheck={false} autoComplete="off" />
          <button type="button" className="btn" disabled={busy || !login.trim() || login.trim() === u.username}
            onClick={() => void run(() => api.updateUser(u.id, { username: login.trim() }), `用户名已改为 ${login.trim()}`)}>保存</button>
        </div>
      </section>

      {isMember && (
        <section className="fam-sec">
          <h3>重设密码</h3>
          <p className="muted">重设后这个成员所有设备都会退出登录，要用新密码重新登录。</p>
          <div className="fam-inline">
            <div className="fam-pwd">
              <input type={show ? 'text' : 'password'} value={pwd} onChange={(e) => setPwd(e.target.value)} placeholder="新密码，至少 8 位" autoComplete="new-password" aria-label="新密码" />
              <button type="button" className="btn btn-small btn-quiet" onClick={() => setShow((v) => !v)}>{show ? '隐藏' : '显示'}</button>
            </div>
            <button type="button" className="btn" disabled={busy || pwd.length < 8}
              onClick={() => void run(async () => { await api.resetUserPassword(u.id, pwd); setPwd(''); await afterSecurity(); }, `已重设 ${u.display_name} 的密码，旧设备已全部退出`)}>重设</button>
          </div>
        </section>
      )}

      {isMember && (
        <section className="fam-sec fam-row-sec">
          <div>
            <h3>允许登录</h3>
            <p className="muted">{u.disabled ? '已停用：登不进来，歌单和闹钟都还在。' : '关掉后立刻让这个成员的所有设备下线，之后也登不进来。'}</p>
          </div>
          <Switch on={!u.disabled} disabled={busy} label="允许登录"
            onChange={(on) => void run(async () => { await api.updateUser(u.id, { disabled: !on }); await afterSecurity(); }, on ? `已重新启用 ${u.display_name}` : `已停用 ${u.display_name}，设备已下线`)} />
        </section>
      )}

      {isMember && (
        <section className="fam-sec fam-danger">
          <h3>删除成员</h3>
          <p className="muted">账号和登录过的设备都会删掉。他建的歌单、闹钟保留，归全家。</p>
          {confirmDel ? (
            <div className="fam-inline">
              <button type="button" className="btn btn-danger" disabled={busy}
                onClick={() => void run(async () => { await api.deleteUser(u.id); await onDeleted(`已删除成员 ${u.display_name}`); })}>确认删除 {u.display_name}</button>
              <button type="button" className="btn btn-quiet" onClick={() => setConfirmDel(false)}>不删了</button>
            </div>
          ) : (
            <div><button type="button" className="btn btn-quiet fam-del" onClick={() => setConfirmDel(true)}>删除这个成员…</button></div>
          )}
        </section>
      )}

      {!isMember && <p className="muted">管理员拥有全部权限，歌单和闹钟不用单独授权。忘记密码可以在 NAS 上运行 reset-admin 重设。</p>}
    </div>
  );
}

function ListsPane({ u, users, playlists, busy, run }: { u: UserRecord; users: UserRecord[]; playlists: ListInfo[]; busy: boolean; run: Run }) {
  const [q, setQ] = useState('');
  const shown = useMemo(() => {
    const k = q.trim().toLowerCase();
    return k ? playlists.filter((p) => p.name.toLowerCase().includes(k)) : playlists;
  }, [playlists, q]);

  const managersOf = (guid: string) => users.filter((x) => x.list_ids.includes(guid));
  const toggle = (guid: string, on: boolean) => {
    const cur = managersOf(guid).map((x) => x.id);
    const next = on ? Array.from(new Set([...cur, u.id])) : cur.filter((id) => id !== u.id);
    return run(() => api.setListManagers(guid, next));
  };

  return (
    <div className="fam-sections">
      <p className="muted fam-lead">歌单全家共用，谁都能听、能加歌。打开的歌单 {u.display_name} 可以改名、删歌、删歌单。一个歌单没指定管理者时谁都能改；指定了，就只有管理者和管理员能改。</p>
      {playlists.length > 8 && <input className="fam-search" value={q} onChange={(e) => setQ(e.target.value)} placeholder="找歌单" aria-label="找歌单" />}
      {playlists.length === 0 ? (
        <p className="muted fam-empty">还没有可以分配的歌单。</p>
      ) : (
        <ul className="fam-opts">
          {shown.map((pl) => {
            const mgrs = managersOf(pl.guid);
            const others = mgrs.filter((m) => m.id !== u.id).map((m) => m.display_name);
            return (
              <li key={pl.guid}>
                <div>
                  <b>{pl.name}</b>
                  <small>
                    {pl.trackCount} 首{pl.from ? ` · ${pl.from}` : ''}
                    {' · '}{mgrs.length === 0 ? '谁都能改' : others.length ? `${others.join('、')} 也在管` : '只有他管'}
                  </small>
                </div>
                <Switch on={u.list_ids.includes(pl.guid)} disabled={busy} label={`管理 ${pl.name}`} onChange={(on) => void toggle(pl.guid, on)} />
              </li>
            );
          })}
        </ul>
      )}
      <p className="muted fam-note">歌单存在飞牛或 Navidrome 上时，有人直接在对方 App 里删歌，这里拦不住。</p>
    </div>
  );
}

function AlarmsPane({ u, speakers, busy, run }: { u: UserRecord; speakers: Device[]; busy: boolean; run: Run }) {
  const all = speakers.length > 0 && speakers.every((s) => u.alarm_devices.includes(s.device_id));
  const set = (ids: string[], ok?: string) => run(() => api.setUserAlarmDevices(u.id, ids), ok);
  return (
    <div className="fam-sections">
      <p className="muted fam-lead">打开的音箱上，{u.display_name} 可以新建、修改、开关、删除和试听闹钟。闹钟响的时候，谁都能说「停止播放」或点停止、延后。</p>
      {speakers.length === 0 ? (
        <p className="muted fam-empty">还没有关联到小米账号的音箱。先在「音箱」里关联小米账号。</p>
      ) : (
        <>
          <div className="fam-bulk">
            <span>{u.alarm_devices.length} / {speakers.length} 台已授权</span>
            <button type="button" className="btn btn-small" disabled={busy}
              onClick={() => void set(all ? [] : speakers.map((s) => s.device_id), all ? '已收回全部音箱的闹钟权限' : '全部音箱都能设闹钟了')}>
              {all ? '全部收回' : '全部授权'}
            </button>
          </div>
          <ul className="fam-opts">
            {speakers.map((s) => (
              <li key={s.device_id}>
                <div>
                  <b>{deviceTitle(s)}</b>
                  <small>{[s.hardware || s.model, s.presence === 'online' ? '在线' : '离线'].filter(Boolean).join(' · ')}</small>
                </div>
                <Switch on={u.alarm_devices.includes(s.device_id)} disabled={busy} label={`${deviceTitle(s)} 闹钟`}
                  onChange={(on) => void set(on ? Array.from(new Set([...u.alarm_devices, s.device_id])) : u.alarm_devices.filter((id) => id !== s.device_id))} />
              </li>
            ))}
          </ul>
        </>
      )}
    </div>
  );
}

function DevicesPane({ u, devs, busy, run, reload }: { u: UserRecord; devs: UserDevice[] | null; busy: boolean; run: Run; reload: () => Promise<void> }) {
  if (devs === null) return <p className="muted fam-empty">正在读取设备…</p>;
  return (
    <div className="fam-sections">
      <p className="muted fam-lead">{u.display_name} 登录过的网页和客户端。踢下线后那台设备要重新输密码。</p>
      {devs.length === 0 ? (
        <p className="muted fam-empty">还没有登录过的设备。</p>
      ) : (
        <ul className="fam-opts">
          {devs.map((d) => (
            <li key={`${d.kind}:${d.id}`}>
              <div>
                <b>{d.name}{d.current && <em className="tag">这台</em>}</b>
                <small>
                  {d.kind === 'web' ? '网页' : d.platform || '客户端'}
                  {d.last_link ? ` · ${d.last_link === 'lan' ? '局域网' : d.last_link === 'wan' ? '公网' : d.last_link}` : ''}
                  {d.last_seen_at ? ` · ${timeAgo(d.last_seen_at)}在用` : d.created_at ? ` · ${timeAgo(d.created_at)}登录` : ''}
                </small>
              </div>
              <button type="button" className="btn btn-small btn-quiet" disabled={busy || d.current}
                onClick={() => void run(async () => { await api.kickUserDevice(u.id, d.kind, d.id); await reload(); }, `「${d.name}」已下线`)}>踢下线</button>
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}

/* ---------------- 闹钟授权总表：音箱 × 成员 ---------------- */

function GrantsPane({ members, speakers, onChanged }: { members: UserRecord[]; speakers: Device[]; onChanged?: () => void | Promise<void> }) {
  const [list, setList] = useState<UserRecord[]>(members);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => { setList(members); }, [members]);

  const flip = async (u: UserRecord, deviceID: string, on: boolean) => {
    const next = on ? Array.from(new Set([...u.alarm_devices, deviceID])) : u.alarm_devices.filter((id) => id !== deviceID);
    setBusy(true);
    setError(null);
    setList((cur) => cur.map((x) => (x.id === u.id ? { ...x, alarm_devices: next } : x)));
    try {
      await api.setUserAlarmDevices(u.id, next);
      await onChanged?.();
    } catch (err) {
      setError(errText(err));
      setList((cur) => cur.map((x) => (x.id === u.id ? u : x)));
    } finally {
      setBusy(false);
    }
  };

  return (
    <div className="fam-sections">
      <div className="fam-hero">
        <div>
          <b>闹钟授权</b>
          <small>勾上的人可以在那台音箱上新建、修改、删除闹钟</small>
        </div>
      </div>
      <p className="muted fam-lead">管理员默认全部能管。闹钟响的时候，谁都能说「停止播放」或点停止、延后。</p>
      {error && <p className="field-error fam-msg" role="alert">{error}</p>}
      {list.length === 0 ? (
        <p className="muted fam-empty">还没有家庭成员。先添加成员，再回来勾选。</p>
      ) : speakers.length === 0 ? (
        <p className="muted fam-empty">还没有关联到小米账号的音箱。</p>
      ) : (
        <div className="fam-grid-wrap">
          <table className="fam-grid">
            <thead>
              <tr>
                <th scope="col">音箱</th>
                {list.map((u) => (
                  <th key={u.id} scope="col">{u.display_name}</th>
                ))}
              </tr>
            </thead>
            <tbody>
              {speakers.map((s) => (
                <tr key={s.device_id}>
                  <th scope="row"><b>{deviceTitle(s)}</b><small>{s.presence === 'online' ? '在线' : '离线'}</small></th>
                  {list.map((u) => (
                    <td key={u.id}>
                      <label className="fam-check">
                        <input type="checkbox" checked={u.alarm_devices.includes(s.device_id)} disabled={busy}
                          aria-label={`${u.display_name} 在 ${deviceTitle(s)} 上设闹钟`}
                          onChange={(e) => void flip(u, s.device_id, e.target.checked)} />
                        <span aria-hidden="true" />
                      </label>
                    </td>
                  ))}
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </div>
  );
}

/** 音箱页「音乐闹钟」里的入口：同一张表，单独一个弹窗。 */
export function AlarmGrantsSheet({ speakers, onClose }: { speakers: Device[]; onClose: () => void }) {
  const [members, setMembers] = useState<UserRecord[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const load = useCallback(async () => {
    try {
      const r = await api.users();
      setMembers((r.users ?? []).filter((u) => u.role === 'member'));
    } catch (err) {
      setError(errText(err));
      setMembers([]);
    }
  }, []);
  useEffect(() => { void load(); }, [load]);
  return (
    <Sheet title="闹钟授权" className="fam-sheet fam-grants-sheet" onClose={onClose}>
      {error && <p className="field-error fam-msg" role="alert">{error}</p>}
      {members === null ? <p className="muted fam-empty">正在读取…</p> : <GrantsPane members={members} speakers={speakers} onChanged={load} />}
    </Sheet>
  );
}
