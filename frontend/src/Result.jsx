import { useEffect, useMemo, useRef, useState } from 'react';
import MapView from './MapView.jsx';
import DetailPanel from './DetailPanel.jsx';
import FixBar, { FixHint } from './FixBar.jsx';
import FixedFiles from './FixedFiles.jsx';
import { buildName } from './GradleBox.jsx';
import { isKotlin } from './gradleSnippet.js';
import { graphOf } from './jarMap.js';
import { fixGradle, fixPom } from './api.js';
import Vulnerabilities, { asText, CheckSummary, count, matching } from './Vulnerabilities.jsx';
import useVulnerabilities, { jarKey } from './useVulnerabilities.js';

const VIEWS = { map: 'Map', vulnerabilities: 'Vulnerabilities', text: 'Plain text' };

/** The files of a project before and after a fix, each with the name it has on disk. */
function filesOf(source, answer) {
  if (typeof source === 'string') {
    return [{ name: 'pom.xml', before: source, after: answer.pom }];
  }
  return [
    { name: buildName(source), before: source.build, after: answer.files.build },
    { name: 'gradle.properties', before: source.properties, after: answer.files.properties },
    { name: 'libs.versions.toml', before: source.catalog, after: answer.files.catalog },
  ].filter((file) => file.before || file.after);
}

/**
 * Everything about one result: the map of its jars, their vulnerabilities and the fix.
 * project and allJars are only set for Gradle, where a result is one classpath of a larger project.
 */
