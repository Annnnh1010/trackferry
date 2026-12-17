#!/usr/bin/env node
// 网页（PWA）是设计基准，原生端照它复刻。这个脚本把“像不像”交给机器判定：
//
//   node design/parity/parity.mjs tokens [--write]   在浏览器里算出 app.css 每套主题的颜色，和 design/tokens.json 核对
//   node design/parity/parity.mjs spec   [--write]   连虚构数据的演示服，按手机视口实测关键元素的位置、尺寸、圆角、字号，
//                                                    和 design/parity/spec.json 核对
//   node design/parity/parity.mjs shots  [--write]   同样条件下截基准图到 design/parity/reference/，和已存的逐像素比
//   node design/parity/parity.mjs all    [--write]   以上三项
//
// 不带 --write 是核对：有出入就列出来并以 1 退出；带 --write 是以网页为准重写基准。
// spec / shots 默认先构建管理页，再在 18581 端口起一个演示服（不和开着的 18561 抢），用完关掉；
// 已有服务时用 --base http://127.0.0.1:18561 --no-build 跳过。
import { createRequire } from 'node:module';
import { readFile, writeFile, mkdir, readdir } from 'node:fs/promises';
import { existsSync } from 'node:fs';
import { spawn, spawnSync } from 'node:child_process';
import path from 'node:path';
import os from 'node:os';
import { fileURLToPath } from 'node:url';

const HERE = path.dirname(fileURLToPath(import.meta.url));
const ROOT = path.resolve(HERE, '../..');
const WEB = path.join(ROOT, 'web');
const TOKENS = path.join(ROOT, 'design/tokens.json');
const SPEC = path.join(HERE, 'spec.json');
const REF = path.join(HERE, 'reference');

const args = process.argv.slice(2);
const cmd = args[0];
const write = args.includes('--write');
const noBuild = args.includes('--no-build');
const baseArg = args.includes('--base') ? args[args.indexOf('--base') + 1] : '';

let chromium;
try {
  ({ chromium } = createRequire(path.join(WEB, 'package.json'))('playwright'));
} catch {
  console.error('✗ 缺少 playwright：先运行 (cd web && npm ci)');
  process.exit(2);
}

const readJSON = async (f) => JSON.parse(await readFile(f, 'utf8'));
const writeJSON = (f, v) => writeFile(f, JSON.stringify(v, null, 2) + '\n');
const hex2 = (n) => Math.round(n).toString(16).padStart(2, '0').toUpperCase();
const argb = ([r, g, b, a]) => `#${hex2(a * 255)}${hex2(r)}${hex2(g)}${hex2(b)}`;
// #AARRGGBB → [r,g,b,a]（0..255）
const channels = (s) => {
  const h = s.replace('#', '').toUpperCase();
  const v = h.length === 6 ? 'FF' + h : h;
  return [parseInt(v.slice(2, 4), 16), parseInt(v.slice(4, 6), 16), parseInt(v.slice(6, 8), 16), parseInt(v.slice(0, 2), 16)];
};

/** 主题注册表以 web/src/theme.ts 为准：id 与深浅。 */
async function presets() {
  const src = await readFile(path.join(WEB, 'src/theme.ts'), 'utf8');
  const out = [];
  for (const m of src.matchAll(/id:\s*'([a-z]+)',\s*label:\s*'([^']+)',[\s\S]*?tone:\s*'(dark|light)'/g)) out.push({ id: m[1], label: m[2], tone: m[3] });
  if (!out.length) throw new Error('没能从 web/src/theme.ts 读出主题预设');
  return out;
}

// 页面里把任意 CSS 颜色写法（含 var()、rgb(var(--x) / .7)、color-mix）算成 [r,g,b,a]，a 为 0..1。
const resolveInPage = `(expr) => {
  const p = document.getElementById('probe');
  p.style.color = '';
  p.style.color = expr;
  if (!p.style.color) return null;
  const c = getComputedStyle(p).color;
  let m = c.match(/^rgba?\\(([\\d.]+),\\s*([\\d.]+),\\s*([\\d.]+)(?:,\\s*([\\d.]+))?\\)$/);
  if (m) return [+m[1], +m[2], +m[3], m[4] === undefined ? 1 : +m[4]];
  m = c.match(/^color\\(srgb ([\\d.e-]+) ([\\d.e-]+) ([\\d.e-]+)(?: \\/ ([\\d.]+))?\\)$/);
  if (m) return [m[1] * 255, m[2] * 255, m[3] * 255, m[4] === undefined ? 1 : +m[4]];
  const cv = document.createElement('canvas'); cv.width = cv.height = 1;
  const x = cv.getContext('2d', { willReadFrequently: true });
  x.fillStyle = c; x.fillRect(0, 0, 1, 1);
  const d = x.getImageData(0, 0, 1, 1).data;
  return [d[0], d[1], d[2], d[3] / 255];
}`;

