/**
 * Works out the map: every jar once, with a line from each jar to the ones it needs. In the tree a
 * jar that several others need is repeated below each of them. Here those lines meet in one place.
 */

const keyOf = (node, version = node.version) => `${node.groupId}:${node.artifactId}:${version}`;

/** The jars and lines of a tree. title names the project, which has no jar of its own in the tree. */
export function graphOf(tree, title) {
  const jars = new Map();
  const links = new Map();
  if (title) jars.set('', { key: '', artifactId: title, version: '', project: true });

  function walk(nodes, parent) {
    for (const node of nodes) {
      // A replaced version is not there, so its line goes to the version that is used instead.
      const replaced = node.status === 'replaced';
      const key = replaced ? keyOf(node, node.usedVersion) : keyOf(node);
      const known = jars.get(key);
      if (!known || (!known.used && node.status === 'used')) {
        jars.set(key, {
          key,
          groupId: node.groupId,
          artifactId: node.artifactId,
          version: replaced ? node.usedVersion : node.version,
          type: node.type,
          scope: node.scope,
          problem: node.problem ?? null,
          used: node.status === 'used',
          parent,
        });
      }
      // Another version was asked for here than the one that is used.
      const wanted = node.managedFrom ?? (replaced ? node.version : null);
      if (parent !== null && parent !== key) {
        const id = `${parent}>${key}`;
        const before = links.get(id);
        if (!before || before.wanted) {
          links.set(id, { id, from: parent, to: key, wanted, managed: Boolean(node.managedFrom) && !replaced });
        }
      }
      walk(node.children, key);
    }
  }
  walk(tree, title ? '' : null);
  return { jars: [...jars.values()], links: [...links.values()] };
}

/**
 * The versions a jar was asked for in, or null if all agree. used is the one that won and what it comes
 * from, others are the ones that lost with the jars that asked for them.
 */
export function versionsOf({ jars, links }, key, gradle) {
  const asking = links.filter((link) => link.to === key);
  if (!asking.some((link) => link.wanted)) return null;
  const names = new Map(jars.map((jar) => [jar.key, jar.artifactId]));
  const jar = jars.find((one) => one.key === key);

  const others = new Map();
  asking.forEach(({ wanted, from }) => {
    if (wanted) others.set(wanted, [...(others.get(wanted) ?? []), names.get(from)]);
  });

  let from;
  if (gradle) {
    // Gradle compares all requests, so everybody who asked for this version counts.
    from = asking.filter((link) => !link.wanted).map((link) => names.get(link.from));
    if (from.length === 0) from = ['a constraint or platform'];
  } else if (asking.some((link) => link.managed)) {
    from = ['dependencyManagement'];
  } else {
    // Maven takes the request closest to the project, which is where the tree shows the jar as used.
    from = [names.get(jar.parent) ?? 'your project'];
  }
  return { used: { version: jar.version, from }, others: [...others].map(([version, by]) => ({ version, from: by })) };
}

/** Every jar and line on a way from the start to the given jar. */
export function waysTo(links, key) {
  const jars = new Set([key]);
  const lines = new Set();
  const queue = [key];
  while (queue.length > 0) {
    const to = queue.pop();
    for (const link of links) {
      if (link.to !== to) continue;
      lines.add(link.id);
      if (!jars.has(link.from)) {
        jars.add(link.from);
        queue.push(link.from);
      }
    }
  }
  return { jars, lines };
}

/** Everything the given jar brings in, however far away. */
export function broughtInBy(links, key) {
  return waysTo(links.map((link) => ({ id: link.id, from: link.to, to: link.from })), key).jars;
}

/** The part of the graph that is about one jar: every way it comes in, and everything it brings in. */
export function around({ jars, links }, key) {
  const ways = waysTo(links, key);
  const below = broughtInBy(links, key);
  return {
    jars: jars.filter((jar) => ways.jars.has(jar.key) || below.has(jar.key)),
    links: links.filter((link) => ways.lines.has(link.id) || (below.has(link.from) && below.has(link.to))),
  };
}

/** Gives each jar a column, one further than the last jar that needs it. Returns the links that close a circle. */
function setColumns(boxes, links) {
  const out = new Map(boxes.map((box) => [box.key, []]));
  links.forEach((link) => out.get(link.from).push(link));
  const state = new Map();
  const order = [];
  const circular = new Set();
  function visit(key) {
    state.set(key, 'open');
    for (const link of out.get(key)) {
      if (state.get(link.to) === 'open') circular.add(link);
      else if (!state.has(link.to)) visit(link.to);
    }
    state.set(key, 'done');
    order.unshift(key);
  }
  boxes.forEach((box) => state.has(box.key) || visit(box.key));

  const byKey = new Map(boxes.map((box) => [box.key, box]));
  order.forEach((key) => {
    out.get(key).forEach((link) => {
      if (circular.has(link)) return;
      const to = byKey.get(link.to);
      to.column = Math.max(to.column, byKey.get(key).column + 1);
    });
  });
  return circular;
}

