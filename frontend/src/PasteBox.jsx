import { useState } from 'react';

export default function PasteBox({ text, onChange, onSubmit, busy }) {
  const [dragging, setDragging] = useState(false);

  async function load(file) {
    if (file) onChange(await file.text());
  }

  return (
    <form
      className="paste"
      onSubmit={(event) => {
        event.preventDefault();
        onSubmit(text);
      }}
    >
      <label htmlFor="project-file">
        Paste a pom.xml or some &lt;dependency&gt; blocks, or drop the file here
      </label>
      <textarea
        id="project-file"
        value={text}
        spellCheck="false"
        placeholder={'<dependency>\n  <groupId>org.slf4j</groupId>\n  <artifactId>slf4j-api</artifactId>\n  <version>2.0.17</version>\n</dependency>'}
        className={dragging ? 'dragging' : undefined}
        onChange={(event) => onChange(event.target.value)}
        onDragOver={(event) => {
          event.preventDefault();
          setDragging(true);
        }}
        onDragLeave={() => setDragging(false)}
        onDrop={(event) => {
          event.preventDefault();
          setDragging(false);
          load(event.dataTransfer.files[0]);
        }}
      />
      <div className="actions">
        <button type="submit" className="primary" disabled={!text.trim() || busy}>
          Show jars
        </button>
        <label className="file">
          Choose a file
          <input
            type="file"
            accept=".xml,.txt"
            onChange={(event) => {
              load(event.target.files[0]);
              event.target.value = '';
            }}
          />
        </label>
      </div>
    </form>
  );
}
