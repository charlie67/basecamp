import { postNative } from './native.ts';

// Map areas downloaded to the phone, in the iOS app. The app keeps the tiles and
// serves them in place of the server's when the map asks for them, so a
// downloaded area draws with no signal. The page only works out which tiles an
// area takes (it knows the map's grids); the app downloads them, and lists and
// deletes them in its Settings. See OfflineMapStore.swift in basecamp-sync.

export interface OfflineBounds {
  south: number;
  west: number;
  north: number;
  east: number;
}

/** The tiles x minX…maxX, y minY…maxY at zoom z, all included. */
export interface TileRange {
  z: number;
  minX: number;
  maxX: number;
  minY: number;
  maxY: number;
}

/** Tiles from one tile source: `path` is the address under /api/tiles/, with {z}, {x} and {y}. */
export interface TileGroup {
  path: string;
  ranges: TileRange[];
}

export interface OfflineLayerRequest {
  // The layer's name, as the layer picker shows it.
  name: string;
  groups: TileGroup[];
  tileCount: number;
  estimatedBytes: number;
}

/** Hands an area to the app to download. Resolves once it has started. */
export function downloadArea(area: { name: string; bounds: OfflineBounds; layers: OfflineLayerRequest[] }): Promise<string> {
  return postNative<string>({ type: 'offline.download', ...area });
}

/** Tells the app the area page is done with, downloading or not. */
export function closeAreaPage(): void {
  void postNative({ type: 'offline.close' }).catch(() => undefined);
}
