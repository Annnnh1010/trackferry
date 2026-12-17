import { createPortal } from 'react-dom';
import { dismissFerry, useFerry } from '../ferry';
import './ferry.css';

/** 非弹窗场景推送到其他设备时的底部轻浮标（贴合原厂位置，不遮挡顶部 Logo）。 */
export function FerryBar() {
  const f = useFerry();
  if (!f) return null;

  return createPortal(
    <button
      type="button"
      className={`ferry-toast ferry-${f.phase}`}
      onClick={dismissFerry}
      title="点一下收起"
      aria-live="polite"
    >
      {f.phase === 'done' ? (
        <svg className="ferry-check-ic" viewBox="0 0 20 20" width="16" height="16" fill="none" stroke="currentColor" strokeWidth="2.1" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
          <path d="M4.2 10.6l3.8 3.8 7.8-8.2" className="ferry-check" />
        </svg>
      ) : (
        <span className="ferry-dot" aria-hidden="true" />
      )}
      <span>{f.stage}</span>
    </button>,
    document.body,
  );
}
