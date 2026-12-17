import { Fragment } from 'react';
import { singers } from '../copy';

/** A credit with each singer on their own: a duet is two people, each a link of their own.
    besides: whose page this is (an album's artist, the artist). They go without saying, and
    whoever sings with them reads "和 费玉清"; a song only they sing says nothing more. */
export function Singers({ name, besides, to, go, className }: { name?: string; besides?: string; to?: (artist: string) => string; go: (artist: string) => void; className?: string }) {
  const credited = singers(name);
  const own = singers(besides).map((x) => x.toLowerCase());
  const all = credited.filter((a) => !own.includes(a.toLowerCase()));
  const along = all.length < credited.length;
  if (!credited.length) return besides ? null : <span className={className}>没有歌手信息</span>;
  if (!all.length) return null;
  return (
    <span className={className}>
      {along && <span className="who-and">和 </span>}
      {all.map((a, i) => <Fragment key={a}>{i > 0 && <span className="who-and" aria-hidden="true"> / </span>}<a href={to?.(a) ?? '#'} onClick={(e) => { e.preventDefault(); e.stopPropagation(); go(a); }}>{a}</a></Fragment>)}
    </span>
  );
}
