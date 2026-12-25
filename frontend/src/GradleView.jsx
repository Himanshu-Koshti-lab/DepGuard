import { useMemo, useState } from 'react';
import Result from './Result.jsx';
import { jarKey } from './useVulnerabilities.js';

/** Shows one classpath of a Gradle project at a time. Gradle works each of them out on its own. */
export default function GradleView({ result, source, faded, onFiles }) {
  const [wanted, setWanted] = useState('runtimeClasspath');
  const classpath = result.classpaths.find((c) => c.key === wanted) ?? result.classpaths[0];

  const allJars = useMemo(() => {
    const jars = new Map();
    result.classpaths.forEach((c) => c.jars.forEach((jar) => jars.set(jarKey(jar), jars.get(jarKey(jar)) ?? jar)));
    return [...jars.values()];
  }, [result]);

  const shown = useMemo(
    () => ({
      ...classpath,
      kind: 'gradle',
      title: 'Your Gradle project',
      notices: result.notices,
      springManagement: result.springManagement,
      quote: result.quote,
    }),
    [classpath, result],
  );

  /** A jar picked in the list of vulnerabilities can be on another classpath than the one shown. */
  function reveal(key) {
    const has = (c) => c.jars.some((jar) => jarKey(jar) === key);
    if (!has(classpath)) setWanted(result.classpaths.find(has)?.key ?? classpath.key);
  }

  return (
    <Result result={shown} project={result} allJars={allJars} source={source} faded={faded} onText={onFiles} onPicked={reveal}>
      {result.classpaths.length > 1 && (
        <label>
          <span className="unseen">Classpath</span>
          <select value={classpath.key} onChange={(event) => setWanted(event.target.value)}>
            {result.classpaths.map((c) => (
              <option key={c.key} value={c.key}>
                {c.label} ({c.jars.length})
              </option>
            ))}
          </select>
        </label>
      )}
    </Result>
  );
}
