import { api } from './api';

/** 本机地址填给音箱，音箱会去连它自己。 */
export const localURL = (u: string) => /^\s*(https?:\/\/)?(localhost|127\.\d+\.\d+\.\d+|\[::1\])(:|\/|\s*$)/i.test(u);
export const mobileAddressUI = () => typeof matchMedia === 'function' && matchMedia('(max-width: 760px), (pointer: coarse)').matches;

/**
 * 音箱取歌地址还没有时，用浏览器此刻的访问地址填上。
 * compose 里已经没有 TRACKFERRY_URL，全新部署全靠这一步；登录后跑一次，已有地址就什么都不动。
 * 本机地址（localhost、127.x）不填：音箱会去连它自己。
 */
export async function seedPublicURL(): Promise<void> {
  if (mobileAddressUI()) return; // the phone's access route may be a relay, unrelated to the speaker LAN
  const here = window.location.origin;
  if (!here || localURL(here)) return;
  try {
    const cur = await api.publicURL();
    if (!cur.url) await api.setPublicURL(here);
  } catch { /* 设置页里还能手动填 */ }
}
