/**
 * Sorts jars into families by their group, such as all of Spring or all of Jackson, so that each family
 * can have a colour. A colour belongs to a family of the whole project, and stays with it when only a
 * part of the map is shown.
 */

// Many projects that have little in common share these, so the next part of the group counts as well.
const SHARED = new Set(['org.apache', 'org.eclipse', 'org.codehaus', 'org.glassfish', 'com.google', 'com.github', 'com.sun', 'io.github', 'software.amazon']);
const ALONE = new Set(['jakarta', 'javax']);

export const COLOURS = 7;

export function familyOf(groupId) {
  const parts = groupId.split('.');
  if (ALONE.has(parts[0])) return parts[0];
  return parts.slice(0, SHARED.has(parts.slice(0, 2).join('.')) ? 3 : 2).join('.');
}

/** What all these groups begin with, in at most three parts. */
function sharedName(groups) {
  const [first, ...rest] = groups.map((group) => group.split('.'));
  let length = 0;
  while (length < Math.min(3, first.length) && rest.every((parts) => parts[length] === first[length])) length += 1;
  return first.slice(0, length).join('.');
}

/** The families, largest first. The first ones have a colour from 0 on, the others have null. */
export function familiesOf(jars) {
  const found = new Map();
  jars.forEach((jar) => {
    if (jar.project) return;
    const key = familyOf(jar.groupId);
    found.set(key, [...(found.get(key) ?? []), jar.groupId]);
  });
  return [...found]
    .sort(([, a], [, b]) => b.length - a.length)
    .map(([key, groups], index) => ({
      key,
      name: sharedName(groups),
      count: groups.length,
      colour: index < COLOURS ? index : null,
    }));
}
