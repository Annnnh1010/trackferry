import { useCallback, useEffect, useRef, useState, type ChangeEvent } from 'react';
import { api, ApiError, type ConfigImportReport, type LogEntry } from '../api';
import { Pick } from './Pick';
import { Segments } from './Segments';
import { Setting } from './Setting';
import { Sheet } from './Sheet';
import { useToast } from './Toast';
import './ops.css';

function LogsIcon() {
  return (
    <svg viewBox="0 0 24 24" width="22" height="22" fill="none" stroke="currentColor" strokeWidth="1.5" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
      <path d="M4 6h16M4 12h10M4 18h14" />
      <circle cx="19" cy="12" r="2" />
    </svg>
  );
}

function BackupIcon() {
  return (
    <svg viewBox="0 0 24 24" width="22" height="22" fill="none" stroke="currentColor" strokeWidth="1.5" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
      <path d="M12 3v11m0 0l-4-4m4 4l4-4" />
      <path d="M4 16v3a2 2 0 002 2h12a2 2 0 002-2v-3" />
    </svg>
  );
}

function fmtLogTime(iso: string) {
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) return iso.slice(11, 19);
  return d.toLocaleTimeString('zh-CN', { hour12: false });
}

/** 在 PWA standalone（含 iOS 主屏模式）下通过 fetch + Blob 安全下载，避免触发容器内跳转。 */
async function downloadJSON(url: string, fallbackName: string) {
  const res = await fetch(url, { credentials: 'same-origin' });
  if (!res.ok) {
    let msg = `下载失败（HTTP ${res.status}）`;
    try {
      const err = await res.json();
      if (err?.message) msg = err.message;
    } catch { /* ignore */ }
    throw new Error(msg);
  }
  const cd = res.headers.get('content-disposition') ?? '';
  const m = /filename="([^"]+)"/i.exec(cd);
  const name = m?.[1] || fallbackName;
  const blob = await res.blob();
  const objURL = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = objURL;
  a.download = name;
  a.rel = 'noopener';
  document.body.appendChild(a);
  a.click();
  a.remove();
  setTimeout(() => URL.revokeObjectURL(objURL), 10_000);
}

export function LogsCard() {
  const [open, setOpen] = useState(false);
  const [downloading, setDownloading] = useState(false);
  const [toast, say] = useToast();

  const downloadDiag = async () => {
    setDownloading(true);
    try {
      await downloadJSON('/api/diagnostics', 'trackferry-diagnostics.json');
      say({ tone: 'ok', text: '脱敏诊断包已开始下载' });
    } catch (e) {
      say({ tone: 'bad', text: (e as Error).message });
    } finally {
      setDownloading(false);
    }
  };

  return (
    <>
      <Setting
        id="logs"
        icon={<LogsIcon />}
        title="运行日志与诊断"
        says="实时查看脱敏日志，一键导出诊断包（不含凭据与 Subsonic 地址）"
        actions={
          <>
            <button type="button" className="btn" onClick={() => setOpen(true)}>查看日志</button>
            <button type="button" className="btn btn-quiet" disabled={downloading} onClick={() => void downloadDiag()}>
              {downloading ? '打包中…' : '诊断包'}
            </button>
          </>
        }
      />
      {open && (
        <LogsSheet
          onClose={() => setOpen(false)}
          onDownload={() => void downloadDiag()}
          downloading={downloading}
          onToast={say}
        />
      )}
      {toast}
    </>
  );
}

