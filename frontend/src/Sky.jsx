import { useLayoutEffect, useMemo, useRef } from 'react';
import { drift, nebula, REACH, SPARE, starTile } from './sky.js';

// From far to near. Near stars are larger, and move more with the map. The sizes have no common
// divisor, so the sky as a whole does not repeat.
const LAYERS = [
  { depth: 0.03, image: starTile({ size: 479, count: 150, largest: 0.9, seed: 11 }) },
  { depth: 0.08, image: starTile({ size: 661, count: 80, largest: 1.4, seed: 23 }) },
  { depth: 0.16, image: starTile({ size: 853, count: 34, largest: 2.1, seed: 37 }) },
];

/** The stars behind the map. They are only drawn once and then pushed around, which is quick. */
export function Stars({ view, gliding }) {
  return (
    <div className={gliding ? 'stars gliding' : 'stars'} aria-hidden="true">
      {LAYERS.map(({ depth, image }) => (
        <div
          key={depth}
          style={{
            inset: -SPARE,
            backgroundImage: image,
            transform: `translate(${drift(view.x, depth)}px, ${drift(view.y, depth)}px)`,
          }}
        />
      ))}
    </div>
  );
}

/** The clouds behind the jars on the map. colourOf gives the number of a jar's colour, or null for no cloud. */
export function Nebula({ map, colourOf }) {
  const canvas = useRef(null);
  const boxes = useMemo(
    () => map.boxes.map((box) => ({ ...box, number: colourOf(box) })).filter((box) => box.number !== null),
    [map, colourOf],
  );

  useLayoutEffect(() => {
    const pen = canvas.current.getContext('2d');
    const styles = getComputedStyle(canvas.current);
    const rgb = (number) => {
      // The colours are those of the style sheet. A canvas gives every colour back as #rrggbb.
      pen.fillStyle = styles.getPropertyValue(`--hue-${number}`);
      return [1, 3, 5].map((at) => parseInt(pen.fillStyle.slice(at, at + 2), 16));
    };
    const sky = nebula(boxes.map((box) => ({ ...box, colour: rgb(box.number) })), map);
    canvas.current.width = sky.columns;
    canvas.current.height = sky.rows;
    canvas.current.style.width = `${sky.width}px`;
    canvas.current.style.height = `${sky.height}px`;
    pen.putImageData(new ImageData(sky.dots, sky.columns, sky.rows), 0, 0);
  }, [boxes, map]);

  return <canvas ref={canvas} className="nebula" style={{ left: -REACH, top: -REACH }} aria-hidden="true" />;
}
