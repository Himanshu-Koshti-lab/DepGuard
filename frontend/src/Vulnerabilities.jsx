import { step } from './pomXml.js';
import { jarKey } from './useVulnerabilities.js';

const LEVELS = ['critical', 'high', 'medium', 'low', 'unrated'];

const NOTHING_TO_LIST = {
  checking: 'Checking these jars…',
  failed: 'The jars were not checked, so there is nothing to list.',
  done: 'No known vulnerabilities.',
};

export const count = (n, one, many = `${one}s`) => `${n} ${n === 1 ? one : many}`;
export const vulnerabilityCount = (n) => count(n, 'vulnerability', 'vulnerabilities');

/** The vulnerabilities of one jar in a few words, for a tooltip or a screen reader. */
export function inWords(jar) {
  const worst = jar.vulnerabilities[0].severity;
  const total = jar.vulnerabilities.length;
  if (worst === 'unrated') return vulnerabilityCount(total);
  return vulnerabilityCount(total) + (total === 1 ? `, ${worst}` : `, worst is ${worst}`);
}

/** The vulnerabilities of one jar in short: how many are at the worst level, and how many more there are. */
export function Levels({ jar }) {
  const worst = jar.vulnerabilities[0].severity;
  const atWorst = jar.vulnerabilities.filter((v) => v.severity === worst).length;
  const more = jar.vulnerabilities.length - atWorst;
  return (
    <span className="levels-short">
      <span className={`severity ${worst}`}>
        {atWorst} {worst}
      </span>
      {more > 0 && <span className="more">+{more}</span>}
    </span>
  );
}

/** One sentence that says where the check stands. */
export function CheckSummary({ check, onShow, where = '' }) {
  if (check.state === 'checking') {
    return <p className="check-summary">Checking these jars for known vulnerabilities…</p>;
  }
  if (check.state === 'failed') {
    return (
      <p className="check-summary problem">
        {check.message}{' '}
        <button type="button" className="link" onClick={check.retry}>
          Check again
        </button>
      </p>
    );
  }
  if (check.jars.length === 0) {
    return (
      <p className="check-summary clean">
        No known vulnerabilities in {check.checked === 1 ? 'this jar' : `${where ? 'the' : 'these'} ${check.checked} jars`}
        {where && ' of this project'}.
      </p>
    );
  }
  const all = check.jars.flatMap((jar) => jar.vulnerabilities);
  const levels = LEVELS.map((level) => [level, all.filter((v) => v.severity === level).length]).filter(([, n]) => n);
  return (
    <div className="check-summary">
      <p>
        <strong>
          {check.jars.length} of {count(check.checked, 'jar')}
        </strong>
        {where} {check.jars.length === 1 ? 'has' : 'have'} known vulnerabilities
      </p>
      <p className="levels">
        {levels.map(([level, n]) => (
          <span key={level} className={`severity ${level}`}>
            {n} {level}
          </span>
        ))}
        <button type="button" className="link" onClick={onShow}>
          Show them
        </button>
      </p>
    </div>
  );
}

export function matching(jars, filter) {
  const needle = filter.trim().toLowerCase();
  if (!needle) return jars;
  return jars.filter((jar) =>
    [jarKey(jar), ...jar.vulnerabilities.map((v) => v.name)].some((text) => text.toLowerCase().includes(needle)),
  );
}

export const asText = (jars) =>
  jars
    .flatMap((jar) =>
      jar.vulnerabilities.map(
        (v) => `${jarKey(jar)}  ${v.name}  ${v.severity}  ${v.fixedIn ? `fixed in ${v.fixedIn}` : 'no fix yet'}`,
      ),
    )
    .join('\n');

/** Every vulnerable jar with what is wrong and which version fixes it. */
export default function Vulnerabilities({ check, neededBy, filter, onPick }) {
  if (check.state !== 'done' || check.jars.length === 0) {
    return <p className="empty">{NOTHING_TO_LIST[check.state]}</p>;
  }
  const shown = matching(check.jars, filter);
  if (shown.length === 0) {
    return <p className="empty">No vulnerable jar matches “{filter.trim()}”.</p>;
  }
  return shown.map((jar) => {
    const parent = neededBy.get(jarKey(jar));
    return (
      <article className={`affected ${jar.vulnerabilities[0].severity}`} key={jarKey(jar)}>
        <header>
          <h3>
            {jar.artifactId} <span className="version">{jar.version}</span>
          </h3>
          <p className="group">{jar.groupId}</p>
          <p>
            {jar.fixedBy
              ? `Version ${jar.fixedBy} fixes ${jar.vulnerabilities.length === 1 ? 'this' : 'all of these'}, a ${step(jar.version, jar.fixedBy)} update.`
              : 'There is no version yet that fixes everything here.'}
          </p>
          <p className="soft">{parent ? `Needed by ${parent}.` : 'Asked for directly.'}</p>
          <button type="button" className="link" onClick={() => onPick(jar)}>
            Show the details
          </button>
        </header>
        <ul>
          {jar.vulnerabilities.map((v) => (
            <li key={v.name}>
              <span className={`severity ${v.severity}`}>{v.severity}</span>
              <span className="what">
                <a href={v.url} target="_blank" rel="noreferrer">
                  {v.name}
                </a>{' '}
                {v.summary}
              </span>
              <span className="fix">{v.fixedIn ? `Fixed in ${v.fixedIn}` : 'No fix yet'}</span>
            </li>
          ))}
        </ul>
      </article>
    );
  });
}
