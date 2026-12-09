import type { Summit, SummitPeak } from '../api/summits.ts';

// How far above a summit the cloud base can be and still count as close: near
// enough that the top may be in and out of it, given how roughly a forecast
// places a base.
const NEAR_BASE_M = 150;
// mm over the hour. Less is the model's drizzle that nobody would notice.
const WET_MM = 0.2;
// At or below this, the summit's precipitation is taken to be snow.
const SNOW_BELOW_C = 1;

export type Cloud = 'clear' | 'near' | 'in';
export type Precipitation = 'dry' | 'rain' | 'snow';

export interface Conditions {
  // Null where the model had nothing for the hour.
  cloud: Cloud | null;
  // Metres, as the backend gives them: see Summit.
  cloudBase: number | null;
  cloudBaseLower: boolean;
  cloudTopBelow: number | null;
  cloudCheckedTo: number | null;
  cloudFromRain: boolean;
  precipitation: Precipitation | null;
  temperature: number | null;
  feelsLike: number | null;
  windMph: number | null;
  humidity: number | null;
  rainMm: number | null;
}

const KMH_TO_MPH = 0.621371;

export const CLOUD_LABEL: Record<Cloud, string> = {
  clear: 'Clear',
  near: 'Base just above',
  in: 'In cloud',
};

export const CLOUD_COLOR: Record<Cloud, string> = {
  clear: '#10b981',
  near: '#f59e0b',
  in: '#94a3b8',
};

const UNKNOWN_COLOR = '#475569';

/** A summit's weather in one hour, by its index in the map's times. */
export function conditionsAt(summit: Summit, hour: number): Conditions {
  const humidity = summit.humidity[hour] ?? null;
  const inCloud = summit.in_cloud[hour] ?? null;
  const cloudBase = summit.cloud_base[hour] ?? null;
  const temperature = summit.temperature[hour] ?? null;
  const rainMm = summit.precipitation[hour] ?? null;
  const wind = summit.wind_speed[hour] ?? null;

  let cloud: Cloud | null = null;
  if (inCloud !== null) {
    cloud = inCloud
      ? 'in'
      : cloudBase !== null && cloudBase - summit.elevation <= NEAR_BASE_M
        ? 'near'
        : 'clear';
  }
  let precipitation: Precipitation | null = null;
  if (rainMm !== null) {
    precipitation = rainMm < WET_MM ? 'dry' : temperature !== null && temperature <= SNOW_BELOW_C ? 'snow' : 'rain';
  }

  return {
    cloud,
    cloudBase,
    cloudBaseLower: summit.cloud_base_lower[hour] ?? false,
    cloudTopBelow: summit.cloud_top_below[hour] ?? null,
    cloudCheckedTo: summit.cloud_checked_to[hour] ?? null,
    cloudFromRain: summit.cloud_from_rain[hour] ?? false,
    precipitation,
    temperature,
    feelsLike: summit.feels_like[hour] ?? null,
    windMph: wind === null ? null : wind * KMH_TO_MPH,
    humidity,
    rainMm,
  };
}

/** Whether the summit is out of the cloud and dry, the thing the map is for finding. */
export function isClearAndDry(conditions: Conditions): boolean {
  return conditions.cloud === 'clear' && conditions.precipitation === 'dry';
}

export function summitName(summit: SummitPeak): string {
  return summit.name ?? 'Unnamed peak';
}

export function formatHeight(summit: SummitPeak): string {
  return `${summit.elevation_estimated ? '≈' : ''}${Math.round(summit.elevation).toLocaleString()} m`;
}

export function formatTemperature(value: number | null): string {
  return value === null ? '–' : `${Math.round(value)}°`;
}

/**
 * Cloud heights to the nearest 50m: the forecast places a base no more finely,
 * and a figure to the metre would claim it does.
 */
function formatCloudHeight(metres: number): string {
  return `${(Math.round(metres / 50) * 50).toLocaleString()} m`;
}

/**
 * Where the cloud is, in words: whether the summit is in it, above it or clear,
 * and the height of its base or tops. Short, for a row of the hourly table,
 * abbreviates the wording.
 */
