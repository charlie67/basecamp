import { getAccessToken } from '../auth/token.ts';
import { appConfig } from '../config.ts';
import { AreaTooLargeError, RateLimitedError, type SunsetMapArea } from './sunset.ts';

// A summit without its weather, for the map to show while that is fetched.
export interface SummitPeak {
  // The peak's OpenStreetMap node.
  id: number;
  // Null for the many small peaks OpenStreetMap has no name for.
  name: string | null;
  lat: number;
  lon: number;
  // Metres.
  elevation: number;
  // Whether the height is the terrain's there, OpenStreetMap having none.
  elevation_estimated: boolean;
}

// One summit and its weather at its own height, hour by hour, in step with
// SummitMap.times. Any value is null for an hour the model had nothing for.
export interface Summit extends SummitPeak {
  // °C, the second with the wind chill.
  temperature: (number | null)[];
  feels_like: (number | null)[];
  // km/h.
  wind_speed: (number | null)[];
  // Relative humidity at the summit, %. Near 100 the summit is in the cloud.
  humidity: (number | null)[];
  // mm over the hour, for the grid cell the summit is in.
  precipitation: (number | null)[];
  // Whether the summit is in the cloud.
  in_cloud: (boolean | null)[];
  // Metres: the base of the cloud the summit is in, or else of the nearest
  // above it. Null where there is none up to cloud_checked_to.
  cloud_base: (number | null)[];
  // Whether the cloud reaches as low as the forecast goes (the ground of its
  // grid cell), so the base is cloud_base or somewhere lower.
  cloud_base_lower: (boolean | null)[];
  // Metres: the top of cloud lying below the summit, as under an inversion.
  cloud_top_below: (number | null)[];
  // Metres: how high the cloud was looked for, a few hundred above the summit.
  cloud_checked_to: (number | null)[];
  // Whether the summit is taken to be in cloud for the rain falling on it rather
  // than the air at its height, so the cloud's heights are unknown.
  cloud_from_rain: (boolean | null)[];
  // Metres: the average height of the forecast's grid square. A summit far above
  // it is on a hill too small for the forecast to see. Null with no weather.
  model_ground: number | null;
}

export interface SummitMap {
  // The one weather model the summits are forecast with.
  model: string;
  // When the oldest weather behind them was fetched. Null with no summits.
  fetched_at: string | null;
  // The offset from UTC in the middle of the view, for its local times.
  utc_offset_seconds: number;
  // Unix seconds of each hour forecast, from the current one on.
  times: number[];
  // Whether fresh weather could not be had, so some of it is older weather from
  // the backend's cache instead, as old as fetched_at.
  stale: boolean;
  // How many summits in view are left out for want of any weather at all.
  unavailable: number;
  // Highest first.
  summits: Summit[];
}

/** Thrown when the peaks cannot be had from OpenStreetMap right now. */
export class PeaksUnavailableError extends Error {}

/**
 * The summits in an area without their weather: the same ones
 * fetchSummitWeather gives, sooner, so the map can show them while it waits.
 */
export async function fetchSummits(area: SunsetMapArea, signal?: AbortSignal): Promise<SummitPeak[]> {
  return getSummits<SummitPeak[]>('summits', area, signal);
}

/**
 * The summits in an area, each with the weather at its own height for the next
 * few days. Zoomed out, the backend shows the highest in each part of the view.
 */
export async function fetchSummitWeather(area: SunsetMapArea, signal?: AbortSignal): Promise<SummitMap> {
  return getSummits<SummitMap>('summits/weather', area, signal);
}

async function getSummits<T>(path: string, area: SunsetMapArea, signal?: AbortSignal): Promise<T> {
  const params = new URLSearchParams({
    south: String(area.south),
    west: String(area.west),
    north: String(area.north),
    east: String(area.east),
  });
  const token = getAccessToken();
  const response = await fetch(`${appConfig.apiBase}/${path}?${params}`, {
    headers: token ? { Authorization: `Bearer ${token}` } : {},
    signal,
  });
  if (response.status === 401) {
    throw new Error('Your session expired — reload the page to sign in again.');
  }
  if (response.status === 422) {
    throw new AreaTooLargeError('Zoom in to see the summits.');
  }
  if (response.status === 429) {
    throw new RateLimitedError('The weather provider is rate limiting. Trying again in a minute.');
  }
  if (response.status === 503) {
    throw new PeaksUnavailableError('OpenStreetMap is busy. Trying again in a minute.');
  }
  if (response.status === 502) {
    throw new Error('The summit weather is unavailable right now.');
  }
  if (!response.ok) {
    throw new Error(`Failed to load the summits (${response.status})`);
  }

  return response.json();
}

// An area whose peaks the backend fetches ahead of time, so its summits show
// without waiting on OpenStreetMap, and still show when it is down.
export interface SummitArea {
  id: number;
  name: string;
  south: number;
  west: number;
  north: number;
  east: number;
  created_at: string;
  // Half-degree tiles the area takes in, and how many of them have their peaks.
  tiles: number;
  tiles_fetched: number;
}

function authHeaders(): Record<string, string> {
  const token = getAccessToken();
  return token ? { Authorization: `Bearer ${token}` } : {};
}

async function failure(response: Response, what: string): Promise<Error> {
  if (response.status === 401) return new Error('Your session expired — reload the page to sign in again.');
  // The backend's own reason, where it gives one, says what to change.
  const body = await response.json().catch(() => null);
  const reason = body && typeof body.message === 'string' && body.message ? body.message : null;
  return new Error(reason ?? `Failed to ${what} (${response.status})`);
}

export async function fetchSummitAreas(signal?: AbortSignal): Promise<SummitArea[]> {
  const response = await fetch(`${appConfig.apiBase}/summits/areas`, { headers: authHeaders(), signal });
  if (!response.ok) throw await failure(response, 'load the saved areas');
  return response.json();
}

/** Saves an area and has the backend start fetching its peaks straight away. */
export async function addSummitArea(area: Omit<SummitArea, 'id' | 'created_at' | 'tiles' | 'tiles_fetched'>): Promise<SummitArea> {
  const response = await fetch(`${appConfig.apiBase}/summits/areas`, {
    method: 'POST',
    headers: { ...authHeaders(), 'Content-Type': 'application/json' },
    body: JSON.stringify(area),
  });
  if (response.status === 422) throw new Error('That area is too large to fetch ahead. Zoom in and try again.');
  if (!response.ok) throw await failure(response, 'save the area');
  return response.json();
}

/** Stops fetching an area ahead of time. The peaks already fetched are kept. */
export async function removeSummitArea(id: number): Promise<void> {
  const response = await fetch(`${appConfig.apiBase}/summits/areas/${id}`, { method: 'DELETE', headers: authHeaders() });
  if (!response.ok && response.status !== 404) throw await failure(response, 'remove the area');
}
