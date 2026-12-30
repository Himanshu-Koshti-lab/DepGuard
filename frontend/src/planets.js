/**
 * What a jar looks like on the map, where the project is the sun and every jar a planet. The size says how
 * many jars need it. The surface says nothing, but is always the same for a jar, so it can be recognised.
 */

export const SUN = 42;
const SMALLEST = 16;
const LARGEST = 34;

export const SURFACES = ['bands', 'craters', 'clouds'];

/** How many jars need each jar. The project counts as one of them. */
export function neededBy(links) {
  const needs = new Map();
  links.forEach((link) => needs.set(link.to, (needs.get(link.to) ?? 0) + 1));
  return needs;
}

/** The width of a planet. Each doubling of the jars that need it adds the same, so no planet outgrows the map. */
export function diameterOf(needs = 0) {
  return Math.min(LARGEST, Math.round(SMALLEST + 6 * Math.log2(Math.max(1, needs))));
}

export function surfaceOf(name) {
  let sum = 0;
  for (const letter of name) sum = (sum * 31 + letter.codePointAt(0)) % 65521;
  return SURFACES[sum % SURFACES.length];
}
