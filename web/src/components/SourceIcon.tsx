import { useId, type ReactNode } from 'react';
import type { LayerName } from '../api';
import library from '../assets/brand/fish-mark.webp';
import feiniu from '../assets/sources/feiniu.jpg';
import kuwo from '../assets/sources/kuwo.jpg';
import kugou from '../assets/sources/kugou.jpg';
import migu from '../assets/sources/migu.jpg';
import netease from '../assets/sources/netease.jpg';
import qq from '../assets/sources/qq.jpg';
import qishui from '../assets/sources/qishui.jpg';
import bili from '../assets/sources/bili.jpg';
import ytm from '../assets/sources/ytm.jpg';
import deezer from '../assets/sources/deezer.jpg';
import qianqian from '../assets/sources/qianqian.jpg';
import xiaoai from '../assets/sources/xiaoai.jpg';
import navidrome from '../assets/servers/navidrome.svg';
import gonic from '../assets/servers/gonic.svg';
import airsonic from '../assets/servers/airsonic.svg';
import funkwhale from '../assets/servers/funkwhale.svg';
import subsonic from '../assets/servers/subsonic.png';
import jellyfin from '../assets/servers/jellyfin.svg';
import emby from '../assets/servers/emby.svg';
import { badgeOf, brandOf, resolveOrigin } from '../route';
import { useServersNamed } from '../servers-said';

const src: Record<string, string> = {
  library,
  feiniu,
  kuwo,
  kugou,
  migu,
  netease,
  qq,
  qishui,
  bili,
  ytm,
  deezer,
  qianqian,
  xiaomi: xiaoai,
};

type TileSpec = { from: string; to: string; glyph: ReactNode };

// 自有功能标识与矢量品牌色块。
const tiles: Record<string, TileSpec> = {
  server: {
    from: '#8fdcc0',
    to: '#2b7a66',
    glyph: <><rect x="5.5" y="6" width="13" height="5" rx="1.4" /><rect x="5.5" y="13" width="13" height="5" rx="1.4" /><g fill="#2b7a66"><circle cx="8.2" cy="8.5" r=".95" /><circle cx="8.2" cy="15.5" r=".95" /><path d="M11 8.9c.8-.9 1.6-.9 2.4 0s1.6.9 2.4 0v-.8c-.8.9-1.6.9-2.4 0s-1.6-.9-2.4 0zM11 15.9c.8-.9 1.6-.9 2.4 0s1.6.9 2.4 0v-.8c-.8.9-1.6.9-2.4 0s-1.6-.9-2.4 0z" /></g></>,
  },
  folder: {
    from: '#f7cf72',
    to: '#e08a3c',
    glyph: <path fillRule="evenodd" d="M5 8.2A1.7 1.7 0 0 1 6.7 6.5h3.1c.45 0 .88.18 1.2.5l1 1h5.3A1.7 1.7 0 0 1 19 9.7v6.6a1.7 1.7 0 0 1-1.7 1.7H6.7A1.7 1.7 0 0 1 5 16.3zm8.4 2.3v3.05a1.55 1.55 0 1 0 1.1 1.48V12.1l1.5.45v-1.1z" />,
  },
  apple: {
    from: '#fa586a',
    to: '#d82243',
    glyph: <path d="M16.6 5.7v8.75a2.35 2.35 0 1 1-1.5-2.2V8.6l-4.6 1.05v5.85a2.35 2.35 0 1 1-1.5-2.2V7.8c0-.54.37-1.01.9-1.13l5.7-1.3a.8.8 0 0 1 1 .3z" />,
  },
  xiami: {
    from: '#ff8f2b',
    to: '#e0580c',
    glyph: <path d="M14.4 5.7v8.2a2.85 2.85 0 1 1-1.7-2.61V7.3l2.9-.75v1.6l-1.2.31z" />,
  },
  // 洛雪自定义源：不是一家平台，是包在几平台上的一层，用一个双音符。
  lx: {
    from: '#9aa6ff',
    to: '#4a43c9',
    glyph: <path d="M16.6 5.6v8.1a2.35 2.35 0 1 1-1.5-2.2V8.4l-4.6 1.05v5.55a2.35 2.35 0 1 1-1.5-2.2V7.15c0-.53.36-.99.88-1.12l5.85-1.34a.78.78 0 0 1 .87.91z" />,
  },
};