function LogsSheet({
  onClose,
  onDownload,
  downloading,
  onToast,
}: {
  onClose: () => void;
  onDownload: () => void;
  downloading: boolean;
  onToast: (t: { tone: 'ok' | 'bad'; text: string }) => void;
}) {
  const [entries, setEntries] = useState<LogEntry[]>([]);
  const [topics, setTopics] = useState<string[]>([]);
  const [level, setLevel] = useState('');
  const [topic, setTopic] = useState('');
  const [q, setQ] = useState('');
  const [paused, setPaused] = useState(false);
  const [loading, setLoading] = useState(false);
  const pausedRef = useRef(false);
  pausedRef.current = paused;

  const load = useCallback(async () => {
    setLoading(true);
    try {
      const r = await api.logs({ level, topic, q, limit: 250 });
      setEntries(r.entries ?? []);
      setTopics(r.topics ?? []);
    } catch {
      // 忽略网络瞬断
    } finally {
      setLoading(false);
    }
  }, [level, topic, q]);

  useEffect(() => {
    void load();
  }, [load]);

  useEffect(() => {
    if (level || topic || q) return;
    const es = new EventSource('/api/logs/stream');
    es.addEventListener('log', (ev) => {
      if (pausedRef.current) return;
      try {
        const entry = JSON.parse((ev as MessageEvent).data) as LogEntry;
        setEntries((prev) => [entry, ...prev].slice(0, 300));
        if (entry.topic) {
          setTopics((prev) => (prev.includes(entry.topic!) ? prev : [...prev, entry.topic!].sort()));
        }
      } catch {
        // 忽略非法帧
      }
    });
    const onVis = () => { if (!document.hidden && !pausedRef.current) void load(); };
    document.addEventListener('visibilitychange', onVis);
    return () => {
      document.removeEventListener('visibilitychange', onVis);
      es.close();
    };
  }, [level, topic, q, load]);

  const copyEntry = async (e: LogEntry) => {
    const attrs = e.attrs ? Object.entries(e.attrs).map(([k, v]) => `${k}=${v}`).join(' ') : '';
    const line = `${fmtLogTime(e.time)} [${e.level}] ${e.message}${attrs ? `  ${attrs}` : ''}`;
    try {
      await navigator.clipboard.writeText(line);
      onToast({ tone: 'ok', text: '已复制该条日志' });
    } catch {
      onToast({ tone: 'bad', text: '复制失败' });
    }
  };

  return (
    <Sheet title="运行日志" onClose={onClose} className="ops-sheet ops-sheet-logs">
      <div className="ops-sheet-body">
        <div className="ops-sheet-filters">
          <div className="ops-levels" role="group" aria-label="日志级别">
            {([['', '全部'], ['warn', '注意'], ['error', '错误'], ['debug', '调试']] as const).map(([v, label]) => (
              <button key={v || 'all'} type="button" className={level === v ? 'on' : ''} onClick={() => setLevel(v)}>
                {label}
              </button>
            ))}
          </div>
          <div className="ops-filter-row">
            <Pick
              label="按主题筛选"
              value={topic}
              choices={[{ value: '', label: '全部主题' }, ...topics.map((t) => ({ value: t, label: t }))]}
              onPick={setTopic}
            />
            <input
              type="search"
              placeholder="筛选关键字…"
              value={q}
              onChange={(e) => setQ(e.target.value)}
            />
          </div>
          <div className="ops-action-row">
            <button type="button" className="btn btn-small" onClick={() => setPaused((p) => !p)}>
              {paused ? '恢复跟随' : '暂停刷新'}
            </button>
            <button type="button" className="btn btn-small" onClick={() => void load()} disabled={loading}>
              刷新
            </button>
            <button type="button" className="btn btn-small btn-quiet ops-push-r" disabled={downloading} onClick={onDownload}>
              {downloading ? '打包中…' : '下载诊断包'}
            </button>
          </div>
        </div>

        <div className="ops-log-box" role="log" aria-live="polite">
          {entries.length === 0 ? (
            <div className="ops-log-empty">{loading ? '正在加载日志…' : '暂无符合条件的日志记录'}</div>
          ) : (
            entries.map((e) => (
              <div key={e.seq} className="ops-log-row" onClick={() => void copyEntry(e)} title="点击复制这一行">
                <span className="ops-log-time">{fmtLogTime(e.time)}</span>
                <span className={`ops-log-lv ${e.level}`}>{e.level}</span>
                <span className="ops-log-body">
                  {e.message}
                  {e.attrs && Object.keys(e.attrs).length > 0 && (
                    <span className="ops-log-attrs">
                      {Object.entries(e.attrs).map(([k, v]) => <span key={k}>{k}={v}</span>)}
                    </span>
                  )}
                </span>
              </div>
            ))
          )}
        </div>
        <small className="hint">点击任意一行可复制；日志和诊断包均自动剔除密码、令牌、Cookie、取流令牌及 Subsonic 地址与账号。</small>
      </div>
    </Sheet>
  );
}

