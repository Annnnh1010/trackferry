import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { mkdir, readFile, writeFile } from 'node:fs/promises';
import { createRequire } from 'node:module';
import { fileURLToPath } from 'node:url';
import { setTimeout as delay } from 'node:timers/promises';
import path from 'node:path';

const dir = path.dirname(fileURLToPath(import.meta.url));
const root = path.resolve(dir, '../../..');
const { chromium } = createRequire(path.join(root, 'web/package.json'))('playwright');
const load = async (name) => JSON.parse(await readFile(path.join(dir, name), 'utf8'));
const target = await load('targets.json');
const cases = await load('cases.json');
const write = process.argv.includes('--write');
const port = String(Number(process.env.TRACKFERRY_LISTEN_PORT || 18583));
const base = `http://127.0.0.1:${port}`;
const headers = { 'X-Requested-With': 'trackferry', 'X-TrackFerry-Experience': '1' };
const password = 'listen-' + Math.random().toString(36).slice(2);
const failures = [];
const spec = { viewport: target.viewport, elements: {} };
const browser = await chromium.launch();
const session = async (context) => (await context.request.get(base + '/api/session', { headers })).json();

async function newSession(preset = 'night', local = true) {
  const context = await browser.newContext({
    viewport: target.viewport, deviceScaleFactor: target.scale, isMobile: true, hasTouch: true, reducedMotion: 'reduce',
    locale: 'zh-CN', timezoneId: 'Asia/Shanghai', serviceWorkers: 'block',
  });
  const login = await context.request.post(base + '/api/login', { headers, data: { password } });
  assert.equal(login.status(), 200);
  if (local) {
    const changed = await context.request.put(base + '/api/me/experience', { headers, data: { mode: 'local_player' } });
    assert.equal(changed.status(), 200);
  }
  assert.equal((await session(context)).experience.mode, local ? 'local_player' : 'home_control');
  await context.addInitScript(([id, tone, origin]) => {
    if (location.origin !== origin) return;
    localStorage.setItem('tf-theme-mode', tone);
    localStorage.setItem(`tf-theme-${tone}`, id);
    if (!localStorage.getItem('trackferry.play-output')) localStorage.setItem('trackferry.play-output', 'fixture-speaker');
    localStorage.setItem('trackferry.skip-xiaomi', '1');
  }, [preset, cases.themes[preset], base]);
  await context.clock.install({ time: new Date('2026-06-01T08:00:00+08:00') });
  await context.route('**/*', async (route) => {
    const url = new URL(route.request().url());
    if (url.origin !== base && !['data:', 'blob:'].includes(url.protocol)) {
      failures.push('外部请求');
      return route.abort();
    }
    const key = decodeURIComponent(url.pathname);
    if (key === '/api/session') {
      const response = await route.fetch();
      const identity = await response.json();
      return route.fulfill({ response, json: { ...identity, build: { version: '1.0.0', commit: 'demo' } } });
    }
    if (key === '/api/about/funding') return route.fulfill({ json: {
      raised: 10, backers: 1, goals: [{ title: '演示目标', at: 100 }],
      partners: [{ id: 1, name: '演示听众', amount: 1000 }],
    } });
    if (local && cases.denied.some((entry) => key === `/api/${entry}` || key.startsWith(`/api/${entry}/`))) {
      failures.push(key);
      return route.abort();
    }
    if (key === '/api/charts') return route.fulfill({ json: { platforms: [{ key: 'demo', name: '示例', charts: [{ platform: 'demo', key: 'first', title: '清晨' }] }] } });
    if (key.startsWith('/api/charts/')) return route.fulfill({ json: { charts: [] } });
    if (key.startsWith('/api/lists/chart:')) {
      await delay(180);
      const entries = Array.from({ length: 72 }, (_, index) => ({
        state: 'missing', title: `清晨 ${index + 1}`, artist: '演示', ref: `demo-${index}`,
      }));
      return route.fulfill({ json: { list: { name: '清晨', guid: 'chart:demo:first' }, entries,
        summary: { total: entries.length, missing: entries.length, library: 0, online: 0 } } });
    }
    if (key.startsWith('/api/library/online')) return route.fulfill({ json: { songs: [], items: [], sources: [] } });
    if (key === '/api/comments') return route.fulfill({ json: { on: false, items: [] } });
    if (key === '/api/versions') return route.fulfill({ json: { versions: [] } });
    return route.continue();
  });
  context.on('page', (page) => {
    page.on('pageerror', (error) => { failures.push(error.message); console.error(error.message); });
    page.on('response', (response) => {
      if ([401, 403, 500].includes(response.status())) failures.push(`${response.status()} ${new URL(response.url()).pathname}`);
    });
  });
  return context;
}

