/** 安卓应用（WebView 套壳）里给 <html> 记上 flat：毛玻璃照网页一样留着，样式表据此把模糊半径放轻，
    水波折射也不开（见 src/stage/bend.ts）。 */
export const flat = typeof window !== 'undefined' && 'TrackFerryApp' in window;
if (flat) {
  document.documentElement.classList.add('flat');
  // 旧版安卓应用会往页面里塞一条把所有毛玻璃关掉的样式（id 为 tf-fast）：塞进来就拿掉，
  // 不用等用户更新 APK，体验就和网页一致。
  const drop = () => document.getElementById('tf-fast')?.remove();
  drop();
  // 它只加在 <head>（没有 head 时加在 <html>）下面，只看这两处，不跟着整页的改动跑。
  const watch = new MutationObserver(drop);
  watch.observe(document.documentElement, { childList: true });
  if (document.head) watch.observe(document.head, { childList: true });
}
