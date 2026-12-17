import { useEffect, useRef, useState, useSyncExternalStore } from 'react';
import { api } from '../api';
import { Cover } from './Cover';

type Props = { id: string; title: string; cover?: string; className?: string; size?: 160 | 600 };

// 哪些列表有自定义封面：整页只问一次，有的才去取图，其余直接用默认封面，不会一张张试。
let ids: Set<string> | null = null;
let asking: Promise<void> | null = null;
const seen = new Set<() => void>();
const tell = () => seen.forEach((f) => f());
function ask() {
  asking ??= api.listCovers().then((r) => { ids = new Set(r.ids); }, () => { ids = new Set(); }).finally(() => { asking = null; tell(); });
}
const subscribe = (f: () => void) => { seen.add(f); return () => { seen.delete(f); }; };
function useCustom(id: string): boolean | null {
  const now = useSyncExternalStore(subscribe, () => ids);
  useEffect(() => { if (!ids) ask(); }, []);
  return now ? now.has(id) : null;
}
function mark(id: string, on: boolean) {
  ids = new Set(ids ?? []);
  if (on) ids.add(id); else ids.delete(id);
  tell();
}

function Picture({ id, title, cover, className = '', size = 160, version = 0, eager = false }: Props & { version?: number; eager?: boolean }) {
  const custom = useCustom(id);
  const src = `/api/lists/${encodeURIComponent(id)}/cover?v=${version}`;
  const [broken, setBroken] = useState('');
  if (!custom || broken === src) return <Cover cover={cover} title={title} className={className} size={size} />;
  return <img className={`cover ${className}`} src={src} alt="" draggable={false} loading={eager ? 'eager' : 'lazy'} decoding="async" onError={() => setBroken(src)} />;
}

export function ListCover(props: Props) {
  return <Picture {...props} />;
}

export function EditableListCover(props: Props) {
  const file = useRef<HTMLInputElement>(null);
  const custom = useCustom(props.id);
  const [version, setVersion] = useState(0);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const save = async (picture?: File) => {
    if (busy) return;
    if (picture && picture.size > 4 * 1024 * 1024) {
      setError('封面不能超过 4 MB');
      return;
    }
    setBusy(true);
    setError('');
    try {
      await api.listCover(props.id, picture);
      mark(props.id, !!picture);
      setVersion(Date.now());
    } catch (e) {
      setError((e as Error).message);
    } finally {
      setBusy(false);
    }
  };
  return (
    <section className="list-art" aria-label={`${props.title}封面`} aria-busy={busy}>
      <Picture {...props} size={600} version={version} eager />
      <input ref={file} type="file" hidden accept="image/jpeg,image/png,image/webp,image/gif" onChange={(e) => {
        const picture = e.currentTarget.files?.[0];
        e.currentTarget.value = '';
        if (picture) void save(picture);
      }} />
      <div className="list-art-actions">
        <button type="button" className="btn btn-quiet btn-small" disabled={busy || custom === null} onClick={() => file.current?.click()}>{busy ? '正在保存' : custom ? '更换封面' : '自定义封面'}</button>
        {custom && <button type="button" className="link" disabled={busy} onClick={() => void save()}>恢复默认</button>}
      </div>
      {error && <p className="field-error" role="alert">{error}</p>}
    </section>
  );
}
