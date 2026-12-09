import {useCallback, useEffect, useMemo, useState, type ReactNode} from 'react';
import {MapView, TOOLBAR_BUTTON, type MapFocus, type MapMarker} from './MapPage.tsx';
import BottomSheet from '../components/BottomSheet.tsx';
import SummitAreas from '../components/SummitAreas.tsx';
import {ChevronLeftIcon, ChevronRightIcon, CloseIcon, MountainIcon, SpinnerIcon} from '../components/icons.tsx';
import {useIsMobile} from '../lib/useIsMobile.ts';
import {useWorkoutStore} from '../store/workoutStore.ts';
import {AreaTooLargeError} from '../api/sunset.ts';
import type {MapBounds} from '../api/workouts.ts';
import {fetchSummits, fetchSummitWeather, type Summit, type SummitArea, type SummitMap, type SummitPeak} from '../api/summits.ts';
import {
    CLOUD_COLOR,
    CLOUD_LABEL,
    coarseTerrainNote,
    conditionsAt,
    describeCloud,
    formatDayName,
    formatHeight,
    formatHour,
    formatTemperature,
    formatWind,
    groupByDay,
    isClearAndDry,
    localDay,
    markerHtml,
    markerTitle,
    pendingMarkerHtml,
    summitName,
    type Cloud,
    type Conditions,
} from '../lib/summitWeather.ts';

const LAYER_STORAGE_KEY = 'summit-weather-layer';
const CLEAR_ONLY_STORAGE_KEY = 'summit-weather-clear-only';
// How long after a failure the summits are asked for again. Both Open-Meteo's
// and Overpass's limits pass within a minute or so.
const RETRY_MS = 60_000;

type Status =
    | {state: 'idle'}
    | {state: 'loading'}
    | {state: 'error'; message: string}
    // More ground in view than the backend will fetch peaks for at once.
    | {state: 'too-wide'; message: string};

const MODEL_NAMES: Record<string, string> = {
    ukmo_seamless: 'Met Office',
};

/**
 * The hour on show: the one picked, while the forecast still has it, otherwise
 * the first, which is the current hour.
 */
function hourIndex(map: SummitMap | null, picked: number | null): number {
    if (!map || map.times.length === 0) return 0;
    if (picked === null) return 0;
    const index = map.times.indexOf(picked);
    if (index >= 0) return index;
    // Gone off the front as time moved on, or the new answer starts later.
    return picked < map.times[0] ? 0 : map.times.length - 1;
}

/** The colours on the map and the marks beside them. */
function Key() {
    const clouds: Cloud[] = ['clear', 'near', 'in'];
    return (
        <div className="flex flex-wrap gap-x-3 gap-y-1 text-xs text-slate-300">
            {clouds.map((cloud) => (
                <span key={cloud} className="flex items-center gap-1.5">
                    <span className="h-2.5 w-2.5 rounded-full" style={{background: CLOUD_COLOR[cloud]}}/>
                    {CLOUD_LABEL[cloud]}
                </span>
            ))}
            <span className="flex items-center gap-1.5">
                <span className="text-sky-400">●</span>Rain
            </span>
            <span className="flex items-center gap-1.5">
                <span className="text-sky-100">✱</span>Snow
            </span>
        </div>
    );
}

/** The days the forecast covers and the hour within the one picked. */
function TimeControls({map, hour, onHour}: {map: SummitMap; hour: number; onHour: (time: number) => void}) {
    const days = groupByDay(map.times, map.utc_offset_seconds);
    const dayIndex = days.findIndex((day) => day.hours.includes(hour));
    const day = days[dayIndex];
    const time = map.times[hour];

    return (
        <div>
            <div className="flex gap-1">
                {days.map((each, index) => (
                    <button
                        key={each.day}
                        type="button"
                        aria-pressed={index === dayIndex}
                        // The same time of day there, or today's first hour (now) where
                        // today has already passed it.
                        onClick={() => {
                            const clock = formatHour(time, map.utc_offset_seconds);
                            const same = each.hours.find((h) => formatHour(map.times[h], map.utc_offset_seconds) === clock);
                            onHour(map.times[same ?? each.hours[0]]);
                        }}
                        className={`min-h-9 flex-1 rounded px-1 py-1 text-xs ${
                            index === dayIndex ? 'bg-slate-700 text-slate-100' : 'text-slate-300 hover:bg-slate-800 hover:text-slate-100'
                        }`}
                    >
                        {formatDayName(each.day, index, days.length > 3)}
                    </button>
                ))}
            </div>
            {day && (
                <div className="mt-2 flex items-center gap-2">
                    <input
                        type="range"
                        aria-label="Hour"
                        min={0}
                        max={day.hours.length - 1}
                        value={day.hours.indexOf(hour)}
                        onChange={(event) => onHour(map.times[day.hours[Number(event.target.value)]])}
                        className="min-w-0 flex-1 accent-emerald-500"
                    />
                    <span className="w-12 flex-none text-right text-sm font-semibold tabular-nums text-slate-100">
                        {formatHour(time, map.utc_offset_seconds)}
                    </span>
                </div>
            )}
        </div>
    );
}

