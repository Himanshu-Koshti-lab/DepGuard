import assert from 'node:assert/strict';
import { test } from 'node:test';
import { drift, nebula, REACH, SPARE, starTile } from './sky.js';

const BLUE = [64, 141, 194];
const GOLD = [215, 176, 95];
const box = (x, y, colour) => ({ x, y, width: 100, height: 30, colour });
const dotsOf = (sky) => Array.from({ length: sky.columns * sky.rows }, (_, n) => [...sky.dots.slice(n * 4, n * 4 + 4)]);

test('the stars are the same every time, and none is cut at the edge of its tile', () => {
  const options = { size: 400, count: 80, largest: 1.6, seed: 5 };
  assert.equal(starTile(options), starTile(options));
  const svg = decodeURIComponent(starTile(options));
  const stars = [...svg.matchAll(/cx="([\d.]+)" cy="([\d.]+)" r="([\d.]+)"/g)].map((match) => match.slice(1).map(Number));
  assert.equal(stars.length, 80);
  stars.forEach(([x, y, r]) => assert.ok(Math.min(x, y, 400 - x, 400 - y) >= r - 0.1, `${x} ${y} ${r}`));
});

test('stars follow the map at first, and never show their edge', () => {
  assert.equal(drift(0, 0.1), 0);
  assert.ok(Math.abs(drift(100, 0.1) - 10) < 0.1);
  assert.ok(drift(300, 0.1) < drift(600, 0.1));
  [-1e6, 1e6].forEach((far) => assert.ok(Math.abs(drift(far, 0.2)) <= SPARE));
});

test('a nebula has the colour of its family, and fades out before the edge of the picture', () => {
  const sky = nebula([box(0, 15, BLUE), box(300, 15, BLUE)], { width: 400, height: 30 });
  assert.equal(sky.dots.length, sky.columns * sky.rows * 4);
  assert.ok(sky.width >= 400 + 2 * REACH && sky.height >= 30 + 2 * REACH);
  const dots = dotsOf(sky);
  const seen = dots.filter((dot) => dot[3] > 0);
  assert.ok(seen.length > 100, `${seen.length} dots`);
  seen.forEach((dot) => dot.slice(0, 3).forEach((part, index) => assert.ok(Math.abs(part - BLUE[index]) <= 1, `${dot}`)));
  const edge = dots.filter((_, n) => n < sky.columns || n % sky.columns === 0 || n >= dots.length - sky.columns);
  edge.forEach((dot) => assert.ok(dot[3] < 8, `${dot}`));
});

test('the colours of two families mix where they meet', () => {
  const sky = nebula([box(0, 15, BLUE), box(180, 15, GOLD)], { width: 280, height: 30 });
  const reds = dotsOf(sky).filter((dot) => dot[3] > 0).map((dot) => dot[0]);
  assert.ok(reds.some((red) => red > 90 && red < 190));
});

test('without jars the sky is empty', () => {
  assert.ok(nebula([], { width: 0, height: 0 }).dots.every((part) => part === 0));
});