export function BackupCard({ onChanged }: { onChanged?: () => Promise<void> }) {
  const [open, setOpen] = useState(false);
  const [toast, say] = useToast();

  return (
    <>
      <Setting
        id="backup"
        icon={<BackupIcon />}
        title="配置备份与恢复"
        says="自主选择导出范围（含可选凭据），跨机换路径恢复可预览差异与改写地址"
        actions={<button type="button" className="btn" onClick={() => setOpen(true)}>备份与恢复</button>}
      />
      {open && <BackupSheet onClose={() => setOpen(false)} onChanged={onChanged} onToast={say} />}
      {toast}
    </>
  );
}

function BackupSheet({
  onClose,
  onChanged,
  onToast,
}: {
  onClose: () => void;
  onChanged?: () => Promise<void>;
  onToast: (t: { tone: 'ok' | 'bad'; text: string }) => void;
}) {
  const [mode, setMode] = useState<'export' | 'import'>('export');
  const fileRef = useRef<HTMLInputElement>(null);
  const [incSettings, setIncSettings] = useState(true);
  const [incDevices, setIncDevices] = useState(true);
  const [incSubsonic, setIncSubsonic] = useState(true);
  const [incAlarms, setIncAlarms] = useState(true);
  const [incCreds, setIncCreds] = useState(false);

  const [payload, setPayload] = useState<unknown>(null);
  const [fileName, setFileName] = useState('');
  const [preview, setPreview] = useState<ConfigImportReport | null>(null);
  const [applied, setApplied] = useState<ConfigImportReport | null>(null);
  const [restoreCreds, setRestoreCreds] = useState(false);
  const [subURLMap, setSubURLMap] = useState<Record<string, string>>({});

  const [busy, setBusy] = useState(false);
  const [exporting, setExporting] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const exportBackup = async () => {
    setExporting(true);
    try {
      const sp = new URLSearchParams({
        settings: incSettings ? '1' : '0',
        devices: incDevices ? '1' : '0',
        subsonic: incSubsonic ? '1' : '0',
        alarms: incAlarms ? '1' : '0',
        credentials: incCreds ? '1' : '0',
      });
      await downloadJSON(`/api/config/export?${sp}`, 'trackferry-backup.json');
      onToast({ tone: 'ok', text: incCreds ? '已导出含凭据的配置备份，请妥善保管' : '配置备份已开始下载' });
    } catch (e) {
      onToast({ tone: 'bad', text: (e as Error).message });
    } finally {
      setExporting(false);
    }
  };

  const onFile = async (e: ChangeEvent<HTMLInputElement>) => {
    const file = e.target.files?.[0];
    e.target.value = '';
    if (!file) return;
    setError(null);
    setApplied(null);
    setPreview(null);
    setRestoreCreds(false);
    setSubURLMap({});
    if (file.size > 4 * 1024 * 1024) {
      setError('备份文件不能超过 4 MB');
      return;
    }
    setBusy(true);
    try {
      const text = await file.text();
      const parsed = JSON.parse(text);
      const rep = await api.importConfig(parsed, true);
      setPayload(parsed);
      setFileName(file.name);
      setPreview(rep);
    } catch (err) {
      setError(err instanceof ApiError ? err.message : '备份文件不是合法的 JSON');
    } finally {
      setBusy(false);
    }
  };

  const confirmImport = async () => {
    if (!payload) return;
    setBusy(true);
    setError(null);
    try {
      const rep = await api.importConfig(payload, false, {
        restore_credentials: restoreCreds,
        subsonic_url_map: subURLMap,
      });
      setApplied(rep);
      setPreview(null);
      setPayload(null);
      onToast({ tone: 'ok', text: rep.restart_recommended ? '配置已恢复，重启服务后全部生效' : '配置备份已恢复' });
      if (onChanged) await onChanged();
    } catch (err) {
      setError((err as ApiError).message);
    } finally {
      setBusy(false);
    }
  };

  const report = applied ?? preview;
  const subURLs = report?.subsonic_urls ?? [];

  return (
    <Sheet title="配置备份与恢复" onClose={onClose} className="ops-sheet ops-sheet-backup">
      <div className="ops-sheet-body">
        <div className="ops-sheet-tabs">
          <Segments
            label="导出或导入"
            value={mode}
            items={[
              { value: 'export', label: '导出备份' },
              { value: 'import', label: '导入恢复' },
            ]}
            onChange={setMode}
          />
        </div>

        {mode === 'export' ? (
          <div className="ops-export-opts">
            <div className="ops-opt-row">
              <span><b>应用设置</b><small>听歌识别、连续播放、在线源排序与音质</small></span>
              <label className="switch"><input type="checkbox" role="switch" checked={incSettings} onChange={(e) => setIncSettings(e.target.checked)} /><span /></label>
            </div>
            <div className="ops-opt-row">
              <span><b>音箱偏好</b><small>接入模式、压住小爱方式、无损转 MP3 与带屏封面</small></span>
              <label className="switch"><input type="checkbox" role="switch" checked={incDevices} onChange={(e) => setIncDevices(e.target.checked)} /><span /></label>
            </div>
            <div className="ops-opt-row">
              <span><b>Subsonic 偏好</b><small>音频缓存、兼容格式与角标</small></span>
              <label className="switch"><input type="checkbox" role="switch" checked={incSubsonic} onChange={(e) => setIncSubsonic(e.target.checked)} /><span /></label>
            </div>
            <div className="ops-opt-row">
              <span><b>音乐闹钟规则</b><small>时间、法定调休与音源（恢复后默认关闭）</small></span>
              <label className="switch"><input type="checkbox" role="switch" checked={incAlarms} onChange={(e) => setIncAlarms(e.target.checked)} /><span /></label>
            </div>
            <div className="ops-opt-row ops-opt-cred">
              <span><b>同时包含账号与服务器凭据</b><small>小米、Subsonic、飞牛、网易云等登录态（换机一键迁移）</small></span>
              <label className="switch"><input type="checkbox" role="switch" checked={incCreds} onChange={(e) => setIncCreds(e.target.checked)} /><span /></label>
            </div>
            {incCreds && (
              <p className="ops-report-warn">提示：已勾选凭据，导出的 JSON 将包含私有登录态，请妥善保存在本地，切勿发送给他人或上传到工单。</p>
            )}
            <button type="button" className="btn btn-primary btn-block" disabled={exporting} onClick={() => void exportBackup()}>
              {exporting ? '正在导出…' : '导出备份 JSON'}
            </button>
          </div>
        ) : (
          <div className="ops-import-pane">
            <div className="ops-backup-drop">
              <p>选择备份 JSON 后会先做整包预检；若一并恢复凭据且 Subsonic 内网地址变了，可在确认恢复前填写新地址。</p>
              <div className="ops-backup-acts">
                <input ref={fileRef} type="file" accept="application/json,.json" hidden onChange={(e) => void onFile(e)} />
                <button type="button" className="btn btn-small btn-primary" disabled={busy} onClick={() => fileRef.current?.click()}>
                  {busy ? '正在校验…' : '选择备份文件预检'}
                </button>
                {fileName && !applied && <small className="muted">{fileName}</small>}
              </div>
            </div>

            {error && <p className="field-error" role="alert">{error}</p>}

            {report && (
              <div className="ops-report">
                <h3>{applied ? '已完成恢复' : '导入预检结果（尚未写入）'}</h3>
                <div className="ops-report-grid">
                  <div className="ops-report-stat"><b>{report.applied_settings}</b><small>通用设置</small></div>
                  <div className="ops-report-stat"><b>{report.applied_devices.length}</b><small>匹配音箱</small></div>
                  <div className="ops-report-stat"><b>{report.applied_subsonic.length}</b><small>Subsonic</small></div>
                  <div className="ops-report-stat"><b>{report.imported_alarms.length}</b><small>闹钟</small></div>
                </div>

                {preview && report.has_credentials && (
                  <div className="ops-opt-row ops-opt-cred">
                    <span>
                      <b>同时恢复备份中的账号凭据</b>
                      <small>包含：{report.credential_items?.join('、')}</small>
                    </span>
                    <label className="switch">
                      <input type="checkbox" role="switch" checked={restoreCreds} onChange={(e) => setRestoreCreds(e.target.checked)} />
                      <span />
                    </label>
                  </div>
                )}

                {preview && restoreCreds && subURLs.length > 0 && (
                  <div className="ops-remap">
                    <b>Subsonic 换地址（可选）</b>
                    <div className="ops-sub-remap">
                      <small className="muted">Subsonic 内网 IP / 端口变化时可直接改写新地址（留空保持原地址）：</small>
                      {subURLs.map((sv) => (
                        <div key={sv.id} className="ops-sub-remap-row">
                          <span>{sv.name}</span>
                          <input
                            type="text"
                            placeholder={sv.url}
                            value={subURLMap[sv.id] ?? ''}
                            onChange={(e) => setSubURLMap((m) => ({ ...m, [sv.id]: e.target.value }))}
                          />
                        </div>
                      ))}
                    </div>
                  </div>
                )}

                {report.skipped_devices.length > 0 && (
                  <p className="ops-report-note">未在当前账号找到的音箱（将跳过）：{report.skipped_devices.join('、')}</p>
                )}
                {report.pending_subsonic.length > 0 && !restoreCreds && (
                  <p className="ops-report-warn">
                    当前环境尚未添加以下 Subsonic 服务器：{report.pending_subsonic.join('、')}。{report.has_credentials ? '可勾选上方「同时恢复账号凭据」一并迁入，或先手动添加。' : '请先在设置中添加凭据后再导入偏好。'}
                  </p>
                )}
                {applied?.restored_creds && applied.restored_creds.length > 0 && (
                  <p className="ops-report-warn">已写入凭据：{applied.restored_creds.join('、')}。请重启 TrackFerry 服务使新凭据生效。</p>
                )}
                {report.skipped_settings && report.skipped_settings.length > 0 && (
                  <p className="ops-report-note">
                    跳过 {report.skipped_settings.length} 项设置：它们跟原来那台机器绑定（音箱、磁盘位置、播放进度等），或取值不对，不随备份迁移。
                  </p>
                )}
                {report.skipped_alarms.length > 0 && (
                  <p className="ops-report-note">跳过的闹钟：{report.skipped_alarms.join('、')}</p>
                )}
                {report.imported_alarms.length > 0 && (
                  <p className="ops-report-note">恢复的闹钟默认处于关闭状态，请在「音箱 → 音乐闹钟」核对后开启。</p>
                )}
                {preview && !applied && (
                  <div className="ops-backup-acts">
                    <button type="button" className="btn btn-small btn-primary" disabled={busy} onClick={() => void confirmImport()}>
                      {busy ? '正在写入…' : '确认覆盖并恢复'}
                    </button>
                    <button type="button" className="btn btn-small btn-quiet" disabled={busy} onClick={() => { setPreview(null); setPayload(null); setFileName(''); }}>
                      取消
                    </button>
                  </div>
                )}
              </div>
            )}
          </div>
        )}
      </div>
    </Sheet>
  );
}
