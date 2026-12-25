import { COMMON } from './libraries.js';

/** Libraries to pick from, by topic. current is the one on the page, as group:artifact. */
export default function CommonLibraries({ onPick, current }) {
  return (
    <div className="common">
      {COMMON.map(({ topic, libraries }) => (
        <section key={topic}>
          <h2>{topic}</h2>
          <ul>
            {libraries.map(([groupId, artifactId]) => (
              <li key={artifactId}>
                <button
                  type="button"
                  title={`${groupId}:${artifactId}`}
                  aria-current={current === `${groupId}:${artifactId}` || undefined}
                  onClick={() => onPick(groupId, artifactId)}
                >
                  {artifactId}
                </button>
              </li>
            ))}
          </ul>
        </section>
      ))}
    </div>
  );
}
