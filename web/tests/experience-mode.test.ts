import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { allowedPlace, resolveExperience, resolveSourceAction, bindIdentityScope, remoteEnabled, experienceVersion } from '../src/experience.ts';
import type { Session } from '../src/api.ts';

const cases = JSON.parse(readFileSync(new URL('../../native-core/testdata/policy_cases.json', import.meta.url), 'utf8'));
for (const vector of cases) {
  if (vector.request.op !== 'experience') continue;
  test(`纯听权限 · ${vector.name}`, () => {
    if (vector.error) assert.throws(() => resolveExperience(vector.request));
    else assert.deepEqual(resolveExperience(vector.request), vector.expected);
  });
}

test('纯听禁用过期深链并隔离会话', () => {
  assert.ok(allowedPlace({ page: 'library', kind: 'playlist', id: 'demo' }));
  assert.ok(!allowedPlace({ page: 'home', id: 'old' }));
  assert.ok(!allowedPlace({ page: 'library', kind: 'missing' }));
  assert.ok(!allowedPlace({ page: 'speakers' }));
  const current = { server_id: 'demo', authenticated: true, user: { id: 2 }, experience: { mode: 'local_player' } } as Session;
  assert.equal(bindIdentityScope(current).next, 'demo:2');
  assert.equal(remoteEnabled(), false);
  const revision = experienceVersion();
  assert.equal(bindIdentityScope(current).sameUser, true);
  assert.equal(experienceVersion(), revision);
  assert.equal(bindIdentityScope({ ...current, server_id: 'elsewhere' }).reset, true);
  assert.notEqual(experienceVersion(), revision);
  bindIdentityScope(null);
});

test('纯听左下角智能上下文：明确来源 → 专辑/歌手 → 空态随机听听', () => {
  assert.deepEqual(resolveSourceAction(null), { kind: 'random', label: '随机听听' });
  assert.deepEqual(
    resolveSourceAction({ artist: '歌手甲', album: '专辑甲', album_id: 'alb-1' }, { place: { page: 'library', kind: 'playlist', id: 'p1' }, name: '深夜循环' }),
    { kind: 'source', label: '深夜循环', place: { page: 'library', kind: 'playlist', id: 'p1' }, restoreSearch: false },
  );
  // 曲库根路径不作为重复来源，自动退化到当前专辑/歌手
  assert.deepEqual(
    resolveSourceAction({ artist: '歌手甲', album: '专辑甲', album_id: 'alb-1' }, { place: { page: 'library' }, name: '曲库' }),
    { kind: 'album', label: '专辑甲', place: { page: 'library', kind: 'album', id: 'alb-1' } },
  );
  assert.deepEqual(
    resolveSourceAction({ artist: '歌手乙', album: '无编号专辑' }),
    { kind: 'artist', label: '歌手乙', place: { page: 'library', kind: 'artist', id: '歌手乙' } },
  );
  assert.deepEqual(
    resolveSourceAction({ artist: '在线歌手', album: '在线专辑', online: 'kugou:123' }),
    { kind: 'search', label: '在线歌手', query: '在线歌手', by: 'artist' },
  );
  assert.deepEqual(
    resolveSourceAction({ artist: '', album: '纯专辑名', online: 'kugou:456' }),
    { kind: 'search', label: '纯专辑名', query: '纯专辑名', by: 'album' },
  );
  assert.deepEqual(resolveSourceAction({ artist: '', album: '' }), { kind: 'random', label: '随机听听' });
});
