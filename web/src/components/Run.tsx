import { useEffect, useState } from 'react';
import type { TakeoverRun } from '../api';
import { landedAt, outcome, stepLabel } from '../route';
import { clock, secs } from '../copy';

function parseDetail(detail?: string): { headline: string; tips: string[] } | null {
  if (!detail) return null;
  const lines = detail.split('\n').map((l) => l.trim()).filter(Boolean);
  if (lines.length === 0) return null;
  return { headline: lines[0], tips: lines.slice(1) };
}

export function RunSteps({ run }: { run: TakeoverRun }) {
  const landed = landedAt(run);
  const lead = run.upstream_ms ? run.started_ms - run.upstream_ms : 0;
  const detail = parseDetail(run.detail);
  const isDiag = Boolean(detail && detail.tips.length > 0);
  const diagTone = run.outcome === 'failed' ? 'bad' : 'warn';
  return (
    <div className="runsteps">
      {landed !== undefined && (
        <p>开始接管 <b className="num">{secs(landed)} 秒</b>后放上{lead > 0 && <>，从小爱听清算起 <b className="num">{secs(lead + landed)} 秒</b></>}</p>
      )}
      {detail && (
        isDiag ? (
          <div className={`run-diag run-diag-${diagTone}`}>
            <p className="run-diag-head">{detail.headline}</p>
            <ul className="run-tips">
              {detail.tips.map((tip, i) => <li key={i}>{tip}</li>)}
            </ul>
          </div>
        ) : (
          <p className="muted">{detail.headline}</p>
        )
      )}
      <ol>
        {(run.steps ?? []).map((s, i) => (
          <li key={i} className={s.ok ? '' : 'bad'}>
            <span className="num">{secs(s.at_ms)}</span>
            <span>{stepLabel(s.step)}</span>
            <span className="muted">{s.detail}</span>
          </li>
        ))}
      </ol>
    </div>
  );
}

export function RunRow({ run, autoOpen }: { run: TakeoverRun; autoOpen?: boolean }) {
  const o = outcome(run);
  const shouldOpen = Boolean(autoOpen && (run.outcome === 'dispatched' || run.outcome === 'failed'));
  const [open, setOpen] = useState(shouldOpen);
  useEffect(() => {
    if (shouldOpen) setOpen(true);
  }, [shouldOpen, run.id]);
  return (
    <li>
      <details className="run" open={open} onToggle={(e) => setOpen(e.currentTarget.open)}>
        <summary>
          <span className="num">{clock(run.started_ms)}</span>
          <span>{run.device_name || run.device_id}</span>
          <span className="muted run-src">{run.source}</span>
          <span className={`tag tag-${o.tone}`}>{run.outcome === 'running' && <span className="spinner spinner-tiny" />}{o.text}</span>
        </summary>
        <RunSteps run={run} />
      </details>
    </li>
  );
}
