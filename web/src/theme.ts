import { useSyncExternalStore } from 'react';

export type ThemeMode = 'system' | 'light' | 'dark';
export type ResolvedTheme = 'light' | 'dark';

export interface ThemePreset {
  id: string;
  label: string;
  note: string;
  tone: ResolvedTheme;
  /** 浏览器顶栏、PWA 状态栏与安卓窗口底色 */
  metaColor: string;
  /** 预览色块（底色、主墨、强调色） */
  swatches: readonly [string, string, string];
  /** 供 WebGL 水面着色器使用的基底色（线性 0..1）与氛围混色强度 */
  shader: {
    baseRgb: readonly [number, number, number];
    skyMix: number;
  };
}

/** 主题预设注册表：新增深色或浅色主题只需在此追加一条，并在 app.css 中覆写基底变量。 */
export const THEME_PRESETS: readonly ThemePreset[] = [
  {
    id: 'night',
    label: '夜渡深青',
    note: '深青夜水与琥珀灯火',
    tone: 'dark',
    metaColor: '#0d1417',
    swatches: ['#0d1417', '#f6f3ec', '#f4c95d'],
    shader: { baseRgb: [0.012, 0.016, 0.021], skyMix: 0.74 },
  },
  {
    id: 'obsidian',
    label: '玄墨纯黑',
    note: '暗室 OLED 极净黑底',
    tone: 'dark',
    metaColor: '#040506',
    swatches: ['#040506', '#f2f0ea', '#f0c050'],
    shader: { baseRgb: [0.003, 0.004, 0.006], skyMix: 0.38 },
  },
  {
    id: 'mist',
    label: '晨雾青',
    note: '清冷微青与琉璃海青',
    tone: 'light',
    metaColor: '#eff4f3',
    swatches: ['#eff4f3', '#152328', '#3c7c86'],
    shader: { baseRgb: [0.937, 0.957, 0.953], skyMix: 0.24 },
  },
  {
    id: 'paper',
    label: '暖宣纸',
    note: '温润纸色与朱砂锦鲤橘',
    tone: 'light',
    metaColor: '#f7f3eb',
    swatches: ['#f7f3eb', '#26211c', '#a8613a'],
    shader: { baseRgb: [0.969, 0.953, 0.922], skyMix: 0.22 },
  },
] as const;

export const DARK_PRESETS = THEME_PRESETS.filter((p) => p.tone === 'dark');
export const LIGHT_PRESETS = THEME_PRESETS.filter((p) => p.tone === 'light');

const KEY_MODE = 'tf-theme-mode';
const KEY_DARK = 'tf-theme-dark';
const KEY_LIGHT = 'tf-theme-light';

export interface ThemeState {
  mode: ThemeMode;
  darkPreset: string;
  lightPreset: string;
  resolved: ResolvedTheme;
  preset: ThemePreset;
}

const listeners = new Set<() => void>();
const media = typeof window !== 'undefined' && typeof window.matchMedia === 'function'
  ? window.matchMedia('(prefers-color-scheme: light)')
  : null;

function readStorage(key: string): string | null {
  try { return localStorage.getItem(key); } catch { return null; }
}

function writeStorage(key: string, val: string) {
  try { localStorage.setItem(key, val); } catch { /* 隐私模式忽略 */ }
}

function validPreset(id: string | null, tone: ResolvedTheme): ThemePreset {
  const list = tone === 'light' ? LIGHT_PRESETS : DARK_PRESETS;
  return list.find((p) => p.id === id) ?? list[0];
}

function readMode(): ThemeMode {
  const raw = readStorage(KEY_MODE);
  return raw === 'light' || raw === 'dark' || raw === 'system' ? raw : 'system';
}

function computeState(): ThemeState {
  const mode = readMode();
  const darkP = validPreset(readStorage(KEY_DARK), 'dark');
  const lightP = validPreset(readStorage(KEY_LIGHT), 'light');
  const sysLight = media?.matches ?? false;
  const resolved: ResolvedTheme = mode === 'system' ? (sysLight ? 'light' : 'dark') : mode;
  const preset = resolved === 'light' ? lightP : darkP;
  return { mode, darkPreset: darkP.id, lightPreset: lightP.id, resolved, preset };
}

let current: ThemeState = computeState();

function syncThemeColorMeta(color: string) {
  if (typeof document === 'undefined' || !document.head) return;
  const existing = document.querySelectorAll('meta[name="theme-color"]');
  // 移除并重插 meta[name="theme-color"]：强制触发 iOS Safari / Android Chrome / 桌面 PWA 顶栏立即重绘
  if (existing.length === 1 && !existing[0].hasAttribute('media') && existing[0].getAttribute('content') === color) return;
  existing.forEach((el) => el.remove());
  const meta = document.createElement('meta');
  meta.name = 'theme-color';
  meta.content = color;
  document.head.appendChild(meta);
}

function applyToDocument(s: ThemeState) {
  if (typeof document === 'undefined') return;
  const root = document.documentElement;
  root.dataset.theme = s.resolved;
  root.dataset.preset = s.preset.id;
  root.style.colorScheme = s.resolved;
  root.style.backgroundColor = '';
  syncThemeColorMeta(s.preset.metaColor);
  // 联动安卓手机壳状态栏与窗口底色（旧版 APK 无此方法时安全跳过）
  const app = (window as unknown as { TrackFerryApp?: { setTheme?: (light: boolean, bg: string) => void } }).TrackFerryApp;
  try { app?.setTheme?.(s.resolved === 'light', s.preset.metaColor); } catch { /* ignore */ }
}

function refresh() {
  const next = computeState();
  const changed =
    next.mode !== current.mode ||
    next.darkPreset !== current.darkPreset ||
    next.lightPreset !== current.lightPreset ||
    next.resolved !== current.resolved ||
    next.preset.id !== current.preset.id;
  current = next;
  applyToDocument(current);
  if (changed) listeners.forEach((fn) => fn());
}

/** 启动时初始化主题并监听系统深浅色切换 */
export function initTheme() {
  current = computeState();
  applyToDocument(current);
  if (media) {
    const onMedia = () => refresh();
    if (typeof media.addEventListener === 'function') media.addEventListener('change', onMedia);
    else if (typeof media.addListener === 'function') media.addListener(onMedia);
  }
  if (typeof window !== 'undefined') {
    window.addEventListener('storage', (e) => {
      if (e.key === KEY_MODE || e.key === KEY_DARK || e.key === KEY_LIGHT) refresh();
    });
    // iOS/Android PWA 从后台切回前台时，系统可能在后台切过深浅色，主动同步一次
    window.addEventListener('pageshow', () => refresh());
    document.addEventListener('visibilitychange', () => { if (!document.hidden) refresh(); });
  }
}

export function getThemeState(): ThemeState {
  return current;
}

export function setThemeMode(mode: ThemeMode) {
  writeStorage(KEY_MODE, mode);
  refresh();
}

export function setThemePreset(tone: ResolvedTheme, id: string) {
  const preset = validPreset(id, tone);
  writeStorage(tone === 'light' ? KEY_LIGHT : KEY_DARK, preset.id);
  refresh();
}

export function subscribeTheme(fn: () => void) {
  listeners.add(fn);
  return () => { listeners.delete(fn); };
}

export function useTheme(): ThemeState {
  return useSyncExternalStore(subscribeTheme, getThemeState, getThemeState);
}
