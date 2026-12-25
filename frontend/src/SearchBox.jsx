import { useEffect, useState } from 'react';
import { searchLibraries } from './api.js';

const COORDINATE = /^([\w.-]+):([\w.-]+)(?::([\w.+-]+))?$/;

/**
 * Finds libraries by name and lists them below the field, where they stay to compare one with the next.
 * current is the library on the page, as group:artifact. children fill the list while nothing is typed.
 */
export default function SearchBox({ onPick, onText, current, children }) {
  const [query, setQuery] = useState('');
  const [found, setFound] = useState(null); // { query, matches, notice, error }
  const [active, setActive] = useState(-1);

  const wanted = query.trim();
  const typed = wanted.length > 1;
  const searching = typed && found?.query !== wanted;
  const matches = found?.matches ?? [];
  // A full name needs no search, so it can be picked right away.
  const options = typed ? [...(wanted.includes(':') ? [{ exact: wanted }] : []), ...matches] : [];

  useEffect(() => {
    if (wanted.length < 2) {
      setFound(null);
      return undefined;
    }
    const controller = new AbortController();
    const timer = setTimeout(async () => {
      try {
        const answer = await searchLibraries(wanted, controller.signal);
        setFound({ query: wanted, ...answer });
      } catch (problem) {
        if (controller.signal.aborted) return;
        setFound({ query: wanted, matches: [], error: problem.message });
      }
      setActive(-1);
    }, 300);
    return () => {
      clearTimeout(timer);
      controller.abort();
    };
  }, [wanted]);

  useEffect(() => {
    if (active >= 0) document.getElementById(`match-${active}`)?.scrollIntoView({ block: 'nearest' });
  }, [active]);

  function choose(option) {
    setActive(-1);
    if (!option.exact) return onPick(option.groupId, option.artifactId);
    const full = option.exact.match(COORDINATE);
    return full ? onPick(full[1], full[2], full[3]) : onText(option.exact);
  }

  function submit(event) {
    event.preventDefault();
    if (options[active]) choose(options[active]);
    else if (options[0]?.exact || (!searching && options.length > 0)) choose(options[0]);
  }

  function onKeyDown(event) {
    if (event.key === 'Escape') {
      setQuery('');
    } else if (event.key === 'ArrowDown' || event.key === 'ArrowUp') {
      if (options.length === 0) return;
      event.preventDefault();
      const step = event.key === 'ArrowDown' ? 1 : -1;
      setActive((now) => (now + step + options.length + (now < 0 && step < 0 ? 1 : 0)) % options.length);
    }
  }

  return (
    <form className="search" onSubmit={submit} role="search">
      <div className="field">
        <svg viewBox="0 0 24 24" aria-hidden="true">
          <circle cx="10.5" cy="10.5" r="6.5" />
          <path d="m15.5 15.5 5 5" />
        </svg>
        <input
          type="text"
          value={query}
          autoFocus
          autoComplete="off"
          autoCapitalize="none"
          spellCheck="false"
          placeholder="Library name"
          aria-label="Library name"
          aria-describedby="search-hint"
          role="combobox"
          aria-expanded={options.length > 0}
          aria-controls="matches"
          aria-activedescendant={active >= 0 ? `match-${active}` : undefined}
          onChange={(event) => {
            setQuery(event.target.value);
            setActive(-1);
          }}
          onKeyDown={onKeyDown}
        />
      </div>

      <div className="matches">
        {!typed && (
          <p id="search-hint">Such as spring web or jackson, or a full name like org.slf4j:slf4j-api:2.0.17</p>
        )}
        {!typed && children}
        {searching && options.length === 0 && <p>Searching Maven Central…</p>}
        {typed && !searching && found?.error && <p className="problem">{found.error}</p>}
        {typed && !searching && found?.notice && <p className="problem">{found.notice}</p>}
        {typed && !searching && found && !found.error && options.length === 0 && (
          <p>
            Nothing on Maven Central matches “{wanted}”. Try fewer words. For a library in your own repository, enter its
            full name, such as com.company:billing.
          </p>
        )}
        <ul id="matches" role="listbox" aria-label="Matching libraries">
          {options.map((option, index) => {
            const key = option.exact ?? `${option.groupId}:${option.artifactId}`;
            return (
              <li
                key={key}
                id={`match-${index}`}
                role="option"
                aria-selected={index === active}
                className={[!option.exact && searching && 'old', key === current && 'current'].filter(Boolean).join(' ') || undefined}
                onClick={() => choose(option)}
              >
                <span className="artifact">{option.exact ? `Show ${option.exact}` : option.artifactId}</span>
                {!option.exact && (
                  <span className="group" title={option.groupId}>
                    {option.groupId}
                  </span>
                )}
                {option.releases > 0 && (
                  <span className="releases">
                    {option.releases} {option.releases === 1 ? 'release' : 'releases'}
                  </span>
                )}
              </li>
            );
          })}
        </ul>
      </div>
    </form>
  );
}
