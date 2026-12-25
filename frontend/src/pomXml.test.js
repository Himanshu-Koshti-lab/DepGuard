import { test } from 'node:test';
import assert from 'node:assert/strict';
import { broughtInBy, dependencyLines, fixFor, pathTo, releasedWith, step } from './pomXml.js';

const node = (coordinate, children = [], more = {}) => {
  const [groupId, artifactId, version] = coordinate.split(':');
  return { groupId, artifactId, version, type: 'jar', scope: 'compile', status: 'used', children, ...more };
};
const text = (lines) => lines.map((line) => line.text).join('\n');
const marked = (lines) => lines.filter((line) => line.marked).map((line) => line.text.trim());
const keyOf = (n) => `${n.groupId}:${n.artifactId}:${n.version}`;

test('writes a plain dependency', () => {
  assert.equal(
    text(dependencyLines(node('a:b:1', [], { scope: 'runtime', classifier: 'linux' }))),
    `<dependency>
  <groupId>a</groupId>
  <artifactId>b</artifactId>
  <version>1</version>
  <classifier>linux</classifier>
  <scope>runtime</scope>
</dependency>`,
  );
});

test('changes only the version of a jar that was asked for directly', () => {
  const log4j = node('org.apache.logging.log4j:log4j-core:2.14.1');
  const fix = fixFor([log4j], log4j, '2.17.1');
  assert.equal(fix.kind, 'version');
  assert.deepEqual(marked(fix.lines), ['<version>2.17.1</version>']);
});

test('leaves a jar out of the library that brings it in, and adds the fixed one first', () => {
  const lang = node('org.apache.commons:commons-lang3:3.12.0');
  const tree = [node('org.apache.commons:commons-text:1.10.0', [lang]), node('x:other:1')];
  const fix = fixFor(tree, lang, '3.18.0');
  assert.equal(fix.kind, 'replace');
  assert.equal(
    text(fix.lines),
    `<dependency>
  <groupId>org.apache.commons</groupId>
  <artifactId>commons-lang3</artifactId>
  <version>3.18.0</version>
</dependency>
<dependency>
  <groupId>org.apache.commons</groupId>
  <artifactId>commons-text</artifactId>
  <version>1.10.0</version>
  <exclusions>
    <exclusion>
      <groupId>org.apache.commons</groupId>
      <artifactId>commons-lang3</artifactId>
    </exclusion>
  </exclusions>
</dependency>`,
  );
  assert.ok(!marked(fix.lines).includes('<version>1.10.0</version>'));
});

test('finds every way in, also through a repeat whose contents are listed elsewhere', () => {
  const bad = node('x:bad:1');
  const tree = [
    node('x:first:1', [node('x:middle:1', [bad])]),
    node('x:second:1', [node('x:middle:1', [], { status: 'repeat' })]),
    node('x:third:1', [node('x:bad:0', [], { status: 'replaced', usedVersion: '1' })]),
    node('x:clean:1'),
  ];
  assert.deepEqual(broughtInBy(tree, bad).map((n) => n.artifactId), ['first', 'second', 'third']);
  assert.deepEqual(pathTo(tree, 'x:bad:1', keyOf).map((n) => n.artifactId), ['first', 'middle', 'bad']);
});

test('only leaves the jar out when no version fixes it', () => {
  const bad = node('x:bad:1');
  const fix = fixFor([node('x:app:1', [bad])], bad, null);
  assert.equal(fix.kind, 'leave-out');
  assert.ok(!text(fix.lines).includes('<version>null'));
  assert.equal(fixFor([bad], bad, null), null);
});

test('keeps a version out of the XML when the file has none', () => {
  const lines = dependencyLines(node('org.springframework.boot:spring-boot-starter-web:3.2.0', [], { versionLeftOut: true }));
  assert.ok(!text(lines).includes('<version>'));
});

test('survives libraries that need each other', () => {
  const tree = [node('x:a:1', [node('x:b:1', [node('x:a:1', [], { status: 'repeat' })])])];
  assert.deepEqual(broughtInBy(tree, node('x:nowhere:1')), []);
});

test('knows how big an update is', () => {
  assert.equal(step('2.14.1', '2.14.2'), 'patch');
  assert.equal(step('2.14.1', '2.17.1'), 'minor');
  assert.equal(step('5', '5.0.1'), 'patch');
  assert.equal(step('5.3.1', '6.0.0'), 'major');
});

test('names the jars released together', () => {
  const core = node('g:core:2');
  assert.deepEqual(releasedWith([core, node('g:api:2'), node('g:older:1'), node('h:api:2')], core), ['api']);
});
