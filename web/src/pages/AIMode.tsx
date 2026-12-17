import { useEffect, useRef, useState } from 'react';
import type { Device } from '../api';
import { aiJSON, send } from './ai-api';
import { SourceIcon } from '../components/SourceIcon';
import { sourceDisplayName } from '../route';
import { Pick } from '../components/Pick';
import { Sheet } from '../components/Sheet';
import { AIHistory } from './AIHistory';
import './ai-mode.css';

type Chat = { kind: string; url: string; model: string; key?: string; has_key?: boolean };
type Voice = Chat & { voice: string; style: string };
type Target = { id: string; continuous: boolean };
type Config = { enabled: boolean; phrase: string; identity: string; prompt: string; wait_cue: boolean; music_skill: boolean; chat: Chat; speech: Voice; fallback: string; devices: Target[] };
type MusicPreview = { text: string; tool?: string; destination?: string; candidates?: { title: string; artist: string; album?: string; source: string }[] };
type Report = { config: Config; stream_ready: boolean };
type Preset = { id: string; title: string; kind: string; url: string; model?: string; voice?: string; note?: string };

const models: Preset[] = [
  { id: 'openai', title: 'OpenAI', kind: 'responses', url: 'https://api.openai.com/v1' },
  { id: 'claude', title: 'Claude', kind: 'claude', url: 'https://api.anthropic.com/v1' },
  { id: 'gemini', title: 'Gemini', kind: 'gemini', url: 'https://generativelanguage.googleapis.com/v1beta' },
  { id: 'mimo', title: '小米 MiMo', kind: 'mimo-chat', url: 'https://api.xiaomimimo.com/v1' },
  { id: 'deepseek', title: 'DeepSeek', kind: 'chat', url: 'https://api.deepseek.com/v1' },
  { id: 'qwen', title: '通义千问', kind: 'chat', url: 'https://dashscope.aliyuncs.com/compatible-mode/v1' },
  { id: 'doubao', title: '豆包', kind: 'chat', url: 'https://ark.cn-beijing.volces.com/api/v3' },
  { id: 'kimi', title: 'Kimi', kind: 'chat', url: 'https://api.moonshot.cn/v1' },
  { id: 'zhipu', title: '智谱', kind: 'chat', url: 'https://open.bigmodel.cn/api/paas/v4' },
  { id: 'minimax', title: 'MiniMax', kind: 'chat', url: 'https://api.minimaxi.com/v1' },
  { id: 'openrouter', title: 'OpenRouter', kind: 'chat', url: 'https://openrouter.ai/api/v1' },
  { id: 'ollama', title: 'Ollama', kind: 'ollama', url: 'http://127.0.0.1:11434' },
  { id: 'lmstudio', title: 'LM Studio', kind: 'chat', url: 'http://127.0.0.1:1234/v1' },
  { id: 'vllm', title: 'vLLM', kind: 'chat', url: 'http://127.0.0.1:8000/v1' },
  { id: 'custom', title: '自定义', kind: 'chat', url: '' },
];
const voices: Preset[] = [
  { id: 'xiaoai', title: '小爱原声', kind: 'xiaoai', url: '', note: '沿用音箱的声音' },
  { id: 'mimo', title: '小米 MiMo', kind: 'mimo', url: 'https://api.xiaomimimo.com/v1', model: 'mimo-v2.5-tts', voice: 'mimo_default', note: '预置音色与语气控制' },
  { id: 'openai', title: 'OpenAI', kind: 'speech', url: 'https://api.openai.com/v1', model: 'gpt-4o-mini-tts', voice: 'alloy' },
  { id: 'azure', title: 'Azure Speech', kind: 'azure', url: '', voice: 'zh-CN-XiaoxiaoNeural' },
  { id: 'doubao', title: '豆包语音', kind: 'volc', url: 'https://voice.cn-beijing.volces.com/api/v3', model: 'doubao-seed-tts-3.0', voice: 'multi_female_tuanzi_v3_uranus_bigtts' },
  { id: 'minimax', title: 'MiniMax', kind: 'minimax', url: 'https://api.minimaxi.com/v1', model: 'speech-2.8-turbo', voice: 'Chinese (Mandarin)_Warm_Girl' },
  { id: 'custom', title: '兼容语音服务', kind: 'speech', url: '', note: 'OpenAI Audio 兼容接口' },
];
const protocols = [['chat', 'Chat Completions'], ['responses', 'Responses'], ['claude', 'Anthropic Messages'], ['gemini', 'Gemini API'], ['ollama', 'Ollama API'], ['mimo-chat', 'MiMo API']];
const prompts = [
  { name: '自然简洁', note: '日常问答', identity: '你是 TrackFerry 的家庭语音助手。', text: '先给结论，再用一两句自然口语解释。用用户提问时的语言，避免每轮都打招呼。' },
  { name: '音乐向导', note: '歌曲与唱片', identity: '你是一位亲切、懂唱片的音乐向导。', text: '聊音乐时优先给出值得听的线索，解释术语时用简单的听感举例。人名和歌名不确定时直接说明。' },
  { name: '耐心讲解', note: '复杂问题', identity: '你是一位愿意把复杂事情讲清楚的老师。', text: '用日常语言解释问题，先给一条主线，再举一个小例子。保留关键细节，每次回答三到五句。' },
  { name: '一句就好', note: '快速答复', identity: '你是说话直接、干净利落的语音助手。', text: '先用一句中文给出最直接的答案。只有提问者明确要求展开时，再多解释两三句。' },
];
const mimoVoices = [
  { label: '中文', items: [['冰糖', '女声'], ['茉莉', '女声'], ['苏打', '男声'], ['白桦', '男声']] },
  { label: '英文', items: [['Mia', '女声'], ['Chloe', '女声'], ['Milo', '男声'], ['Dean', '男声']] },
];
const mimoPlans = [['按量付费', 'https://api.xiaomimimo.com/v1'], ['Token Plan', 'https://token-plan-cn.xiaomimimo.com/v1']];
const mimoGuide = 'https://mimo.mi.com/docs/zh-CN/quick-start/usage-guide/audio/speech-synthesis-v2.5';
const sections = [['model', '回答模型'], ['prompt', '说话方式'], ['voice', '播报声音'], ['music', '找歌与点歌'], ['devices', '启用音箱'], ['history', '运行记录']] as const;
type Page = typeof sections[number][0];
const urls = import.meta.glob('../assets/ai/*.svg', { eager: true, import: 'default' }) as Record<string, string>;

