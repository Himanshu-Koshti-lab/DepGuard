import { useEffect, useMemo, useRef, useState } from 'react';
import { vulnerabilityCount } from './Vulnerabilities.jsx';
import { jarKey } from './useVulnerabilities.js';
import { configurationFor, gradleFix, gradleLines } from './gradleSnippet.js';
import { graphOf, versionsOf } from './jarMap.js';
import { familiesOf, familyOf } from './families.js';
import { dependencyLines, fixFor, pathTo, releasedWith, step } from './pomXml.js';

const list = (names) => (names.length < 2 ? names.join('') : `${names.slice(0, -1).join(', ')} and ${names.at(-1)}`);

/** Code to copy. Tags are toned down, so the names and versions stand out. */
function Code({ lines, label, copyLabel, wrap }) {
  const [copied, setCopied] = useState('');

  async function copy() {
    try {
      await navigator.clipboard.writeText(lines.map((line) => line.text).join('\n'));
      setCopied('Copied');
    } catch {
      setCopied('Copying was blocked by the browser');
    }
    setTimeout(() => setCopied(''), 2000);
  }

  return (
    <div className={wrap ? 'xml wrap' : 'xml'}>
      <pre aria-label={label}>
        {lines.map((line, index) => (
          <span key={index} className={line.marked ? 'marked' : undefined}>
            {line.text.split(/(<[^>]+>)/).map((part, at) => (part.startsWith('<') ? <i key={at}>{part}</i> : part))}
            {'\n'}
          </span>
        ))}
      </pre>
      <button type="button" className="quiet" onClick={copy}>
        {copied || copyLabel}
      </button>
    </div>
  );
}

function Fix({ tree, jar, report, gradle, copyLabel }) {
  const fix = gradle ? gradleFix(tree, jar, report.fixedBy, gradle) : fixFor(tree, jar, report.fixedBy);
  const together = report.fixedBy ? releasedWith(tree, jar) : [];
  if (!fix) {
    return <p>No version fixes everything here yet, and your project asks for this jar directly.</p>;
  }
  const from = list(fix.from.map((direct) => direct.artifactId));
  return (
    <>
      <p>
        {fix.kind === 'version' && `Change the version to ${report.fixedBy}. That is a ${step(jar.version, report.fixedBy)} update.`}
        {fix.kind === 'replace' &&
          `Leave it out of ${from}, and add version ${report.fixedBy} yourself, a ${step(jar.version, report.fixedBy)} update. Put the new entry first.`}
        {fix.kind === 'constraint' &&
          `It comes in through ${from}. Raise it to ${report.fixedBy}, a ${step(jar.version, report.fixedBy)} update, with ${gradle.springManagement ? "an entry for Spring's plugin" : 'a constraint'}.`}
        {fix.kind === 'leave-out' &&
          `No version fixes everything here yet. If your project works without this jar, leave it out of ${from}.`}
      </p>
      <Code lines={fix.lines} label={`The change that fixes ${jar.artifactId}`} copyLabel={copyLabel} wrap={gradle} />
      <p className="soft">The green lines are the ones to add or change.</p>
      {together.length > 0 && (
        <p className="soft">
          {list(together.length > 4 ? [...together.slice(0, 3), `${together.length - 3} more`] : together)}{' '}
          {together.length === 1 ? 'comes' : 'come'} from the same group in the same version. Such jars usually have to
          stay on one version, so look at the map again after this change.
        </p>
      )}
    </>
  );
}

/** The versions a jar was asked for in, when they differ: which one is used, and who asked for the others. */
function Versions({ versions, gradle }) {
  const { used, others } = versions;
  const managed = used.from[0] === 'dependencyManagement';
  return (
    <>
      <h4>{others.length === 1 ? 'A replaced version' : 'Replaced versions'}</h4>
      <ul className="versions">
        <li>
          <strong>{used.version}</strong> is used, from {list(used.from)}
        </li>
        {others.map(({ version, from }) => (
          <li key={version}>
            <s>{version}</s> was asked for by {list(from)}
          </li>
        ))}
      </ul>
      <p className="soft">
        {gradle && 'Gradle takes the newest version, unless the build says otherwise.'}
        {!gradle && managed && 'A version in dependencyManagement counts for the whole tree.'}
        {!gradle && !managed && 'Maven takes the version closest to your project, even if another one is newer.'}
      </p>
    </>
  );
}

