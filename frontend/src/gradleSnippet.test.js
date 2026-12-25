import { test } from 'node:test';
import assert from 'node:assert/strict';
import { configurationFor, gradleFix, gradleLines, isKotlin, looksLikeGradle } from './gradleSnippet.js';

const node = (coordinate, children = [], more = {}) => {
  const [groupId, artifactId, version] = coordinate.split(':');
  return { groupId, artifactId, version, type: 'jar', scope: 'compile', status: 'used', children, ...more };
};
const text = (lines) => lines.map((l) => (l.marked ? '+' : ' ') + l.text).join('\n');
const kotlin = { quote: '"', springManagement: false, kotlin: true };

test('writes a dependency in the configuration it has', () => {
  assert.equal(text(gradleLines(node('a:b:1'), "'", 'runtimeOnly')), " runtimeOnly('a:b:1')");
});

test('changes the version of a direct dependency', () => {
  const log = node('org.log:core:2.14.1', [], { scope: 'api' });
  assert.equal(text(gradleFix([log], log, '2.17.1', kotlin).lines), '+api("org.log:core:2.17.1")');
  assert.equal(gradleFix([log], log, null, kotlin), null);
});

test('adds a constraint for a jar that something else brings in', () => {
  const lang = node('o:lang:3.0');
  const fix = gradleFix([node('o:text:1.0', [lang], { scope: 'implementation' })], lang, '3.5', kotlin);
  assert.deepEqual(fix.from.map((n) => n.artifactId), ['text']);
  assert.equal(text(fix.lines), ' dependencies {\n+    constraints {\n+        implementation("o:lang:3.5")\n+    }\n }');
});

test('puts a constraint where it reaches the jar', () => {
  const lang = node('o:lang:3.0');
  const processor = [node('o:gen:1.0', [lang], { scope: 'annotationProcessor' })];
  const tests = [node('o:mock:1.0', [lang], { scope: 'testImplementation' })];
  const run = { key: 'runtimeClasspath', jars: [lang] };
  assert.equal(configurationFor(processor, lang, [run], 'annotationProcessor'), 'annotationProcessor');
  assert.equal(configurationFor(tests, lang, [run], 'testRuntimeClasspath'), 'implementation');
  assert.equal(configurationFor(tests, lang, [], 'testRuntimeClasspath'), 'testImplementation');
  assert.equal(configurationFor(tests, tests[0], [], 'testRuntimeClasspath'), 'testImplementation');
});

test("uses Spring's block when Spring's plugin decides on versions", () => {
  const lang = node('o:lang:3.0');
  const fix = gradleFix([node('o:text:1.0', [lang])], lang, '3.5', { quote: "'", springManagement: true });
  assert.match(text(fix.lines), /dependencyManagement \{\n\+ {4}dependencies \{\n\+ {8}dependency\('o:lang:3.5'\)/);
});

test('leaves a jar out when nothing fixes it', () => {
  const bad = node('o:bad:1');
  const tree = [node('o:text:1.0', [bad], { scope: 'implementation' })];
  assert.equal(text(gradleFix(tree, bad, null, kotlin).lines), ' implementation("o:text:1.0") {\n+    exclude(group = "o", module = "bad")\n }');
  assert.match(text(gradleFix(tree, bad, null, { quote: "'" }).lines), /exclude\(group: 'o', module: 'bad'\)/);
});

test('tells build files apart', () => {
  assert.ok(looksLikeGradle("plugins { id 'java' }\ndependencies {\n}"));
  assert.ok(!looksLikeGradle('<project><dependencies>'));
  assert.ok(!looksLikeGradle('org.slf4j:slf4j-api:2.0.17'));
  assert.ok(isKotlin('plugins {\n    id("java")\n}'));
  assert.ok(isKotlin('dependencies { implementation("a:b:1") }'));
  assert.ok(!isKotlin("plugins {\n    id 'java'\n}\ndependencies { implementation(\"a:b:1\") }"));
});
