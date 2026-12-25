import { broughtInBy } from './pomXml.js';

/** Builds the Gradle lines shown next to the tree, for Groovy and Kotlin alike. */

const MAIN = ['runtimeClasspath', 'compileClasspath'];
const TESTS = 'testRuntimeClasspath';

/**
 * The configuration an entry for this jar has to be in to reach the classpath it was picked on.
 * What the project itself uses also counts for its tests, but annotation processors stand alone.
 */
export function configurationFor(tree, jar, classpaths = [], key = 'runtimeClasspath') {
  const same = (node) => node.groupId === jar.groupId && node.artifactId === jar.artifactId;
  const direct = tree.find(same);
  if (direct) return direct.scope;
  if (MAIN.includes(key)) return 'implementation';
  if (key === TESTS) {
    return classpaths.some((c) => MAIN.includes(c.key) && c.jars.some(same)) ? 'implementation' : 'testImplementation';
  }
  return broughtInBy(tree, jar)[0]?.scope ?? key;
}

const coordinate = (node, version = node.version) =>
  [node.groupId, node.artifactId, version, node.classifier].filter(Boolean).join(':');

const line = (text, marked = false) => ({ text, marked });

/** One dependency as a line. A changed version is marked. */
export const gradleLines = (node, quote, configuration, version) => [
  line(`${configuration}(${quote}${coordinate(node, version)}${quote})`, Boolean(version)),
];

/**
 * The change to the build file that gets rid of a vulnerable jar.
 * A jar that was asked for directly only needs a new version. Any other one gets a constraint, or an
 * entry for Spring's plugin when that decides on versions.
 */
export function gradleFix(tree, jar, fixedBy, { quote, springManagement, kotlin, classpaths, key }) {
  const direct = tree.find((node) => node.groupId === jar.groupId && node.artifactId === jar.artifactId);
  if (direct) {
    return fixedBy ? { kind: 'version', lines: gradleLines(direct, quote, direct.scope, fixedBy), from: [] } : null;
  }
  const from = broughtInBy(tree, jar);
  if (!fixedBy) {
    const lines = from.flatMap((node) => [
      line(`${gradleLines(node, quote, node.scope)[0].text} {`),
      line(`    exclude(group${kotlin ? ' =' : ':'} ${quote}${jar.groupId}${quote}, module${kotlin ? ' =' : ':'} ${quote}${jar.artifactId}${quote})`, true),
      line('}'),
    ]);
    return { kind: 'leave-out', lines, from };
  }
  const entry = `(${quote}${coordinate(jar, fixedBy)}${quote})`;
  const configuration = configurationFor(tree, jar, classpaths, key);
  const lines = springManagement
    ? ['dependencyManagement {', '    dependencies {', `        dependency${entry}`, '    }', '}'].map((text) => line(text, true))
    : [line('dependencies {'), line('    constraints {', true), line(`        ${configuration}${entry}`, true), line('    }', true), line('}')];
  return { kind: 'constraint', lines, from };
}

/** True for text that belongs on the Gradle screen and not on the Maven one. */
export const looksLikeGradle = (text) =>
  !text.includes('<') && /(^|\n)\s*(dependencies|plugins|buildscript|configurations|allprojects|subprojects)\s*\{/.test(text);

/** True for a build file in Kotlin, which is called build.gradle.kts. */
export const isKotlin = (text) =>
  /(^|\n)\s*(val\s|import\s+org\.gradle\.kotlin|`)|\bid\("|\bkotlin\("|\w\("[^"\n]+:[^"\n]+"\)/.test(text) &&
  !/(^|\n)\s*(def\s|id\s+['"]|\w+\s+['"][\w.-]+:)/.test(text);
