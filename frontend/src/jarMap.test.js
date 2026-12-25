import assert from 'node:assert/strict';
import { test } from 'node:test';
import { around, broughtInBy, graphOf, layout, versionsOf, waysTo } from './jarMap.js';

const node = (name, children = [], more = {}) => ({
  groupId: 'g', artifactId: name, version: '1', type: 'jar', status: 'used', usedVersion: null, children, ...more,
});
const repeat = (name) => node(name, [], { status: 'repeat' });
const size = () => ({ width: 100, height: 30 });
const place = (tree, title) => {
  const graph = graphOf(tree, title);
  const map = layout(graph, size);
  return { graph, map, at: new Map(map.boxes.map((box) => [box.artifactId, box])) };
};

// web needs json, log and driver. json needs log as well, in an older version.
const WEB = [
  node('web', [
    node('json', [node('log', [], { status: 'replaced', version: '0', usedVersion: '1' })]),
    node('log'),
    node('driver', [repeat('log')]),
  ]),
];

test('has every jar once, with a line from each jar that needs it', () => {
  const { jars, links } = graphOf(WEB);
  assert.deepEqual(jars.map((jar) => jar.key).sort(), ['g:driver:1', 'g:json:1', 'g:log:1', 'g:web:1']);
  assert.deepEqual(links.filter((link) => link.to === 'g:log:1').map((link) => link.from).sort(), ['g:driver:1', 'g:json:1', 'g:web:1']);
});

test('remembers which line asked for another version', () => {
  const { links } = graphOf(WEB);
  assert.equal(links.find((link) => link.from === 'g:json:1' && link.to === 'g:log:1').wanted, '0');
  assert.equal(links.find((link) => link.from === 'g:web:1' && link.to === 'g:log:1').wanted, null);
});

test('says which versions lost, who asked for them, and what the used one comes from', () => {
  const old = (version) => node('log', [], { status: 'replaced', version, usedVersion: '1' });
  const graph = graphOf([node('log'), node('json', [old('0.8')]), node('web', [old('0.9')]), node('pool', [old('0.8')])], 'shop');
  assert.deepEqual(versionsOf(graph, 'g:log:1'), {
    used: { version: '1', from: ['shop'] },
    others: [{ version: '0.8', from: ['json', 'pool'] }, { version: '0.9', from: ['web'] }],
  });
  assert.equal(versionsOf(graph, 'g:json:1'), null);
});

test('names dependencyManagement when it sets the version, also for a repeat', () => {
  const first = graphOf([node('web', [node('codec', [], { managedFrom: '0.5' })])], 'shop');
  assert.deepEqual(versionsOf(first, 'g:codec:1'), {
    used: { version: '1', from: ['dependencyManagement'] }, others: [{ version: '0.5', from: ['web'] }],
  });
  const second = graphOf([node('a', [node('codec')]), node('b', [node('codec', [], { status: 'repeat', managedFrom: '0.5' })])], 'shop');
  assert.deepEqual(versionsOf(second, 'g:codec:1').used.from, ['dependencyManagement']);
});

test('a version set in the project beats dependencyManagement', () => {
  const lost = node('codec', [], { status: 'replaced', version: '2', usedVersion: '1', managedFrom: '0.5' });
  const graph = graphOf([node('codec'), node('web', [lost])], 'shop');
  assert.deepEqual(versionsOf(graph, 'g:codec:1'), {
    used: { version: '1', from: ['shop'] }, others: [{ version: '0.5', from: ['web'] }],
  });
});

test('for Gradle, names everybody who asked for the used version', () => {
  const tree = [
    node('a', [node('log', [], { managedFrom: '0.5' })]), node('b', [repeat('log')]), node('c', [repeat('log')]),
    node('d', [node('codec', [], { managedFrom: '0.7' })]),
  ];
  const graph = graphOf(tree, 'shop');
  assert.deepEqual(versionsOf(graph, 'g:log:1', true).used.from, ['b', 'c']);
  assert.deepEqual(versionsOf(graph, 'g:codec:1', true).used.from, ['a constraint or platform']);
});

test('starts at the project when there is one', () => {
  const { at } = place([node('a'), node('b')], 'shop');
  assert.equal(at.get('shop').column, 0);
  assert.equal(at.get('a').column, 1);
  assert.equal(at.get('b').column, 1);
});

test('puts a jar to the right of all that need it', () => {
  const { graph, map } = place(WEB);
  const column = new Map(map.boxes.map((box) => [box.key, box.column]));
  graph.links.forEach((link) => assert.ok(column.get(link.from) < column.get(link.to), link.id));
  assert.equal(column.get('g:log:1'), 2);
});

