/** Works out the sky behind the map: tiles full of stars, and a nebula around each family of jars. */

/** Numbers from 0 to 1 that look random but are the same every time, so the sky never jumps. */
function randomFrom(seed) {
  let state = seed;
  return () => (state = (state * 48271) % 2147483647) / 2147483647;
}

const LIGHTS = ['#ffffff', '#cfe4ff', '#a9cdf5', '#ffe9c9'];

/** A square full of stars as a picture for CSS, which repeats it. No star touches the edge, or it would be cut. */
export function starTile({ size, count, largest, seed }) {
  const random = randomFrom(seed);
  const stars = Array.from({ length: count }, () => {
    // Most stars are small.
    const r = 0.35 + (largest - 0.35) * random() ** 4;
    const [x, y] = [random(), random()].map((n) => (r + n * (size - 2 * r)).toFixed(1));
    const light = LIGHTS[Math.floor(random() * LIGHTS.length)];
    return `<circle cx="${x}" cy="${y}" r="${r.toFixed(2)}" fill="${light}" opacity="${(0.35 + 0.65 * random()).toFixed(2)}"/>`;
  });
  const svg = `<svg xmlns="http://www.w3.org/2000/svg" width="${size}" height="${size}">${stars.join('')}</svg>`;
  return `url("data:image/svg+xml,${encodeURIComponent(svg)}")`;
}

export const SPARE = 200; // The stars go on this far beyond the window, on every side.

/**
 * How far stars move when the map has moved by the given distance. Far away from the start they move less
 * and less, so they never show their edge, however large the map is.
 */
export const drift = (distance, depth) => SPARE * Math.tanh((distance * depth) / SPARE);

const CELL = 10; // One dot of the nebula covers this many pixels of the map. The browser smooths the rest.
export const REACH = 170; // So far does the nebula go beyond a jar.
const DENSEST = 0.5;

function corner(x, y) {
  let n = Math.imul(x, 374761393) + Math.imul(y, 668265263);
  n = Math.imul(n ^ (n >>> 13), 1274126177);
  return ((n ^ (n >>> 16)) >>> 0) / 4294967296;
}

const soft = (t) => t * t * (3 - 2 * t);

function noise(x, y) {
  const [left, top] = [Math.floor(x), Math.floor(y)];
  const [across, down] = [soft(x - left), soft(y - top)];
  const upper = corner(left, top) * (1 - across) + corner(left + 1, top) * across;
  const lower = corner(left, top + 1) * (1 - across) + corner(left + 1, top + 1) * across;
  return upper * (1 - down) + lower * down;
}

/** How thick the gas is at a place, from 0 to 1. Large billows with smaller ones in them. */
const gas = (x, y) => (4 * noise(x / 150, y / 150) + 2 * noise(x / 62, y / 62) + noise(x / 27, y / 27)) / 7;

/**
 * The nebula around the jars, as the dots of a picture that begins REACH to the left of the map and above it.
 * boxes are those of the map, each with a colour as [red, green, blue]. Where families meet, the closest
 * one counts most. An even mix of several colours would only be grey.
 */
export function nebula(boxes, { width, height }) {
  const columns = Math.ceil((width + 2 * REACH) / CELL);
  const rows = Math.ceil((height + 2 * REACH) / CELL);
  // For each dot the share of the light that still gets through, and the colours with their weights.
  const through = new Float32Array(columns * rows).fill(1);
  const added = new Float32Array(columns * rows * 4);
  const cell = (at) => Math.floor((at + REACH) / CELL);

  for (const { x, y, width: wide, height: high, colour } of boxes) {
    const last = { column: Math.min(columns - 1, cell(x + wide + REACH)), row: Math.min(rows - 1, cell(y + high / 2 + REACH)) };
    for (let row = Math.max(0, cell(y - high / 2 - REACH)); row <= last.row; row += 1) {
      for (let column = Math.max(0, cell(x - REACH)); column <= last.column; column += 1) {
        const px = (column + 0.5) * CELL - REACH;
        const py = (row + 0.5) * CELL - REACH;
        const away = Math.hypot(Math.max(x - px, 0, px - x - wide), Math.max(Math.abs(py - y) - high / 2, 0)) / REACH;
        if (away >= 1) continue;
        const share = 0.55 * soft(1 - away);
        const dot = row * columns + column;
        through[dot] *= 1 - share;
        const weight = share ** 4;
        colour.forEach((part, index) => (added[dot * 4 + index] += part * weight));
        added[dot * 4 + 3] += weight;
      }
    }
  }

  const dots = new Uint8ClampedArray(columns * rows * 4);
  through.forEach((left, dot) => {
    const sum = added[dot * 4 + 3];
    if (sum === 0) return;
    const place = [(dot % columns) * CELL, Math.floor(dot / columns) * CELL];
    for (let part = 0; part < 3; part += 1) dots[dot * 4 + part] = added[dot * 4 + part] / sum;
    dots[dot * 4 + 3] = 255 * DENSEST * (1 - left) * soft(Math.max(0, Math.min(1, 1.9 * gas(...place) - 0.45)));
  });
  return { columns, rows, dots, width: columns * CELL, height: rows * CELL };
}