/** How the summits are doing, or how many of those in view are clear and dry. */
function statusNote(map: SummitMap | null, status: Status, clearCount: number, summitsShown: boolean): string | null {
    if (status.state === 'error' || status.state === 'too-wide') return status.message;
    // The summits can be in, and on the map, ahead of their weather.
    if (!map) return status.state === 'loading' ? (summitsShown ? 'Loading the weather…' : 'Loading summits…') : null;
    if (map.summits.length === 0) return 'No summits in view.';
    const updating = status.state === 'loading' ? ' · updating…' : '';
    return `${clearCount} of ${map.summits.length} summits clear and dry${updating}`;
}

function modelNote(map: SummitMap): string {
    return `${MODEL_NAMES[map.model] ?? map.model} forecast, at each summit's own height`;
}

/**
 * Said when the backend could not get fresh weather and showed what it had, or
 * had nothing at all for some summits. Null when all is well.
 */
function staleNote(map: SummitMap): string | null {
    const parts: string[] = [];
    if (map.stale && map.fetched_at) {
        const offset = map.utc_offset_seconds;
        const fetched = Date.parse(map.fetched_at) / 1000;
        const day = localDay(fetched, offset);
        // The weekday only when it was not fetched today; index 2 names it rather than "Tomorrow".
        const when = `${day === localDay(Date.now() / 1000, offset) ? '' : `${formatDayName(day, 2, true)} `}${formatHour(fetched, offset)}`;
        parts.push(`Couldn't refresh the forecast; showing the one from ${when}`);
    }
    if (map.unavailable > 0) {
        parts.push(`${map.unavailable} ${map.unavailable === 1 ? 'summit has' : 'summits have'} no weather right now`);
    }
    return parts.length > 0 ? `${parts.join('. ')}.` : null;
}

const NOTE_COLOR: Record<Status['state'], string> = {
    idle: '',
    loading: '',
    error: 'text-red-400',
    'too-wide': 'text-amber-400',
};

/** The desktop's floating card: the switch, the time, the key and the filter. */
function Legend({enabled, onToggle, map, hour, onHour, status, clearOnly, onClearOnly, clearCount, summitsShown, onAreas}: {
    enabled: boolean;
    onToggle: () => void;
    map: SummitMap | null;
    hour: number;
    onHour: (time: number) => void;
    status: Status;
    clearOnly: boolean;
    onClearOnly: () => void;
    clearCount: number;
    summitsShown: boolean;
    onAreas: () => void;
}) {
    const note = statusNote(map, status, clearCount, summitsShown);
    return (
        <div className="pointer-events-auto w-72 max-w-full flex-none rounded-lg border border-slate-700 bg-slate-900/90 p-3 text-sm text-slate-300 shadow-lg backdrop-blur">
            <label className="flex cursor-pointer items-center justify-between gap-2">
                <span className="font-medium text-slate-100">Summit weather</span>
                <input type="checkbox" checked={enabled} onChange={onToggle} className="h-4 w-4 accent-emerald-500"/>
            </label>
            {enabled && (
                <>
                    {map && map.times.length > 0 && (
                        <div className="mt-2">
                            <TimeControls map={map} hour={hour} onHour={onHour}/>
                        </div>
                    )}
                    <div className="mt-3">
                        <Key/>
                    </div>
                    <label className="mt-3 flex cursor-pointer items-center gap-2 text-xs text-slate-300">
                        <input type="checkbox" checked={clearOnly} onChange={onClearOnly} className="h-4 w-4 accent-emerald-500"/>
                        Fade summits in cloud or rain
                    </label>
                    {note && <p className={`mt-2 text-xs ${NOTE_COLOR[status.state] || 'text-slate-300'}`}>{note}</p>}
                    {map && staleNote(map) && <p className="mt-1 text-xs text-amber-400">{staleNote(map)}</p>}
                    {map && map.summits.length > 0 && <p className="mt-1 text-xs text-slate-500">{modelNote(map)}</p>}
                </>
            )}
            <div className="mt-2 flex items-center justify-between gap-2 border-t border-slate-700 pt-2 text-xs text-slate-400">
                <span>Click a summit for its forecast</span>
                <button type="button" onClick={onAreas} className="flex-none rounded px-1.5 py-0.5 text-emerald-400 hover:bg-slate-800 hover:text-emerald-300">
                    Saved areas
                </button>
            </div>
        </div>
    );
}

