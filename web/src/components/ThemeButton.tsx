import { useState } from 'react';
import {
  DARK_PRESETS,
  LIGHT_PRESETS,
  setThemeMode,
  setThemePreset,
  useTheme,
  type ResolvedTheme,
  type ThemeMode,
} from '../theme';
import { Sheet } from './Sheet';

const MODES: readonly { value: ThemeMode; label: string }[] = [
  { value: 'system', label: '跟随系统' },
  { value: 'light', label: '浅色' },
  { value: 'dark', label: '深色' },
];

function ThemeGlyph({ resolved, mode }: { resolved: ResolvedTheme; mode: ThemeMode }) {
  if (mode === 'system') {
    return (
      <svg viewBox="0 0 24 24" width="17" height="17" fill="none" stroke="currentColor" strokeWidth="1.7" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
        <circle cx="12" cy="12" r="8.5" />
        <path d="M12 3.5v17a8.5 8.5 0 0 0 0-17z" fill="currentColor" stroke="none" />
      </svg>
    );
  }
  if (resolved === 'light') {
    return (
      <svg viewBox="0 0 24 24" width="17" height="17" fill="none" stroke="currentColor" strokeWidth="1.7" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
        <circle cx="12" cy="12" r="4.2" />
        <path d="M12 2.6v2.2M12 19.2v2.2M4.9 4.9l1.6 1.6M17.5 17.5l1.6 1.6M2.6 12h2.2M19.2 12h2.2M4.9 19.1l1.6-1.6M17.5 6.5l1.6-1.6" />
      </svg>
    );
  }
  return (
    <svg viewBox="0 0 24 24" width="17" height="17" fill="none" stroke="currentColor" strokeWidth="1.7" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
      <path d="M20.2 14.4A8.3 8.3 0 0 1 9.6 3.8a8.5 8.5 0 1 0 10.6 10.6z" />
    </svg>
  );
}

/** 极简外观快切按钮：点开原生液态玻璃弹窗，一级切模式、二级直达任意主题预设。 */
export function ThemeButton({ variant = 'tab', className = '' }: { variant?: 'tab' | 'pill'; className?: string }) {
  const [open, setOpen] = useState(false);
  const theme = useTheme();

  const pickPreset = (tone: ResolvedTheme, id: string) => {
    setThemePreset(tone, id);
    // 点选与当前明暗不同的预设时直接切过去预览，所见即所得
    if (theme.resolved !== tone) setThemeMode(tone);
  };

  const title = `外观：${theme.preset.label}（${theme.mode === 'system' ? '跟随系统' : theme.mode === 'light' ? '浅色' : '深色'}）`;
  const cls = variant === 'pill' ? `theme-pill glass ${className}` : `theme-tab ${className}`;

  return (
    <>
      <button type="button" className={cls} aria-label={title} title={title} onClick={() => setOpen(true)}>
        <ThemeGlyph resolved={theme.resolved} mode={theme.mode} />
        {variant === 'pill' && <span>{theme.preset.label}</span>}
      </button>
      {open && (
        <Sheet title="外观" className="theme-sheet" onClose={() => setOpen(false)}>
          <div className="theme-pop">
            <div className="segmented theme-pop-seg" role="radiogroup" aria-label="外观模式">
              {MODES.map((m) => (
                <button
                  key={m.value}
                  type="button"
                  role="radio"
                  aria-checked={theme.mode === m.value}
                  className={`seg${theme.mode === m.value ? ' on' : ''}`}
                  onClick={() => setThemeMode(m.value)}
                >
                  {m.label}
                </button>
              ))}
            </div>
            <p className="theme-pop-hint">
              {theme.mode === 'system'
                ? `跟随系统 · 当前「${theme.preset.label}」`
                : `固定${theme.resolved === 'light' ? '浅色' : '深色'} · 当前「${theme.preset.label}」`}
            </p>

            <div className="theme-pop-group">
              <h3>日间主题</h3>
              <div className="theme-pop-grid" role="radiogroup" aria-label="日间主题">
                {LIGHT_PRESETS.map((p) => {
                  const active = theme.lightPreset === p.id;
                  const live = theme.preset.id === p.id;
                  return (
                    <button
                      key={p.id}
                      type="button"
                      role="radio"
                      aria-checked={active}
                      className={`theme-pop-card${active ? ' on' : ''}${live ? ' live' : ''}`}
                      onClick={() => pickPreset('light', p.id)}
                    >
                      <i className="theme-dots" aria-hidden="true">
                        {p.swatches.map((c, i) => <u key={i} style={{ background: c }} />)}
                      </i>
                      <span><b>{p.label}</b><small>{p.note}</small></span>
                    </button>
                  );
                })}
              </div>
            </div>

            <div className="theme-pop-group">
              <h3>夜间主题</h3>
              <div className="theme-pop-grid" role="radiogroup" aria-label="夜间主题">
                {DARK_PRESETS.map((p) => {
                  const active = theme.darkPreset === p.id;
                  const live = theme.preset.id === p.id;
                  return (
                    <button
                      key={p.id}
                      type="button"
                      role="radio"
                      aria-checked={active}
                      className={`theme-pop-card${active ? ' on' : ''}${live ? ' live' : ''}`}
                      onClick={() => pickPreset('dark', p.id)}
                    >
                      <i className="theme-dots" aria-hidden="true">
                        {p.swatches.map((c, i) => <u key={i} style={{ background: c }} />)}
                      </i>
                      <span><b>{p.label}</b><small>{p.note}</small></span>
                    </button>
                  );
                })}
              </div>
            </div>
          </div>
        </Sheet>
      )}
    </>
  );
}