const lengthOf = (column, gap) => column.reduce((sum, box) => sum + box.size + gap, -gap);

/**
 * Splits each column that is longer than limit, so that the map fits a window in that direction. Jars in
 * one column never need each other. Those that need nothing go first, as no lines have to pass the rest.
 */
function splitColumns(boxes, links, gap, limit) {
  const needing = new Set(links.map((link) => link.from));
  const columns = [];
  boxes.forEach((box) => (columns[box.column] ??= []).push(box));
  let next = 0;
  for (const column of columns) {
    const total = lengthOf(column, gap);
    const share = total / Math.ceil(total / limit);
    let filled = 0;
    for (const box of [...column].sort((a, b) => needing.has(a.key) - needing.has(b.key))) {
      if (filled > 0 && (filled + box.size > limit || filled + box.size / 2 > share)) {
        next += 1;
        filled = 0;
      }
      box.column = next;
      filled += box.size + gap;
    }
    next += 1;
  }
}

const mean = (numbers) => numbers.reduce((sum, n) => sum + n, 0) / numbers.length;

function crossings(columns, pieces) {
  const place = new Map(columns.flatMap((column) => column.map((box, index) => [box, index])));
  let total = 0;
  for (const between of pieces) {
    for (let i = 0; i < between.length; i += 1) {
      for (let j = i + 1; j < between.length; j += 1) {
        const a = place.get(between[i].from) - place.get(between[j].from);
        const b = place.get(between[i].to) - place.get(between[j].to);
        if (a * b < 0) total += 1;
      }
    }
  }
  return total;
}

/** Sorts each column by where its neighbours stand, back and forth, and keeps the calmest picture. */
function sortColumns(columns, pieces) {
  let best = columns.map((column) => [...column]);
  let fewest = crossings(columns, pieces);
  for (let round = 0; round < 16 && fewest > 0; round += 1) {
    const forward = round % 2 === 0;
    const place = new Map(columns.flatMap((column) => column.map((box, index) => [box, (index + 0.5) / column.length])));
    const steps = columns.map((_, index) => index);
    for (const index of forward ? steps.slice(1) : steps.slice(0, -1).reverse()) {
      const wish = new Map(
        columns[index].map((box) => {
          const near = forward ? box.before : box.after;
          return [box, near.length > 0 ? mean(near.map((other) => place.get(other))) : place.get(box)];
        }),
      );
      columns[index].sort((a, b) => wish.get(a) - wish.get(b));
      columns[index].forEach((box, at) => place.set(box, (at + 0.5) / columns[index].length));
    }
    const now = crossings(columns, pieces);
    if (now < fewest) {
      fewest = now;
      best = columns.map((column) => [...column]);
    }
  }
  return best;
}

/**
 * Puts the boxes of one column as close to where they want to be as their order and size allow, and no
 * further than reach from the middle.
 */
function settle(column, wish, gap, reach) {
  // Seen without their sizes, boxes may touch but not swap. Those that would swap share one place.
  let offset = 0;
  const groups = [];
  const offsets = column.map((box, index) => {
    if (index > 0) offset += (column[index - 1].size + box.size) / 2 + gap;
    return offset;
  });
  column.forEach((box, index) => {
    const weight = box.bend ? 3 : 1;
    let group = { at: wish(box) - offsets[index], weight, count: 1 };
    while (groups.length > 0 && groups.at(-1).at > group.at) {
      const last = groups.pop();
      const both = last.weight + group.weight;
      group = { at: (last.at * last.weight + group.at * group.weight) / both, weight: both, count: last.count + group.count };
    }
    groups.push(group);
  });
  const low = column[0].size / 2 - reach;
  const high = reach - column.at(-1).size / 2 - offsets.at(-1);
  let index = 0;
  groups.forEach((group) => {
    const at = Math.max(low, Math.min(high, group.at));
    for (let n = 0; n < group.count; n += 1, index += 1) column[index].place = at + offsets[index];
  });
}

