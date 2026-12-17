#!/usr/bin/env node
// 原生端写死的设计数值只许减、不许增。
//
//   node design/parity/literals.mjs           核对：哪个文件比基线多了写死的颜色或尺寸就报错
//   node design/parity/literals.mjs --write   把现在的数量记成新基线（数量变少后用它锁住成果）
//
// 写死指界面代码里直接出现 Color(0x…) 或 12.dp / 15.sp 这类数字。颜色、尺寸、字号应引用
// design/generate.py 从 design/tokens.json 生成的常量；令牌里没有的，先加进 tokens.json。
// 0.dp 不算；生成出来的令牌文件（首行带“自动生成”）不查。
import { readFile, writeFile, readdir } from 'node:fs/promises';
import { existsSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const HERE = path.dirname(fileURLToPath(import.meta.url));
const ROOT = path.resolve(HERE, '../..');
const BASE = path.join(HERE, 'literals-baseline.json');
const SCAN = ['android-native/app/src/main/java'];

const COLOR = /\bColor\(\s*0x[0-9A-Fa-f]{6,8}/g;
const DIM = /(?<![\w.])(?!0+(?:\.0+)?f?\.(?:dp|sp)\b)\d+(?:\.\d+)?f?\.(?:dp|sp)\b/g;

async function* walk(dir) {
  for (const e of await readdir(dir, { withFileTypes: true })) {
    const p = path.join(dir, e.name);
    if (e.isDirectory()) yield* walk(p);
    else if (e.name.endsWith('.kt')) yield p;
  }
}

async function count() {
  const out = {};
  for (const top of SCAN) {
    const abs = path.join(ROOT, top);
    if (!existsSync(abs)) continue;
    for await (const f of walk(abs)) {
      const src = await readFile(f, 'utf8');
      if (/自动生成/.test(src.split('\n', 1)[0])) continue;
      const code = src.replace(/\/\*[\s\S]*?\*\//g, '').replace(/\/\/.*$/gm, '');
      const color = (code.match(COLOR) ?? []).length;
      const dim = (code.match(DIM) ?? []).length;
      if (color || dim) out[path.relative(ROOT, f)] = { color, dim };
    }
  }
  return out;
}

const now = await count();
const total = (m) => Object.values(m).reduce((a, v) => ({ color: a.color + v.color, dim: a.dim + v.dim }), { color: 0, dim: 0 });

if (process.argv.includes('--write')) {
  const sorted = Object.fromEntries(Object.entries(now).sort(([a], [b]) => a.localeCompare(b)));
  await writeFile(BASE, JSON.stringify({ 说明: '原生端写死的颜色与尺寸数量基线，只许减不许增。由 literals.mjs --write 生成。', total: total(now), files: sorted }, null, 2) + '\n');
  const t = total(now);
  console.log(`✓ 基线已更新：写死颜色 ${t.color} 处，写死尺寸 ${t.dim} 处`);
  process.exit(0);
}

const base = existsSync(BASE) ? JSON.parse(await readFile(BASE, 'utf8')).files : {};
const worse = [];
for (const [f, v] of Object.entries(now)) {
  const b = base[f] ?? { color: 0, dim: 0 };
  if (v.color > b.color) worse.push(`${f}：写死颜色 ${b.color} → ${v.color}`);
  if (v.dim > b.dim) worse.push(`${f}：写死尺寸 ${b.dim} → ${v.dim}`);
}
const t = total(now), tb = total(base);
if (worse.length) {
  console.error(`✗ 原生端新增了写死的设计数值：\n  ${worse.join('\n  ')}`);
  console.error('  改用 design/tokens.json 生成的常量；令牌里没有的先加进 tokens.json 再运行 python3 design/generate.py');
  process.exit(1);
}
const better = t.color < tb.color || t.dim < tb.dim;
console.log(`✓ 写死颜色 ${t.color}（基线 ${tb.color}），写死尺寸 ${t.dim}（基线 ${tb.dim}）${better ? '。少了，运行 node design/parity/literals.mjs --write 锁住' : ''}`);
