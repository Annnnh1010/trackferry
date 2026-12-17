import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { parseLRC } from '../src/lyrics.ts';
import { step } from '../src/playlist.ts';
import type { PlayMode } from '../src/api.ts';

const rows = (name: string) => readFileSync(new URL(`../../native-core/testdata/${name}.tsv`, import.meta.url), 'utf8')
  .trim().split(/\r?\n/).map(row => row.split('\t'));

test('歌曲切换遵循各端共享行为', () => {
  for (const [mode, count, index, event, next] of rows('playback')) {
    assert.equal(step(Number(count), Number(index), 1, mode as PlayMode, event === 'manual') ?? -1, Number(next), `${mode} ${event}`);
  }
});

test('歌词时间与文本遵循各端共享行为', () => {
  for (const [source, at, text] of rows('lyrics')) {
    const first = parseLRC(source.replaceAll('\\n', '\n'))[0];
    assert.equal(first.at, Number(at), source);
    assert.equal(first.text, text.replaceAll('\\n', '\n'), source);
  }
});