test('draws every line, and lets lines to the same jar run together', () => {
  const { graph, map } = place([node('a', [node('b', [node('c', [node('d', [node('z')])])]), repeat('z')]), node('e', [repeat('z')])], 'shop');
  const drawn = new Set(map.lines.flatMap((line) => line.links));
  graph.links.forEach((link) => assert.ok(drawn.has(link.id), link.id));
  assert.ok(map.lines.some((line) => line.links.includes('g:a:1>g:z:1') && line.links.includes('g:e:1>g:z:1')));
});

test('finds the ways to a jar, and what a jar brings in', () => {
  const { links } = graphOf(WEB);
  assert.deepEqual([...waysTo(links, 'g:json:1').jars].sort(), ['g:json:1', 'g:web:1']);
  assert.equal(waysTo(links, 'g:log:1').lines.size, 5);
  assert.deepEqual([...broughtInBy(links, 'g:json:1')].sort(), ['g:json:1', 'g:log:1']);
});

test('leaves out all that has nothing to do with a jar', () => {
  // json and driver both need log, and web needs log itself. Only json is asked about.
  const { jars, links } = around(graphOf([...WEB, node('other', [repeat('log')])], 'shop'), 'g:json:1');
  assert.deepEqual(jars.map((jar) => jar.artifactId).sort(), ['json', 'log', 'shop', 'web']);
  assert.deepEqual(links.map((link) => link.id).sort(), ['>g:web:1', 'g:json:1>g:log:1', 'g:web:1>g:json:1']);
});

test('survives libraries that need each other', () => {
  const { graph, map } = place([node('a', [node('b', [node('c', [repeat('a')])])])]);
  assert.equal(map.boxes.length, 3);
  assert.equal(map.lines.length, graph.links.length);
  map.lines.forEach((line) => assert.doesNotMatch(line.path, /NaN|undefined/));
});

function largeTree() {
  // The same numbers every time, so a failure can be repeated.
  let seed = 7;
  const random = (n) => (seed = (seed * 48271) % 2147483647) % n;
  const seen = new Set();
  const grow = (depth) => {
    const name = `lib${random(160)}`;
    if (seen.has(name)) return repeat(name);
    seen.add(name);
    return node(name, depth > 6 ? [] : Array.from({ length: random(5) }, () => grow(depth + 1)));
  };
  return Array.from({ length: 12 }, () => grow(0));
}

const FLOWS = { 'from left to right': {}, 'from top to bottom': { down: true }, 'in rows that fit a window': { down: true, limit: 800 } };
for (const [name, options] of Object.entries(FLOWS)) {
  test(`keeps boxes apart and inside the map, also in a large tree, ${name}`, () => {
    const graph = graphOf(largeTree(), 'shop');
    const map = layout(graph, size, options);
    assert.ok(graph.jars.length > 60, `${graph.jars.length} jars`);
    assert.equal(map.boxes.length, graph.jars.length);
    map.boxes.forEach((a, i) => {
      assert.ok(a.y - a.height / 2 >= -0.01 && a.y + a.height / 2 <= map.height + 0.01, `${a.key} is too high or low`);
      assert.ok(a.x >= -0.01 && a.x + a.width <= map.width + 0.01, `${a.key} is too far left or right`);
      map.boxes.slice(i + 1).forEach((b) => {
        const apart = Math.abs(a.y - b.y) >= (a.height + b.height) / 2 || a.x + a.width <= b.x || b.x + b.width <= a.x;
        assert.ok(apart, `${a.key} and ${b.key}`);
      });
    });
    const drawn = new Set(map.lines.flatMap((line) => line.links));
    graph.links.forEach((link) => assert.ok(drawn.has(link.id), link.id));
  });
}

test('from top to bottom, a jar is below all that need it', () => {
  const graph = graphOf(WEB);
  const at = new Map(layout(graph, size, { down: true }).boxes.map((box) => [box.key, box]));
  graph.links.forEach((link) => assert.ok(at.get(link.from).y + 30 < at.get(link.to).y, link.id));
});

test('splits a row that is too wide, and keeps every jar below those that need it', () => {
  const tree = [node('a', [node('z')]), ...Array.from({ length: 9 }, (_, n) => node(`b${n}`))];
  const graph = graphOf(tree, 'shop');
  const map = layout(graph, size, { down: true, limit: 400 });
  const rows = Map.groupBy(map.boxes, (box) => box.y);
  rows.forEach((row) => assert.ok(row.length <= 3, `${row.length} in a row`));
  // The lines to the rows below need some room next to the three jars.
  assert.ok(map.width <= 500, `${map.width} wide`);
  const at = new Map(map.boxes.map((box) => [box.key, box]));
  graph.links.forEach((link) => assert.ok(at.get(link.from).y < at.get(link.to).y, link.id));
  // What needs something stands in the last of the rows, right above it.
  assert.equal(at.get('g:z:1').column, at.get('g:a:1').column + 1);
});

test('an empty tree gives an empty map', () => {
  assert.deepEqual(layout(graphOf([]), size), { boxes: [], lines: [], width: 0, height: 0 });
});
