import type { WriteTarget } from '../api';

export function WriteResults({ targets }: { targets: WriteTarget[] }) {
  return <ul className="write-results">
    {targets.map((target) => <li key={target.id}>
      <b>{target.name}</b>
      <small className={target.status === 'failed' ? 'field-error' : 'muted'}>
        {target.message || (target.status === 'changed' ? '已更新' : target.status === 'queued' ? '正在转存到曲库，完成后自动同步' : '没变化')}
      </small>
    </li>)}
  </ul>;
}
