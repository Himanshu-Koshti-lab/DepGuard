import { useEffect, useState } from 'react';
import { checkVulnerabilities } from './api.js';

export const jarKey = (jar) => `${jar.groupId}:${jar.artifactId}:${jar.version}`;

const START = { state: 'checking', jars: [], byJar: new Map() };

/**
 * Checks the jars of a tree after it is on the page, so a slow lookup never holds the tree back.
 * state is "checking", "done" or "failed". Only "done" means that a jar without an entry is clean.
 */
export default function useVulnerabilities(jars) {
  const [check, setCheck] = useState(START);
  const [attempt, setAttempt] = useState(0);

  useEffect(() => {
    const controller = new AbortController();
    setCheck(START);
    checkVulnerabilities(jars, controller.signal)
      .then((report) => {
        const byJar = new Map(report.jars.map((jar) => [jarKey(jar), jar]));
        setCheck({ state: 'done', checked: report.checked, jars: report.jars, byJar });
      })
      .catch((problem) => {
        if (controller.signal.aborted) return;
        setCheck({ ...START, state: 'failed', message: problem.message });
      });
    return () => controller.abort();
  }, [jars, attempt]);

  return { ...check, retry: () => setAttempt((n) => n + 1) };
}