async function compare(page, image, name) {
  const file = path.join(dir, 'reference', name + '.png');
  if (write) return writeFile(file, image);
  const reference = await readFile(file);
  const ratio = await page.evaluate(async (images) => {
    const [first, second] = await Promise.all(images.map(async (base64) => {
      const image = new Image();
      image.src = `data:image/png;base64,${base64}`;
      await image.decode();
      const canvas = new OffscreenCanvas(image.width, image.height);
      const context = canvas.getContext('2d');
      context.drawImage(image, 0, 0);
      return context.getImageData(0, 0, image.width, image.height).data;
    }));
    if (first.length !== second.length) return 1;
    let count = 0;
    for (let index = 0; index < first.length; index += 4) {
      if ([0, 1, 2].some((channel) => Math.abs(first[index + channel] - second[index + channel]) > 12)) count++;
    }
    return count * 4 / first.length;
  }, [image.toString('base64'), reference.toString('base64')]);
  if (ratio > target.tolerance) failures.push(`${name} ${(ratio * 100).toFixed(2)}%`);
}

async function screens() {
  await mkdir(path.join(dir, 'reference'), { recursive: true });
  for (const preset of Object.keys(cases.themes)) {
    const context = await newSession(preset);
    for (const [name, config] of Object.entries(target.pages)) {
      if (name !== 'home' && !['night', 'mist'].includes(preset)) continue;
      const page = await context.newPage();
      await page.goto(`${base}/#/${name}`);
      await page.waitForSelector(config.ready, { timeout: 12000 });
      await page.evaluate(() => document.fonts.ready);
      await page.clock.runFor(1800);
      if (preset === 'night') {
        for (const tag of config.tags) {
          const rect = await page.locator(`[data-spec="${tag}"]`).evaluate((element) => {
            const { x, y, width, height } = element.getBoundingClientRect();
            const round = (number) => Math.round(number * 2) / 2;
            return { x: round(x), y: round(y), w: round(width), h: round(height) };
          });
          spec.elements[tag] = { page: name, ...rect };
        }
      }
      const image = await page.screenshot({ animations: 'disabled', mask: (config.mask ?? []).map((selector) => page.locator(selector)) });
      await compare(page, image, name + '-' + preset);
      await page.close();
    }
    await context.close();
  }
  if (write) await writeFile(path.join(dir, 'spec.json'), JSON.stringify(spec, null, 2) + '\n');
  else assert.deepEqual(spec, await load('spec.json'));
}

