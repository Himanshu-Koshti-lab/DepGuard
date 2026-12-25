async function call(path, options) {
  let response;
  try {
    response = await fetch(path, options);
  } catch (error) {
    if (error.name === 'AbortError') throw error;
    throw new Error('The Java app is not answering. Check that it is still running.');
  }
  const body = await response.json().catch(() => null);
  if (!response.ok) {
    throw new Error(body?.message ?? `The Java app answered with error ${response.status}.`);
  }
  return body;
}

export const searchLibraries = (query, signal) =>
  call(`/api/search?q=${encodeURIComponent(query)}`, { signal });

export const listVersions = (groupId, artifactId, signal) =>
  call(`/api/versions?group=${encodeURIComponent(groupId)}&artifact=${encodeURIComponent(artifactId)}`, { signal });

export const resolveTree = (input, signal) =>
  call('/api/tree', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ input }),
    signal,
  });

export const checkVulnerabilities = (jars, signal) =>
  call('/api/vulnerabilities', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({
      jars: jars.map(({ groupId, artifactId, version }) => ({ groupId, artifactId, version })),
    }),
    signal,
  });

export const fixPom = (input, limit, signal) =>
  call('/api/fix', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ input, limit }),
    signal,
  });

export const listRepositories = () => call('/api/repositories');

const sendRepositories = (path, method, body) =>
  call(path, { method, headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) });

export const saveRepositories = (list) => sendRepositories('/api/repositories', 'PUT', list);
export const testRepository = (repository) => sendRepositories('/api/repositories/test', 'POST', repository);

const sendGradle = (path, files, limit, signal) =>
  call(path, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ build: files.build, properties: files.properties, catalog: files.catalog, limit }),
    signal,
  });

export const resolveGradle = (files, signal) => sendGradle('/api/gradle/tree', files, undefined, signal);
export const fixGradle = (files, limit, signal) => sendGradle('/api/gradle/fix', files, limit, signal);
