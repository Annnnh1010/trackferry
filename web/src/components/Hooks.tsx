import { useCallback, useEffect, useId, useRef, useState, type FormEvent } from 'react';
import { api, ApiError, type Hook, type HookConfig, type HookEvent, type HookProvider, type HookResult, type HookTemplateFields } from '../api';
import dingtalk from '../assets/hooks/dingtalk.png';
import feishu from '../assets/hooks/feishu.jpg';
import wecom from '../assets/hooks/wecom.png';
import slack from '../assets/hooks/slack.png';
import discord from '../assets/hooks/discord.png';
import telegram from '../assets/hooks/telegram.svg';
import { PushIcon, Setting, type Light } from './Setting';

const words: Record<HookEvent | 'test', string> = {
  'song.started': '音箱开始播放',
  'song.finished': '音箱播放完毕',
  'song.failed': '音箱播放失败',
  'song.played': '发出播放请求',
  'song.missing': '歌曲未找到',
  command: '音箱听到口令',
  'list.synced': '歌单刷新成功',
  'list.sync_failed': '歌单刷新失败',
  test: '测试消息',
};

const eventGroups: { name: string; items: HookEvent[] }[] = [
  { name: '播放', items: ['song.started', 'song.finished', 'song.failed', 'song.missing'] },
  { name: '网易云歌单', items: ['list.synced', 'list.sync_failed'] },
  { name: '音箱', items: ['command'] },
];

const variableNames: Record<string, string> = {
  title: '歌名', artist: '歌手', album: '专辑', device: '音箱', list: '歌单', source: '来源',
  said: '识别原话', reason: '原因', decision: '处理结果', total: '总曲数', library: '曲库曲数',
  online: '在线曲数', missing: '缺歌数', event: '事件名', at: '时间',
  message: '通知文字', data: '完整事件数据', from: '来源类型', intent: '识别意图', note: '备注', id: '歌单 ID',
};

const jsonExample = '{\n  "title": "{{event}}",\n  "content": "{{message}}",\n  "timestamp": "{{at}}",\n  "payload": "{{data}}"\n}';
const isTest = (result: HookResult) => result.event === 'test' || result.sample === true;

const presets: Record<HookProvider, { name: string; logo?: string; host: string; help: string; signed?: boolean }> = {
  dingtalk: { name: '钉钉', logo: dingtalk, host: 'oapi.dingtalk.com', signed: true, help: '复制已有自定义群机器人的 Webhook。机器人开启加签或关键词时，填写下面对应的值。' },
  feishu: { name: '飞书', logo: feishu, host: 'open.feishu.cn', signed: true, help: '在群设置 → 群机器人 → 添加机器人 → 自定义机器人中复制 Webhook。开启签名或关键词时，填写下面对应的值。' },
  wecom: { name: '企业微信', logo: wecom, host: 'qyapi.weixin.qq.com', help: '在企业微信群设置的「消息推送」或「群机器人」中复制 Webhook。' },
  telegram: { name: 'Telegram', logo: telegram, host: 'api.telegram.org', help: '用 BotFather 创建机器人，并将它加入接收消息的群组或频道。私聊需要先向机器人发送一条消息。' },
  slack: { name: 'Slack', logo: slack, host: 'hooks.slack.com', help: '在 Slack 应用的 Incoming Webhooks 中添加目标频道，再复制该频道的 Webhook。' },
  discord: { name: 'Discord', logo: discord, host: 'discord.com', help: '在频道设置 → 整合 → Webhook 中创建 Webhook，再复制地址。' },
  generic: { name: '通用 Webhook', host: '自定义地址', help: '给 Home Assistant、n8n 或自己的服务发送带 TrackFerry 签名的 JSON。' },
};
const providers = Object.keys(presets) as HookProvider[];

function resultText(result: HookResult, provider: HookProvider) {
  if (!result.ok) return result.error ?? '发送失败';
  return provider === 'generic' ? `接收端返回 HTTP ${result.status}` : `${presets[provider].name} 已接收`;
}

