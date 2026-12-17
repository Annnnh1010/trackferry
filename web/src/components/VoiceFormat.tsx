import { useEffect, useRef, useState, type KeyboardEvent } from 'react';
import { api, ApiError, type VoiceFormatKind, type VoiceFormatMode, type VoiceFormatPrefs } from '../api';
import { Setting, NotesIcon } from './Setting';
import './voice-format.css';

const FORMAT_META: Record<VoiceFormatKind, { name: string; desc: string }> = {
  mp3: { name: 'MP3', desc: '每台音箱都能直接播放' },
  lossless: { name: '无损', desc: '不超过 16 bit / 48 kHz 的 FLAC、WAV、ALAC' },
  aac_ogg: { name: 'AAC/OGG', desc: 'M4A、AAC、OGG 压缩格式' },
  hires: { name: 'Hi-Res', desc: '超过 16 bit / 48 kHz 的高解析度无损' },
};

const MODES: { value: VoiceFormatMode; label: string }[] = [
  { value: 'mp3', label: 'MP3' },
  { value: 'lossless', label: '无损' },
  { value: 'custom', label: '自己排' },
];

const MODE_HINTS: Record<VoiceFormatMode, string> = {
  mp3: '默认，每台音箱都能放（MP3 → 无损 → AAC/OGG → Hi-Res）。',
  lossless: '优先无损，顺序为：无损 → Hi-Res → MP3 → AAC/OGG。无损指不超过 16 bit / 48 kHz 的 FLAC、WAV、ALAC。',
  custom: '按你排的顺序挑选文件。仍会优先匹配正确的歌名、歌手、版本和已收藏的录音。',
};

/** 语音与 AI 点歌的曲库格式优先级设置。 */
export function VoiceFormat() {
  const [prefs, setPrefs] = useState<VoiceFormatPrefs | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const radioRefs = useRef<(HTMLButtonElement | null)[]>([]);

  const onRadioKey = (e: KeyboardEvent<HTMLButtonElement>, idx: number) => {
    let next = idx;
    if (e.key === 'ArrowRight' || e.key === 'ArrowDown') next = (idx + 1) % MODES.length;
    else if (e.key === 'ArrowLeft' || e.key === 'ArrowUp') next = (idx - 1 + MODES.length) % MODES.length;
    else if (e.key === 'Home') next = 0;
    else if (e.key === 'End') next = MODES.length - 1;
    else return;
    e.preventDefault();
    radioRefs.current[next]?.focus();
    if (!busy && prefs && MODES[next].value !== prefs.mode) {
      void save({ mode: MODES[next].value });
    }
  };

  useEffect(() => {
    api.voiceFormat().then(setPrefs).catch((e) => setError((e as ApiError).message));
  }, []);

  const save = async (next: { mode?: VoiceFormatMode; order?: VoiceFormatKind[] }) => {
    const prev = prefs;
    if (prefs) {
      setPrefs({
        ...prefs,
        mode: next.mode ?? prefs.mode,
        order: next.order ?? prefs.order,
      });
    }
    setBusy(true);
    try {
      setPrefs(await api.setVoiceFormat(next));
      setError(null);
    } catch (e) {
      setPrefs(prev);
      setError((e as ApiError).message);
    } finally {
      setBusy(false);
    }
  };

  const move = (index: number, delta: -1 | 1) => {
    if (!prefs) return;
    const target = index + delta;
    if (target < 0 || target >= prefs.order.length) return;
    const next = [...prefs.order];
    [next[index], next[target]] = [next[target], next[index]];
    void save({ mode: 'custom', order: next });
  };

  const stateLabel = prefs ? (prefs.mode === 'mp3' ? 'MP3' : prefs.mode === 'lossless' ? '无损' : '自己排') : undefined;
  const mp3Names = prefs?.mp3_speakers.map((s) => s.name) ?? [];

  return (
    <Setting id="voice-format" icon={<NotesIcon />} title="点歌格式" state={stateLabel} says="对音箱说话点歌和 AI 点歌时，同一首歌有几种格式先放哪种">
      {prefs && (
        <>
          <div className="kept">
            <div>
              <b>同一首歌有几种格式时，先放</b>
              <small>{MODE_HINTS[prefs.mode]}</small>
            </div>
            <div className="segmented vf-seg" role="radiogroup" aria-label="同一首歌有几种格式时先放">
              {MODES.map((m, idx) => (
                <button
                  key={m.value}
                  ref={(el) => { radioRefs.current[idx] = el; }}
                  type="button"
                  role="radio"
                  tabIndex={prefs.mode === m.value ? 0 : -1}
                  aria-checked={prefs.mode === m.value}
                  className={`seg ${prefs.mode === m.value ? 'on' : ''}`}
                  disabled={busy}
                  onKeyDown={(e) => onRadioKey(e, idx)}
                  onClick={() => save({ mode: m.value })}
                >
                  {m.label}
                </button>
              ))}
            </div>
          </div>

          {prefs.mode === 'custom' && (
            <div className="vf-list" aria-label="自定义格式顺序">
              {prefs.order.map((kind, i) => {
                const meta = FORMAT_META[kind];
                return (
                  <div className="vf-row" key={kind}>
                    <div className="vf-row-main">
                      <span className="vf-idx">{i + 1}</span>
                      <span className="vf-label">
                        <b>{meta.name}</b>
                        <small>{meta.desc}</small>
                      </span>
                    </div>
                    <div className="vf-acts">
                      <button
                        type="button"
                        disabled={busy || i === 0}
                        aria-label={`上移${meta.name}`}
                        onClick={() => move(i, -1)}
                      >
                        ↑
                      </button>
                      <button
                        type="button"
                        disabled={busy || i === prefs.order.length - 1}
                        aria-label={`下移${meta.name}`}
                        onClick={() => move(i, 1)}
                      >
                        ↓
                      </button>
                    </div>
                  </div>
                );
              })}
            </div>
          )}

          {mp3Names.length > 0 && (
            <p className="vf-note">
              以下音箱会转为 MP3 播放，始终优先放现成的 MP3，不受这项影响：{mp3Names.join('、')}。
            </p>
          )}
        </>
      )}
      {error && <p className="field-error" role="alert">{error}</p>}
    </Setting>
  );
}
