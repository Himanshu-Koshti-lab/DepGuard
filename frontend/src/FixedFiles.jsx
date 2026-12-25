import { useMemo, useState } from 'react';
import { fold, lineDiff } from './diff.js';
import { count, vulnerabilityCount } from './Vulnerabilities.jsx';

const WHERE = {
  parent: 'Version of the parent',
  bom: 'Version of the imported bom',
  property: 'Property',
  version: 'Version in your file',
  managed: 'Entry in dependencyManagement',
  added: 'New entry in dependencyManagement',
};

const WHERE_IN_GRADLE = {
  plugin: 'Version of the Spring Boot plugin',
  bom: 'Version of the platform',
  property: 'Shared version',
  version: 'Version in your build file',
  managed: 'Entry in dependencyManagement',
  constraint: 'Constraint in your build file',
  forced: 'Forced version in your build file',
  added: 'New entry in your build file',
};

const artifact = (name) => name.split(':').at(-1);

function headline(fix) {
  const left = fix.remaining.reduce((sum, { jar }) => sum + jar.vulnerabilities.length, 0);
  if (left === 0) return fix.before === 1 ? 'The vulnerability is gone' : `All ${fix.before} vulnerabilities are gone`;
  if (fix.changes.length === 0) return `Nothing could be fixed with ${fix.limit} updates`;
  return `From ${vulnerabilityCount(fix.before)} down to ${left}`;
}

/** Why a jar is still vulnerable, and what would change that. */
function Reason({ left, limit, onLimit }) {
  const { reason, to, needs, also } = left;
  const wider = reason === 'side-effect' ? also.level : needs;
  return (
    <>
      {reason === 'no-fix' && 'No version fixes this yet.'}
      {reason === 'limit' && `Version ${to} helps, but that is a ${needs} update.`}
      {reason === 'side-effect' &&
        `Version ${to} helps, but it would also move ${artifact(also.name)} from ${also.from} to ${also.to}, a ${also.level} update.`}
      {reason === 'worse' && `Version ${to} brings in jars with worse problems, so this one was left alone.`}
      {reason === 'no-tree' && `With version ${to} its jars can't be worked out, so this one was left alone.`}
      {reason === 'pinned' && `Version ${to} helps, but something in your build keeps this one in place, such as an enforced platform.`}
      {(reason === 'limit' || reason === 'side-effect') && wider !== limit && (
        <>
          {' '}
          <button type="button" className="link" onClick={() => onLimit(wider)}>
            Allow {wider} updates
          </button>
        </>
      )}
    </>
  );
}

/** One changed file: its lines before and after, and ways to take it along. */
function FixedFile({ file }) {
  const [whole, setWhole] = useState(false);
  const [copied, setCopied] = useState('');
  const lines = useMemo(() => lineDiff(file.before, file.after), [file.before, file.after]);
  const shown = whole ? lines : fold(lines);

  async function copy() {
    try {
      await navigator.clipboard.writeText(file.after);
      setCopied('Copied');
    } catch {
      setCopied('Copying was blocked by the browser');
    }
    setTimeout(() => setCopied(''), 2000);
  }

  function download() {
    const link = document.createElement('a');
    link.href = URL.createObjectURL(new Blob([file.after], { type: 'application/octet-stream' }));
    link.download = file.name;
    link.click();
    setTimeout(() => URL.revokeObjectURL(link.href), 1000);
  }

  return (
    <section aria-label={file.name}>
      <div className="fixed-head">
        <h4>{file.name}</h4>
        <div className="actions">
          <label className="check">
            <input type="checkbox" checked={whole} onChange={(event) => setWhole(event.target.checked)} />
            Show the whole file
          </label>
          <button type="button" className="quiet" onClick={copy}>
            {copied || 'Copy'}
          </button>
          <button type="button" className="primary" onClick={download}>
            Download
          </button>
        </div>
      </div>
      <pre className="diff" aria-label={`The changes in ${file.name}`}>
        {shown.map((line, index) =>
          line.kind === 'gap' ? (
            <span key={index} className="gap">
              {count(line.count, 'unchanged line')}
            </span>
          ) : (
            <span key={index} className={line.kind}>
              {line.text || ' '}
            </span>
          ),
        )}
      </pre>
    </section>
  );
}

/**
 * The fixed files of a project: what changed, what is left, and the files themselves.
 * files holds { name, before, after } for each file the project has.
 */
export default function FixedFiles({ files, fix, gradle, onLimit, onTree }) {
  const where = gradle ? WHERE_IN_GRADLE : WHERE;
  const changed = files.filter((file) => file.before !== file.after);

  return (
    <div className="fixed">
      <div className="changes">
        <div className="fixed-head">
          <h3>{headline(fix)}</h3>
          {changed.length > 0 && (
            <button type="button" className="quiet" onClick={onTree}>
              Show the new map
            </button>
          )}
        </div>

        {fix.remaining.length > 0 && (
          <>
            <h4>Still vulnerable</h4>
            <ul className="rows">
              {fix.remaining.map((left) => (
                <li key={`${left.jar.groupId}:${left.jar.artifactId}:${left.jar.version}`}>
                  <span className={`severity ${left.jar.vulnerabilities[0].severity}`}>
                    {left.jar.vulnerabilities[0].severity}
                  </span>
                  <span>
                    <strong>{left.jar.artifactId}</strong> {left.jar.version}
                  </span>
                  <span className="soft">
                    <Reason left={left} limit={fix.limit} onLimit={onLimit} />
                  </span>
                </li>
              ))}
            </ul>
          </>
        )}

        {fix.changes.length > 0 && (
          <>
            <h4>{count(fix.changes.length, 'change')}</h4>
            <ul className="rows">
              {fix.changes.map((change, index) => (
                <li key={index}>
                  <span className={`step ${change.level}`}>{change.level}</span>
                  <span>
                    <strong>{artifact(change.name)}</strong> {change.from} to {change.to}
                  </span>
                  <span className="soft">
                    {where[change.where]}
                    {change.follows && `, moved along with ${change.follows}`}
                  </span>
                </li>
              ))}
            </ul>
          </>
        )}
      </div>
      {changed.length > 0 && (
        <div className="files">
          {changed.map((file) => (
            <FixedFile key={file.name} file={file} />
          ))}
        </div>
      )}
    </div>
  );
}