async function tokens(browser) {
  const map = (await readJSON(path.join(HERE, 'token-map.json'))).colors;
  const data = await readJSON(TOKENS);
  const css = await readFile(path.join(WEB, 'src/app.css'), 'utf8');
  const page = await browser.newPage();
  const problems = [];
  const fixes = [];
  const unchecked = Object.keys(map).filter((k) => map[k] === null);
  for (const p of await presets()) {
    await page.setContent(`<!doctype html><html data-theme="${p.tone}" data-preset="${p.id}"><head><style>${css}</style></head><body><i id="probe"></i></body></html>`);
    const theme = (data.themes[p.id] ??= {});
    if (!write && !theme.label) problems.push(`${p.id}：tokens.json 里没有这套主题`);
    {
      if (theme.label !== p.label) problems.push(`${p.id}.label：网页「${p.label}」，tokens「${theme.label}」`);
      if (theme.isDark !== (p.tone === 'dark')) problems.push(`${p.id}.isDark 和网页不一致`);
    }
    for (const [key, expr] of Object.entries(map)) {
      if (expr === null) continue;
      const rgba = await page.evaluate(`(${resolveInPage})(${JSON.stringify(expr)})`);
      if (!rgba) { problems.push(`${p.id}.${key}：${expr} 在网页里算不出颜色（变量改名或删了？）`); continue; }
      const want = argb(rgba);
      const have = theme[key];
      if (!have) { problems.push(`${p.id}.${key}：tokens.json 缺这一项，网页是 ${want}`); continue; }
      fixes.push([p.id, key, want]);
      const a = channels(have), b = channels(want);
      if (a.some((v, i) => Math.abs(v - b[i]) > (i === 3 ? 2 : 1))) problems.push(`${p.id}.${key}：tokens ${have}，网页 ${want}（${expr}）`);
      else fixes.pop();
    }
  }
  for (const id of Object.keys(data.themes)) if (!(await presets()).some((p) => p.id === id)) problems.push(`tokens.json 多了网页没有的主题 ${id}`);
  await page.close();
  if (write) {
    // 只改对不上的那几个值，保留 tokens.json 原有的排版；缺项、缺主题这类结构问题要手动补
    const left = problems.filter((m) => !fixes.some(([id, key]) => m.startsWith(`${id}.${key}：`)));
    if (left.length) { console.error('✗ 这些得手动改 tokens.json：\n  ' + left.join('\n  ')); return false; }
    let text = await readFile(TOKENS, 'utf8');
    for (const [id, key, want] of fixes) {
      const at = text.search(new RegExp(`"${id}"\\s*:\\s*\\{`));
      const end = text.indexOf('}', at);
      const block = text.slice(at, end).replace(new RegExp(`("${key}"\\s*:\\s*)"#[0-9A-Fa-f]{6,8}"`), `$1"${want}"`);
      text = text.slice(0, at) + block + text.slice(end);
    }
    await writeFile(TOKENS, text);
    console.log(`✓ 已按网页改了 design/tokens.json 里 ${fixes.length} 个颜色；接着运行 python3 design/generate.py 生成各端代码`);
    return true;
  } else if (problems.length) {
    console.error(`✗ design/tokens.json 和网页对不上（${problems.length} 处）：\n  ` + problems.join('\n  '));
    console.error('  以网页为准：node design/parity/parity.mjs tokens --write && python3 design/generate.py');
  } else {
    console.log(`✓ tokens.json 颜色与网页一致（${(await presets()).length} 套主题）`);
  }
  if (unchecked.length) console.log(`  手填未核：${unchecked.join('、')}`);
  return problems.length === 0;
}

// ———— 演示服 ————

