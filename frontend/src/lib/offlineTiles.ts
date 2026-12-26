import L from 'leaflet';
import { inRing } from './britain.ts';
import type { OfflineBounds, OutlinePoint, TileRange } from '../offline.ts';

// Which tiles the 2D map asks for over an area, so they can be downloaded ahead of
// time. Worked out with the map's own CRS, so British National Grid layers come out
// as the same tile numbers Leaflet requests, not Web Mercator ones. Only the ranges
// go to the app, which counts through them itself: a big area is hundreds of
// thousands of tiles, too many to list here.

export interface TileTemplate {
  // The tile's address under the API's /tiles/, as `{z}/{x}/{y}` template, e.g.
  // `OS_MAPS/Outdoor_27700/{z}/{x}/{y}.png`. The app stores the tile under it.
  path: string;
  crs: L.CRS;
  // Web Mercator wraps round the world and stops at 2^z tiles a side; the British
  // National Grid's tiles run on from its origin, and the server 404s past its edge.
  wraps: boolean;
}

const TILE_SIZE = 256;
const MERCATOR_LAT = 85.0511287798;

export function tileRange(template: TileTemplate, bounds: OfflineBounds, z: number): TileRange | null {
  const clampLat = (lat: number) => (template.wraps ? Math.max(Math.min(lat, MERCATOR_LAT), -MERCATOR_LAT) : lat);
  // A grid's lines aren't parallels and meridians, so the corners and the middles
  // of the edges are all projected, and the box round them taken.
  const lats = [bounds.south, (bounds.south + bounds.north) / 2, bounds.north].map(clampLat);
  const lngs = [bounds.west, (bounds.west + bounds.east) / 2, bounds.east];
  let minX = Infinity;
  let maxX = -Infinity;
  let minY = Infinity;
  let maxY = -Infinity;
  for (const lat of lats) {
    for (const lng of lngs) {
      const point = template.crs.latLngToPoint(L.latLng(lat, lng), z);
      minX = Math.min(minX, point.x);
      maxX = Math.max(maxX, point.x);
      minY = Math.min(minY, point.y);
      maxY = Math.max(maxY, point.y);
    }
  }
  const last = template.wraps ? 2 ** z - 1 : Infinity;
  const range = {
    z,
    minX: Math.max(Math.floor(minX / TILE_SIZE), 0),
    maxX: Math.min(Math.floor(maxX / TILE_SIZE), last),
    minY: Math.max(Math.floor(minY / TILE_SIZE), 0),
    maxY: Math.min(Math.floor(maxY / TILE_SIZE), last),
  };
  return range.minX > range.maxX || range.minY > range.maxY ? null : range;
}

/** The box round a drawn outline. */
export function outlineBounds(outline: OutlinePoint[]): OfflineBounds {
  const lats = outline.map((point) => point.lat);
  const lngs = outline.map((point) => point.lng);
  return { south: Math.min(...lats), west: Math.min(...lngs), north: Math.max(...lats), east: Math.max(...lngs) };
}

/** A box as an outline, for drawing an area that was framed on the screen. */
export function boundsOutline({ south, west, north, east }: OfflineBounds): OutlinePoint[] {
  return [
    { lat: north, lng: west },
    { lat: north, lng: east },
    { lat: south, lng: east },
    { lat: south, lng: west },
  ];
}

/**
 * An outline drawn on a map scrolled round the world, where longitudes run on past
 * ±180, moved back as a whole to the real one.
 */
export function onRealWorld(outline: OutlinePoint[]): OutlinePoint[] {
  const { west, east } = outlineBounds(outline);
  const shift = 360 * Math.round((west + east) / 2 / 360);
  return shift === 0 ? outline : outline.map(({ lat, lng }) => ({ lat, lng: lng - shift }));
}

// About 5 km: short enough that a straight side is the same line in either grid.
const SIDE_STEP_DEGREES = 0.05;
const SIDE_MAX_STEPS = 64;

/**
 * The outline with points added along its sides. A side that is straight in one of
 * the map's projections bends in the other, so the map draws, and the tiles are
 * picked from, these same points in both.
 */
export function fillSides(outline: OutlinePoint[]): OutlinePoint[] {
  return outline.flatMap((from, i) => {
    const to = outline[(i + 1) % outline.length];
    const longest = Math.max(Math.abs(to.lat - from.lat), Math.abs(to.lng - from.lng));
    const steps = Math.min(Math.max(Math.ceil(longest / SIDE_STEP_DEGREES), 1), SIDE_MAX_STEPS);
    return Array.from({ length: steps }, (_, step) => ({
      lat: from.lat + ((to.lat - from.lat) * step) / steps,
      lng: from.lng + ((to.lng - from.lng) * step) / steps,
    }));
  });
}