function message(error: unknown) {
  return error instanceof ApiError ? error.message : '操作失败，请再试一次';
}

export function HooksCard({ onLight }: { onLight: (l: Light) => void }) {
  const [data, setData] = useState<Awaited<ReturnType<typeof api.hooks>> | null>(null);
  const [error, setError] = useState('');
  const [adding, setAdding] = useState<HookProvider | null>(null);
  const requestID = useRef(0);
  const load = useCallback(async () => {
    const id = ++requestID.current;
    try {
      const next = await api.hooks();
      if (id === requestID.current) {
        setData(next);
        setError('');
      }
    } catch (error) {
      if (id === requestID.current) setError(message(error));
    }
  }, []);
  useEffect(() => {
    void load();
    const timer = setInterval(() => { if (!document.hidden) void load(); }, 15000);
    return () => { clearInterval(timer); requestID.current++; };
  }, [load]);
  const hooks = data?.hooks ?? [];
  const history = data?.results ?? [];
  const active = hooks.filter((hook) => hook.on);
  const failing = active.filter((hook) => (data?.last?.[hook.id] ?? history.find((result) => result.hook === hook.id && isTest(result)))?.ok === false).length;
  const light: Light = failing ? 'warn' : active.length ? 'ok' : 'off';
  useEffect(() => { onLight(light); }, [light, onLight]);

  return (
    <Setting id="hooks" icon={<PushIcon />} title="事件推送" light={light}
      says="订阅播放、音箱和歌单事件，发送到群聊或自动化服务"
      state={data && (hooks.length === 0 ? '未设置' : failing ? `${failing} 个目标发送失败` : `${active.length} 个目标已启用`) || undefined}>
      {!data && !error && <p className="hook-muted" role="status">正在读取推送设置…</p>}
      {hooks.length > 0 && <div className="hook-targets">
        {hooks.map((hook) => <HookRow key={hook.id} hook={hook} events={data?.events ?? []} fields={data?.fields}
          jsonFields={data?.json_fields} jsonLimit={data?.json_template_bytes}
          history={history.filter((result) => result.hook === hook.id)} last={data?.last?.[hook.id]} onChange={load} />)}
      </div>}
      {adding && data ? (
        <HookForm events={data.events} fields={data.fields} jsonFields={data.json_fields} jsonLimit={data.json_template_bytes}
          initial={adding} onDone={async () => { setAdding(null); await load(); }} onCancel={() => setAdding(null)} />
      ) : data && hooks.length === 0 ? (
        <div className="hook-empty">
          <p>选择推送目标</p>
          <div className="hook-presets">
            {providers.map((provider) => <button type="button" key={provider} className="hook-preset" onClick={() => setAdding(provider)}>
              <ProviderLogo provider={provider} /><span>{presets[provider].name}</span>
            </button>)}
          </div>
        </div>
      ) : data && hooks.length < 10 ? (
        <div className="card-actions"><button className="btn" type="button" onClick={() => setAdding('generic')}>添加推送目标</button></div>
      ) : data && <p className="hook-muted">已达到 10 个推送目标的上限。</p>}
      {error && <div className="hook-error"><p className="field-error" role="alert">{error}</p><button type="button" className="btn btn-small" onClick={() => void load()}>重试读取</button></div>}
      {data && <details className="st-more hook-help">
        <summary>通用 Webhook 格式与验签</summary>
        <dl>
          <div><dt>请求</dt><dd>POST，使用该事件的 JSON 模板。留空时发送默认数据。<pre>{'{\n  "event": "song.played",\n  "at": "…",\n  "data": { … }\n}'}</pre></dd></div>
          <div><dt>事件名</dt><dd>在请求头 <code>X-TrackFerry-Event</code></dd></div>
          <div><dt>签名</dt><dd>在请求头 <code>{data.header}</code>，值为 <code>sha256=</code> 加密钥对原始请求体计算的 HMAC-SHA256 十六进制。</dd></div>
          <div><dt>重试</dt><dd>后台推送失败后间隔 2 秒、10 秒、30 秒重试。群机器人返回配置错误时会直接显示原因。</dd></div>
        </dl>
      </details>}
    </Setting>
  );
}