export default function Result({
  result,
  project = result,
  allJars = result.jars,
  source,
  library,
  faded,
  onVersion,
  onText,
  onProject,
  onPicked,
  children,
}) {
  const gradle = result.kind === 'gradle';
  const [view, setView] = useState('map');
  const [filter, setFilter] = useState('');
  const [copied, setCopied] = useState('');
  const [selected, setSelected] = useState(null); // the jar shown in the panel on the right
  const [limit, setLimit] = useState('minor');
  const [fix, setFix] = useState({ state: 'none' }); // none, busy, done or failed
  const fixing = useRef(null);

  const check = useVulnerabilities(allJars);
  const direct = useMemo(() => result.jars.filter((jar) => !jar.neededBy).length, [result]);
  const neededBy = useMemo(() => new Map(allJars.map((jar) => [jarKey(jar), jar.neededBy])), [allJars]);
  const total = result.jars.length;
  const name = library?.artifactId ?? result.title;
  const title = result.kind === 'dependency' ? null : name.split(':').at(-1); // a library is a jar in its own tree

  // A library that was not found can be on the map without being in the list of jars.
  const used = useMemo(() => new Set(graphOf(result.tree).jars.filter((jar) => jar.used).map((jar) => jar.key)), [result]);
  const picked = used.has(selected) ? selected : null;
  const pick = (jar) => {
    setSelected(jarKey(jar));
    onPicked?.(jarKey(jar));
  };

  // A new result makes an earlier fix meaningless.
  useEffect(() => {
    setFix({ state: 'none' });
    setView((now) => (now === 'fix' ? 'map' : now));
    return () => fixing.current?.abort();
  }, [project]);

  async function fixEverything(allowed = limit) {
    fixing.current?.abort();
    const controller = new AbortController();
    fixing.current = controller;
    setLimit(allowed);
    setFix((now) => ({ ...now, state: 'busy' }));
    try {
      const answer = await (gradle ? fixGradle : fixPom)(source, allowed, controller.signal);
      setFix({ state: 'done', answer });
      setSelected(null);
      setView('fix');
    } catch (problem) {
      if (controller.signal.aborted) return;
      setFix({ state: 'failed', message: problem.message });
      setView((now) => (now === 'fix' ? 'map' : now));
    }
  }

  function changeLimit(next) {
    // Once there is a fixed file, a new limit is applied to it right away.
    if (fix.state === 'none' || fix.state === 'failed') setLimit(next);
    else fixEverything(next);
  }

  const views = fix.answer ? { ...VIEWS, fix: gradle ? 'Fixed files' : 'Fixed pom.xml' } : VIEWS;

  function showVulnerabilities() {
    setFilter('');
    setView('vulnerabilities');
  }

  async function copy() {
    let text = result.text;
    if (view === 'vulnerabilities') text = asText(matching(check.jars, filter));
    try {
      await navigator.clipboard.writeText(text);
      setCopied('Copied');
    } catch {
      setCopied('Copying was blocked by the browser');
    }
    setTimeout(() => setCopied(''), 2000);
  }

  let summary;
  if (result.kind === 'dependency') {
    summary = total > 1 ? `itself and ${total - 1} it needs.` : 'it needs nothing else.';
  } else {
    summary = `${direct} asked for directly, ${total - direct} brought in.`;
  }

  const whole = gradle || result.kind === 'project'; // only a whole project has a file that can be fixed

  return (
    <section className={faded ? 'result faded' : 'result'} aria-label="Result">
      <div className="band">
        <div className="about">
          <div className="title">
            <h1>{name}</h1>
            {children}
            {library && (
              <label>
                <span className="unseen">Version</span>
                <select value={library.version} onChange={(event) => onVersion(event.target.value)}>
                  {!library.versions.includes(library.version) && <option>{library.version}</option>}
                  {library.versions.map((version) => (
                    <option key={version}>{version}</option>
                  ))}
                </select>
              </label>
            )}
          </div>
          <p className="soft">
            <strong>{count(total, 'jar')}</strong>: {summary}
            {result.conflicts > 0 &&
              ` ${count(result.conflicts, 'request')} for another version ${result.conflicts === 1 ? 'was' : 'were'} replaced.`}
          </p>
        </div>
        {total > 0 && (
          <div className={check.state === 'done' && check.jars.length === 0 ? 'safety clean' : 'safety'}>
            <CheckSummary check={check} onShow={showVulnerabilities} where={gradle ? ' in this project' : ''} />
          </div>
        )}
        {check.jars.length > 0 && (
          <div className="fixing">
            {whole ? (
              <FixBar limit={limit} onLimit={changeLimit} onFix={() => fixEverything()} busy={fix.state === 'busy'} />
            ) : (
              <FixHint onProject={onProject} />
            )}
          </div>
        )}
      </div>

      {fix.state === 'failed' && (
        <p className="error" role="alert">
          {fix.message}
        </p>
      )}
      {result.notices.length > 0 && (
        <ul className="notices">
          {result.notices.map((notice) => (
            <li key={notice}>{notice}</li>
          ))}
        </ul>
      )}

      {result.tree.length > 0 && (
        <>
          <div className="toolbar">
            <div className="tabs" role="group" aria-label="View">
              {Object.entries(views).map(([key, label]) => (
                <button key={key} type="button" aria-pressed={view === key} onClick={() => setView(key)}>
                  {label}
                </button>
              ))}
            </div>
            {view !== 'text' && view !== 'fix' && (
              <input
                type="search"
                value={filter}
                placeholder="Find a jar"
                aria-label="Find a jar"
                onChange={(event) => setFilter(event.target.value)}
              />
            )}
            {view !== 'fix' && view !== 'map' && (view !== 'vulnerabilities' || check.jars.length > 0) && (
              <button type="button" className="quiet" onClick={copy}>
                {copied || (view === 'text' ? 'Copy as text' : 'Copy this list')}
              </button>
            )}
          </div>

          <div className={picked && view !== 'fix' ? 'stage with-panel' : 'stage'}>
            {/* A new view starts at its top, so each one gets its own scrolling area. */}
            <div className={view === 'map' ? 'view whole' : 'view'} key={view}>
              {view === 'map' && (
                <MapView
                  key={gradle ? result.key : result.title}
                  tree={result.tree}
                  title={title}
                  gradle={gradle}
                  filter={filter}
                  check={check}
                  selected={picked}
                  onPick={pick}
                  onClear={() => setSelected(null)}
                />
              )}
              {view === 'vulnerabilities' && (
                <Vulnerabilities check={check} neededBy={neededBy} filter={filter} onPick={pick} />
              )}
              {view === 'text' && <pre>{result.text}</pre>}
              {view === 'fix' && fix.answer && (
                <FixedFiles
                  files={filesOf(source, fix.answer)}
                  fix={fix.answer}
                  gradle={gradle}
                  onLimit={changeLimit}
                  onTree={() => onText(gradle ? { ...fix.answer.files, buildName: source.buildName } : fix.answer.pom)}
                />
              )}
            </div>
            {picked && view !== 'fix' && (
              <DetailPanel
                tree={result.tree}
                title={title}
                selected={picked}
                check={check}
                gradle={gradle ? { ...result, classpaths: project.classpaths, kotlin: isKotlin(source.build) } : null}
                onClose={() => setSelected(null)}
              />
            )}
          </div>
        </>
      )}
    </section>
  );
}
