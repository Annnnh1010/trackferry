import { useState } from 'react';
import { art, coverURL, findCoverURL } from '../stage/art';

/** Addresses that had no picture: not asked again while the page is open. */
const none = new Set<string>();

export function Cover({ cover, title, artist, size = 160, className = '', eager = false, lookup = true }: {
  cover?: string; title: string; artist?: string; size?: 160 | 600 | 1024; className?: string; eager?: boolean; lookup?: boolean;
}) {
  const [bad, setBad] = useState<string[]>([]);
  // Its own cover, else what the server already knows for the same song, else the drawn one.
  const url = [coverURL(cover, size), lookup && findCoverURL({ title, artist }, size, true)].find((u) => u && !bad.includes(u) && !none.has(u));
  return <img className={`cover ${className}`} src={url || art(title, artist)} alt="" loading={eager ? 'eager' : 'lazy'} decoding="async" onError={() => { if (url) { if (url.startsWith('/api/cover/find')) none.add(url); setBad((b) => [...b, url]); } }} draggable={false} />;
}
