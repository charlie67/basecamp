import L from 'leaflet';
import type { OfflineBounds, TileRange } from '../offline.ts';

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

/** The tile ranges covering the area at each zoom from `minZoom` to `maxZoom`. */
export function tileRanges(template: TileTemplate, bounds: OfflineBounds, minZoom: number, maxZoom: number): TileRange[] {
  const ranges: TileRange[] = [];
  for (let z = minZoom; z <= maxZoom; z++) {
    const range = tileRange(template, bounds, z);
    if (range) ranges.push(range);
  }
  return ranges;
}

export function countRanges(ranges: TileRange[]): number {
  return ranges.reduce((sum, r) => sum + (r.maxX - r.minX + 1) * (r.maxY - r.minY + 1), 0);
}