/** The saved areas, in the desktop's left-hand column. */
function AreasPanel({bounds, onSelect, onClose}: {
    bounds: MapBounds | null;
    onSelect: (area: SummitArea) => void;
    onClose: () => void;
}) {
    return (
        <div className="pointer-events-auto min-h-0 w-[26rem] max-w-full overflow-y-auto rounded-lg border border-slate-700 bg-slate-900/90 p-4 shadow-lg backdrop-blur">
            <div className="flex items-start justify-between gap-2">
                <h2 className="text-base font-semibold text-slate-100">Saved areas</h2>
                <button type="button" onClick={onClose} aria-label="Close" className="-mr-1 -mt-1 rounded p-1 text-slate-400 hover:text-slate-100">
                    <CloseIcon className="h-4 w-4"/>
                </button>
            </div>
            <div className="mt-2">
                <SummitAreas bounds={bounds} onSelect={onSelect}/>
            </div>
        </div>
    );
}

// How far in from its edges a saved area is fitted, as a fraction of it. It was
// saved as a whole view, so fitted exactly it can fall a hair short of fitting
// at the zoom it was saved at, and the map would zoom out a level to make room.
const AREA_INSET = 0.02;

/** Where to put the map to show a saved area: just as it was when it was saved. */
function areaFocus(area: SummitArea): MapFocus {
    const latInset = (area.north - area.south) * AREA_INSET;
    const lonInset = (area.east - area.west) * AREA_INSET;
    return {
        south: area.south + latInset,
        west: area.west + lonInset,
        north: area.north - latInset,
        east: area.east - lonInset,
        padding: 0,
    };
}

function Reading({label, value}: {label: string; value: string}) {
    return (
        <div>
            <div className="text-xs text-slate-400">{label}</div>
            <div className="text-base font-semibold text-slate-100">{value}</div>
        </div>
    );
}

/**
 * The cloud as a coloured dot and words. In a table row it is abbreviated and
 * leaves the rain to its own column.
 */
function CloudBadge({summit, conditions, short = false}: {summit: Summit; conditions: Conditions; short?: boolean}) {
    if (!conditions.cloud) return <span className="text-slate-500">–</span>;
    return (
        <span className="flex items-center gap-1.5 whitespace-nowrap">
            <span className="h-2 w-2 flex-none rounded-full" style={{background: CLOUD_COLOR[conditions.cloud]}}/>
            {describeCloud(summit, conditions, short)}
            {!short && conditions.precipitation === 'rain' && <span className="text-sky-400">· Rain</span>}
            {!short && conditions.precipitation === 'snow' && <span className="text-sky-100">· Snow</span>}
        </span>
    );
}