const brandLogo: Record<string, string> = { navidrome, gonic, airsonic, 'airsonic-advanced': airsonic, funkwhale, subsonic, jellyfin, emby };
export const logoOf = (brand?: string) => brandLogo[brand?.toLowerCase() ?? ''] ?? subsonic;

/** 某台服务器的徽标：用户换过的角标图优先，否则是服务器软件的徽标。 */
export const serverMark = (source?: string, brand?: string) => (source && badgeOf(source)) || logoOf(brand ?? (source ? brandOf(source) : undefined));

/** 服务器软件徽标；给了 source 时先用用户换上的角标图。 */
export function ServerLogo({ brand, source }: { brand?: string; source?: string }) {
  useServersNamed();
  const custom = !!source && !!badgeOf(source);
  return <span className={`src-icon src-brand${custom ? ' src-custom' : ''}`} aria-hidden="true"><img src={serverMark(source, brand)} alt="" draggable={false} /></span>;
}

function TileSVG({ id, spec, className }: { id: string; spec: TileSpec; className: string }) {
  return (
    <svg className={className} viewBox="0 0 24 24" aria-hidden="true">
      <defs><linearGradient id={id} x1="0" y1="0" x2="0" y2="1"><stop offset="0" stopColor={spec.from} /><stop offset="1" stopColor={spec.to} /></linearGradient></defs>
      <rect width="24" height="24" fill={`url(#${id})`} />
      <g fill="#fff">{spec.glyph}</g>
    </svg>
  );
}

export type SourceIconName = LayerName | 'feiniu' | 'folder' | 'server' | string;

/**
 * 渲染音源或来源分类图标：
 * 当音源为 Subsonic 服务器且后端已提供标准来源分类标识（如 QQ 音乐、汽水音乐、网易云等）时，
 * 主体展示该来源分类图标，右下角叠加 Subsonic 服务器徽标角标。
 */
export function SourceIcon({ name, brand, origin, keyHint }: { name: SourceIconName; brand?: string; origin?: string; keyHint?: string }) {
  useServersNamed();
  const id = 'src' + useId().replace(/[^\w-]/g, '');
  const isSrv = name === 'server' || name.startsWith('subsonic-');
  const upstream = resolveOrigin(name, origin, keyHint);

  if (isSrv && upstream && (src[upstream] || tiles[upstream])) {
    const srvImg = serverMark(name.startsWith('subsonic-') ? name : undefined, brand);
    return (
      <span className="src-icon src-badged" aria-hidden="true">
        {src[upstream]
          ? <img className="src-main" src={src[upstream]} alt="" draggable={false} />
          : <TileSVG id={id} spec={tiles[upstream]} className="src-main src-own" />}
        <i className={`src-corner${badgeOf(name) ? ' src-custom' : ''}`}><img src={srvImg} alt="" draggable={false} /></i>
      </span>
    );
  }

  if (isSrv) return <ServerLogo brand={brand ?? brandOf(name)} source={name.startsWith('subsonic-') ? name : undefined} />;

  if (tiles[name]) {
    return <TileSVG id={id} spec={tiles[name]} className="src-icon src-own" />;
  }
  if (src[name]) {
    return <img className="src-icon" src={src[name]} alt="" draggable={false} />;
  }
  // navidrome、jellyfin、emby 这类曲库服务器直接用名字当品牌
  return <ServerLogo brand={brand ?? name} />;
}
