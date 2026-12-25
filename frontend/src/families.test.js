import assert from 'node:assert/strict';
import { test } from 'node:test';
import { COLOURS, familiesOf, familyOf } from './families.js';

const jars = (...groups) => groups.map((groupId) => ({ groupId }));

test('puts the parts of one project in one family', () => {
  assert.equal(familyOf('org.springframework'), familyOf('org.springframework.boot'));
  assert.equal(familyOf('com.fasterxml.jackson.core'), familyOf('com.fasterxml.jackson.datatype'));
  assert.equal(familyOf('jakarta.xml.bind'), familyOf('jakarta.persistence'));
});

test('keeps projects apart that only share a home', () => {
  assert.notEqual(familyOf('org.apache.kafka'), familyOf('org.apache.logging.log4j'));
  assert.notEqual(familyOf('com.google.guava'), familyOf('com.google.code.gson'));
  assert.equal(familyOf('commons-io'), 'commons-io');
});

test('names a family by what its groups share', () => {
  const [jackson, spring, one] = familiesOf(
    jars('com.fasterxml.jackson.core', 'com.fasterxml.jackson.core', 'com.fasterxml.jackson.datatype', 'org.springframework', 'org.springframework.boot', 'ch.qos.logback'),
  );
  assert.deepEqual([jackson.name, spring.name, one.name], ['com.fasterxml.jackson', 'org.springframework', 'ch.qos.logback']);
});

test('gives the colours to the largest families, and none to the rest or the project', () => {
  const many = jars(...Array.from({ length: COLOURS + 3 }, (_, n) => `org.lib${n}`), 'org.lib5');
  const families = familiesOf([{ project: true }, ...many]);
  assert.deepEqual([families[0].key, families[0].count, families[0].colour], ['org.lib5', 2, 0]);
  assert.equal(families.filter((family) => family.colour !== null).length, COLOURS);
  assert.equal(families.at(-1).colour, null);
});