/** One summit's weather: the hour on show, then the rest of that day hour by hour. */
function SummitDetail({summit, map, hour, onHour}: {
    summit: Summit;
    map: SummitMap;
    hour: number;
    onHour: (time: number) => void;
}) {
    const now = conditionsAt(summit, hour);
    const day = groupByDay(map.times, map.utc_offset_seconds).find((each) => each.hours.includes(hour));
    const coarse = coarseTerrainNote(summit);

    return (
        <div className="text-sm text-slate-300">
            <p className="text-xs text-slate-400">
                {formatHeight(summit)}
                {summit.elevation_estimated && ' (from terrain data)'}
                {' · '}
                {formatHour(map.times[hour], map.utc_offset_seconds)}
            </p>
            <div className="mt-2">
                <CloudBadge summit={summit} conditions={now}/>
            </div>
            {coarse && <p className="mt-2 rounded bg-amber-950/60 px-2 py-1.5 text-xs text-amber-300">{coarse}</p>}
            <div className="mt-3 grid grid-cols-4 gap-2">
                <Reading label="Temp" value={formatTemperature(now.temperature)}/>
                <Reading label="Feels like" value={formatTemperature(now.feelsLike)}/>
                <Reading label="Wind" value={formatWind(now.windMph)}/>
                <Reading label="Rain" value={now.rainMm === null ? '–' : `${now.rainMm.toFixed(1)} mm`}/>
            </div>

            {day && (
                <table className="mt-4 w-full text-left text-xs tabular-nums">
                    <thead className="text-slate-400">
                        <tr>
                            <th className="py-1 font-normal">Time</th>
                            <th className="py-1 font-normal">Cloud</th>
                            <th className="py-1 text-right font-normal">Temp</th>
                            <th className="py-1 text-right font-normal">Feels</th>
                            <th className="py-1 text-right font-normal">Wind mph</th>
                            <th className="py-1 text-right font-normal">Rain mm</th>
                        </tr>
                    </thead>
                    <tbody>
                        {day.hours.map((index) => {
                            const each = conditionsAt(summit, index);
                            return (
                                <tr
                                    key={index}
                                    onClick={() => onHour(map.times[index])}
                                    aria-selected={index === hour}
                                    className={`cursor-pointer ${index === hour ? 'bg-slate-700/70 text-slate-100' : 'hover:bg-slate-800'}`}
                                >
                                    <td className="py-1 pl-1">{formatHour(map.times[index], map.utc_offset_seconds)}</td>
                                    <td className="py-1 pr-2"><CloudBadge summit={summit} conditions={each} short/></td>
                                    <td className="py-1 text-right">{formatTemperature(each.temperature)}</td>
                                    <td className="py-1 text-right">{formatTemperature(each.feelsLike)}</td>
                                    <td className="py-1 text-right">{each.windMph === null ? '–' : Math.round(each.windMph)}</td>
                                    <td className={`py-1 pr-1 text-right ${
                                        each.precipitation === 'snow' ? 'text-sky-100' : each.precipitation === 'rain' ? 'text-sky-400' : ''
                                    }`}>
                                        {each.rainMm === null ? '–' : each.rainMm.toFixed(1)}
                                    </td>
                                </tr>
                            );
                        })}
                    </tbody>
                </table>
            )}
            <p className="mt-3 text-xs text-slate-500">
                Cloud heights are where the forecast has the air saturated, to the nearest 50 m and no closer
                than it can place them; rain is for the ground around the summit.
            </p>
        </div>
    );
}

/** A summit whose weather is not in: its height, and why there is nothing more. */
function PendingDetail({summit, loading}: {summit: SummitPeak; loading: boolean}) {
    return (
        <div className="text-sm text-slate-300">
            <p className="text-xs text-slate-400">
                {formatHeight(summit)}
                {summit.elevation_estimated && ' (from terrain data)'}
            </p>
            <p className="mt-3 flex items-center gap-2 text-slate-400">
                {loading && <SpinnerIcon className="h-4 w-4 animate-spin"/>}
                {loading ? 'Loading the weather…' : 'No weather for this summit right now. It will be tried again shortly.'}
            </p>
        </div>
    );
}

function SummitPanel({summit, children, onClose}: {
    summit: SummitPeak;
    children: ReactNode;
    onClose: () => void;
}) {
    return (
        <div className="pointer-events-auto min-h-0 w-[26rem] max-w-full overflow-y-auto rounded-lg border border-slate-700 bg-slate-900/90 p-4 shadow-lg backdrop-blur">
            <div className="flex items-start justify-between gap-2">
                <h2 className="text-base font-semibold text-slate-100">{summitName(summit)}</h2>
                <button type="button" onClick={onClose} aria-label="Close" className="-mr-1 -mt-1 rounded p-1 text-slate-400 hover:text-slate-100">
                    <CloseIcon className="h-4 w-4"/>
                </button>
            </div>
            {children}
        </div>
    );
}

