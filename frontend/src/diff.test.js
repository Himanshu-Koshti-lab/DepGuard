import { test } from 'node:test';
import assert from 'node:assert/strict';
import { fold, lineDiff } from './diff.js';

const short = (lines) => lines.map((l) => ({ same: ' ', removed: '-', added: '+' })[l.kind] + l.text).join('|');

test('shows a changed line as removed and added', () => {
  assert.equal(short(lineDiff('a\n1\nb', 'a\n2\nb')), ' a|-1|+2| b');
});

test('shows added blocks, also with Windows line endings', () => {
  assert.equal(short(lineDiff('a\r\nb', 'a\r\nx\r\ny\r\nb')), ' a|+x|+y| b');
});

test('keeps what lies between two changes', () => {
  assert.equal(short(lineDiff('1\nsame\n2', '3\nsame\n4')), '-1|+3| same|-2|+4');
  assert.equal(short(lineDiff('a\nb', 'a\nb')), ' a| b');
});

test('folds long unchanged stretches', () => {
  const lines = lineDiff('1\n2\n3\n4\n5\n6', '1\n2\n3\n4\n5\nnew');
  assert.deepEqual(fold(lines, 1).map((l) => l.kind), ['gap', 'same', 'removed', 'added']);
  assert.equal(fold(lines, 1)[0].count, 4);
});

test('does not show the line break at the end as an empty line', () => {
  assert.deepEqual(lineDiff('a\nb\n', 'a\nc\n').map((l) => l.kind + l.text), ['samea', 'removedb', 'addedc']);
  assert.deepEqual(lineDiff('', ''), []);
});
