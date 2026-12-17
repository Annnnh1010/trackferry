import { useEffect, useId, useState } from 'react';
import type { Partner } from '../api';

/** A colour of its own for each person, the same every time. */
export const hueOf = (id: number) => Math.round((id * 137.508) % 360);

/**
 * Someone with no picture, or whose picture did not load: a dark helmet with a lit visor, in
 * a colour of their own. Whether a picture is sent at all is the service's call.
 */
function Faceless({ seed, className }: { seed: number; className?: string }) {
  const id = useId().replace(/\W/g, '');
  const h = hueOf(seed);
  return (
    <svg className={className} data-faceless viewBox="0 0 64 64" aria-hidden="true">
      <defs>
        <radialGradient id={`${id}b`} cx=".28" cy=".16" r="1.05"><stop offset="0" stopColor={`hsl(${h} 58% 34%)`} /><stop offset=".62" stopColor={`hsl(${h} 50% 11%)`} /><stop offset="1" stopColor="#04070a" /></radialGradient>
        <linearGradient id={`${id}s`} x1="0" y1="0" x2="0" y2="1"><stop offset="0" stopColor="#1a252b" /><stop offset="1" stopColor="#070b0e" /></linearGradient>
        <linearGradient id={`${id}v`} x1="0" x2="1"><stop offset="0" stopColor={`hsl(${h} 95% 66%)`} stopOpacity=".15" /><stop offset=".5" stopColor={`hsl(${h} 100% 82%)`} /><stop offset="1" stopColor={`hsl(${h} 95% 66%)`} stopOpacity=".15" /></linearGradient>
        <filter id={`${id}g`} x="-50%" y="-200%" width="200%" height="500%"><feGaussianBlur stdDeviation="2.2" /></filter>
      </defs>
      <rect width="64" height="64" fill={`url(#${id}b)`} />
      <path d="M5 64c2.4-11.6 12-17.6 27-17.6S56.6 52.4 59 64z" fill={`url(#${id}s)`} stroke={`hsl(${h} 80% 70%)`} strokeOpacity=".28" strokeWidth=".8" />
      <path d="M32 10.5c-9.6 0-16 6.8-16 16.2 0 7.6 3.4 12.8 7.8 15.6h16.4c4.4-2.8 7.8-8 7.8-15.6 0-9.4-6.4-16.2-16-16.2z" fill={`url(#${id}s)`} stroke={`hsl(${h} 80% 72%)`} strokeOpacity=".4" strokeWidth=".8" />
      <path d="M21.5 17.5c2.6-3 6.2-4.4 10.5-4.4" fill="none" stroke="#fff" strokeOpacity=".22" strokeWidth="1.4" strokeLinecap="round" />
      <rect x="18.5" y="24.5" width="27" height="6" rx="3" fill={`hsl(${h} 100% 70%)`} opacity=".75" filter={`url(#${id}g)`} />
      <rect x="18.5" y="25" width="27" height="5" rx="2.5" fill={`url(#${id}v)`} />
      <rect x="22" y="26.2" width="8" height="1.2" rx=".6" fill="#fff" opacity=".85" />
    </svg>
  );
}

/** 这次打开页面里已经加载好的头像：再出现时直接显示，不再闪占位图。 */
const ready = new Set<string>();

/**
 * A partner's picture as the service sends it. 没加载好之前先显示占位头像，图在后台加载，
 * 加载好了再淡入换上；一时取不到的过一会儿再试几次（服务端正在后台把头像取下来存盘）。
 * 头像文件名带着图的指纹，浏览器长期缓存，下次打开直接从缓存拿。
 */
export function PartnerFace({ p, size, className = 'pf-face' }: { p: Partner; size: number; className?: string }) {
  const src = p.avatar ? `/api/about/partners/avatar/${encodeURIComponent(p.avatar)}` : '';
  const [shown, setShown] = useState(() => !!src && ready.has(src));
  useEffect(() => {
    if (!src || ready.has(src)) { setShown(!!src); return; }
    setShown(false);
    let live = true, tries = 0, timer = 0;
    const load = () => {
      const img = new Image();
      img.decoding = 'async';
      img.onload = () => { ready.add(src); if (live) setShown(true); };
      img.onerror = () => { if (live && ++tries < 4) timer = window.setTimeout(load, 8000 * tries); };
      img.src = src;
    };
    load();
    return () => { live = false; clearTimeout(timer); };
  }, [src]);
  if (!src || !shown) return <Faceless seed={p.id} className={className} />;
  return <img className={`${className} pf-in`} src={src} alt="" width={size} height={size} decoding="async" />;
}
