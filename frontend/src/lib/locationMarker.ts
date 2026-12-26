const SVG = `
<svg width="40" height="40" viewBox="-20 -20 40 40" aria-hidden="true"
     style="position:absolute;left:-20px;top:-20px;max-width:none;overflow:visible;transition:transform 120ms linear">
  <circle data-shape="dot" r="7" fill="#0ea5e9" stroke="#ffffff" stroke-width="3"/>
  <path data-shape="arrow" d="M0 -14 L10.5 11 L0 6 L-10.5 11 Z" fill="#0ea5e9" stroke="#ffffff" stroke-width="3"
        stroke-linejoin="round" paint-order="stroke" style="display:none"/>
</svg>`;

/** The angle that points as `to` does, reached from `from` by the shorter way round. */
export function nearestTurn(from: number, to: number): number {
  return from + ((((to - from) % 360) + 540) % 360) - 180;
}

/**
 * The "you are here" marker, for the 2D and 3D maps to place: an arrow pointing
 * the way the device faces, or a dot when that isn't known. A zero-sized box at
 * the point, which it overflows, as the maps' other markers are.
 */
export function createLocationMarker(): { element: HTMLElement; setHeading: (heading: number | null) => void } {
  const element = document.createElement('div');
  element.dataset.locationMarker = '';
  element.style.cssText = 'width:0;height:0;pointer-events:none';
  element.innerHTML = SVG;
  const svg = element.querySelector('svg')!;
  const dot = element.querySelector<SVGElement>('[data-shape="dot"]')!;
  const arrow = element.querySelector<SVGElement>('[data-shape="arrow"]')!;
  // Runs on past 360 rather than wrapping, or the transition would spin the arrow
  // all the way round whenever it passed north.
  let angle = 0;

  return {
    element,
    setHeading: (heading) => {
      dot.style.display = heading === null ? '' : 'none';
      arrow.style.display = heading === null ? 'none' : '';
      if (heading === null) return;
      angle = nearestTurn(angle, heading);
      svg.style.transform = `rotate(${angle}deg)`;
    },
  };
}