function ProviderLogo({ provider }: { provider: HookProvider }) {
  const { logo } = presets[provider];
  return <span className={`hook-logo ${logo ? '' : 'hook-logo-generic'}`} aria-hidden="true">
    {logo ? <img src={logo} alt="" width="24" height="24" /> : <PushIcon />}
  </span>;
}

function initialEvents(all: HookEvent[]) {
  return all.filter((event) => event === 'song.missing' || event === 'song.failed' || event === 'list.sync_failed');
}

type Templates = Partial<Record<HookEvent, string>>;

function MessageEditor({ events, fields, templates, setTemplates, keyword, disabled, jsonLimit }: {
  events: HookEvent[];
  fields?: HookTemplateFields;
  templates: Templates;
  setTemplates: (value: Templates) => void;
  keyword: string;
  disabled: boolean;
  jsonLimit?: number;
}) {
  const [open, setOpen] = useState(false);
  const [selected, setSelected] = useState<HookEvent | null>(null);
  const [preview, setPreview] = useState('');
  const [error, setError] = useState('');
  const editor = useRef<HTMLTextAreaElement>(null);
  const event = selected && events.includes(selected) ? selected : events[0];
  const template = event ? templates[event] ?? '' : '';
  const json = jsonLimit !== undefined;
  const length = json ? new TextEncoder().encode(template).length : template.length;
  useEffect(() => {
    setPreview('');
    setError('');
    if (!open || !event) return;
    const controller = new AbortController();
    const timer = setTimeout(() => {
      api.hookPreview(event, template, keyword.trim(), json, controller.signal).then(
        (result) => { if (!controller.signal.aborted) setPreview(result.text); },
        (error) => { if (!controller.signal.aborted) setError(message(error)); },
      );
    }, 220);
    return () => { clearTimeout(timer); controller.abort(); };
  }, [event, json, keyword, open, template]);
  const edit = (value: string) => { if (event) setTemplates({ ...templates, [event]: value }); };
  const insert = (variable: string) => {
    const start = editor.current?.selectionStart ?? template.length;
    const end = editor.current?.selectionEnd ?? start;
    const placeholder = `{{${variable}}}`;
    const prefix = template.slice(0, start).replace(/\\[\s\S]/g, '');
    const inString = (prefix.match(/"/g)?.length ?? 0) % 2 === 1;
    const token = json && !inString ? `"${placeholder}"` : placeholder;
    const next = template.slice(0, start) + token + template.slice(end);
    if (json ? new TextEncoder().encode(next).length > jsonLimit : next.length > 500) return;
    edit(next);
    requestAnimationFrame(() => {
      editor.current?.focus();
      editor.current?.setSelectionRange(start + token.length, start + token.length);
    });
  };
  return <details className={`st-more hook-message${json ? ' hook-message-json' : ''}`} onToggle={(event) => setOpen(event.currentTarget.open)}>
    <summary>{json ? '自定义 JSON 与预览' : '自定义消息与预览'}{Object.values(templates).some((value) => value.trim()) && <span className="hook-custom-dot" aria-label="有自定义模板" />}</summary>
    {event ? <div className="hook-message-body">
      <div className="hook-event-picker" role="group" aria-label="选择要编辑的事件">
        {events.map((item) => <button key={item} type="button" aria-pressed={item === event} disabled={disabled}
          onClick={() => setSelected(item)}>{words[item]}</button>)}
      </div>
      <div className="hook-message-fields">
        <label className="field"><span>{json ? 'JSON 请求体' : '消息内容'} <small>留空使用默认格式</small></span><textarea
          ref={editor} value={template} onChange={(change) => edit(change.target.value)} maxLength={jsonLimit ?? 500}
          rows={json ? 7 : 3} disabled={disabled} spellCheck={!json}
          placeholder={json ? jsonExample : '输入文案，或点下方变量插入'} /></label>
        {json && <div className="hook-template-actions">
          <button type="button" className="btn btn-quiet btn-small" disabled={disabled || !!template.trim()} onClick={() => edit(jsonExample)}>填入示例</button>
          <button type="button" className="btn btn-quiet btn-small" disabled={disabled || !template} onClick={() => edit('')}>恢复默认</button>
          <span className={length > jsonLimit ? 'field-error' : ''}>{length} / {jsonLimit} 字节</span>
        </div>}
        <div className="hook-variables" aria-label="可插入的变量">
          {fields?.[event]?.map((variable) => <button key={variable} type="button" disabled={disabled}
            title={`{{${variable}}}`} onClick={() => insert(variable)}>{variableNames[variable] ?? variable}</button>)}
        </div>
      </div>
      <div className="hook-preview"><span>{json ? '请求体预览 · 示例数据' : '消息预览 · 示例数据'}</span>
        {error ? <p className="field-error" role="alert">{error}</p> : <pre aria-live="polite">{preview || '正在生成预览…'}</pre>}
      </div>
    </div> : <p className="hook-muted">先选一个订阅事件，再编辑消息。</p>}
  </details>;
}

function HookForm({ events, fields, jsonFields, jsonLimit, initial, hook, onDone, onCancel }: {
  events: HookEvent[];
  fields?: HookTemplateFields;
  jsonFields?: HookTemplateFields;
  jsonLimit?: number;
  initial: HookProvider;
  hook?: Hook;
  onDone: () => Promise<void>;
  onCancel: () => void;
}) {
  const group = useId();
  const [provider, setProvider] = useState(initial);
  const [name, setName] = useState(hook?.name ?? '');
  const [url, setURL] = useState(hook?.url ?? '');
  const [keyword, setKeyword] = useState(hook?.keyword ?? '');
  const [secret, setSecret] = useState('');
  const [token, setToken] = useState('');
  const [chat, setChat] = useState(hook?.chat_id ?? '');
  const [thread, setThread] = useState(hook?.thread_id ? String(hook.thread_id) : '');
  const [clearSecret, setClearSecret] = useState(false);
  const [showURL, setShowURL] = useState(false);
  const [pick, setPick] = useState<HookEvent[]>(hook?.events ?? initialEvents(events));
  const [textTemplates, setTextTemplates] = useState<Templates>(hook?.provider !== 'generic' ? hook?.templates ?? {} : {});
  const [jsonTemplates, setJSONTemplates] = useState<Templates>(hook?.provider === 'generic' ? hook.templates ?? {} : {});
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const preset = presets[provider];
  const keepsURL = !!hook && provider === hook.provider;
  const hasSecret = keepsURL && hook?.has_signing_secret;
  const isTelegram = provider === 'telegram';
  const generic = provider === 'generic';
  const templates = generic ? jsonTemplates : textTemplates;
  const ready = isTelegram ? !!chat.trim() && (keepsURL || !!token.trim()) : (keepsURL || !!url.trim());
  const choose = (value: HookProvider) => {
    setProvider(value);
    setURL(value === hook?.provider ? hook.url ?? '' : '');
    setKeyword(value === hook?.provider ? hook.keyword ?? '' : '');
    setSecret('');
    setToken('');
    setClearSecret(false);
    setShowURL(false);
    setError('');
  };
  const submit = async (event: FormEvent) => {
    event.preventDefault();
    setBusy(true);
    setError('');
    try {
      await api.saveHook({
        url: url.trim(), provider, name: name.trim(), events: pick, on: hook?.on ?? true,
        keyword: preset.signed ? keyword.trim() : '', signing_secret: preset.signed ? secret.trim() : '',
        clear_signing_secret: !!hasSecret && clearSecret,
        bot_token: isTelegram ? token.trim() : '', chat_id: isTelegram ? chat.trim() : '',
        thread_id: isTelegram && thread ? Number(thread) : 0, templates,
      }, hook?.id);
      await onDone();
    } catch (error) {
      setError(message(error));
    } finally {
      setBusy(false);
    }
  };
  return (
    <form className="form hook-form" onSubmit={submit} aria-label={hook ? '编辑推送目标' : '添加推送目标'}>
      <fieldset className="hook-choices" disabled={busy}>
        <legend>推送目标</legend>
        <div className="hook-presets">
          {providers.map((value) => <label key={value} className="hook-preset">
            <input type="radio" name={group} value={value} checked={value === provider} onChange={() => choose(value)} />
            <ProviderLogo provider={value} /><span>{presets[value].name}</span>
          </label>)}
        </div>
      </fieldset>
      <div className="hook-editor">
        <section className="hook-connection">
          <h3>连接设置</h3>
          {isTelegram ? <>
            <label className="field"><span>Bot Token</span><input type="password" value={token} autoComplete="new-password"
              onChange={(event) => setToken(event.target.value)} required={!keepsURL}
              placeholder={keepsURL ? '留空保留已保存 Token' : '粘贴 BotFather 提供的 Token'} disabled={busy} /></label>
            <label className="field"><span>聊天 ID</span><input value={chat} required placeholder="聊天 ID 或 @频道用户名"
              onChange={(event) => setChat(event.target.value)} disabled={busy} maxLength={65} /></label>
            <label className="field"><span>话题 ID <small>选填</small></span><input type="number" min="1" step="1"
              value={thread} onChange={(event) => setThread(event.target.value)} disabled={busy} placeholder="群聊话题编号" /></label>
          </> : <div className="hook-address">
            <label className="field"><span>Webhook 地址</span><input type={provider === 'generic' || showURL ? 'url' : 'password'}
              value={url} onChange={(event) => setURL(event.target.value)}
              placeholder={keepsURL && !hook?.url ? '留空保留已保存地址' : '粘贴完整的 Webhook 地址'}
              autoComplete="off" spellCheck={false} required={!keepsURL} maxLength={500} disabled={busy} /></label>
            {provider !== 'generic' && url && <button type="button" className="btn btn-small" disabled={busy}
              onClick={() => setShowURL(!showURL)}>{showURL ? '隐藏' : '显示'}</button>}
          </div>}
          <label className="field"><span>显示名称 <small>选填</small></span><input value={name} onChange={(event) => setName(event.target.value)}
            placeholder={preset.name} maxLength={40} disabled={busy} /></label>
          <details className="st-more hook-advanced" key={provider}>
            <summary>{preset.signed ? '签名、关键词和配置说明' : '配置说明'}</summary>
            <p>{preset.help}</p>
            {preset.signed && <div className="hook-connection">
              <label className="field"><span>签名密钥</span><input type="password" value={secret} autoComplete="new-password"
                placeholder={hasSecret ? '留空保留已保存密钥' : '开启加签时填写'} onChange={(event) => setSecret(event.target.value)}
                maxLength={512} disabled={busy || clearSecret} /></label>
              <label className="field"><span>关键词</span><input value={keyword} placeholder="例如 TrackFerry"
                onChange={(event) => setKeyword(event.target.value)} maxLength={40} disabled={busy} /></label>
              {hasSecret && !secret && <label className="hook-check">
                <input type="checkbox" checked={clearSecret} onChange={(event) => setClearSecret(event.target.checked)} disabled={busy} />清除已保存签名密钥
              </label>}
            </div>}
          </details>
        </section>
        <section className="hook-delivery">
          <h3>事件订阅 <span>已选 {pick.length} 项</span></h3>
          {eventGroups.map(({ name, items }) => <fieldset key={name} className="hook-events" disabled={busy}>
            <legend>{name}</legend>
            <div>{items.filter((event) => events.includes(event)).map((event) => <label key={event}>
              <input type="checkbox" checked={pick.includes(event)}
                onChange={(change) => setPick(change.target.checked ? [...pick, event] : pick.filter((item) => item !== event))} />
              <span>{words[event]}</span>
            </label>)}</div>
          </fieldset>)}
          {events.includes('song.played') && <details className="st-more hook-advanced" open={pick.includes('song.played') || undefined}>
            <summary>旧版事件</summary>
            <label className="hook-check"><input type="checkbox" checked={pick.includes('song.played')} disabled={busy}
              onChange={(change) => setPick(change.target.checked ? [...pick, 'song.played'] : pick.filter((item) => item !== 'song.played'))} />发出播放请求</label>
          </details>}
          {pick.includes('command') && <p className="hook-muted">此事件会发送音箱识别到的原话。</p>}
        </section>
      </div>
      <MessageEditor key={generic ? 'json' : 'text'} events={events.filter((event) => pick.includes(event))} fields={generic ? jsonFields : fields}
        templates={templates} setTemplates={generic ? setJSONTemplates : setTextTemplates} keyword={keyword} disabled={busy}
        jsonLimit={generic ? jsonLimit ?? 4096 : undefined} />
      {error && <p className="field-error" role="alert">{error}</p>}
      <div className="card-actions hook-save">
        <button type="button" className="btn btn-quiet" disabled={busy} onClick={onCancel}>取消</button>
        <button className="btn btn-primary" disabled={busy || !ready || pick.length === 0}>{busy ? '正在保存…' : '保存目标'}</button>
      </div>
    </form>
  );
}

function HookRow({ hook, events, fields, jsonFields, jsonLimit, history, last, onChange }: {
  hook: Hook;
  events: HookEvent[];
  fields?: HookTemplateFields;
  jsonFields?: HookTemplateFields;
  jsonLimit?: number;
  history: HookResult[];
  last?: HookResult;
  onChange: () => Promise<void>;
}) {
  const [busy, setBusy] = useState('');
  const [feedback, setFeedback] = useState<{ ok: boolean; text: string } | null>(null);
  const [editing, setEditing] = useState(false);
  const [show, setShow] = useState(false);
  const [selectTest, setSelectTest] = useState(false);
  const testGroup = useId();
  const [asking, setAsking] = useState<'' | 'secret' | 'delete'>('');
  const provider = hook.provider ?? 'generic';
  const label = hook.name || presets[provider].name;
  const latestTest = history.find(isTest);
  const status = last ?? latestTest;
  const records = last && !history.some((result) => result.at_ms === last.at_ms && result.event === last.event) ? [...history, last] : history;
  const work = async (action: string, perform: () => Promise<unknown>) => {
    setBusy(action);
    setFeedback(null);
    try {
      await perform();
    } catch (error) {
      setFeedback({ ok: false, text: message(error) });
    } finally {
      setBusy('');
    }
  };
  const toggle = (on: boolean) => work('toggle', async () => {
    const config: HookConfig = { provider, name: hook.name, keyword: hook.keyword, events: hook.events, on,
      chat_id: hook.chat_id, thread_id: hook.thread_id, templates: hook.templates };
    await api.saveHook(config, hook.id);
    await onChange();
  });
  const tryIt = (event?: HookEvent) => work('test', async () => {
    setSelectTest(false);
    const result = await api.tryHook(hook.id, event);
    setFeedback({ ok: result.ok, text: resultText(result, provider) });
    await onChange();
  });
  const copy = async () => {
    if (!hook.secret) return;
    try {
      await navigator.clipboard.writeText(hook.secret);
      setFeedback({ ok: true, text: '已复制签名密钥' });
    } catch {
      setShow(true);
    }
  };
  return (
    <div className={`hook ${hook.on ? '' : 'is-off'}`}>
      <div className="hook-head">
        <ProviderLogo provider={provider} />
        <div className="hook-ident">
          <b>{label}</b>
          <span>{hook.name ? `${presets[provider].name} · ` : ''}{hook.target || presets[provider].host}</span>
        </div>
        <span className={`hook-status ${hook.on && status ? (status.ok ? 'is-ok' : 'is-error') : ''}`}>
          {!hook.on ? '已停用' : !status ? '待测试' : status.ok ? (last ? '最近发送成功' : '测试通过') : (last ? '最近发送失败' : '测试失败')}
        </span>
        <label className="switch"><input type="checkbox" role="switch" checked={hook.on} disabled={!!busy || editing} onChange={(event) => void toggle(event.target.checked)} aria-label={`启用 ${label}`} /><span /></label>
      </div>
      {editing ? (
        <HookForm events={events} fields={fields} jsonFields={jsonFields} jsonLimit={jsonLimit}
          initial={provider} hook={hook} onDone={async () => { setEditing(false); await onChange(); }} onCancel={() => setEditing(false)} />
      ) : <>
        <p className="hook-subscriptions">{hook.events.length ? hook.events.map((event) => words[event]).join(' · ') : '未选择事件'}</p>
        {asking ? <div className="confirm">
          <p>{asking === 'secret' ? '换新后旧密钥立即失效，接收端也要换成新的。' : `删除「${label}」的推送设置？`}</p>
          <div className="card-actions">
            <button type="button" className="btn btn-danger" disabled={!!busy} onClick={() => void work(asking, async () => {
              if (asking === 'secret') await api.hookSecret(hook.id);
              else await api.deleteHook(hook.id);
              setAsking('');
              setShow(false);
              await onChange();
            })}>{asking === 'secret' ? '更换密钥' : '删除'}</button>
            <button type="button" className="btn btn-quiet" disabled={!!busy} onClick={() => setAsking('')}>取消</button>
          </div>
        </div> : <div className="card-actions">
          {provider === 'generic' && hook.events.length ? (
            <button type="button" className="btn btn-small" disabled={!!busy} aria-expanded={selectTest} aria-controls={testGroup}
              onClick={() => setSelectTest(!selectTest)}>{busy === 'test' ? '正在发送…' : '发送测试事件'}</button>
          ) : (
            <button type="button" className="btn btn-small" disabled={!!busy} onClick={() => void tryIt()}>{busy === 'test' ? '正在发送…' : '发测试消息'}</button>
          )}
          <button type="button" className="btn btn-quiet btn-small" disabled={!!busy} onClick={() => { setFeedback(null); setEditing(true); }}>编辑</button>
          <button type="button" className="btn btn-quiet btn-small" disabled={!!busy} onClick={() => setAsking('delete')}>删除</button>
        </div>}
        {provider === 'generic' && !asking && selectTest && <div id={testGroup} className="hook-event-picker" role="group" aria-label="选择要发送的测试事件">
          {hook.events.map((event) => <button key={event} type="button" disabled={!!busy} onClick={() => void tryIt(event)}>{words[event]}</button>)}
          <button type="button" disabled={!!busy} onClick={() => void tryIt()}>通用连接测试</button>
        </div>}
        {feedback && <p className={feedback.ok ? 'ok-text' : 'field-error'} role="status">{feedback.text}</p>}
        {provider === 'generic' && hook.secret && <details className="st-more">
          <summary>签名密钥</summary>
          <div className="hook-secret">
            <code>{show ? hook.secret : '••••••••••••••••'}</code>
            <button type="button" className="btn btn-quiet btn-small" onClick={() => setShow(!show)}>{show ? '隐藏' : '显示'}</button>
            <button type="button" className="btn btn-quiet btn-small" onClick={() => void copy()}>复制</button>
            <button type="button" className="btn btn-quiet btn-small" disabled={!!busy} onClick={() => setAsking('secret')}>更换</button>
          </div>
        </details>}
        {status && <details className="st-more hook-log">
          <summary>最近发送</summary>
          <ol>{records.map((result, index) =>
            <li key={`${result.at_ms}-${index}`} className={result.cancelled ? '' : result.ok ? 'ok' : 'bad'}>
              <time dateTime={new Date(result.at_ms).toISOString()}>{new Date(result.at_ms).toLocaleString('zh-CN', { hour12: false })}</time>
              <b>{result.sample && '测试 · '}{words[result.event as keyof typeof words] ?? result.event}</b>
              <span>{resultText(result, provider)}{result.tries > 1 ? ` · ${result.tries} 次尝试` : ''}</span>
            </li>
          )}</ol>
        </details>}
      </>}
    </div>
  );
}
