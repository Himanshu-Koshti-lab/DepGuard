/**
 * Compares two files line by line.
 * Returns lines as { kind: 'same' | 'removed' | 'added', text }, in the order they are shown.
 */
export function lineDiff(before, after) {
  const a = before.split(/\r?\n/);
  const b = after.split(/\r?\n/);
  if (a.at(-1) === '' && b.at(-1) === '') {
    // Both files end with a line break, which is not a line of its own.
    a.pop();
    b.pop();
  }
  let start = 0;
  while (start < a.length && start < b.length && a[start] === b[start]) start++;
  let end = 0;
  while (end < a.length - start && end < b.length - start && a[a.length - 1 - end] === b[b.length - 1 - end]) end++;

  const x = a.slice(start, a.length - end);
  const y = b.slice(start, b.length - end);
  // longest[i][j] is how many lines x from i and y from j still have in common.
  const longest = Array.from({ length: x.length + 1 }, () => new Uint32Array(y.length + 1));
  for (let i = x.length - 1; i >= 0; i--) {
    for (let j = y.length - 1; j >= 0; j--) {
      longest[i][j] = x[i] === y[j] ? longest[i + 1][j + 1] + 1 : Math.max(longest[i + 1][j], longest[i][j + 1]);
    }
  }

  const line = (kind) => (text) => ({ kind, text });
  const out = a.slice(0, start).map(line('same'));
  let i = 0;
  let j = 0;
  while (i < x.length || j < y.length) {
    if (i < x.length && j < y.length && x[i] === y[j]) {
      out.push({ kind: 'same', text: x[i++] });
      j++;
    } else if (i < x.length && (j === y.length || longest[i + 1][j] >= longest[i][j + 1])) {
      out.push({ kind: 'removed', text: x[i++] });
    } else {
      out.push({ kind: 'added', text: y[j++] });
    }
  }
  return out.concat(a.slice(a.length - end).map(line('same')));
}

/** Folds long unchanged stretches into { kind: 'gap', count }, keeping a few lines around each change. */
export function fold(lines, around = 3) {
  const near = new Set();
  lines.forEach((line, index) => {
    if (line.kind === 'same') return;
    for (let k = index - around; k <= index + around; k++) near.add(k);
  });
  const out = [];
  lines.forEach((line, index) => {
    if (near.has(index)) out.push(line);
    else if (out.at(-1)?.kind === 'gap') out.at(-1).count++;
    else out.push({ kind: 'gap', count: 1 });
  });
  return out;
}
