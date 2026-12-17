import { test } from 'node:test';
import assert from 'node:assert/strict';
import { QUEUE_CASES, upcoming } from '../src/listRules.ts';

test('「接下来」排法和各端共用用例一致', () => {
  for (const c of QUEUE_CASES) assert.deepEqual(upcoming(c.count, c.pos, c.mode), c.want, JSON.stringify(c));
});
