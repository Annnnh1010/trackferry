// 网页里下载安卓 / Windows 原生端安装包。
//
// 不直接给一个 <a href download>：小米、vivo 等手机浏览器会拦下 .apk 链接，换成自己的下载器
// （甚至走云端加速）重新请求一遍。那次请求不带网页的登录状态，存下来的是一张 1KB 多的网页，
// 装的时候就报「解析失败」「与设备不兼容」。所以先在页面里带着登录状态把整个文件取回来，
// 核对大小、文件头（有条件时再核对 SHA256），再把内存里的文件交给浏览器保存——浏览器拿不到
// 可以重新请求的地址，也就没法掉包。

export type PackageKind = 'apk' | 'exe';
export type ExpectedPackage = { size?: number; sha256?: string };

const magic: Record<PackageKind, number[]> = {
  apk: [0x50, 0x4b, 0x03, 0x04], // ZIP
  exe: [0x4d, 0x5a], // MZ
};

/** 从 Content-Disposition 里取文件名；取不到或带奇怪字符时用 fallback。 */
export function packageName(disposition: string | null, fallback: string): string {
  const m = /filename\*?=(?:UTF-8'')?"?([^";]+)"?/i.exec(disposition ?? '');
  let name = '';
  try { name = m ? decodeURIComponent(m[1]).trim() : ''; } catch { name = ''; }
  return /^[\w.-]+$/.test(name) ? name : fallback;
}

/** 返回空字符串表示没问题，否则是给用户看的原因。 */
export async function checkPackage(
  bytes: Uint8Array,
  kind: PackageKind,
  expected: ExpectedPackage,
  digest?: (b: Uint8Array) => Promise<string>,
): Promise<string> {
  const head = magic[kind];
  if (bytes.byteLength < head.length || head.some((b, i) => bytes[i] !== b)) {
    return '下载到的不是安装包，可能被网络或浏览器换成了网页，请重试';
  }
  if (expected.size && bytes.byteLength !== expected.size) {
    return `下载到的文件不完整（${bytes.byteLength} / ${expected.size} 字节），请重试`;
  }
  if (expected.sha256 && digest && (await digest(bytes)) !== expected.sha256.toLowerCase()) {
    return '安装包校验不一致，请重试';
  }
  return '';
}

async function sha256Hex(bytes: Uint8Array): Promise<string> {
  const sum = await crypto.subtle.digest('SHA-256', bytes as BufferSource);
  return [...new Uint8Array(sum)].map((b) => b.toString(16).padStart(2, '0')).join('');
}

/** 带登录状态取回安装包并校验；onProgress 收到 0~1。 */
export async function fetchPackage(
  url: string,
  kind: PackageKind,
  expected: ExpectedPackage,
  onProgress: (ratio: number) => void,
  signal?: AbortSignal,
): Promise<{ blob: Blob; name: string }> {
  const res = await fetch(url, { credentials: 'same-origin', cache: 'no-store', signal });
  if (res.status === 401) throw new Error('登录已失效，刷新页面登录后再下载');
  if (!res.ok) throw new Error(`下载失败：HTTP ${res.status}`);
  const total = expected.size || Number(res.headers.get('Content-Length')) || 0;
  let bytes: Uint8Array;
  const reader = res.body?.getReader();
  if (reader) {
    const chunks: Uint8Array[] = [];
    let done = 0;
    for (;;) {
      const { done: end, value } = await reader.read();
      if (end) break;
      chunks.push(value);
      done += value.byteLength;
      if (total) onProgress(Math.min(1, done / total));
    }
    bytes = new Uint8Array(done);
    let at = 0;
    for (const c of chunks) { bytes.set(c, at); at += c.byteLength; }
  } else {
    bytes = new Uint8Array(await res.arrayBuffer());
  }
  // crypto.subtle 只在 HTTPS 或局域网主机名下可用，公网 HTTP 时退回只核对大小和文件头
  const problem = await checkPackage(bytes, kind, expected, globalThis.crypto?.subtle ? sha256Hex : undefined);
  if (problem) throw new Error(problem);
  const type = kind === 'apk' ? 'application/vnd.android.package-archive' : 'application/octet-stream';
  const fallback = kind === 'apk' ? 'trackferry-android.apk' : 'trackferry-windows-setup.exe';
  return { blob: new Blob([bytes as BlobPart], { type }), name: packageName(res.headers.get('Content-Disposition'), fallback) };
}

/** 把内存里的文件交给浏览器保存。 */
export function saveBlob(url: string, name: string) {
  const a = document.createElement('a');
  a.href = url;
  a.download = name;
  a.rel = 'noopener';
  document.body.appendChild(a);
  a.click();
  a.remove();
}