async function withServer(fn) {
  if (baseArg) return fn(baseArg.replace(/\/$/, ''));
  if (!noBuild) {
    console.log('▸ 构建管理页');
    const r = spawnSync('npm', ['run', '--silent', 'build'], { cwd: WEB, stdio: ['ignore', 'ignore', 'inherit'] });
    if (r.status !== 0) throw new Error('管理页构建失败');
  }
  // 18571/18572 是本机常驻的测试容器，别撞上；端口被占就停，免得量到别的服务上
  const port = process.env.TRACKFERRY_PARITY_PORT || '18581';
  const base = `http://127.0.0.1:${port}`;
  if (await fetch(base + '/', { signal: AbortSignal.timeout(1500) }).then(() => true, () => false)) {
    throw new Error(`端口 ${port} 已被别的服务占用，换一个：TRACKFERRY_PARITY_PORT=… 或用 --base 指向已开的演示服`);
  }
  console.log(`▸ 启动演示服 ${base}`);
  const child = spawn('go', ['run', './cmd/demo', 'preview'], {
    cwd: ROOT, detached: true, stdio: ['ignore', 'ignore', 'pipe'],
    env: { ...process.env, TRACKFERRY_PREVIEW_PORT: port, TRACKFERRY_PREVIEW_PASSWORD: '123456', TRACKFERRY_PREVIEW_OFFLINE: '1' },
  });
  let err = '';
  child.stderr.on('data', (d) => { err += d; });
  const stop = () => { try { process.kill(-child.pid, 'SIGTERM'); } catch { /* 已退出 */ } };
  process.on('exit', stop);
  try {
    for (let i = 0; ; i++) {
      try { if ((await fetch(base + '/api/session')).status < 500) break; } catch { /* 还没起来 */ }
      if (child.exitCode !== null || i > 240) throw new Error('演示服没有起来：\n' + err.slice(-2000));
      await new Promise((r) => setTimeout(r, 500));
    }
    return await fn(base);
  } finally {
    stop();
  }
}

async function context(browser, base, target, preset, scale) {
  const vp = target.viewport;
  const ctx = await browser.newContext({
    viewport: { width: vp.width, height: vp.height }, deviceScaleFactor: scale,
    isMobile: true, hasTouch: true, reducedMotion: 'reduce', locale: 'zh-CN', timezoneId: 'Asia/Shanghai',
  });
  // 时钟固定：鱼的姿态、相对时间这些随时间变的画面每次都一样
  await ctx.clock.install({ time: new Date('2026-06-01T08:00:00+08:00') });
  // 页面只许连本地演示服：外部请求一律拦下并记录
  const origin = new URL(base).origin;
  await ctx.route('**/*', (route) => {
    const u = new URL(route.request().url());
    if (u.origin === origin || u.protocol === 'data:' || u.protocol === 'blob:') return route.continue();
    blocked.add(u.origin);
    return route.abort();
  });
  ctx.on('response', (r) => { if (r.status() >= 400) failed.add(`${r.status()} ${r.request().method()} ${new URL(r.url()).pathname}`); });
  if (args.includes('--verbose')) ctx.on('request', (r) => { const u = new URL(r.url()); if (u.pathname.startsWith('/api/')) apiSeen.add(r.method() + ' ' + u.pathname); });
  const res = await ctx.request.post(base + '/api/login', { headers: { 'X-Requested-With': 'trackferry' }, data: { password: '123456' } });
  if (!res.ok()) throw new Error('演示服登录失败：' + res.status());
  await ctx.addInitScript(([tone, id]) => {
    localStorage.setItem('tf-theme-mode', tone);
    localStorage.setItem(tone === 'light' ? 'tf-theme-light' : 'tf-theme-dark', id);
    localStorage.setItem('trackferry.skip-xiaomi', '1');
  }, [preset.tone, preset.id]);
  return ctx;
}

async function open(ctx, base, pg) {
  const page = await ctx.newPage();
  await page.goto(base + '/' + pg.hash);
  await page.clock.runFor(500);
  await page.waitForSelector(pg.ready, { timeout: 20000 });
  // 不等 networkidle：/api/live 是长连接，永远等不到
  await page.waitForFunction(() => [...document.images].every((i) => i.complete), null, { timeout: 15000 });
  await page.evaluate(() => document.fonts.ready);
  await page.clock.runFor(pg.settleMs ?? 1500);
  await page.waitForTimeout(300);
  return page;
}

