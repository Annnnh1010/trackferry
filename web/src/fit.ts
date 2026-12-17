import { useCallback, useEffect, useRef } from 'react';

/**
 * 一行放下：容器里的字放不下时，把容器字号从样式表给的大小往小调，最小到 shrink 倍；
 * 不省略、不换行。里面的字号用 em 跟着容器走。
 * 返回回调 ref：元素晚出现（比如等数据）也能挂上。
 */
export function useFit<T extends HTMLElement>(shrink = 0.72) {
  const stop = useRef<(() => void) | null>(null);
  const ref = useCallback((el: T | null) => {
    stop.current?.();
    stop.current = null;
    if (!el) return;
    let alive = true;
    let widths = '';
    const fit = () => {
      if (!alive) return;
      el.style.fontSize = '';
      const max = parseFloat(getComputedStyle(el).fontSize);
      const over = (size: number) => { el.style.fontSize = `${size}px`; return el.scrollWidth > el.clientWidth + 1; };
      if (el.scrollWidth > el.clientWidth + 1) {
        // 二分找放得下的最大字号，量十来次就够，不再一点点往下试。
        let lo = max * shrink, hi = max;
        if (!over(lo)) {
          for (let i = 0; i < 10 && hi - lo > 0.25; i++) { const mid = (lo + hi) / 2; if (over(mid)) hi = mid; else lo = mid; }
        }
        el.style.fontSize = `${lo}px`;
      }
      widths = `${el.clientWidth}/${el.parentElement?.clientWidth ?? 0}`;
    };
    fit();
    // 改字号本身也会让元素变高、触发观察；只在宽度真变了时重新量，免得来回量个没完。
    const ro = new ResizeObserver(() => { if (`${el.clientWidth}/${el.parentElement?.clientWidth ?? 0}` !== widths) fit(); });
    ro.observe(el);
    // 容器宽度跟着内容走时，自己不变大；看父元素才知道地方变宽了
    if (el.parentElement) ro.observe(el.parentElement);
    const mo = new MutationObserver(fit);
    mo.observe(el, { childList: true, subtree: true, characterData: true });
    void document.fonts?.ready.then(fit);
    stop.current = () => { alive = false; ro.disconnect(); mo.disconnect(); };
  }, [shrink]);
  useEffect(() => () => stop.current?.(), []);
  return ref;
}