/**
 * Everything about the picked jar: where it comes from, how it is written, and how to fix
 * it. gradle holds the style of the build file, or is null for Maven. title names the project, if there is one.
 */
export default function DetailPanel({ tree, title, selected, check, gradle, onClose }) {
  const copyLabel = gradle ? 'Copy' : 'Copy XML';
  const heading = useRef(null);
  const opener = useRef(null);
  const path = pathTo(tree, selected, jarKey);
  const jar = path?.at(-1);
  const report = check.byJar.get(selected);
  const graph = useMemo(() => graphOf(tree, title), [tree, title]);
  const versions = useMemo(() => versionsOf(graph, selected, Boolean(gradle)), [graph, selected, Boolean(gradle)]);
  const colours = useMemo(() => new Map(familiesOf(graph.jars).map((family) => [family.key, family.colour])), [graph]);
  // Gradle leaves a library that was not found out of its jars, so it was not looked up either.
  const checked = !gradle || gradle.classpaths.some((c) => c.jars.some((one) => jarKey(one) === selected));

  function close() {
    onClose();
    opener.current?.focus({ preventScroll: true });
  }

  // Moves the keyboard to the panel for each jar that is picked, and remembers where it came from.
  useEffect(() => {
    if (document.activeElement !== heading.current) opener.current = document.activeElement;
    heading.current?.focus({ preventScroll: true });
  }, [selected]);

  useEffect(() => {
    const onKey = (event) => event.key === 'Escape' && close();
    document.addEventListener('keydown', onKey);
    return () => document.removeEventListener('keydown', onKey);
  });

  if (!jar) return null;
  return (
    <aside className="panel" aria-label={`Details of ${jar.artifactId}`}>
      <header className={`hue-${colours.get(familyOf(jar.groupId)) ?? 'none'}`}>
        <button type="button" className="close" onClick={close} aria-label="Close" />
        <h3 ref={heading} tabIndex={-1}>
          {jar.artifactId} <span className="version">{jar.version}</span>
        </h3>
        <p className="group">{jar.groupId}</p>
        <p className="soft">
          {path.length === 1
            ? 'Your project asks for it directly.'
            : `Comes in through ${path.slice(0, -1).map((step) => step.artifactId).join(', then ')}.`}
          {!gradle && ` Its scope is ${jar.scope}.`}
        </p>
      </header>

      {jar.problem && (
        <p className="trouble">
          {jar.problem === 'missing'
            ? 'No repository has this library, so what it needs is not shown. If you know where it comes from, add that place under Repositories.'
            : 'Its pom has errors, so something it needs may be missing here.'}
        </p>
      )}

      {report ? (
        <ul className="known">
          {report.vulnerabilities.map((v) => (
            <li key={v.name}>
              <span className={`severity ${v.severity}`}>{v.severity}</span>{' '}
              <a href={v.url} target="_blank" rel="noreferrer">
                {v.name}
              </a>{' '}
              {v.summary}
            </li>
          ))}
        </ul>
      ) : (
        <p>
          {check.state === 'done' && (checked ? 'No known vulnerabilities.' : 'Not checked for vulnerabilities.')}
          {check.state === 'checking' && 'Checking for known vulnerabilities…'}
          {check.state === 'failed' && 'Not checked for vulnerabilities.'}
        </p>
      )}

      {versions && <Versions versions={versions} gradle={gradle} />}

      <h4>{gradle ? 'In Gradle' : 'Its XML'}</h4>
      <Code
        lines={gradle ? gradleLines(jar, gradle.quote, configurationFor(tree, jar, gradle.classpaths, gradle.key)) : dependencyLines(jar)}
        label={gradle ? `${jar.artifactId} as a Gradle dependency` : `The XML of ${jar.artifactId}`}
        copyLabel={copyLabel}
        wrap={gradle}
      />

      {report && (
        <>
          <h4>
            How to fix{' '}
            {report.vulnerabilities.length === 1 ? 'it' : `all ${vulnerabilityCount(report.vulnerabilities.length)}`}
          </h4>
          <Fix tree={tree} jar={jar} report={report} gradle={gradle} copyLabel={copyLabel} />
        </>
      )}
    </aside>
  );
}