const measureInPage = `([sel, nth]) => {
  const all = document.querySelectorAll(sel);
  const el = all[nth || 0];
  if (!el) return { missing: all.length };
  const r = el.getBoundingClientRect();
  const s = getComputedStyle(el);
  const q = (v) => Math.round(v * 2) / 2;
  const px = (v) => (v && v.endsWith('px') ? q(parseFloat(v)) : null);
  // 圆角取实际画出来的值：50%、999px 都按短边一半算
  const rv = s.borderTopLeftRadius;
  const radius = q(Math.min(rv.endsWith('%') ? Math.min(r.width, r.height) * parseFloat(rv) / 100 : parseFloat(rv) || 0, Math.min(r.width, r.height) / 2));
  return {
    x: q(r.x), y: q(r.y), w: q(r.width), h: q(r.height), radius,
    fontSize: px(s.fontSize), fontWeight: +s.fontWeight, lineHeight: px(s.lineHeight),
    padTop: px(s.paddingTop), padRight: px(s.paddingRight), padBottom: px(s.paddingBottom), padLeft: px(s.paddingLeft),
  };
}`;

async function rectsOf(page, sels) {
  const out = [];
  for (const sel of sels ?? []) {
    for (const r of await page.$$eval(sel, (els) => els.map((e) => { const b = e.getBoundingClientRect(); return [b.x, b.y, b.width, b.height].map(Math.round); }))) out.push(r);
  }
  return out;
}

const blocked = new Set();
const apiSeen = new Set();
const failed = new Set();

const TOL = { x: 1, y: 1, w: 1, h: 1, radius: 0.5, fontSize: 0.5, fontWeight: 20, lineHeight: 1, padTop: 1, padRight: 1, padBottom: 1, padLeft: 1 };

async function spec(browser, base) {
  const target = await readJSON(path.join(HERE, 'targets.json'));
  const preset = (await presets()).find((p) => p.id === target.specPreset);
  const ctx = await context(browser, base, target, preset, 1);
  const got = { 说明: '由 parity.mjs spec --write 从网页实测生成，勿手改。单位是 CSS px，等同安卓 dp / sp。', viewport: target.viewport, preset: preset.id, pages: {}, elements: {} };
  const problems = [];
  for (const pg of target.pages) {
    const page = await open(ctx, base, pg);
    got.pages[pg.id] = { hash: pg.hash, mask: await rectsOf(page, pg.mask) };
    for (const el of target.elements.filter((e) => e.page === pg.id)) {
      const m = await page.evaluate(`(${measureInPage})(${JSON.stringify([el.selector, el.nth])})`);
      if (m.missing !== undefined) { problems.push(`${el.id}：网页上找不到 ${el.selector}${el.nth ? `（第 ${el.nth + 1} 个）` : ''}，网页结构改了要同步 targets.json`); continue; }
      const keep = Object.fromEntries(el.compare.map((k) => [k, m[k]]));
      got.elements[el.id] = { page: pg.id, ...keep };
    }
    await page.close();
  }
  await ctx.close();
  if (write) {
    if (problems.length) { console.error('✗ ' + problems.join('\n  ')); return false; }
    await writeJSON(SPEC, got);
    console.log(`✓ 已写 design/parity/spec.json（${Object.keys(got.elements).length} 个元素）`);
    return true;
  }
  const old = existsSync(SPEC) ? await readJSON(SPEC) : { elements: {} };
  for (const [id, v] of Object.entries(got.elements)) {
    const o = old.elements[id];
    if (!o) { problems.push(`${id}：spec.json 里还没有`); continue; }
    for (const [k, val] of Object.entries(v)) {
      if (k === 'page') continue;
      if (val === null || o[k] === null || o[k] === undefined ? val !== o[k] : Math.abs(val - o[k]) > (TOL[k] ?? 0)) problems.push(`${id}.${k}：基准 ${o[k]}，网页现在 ${val}`);
    }
  }
  for (const id of Object.keys(old.elements)) if (!got.elements[id] && !problems.some((p) => p.startsWith(id + '：'))) problems.push(`${id}：targets.json 里已经没有，spec.json 还留着`);
  if (problems.length) {
    console.error(`✗ 网页布局和 design/parity/spec.json 对不上（${problems.length} 处）：\n  ` + problems.join('\n  '));
    console.error('  网页是有意改的：node design/parity/parity.mjs spec --write，同一次提交带上，原生端照新基准跟进');
  } else console.log(`✓ 网页布局与 spec.json 一致（${Object.keys(got.elements).length} 个元素）`);
  return problems.length === 0;
}

