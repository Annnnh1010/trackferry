import { useEffect, useState } from 'react';
import { api, type Funding } from '../api';

/**
 * The tip numbers and the list, read again whenever the page comes back into view and once a
 * minute while it is shown: a PWA kept in the background would otherwise show the numbers from
 * when it was opened, for days. A read that fails keeps what is shown.
 */
export function useFunding(refreshOnMount = false) {
  const [f, setF] = useState<Funding | null>(null);
  const [failed, setFailed] = useState(false);
  useEffect(() => {
    let live = true, last = '';
    const read = (refresh = false) => api.funding(refresh).then((next) => {
      const key = JSON.stringify(next);
      if (!live || key === last) return; // unchanged: nothing redraws, no count runs again
      last = key;
      setF(next);
      setFailed(false);
    }, () => { if (live && !last) setFailed(true); });
    const back = () => { if (!document.hidden) void read(refreshOnMount); };
    const tick = () => { if (!document.hidden) void read(false); };
    void read(refreshOnMount);
    const timer = setInterval(tick, 60_000);
    document.addEventListener('visibilitychange', back);
    addEventListener('pageshow', back);
    return () => {
      live = false;
      clearInterval(timer);
      document.removeEventListener('visibilitychange', back);
      removeEventListener('pageshow', back);
    };
  }, [refreshOnMount]);
  return { f, failed };
}