export function describeCloud(summit: Summit, conditions: Conditions, short = false): string | null {
  const { cloud, cloudBase, cloudBaseLower, cloudTopBelow, cloudCheckedTo, cloudFromRain } = conditions;
  if (cloud === null) return null;
  // Called from the rain falling on it, which says nothing of where the cloud starts.
  if (cloud === 'in' && cloudFromRain) return short ? 'In (rain)' : 'In cloud, going by the rain';
  // Where the cloud reaches the ground of the forecast's grid cell, it can say
  // no more than that the base is there or lower.
  const base = (metres: number) =>
    `base ${cloudBaseLower ? (short ? '≤' : 'at or below ') : ''}${formatCloudHeight(metres)}`;
  if (cloud === 'in') {
    const label = short ? 'In' : 'In cloud';
    return cloudBase === null || cloudBase >= summit.elevation ? 'In cloud' : `${label}, ${base(cloudBase)}`;
  }
  if (cloud === 'near' && cloudBase !== null) {
    return `Base ${formatCloudHeight(cloudBase)}, just above`;
  }
  const parts: string[] = [];
  if (cloudTopBelow !== null) parts.push(`${short ? 'Above' : 'Above cloud'}, tops ${formatCloudHeight(cloudTopBelow)}`);
  if (cloudBase !== null) parts.push(base(cloudBase));
  else if (!short && cloudCheckedTo !== null && cloudCheckedTo > summit.elevation) {
    parts.push(`none below ${formatCloudHeight(cloudCheckedTo)}`);
  }
  if (cloudTopBelow === null) parts.unshift('Clear');
  return parts.join(', ');
}

export function formatWind(mph: number | null): string {
  return mph === null ? '–' : `${Math.round(mph)} mph`;
}

const DROP_SVG =
  '<svg viewBox="0 0 24 24" width="12" height="12" fill="#38bdf8" aria-hidden="true"><path d="M12 2.5S5 10.2 5 14.5a7 7 0 0 0 14 0C19 10.2 12 2.5 12 2.5z"/></svg>';
const SNOW_SVG =
  '<svg viewBox="0 0 24 24" width="12" height="12" fill="none" stroke="#e0f2fe" stroke-width="2.5" stroke-linecap="round" aria-hidden="true"><path d="M12 2v20M3.3 7l17.4 10M3.3 17 20.7 7"/></svg>';

/**
 * The marker for a summit on the map, as HTML so the 2D and the 3D map can both
 * draw it: a dot on the summit itself, and just above it, so the map's own name
 * and height for the peak stay readable, its temperature in a pill edged in the
 * colour of its cloud, with a drop or a flake when it is raining or snowing.
 * It is laid out around the point, so the map places a zero-sized box there and
 * this overflows it.
 */
export function markerHtml(conditions: Conditions, options: { selected: boolean; dimmed: boolean }): string {
  const color = conditions.cloud ? CLOUD_COLOR[conditions.cloud] : UNKNOWN_COLOR;
  const icon =
    conditions.precipitation === 'rain' ? DROP_SVG : conditions.precipitation === 'snow' ? SNOW_SVG : '';
  const ring = options.selected ? 'box-shadow:0 0 0 2px #f8fafc;' : '';
  return (
    `<div style="position:absolute;left:0;top:0;opacity:${options.dimmed ? 0.35 : 1};cursor:pointer;">` +
    `<div style="position:absolute;left:-4px;top:-4px;width:8px;height:8px;border-radius:9999px;` +
    `background:${color};border:1.5px solid #0f172a;box-sizing:border-box;"></div>` +
    `<div style="position:absolute;left:0;bottom:7px;transform:translateX(-50%);` +
    `display:flex;align-items:center;gap:3px;white-space:nowrap;padding:2px 6px 2px 4px;` +
    `border-radius:9999px;background:rgba(15,23,42,0.88);border:2px solid ${color};${ring}` +
    `font:600 12px/16px ui-sans-serif,system-ui,sans-serif;color:#f1f5f9;">` +
    `<svg viewBox="0 0 12 10" width="12" height="10" aria-hidden="true"><path d="M6 0 12 10H0z" fill="${color}"/></svg>` +
    `<span>${formatTemperature(conditions.temperature)}</span>${icon}` +
    `</div></div>`
  );
}

const SPINNER_SVG =
  '<svg class="animate-spin" viewBox="0 0 24 24" width="12" height="12" fill="none" aria-hidden="true">' +
  '<circle cx="12" cy="12" r="9" stroke="#64748b" stroke-width="3"/>' +
  '<path d="M21 12a9 9 0 0 0-9-9" stroke="#e2e8f0" stroke-width="3" stroke-linecap="round"/></svg>';

/**
 * The marker for a summit whose weather is not in: laid out as markerHtml's, so
 * it fills in where it stands, with a spinner while the weather is on its way
 * and a dash where there is none to be had.
 */
