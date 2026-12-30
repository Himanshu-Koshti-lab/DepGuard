import { useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react';
import { around, graphOf, layout, versionsOf, waysTo } from './jarMap.js';
import { familiesOf, familyOf } from './families.js';
import { count, inWords, Levels } from './Vulnerabilities.jsx';
import { diameterOf, neededBy, SUN, surfaceOf } from './planets.js';
import { Nebula, Stars } from './Sky.jsx';

const MARGIN = 28;
const FOOT = 60; // Below the map there has to be room for the buttons.
const SMALLEST = 0.15;
const LARGEST = 2;
const READABLE = 0.75; // Smaller than this, the names are hard to read, so a large map shows its start only.
const WAY = 0.58; // To show all that belongs to one jar, the map may get a little smaller than that.

const clamp = (n, low, high) => Math.min(high, Math.max(low, n));

let pen;
function widthOf(text, font) {
  pen ??= document.createElement('canvas').getContext('2d');
  pen.font = font;
  return pen.measureText(text).width;
}

const MOST = 3; // More versions than this are only listed in the panel.

/** One line for each version a jar was asked for in: the one that is used first, then those that lost. */
function versionLines(versions) {
  if (!versions) return [];
  const all = [{ ...versions.used, used: true }, ...versions.others];
  return all.slice(0, MOST).map(({ version, from, used }, index) => {
    const rest = from.length > 1 ? ` +${from.length - 1}` : '';
    const hidden = index === MOST - 1 && all.length > MOST ? `, ${all.length - MOST} more` : '';
    return { version, used, from: `from ${from[0]}${rest}${hidden}` };
  });
}

// Most jars are in the compile scope. Only the scopes that keep a jar out of the finished program are worth a word.
const scopeOf = (jar) => (['test', 'provided', 'system'].includes(jar.scope) ? jar.scope : '');
const PROBLEMS = { missing: 'not found', unreadable: 'its pom has errors' };

const RING = 1.6; // A jar with a replaced version has a ring, which is this much wider than its planet.

/**
 * The room a jar needs: its planet, and next to it its name, version and scope, with a line for each thing
 * there is to say about it. From top to bottom, the planet is above the text.
 */
function sizeOf(jar, report, lines, diameter, down) {
  const family = "'Instrument Sans Variable', system-ui, sans-serif";
  const name = widthOf(jar.artifactId, `650 15px ${family}`) + (jar.version ? 8 + widthOf(jar.version, `500 14px ${family}`) : 0) +
    (scopeOf(jar) ? 8 + widthOf(scopeOf(jar), `500 13px ${family}`) : 0);
  const levels = report ? 110 : 0;
  const problem = jar.problem ? widthOf(PROBLEMS[jar.problem], `650 13px ${family}`) : 0;
  const versions = lines.map((line) => widthOf(`${line.version}  ${line.from}`, `500 13px ${family}`) + 4);
  const planet = diameter * (lines.length > 0 ? RING : 1);
  const width = Math.max(name, levels, problem, ...versions) + 14;
  const height = 26 + (report ? 18 : 0) + (jar.problem ? 18 : 0) + (lines.length > 0 ? 17 * lines.length + 5 : 0);
  return down
    ? { width: Math.ceil(Math.max(planet, width)), height: diameter + 4 + height }
    : { width: Math.ceil(planet + 2 + width), height: Math.max(diameter, height) };
}

const roomIn = (frame) => ({ x: frame.width - 2 * MARGIN, y: frame.height - MARGIN - FOOT });

/** The view that shows the whole map, or if that would get smaller than least, its start or the picked jar. */
function fitted(map, frame, down, picked, least) {
  const room = roomIn(frame);
  const k = Math.max(Math.min(room.x / map.width, room.y / map.height, 1), least);
  const first = map.boxes.find((box) => (picked ? box.key === picked : box.column === 0));
  // A map that is too long begins at its start, or across the flow with its first jar in the middle.
  const place = (space, long, middle, along) => {
    if (long <= space) return along && down ? MARGIN : MARGIN + (space - long) / 2;
    return along && !picked ? MARGIN : MARGIN + clamp(space / 2 - middle, space - long, 0);
  };
  return {
    k,
    x: place(room.x, map.width * k, (first.x + first.width / 2) * k, !down),
    y: place(room.y, map.height * k, first.y * k, down),
  };
}

const FLOWS = {
  right: { label: 'Left to right', arrow: 'M2 8h11M9 4l4 4-4 4' },
  down: { label: 'Top to bottom', arrow: 'M8 2v11M4 9l4 4 4-4' },
};

// The browser may not allow a page to remember anything. Then the choice counts until the next visit.
function savedFlow() {
  try {
    return localStorage.getItem('map-flow');
  } catch {
    return null;
  }
}

function saveFlow(flow) {
  try {
    localStorage.setItem('map-flow', flow);
  } catch {
    // Nothing to do, see above.
  }
}

/**
 * Every jar once, with lines to the jars it needs, from left to right or from top to bottom. Dragging and
 * scrolling move the map, pinching and Ctrl with the wheel zoom it. Once a jar is picked, only the ways it
 * comes in and what it brings in are there, until onClear is called. Colours tell the families of jars
 * apart. title names the project, or is null for a library.
 * The project, or the library the map is about, is a sun. The other jars are planets, see planets.js. Lights
 * run along the lines to the jar that is picked or pointed at.
 * onClear is called for a click next to the jars.
 */
export default function MapView({ tree, title, gradle, filter, check, selected, onPick, onClear }) {
  const frame = useRef(null);
  const drag = useRef(null);
  const moved = useRef(false); // Once the map was moved, it no longer fits itself to the window.
  const before = useRef(null); // Where the whole map was when a jar was picked.
  const shown = useRef(null); // The jar the map was about last.
  const [size, setSize] = useState(null);
  const [stage, setStage] = useState(null); // The room for the map while no panel is open.
  const [chosen, setChosen] = useState(savedFlow);
  const [view, setView] = useState({ x: 0, y: 0, k: 1 });
  const [hovered, setHovered] = useState(null);
  const [chosenLit, setLit] = useState(null); // 'replaced', 'missing' or the key of a family, while the rest is faded.
  const [dragging, setDragging] = useState(false);
  const [gliding, setGliding] = useState(false); // The map moves by itself, so the eye has to be able to follow.

  const graph = useMemo(() => graphOf(tree, title), [tree, title]);
  const versions = useMemo(
    () => new Map(graph.jars.map((jar) => [jar.key, versionLines(versionsOf(graph, jar.key, gradle))])),
    [graph, gradle],
  );
  // Until somebody chooses, a window that is higher than wide gets the map that is higher than wide.
  const flow = FLOWS[chosen] ? chosen : stage && stage.height > stage.width ? 'down' : 'right';
  const down = flow === 'down';
  const limit = down && stage ? Math.max(stage.width - 2 * MARGIN, 240) : Infinity;
  const picked = graph.jars.some((jar) => jar.key === selected) ? selected : null;
  const needs = useMemo(() => neededBy(graph.links), [graph]);
  const sun = title ? '' : tree.length === 1 ? graph.jars[0].key : null;
  const diameter = (jar) => (jar.key === sun ? SUN : diameterOf(needs.get(jar.key)));
  const place = (part, within) =>
    layout(part, (jar) => sizeOf(jar, check.byJar.get(jar.key), versions.get(jar.key), diameter(jar), down), {
      down,
      limit: within,
      between: down ? 48 : 28,
    });
  const whole = useMemo(() => place(graph, limit), [graph, check.byJar, versions, down, limit]);
  // The panel is open now, so there is less room than for the whole map.
  const narrow = down && size ? Math.max(size.width - 2 * MARGIN, 240) : Infinity;
  const own = useMemo(() => (picked ? place(around(graph, picked), narrow) : null), [graph, check.byJar, versions, down, narrow, picked]);
  const map = own ?? whole;
  const ways = useMemo(() => (picked ? waysTo(graph.links, picked) : null), [graph, picked]);
  const families = useMemo(() => familiesOf(graph.jars), [graph]);
  const colours = useMemo(() => new Map(families.map((family) => [family.key, family.colour])), [families]);
  const replaced = useMemo(() => graph.jars.filter((jar) => versions.get(jar.key).length > 0), [graph, versions]);
  const missing = useMemo(() => graph.jars.filter((jar) => jar.problem), [graph]);
  const lit = picked ? null : chosenLit;
  /** The jars and lines that stay clear. For a family these are its own, else also the jars that asked for them. */
  const clearFor = (what) => {
    const keys = new Set((what === 'replaced' ? replaced : what === 'missing' ? missing : graph.jars.filter((jar) => !jar.project && familyOf(jar.groupId) === what)).map((jar) => jar.key));
    const family = colours.has(what);
    const lines = graph.links.filter((link) => keys.has(link.to) && (!family || keys.has(link.from)));
    return { jars: new Set([...keys, ...lines.map((link) => link.from)]), lines: new Set(lines.map((link) => link.id)) };
  };
  const clear = useMemo(() => (lit ? clearFor(lit) : null), [lit, graph, replaced, missing]);
  const wanted = useMemo(() => new Set(graph.links.filter((link) => link.wanted).map((link) => link.id)), [graph]);
  const near = useMemo(() => (hovered && hovered !== picked ? waysTo(graph.links, hovered).lines : null), [graph, hovered, picked]);
  // While some jars are lit, only these have clouds around them.
  const cloudOf = useCallback(
    (jar) => (jar.project || (clear && !clear.jars.has(jar.key)) ? null : colours.get(familyOf(jar.groupId))),
    [clear, colours],
  );
  const needle = filter.trim().toLowerCase();
  const matches = (jar) => !jar.project && `${jar.groupId}:${jar.artifactId}:${jar.version}`.toLowerCase().includes(needle);

  useLayoutEffect(() => {
    const outer = frame.current.closest('.stage');
    const watch = new ResizeObserver(() => {
      setSize({ width: frame.current.clientWidth, height: frame.current.clientHeight });
      setStage({ width: outer.clientWidth, height: frame.current.clientHeight });
    });
    watch.observe(frame.current);
    watch.observe(outer);
    return () => watch.disconnect();
  }, []);

  const fitting = (least = picked ? WAY : READABLE) => fitted(map, size, down, picked, least);

  useLayoutEffect(() => {
    if (!size) return;
    if (picked !== shown.current) {
      if (!shown.current) before.current = { map: whole, view, moved: moved.current };
      const back = !picked && before.current?.map === whole && before.current.moved;
      shown.current = picked;
      moved.current = back;
      setGliding(true);
      if (back) setView(before.current.view);
    }
    if (!moved.current) setView(fitting());
  }, [map, size, picked]);

  /**
   * Moves the map just enough to have a jar in sight, and as many of the others with it as fit. Without
   * a jar, the first of the others count.
   */
  function reveal(key, others = new Set()) {
    const all = map.boxes.filter((b) => b.key === key || others.has(b.key));
    if (all.length === 0 || !size) return;
    const box = all.find((b) => b.key === key);
    const area = {
      left: Math.min(...all.map((b) => b.x)),
      right: Math.max(...all.map((b) => b.x + b.width)),
      top: Math.min(...all.map((b) => b.y - b.height / 2)),
      bottom: Math.max(...all.map((b) => b.y + b.height / 2)),
    };
    const room = roomIn(size);
    // How far to go so that the part from low to high is in sight. If it is too long, one end has to do.
    const shift = (at, low, high, space) =>
      box ? Math.min(Math.max(at, MARGIN - low), MARGIN + space - high) : Math.max(Math.min(at, MARGIN + space - high), MARGIN - low);
    setGliding(true);
    setView((now) => {
      const fits = Math.min(room.x / (area.right - area.left), room.y / (area.bottom - area.top));
      const k = Math.min(now.k, Math.max(fits, WAY));
      const x = shift(now.x, area.left * k, area.right * k, room.x);
      const y = shift(now.y, area.top * k, area.bottom * k, room.y);
      if (!box) return { k, x, y };
      return {
        k,
        x: shift(x, box.x * k, (box.x + box.width) * k, room.x),
        y: shift(y, (box.y - box.height / 2) * k, (box.y + box.height / 2) * k, room.y),
      };
    });
  }

  // While a jar is picked, Escape belongs to the panel, which closes and so brings back the whole map.
  useEffect(() => {
    if (!lit) return undefined;
    const onKey = (event) => event.key === 'Escape' && !event.target.closest('input, textarea') && setLit(null);
    document.addEventListener('keydown', onKey);
    return () => document.removeEventListener('keydown', onKey);
  }, [lit]);

  function zoom(factor, at) {
    moved.current = true;
    setGliding(!at);
    setView((now) => {
      const k = clamp(now.k * factor, SMALLEST, LARGEST);
      const point = at ?? { x: size.width / 2, y: size.height / 2 };
      return { k, x: point.x - ((point.x - now.x) * k) / now.k, y: point.y - ((point.y - now.y) * k) / now.k };
    });
  }

  // React listens to the wheel passively, which would let the browser zoom the whole page as well.
  useEffect(() => {
    const element = frame.current;
    const onWheel = (event) => {
      event.preventDefault();
      const line = event.deltaMode === 1 ? 20 : 1;
      if (event.ctrlKey || event.metaKey) {
        const box = element.getBoundingClientRect();
        zoom(Math.exp(clamp(-event.deltaY * line, -60, 60) / 150), { x: event.clientX - box.left, y: event.clientY - box.top });
      } else {
        moved.current = true;
        setGliding(false);
        const [dx, dy] = event.shiftKey && !event.deltaX ? [event.deltaY, 0] : [event.deltaX, event.deltaY];
        setView((now) => ({ ...now, x: now.x - dx * line, y: now.y - dy * line }));
      }
    };
    element.addEventListener('wheel', onWheel, { passive: false });
    return () => element.removeEventListener('wheel', onWheel);
  }, []);

  function onPointerDown(event) {
    if (event.button === 0) drag.current = { x: event.clientX, y: event.clientY, view, on: false };
  }

  function onPointerMove(event) {
    const start = drag.current;
    if (!start) return;
    const dx = event.clientX - start.x;
    const dy = event.clientY - start.y;
    if (!start.on && Math.hypot(dx, dy) < 5) return;
    if (!start.on) {
      start.on = true;
      moved.current = true;
      setDragging(true);
      setGliding(false);
      frame.current.setPointerCapture(event.pointerId);
    }
    setView({ ...start.view, x: start.view.x + dx, y: start.view.y + dy });
  }

  function onPointerUp() {
    // The click that ends a drag comes right after this, and must not pick the jar below it.
    if (drag.current?.on) setTimeout(() => setDragging(false));
    drag.current = null;
  }

  function fit() {
    moved.current = false;
    setGliding(true);
    setView(fitting(SMALLEST));
  }

  function turn(next) {
    moved.current = false;
    setGliding(false);
    setChosen(next);
    saveFlow(next);
  }

  function light(what) {
    if (picked) onClear();
    if (lit === what) {
      setLit(null);
      return;
    }
    setLit(what);
    if (!picked) {
      moved.current = true;
      reveal(null, clearFor(what).jars);
    }
  }

  const lineClass = (line) => {
    const names = ['line'];
    const strong = ways?.lines ?? clear?.lines ?? null;
    const shown = strong ? line.links.filter((id) => strong.has(id)) : line.links;
    if (shown.length > 0 && shown.every((id) => wanted.has(id))) names.push('wanted');
    if (shown.length > 0 && strong) names.push('way');
    if (clear && shown.length === 0) names.push('dim');
    if (near && line.links.some((id) => near.has(id))) names.push('near');
    return names.join(' ');
  };

  const boxClass = (jar) => {
    const names = ['spot'];
    if (jar.project) names.push('project');
    else if (colours.get(familyOf(jar.groupId)) !== null) names.push(`hue-${colours.get(familyOf(jar.groupId))}`);
    if (jar.problem) names.push('missing');
    if (jar.key === picked) names.push('picked');
    else if (ways?.jars.has(jar.key)) names.push('way');
    if (needle && !matches(jar) && !jar.project && jar.key !== picked) names.push('dim');
    if (clear && !clear.jars.has(jar.key) && !names.includes('dim') && !jar.project) names.push('dim');
    if (needle && matches(jar)) names.push('hit');
    if (versions.get(jar.key).length > 0) names.push('replaced');
    return names.join(' ');
  };

  // Lines that matter are drawn last, on top of the others.
  const lines = map.lines.map((line) => ({ ...line, className: lineClass(line) }));
  lines.sort((a, b) => /way|near/.test(a.className) - /way|near/.test(b.className));
  const signals = lines.filter((line) => line.links.some((id) => ways?.lines.has(id) || near?.has(id)));
  const nothing = needle && !map.boxes.some(matches);

  // The families of what is on the map now. Those without a colour share one entry at the end.
  const there = new Map();
  map.boxes.filter((jar) => !jar.project).forEach((jar) => {
    const family = familyOf(jar.groupId);
    there.set(family, (there.get(family) ?? 0) + 1);
  });
  const key = families.filter((family) => there.has(family.key));
  const plain = key.filter((family) => family.colour === null).reduce((sum, family) => sum + there.get(family.key), 0);

  return (
    <div className="map-view">
      <div className="key" role="group" aria-label="Colours of the map">
        {key.filter((family) => family.colour !== null).map((family) => (
          <button
            key={family.key}
            type="button"
            className={`hue-${family.colour}`}
            aria-pressed={lit === family.key}
            title={`Show only the jars of ${family.name}`}
            onClick={() => light(family.key)}
          >
            {family.name} <span className="soft">{there.get(family.key)}</span>
          </button>
        ))}
        {plain > 0 && (
          <span>
            others <span className="soft">{plain}</span>
          </span>
        )}
      </div>
      <div
        className={dragging ? 'map dragging' : 'map'}
        ref={frame}
        onPointerDown={onPointerDown}
        onPointerMove={onPointerMove}
        onPointerUp={onPointerUp}
        onPointerCancel={onPointerUp}
        onClickCapture={(event) => dragging && event.stopPropagation()}
        onClick={(event) => !event.target.closest('.spot, .zoom, .legend button') && onClear()}
      >
        <Stars view={view} gliding={gliding} />
        <div
          className={`ground ${flow}${gliding ? ' gliding' : ''}`}
          role="group"
          aria-label="Map of the jars"
          style={{ width: map.width, height: map.height, transform: `translate(${view.x}px, ${view.y}px) scale(${view.k})` }}
        >
          <Nebula key={`around ${picked}`} map={map} colourOf={cloudOf} />
          <svg key={picked} width={map.width} height={map.height} aria-hidden="true">
            {lines.map((line) => (
              <path key={line.id} d={line.path} className={line.className} />
            ))}
            {/* Each piece of a line counts as 1 long, so a light that leaves one piece enters the next. */}
            {signals.map((line) => (
              <path key={`${line.id} light`} d={line.path} pathLength="1" className="signal" />
            ))}
          </svg>
          {map.boxes.map((jar) => {
            const report = check.byJar.get(jar.key);
            const style = { left: jar.x, top: jar.y - jar.height / 2, width: jar.width, height: jar.height };
            const globe = ['globe', jar.key === sun ? 'sun' : surfaceOf(jar.artifactId)];
            if (report) globe.push(report.vulnerabilities[0].severity);
            const content = (
              <>
                <span className={globe.join(' ')} style={{ '--size': `${diameter(jar)}px` }} aria-hidden="true">
                  <i />
                </span>
                <span className="label">
                  <span>
                    <span className="artifact">{jar.artifactId}</span>
                    {jar.version && <span className="version">{jar.version}</span>}
                    {scopeOf(jar) && <span className={`scope ${jar.scope}`}>{jar.scope}</span>}
                  </span>
                  {jar.problem && <strong className="trouble">{PROBLEMS[jar.problem]}</strong>}
                  {report && <Levels jar={report} />}
                  {versions.get(jar.key).length > 0 && (
                    <span className="asked">
                      {versions.get(jar.key).map((line) => (
                        <span key={line.version}>
                          {line.used ? line.version : <s>{line.version}</s>} {line.from}
                        </span>
                      ))}
                    </span>
                  )}
                </span>
              </>
            );
            // Only jars have details to show. The project itself, a pom and a platform do not.
            if (!jar.used || jar.type === 'pom' || jar.type === 'platform') {
              return (
                <span key={jar.key} className={boxClass(jar)} style={style} title={jar.groupId}>
                  {content}
                </span>
              );
            }
            return (
              <button
                key={jar.key}
                type="button"
                className={boxClass(jar)}
                style={style}
                title={report ? `${jar.groupId}, ${inWords(report)}` : jar.groupId}
                aria-pressed={jar.key === picked}
                onClick={() => onPick(jar)}
                onFocus={(event) => event.target.matches(':focus-visible') && reveal(jar.key)}
                onPointerEnter={() => setHovered(jar.key)}
                onPointerLeave={() => setHovered(null)}
              >
                {content}
              </button>
            );
          })}
        </div>

        {nothing && (
          <p className="empty">
            No jar on this map matches “{filter.trim()}”.{picked && graph.jars.some(matches) && ' The whole map has one.'}
          </p>
        )}
        <div className="legend">
          {picked && (
            <button type="button" className="quiet" onClick={onClear}>
              Show all jars <kbd>Esc</kbd>
            </button>
          )}
          {!picked && missing.length > 0 && (
            <button type="button" className="quiet trouble" aria-pressed={lit === 'missing'} onClick={() => light('missing')}>
              {count(missing.length, 'library', 'libraries')} {missing.every((jar) => jar.problem === 'missing') ? 'not found' : 'not complete'}
              {lit === 'missing' && <kbd>Esc</kbd>}
            </button>
          )}
          {!picked && replaced.length > 0 && (
            <button type="button" className="quiet" aria-pressed={lit === 'replaced'} onClick={() => light('replaced')}>
              <svg viewBox="0 0 24 4" aria-hidden="true">
                <path className="line wanted way" d="M0 2H24" />
              </svg>
              {count(replaced.length, 'jar')} with a replaced version
              {lit === 'replaced' && <kbd>Esc</kbd>}
            </button>
          )}
          <p>
            The bigger a planet, the more jars need it
            <br />
            Drag to move, pinch or Ctrl + scroll to zoom
          </p>
        </div>
        <div className="zoom">
          <div role="group" aria-label="Direction of the map">
            {Object.entries(FLOWS).map(([key, { label, arrow }]) => (
              <button key={key} type="button" className="quiet" aria-label={label} title={label} aria-pressed={flow === key} onClick={() => turn(key)}>
                <svg viewBox="0 0 16 16" aria-hidden="true">
                  <path d={arrow} />
                </svg>
              </button>
            ))}
          </div>
          <div role="group" aria-label="Zoom">
            <button type="button" className="quiet" aria-label="Zoom out" onClick={() => zoom(1 / 1.25)}>
              −
            </button>
            <button type="button" className="quiet" aria-label="Zoom in" onClick={() => zoom(1.25)}>
              +
            </button>
            <button type="button" className="quiet" onClick={fit}>
              Fit
            </button>
          </div>
        </div>
      </div>
    </div>
  );
}