/** The phone's toolbar: an hour back, the time (opening the rest), an hour on, and the switch. */
function MobileControls({enabled, onToggle, map, hour, onHour, status, onOpen}: {
    enabled: boolean;
    onToggle: () => void;
    map: SummitMap | null;
    hour: number;
    onHour: (time: number) => void;
    status: Status;
    onOpen: () => void;
}) {
    const ready = enabled && map && map.times.length > 0;
    const days = ready ? groupByDay(map.times, map.utc_offset_seconds) : [];
    const dayIndex = days.findIndex((day) => day.hours.includes(hour));

    return (
        <>
            <div className="flex min-w-0 flex-1 items-center gap-0.5">
                {!enabled ? (
                    <span className="px-3 text-sm text-slate-400">Summits off</span>
                ) : ready ? (
                    <>
                        <button
                            type="button"
                            aria-label="An hour earlier"
                            disabled={hour <= 0}
                            onClick={() => onHour(map.times[hour - 1])}
                            className={TOOLBAR_BUTTON}
                        >
                            <ChevronLeftIcon className="h-5 w-5"/>
                        </button>
                        <button
                            type="button"
                            aria-haspopup="dialog"
                            onClick={onOpen}
                            className="h-12 min-w-0 flex-1 truncate rounded-full bg-slate-800 px-3 text-sm font-semibold text-slate-100 active:bg-slate-700"
                        >
                            {formatDayName(days[dayIndex].day, dayIndex, true)} {formatHour(map.times[hour], map.utc_offset_seconds)}
                        </button>
                        <button
                            type="button"
                            aria-label="An hour later"
                            disabled={hour >= map.times.length - 1}
                            onClick={() => onHour(map.times[hour + 1])}
                            className={TOOLBAR_BUTTON}
                        >
                            <ChevronRightIcon className="h-5 w-5"/>
                        </button>
                    </>
                ) : status.state === 'loading' ? (
                    <span className="flex items-center gap-2 px-3 text-sm text-slate-400">
                        <SpinnerIcon className="h-4 w-4 animate-spin"/>
                        Loading…
                    </span>
                ) : (
                    // Zoomed out too far for the summits, which is just when an area
                    // is likeliest to be saved.
                    <button
                        type="button"
                        aria-haspopup="dialog"
                        onClick={onOpen}
                        className="h-12 min-w-0 flex-1 truncate rounded-full bg-slate-800 px-3 text-sm font-semibold text-slate-100 active:bg-slate-700"
                    >
                        Saved areas
                    </button>
                )}
            </div>
            <button
                type="button"
                role="switch"
                aria-checked={enabled}
                aria-label="Show summit weather on the map"
                onClick={onToggle}
                className={`${TOOLBAR_BUTTON} ${enabled ? 'bg-emerald-900 text-emerald-300' : ''}`}
            >
                <MountainIcon className="h-[22px] w-[22px]"/>
            </button>
        </>
    );
}

/**
 * The map with every summit in view marked with its weather at its own height:
 * whether it is in the cloud, raining or snowing, and how cold it is, for any
 * hour of the next few days. Moving the map brings in the summits there.
 */
