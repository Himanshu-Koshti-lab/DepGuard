import assert from 'node:assert/strict';
import { test } from 'node:test';
import { diameterOf, neededBy, SUN, surfaceOf, SURFACES } from './planets.js';

test('counts the jars that need a jar', () => {
  const needs = neededBy([{ from: '', to: 'a' }, { from: '', to: 'b' }, { from: 'a', to: 'b' }]);
  assert.deepEqual([...needs], [['a', 1], ['b', 2]]);
});

test('a planet grows with the jars that need it, but never gets as large as the sun', () => {
  const sizes = [1, 2, 3, 5, 8].map(diameterOf);
  sizes.slice(1).forEach((size, index) => assert.ok(size > sizes[index], `${sizes}`));
  assert.ok(diameterOf(5000) < SUN);
  // The start of the map can be a library, which nothing needs.
  assert.equal(diameterOf(undefined), diameterOf(1));
});

test('a jar always has the same surface, and all surfaces are used', () => {
  assert.equal(surfaceOf('spring-core'), surfaceOf('spring-core'));
  const names = Array.from({ length: 60 }, (_, n) => `library-${n}`);
  assert.deepEqual([...new Set(names.map(surfaceOf))].sort(), [...SURFACES].sort());
});