/**
 * Places the jars in columns from left to right, or with down in rows from top to bottom. The code calls
 * both columns: length is the side of a box along the flow, size the other one, and place its middle there.
 * sizeOf gives the width and height of a jar's box. No column gets much longer than limit.
 * Lines to the same jar run together as soon as they can, so a jar that many need has one line in,
 * not dozens next to each other. Returns the boxes, and the pieces the lines are made of, each with the
 * ids of the links that run through it.
 */
export function layout({ jars, links }, sizeOf, { down = false, limit = Infinity, gap = down ? 14 : 10, between = down ? 56 : 40 } = {}) {
  const boxes = jars.map((jar) => {
    const { width, height } = sizeOf(jar);
    const [length, size] = down ? [height, width] : [width, height];
    return { ...jar, width, height, length, size, column: 0, before: [], after: [] };
  });
  const byKey = new Map(boxes.map((box) => [box.key, box]));
  const circular = setColumns(boxes, links);
  splitColumns(boxes, links, gap, limit);
  const count = Math.max(0, ...boxes.map((box) => box.column + 1));
  const columns = Array.from({ length: count }, () => []);
  boxes.forEach((box) => columns[box.column].push(box));

  const pieces = Array.from({ length: count }, () => new Map());
  const bends = new Map();
  function connect(from, to, link) {
    const id = `${from.key}>${to.key}`;
    const known = pieces[from.column].get(id);
    if (known) {
      known.links.push(link);
      return;
    }
    pieces[from.column].set(id, { id, from, to, links: [link] });
    from.after.push(to);
    to.before.push(from);
  }
  for (const link of links) {
    if (circular.has(link)) continue;
    let from = byKey.get(link.from);
    const to = byKey.get(link.to);
    for (let column = from.column + 1; column < to.column; column += 1) {
      const id = `${to.key}@${column}`;
      if (!bends.has(id)) {
        bends.set(id, { key: id, bend: true, column, length: 0, size: 2, before: [], after: [] });
        columns[column].push(bends.get(id));
      }
      connect(from, bends.get(id), link);
      from = bends.get(id);
    }
    connect(from, to, link);
  }

  const lists = pieces.map((map) => [...map.values()]);
  const sorted = sortColumns(columns, lists);
  const reach = Math.max(limit, ...sorted.map((column) => lengthOf(column, gap))) / 2;
  sorted.forEach((column) => settle(column, () => 0, gap, reach));
  for (let round = 0; round < 24; round += 1) {
    const forward = round % 2 === 0;
    const near = (box) => (round > 19 ? [...box.before, ...box.after] : forward ? box.before : box.after);
    (forward ? sorted : [...sorted].reverse()).forEach((column) =>
      settle(column, (box) => (near(box).length > 0 ? mean(near(box).map((other) => other.place)) : box.place), gap, reach),
    );
  }

  let reached = 0;
  const edges = sorted.map((column) => {
    const start = reached;
    const end = start + Math.max(...column.map((box) => box.length));
    reached = end + between;
    return { start, end };
  });
  const lowest = Math.min(...sorted.flat().map((box) => box.place - box.size / 2));
  sorted.flat().forEach((box) => {
    box.at = edges[box.column].start;
    box.place -= lowest;
  });

  const point = (at, place) => (down ? `${place} ${at}` : `${at} ${place}`);
  const lines = lists.flat().map(({ id, from, to, links: through }) => {
    const start = from.at + from.length;
    const { end } = edges[from.column];
    const half = (to.at - end) / 2;
    return {
      id,
      links: through.map((link) => link.id),
      path:
        `M${point(start, from.place)}L${point(end, from.place)}` +
        `C${point(end + half, from.place)} ${point(to.at - half, to.place)} ${point(to.at, to.place)}`,
    };
  });
  // The rare line that closes a circle goes back beside both boxes.
  circular.forEach((link) => {
    const ends = [byKey.get(link.from), byKey.get(link.to)];
    const [from, to] = ends.map((box) => [box.at + box.length / 2, box.place + box.size / 2]);
    const far = Math.max(from[1], to[1]) + 28;
    lines.push({
      id: link.id,
      links: [link.id],
      path: `M${point(...from)}C${point(from[0], far)} ${point(to[0], far)} ${point(...to)}`,
    });
  });

  const long = count > 0 ? edges.at(-1).end : 0;
  const across = Math.max(0, ...sorted.flat().map((box) => box.place + box.size / 2));
  return {
    // x is the left edge of a box, y its middle.
    boxes: boxes.map(({ before, after, at, place, length, size, ...box }) => ({
      ...box,
      x: down ? place - size / 2 : at,
      y: down ? at + length / 2 : place,
    })),
    lines,
    width: down ? across : long,
    height: down ? long : across,
  };
}
