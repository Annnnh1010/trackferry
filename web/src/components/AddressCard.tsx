import { useEffect, useState, type FormEvent } from 'react';
import { api, ApiError, type PublicURL, type PublicURLCheck } from '../api';
import { LinkIcon, Setting, type Light } from './Setting';

import { localURL as local, mobileAddressUI } from '../publicurl';

/**
 * 音箱从哪里取歌：TrackFerry 交给音箱的取歌链接都以这个地址开头。
 *
 * 浏览器是唯一确知"用户从哪个地址进来"的一方，所以首次打开时拿它填好；
 * 「保存并试一下」先存、读回确认存上了，再让 NAS 用这个地址回连自己的取歌路径（/stream/），
 * 能确认地址和前面的反向代理都把音频带到了，而不只是网页。
 */
export function AddressCard({ onLight }: { onLight?: (l: Light) => void }) {
  const [cur, setCur] = useState<PublicURL | null>(null);
  const [draft, setDraft] = useState('');
  const [busy, setBusy] = useState<'save' | 'check' | 'clear' | null>(null);
  const [check, setCheck] = useState<PublicURLCheck | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [kept, setKept] = useState(false); // saved just now, and read back the same
  const here = typeof window !== 'undefined' ? window.location.origin : '';
  const hereUsable = !!here && !local(here);
  const phone = mobileAddressUI();
  const readAddress = () => api.publicURL(phone);

  useEffect(() => {
    readAddress().then((r) => {
      setCur(r);
      setDraft(r.url || (!phone && hereUsable ? here : ''));
    }).catch((e) => setError((e as ApiError).message));
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  const light: Light = !cur ? 'off' : !cur.url ? 'warn' : check && !check.ok && check.url === cur.url ? 'warn' : 'ok';
  useEffect(() => { if (cur) onLight?.(light); }, [cur, light, onLight]);

  const test = async (u: string) => {
    setBusy('check');
    setError(null);
    try { setCheck(await api.checkPublicURL(u)); } catch (e) { setCheck(null); setError((e as ApiError).message); } finally { setBusy(null); }
  };
  /** Always saved first, then read back to be sure it is the one kept, then tried. */
  const save = async (u: string) => {
    setBusy('save');
    setError(null);
    setCheck(null);
    setKept(false);
    try {
      const r = await api.setPublicURL(u);
      const back = await readAddress();
      setCur(back);
      setDraft(back.url);
      if (back.from !== 'page' || back.url !== r.url) {
        setError(`没存上：服务器现在用的还是 ${back.url || '空的'}。再点一次保存，还不行就看看服务器日志。`);
        setBusy(null);
        return;
      }
      setKept(true);
      setBusy(null);
      await test(back.url);
    } catch (e) {
      setError(`没存上：${(e as ApiError).message}`);
      setBusy(null);
    }
  };
  const clear = async () => {
    setBusy('clear');
    setError(null);
    setCheck(null);
    try {
      const r = await api.clearPublicURL();
      setCur(r);
      setDraft(r.url || (!phone && hereUsable ? here : ''));
    } catch (e) {
      setError((e as ApiError).message);
    } finally {
      setBusy(null);
    }
  };
  const submit = (e: FormEvent) => { e.preventDefault(); if (local(draft) || !draft.trim() || busy) return; save(draft); };

  const saved = cur?.url ?? '';
  const dirty = !!draft.trim() && draft.trim().replace(/\/+$/, '') !== saved;
  const state = !cur ? undefined : !saved ? '还没设置' : cur.from === 'config' ? '安装时填的' : '已设置';
  const says = saved ? <span className="mono">{saved}</span> : '音箱靠这个地址拿音频。没设好时，音箱会答应了却一直不出声';

  return (
    <Setting id="address" icon={<LinkIcon />} title="音箱取歌地址" light={light} state={state} says={says} force={!!cur && !saved}>
      <form className="addr" onSubmit={submit}>
        <div className="addr-field">
          <input
            value={draft}
            onChange={(e) => { setDraft(e.target.value); setError(null); setCheck(null); setKept(false); }}
            placeholder="http://192.168.1.10:18561"
            spellCheck={false} autoCapitalize="off" autoComplete="off" inputMode="url"
            aria-label="音箱能打开的地址" aria-invalid={!!error || undefined}
          />
          <button className={`btn ${dirty || !saved ? 'btn-primary' : ''}`} disabled={!!busy || !draft.trim() || local(draft)}>
            {busy === 'save' ? <><span className="spinner spinner-tiny" />保存中</> : busy === 'check' ? <><span className="spinner spinner-tiny" />正在试</> : '保存并试一下'}
          </button>
        </div>

        {!saved && !dirty && draft.trim() && !busy && !error && <p className="addr-note muted">这是当前访问的地址，还没保存，点「保存并试一下」才生效。</p>}
        {(error || check || kept || (dirty && local(draft))) && (
          <div className={`addr-result ${error || (check && !check.ok) || local(draft) ? 'bad' : 'ok'}`} role="status">
            {error ? error
              : dirty && local(draft) ? '127.0.0.1 和 localhost 指的是音箱自己，要填这台 NAS 在局域网里的地址。'
              : <>{kept && <>已保存。</>}{check ? <Verdict c={check} /> : kept && busy === 'check' ? '正在试…' : null}</>}
          </div>
        )}

        {(hereUsable && here !== saved && here !== draft) || (cur?.from === 'page' && !!cur.config && cur.config !== saved) ? (
          <div className="addr-quick">
            {hereUsable && here !== saved && here !== draft && (
              <button type="button" className="addr-pill" onClick={() => { setDraft(here); setCheck(null); setError(null); }} disabled={!!busy}>
                填入当前访问地址<code>{here.replace(/^https?:\/\//, '')}</code>
              </button>
            )}
            {cur?.from === 'page' && cur.config && cur.config !== saved && (
              <button type="button" className="addr-pill addr-pill-quiet" onClick={clear} disabled={!!busy}>
                恢复成安装时的地址<code>{cur.config.replace(/^https?:\/\//, '')}</code>
              </button>
            )}
          </div>
        ) : null}
      </form>

      <div className="addr-cases">
        <div className="addr-case">
          <span className="addr-glyph" aria-hidden="true">
            <svg viewBox="0 0 24 24" width="18" height="18" fill="none" stroke="currentColor" strokeWidth="1.6" strokeLinecap="round" strokeLinejoin="round"><path d="M4 11.5 12 4.5l8 7M6 10v9.5h12V10M10 19.5v-5h4v5" /></svg>
          </span>
          <div>
            <b>音箱和 NAS 在同一个家</b>
            <p>填 NAS 的局域网地址和端口，例如 <code>192.168.1.10:18561</code>，后面不用加路径。</p>
          </div>
        </div>
        <div className="addr-case">
          <span className="addr-glyph" aria-hidden="true">
            <svg viewBox="0 0 24 24" width="18" height="18" fill="none" stroke="currentColor" strokeWidth="1.6" strokeLinecap="round" strokeLinejoin="round"><circle cx="12" cy="12" r="8.5" /><path d="M3.5 12h17M12 3.5c2.6 3 2.6 14 0 17M12 3.5c-2.6 3-2.6 14 0 17" /></svg>
          </span>
          <div>
            <b>音箱在别处</b>
            <p>填反向代理后的完整网址，例如 <code>https://music.example.com</code>。代理要连 <code>/stream/</code> 一起转，只转网页的话音箱连得上却没声音。</p>
          </div>
        </div>
      </div>
    </Setting>
  );
}

/** What 「试一下」 found, in words that say what to do next. */
function Verdict({ c }: { c: PublicURLCheck }) {
  if (c.ok) return <>通了：用这个地址能拿到这台 TrackFerry 的音频（{c.ms} 毫秒）。</>;
  if (c.why === 'status') return <>网页那边有应答，但取歌路径 <code>/stream/</code> 返回 {c.status}。多半是反向代理只转了网页，把 <code>/stream/</code> 也转过来。</>;
  if (c.why === 'other') return <>这个地址有东西应答，但不是这台 TrackFerry。看看 IP 和端口是不是填成了别的服务。</>;
  return <>NAS 连不上这个地址，检查 IP 和端口。公网地址可能只是路由器不支持内网回环。</>;
}
