import { useEffect, useId, useRef, useState, type KeyboardEvent } from 'react';
import './pick.css';

export interface Choice<T> { value: T; label: string }

/** One choice out of a few, in the app's own look. The button keeps the focus; arrows move the mark. */
export function Pick<T extends string | number>({ value, choices, label, onPick }: { value: T; choices: Choice<T>[]; label: string; onPick: (v: T) => void }) {
  const id = useId();
  const box = useRef<HTMLSpanElement>(null);
  const [at, setAt] = useState<number | null>(null); // the marked choice while open
  const [down, setDown] = useState(false);
  const [start, setStart] = useState(false); // 按钮在左半屏时菜单靠左对齐，免得宽菜单伸出屏幕左边
  const open = at !== null;
  const now = Math.max(0, choices.findIndex((c) => c.value === value));
  useEffect(() => {
    if (!open) return;
    // 设置卡片在手机上裁掉超出的部分（圆角、展开动画要用），开着的时候让它露出来、压在下一张卡片上面。
    const card = box.current?.closest('.st');
    card?.classList.add('picking');
    const off = (e: Event) => { if (!box.current?.contains(e.target as Node)) setAt(null); };
    addEventListener('pointerdown', off);
    return () => { removeEventListener('pointerdown', off); card?.classList.remove('picking'); };
  }, [open]);
  const show = () => {
    const r = box.current?.getBoundingClientRect();
    setDown((r?.top ?? 0) < innerHeight / 2);
    setStart(!!r && r.left + r.width / 2 < innerWidth / 2);
    setAt(now);
  };
  const take = (i: number) => {
    setAt(null);
    const choice = choices[i];
    if (choice && choice.value !== value) onPick(choice.value);
  };
  const key = (e: KeyboardEvent) => {
    const last = choices.length - 1;
    const to: Record<string, number> = { ArrowDown: Math.min(last, (at ?? 0) + 1), ArrowUp: Math.max(0, (at ?? 0) - 1), Home: 0, End: last };
    if (!open) {
      if (e.key !== 'ArrowDown' && e.key !== 'ArrowUp') return;
      show();
    } else if (e.key in to) {
      setAt(to[e.key]);
      document.getElementById(`${id}-${to[e.key]}`)?.scrollIntoView({ block: 'nearest' });
    }
    else if (e.key === 'Enter' || e.key === ' ') take(at);
    else if (e.key === 'Escape') setAt(null);
    else return;
    e.preventDefault();
  };
  return (
    <span className="choose" ref={box}>
      <button type="button" className="pick-btn" role="combobox" aria-label={label} aria-haspopup="listbox" aria-expanded={open} aria-controls={open ? id : undefined}
        aria-activedescendant={open ? `${id}-${at}` : undefined} onClick={() => (open ? setAt(null) : show())} onKeyDown={key} onBlur={() => setAt(null)}>
        <span>{choices[now]?.label}</span>
        <svg viewBox="0 0 12 8" width="12" height="8" fill="none" stroke="currentColor" strokeWidth="1.5" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true"><path d="M1.5 1.5 6 6l4.5-4.5" /></svg>
      </button>
      {open && (
        <span className={`menu pick-menu ${down ? 'menu-down' : ''} ${start ? 'menu-start' : ''}`} role="listbox" id={id} aria-label={label} onMouseDown={(e) => e.preventDefault()}>
          {choices.map((c, i) => (
            <span key={c.value} id={`${id}-${i}`} role="option" aria-selected={c.value === value} className={i === at ? 'at' : ''} onPointerMove={() => { if (i !== at) setAt(i); }} onClick={() => take(i)}>
              {c.label}
              {c.value === value && <svg viewBox="0 0 14 10" width="14" height="10" fill="none" stroke="currentColor" strokeWidth="1.7" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true"><path d="M1.5 5 5 8.5l7.5-7" /></svg>}
            </span>
          ))}
        </span>
      )}
    </span>
  );
}
