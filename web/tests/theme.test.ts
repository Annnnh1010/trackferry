import test from 'node:test';
import assert from 'node:assert/strict';
import {
  DARK_PRESETS,
  LIGHT_PRESETS,
  THEME_PRESETS,
  getThemeState,
  initTheme,
  setThemeMode,
  setThemePreset,
} from '../src/theme.ts';

function makeStorage() {
  const map = new Map<string, string>();
  return {
    getItem: (k: string) => map.get(k) ?? null,
    setItem: (k: string, v: string) => { map.set(k, v); },
    removeItem: (k: string) => { map.delete(k); },
    clear: () => { map.clear(); },
  };
}

test('主题系统：内置可扩展日夜预设并独立记忆偏好', () => {
  const storage = makeStorage();
  const prevStorage = globalThis.localStorage;
  Object.defineProperty(globalThis, 'localStorage', { value: storage, configurable: true });
  try {
    initTheme();
    assert.ok(DARK_PRESETS.length >= 2);
    assert.ok(LIGHT_PRESETS.length >= 2);
    assert.deepEqual(THEME_PRESETS.map((p) => p.id), ['night', 'obsidian', 'mist', 'paper']);

    setThemeMode('light');
    assert.equal(getThemeState().resolved, 'light');
    assert.equal(getThemeState().preset.id, 'mist');

    setThemePreset('light', 'paper');
    assert.equal(getThemeState().preset.id, 'paper');

    setThemeMode('dark');
    assert.equal(getThemeState().resolved, 'dark');
    assert.equal(getThemeState().preset.id, 'night');

    setThemePreset('dark', 'obsidian');
    assert.equal(getThemeState().preset.id, 'obsidian');

    // 切回浅色后仍保留暖宣纸
    setThemeMode('light');
    assert.equal(getThemeState().preset.id, 'paper');

    // 未知预设安全回退到默认
    setThemePreset('light', 'unknown-id');
    assert.equal(getThemeState().preset.id, 'mist');
  } finally {
    Object.defineProperty(globalThis, 'localStorage', { value: prevStorage, configurable: true });
  }
});

test('首屏脚本 theme-boot.js 的预设与 THEME_PRESETS 一致', async () => {
  const { readFile } = await import('node:fs/promises');
  const src = await readFile(new URL('../public/theme-boot.js', import.meta.url), 'utf8');
  const line = src.match(/var PRESETS = (\{.*\});/);
  assert.ok(line, 'theme-boot.js 里要有一行 var PRESETS = {...};');
  const boot = JSON.parse(line[1]) as Record<string, Record<string, string>>;
  const want: Record<string, Record<string, string>> = { dark: {}, light: {} };
  for (const p of THEME_PRESETS) want[p.tone][p.id] = p.metaColor;
  assert.deepEqual(boot, want);
  assert.equal(Object.keys(boot.dark)[0], DARK_PRESETS[0].id);
  assert.equal(Object.keys(boot.light)[0], LIGHT_PRESETS[0].id);
});
