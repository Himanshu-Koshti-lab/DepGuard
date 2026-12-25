import { useEffect, useRef, useState } from 'react';
import { listRepositories, saveRepositories, testRepository } from './api.js';

const EMPTY = { id: null, name: '', url: '', enabled: true, username: '', password: '' };

/** What the app expects back. A password of null keeps the saved one. */
const toEdit = ({ id, name, url, enabled, username }) => ({ id, name, url, enabled, username, password: null });

function RepositoryForm({ start, onSave, onCancel }) {
  const [draft, setDraft] = useState(start);
  const [login, setLogin] = useState(Boolean(start.username));
  const [answer, setAnswer] = useState(null); // { ok, message }
  const [busy, setBusy] = useState('');
  const first = useRef(null);

  useEffect(() => first.current?.focus(), []);

  const set = (field) => (event) => {
    setDraft({ ...draft, [field]: event.target.value });
    setAnswer(null);
  };

  const edit = () => ({
    id: draft.id,
    name: draft.name,
    url: draft.url,
    enabled: draft.enabled,
    username: login ? draft.username : '',
    // Left empty, the password that was saved before stays.
    password: login ? draft.password || (draft.hasPassword ? null : '') : '',
  });

  async function run(label, work) {
    setBusy(label);
    setAnswer(null);
    try {
      setAnswer(await work());
    } catch (problem) {
      setAnswer({ ok: false, message: problem.message });
    }
    setBusy('');
  }

  return (
    <form
      className="repository-form"
      onSubmit={(event) => {
        event.preventDefault();
        run('save', () => onSave(edit()));
      }}
    >
      <label>
        Name
        <input ref={first} value={draft.name} onChange={set('name')} placeholder="Company Nexus" required />
      </label>
      <label>
        Repository URL
        <input
          value={draft.url}
          onChange={set('url')}
          placeholder="https://nexus.example.com/repository/maven-public"
          inputMode="url"
          autoCapitalize="none"
          spellCheck="false"
          required
        />
      </label>
      <label className="check">
        <input
          type="checkbox"
          checked={login}
          onChange={(event) => {
            setLogin(event.target.checked);
            setAnswer(null);
          }}
        />
        It needs a login
      </label>
      {login && (
        <div className="pair">
          <label>
            User name
            <input value={draft.username ?? ''} onChange={set('username')} autoComplete="off" autoCapitalize="none" required />
          </label>
          <label>
            Password or token
            <input
              type="password"
              value={draft.password ?? ''}
              onChange={set('password')}
              autoComplete="new-password"
              placeholder={draft.hasPassword ? 'Saved. Type to replace it' : ''}
            />
          </label>
        </div>
      )}
      {login && draft.url.trim().toLowerCase().startsWith('http://') && (
        <p className="problem">This address starts with http, so the password travels unprotected. Use https if you can.</p>
      )}
      <div className="actions">
        <button type="submit" className="primary" disabled={Boolean(busy)}>
          {busy === 'save' ? 'Saving…' : 'Save'}
        </button>
        <button
          type="button"
          className="quiet"
          disabled={Boolean(busy) || !draft.url.trim() || !draft.name.trim()}
          onClick={() => run('test', () => testRepository(edit()))}
        >
          {busy === 'test' ? 'Testing…' : 'Test connection'}
        </button>
        <button type="button" className="link" onClick={onCancel}>
          Cancel
        </button>
      </div>
      <p aria-live="polite" className={answer?.ok ? 'good' : 'problem'}>
        {answer?.message}
      </p>
    </form>
  );
}

/** The list of places jars are looked up in, with a form to add your own. */
export default function Repositories({ onClose }) {
  const dialog = useRef(null);
  const [list, setList] = useState(null);
  const [form, setForm] = useState(null); // the repository in the form, or null
  const [problem, setProblem] = useState('');

  useEffect(() => {
    if (!dialog.current.open) dialog.current.showModal();
    listRepositories().then(setList, (error) => setProblem(error.message));
  }, []);

  /** Shows the new list at once, and goes back to the old one if it can't be saved. */
  async function save(next) {
    setProblem('');
    setList(next);
    try {
      setList(await saveRepositories(next.map(toEdit)));
    } catch (error) {
      setList(list);
      setProblem(error.message);
    }
  }

  async function saveForm(edited) {
    const others = list.map(toEdit);
    // A new one goes first, because a company repository usually has to win over the public ones.
    const next = edited.id ? others.map((r) => (r.id === edited.id ? edited : r)) : [edited, ...others];
    setList(await saveRepositories(next));
    setForm(null);
    return null;
  }

  function move(index, step) {
    const next = [...list];
    [next[index], next[index + step]] = [next[index + step], next[index]];
    save(next);
  }

  const alone = list?.filter((r) => r.enabled).length === 1;

  return (
    <dialog ref={dialog} className="repositories" aria-labelledby="repositories-title" onClose={onClose}>
      <button type="button" className="close" aria-label="Close" onClick={() => dialog.current.close()} />
      <h2 id="repositories-title">Repositories</h2>
      <p className="soft">Jars are looked up here, from top to bottom. Add your company's Nexus, Artifactory or other Maven repository.</p>

      {problem && <p className="problem">{problem}</p>}

      <ul>
        {list?.map((r, index) =>
          form?.id === r.id ? (
            <li key={r.id}>
              <RepositoryForm start={form} onSave={saveForm} onCancel={() => setForm(null)} />
            </li>
          ) : (
            <li key={r.id} className={r.enabled ? 'entry' : 'entry off'}>
              <input
                type="checkbox"
                aria-label={`Use ${r.name}`}
                checked={r.enabled}
                disabled={r.enabled && alone}
                title={r.enabled && alone ? 'One repository has to stay on' : undefined}
                onChange={() => save(list.map((x) => (x.id === r.id ? { ...x, enabled: !x.enabled } : x)))}
              />
              <span className="place">
                <strong>{r.name}</strong>
                <span className="soft">
                  {r.url}
                  {r.username && `, as ${r.username}`}
                </span>
              </span>
              <span className="tools">
                {index > 0 && (
                  <button type="button" className="link" aria-label={`Move ${r.name} up`} onClick={() => move(index, -1)}>
                    Move up
                  </button>
                )}
                {!r.builtIn && (
                  <>
                    <button type="button" className="link" aria-label={`Edit ${r.name}`} onClick={() => setForm({ ...r, password: '' })}>
                      Edit
                    </button>
                    <button
                      type="button"
                      className="link"
                      aria-label={`Remove ${r.name}`}
                      disabled={r.enabled && alone}
                      onClick={() => save(list.filter((x) => x.id !== r.id))}
                    >
                      Remove
                    </button>
                  </>
                )}
              </span>
            </li>
          ),
        )}
      </ul>

      {form && form.id === null ? (
        <RepositoryForm start={form} onSave={saveForm} onCancel={() => setForm(null)} />
      ) : (
        list && (
          <button type="button" className="primary" onClick={() => setForm(EMPTY)}>
            Add a repository
          </button>
        )
      )}
      <p className="soft small">
        Your list is saved on this computer, in the folder .depguard in your home folder. Only your user account can read it, but
        passwords in it are not encrypted.
      </p>
    </dialog>
  );
}