// 在页面里逐像素比两张 PNG，返回不同像素的占比。每个通道差超过 12 才算不同，滤掉抗锯齿抖动。
async function diffRatio(page, a, b) {
  return page.evaluate(async ([a, b]) => {
    const load = async (b64) => { const im = new Image(); im.src = 'data:image/png;base64,' + b64; await im.decode(); return im; };
    const [ia, ib] = await Promise.all([load(a), load(b)]);
    if (ia.width !== ib.width || ia.height !== ib.height) return 1;
    const px = (im) => { const c = new OffscreenCanvas(im.width, im.height); const x = c.getContext('2d'); x.drawImage(im, 0, 0); return x.getImageData(0, 0, im.width, im.height).data; };
    const da = px(ia), db = px(ib);
    let n = 0;
    for (let i = 0; i < da.length; i += 4) if (Math.abs(da[i] - db[i]) > 12 || Math.abs(da[i + 1] - db[i + 1]) > 12 || Math.abs(da[i + 2] - db[i + 2]) > 12) n++;
    return n / (da.length / 4);
  }, [a.toString('base64'), b.toString('base64')]);
}

async function shots(browser, base) {
  const target = await readJSON(path.join(HERE, 'targets.json'));
  const all = await presets();
  await mkdir(REF, { recursive: true });
  const problems = [];
  const made = new Set();
  const scratch = await browser.newPage();
  for (const shot of target.shots) {
    for (const id of shot.presets) {
      const preset = all.find((p) => p.id === id);
      const pg = target.pages.find((p) => p.id === shot.page);
      const ctx = await context(browser, base, target, preset, target.shotScale);
      const page = await open(ctx, base, pg);
      const png = await page.screenshot({ mask: (pg.mask ?? []).map((s) => page.locator(s)), maskColor: '#FF00FF' });
      await ctx.close();
      const name = `${pg.id}-${preset.id}.png`;
      made.add(name);
      const file = path.join(REF, name);
      if (write) { await writeFile(file, png); continue; }
      if (!existsSync(file)) { problems.push(`${name}：还没有基准图`); continue; }
      const ratio = await diffRatio(scratch, png, await readFile(file));
      if (ratio > target.shotTolerance) {
        const out = path.join(os.tmpdir(), 'trackferry-parity');
        await mkdir(out, { recursive: true });
        await writeFile(path.join(out, name), png);
        problems.push(`${name}：${(ratio * 100).toFixed(2)}% 像素不同（上限 ${(target.shotTolerance * 100).toFixed(2)}%），现在的截图在 ${path.join(out, name)}`);
      }
    }
  }
  await scratch.close();
  for (const f of await readdir(REF)) if (f.endsWith('.png') && !made.has(f)) problems.push(`${f}：targets.json 里已经没有这张`);
  if (write) { console.log(`✓ 已写 ${made.size} 张基准图到 design/parity/reference/`); return true; }
  if (problems.length) {
    console.error(`✗ 网页截图和基准图对不上：\n  ` + problems.join('\n  '));
    console.error('  网页是有意改的：node design/parity/parity.mjs shots --write');
  } else console.log(`✓ 网页截图与 ${made.size} 张基准图一致`);
  return problems.length === 0;
}

const browser = await chromium.launch();
let ok = true;
try {
  if (!['tokens', 'spec', 'shots', 'all'].includes(cmd)) {
    console.error('用法：node design/parity/parity.mjs tokens|spec|shots|all [--write] [--base URL] [--no-build]');
    process.exit(2);
  }
  if (cmd === 'tokens' || cmd === 'all') ok = (await tokens(browser)) && ok;
  if (cmd !== 'tokens') {
    await withServer(async (base) => {
      if (cmd === 'spec' || cmd === 'all') ok = (await spec(browser, base)) && ok;
      if (cmd === 'shots' || cmd === 'all') ok = (await shots(browser, base)) && ok;
    });
  }
} catch (e) {
  console.error('✗ ' + (e instanceof Error ? e.message : e));
  ok = false;
} finally {
  await browser.close();
}
if (blocked.size) console.log('  页面想连外部地址，已拦下：' + [...blocked].join('、'));
if (failed.size) console.log('  有接口请求失败（基准可能拍到了错误页）：\n    ' + [...failed].sort().join('\n    '));
if (apiSeen.size) console.log('  页面调用的接口：\n    ' + [...apiSeen].sort().join('\n    '));
process.exit(ok ? 0 : 1);