export default function WeatherPage() {
    const mobile = useIsMobile();
    const [enabled, setEnabled] = useState(() => localStorage.getItem(LAYER_STORAGE_KEY) !== 'false');
    const [clearOnly, setClearOnly] = useState(() => localStorage.getItem(CLEAR_ONLY_STORAGE_KEY) === 'true');
    // The weather, and the summits to show: the latest list either request has
    // brought, the summits alone arriving first so they can be shown while the
    // weather is fetched.
    const [map, setMap] = useState<SummitMap | null>(null);
    const [summits, setSummits] = useState<SummitPeak[] | null>(null);
    const [status, setStatus] = useState<Status>({state: 'idle'});
    // Unix seconds of the hour picked, held as a time rather than a position so
    // it stays put when a new answer starts an hour later. Null for the current hour.
    const [pickedTime, setPickedTime] = useState<number | null>(null);
    const [selectedId, setSelectedId] = useState<number | null>(null);
    const [sheet, setSheet] = useState<'time' | 'areas' | null>(null);
    // The desktop's saved areas panel, which shares the left-hand column with a summit's forecast.
    const [areasOpen, setAreasOpen] = useState(false);
    // A saved area to take the map to, replaced on every click so that clicking
    // the same one again after moving away goes back there.
    const [focus, setFocus] = useState<MapFocus | null>(null);
    const showArea = useCallback((area: SummitArea) => setFocus(areaFocus(area)), []);
    // Bumped to ask again a while after a request has failed.
    const [retry, setRetry] = useState(0);
    // What the map shows, as every map page publishes it for the workout search.
    const bounds = useWorkoutStore((state) => state.bounds);

    // The summits alone, which come back sooner than their weather. Its failures
    // are the weather's too, which reports them.
    useEffect(() => {
        if (!enabled || !bounds) return;
        if (!(bounds.min_lat < bounds.max_lat) || !(bounds.min_lon < bounds.max_lon)) return;

        const controller = new AbortController();
        fetchSummits({south: bounds.min_lat, west: bounds.min_lon, north: bounds.max_lat, east: bounds.max_lon}, controller.signal)
            .then(setSummits)
            .catch(() => undefined);
        return () => controller.abort();
    }, [enabled, bounds, retry]);

    // Asked for again on every move. The summits already on the map stay until
    // the new ones land, and the backend answers from its cache where views overlap.
    useEffect(() => {
        if (!enabled || !bounds) return;
        if (!(bounds.min_lat < bounds.max_lat) || !(bounds.min_lon < bounds.max_lon)) return;

        const controller = new AbortController();
        let retryTimer: number | undefined;
        setStatus({state: 'loading'});
        fetchSummitWeather(
            {south: bounds.min_lat, west: bounds.min_lon, north: bounds.max_lat, east: bounds.max_lon},
            controller.signal,
        )
            .then((next) => {
                setMap(next);
                setSummits(next.summits);
                setStatus({state: 'idle'});
            })
            .catch((error: unknown) => {
                // Aborted by a newer move, whose own request will report instead.
                if (controller.signal.aborted) return;
                if (error instanceof AreaTooLargeError) {
                    // Summits from a fraction of what is in view would only mislead.
                    setMap(null);
                    setSummits(null);
                    setStatus({state: 'too-wide', message: error.message});
                    return;
                }
                setStatus({state: 'error', message: error instanceof Error ? error.message : 'Summit weather failed'});
                retryTimer = window.setTimeout(() => setRetry((count) => count + 1), RETRY_MS);
            });
        return () => {
            window.clearTimeout(retryTimer);
            controller.abort();
        };
    }, [enabled, bounds, retry]);

    const toggle = () => {
        localStorage.setItem(LAYER_STORAGE_KEY, String(!enabled));
        setEnabled(!enabled);
    };
    const toggleClearOnly = () => {
        localStorage.setItem(CLEAR_ONLY_STORAGE_KEY, String(!clearOnly));
        setClearOnly(!clearOnly);
    };

    const hour = hourIndex(map, pickedTime);
    const shownMap = enabled ? map : null;
    const shownSummits = enabled ? summits : null;
    const loadingWeather = status.state === 'loading';
    // Each summit's weather, from the latest that came in. A summit new to the
    // view, or one with no weather to be had, has none.
    const weatherById = useMemo(() => {
        const byId = new Map<number, Summit>();
        if (shownMap && shownMap.times.length > 0) {
            shownMap.summits.filter((summit) => summit.temperature.length > 0).forEach((summit) => byId.set(summit.id, summit));
        }
        return byId;
    }, [shownMap]);
    const selected = shownSummits?.find((summit) => summit.id === selectedId) ?? null;
    const selectedWeather = selected ? weatherById.get(selected.id) ?? null : null;

    // Memoised, as the maps redraw their markers whenever they are handed new ones.
    const markers = useMemo<MapMarker[]>(() => {
        if (!shownSummits) return [];
        return shownSummits.map((summit) => {
            const weather = weatherById.get(summit.id);
            const marker = {id: String(summit.id), lat: summit.lat, lng: summit.lon};
            if (!weather) {
                return {
                    ...marker,
                    html: pendingMarkerHtml(loadingWeather ? 'loading' : 'none', {selected: summit.id === selectedId}),
                    title: `${summitName(summit)}, ${formatHeight(summit)} · ${loadingWeather ? 'Loading the weather' : 'No weather right now'}`,
                };
            }
            const conditions = conditionsAt(weather, hour);
            return {
                ...marker,
                html: markerHtml(conditions, {
                    selected: summit.id === selectedId,
                    dimmed: clearOnly && !isClearAndDry(conditions),
                }),
                title: markerTitle(weather, conditions),
            };
        });
    }, [shownSummits, weatherById, loadingWeather, hour, selectedId, clearOnly]);

    const onMarker = useCallback((id: string) => {
        setAreasOpen(false);
        setSelectedId(Number(id));
    }, []);
    const clearCount = [...weatherById.values()].filter((summit) => isClearAndDry(conditionsAt(summit, hour))).length;
    // What a summit's panel shows: its forecast, or why there is none yet.
    const selectedBody = selected && (selectedWeather && shownMap
        ? <SummitDetail summit={selectedWeather} map={shownMap} hour={hour} onHour={setPickedTime}/>
        : <PendingDetail summit={selected} loading={loadingWeather}/>);

    if (mobile) {
        const note = statusNote(shownMap, status, clearCount, (shownSummits?.length ?? 0) > 0);
        return (
            <MapView
                tracks={false}
                focus={focus}
                markers={markers}
                onMarker={onMarker}
                toolbar={
                    <MobileControls
                        enabled={enabled}
                        onToggle={toggle}
                        map={shownMap}
                        hour={hour}
                        onHour={setPickedTime}
                        status={status}
                        onOpen={() => setSheet('time')}
                    />
                }
            >
                {enabled && (
                    <div className="pointer-events-none absolute left-3 top-3 z-[1000] w-64 max-w-[calc(100%-1.5rem)] rounded-2xl bg-slate-900/90 px-3 py-2 text-xs text-slate-300 shadow-lg backdrop-blur">
                        <Key/>
                        {note && <p className={`mt-1 ${NOTE_COLOR[status.state]}`}>{note}</p>}
                        {shownMap && staleNote(shownMap) && <p className="mt-1 text-amber-300">{staleNote(shownMap)}</p>}
                    </div>
                )}
                {sheet === 'time' && (
                    <BottomSheet title="Summit weather" onClose={() => setSheet(null)}>
                        {shownMap && shownMap.times.length > 0 && (
                            <div className="mt-3">
                                <TimeControls map={shownMap} hour={hour} onHour={setPickedTime}/>
                            </div>
                        )}
                        <label className="mt-4 flex min-h-12 items-center gap-3 text-base text-slate-200">
                            <input type="checkbox" checked={clearOnly} onChange={toggleClearOnly} className="h-5 w-5 accent-emerald-500"/>
                            Fade summits in cloud or rain
                        </label>
                        <button
                            type="button"
                            onClick={() => setSheet('areas')}
                            className="mt-2 flex min-h-12 w-full items-center justify-between rounded-xl px-1 text-left text-base text-slate-200 active:bg-slate-800"
                        >
                            Saved areas
                            <ChevronRightIcon className="h-5 w-5 text-slate-400"/>
                        </button>
                    </BottomSheet>
                )}
                {sheet === 'areas' && (
                    <BottomSheet title="Saved areas" onClose={() => setSheet(null)}>
                        <div className="mt-2">
                            <SummitAreas
                                bounds={bounds}
                                large
                                // The sheet covers the map, so it goes, to show where it went.
                                onSelect={(area) => {
                                    setSheet(null);
                                    showArea(area);
                                }}
                            />
                        </div>
                    </BottomSheet>
                )}
                {selected && (
                    <BottomSheet title={summitName(selected)} onClose={() => setSelectedId(null)}>
                        {selectedBody}
                    </BottomSheet>
                )}
            </MapView>
        );
    }

    return (
        <MapView tracks={false} focus={focus} markers={markers} onMarker={onMarker}>
            {/* One column down the left, so a summit's forecast takes the room the
                legend leaves rather than covering it. Clicks fall through the gaps. */}
            <div className="pointer-events-none absolute bottom-3 left-3 top-3 z-[1000] flex max-w-[calc(100%-1.5rem)] flex-col items-start gap-2">
                <Legend
                    enabled={enabled}
                    onToggle={toggle}
                    map={shownMap}
                    hour={hour}
                    onHour={setPickedTime}
                    status={status}
                    clearOnly={clearOnly}
                    onClearOnly={toggleClearOnly}
                    clearCount={clearCount}
                    summitsShown={(shownSummits?.length ?? 0) > 0}
                    onAreas={() => {
                        setSelectedId(null);
                        setAreasOpen(true);
                    }}
                />
                {areasOpen && <AreasPanel bounds={bounds} onSelect={showArea} onClose={() => setAreasOpen(false)}/>}
                {!areasOpen && selected && (
                    <SummitPanel summit={selected} onClose={() => setSelectedId(null)}>
                        {selectedBody}
                    </SummitPanel>
                )}
            </div>
        </MapView>
    );
}