function Logo({ id }: { id: string }) {
  if (id === 'xiaoai') return <SourceIcon name="xiaomi" />;
  const url = urls[`../assets/ai/${id}.svg`];
  return <span className="ai-logo">{url ? <img alt="" src={url} /> : <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.6" aria-hidden="true"><path d="M7 6h10v12H7zM3 9h4m10 0h4M3 15h4m10 0h4M9 2v4m6-4v4M9 18v4m6-4v4" /></svg>}</span>;
}
function Picks({ presets, current, select }: { presets: Preset[]; current: string; select: (p: Preset) => void }) {
  return <div className="ai-picks">{presets.map((p) => <button key={p.id} type="button" className="ai-pick" aria-pressed={current === p.id} onClick={() => select(p)}><Logo id={p.id} /><span>{p.title}</span></button>)}</div>;
}
function PanelTitle({ title, note }: { title: string; note: string }) { return <header className="ai-panel-title"><h3>{title}</h3><p>{note}</p></header>; }
function MiMoPlan({ url, select }: { url: string; select: (url: string) => void }) {
  return <div className="ai-plan" aria-label="MiMo 计费入口">{mimoPlans.map(([label, address]) => <button key={address} type="button" className="btn btn-small" aria-pressed={url === address} onClick={() => select(address)}>{label}</button>)}<a className="link" href={mimoGuide} target="_blank" rel="noreferrer">小米官方语音指南 ↗</a></div>;
}
function displayName(d: Device) { return d.alias || d.name || d.hardware; }
const sample = '晚上好。想听一张唱片，还是聊一聊今天听到的新歌？';

export function AIMode({ devices, open, initially, onOpen }: { devices: Device[]; open: boolean; initially: string; onOpen: (open: boolean) => void }) {
  const [report, setReport] = useState<Report>();
  const [draft, setDraft] = useState<Config>();
  const [tab, setTab] = useState<Page>('model');
  const [chatID, setChatID] = useState('openai');
  const [voiceID, setVoiceID] = useState('xiaoai');
  const [modelOptions, setModelOptions] = useState<string[]>([]);
  const [modelFilter, setModelFilter] = useState('');
  const [manualModel, setManualModel] = useState(false);
  const [testText, setTestText] = useState('为什么黑胶唱片会有底噪？');
  const [musicText, setMusicText] = useState('帮我找一首歌，孙燕姿唱的，歌名好像有个「见」字。');
  const [musicResult, setMusicResult] = useState<MusicPreview>();
  const [answer, setAnswer] = useState<{ text: string; ms: number }>();
  const [sampleText, setSampleText] = useState(sample);
  const [previewID, setPreviewID] = useState('');
  const [busy, setBusy] = useState('');
  const [feedback, setFeedback] = useState<{ text: string; error?: boolean }>();
  const [loadError, setLoadError] = useState('');
  const [reload, setReload] = useState(0);
  const panel = useRef<HTMLDivElement>(null);
  const player = useRef<AudioContext | null>(null);
  const playback = useRef<AudioBufferSourceNode | null>(null);
  const request = useRef<AbortController | null>(null);
  const available = devices.filter((d) => d.in_account);
  const dirty = !!draft && JSON.stringify(draft) !== JSON.stringify(report?.config);

  useEffect(() => {
    const abort = new AbortController();
    aiJSON<Report>('GET', '', undefined, abort.signal).then((v) => {
      setReport(v); setDraft(v.config); setLoadError('');
      setChatID(v.config.chat.kind === 'mimo-chat' ? 'mimo' : models.find((p) => p.url === v.config.chat.url && p.id !== 'custom')?.id ?? 'custom');
      setVoiceID(voices.find((p) => p.kind === v.config.speech.kind && p.url === v.config.speech.url)?.id ?? voices.find((p) => p.kind !== 'speech' && p.kind === v.config.speech.kind)?.id ?? 'custom');
    }).catch((err: Error) => { if (!abort.signal.aborted) setLoadError(err.message); });
    return () => abort.abort();
  }, [reload]);
  useEffect(() => {
    if (initially && open) { setTab('devices'); setPreviewID(initially); }
  }, [initially, open]);
  useEffect(() => { panel.current?.closest('.sheet-body')?.scrollTo(0, 0); }, [tab, open]);
  useEffect(() => () => { request.current?.abort(); void player.current?.close().catch(() => {}); }, []);

  const run = async (name: string, task: (signal: AbortSignal) => Promise<void>) => {
    if (request.current) return;
    const abort = new AbortController(); request.current = abort;
    setBusy(name); setFeedback(undefined);
    try { await task(abort.signal); }
    catch (err) { if (!abort.signal.aborted) setFeedback({ text: (err as Error).message || '操作失败', error: true }); }
    finally { request.current = null; setBusy(''); }
  };
  const patchChat = (values: Partial<Chat>) => setDraft((c) => c && ({ ...c, chat: { ...c.chat, ...values } }));
  const patchSpeech = (values: Partial<Voice>) => setDraft((c) => c && ({ ...c, speech: { ...c.speech, ...values } }));
  const clearModels = () => { setModelOptions([]); setModelFilter(''); setManualModel(false); setAnswer(undefined); };
  const pickChat = (p: Preset) => {
    if (p.id === chatID) return;
    setChatID(p.id); clearModels(); setFeedback(undefined);
    patchChat({ kind: p.kind, url: p.url, model: '', key: '', has_key: false });
  };
  const pickVoice = (p: Preset) => {
    if (p.id === voiceID) return;
    setVoiceID(p.id); setFeedback(undefined);
    patchSpeech({ kind: p.kind, url: p.url, model: p.model ?? '', voice: p.voice ?? '', style: '', key: '', has_key: false });
  };
  const keyField = (entry: Chat, edit: (value: Partial<Chat>) => void) => <label className="ai-field"><span>API 密钥 {entry.has_key && !entry.key && <small>已保存</small>}</span><input type="password" autoComplete="new-password" value={entry.key ?? ''} placeholder={entry.has_key ? '留空沿用已保存的密钥' : '输入服务商 API Key'} onChange={(e) => edit({ key: e.target.value })} />{entry.has_key && <button type="button" className="link ai-forget-key" onClick={() => edit({ key: '', has_key: false })}>清除已保存密钥</button>}</label>;
  const preview = (device = '') => {
    if (!draft) return;
    void run('试听', async (signal) => {
      playback.current?.stop();
      playback.current = null;
      if (!device) {
        player.current ??= new AudioContext();
        await player.current.resume();
      }
      const response = await send('POST', '/preview', { voice: draft.speech, text: sampleText, device }, signal);
      if (device) { setFeedback({ text: '已送到音箱试听，到音箱旁听听声音。' }); return; }
      const audio = player.current;
      if (!audio) return;
      const buffer = await audio.decodeAudioData(await response.arrayBuffer());
      const node = audio.createBufferSource();
      playback.current = node;
      node.buffer = buffer;
      node.connect(audio.destination);
      node.onended = () => { if (playback.current === node) playback.current = null; };
      node.start();
      setFeedback({ text: '正在当前设备上播放试听。' });
    });
  };
  const updateTarget = (id: string, on: boolean, continuous = false) => setDraft((c) => c && ({ ...c, devices: [...c.devices.filter((d) => d.id !== id), ...(on ? [{ id, continuous }] : [])] }));
  const save = () => draft && run('保存', async (signal) => {
    const v = await aiJSON<Report>('PUT', '', draft, signal);
    setReport(v); setDraft(v.config); setFeedback({ text: '已保存，新的问答会话将使用这组设置。' });
  });
  const canPreview = sampleText.trim().length > 0;
  const readyDevice = available.find((d) => d.device_id === previewID) ?? available.find((d) => d.presence === 'online') ?? available[0];
  const enabledCount = report?.config.devices.filter((pref) => available.some((d) => d.device_id === pref.id && d.mode !== 'off')).length ?? 0;
  const modelMatches = modelOptions.filter((id) => id.toLowerCase().includes(modelFilter.trim().toLowerCase()));
  const targets = devices.filter((d) => d.in_account || draft?.devices.some((p) => p.id === d.device_id));

  return <section className="ai-mode glass" aria-labelledby="ai-title">
    <div className="ai-entry">
      <div className="ai-wave" aria-hidden="true">{[9, 17, 28, 16, 32, 21, 12].map((h, i) => <i key={i} style={{ height: h }} />)}</div>
      <div><h2 id="ai-title">AI 问答 <span className="ai-beta">实验性</span></h2><p>{report?.config.enabled ? `${enabledCount} 台音箱已启用 · ${report.config.phrase}` : '在小爱音箱上问大模型，用选好的声音播报。'}</p></div>
      <button className="btn" type="button" aria-haspopup="dialog" onClick={() => onOpen(true)}>配置 AI 问答</button>
    </div>
    {open && <Sheet title="AI 问答配置 · 实验性" className="ai-sheet" onClose={() => { if (!busy) onOpen(false); }} footer={draft && <footer className="ai-footer">
      <label><input type="checkbox" disabled={!!busy} checked={draft.enabled} onChange={(e) => setDraft({ ...draft, enabled: e.target.checked })} />启用 AI 问答</label>
      <div role="status" className={feedback?.error ? 'ai-warn' : 'ai-note'}>{busy ? `正在${busy}…` : feedback?.text ?? (dirty ? '有未保存的修改' : '')}</div>
      <button className="btn btn-primary" type="button" disabled={!!busy || !dirty} onClick={() => void save()}>保存配置</button>
    </footer>}>
      {draft ? <fieldset className="ai-editor" disabled={!!busy}>
      <legend className="ai-sr">AI 问答配置</legend>
      <p className="ai-beta-note" role="note">实验性功能，不同音箱表现不一。出问题时附上“运行记录”反馈。</p>
      <div className="ai-console">
        <aside className="ai-sidebar">
          <nav aria-label="AI 问答配置">{sections.map(([id, title]) => <button key={id} type="button" aria-current={id === tab ? 'page' : undefined} onClick={() => { setTab(id); setFeedback(undefined); }}>{title}<span aria-hidden="true">›</span></button>)}</nav>
          <div className="ai-cue"><small>进入口令</small><span>小爱同学，<strong>{draft.phrase || '…'}</strong></span><small>退出口令</small><span><strong>退出 AI 模式</strong></span></div>
        </aside>
        <div className="ai-panel" ref={panel}>
          {tab === 'model' && <>
            <PanelTitle title="回答模型" note="选一家服务，获取可用模型。自建服务也能直接接入。" />
            <Picks presets={models} current={chatID} select={pickChat} />
            {chatID === 'mimo' && <MiMoPlan url={draft.chat.url} select={(url) => { if (url !== draft.chat.url) { clearModels(); patchChat({ url, model: '', key: '', has_key: false }); } }} />}
            <div className="ai-rack">
              <label className="ai-field"><span>服务地址</span><input value={draft.chat.url} placeholder="https://example.com/v1" onChange={(e) => { clearModels(); patchChat({ url: e.target.value, key: '', has_key: false }); }} /></label>
              <div className="ai-field"><span>接口协议</span><Pick label="接口协议" value={draft.chat.kind} choices={protocols.map(([value, label]) => ({ value, label }))} onPick={(kind) => { clearModels(); patchChat({ kind, has_key: false }); }} /></div>
              {keyField(draft.chat, patchChat)}
              <div className="ai-field"><label htmlFor="ai-model">模型</label><div className="ai-inline">
                {modelOptions.length > 0 && !manualModel ? <Pick label="模型" value={draft.chat.model} choices={[{ value: '', label: '请选择模型' }, ...Array.from(new Set([draft.chat.model, ...modelMatches])).filter(Boolean).map((value) => ({ value, label: value }))]} onPick={(model) => { patchChat({ model }); setAnswer(undefined); }} /> : <input id="ai-model" aria-label="模型" value={draft.chat.model} placeholder="选择或手填模型 ID" onChange={(e) => { patchChat({ model: e.target.value }); setAnswer(undefined); }} />}
                <button className="btn btn-small" type="button" disabled={!draft.chat.url.trim()} onClick={() => void run('获取模型', async (signal) => {
                  const result = await aiJSON<{ models: string[] }>('POST', '/models', draft.chat, signal);
                  setModelOptions(result.models); setManualModel(false); setModelFilter('');
                  if (!draft.chat.model && result.models.length === 1) patchChat({ model: result.models[0] });
                  setFeedback({ text: `已获取 ${result.models.length} 个模型。` });
                })}>获取模型</button></div>
                {modelOptions.length > 0 && <div className="ai-inline ai-model-filter">{!manualModel && <input aria-label="筛选模型" placeholder="筛选模型" value={modelFilter} onChange={(e) => setModelFilter(e.target.value)} />}<button type="button" className="link" onClick={() => setManualModel(!manualModel)}>{manualModel ? '从列表选' : '手填 ID'}</button></div>}
              </div>
            </div>
            <div className="ai-check"><label className="ai-field"><span>连接测试</span><span className="ai-inline"><input value={testText} maxLength={400} onChange={(e) => setTestText(e.target.value)} /><button className="btn" type="button" disabled={!draft.chat.model || !testText.trim()} onClick={() => void run('测试模型', async (signal) => {
              setAnswer(undefined); setAnswer(await aiJSON<{ text: string; ms: number }>('POST', '/test', { chat: draft.chat, identity: draft.identity, prompt: draft.prompt, text: testText }, signal));
            })}>发送试问</button></span></label>{answer && <output className="ai-answer"><span>回答用时 {(answer.ms / 1000).toFixed(2)} 秒</span>{answer.text}</output>}</div>
          </>}
          {tab === 'prompt' && <>
            <PanelTitle title="说话方式" note="选一个预设，再按家里的使用习惯调整。" />
            <div className="ai-prompts">{prompts.map((p) => <button key={p.name} type="button" aria-pressed={draft.identity === p.identity && draft.prompt === p.text} onClick={() => setDraft({ ...draft, identity: p.identity, prompt: p.text })}><strong>{p.name}</strong><small>{p.note}</small></button>)}</div>
            <label className="ai-field"><span>助手身份</span><input value={draft.identity} maxLength={200} onChange={(e) => setDraft({ ...draft, identity: e.target.value })} /></label>
            <label className="ai-field"><span>自定义要求</span><textarea rows={5} value={draft.prompt} maxLength={1900} onChange={(e) => setDraft({ ...draft, prompt: e.target.value })} /></label>
            <div className="ai-voice-rule"><strong>固定播报规则</strong><span>正文口语化，先回答重点。不会念出网址、Markdown、代码或表格。</span></div>
            <label className="ai-toggle"><input type="checkbox" checked={draft.wait_cue} onChange={(e) => setDraft({ ...draft, wait_cue: e.target.checked })} /><span><strong>回答较慢时给一句提示</strong><small>约 3 秒仍在等待才播报，一轮最多一句。</small></span></label>
          </>}
          {tab === 'voice'  && <>
            <PanelTitle title="播报声音" note="声音可以和回答模型用不同的服务。先试听，再决定。" />
            <Picks presets={voices} current={voiceID} select={pickVoice} />
            {voices.find((p) => p.id === voiceID)?.note && <p className="ai-note">{voices.find((p) => p.id === voiceID)?.note}</p>}
            {draft.speech.kind === 'mimo' && <MiMoPlan url={draft.speech.url} select={(url) => { if (url !== draft.speech.url) patchSpeech({ url, key: '', has_key: false }); }} />}
            {draft.speech.kind !== 'xiaoai' && <div className="ai-rack">
              <label className="ai-field"><span>语音服务地址</span><input value={draft.speech.url} placeholder={draft.speech.kind === 'azure' ? 'https://地区.tts.speech.microsoft.com/cognitiveservices/v1' : 'https://example.com/v1'} onChange={(e) => patchSpeech({ url: e.target.value, key: '', has_key: false })} /></label>
              {keyField(draft.speech, patchSpeech)}
              {draft.speech.kind !== 'azure' && <label className="ai-field"><span>语音模型</span><input value={draft.speech.model} onChange={(e) => patchSpeech({ model: e.target.value })} /></label>}
              {draft.speech.kind === 'mimo' ? <div className="ai-field"><span>音色</span><Pick label="音色" value={draft.speech.voice} choices={[{ value: 'mimo_default', label: 'MiMo 默认' }, ...mimoVoices.flatMap(({ label, items }) => items.map(([value, gender]) => ({ value, label: `${value} · ${label}${gender}` })))]} onPick={(voice) => patchSpeech({ voice })} /></div> : <label className="ai-field"><span>音色</span><input value={draft.speech.voice} onChange={(e) => patchSpeech({ voice: e.target.value })} /></label>}
              {draft.speech.kind === 'mimo' && <label className="ai-field ai-wide"><span>播报语气 <small>可选</small></span><input value={draft.speech.style} placeholder="例如：自然、温和，像在和朋友聊天" maxLength={180} onChange={(e) => patchSpeech({ style: e.target.value })} /></label>}
            </div>}
            {draft.speech.kind !== 'xiaoai' && <div className="ai-field"><span>主声音合成失败时</span><Pick label="备用声音" value={draft.fallback} choices={[{ value: '', label: '结束本轮播报' }, { value: 'xiaoai', label: '改用小爱原声' }]} onPick={(fallback) => setDraft({ ...draft, fallback })} /></div>}
            <div className="ai-check"><label className="ai-field"><span>试听文本</span><input value={sampleText} maxLength={180} onChange={(e) => setSampleText(e.target.value)} /></label><div className="ai-preview">
              {draft.speech.kind !== 'xiaoai' && <button type="button" className="btn" disabled={!canPreview} onClick={() => preview()}>在本机试听</button>}
              <Pick label="试听音箱" value={readyDevice?.device_id ?? ''} choices={available.length ? available.map((d) => ({ value: d.device_id, label: displayName(d) })) : [{ value: '', label: '暂无音箱' }]} onPick={setPreviewID} />
              <button type="button" className="btn" disabled={!canPreview || !readyDevice || (draft.speech.kind !== 'xiaoai' && !report?.stream_ready)} onClick={() => preview(readyDevice?.device_id)}>在音箱试听</button>
            </div>{draft.speech.kind !== 'xiaoai' && !report?.stream_ready && <p className="ai-warn">尚未设置音箱可访问的 TrackFerry 地址，可先在本机试听。</p>}</div>
          </>}
          {tab === 'music' && <>
            <PanelTitle title="找歌与点歌" note="说一句歌词或描述。模型猜是哪首，TrackFerry 核对曲库和可播版本。" />
            <label className="ai-toggle"><input type="checkbox" checked={draft.music_skill} onChange={(e) => setDraft({ ...draft, music_skill: e.target.checked })} /><span><strong>允许 AI 模式找歌与点歌</strong><small>默认在和你对话的音箱播放，也可以说出另一台音箱、电视或投放设备的名字。</small></span></label>
            <div className="ai-check">
              <label className="ai-field"><span>试一段线索</span><textarea rows={2} value={musicText} maxLength={400} onChange={(e) => { setMusicText(e.target.value); setMusicResult(undefined); }} /></label>
              <div className="ai-preview">
                <Pick label="发起对话的音箱" value={readyDevice?.device_id ?? ''} choices={available.length ? available.map((d) => ({ value: d.device_id, label: displayName(d) })) : [{ value: '', label: '暂无音箱' }]} onPick={setPreviewID} />
                <button type="button" className="btn" disabled={!draft.chat.model || !musicText.trim()} onClick={() => void run('试找歌曲', async (signal) => {
                  setMusicResult(undefined);
                  setMusicResult(await aiJSON<MusicPreview>('POST', '/music/preview', { chat: draft.chat, text: musicText, device: readyDevice?.device_id ?? '' }, signal));
                })}>试找歌曲</button>
              </div>
              <p className="ai-note">试找会查曲库和目标设备，无需启动播放。</p>
              {musicResult && <div className="ai-music-result">
                {musicResult.candidates?.map((t, i) => <div className="ai-music-track" key={`${t.title}-${t.artist}-${t.album}-${i}`}><strong>{t.title}</strong><span>{[t.artist, t.album].filter(Boolean).join(' · ')}</span><small><SourceIcon name={t.source} />{sourceDisplayName(t.source)}</small></div>)}
                <output className="ai-answer"><span>{musicResult.tool ? '找歌结果' : '问答回复'}{musicResult.destination && ` · ${musicResult.destination}`}</span>{musicResult.text}</output>
              </div>}
            </div>
          </>}
          {tab === 'devices' && <>
            <PanelTitle title="启用音箱" note="与当前小米账号的音箱共用接入和识别设置。" />
            <label className="ai-field"><span>进入口令</span><input value={draft.phrase} maxLength={30} onChange={(e) => setDraft({ ...draft, phrase: e.target.value })} /></label>
            <div className="ai-device-list">{available.length === 0 && <p className="ai-note">当前账号还没有音箱，先回音箱页点「从小米同步」。</p>}{targets.map((d) => {
              const target = draft.devices.find((item) => item.id === d.device_id);
              return <div className={`ai-device ${initially === d.device_id ? 'ai-device-focus' : ''}`} key={d.device_id}><label><input type="checkbox" checked={!!target} disabled={(!d.in_account || d.mode === 'off') && !target} onChange={(e) => updateTarget(d.device_id, e.target.checked)} /><span><strong>{displayName(d)}</strong><small>{d.hardware} · {!d.in_account ? '已不在账号中' : d.mode === 'off' ? '需设为观察或接管' : d.presence === 'online' ? '在线' : '离线'}</small></span></label>
                {target && d.in_account && <label className="ai-continue"><input type="checkbox" disabled={!d.can_wake || d.mode === 'off'} checked={target.continuous} onChange={(e) => updateTarget(d.device_id, true, e.target.checked)} />每次答完后继续收音（实验）</label>}</div>;
            })}</div>
            <div className="ai-voice-rule"><strong>怎么退出</strong><span>对音箱说「退出 AI 模式」。没有收到下一句时，音箱会播报超时退出。单轮问答答完后会自动退出。</span></div>
            <p className="ai-note">先说「小爱同学，{draft.phrase}」。听到进入提示后，等收音灯亮再说第一句。没有自动开麦时，再喊「小爱同学」就能继续。</p>
          </>}
          {tab === 'history' && <>
            <PanelTitle title="运行记录" note="每次主动唤醒是一场会话。打开会话，再点一轮看完整回答和每一步。" />
            <AIHistory devices={devices} />
          </>}
        </div>
      </div>
    </fieldset> : <div className="ai-loading">{loadError ? <><span role="alert">{loadError}</span><button className="btn btn-small" type="button" onClick={() => setReload(reload + 1)}>重试</button></> : '正在读取设置…'}</div>}
    </Sheet>}
  </section>;
}
