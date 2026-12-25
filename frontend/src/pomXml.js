/** Builds the XML shown next to the tree. Nothing here touches the page, so it can be tested alone. */

const name = (node) => `${node.groupId}:${node.artifactId}`;

function* walk(nodes, path = []) {
  for (const node of nodes) {
    const here = [...path, node];
    yield here;
    yield* walk(node.children, here);
  }
}

/** The route from a direct dependency down to the copy of the jar that is in use. */
export function pathTo(tree, key, keyOf) {
  for (const path of walk(tree)) {
    const node = path.at(-1);
    if (node.status === 'used' && keyOf(node) === key) return path;
  }
  return null;
}

/**
 * Every direct dependency that brings the jar in, at any depth. The tree lists the contents of a
 * library only once, so a repeat is followed to the place where its contents are listed.
 */
export function broughtInBy(tree, jar) {
  const needs = new Map();
  for (const path of walk(tree)) {
    const node = path.at(-1);
    if (node.status === 'used') needs.set(name(node), node.children.map(name));
  }
  const reaches = (from, seen = new Set()) => {
    if (seen.has(from)) return false;
    seen.add(from);
    return (needs.get(from) ?? []).some((child) => child === name(jar) || reaches(child, seen));
  };
  return tree.filter((direct) => name(direct) !== name(jar) && reaches(name(direct)));
}

/**
 * One <dependency> block as lines. A line that has to be added or changed has marked set.
 * options.version replaces the version, options.without lists libraries to exclude.
 */
export function dependencyLines(node, { version, without = [], added = false } = {}) {
  const lines = [];
  const add = (depth, text, marked = added) => lines.push({ text: '  '.repeat(depth) + text, marked });

  add(0, '<dependency>');
  add(1, `<groupId>${node.groupId}</groupId>`);
  add(1, `<artifactId>${node.artifactId}</artifactId>`);
  if (version) {
    add(1, `<version>${version}</version>`, true);
  } else if (!node.versionLeftOut) {
    add(1, `<version>${node.version}</version>`);
  }
  if (node.type && node.type !== 'jar') add(1, `<type>${node.type}</type>`);
  if (node.classifier) add(1, `<classifier>${node.classifier}</classifier>`);
  if (node.scope && node.scope !== 'compile') add(1, `<scope>${node.scope}</scope>`);
  if (without.length > 0) {
    add(1, '<exclusions>', true);
    for (const library of without) {
      add(2, '<exclusion>', true);
      add(3, `<groupId>${library.groupId}</groupId>`, true);
      add(3, `<artifactId>${library.artifactId}</artifactId>`, true);
      add(2, '</exclusion>', true);
    }
    add(1, '</exclusions>', true);
  }
  add(0, '</dependency>');
  return lines;
}

/**
 * The change to pom.xml that gets rid of a vulnerable jar.
 *
 * A jar that was asked for directly only needs a new version. A jar that another library brings in
 * is left out of that library and added again with the fixed version. The new entry goes first,
 * because Maven settles ties by order, and the libraries it needs should win such a tie as well.
 */
export function fixFor(tree, jar, fixedBy) {
  if (tree.some((direct) => name(direct) === name(jar))) {
    return fixedBy ? { kind: 'version', lines: dependencyLines(jar, { version: fixedBy }), from: [] } : null;
  }
  const from = broughtInBy(tree, jar);
  const lines = from.flatMap((direct) => dependencyLines(direct, { without: [jar] }));
  return fixedBy
    ? { kind: 'replace', lines: [...dependencyLines(jar, { version: fixedBy, added: true }), ...lines], from }
    : { kind: 'leave-out', lines, from };
}

/** How big an update is: patch for 2.14.1 to 2.14.2, minor for 2.14.1 to 2.17.1, major for 2 to 3. */
export function step(from, to) {
  const [a, b] = [from, to].map((version) => version.split(/[.\-_+]/));
  if (a[0] !== b[0]) return 'major';
  return (a[1] || '0') === (b[1] || '0') ? 'patch' : 'minor';
}

/** Other jars released together with this one, which usually have to stay on the same version. */
export function releasedWith(tree, jar) {
  const found = new Set();
  for (const path of walk(tree)) {
    const node = path.at(-1);
    if (node.status === 'used' && node.groupId === jar.groupId && node.version === jar.version && name(node) !== name(jar)) {
      found.add(node.artifactId);
    }
  }
  return [...found];
}
