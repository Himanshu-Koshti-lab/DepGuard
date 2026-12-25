import { useRef, useState } from 'react';
import { flushSync } from 'react-dom';
import { listVersions, resolveGradle, resolveTree } from './api.js';
import SearchBox from './SearchBox.jsx';
import PasteBox from './PasteBox.jsx';
import GradleBox, { NO_FILES } from './GradleBox.jsx';
import GradleView from './GradleView.jsx';
import { looksLikeGradle } from './gradleSnippet.js';
import Result from './Result.jsx';
import Repositories from './Repositories.jsx';
import CommonLibraries from './CommonLibraries.jsx';

const MODES = { search: 'Search', maven: 'Maven', gradle: 'Gradle' };

export default function App() {
  const [mode, setMode] = useState('search'); // search, maven or gradle
  const [pom, setPom] = useState('');
  const [gradle, setGradle] = useState(NO_FILES);
  const [choosing, setChoosing] = useState(false); // the list of repositories is open
  const [result, setResult] = useState(null);
  const [source, setSource] = useState(''); // the text or the Gradle files the result was made from
  const [library, setLibrary] = useState(null); // the picked library and its versions
  const [busy, setBusy] = useState('');
  const [error, setError] = useState('');
  const running = useRef(null);

  /** Runs one request at a time. Starting a new one drops the answer to the last. */
  async function run(message, work) {
    running.current?.abort();
    const controller = new AbortController();
    running.current = controller;
    setBusy(message);
    setError('');
    try {
      await work(controller.signal);
    } catch (problem) {
      if (controller.signal.aborted) return;
      setResult(null);
      setError(problem.message);
    } finally {
      if (running.current === controller) setBusy('');
    }
  }

  const showLibrary = (groupId, artifactId, wanted) =>
    run(`Working out what ${artifactId} brings in…`, async (signal) => {
      const { versions, suggested } = await listVersions(groupId, artifactId, signal);
      const version = wanted ?? suggested;
      const tree = await resolveTree(`${groupId}:${artifactId}:${version}`, signal);
      setLibrary({ groupId, artifactId, version, versions });
      setResult(tree);
    });

  const showGradle = (files) => {
    setGradle(files);
    setMode('gradle');
    return run('Working out the jars…', async (signal) => {
      const answer = await resolveGradle(files, signal);
      setLibrary(null);
      setSource(files);
      setResult(answer);
    });
  };

  const showText = (text) => {
    // Gradle picks versions by other rules, so its files must not go through the Maven side.
    if (looksLikeGradle(text)) return showGradle({ ...NO_FILES, build: text });
    return run('Working out the jars…', async (signal) => {
      const tree = await resolveTree(text, signal);
      setLibrary(null);
      setSource(text);
      setResult(tree);
    });
  };

  /** Opens the Maven or Gradle tab, with the cursor where the project file goes. */
  function openProject(tab) {
    flushSync(() => setMode(tab));
    document.getElementById(tab === 'gradle' ? 'gradle-build' : 'project-file').focus();
  }

  function goHome() {
    running.current?.abort();
    setMode('search');
    setResult(null);
    setLibrary(null);
    setError('');
  }

  // Without a result there is nothing to show next to a project file, so it gets the whole screen.
  const wide = mode !== 'search' && !result;
  const current = library ? `${library.groupId}:${library.artifactId}` : null;
  const problem = error && !busy && (
    <p className="error" role="alert">
      {error}
    </p>
  );

  return (
    <div className={wide ? 'app wide' : 'app'}>
      <div className="rail">
        <header className="brand">
          <button type="button" className="home" onClick={goHome} title="Back to the start">
            <svg viewBox="0 0 24 24" aria-hidden="true">
              <path d="M5 3v13a3 3 0 0 0 3 3h11M5 9h14" />
            </svg>
            DepGuard
          </button>
          <button type="button" className="link" onClick={() => setChoosing(true)}>
            Repositories
          </button>
        </header>

        <div className="tabs" role="group" aria-label="How to start">
          {Object.entries(MODES).map(([key, label]) => (
            <button key={key} type="button" aria-pressed={mode === key} onClick={() => setMode(key)}>
              {label}
            </button>
          ))}
        </div>

        {mode === 'search' && (
          <SearchBox onPick={showLibrary} onText={showText} current={current}>
            {result && <CommonLibraries onPick={showLibrary} current={current} />}
          </SearchBox>
        )}
        {mode === 'maven' && <PasteBox text={pom} onChange={setPom} onSubmit={showText} busy={Boolean(busy)} />}
        {mode === 'gradle' && (
          <GradleBox files={gradle} onChange={setGradle} onSubmit={showGradle} busy={Boolean(busy)} />
        )}
        {wide && problem}
      </div>

      {!wide && (
        <main>
          {!result && (
            <div className="start">
              {problem || (
                <header>
                  <h1>See every jar a dependency brings in</h1>
                  <p>Search for a library, paste a Maven or Gradle project, or start with one of these.</p>
                </header>
              )}
              <CommonLibraries onPick={showLibrary} />
            </div>
          )}
          {result?.classpaths && (
            <GradleView result={result} source={source} faded={Boolean(busy)} onFiles={showGradle} />
          )}
          {result?.tree && (
            <Result
              result={result}
              source={source}
              onText={showText}
              onProject={openProject}
              library={library}
              faded={Boolean(busy)}
              onVersion={(version) => showLibrary(library.groupId, library.artifactId, version)}
            />
          )}
        </main>
      )}

      <div className="working" aria-live="polite">
        {busy && <p>{busy}</p>}
      </div>
      {choosing && <Repositories onClose={() => setChoosing(false)} />}
    </div>
  );
}