/** Points along an outline's sides and spread over its inside, for asking where it is. */
export function outlineSamples(outline: OutlinePoint[]): OutlinePoint[] {
  const { south, west, north, east } = outlineBounds(outline);
  const ring = outline.map(({ lat, lng }): [number, number] => [lng, lat]);
  const samples = fillSides(outline);
  const across = 12;
  for (let row = 0; row < across; row++) {
    for (let column = 0; column < across; column++) {
      const lat = south + ((north - south) * (row + 0.5)) / across;
      const lng = west + ((east - west) * (column + 0.5)) / across;
      if (inRing(ring, lat, lng)) samples.push({ lat, lng });
    }
  }
  return samples;
}

// A zoom level of a drawn area is cut into at most this many upright strips, each
// a few tile ranges. Up to this many tiles across, a strip is one column and the
// tiles are exactly those the shape touches; a wider area takes in a few round its
// edge besides, rather than sending the app tens of thousands of ranges.
const MAX_STRIPS = 256;

/** The tiles at zoom `z` that a drawn outline touches, each in one range only. */
export function outlineRanges(template: TileTemplate, outline: OutlinePoint[], z: number): TileRange[] {
  const box = tileRange(template, outlineBounds(outline), z);
  if (!box) return [];
  const points = fillSides(outline).map(({ lat, lng }) => {
    const held = template.wraps ? Math.max(Math.min(lat, MERCATOR_LAT), -MERCATOR_LAT) : lat;
    const point = template.crs.latLngToPoint(L.latLng(held, lng), z);
    return { x: point.x / TILE_SIZE, y: point.y / TILE_SIZE };
  });

  const last = template.wraps ? 2 ** z - 1 : Infinity;
  const width = Math.ceil((box.maxX - box.minX + 1) / MAX_STRIPS);
  const count = Math.ceil((box.maxX - box.minX + 1) / width);
  // For each strip: the rows its sides pass through, and where they cross its middle.
  const rows: [number, number][][] = Array.from({ length: count }, () => []);
  const crossings: number[][] = Array.from({ length: count }, () => []);
  points.forEach((point, i) => {
    const next = points[(i + 1) % points.length];
    const [a, b] = point.x <= next.x ? [point, next] : [next, point];
    const yAt = (x: number) => (a.x === b.x ? a.y : a.y + ((b.y - a.y) * (x - a.x)) / (b.x - a.x));
    const first = Math.max(Math.floor((a.x - box.minX) / width), 0);
    const final = Math.min(Math.floor((b.x - box.minX) / width), count - 1);
    for (let strip = first; strip <= final; strip++) {
      const left = box.minX + strip * width;
      const from = a.x === b.x ? a.y : yAt(Math.max(a.x, left));
      const to = a.x === b.x ? b.y : yAt(Math.min(b.x, left + width));
      rows[strip].push([Math.floor(Math.min(from, to)), Math.floor(Math.max(from, to))]);
      const middle = left + width / 2;
      if (a.x <= middle !== b.x <= middle) crossings[strip].push(yAt(middle));
    }
  });

  const ranges: TileRange[] = [];
  // The ranges that reach the strip before, to carry on where the rows are the same.
  let open = new Map<string, TileRange>();
  for (let strip = 0; strip < count; strip++) {
    // Tiles no side passes through are wholly in or wholly out, so the strip's
    // middle settles those: in between each pair of crossings.
    const inside = crossings[strip].sort((a, b) => a - b);
    for (let i = 0; i + 1 < inside.length; i += 2) {
      rows[strip].push([Math.floor(inside[i]), Math.floor(inside[i + 1])]);
    }
    const runs: [number, number][] = [];
    for (const [from, to] of rows[strip].sort((a, b) => a[0] - b[0])) {
      const run = runs[runs.length - 1];
      if (run && from <= run[1] + 1) run[1] = Math.max(run[1], to);
      else runs.push([from, to]);
    }
    const minX = box.minX + strip * width;
    const maxX = Math.min(minX + width - 1, box.maxX);
    const reached = new Map<string, TileRange>();
    for (const [from, to] of runs) {
      const minY = Math.max(from, 0);
      const maxY = Math.min(to, last);
      if (minY > maxY) continue;
      const key = `${minY}-${maxY}`;
      let range = open.get(key);
      if (range) {
        range.maxX = maxX;
      } else {
        range = { z, minX, maxX, minY, maxY };
        ranges.push(range);
      }
      reached.set(key, range);
    }
    open = reached;
  }
  return ranges;
}

/**
 * The tile ranges covering the area at each zoom from `minZoom` to `maxZoom`: the
 * whole of the box, or only what the outline touches when there is one.
 */
export function tileRanges(
  template: TileTemplate,
  bounds: OfflineBounds,
  outline: OutlinePoint[] | null,
  minZoom: number,
  maxZoom: number,
): TileRange[] {
  const ranges: TileRange[] = [];
  for (let z = minZoom; z <= maxZoom; z++) {
    if (outline) {
      ranges.push(...outlineRanges(template, outline, z));
      continue;
    }
    const range = tileRange(template, bounds, z);
    if (range) ranges.push(range);
  }
  return ranges;
}

export function countRanges(ranges: TileRange[]): number {
  return ranges.reduce((sum, r) => sum + (r.maxX - r.minX + 1) * (r.maxY - r.minY + 1), 0);
}