async function interactions() {
  const context = await newSession('mist');
  const page = await context.newPage();
  const preview = async (name, locator) => {
    if (process.env.TRACKFERRY_UI_PREVIEW)
      await locator.screenshot({ animations: 'disabled', path: path.join(process.env.TRACKFERRY_UI_PREVIEW, name + '.png') });
  };
  page.setDefaultTimeout(12000);
  const button = (name) => page.getByRole('button', { name, exact: true }).first();
  await page.goto(base + '/#/home');
  await page.waitForSelector('.listen-idle b');
  for (const route of cases.staleRoutes) {
    await page.evaluate((route) => { location.hash = '/' + route; }, route);
    await page.waitForFunction(() => location.hash === '#/home');
  }
  await button('最近播放').click();
  await page.locator('.listen-empty img').evaluate((image) => image.decode());
  await preview('empty', page.locator('.listen-sheet'));
  await button('关闭').click();
  await button('随机播放').click();
  await page.waitForFunction(() => [...document.querySelectorAll('audio')].some((audio) => !audio.paused && audio.currentTime > 0));
  await button('最近播放').click();
  await page.waitForSelector('[data-spec="listen.history.first"]');
  await preview('recent', page.locator('.listen-sheet'));
  await button('关闭').click();
  assert.equal(await page.getByRole('button', { name: /播放列表/ }).count(), 1);
  await button('睡眠定时').click();
  await button('30 分钟后暂停').click();
  await button('睡眠定时').click();
  await page.getByText('取消定时').click();
  await page.locator('.ctl-list').click();
  await page.waitForSelector('.q-now');
  await button('关闭').click();
  await page.locator('.ctl-main').click();
  const title = await page.locator('.words h1').innerText();
  await button('最近播放').click();
  await button('清空记录').click();
  await button('取消').click();
  await page.waitForSelector('[data-spec="listen.history.first"]');
  await button('清空记录').click();
  await button('确认清空').click();
  await page.waitForSelector('[data-spec="listen.history.empty"]');
  await button('关闭').click();
  await page.locator('.ctl-list').click();
  assert.equal(await page.locator('.q-now b').first().innerText(), title);
  await button('关闭').click();
  await page.reload();
  await page.waitForFunction((title) => document.querySelector('.words h1')?.innerText === title, title);
  await button('最近播放').click();
  await page.waitForSelector('[data-spec="listen.history.empty"]');
  await button('关闭').click();
  assert.equal(await page.evaluate(() => [...document.querySelectorAll('audio')].some((audio) => !audio.paused)), false);
  let returned = false;
  for (const name of ['library','search','charts','more','charts','home']) {
    await page.locator(`.dock a[href="#/${name}"]`).click();
    await page.waitForSelector(`.listen.at-${name}`);
    await page.clock.runFor(9000);
    if (name === 'charts') {
      await page.waitForSelector('.bd-row');
      await page.clock.runFor(500);
      if (returned) {
        await page.waitForFunction(() => scrollY > 100);
        assert.equal(await page.locator('.dock.folded').count(), 0, '恢复榜单位置不应触发底栏折叠');
      } else {
        returned = true;
        await page.waitForFunction(() => document.documentElement.scrollHeight > innerHeight + 500);
        await page.mouse.move(150, 380);
        await page.mouse.wheel(0, 450);
        await page.waitForSelector('.dock.folded');
        await page.locator('.dock .capsule a.on').tap();
        await page.waitForSelector('.dock:not(.folded)');
        assert.ok(await page.evaluate(() => scrollY > 100));
      }
    }
  }
  for (const [width, height] of cases.sizes) {
    await page.setViewportSize({ width, height });
    await page.clock.runFor(500);
    assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1), `页面溢出 ${width}`);
  }
  assert.equal(await page.evaluate(() => localStorage.getItem('trackferry.play-output')), 'fixture-speaker');
  await page.goto(base + '/#/library');
  await page.waitForSelector('.listen-library-title .chip');
  await page.locator('.listen-library-title .num').evaluate((node) => { node.textContent = '34,023'; });
  for (const width of [320, 360, 390, 412, 768, 915, 1280]) {
    await page.setViewportSize({ width, height: 800 });
    const title = await page.locator('.listen-library-title h1').boundingBox();
    const shuffle = await page.locator('.listen-library-title .chip').boundingBox();
    assert.ok(title.x + title.width <= shuffle.x && Math.abs(title.y + title.height / 2 - shuffle.y - shuffle.height / 2) <= 1, `随机播放位置 ${width}`);
    assert.ok(title.height < 60 && shuffle.x + shuffle.width < width, `曲库标题换行 ${width}`);
    assert.equal(await page.locator('.library-output').count(), 0);
  }
  await page.goto(base + '/#/more');
  await page.getByText('我的账号', { exact: true }).click();
  await page.waitForSelector('.listen-identity');
  for (const width of [1280, 360]) {
    await page.setViewportSize({ width, height: 800 });
    assert.ok(await page.locator('.listen-account').evaluate((node) =>
      node.scrollWidth <= node.clientWidth && !node.querySelector('.st-head') &&
      [...node.querySelectorAll('.listen-row')].every((row) => row.clientHeight < 90)));
    if (process.env.TRACKFERRY_UI_PREVIEW) await page.locator('.listen-sheet').screenshot({ path: path.join(process.env.TRACKFERRY_UI_PREVIEW, `account-${width}.png`) });
  }
  await page.getByRole('button', { name: /^设备名称/ }).click();
  await page.getByLabel('设备名称').fill('示例平板');
  await button('保存').click();
  await page.getByText('设备名称已保存').waitFor();
  await button('修改密码').click();
  await page.getByLabel('当前密码').waitFor();
  await button('取消').click();
  await page.locator('.listen-row[aria-expanded]').click();
  await page.locator('.kv-list-row').first().waitFor();
  await button('关闭').click();
  await page.getByText('播放设置', { exact: true }).click();
  await page.getByText('使用模式', { exact: true }).click();
  await button('取消').click();
  assert.equal(new URL(page.url()).hash, '#/more');
  await button('关闭').click();
  await page.getByText('关于', { exact: true }).click();
  for (const selector of ['.st-about', '.apps-dl', '.fund-door', '.st-sig']) await page.waitForSelector(selector);
  await page.locator('.fund-door').click();
  await page.locator('.pt-back').click();
  await page.waitForSelector('.st-about');
  await context.close();
  const full = await newSession('mist', false);
  const control = await full.newPage();
  await control.goto(base + '/#/account');
  await control.getByRole('button', { name: '展开家庭成员' }).click();
  await control.locator('#set-family .fam-summary').filter({ hasText: '成员播放权限' }).click();
  await control.getByText('添加成员', { exact: true }).waitFor();
  await control.getByRole('button', { name: '关闭', exact: true }).first().click();
  const mode = control.locator('#set-experience');
  for (const width of [320, 375, 412, 1280]) {
    await control.setViewportSize({ width, height: 850 });
    assert.ok(await mode.evaluate((row) => row.offsetHeight <= 56 && row.scrollWidth <= row.clientWidth), `模式入口过高 ${width}`);
    if (width === 375) await preview('mode', mode.locator('..'));
  }
  await mode.click();
  assert.equal(new URL(control.url()).hash, '#/account');
  await control.getByText('纯听模式', { exact: true }).click();
  await control.getByRole('button', { name: '保存', exact: true }).click();
  await control.waitForSelector('.listen.at-home', { timeout: 10000 });
  assert.equal((await session(full)).experience.mode, 'local_player');
  await full.close();
}

let child;
try {
  assert.ok(!await fetch(base).catch(() => null), '演示端口已被占用');
  child = spawn('go', ['run', './cmd/demo', 'preview'], {
    cwd: root, detached: true, stdio: ['ignore','ignore','inherit'],
    env: { ...process.env, TRACKFERRY_PREVIEW_OFFLINE:'1', TRACKFERRY_PREVIEW_PASSWORD:password, TRACKFERRY_PREVIEW_PORT:port },
  });
  for (let count = 0; ; count++) {
    if (await fetch(base + '/api/session').then((response) => response.ok).catch(() => false)) break;
    if (child.exitCode !== null || count > 240) throw new Error('演示服未启动');
    await delay(500);
  }
  if (process.argv[2] !== 'interactions') await screens();
  if (process.argv[2] !== 'shots') await interactions();
  assert.deepEqual(failures, []);
  console.log('纯听模式检查通过');
} finally {
  if (child?.pid) { try { process.kill(-child.pid, 'SIGTERM'); } catch {} }
  await browser.close();
}
