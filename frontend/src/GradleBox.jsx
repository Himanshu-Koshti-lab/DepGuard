import { useState } from 'react';
import { isKotlin } from './gradleSnippet.js';

export const NO_FILES = { build: '', properties: '', catalog: '', buildName: '' };

/** The name the build file has, or most likely has. */
export const buildName = (files) => files.buildName || (isKotlin(files.build) ? 'build.gradle.kts' : 'build.gradle');

/** Which of the three files a file on disk is, going by its name. */
function fieldFor(name) {
  if (name.endsWith('.toml')) return 'catalog';
  if (name.endsWith('.properties')) return 'properties';
  return 'build';
}

/** Takes a Gradle project's files, pasted or chosen. Only the build file is needed. */
export default function GradleBox({ files, onChange, onSubmit, busy }) {
  const [dragging, setDragging] = useState(false);

  async function load(chosen) {
    const next = { ...files };
    for (const file of chosen) {
      const field = fieldFor(file.name);
      next[field] = await file.text();
      if (field === 'build') next.buildName = file.name;
    }
    onChange(next);
  }

  const area = (field) => (
    <textarea
      id={`gradle-${field}`}
      value={files[field]}
      spellCheck="false"
      className={dragging ? 'dragging' : undefined}
      onChange={(event) => onChange({ ...files, [field]: event.target.value, ...(field === 'build' && { buildName: '' }) })}
    />
  );

  return (
    <form
      className="paste gradle"
      onSubmit={(event) => {
        event.preventDefault();
        onSubmit(files);
      }}
      onDragOver={(event) => {
        event.preventDefault();
        setDragging(true);
      }}
      onDragLeave={() => setDragging(false)}
      onDrop={(event) => {
        event.preventDefault();
        setDragging(false);
        load([...event.dataTransfer.files]);
      }}
    >
      <div className="files">
        <div>
          <label htmlFor="gradle-build">Paste your build.gradle or build.gradle.kts, or drop the files here</label>
          {area('build')}
        </div>
        <div>
          <label htmlFor="gradle-properties">gradle.properties, if it sets versions</label>
          {area('properties')}
        </div>
        <div>
          <label htmlFor="gradle-catalog">libs.versions.toml, if you have one</label>
          {area('catalog')}
        </div>
      </div>
      <div className="actions">
        <button type="submit" className="primary" disabled={!files.build.trim() || busy}>
          Show jars
        </button>
        <label className="file">
          Choose files
          <input
            type="file"
            multiple
            accept=".gradle,.kts,.properties,.toml"
            onChange={(event) => {
              load([...event.target.files]);
              event.target.value = '';
            }}
          />
        </label>
      </div>
    </form>
  );
}
