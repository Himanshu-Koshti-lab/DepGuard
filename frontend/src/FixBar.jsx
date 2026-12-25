export const LIMITS = {
  patch: ['Patch', 'Only the last part of a version may change, such as 2.14.1 to 2.14.2. The safest choice.'],
  minor: ['Minor', 'The first number stays, such as 2.14.1 to 2.17.1. Your code should keep working.'],
  major: ['Major', 'Any version is allowed, such as 5.3 to 6.1. Your code may need changes.'],
};

/** Sets how far versions may move, and starts the fix. The limit covers every jar in the tree. */
export default function FixBar({ limit, onLimit, onFix, busy }) {
  return (
    <div className="fix-bar">
      <fieldset>
        <legend className="unseen">Largest update allowed</legend>
        {Object.entries(LIMITS).map(([key, [label]]) => (
          <label key={key}>
            <input type="radio" name="limit" value={key} checked={limit === key} onChange={() => onLimit(key)} />
            <span>{label}</span>
          </label>
        ))}
      </fieldset>
      <button type="button" className="primary" onClick={onFix} disabled={busy}>
        {busy ? 'Fixing…' : 'Fix everything'}
      </button>
      <p className="soft">{LIMITS[limit][1]}</p>
    </div>
  );
}

/** Takes the place of the fix where there is no project file to change, such as for a searched library. */
export function FixHint({ onProject }) {
  return (
    <div className="fix-hint">
      <p>
        <strong>Fix everything</strong> works on a whole project
      </p>
      <p>
        <button type="button" className="link" onClick={() => onProject('maven')}>
          Paste a pom.xml
        </button>
        <button type="button" className="link" onClick={() => onProject('gradle')}>
          Paste a Gradle build
        </button>
      </p>
    </div>
  );
}
