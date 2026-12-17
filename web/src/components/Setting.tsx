import { Children, useEffect, useState, type ReactNode } from 'react';

export type Light = 'ok' | 'warn' | 'bad' | 'off';

/** A switch on the right of a card's head. The card's body follows it: shown when on. */
export interface CardSwitch {
  on: boolean;
  onToggle: (next: boolean) => void;
  /** Words for the switch when it can't be flipped; the card's `says` explains why. */
  disabled?: boolean;
  busy?: boolean;
  label: string;
  /** Show the body although the switch is off (a form that turns it on, for one). */
  expand?: boolean;
  /** Allow clicking the header to unfold even while off (e.g. linked server that can still be unlinked). */
  canExpand?: boolean;
}

/** Ask a card to open: the side navigation sends it before scrolling there. */
export const OPEN_SETTING = 'trackferry:open-setting';
export const openSetting = (id: string) => dispatchEvent(new CustomEvent(OPEN_SETTING, { detail: id }));

/**
 * One subject of the settings page. Folded it is one line: what it is, how it stands, the gist.
 * A tap on the head opens it. What needs an answer now is open already.
 */
export function Setting({ id, icon, title, says, light, state, actions, force = false, toggle, aside, children }: {
  id: string; icon: ReactNode; title: string; says?: ReactNode; light?: Light; state?: ReactNode; actions?: ReactNode; children?: ReactNode;
  /** Something in it needs an answer now. */
  force?: boolean;
  /** Makes it a switched card: a switch on the head; the body exists only while it is on. */
  toggle?: CardSwitch;
  /** Always shown, folded or not: what the reader must know even with the switch off. */
  aside?: ReactNode;
}) {
  const need = force || light === 'bad' || !!toggle?.expand;
  const [open, setOpen] = useState(need);
  useEffect(() => { if (need) setOpen(true); }, [need]);
  useEffect(() => {
    const f = (e: Event) => { if ((e as CustomEvent).detail === id) setOpen(true); };
    addEventListener(OPEN_SETTING, f);
    return () => removeEventListener(OPEN_SETTING, f);
  }, [id]);
  // 只有一行加几个按钮的卡片不折叠：收起来只是把按钮藏了。开关卡片关着时默认无正文，但已连账号仍允许点开断开。
  const body = Children.toArray(children).length > 0 || (!!toggle && !!actions);
  const foldable = body && (!toggle || toggle.on || !!toggle.expand || !!toggle.canExpand);
  const shown = foldable && open;
  return (
    <section className={`st ${shown ? 'open' : ''} ${foldable ? '' : 'st-nofold'} ${toggle ? 'st-switched' : ''} ${toggle?.disabled ? 'st-locked' : ''}`} id={`set-${id}`}>
      <header className="st-head">
        {foldable && <button type="button" className="st-toggle" aria-expanded={shown} aria-label={`${shown ? '收起' : '展开'}${title}`} onClick={() => setOpen(!open)}><svg viewBox="0 0 12 8" width="12" height="8" aria-hidden="true"><path d="M1 1.5l5 5 5-5" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round" /></svg></button>}
        <span className="st-icon">{icon}</span>
        <div className="st-sum"><h2>{title}{state && <em className={`st-state ${light ?? 'off'}`}>{state}</em>}</h2>{says && <p>{says}</p>}</div>
        {toggle ? (
          <button type="button" className={`switch st-switch ${toggle.busy ? 'busy' : ''}`} role="switch" aria-checked={toggle.on}
            aria-label={toggle.label} title={toggle.label} disabled={toggle.disabled || toggle.busy}
            onClick={() => toggle.onToggle(!toggle.on)}>
            <span />
          </button>
        ) : actions && (shown || !foldable) && <div className="st-actions">{actions}</div>}
      </header>
      {aside && <div className="st-aside">{aside}</div>}
      {toggle && shown && actions && <div className="st-body st-actions-row">{actions}</div>}
      {shown && children && <div className="st-body">{children}</div>}
    </section>
  );
}

/** A heading over a few settings that belong together. */
export function SettingGroup({ title, children }: { title: string; children: ReactNode }) {
  return <div className="st-group"><h3 className="st-group-title">{title}</h3>{children}</div>;
}

const draw = (d: ReactNode) => <svg viewBox="0 0 24 24" width="22" height="22" fill="none" stroke="currentColor" strokeWidth="1.5" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">{d}</svg>;
export const LockIcon = () => draw(<><rect x="5" y="10.5" width="14" height="9.5" rx="2" /><path d="M8 10.5V8a4 4 0 0 1 8 0v2.5M12 14.5v2" /></>);
export const DiskIcon = () => draw(<><ellipse cx="12" cy="6.5" rx="7.5" ry="2.8" /><path d="M4.5 6.5v11c0 1.5 3.4 2.8 7.5 2.8s7.5-1.3 7.5-2.8v-11M4.5 12c0 1.5 3.4 2.8 7.5 2.8s7.5-1.3 7.5-2.8" /></>);
export const WavesIcon = () => draw(<path d="M3 8.5c3-2.4 6-2.4 9 0s6 2.4 9 0M3 15.5c3-2.4 6-2.4 9 0s6 2.4 9 0" />);
export const HouseIcon = () => draw(<path d="M4 11.5 12 4.5l8 7M6 10v9.5h12V10M12 19.5v-5M9 12.5l3 2 3-2" />);
export const NotesIcon = () => draw(<><path d="M9 18V6l10-2v12" /><circle cx="6.5" cy="18" r="2.5" /><circle cx="16.5" cy="16" r="2.5" /></>);
export const PhoneIcon = () => draw(<><rect x="7" y="3" width="10" height="18" rx="2.2" /><path d="M11 17.5h2" /></>);
export const PushIcon = () => draw(<><path d="M4 12h10M10 7.5 14.5 12 10 16.5" /><path d="M18.5 5v14" /></>);
export const LinkIcon = () => draw(<><path d="M10 14a4.5 4.5 0 0 0 6.4 0l3-3a4.5 4.5 0 0 0-6.4-6.4l-1.2 1.2" /><path d="M14 10a4.5 4.5 0 0 0-6.4 0l-3 3a4.5 4.5 0 0 0 6.4 6.4l1.2-1.2" /></>);