export function pendingMarkerHtml(state: 'loading' | 'none', options: { selected: boolean }): string {
  const ring = options.selected ? 'box-shadow:0 0 0 2px #f8fafc;' : '';
  const inner = state === 'loading' ? SPINNER_SVG : '<span style="color:#94a3b8;">–</span>';
  return (
    `<div style="position:absolute;left:0;top:0;cursor:pointer;">` +
    `<div style="position:absolute;left:-4px;top:-4px;width:8px;height:8px;border-radius:9999px;` +
    `background:${UNKNOWN_COLOR};border:1.5px solid #0f172a;box-sizing:border-box;"></div>` +
    `<div style="position:absolute;left:0;bottom:7px;transform:translateX(-50%);` +
    `display:flex;align-items:center;gap:3px;white-space:nowrap;padding:2px 6px 2px 4px;min-height:20px;box-sizing:border-box;` +
    `border-radius:9999px;background:rgba(15,23,42,0.88);border:2px solid ${UNKNOWN_COLOR};${ring}` +
    `font:600 12px/16px ui-sans-serif,system-ui,sans-serif;color:#f1f5f9;">` +
    `<svg viewBox="0 0 12 10" width="12" height="10" aria-hidden="true"><path d="M6 0 12 10H0z" fill="${UNKNOWN_COLOR}"/></svg>` +
    `${inner}</div></div>`
  );
}

// How far above the forecast's own ground a summit can stand before the forecast
// is too coarse to see its hill. Below that the difference is the lie of the land.
const COARSE_TERRAIN_M = 500;

/**
 * A warning for a summit on a hill the forecast is too coarse to see: there is
 * no such hill in the model to push air up into cloud, so the forecast says too
 * little of the cloud on it. Null where the forecast sees it well enough.
 */
export function coarseTerrainNote(summit: Summit): string | null {
  if (summit.model_ground === null || summit.elevation - summit.model_ground <= COARSE_TERRAIN_M) return null;
  return (
    `The forecast's ground here averages ${(Math.round(summit.model_ground / 10) * 10).toLocaleString()} m, ` +
    `${(Math.round((summit.elevation - summit.model_ground) / 10) * 10).toLocaleString()} m below the summit, ` +
    'so it is too coarse to see this hill and likely understates the cloud on it.'
  );
}

/** What a summit's marker says on hover, and to a screen reader. */
export function markerTitle(summit: Summit, conditions: Conditions): string {
  const parts = [`${summitName(summit)}, ${formatHeight(summit)}`];
  const cloud = describeCloud(summit, conditions);
  if (cloud) parts.push(cloud);
  if (conditions.precipitation === 'rain') parts.push('Rain');
  if (conditions.precipitation === 'snow') parts.push('Snow');
  if (conditions.temperature !== null) parts.push(`${formatTemperature(conditions.temperature)}C`);
  return parts.join(' · ');
}

// Shifted by the place's own offset and read back as UTC, as the sunset pages
// do, so the times are the ones its clocks will show.
function local(time: number, utcOffsetSeconds: number): Date {
  return new Date((time + utcOffsetSeconds) * 1000);
}

/** The local day an hour falls on, yyyy-mm-dd. */
export function localDay(time: number, utcOffsetSeconds: number): string {
  return local(time, utcOffsetSeconds).toISOString().slice(0, 10);
}

export function formatHour(time: number, utcOffsetSeconds: number): string {
  return local(time, utcOffsetSeconds).toLocaleTimeString(undefined, {
    hour: '2-digit',
    minute: '2-digit',
    timeZone: 'UTC',
  });
}

export function formatDayName(day: string, index: number, short = false): string {
  if (index === 0) return 'Today';
  if (index === 1 && !short) return 'Tomorrow';
  return new Date(`${day}T00:00:00Z`).toLocaleDateString(undefined, {
    weekday: short ? 'short' : 'long',
    timeZone: 'UTC',
  });
}

/** The days the hours fall on, in order, each with the indices of its hours. */
export function groupByDay(times: number[], utcOffsetSeconds: number): { day: string; hours: number[] }[] {
  const days: { day: string; hours: number[] }[] = [];
  times.forEach((time, index) => {
    const day = localDay(time, utcOffsetSeconds);
    const last = days[days.length - 1];
    if (last && last.day === day) last.hours.push(index);
    else days.push({ day, hours: [index] });
  });
  return days;
}
