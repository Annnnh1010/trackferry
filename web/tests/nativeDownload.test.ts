import { test } from 'node:test';
import assert from 'node:assert/strict';
import { checkPackage, packageName } from '../src/nativeDownload.ts';

const apk = (n: number) => { const b = new Uint8Array(n); b.set([0x50, 0x4b, 0x03, 0x04]); return b; };
const html = new TextEncoder().encode('<!doctype html><html><head><title>TrackFerry</title></head></html>');

test('网页冒充的安装包会被认出来', async () => {
  assert.match(await checkPackage(html, 'apk', { size: html.byteLength }), /不是安装包/);
  assert.match(await checkPackage(html, 'exe', {}), /不是安装包/);
});

test('大小或校验不对都不放行，对的放行', async () => {
  assert.match(await checkPackage(apk(10), 'apk', { size: 12 }), /不完整/);
  assert.equal(await checkPackage(apk(12), 'apk', { size: 12 }), '');
  const exe = new Uint8Array([0x4d, 0x5a, 1, 2]);
  assert.equal(await checkPackage(exe, 'exe', { size: 4, sha256: 'AB' }, async () => 'ab'), '');
  assert.match(await checkPackage(exe, 'exe', { sha256: 'ab' }, async () => 'cd'), /校验不一致/);
});

test('文件名取自响应头，异常时用兜底名', () => {
  assert.equal(packageName('attachment; filename="trackferry-android-1.21.0.apk"', 'x.apk'), 'trackferry-android-1.21.0.apk');
  assert.equal(packageName(null, 'x.apk'), 'x.apk');
  assert.equal(packageName('attachment; filename="../evil name.apk"', 'x.apk'), 'x.apk');
});
