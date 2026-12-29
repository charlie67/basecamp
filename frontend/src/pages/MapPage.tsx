import {lazy, Suspense, useCallback, useEffect, useMemo, useRef, useState, type ReactNode} from 'react';
import proj4 from 'proj4';
import 'proj4leaflet';
import L from 'leaflet';
import {MapContainer, TileLayer, Pane, Polyline, CircleMarker, Marker, ZoomControl, useMap, useMapEvent} from 'react-leaflet';
import {appConfig} from '../config.ts';
import {renewIfExpired, useAccessToken} from '../auth/token.ts';
import type {Workout} from '../api/workouts.ts';
import {useWorkoutStore} from '../store/workoutStore.ts';
import {useLocationStore} from '../store/locationStore.ts';
import WorkoutDetailPanel from '../components/WorkoutDetailPanel.tsx';
import WorkoutFilterBar, {DateRangeSheet} from '../components/WorkoutFilterBar.tsx';
import WorkoutPage, {WORKOUT_PAGE_MAP_TOP, WORKOUT_PAGE_MAP_HEIGHT} from '../components/WorkoutPage.tsx';
import BottomSheet from '../components/BottomSheet.tsx';
import {CalendarIcon, CheckIcon, ChevronUpIcon, LayersIcon, LocateIcon, SpinnerIcon} from '../components/icons.tsx';
import type {DrapedLayer} from '../components/TerrainMap.tsx';
import {rangeLabel} from '../lib/dateRanges.ts';
import {useIsMobile} from '../lib/useIsMobile.ts';
import {inBritain} from '../lib/britain.ts';
import {ROTATE_PANE} from '../lib/mapRotation.ts';
import {createLocationMarker} from '../lib/locationMarker.ts';
import {paintField, type ScoreField} from '../lib/scoreField.ts';
import {trackColor} from '../lib/trackColor.ts';
import {clearNativeFocus, isNativeApp, useNativeFocus} from '../native.ts';
import {countRanges, outlineSamples, tileRanges, type TileTemplate} from '../lib/offlineTiles.ts';
import type {OfflineBounds, OfflineLayerRequest, OutlinePoint, TileGroup} from '../offline.ts';
import 'leaflet/dist/leaflet.css';

// MapLibre is most of a megabyte, and only the 3D view needs it, so it is fetched
// the first time that view is opened. The page's own "Loading map..." cover stands
// in while it arrives.
const TerrainMap = lazy(() => import('../components/TerrainMap.tsx'));

proj4.defs('EPSG:27700', '+proj=tmerc +lat_0=49 +lon_0=-2 +k=0.9996012717 +x_0=400000 +y_0=-100000 +ellps=airy +towgs84=446.448,-125.157,542.06,0.15,0.247,0.842,-20.489 +units=m +no_defs');

const resolutions = [896, 448, 224, 112, 56, 28, 14, 7, 3.5, 1.75, 0.875, 0.4375, 0.21875, 0.109375];

const bngCrs = new L.Proj.CRS(
    'EPSG:27700',
    proj4.defs('EPSG:27700')!,
    {
        resolutions,
        origin: [-238375.0, 1376256.0],
    },
) as unknown as L.CRS;

// The grid stops at its coarsest level, about the whole of Britain, which would stop
// the Topographic layer zooming out over Britain at all. Carrying the scale on down,
// halving it each level, lets that map go one level further out, where it hands
// over to the world map. Other layers keep 0 as their furthest zoom.
//
// Carried on past the finest level too: a pinch runs over the map's deepest zoom
// before springing back to it, and with no scale there Leaflet loses its place.
const gridScale = bngCrs.scale.bind(bngCrs);
const gridZoom = bngCrs.zoom.bind(bngCrs);
const finestZoom = resolutions.length - 1;
const coarsestScale = gridScale(0);
const finestScale = gridScale(finestZoom);
bngCrs.scale = (zoom: number) => {
    if (zoom < 0) return coarsestScale * 2 ** zoom;
    if (zoom > finestZoom) return finestScale * 2 ** (zoom - finestZoom);
    return gridScale(zoom);
};
bngCrs.zoom = (scale: number) => {
    if (scale < coarsestScale) return Math.log2(scale / coarsestScale);
    if (scale > finestScale) return finestZoom + Math.log2(scale / finestScale);
    return gridZoom(scale);
};

// A Leaflet map has exactly one CRS, and the OS raster layers we want (Leisure
// in particular) are only published in British National Grid while every
// worldwide open tile source is Web Mercator. So each base layer declares its
// projection, and picking one from a different projection rebuilds the map.
type Projection = 'bng' | 'web';

interface BaseLayer {
    name: string;
    url: string;
    projection: Projection;
    maxZoom: number;
    // Deepest zoom the tile server actually has, when that is shallower than
    // maxZoom. Leaflet upscales the last real tiles past this instead of
    // requesting ones that 404. Omitted when the layer covers its full range.
    maxNativeZoom?: number;
    // Served by our own backend, so the request needs the access token. Public tile
    // servers get nothing.
    authenticated: boolean;
    // Tile edge in pixels, when the source does not serve Leaflet's default 256.
    // A 512px source covers two zoom levels' worth of ground per tile, so it also
    // needs zoomOffset -1 to stay aligned with the standard zoom numbering.
    tileSize?: number;
    zoomOffset?: number;
    // What the 3D view drapes over the terrain in this layer's place, which has to
    // be Web Mercator. Omitted where there is none, which keeps the layer 2D-only.
    terrain?: DrapedLayer;
    // What the 2D map draws in this layer's place while the view is over Great
    // Britain, when that is a British National Grid map. The map switches projection
    // as the view comes and goes. See drawnLayer.
    inBritain?: BaseLayer;
}

const BNG_MAX_ZOOM = resolutions.length - 1;
const WEB_MAX_ZOOM = 19;
const LEISURE_MAX_NATIVE_ZOOM = 9;

const OS_TILE_URL = `${appConfig.apiBase}/tiles/OS_MAPS/{layer}/{z}/{x}/{y}.png`;

// OS publishes Outdoor, Road and Light in Web Mercator as well, from zoom 7 to 20
// and over Great Britain alone. That is what lets them into the 3D view. Leisure
// is British National Grid only, so Topographic's 3D view has Outdoor in Britain.
const OS_WEB_MIN_ZOOM = 7;
const OS_WEB_MAX_ZOOM = 20;
const OS_WEB_BOUNDS: [number, number, number, number] = [-10.8, 49.5, 1.8, 61.5];

function osLayer(name: string, id: string, webId: string | null, maxNativeZoom?: number): BaseLayer {
    return {
        name,
        url: OS_TILE_URL.replace('{layer}', id),
        projection: 'bng',
        maxZoom: BNG_MAX_ZOOM,
        maxNativeZoom,
        authenticated: true,
        terrain: webId === null ? undefined : {
            url: OS_TILE_URL.replace('{layer}', webId),
            tileSize: 256,
            minzoom: OS_WEB_MIN_ZOOM,
            maxzoom: OS_WEB_MAX_ZOOM,
            bounds: OS_WEB_BOUNDS,
        },
    };
}

// Web Mercator layers drape over the terrain as they are. MapLibre takes a 512px
// tile at the zoom it is addressed by, so the offset Leaflet needs to request it
// becomes part of the source's zoom range instead.
function withTerrain(layer: BaseLayer): BaseLayer {
    return {
        ...layer,
        terrain: {
            url: layer.url,
            tileSize: layer.tileSize ?? 256,
            maxzoom: (layer.maxNativeZoom ?? layer.maxZoom) + (layer.zoomOffset ?? 0),
        },
    };
}

// to keep the map tile endpoint secure need to also include an access_token on the request
// leaflet can't embed the auth header like in existing requests so need to have special
// handling to enable the
function tileUrl(layer: BaseLayer, accessToken: string | null): string {
    if (!layer.authenticated || !accessToken) {
        return layer.url;
    }
    return `${layer.url}?access_token=${encodeURIComponent(accessToken)}`;
}

// The backend asks Mapbox for 512px @2x tiles and passes them through, so the
// tiles arriving here are 512px however our own URL is shaped. That is what the
// -1 zoom offset compensates for: one such tile covers two zoom levels' worth of
// ground, and the offset keeps the map on standard zoom numbering.
const MAPBOX_TILE_SIZE = 512;
const MAPBOX_ZOOM_OFFSET = -1;
const MAPBOX_TILE_URL = `${appConfig.apiBase}/tiles/MAP_BOX/{layer}/{z}/{x}/{y}.png`;

// `styleId` is the Mapbox style the backend appends to its own api-url, so these
// are Mapbox's names for them rather than anything we define.
function mapboxLayer(name: string, styleId: string): BaseLayer {
    return withTerrain({
        name,
        url: MAPBOX_TILE_URL.replace('{layer}', styleId),
        projection: 'web',
        maxZoom: WEB_MAX_ZOOM,
        authenticated: true,
        tileSize: MAPBOX_TILE_SIZE,
        zoomOffset: MAPBOX_ZOOM_OFFSET,
    });
}

// OS Leisure in Great Britain, each country's national map where one is free to use,
// and OpenTopoMap everywhere else. Over Great Britain the 2D map is the British
// National Grid Leisure map: OS's Explorer and Landranger maps, with their footpaths
// and full contours, as the Leisure layer drew them before Topographic took its place.
// Not OS Outdoor, which is a plainer map in another style. Everywhere else, and in 3D,
// it is one Web Mercator source, the backend picking the map for each tile. OS
// publishes no Leisure in Web Mercator, so in 3D Britain is OS Outdoor. It serves to
// zoom 19, the deepest the 3D view asks for, and enlarges any map that stops short
// of that.
const TOPO_MAX_NATIVE_ZOOM = 19;

const TOPO_LAYER: BaseLayer = withTerrain({
    name: 'Topographic',
    url: `${appConfig.apiBase}/tiles/TOPO/world/{z}/{x}/{y}.png`,
    projection: 'web',
    maxZoom: WEB_MAX_ZOOM,
    maxNativeZoom: TOPO_MAX_NATIVE_ZOOM,
    authenticated: true,
    // Leisure stops at zoom level 9, and is enlarged past it.
    inBritain: osLayer('Topographic', 'Leisure_27700', null, LEISURE_MAX_NATIVE_ZOOM),
});

const BASE_LAYERS: BaseLayer[] = [
    TOPO_LAYER,
    osLayer('Road', 'Road_27700', 'Road_3857'),
    osLayer('Light', 'Light_27700', 'Light_3857'),
    mapboxLayer('Satellite', 'satellite-v9'),
    mapboxLayer('Hybrid', 'satellite-streets-v12'),
    mapboxLayer('Mapbox Outdoors', 'outdoors-v12'),
    withTerrain({
        name: 'World',
        // In the iOS app, OpenStreetMap's tiles go through the app, which fetches
        // them from tile.openstreetmap.org itself, so they can be downloaded and
        // shown with no signal. The server has no such tiles: only the app
        // answers this address.
        url: isNativeApp ? `${appConfig.apiBase}/tiles/OSM/standard/{z}/{x}/{y}.png` : 'https://tile.openstreetmap.org/{z}/{x}/{y}.png',
        projection: 'web',
        maxZoom: WEB_MAX_ZOOM,
        authenticated: false,
    }),
];

// Downloading layers for use with no signal, in the iOS app. Each layer downloads
// to the deepest level worth having; past that the app enlarges the last tiles,
// as Leaflet does past a layer's maxNativeZoom. Every layer can be downloaded:
// the bulk downloading is permitted for each source.
const OFFLINE_TOPO_DEEPEST = 16;
// Over Britain, Topographic is OS's grid map, and zoomed right out the world map:
// a few tiles of that are downloaded too, so the area still has a map round it.
const OFFLINE_OVERVIEW_DEEPEST = 7;
const OFFLINE_OS_DEEPEST = 10;
// Mapbox's tiles are 1024 pixels across for 512 points, so zoom 15 of theirs is
// as sharp as zoom 17 of a 256-pixel map: deeper would be four times the size for
// little more to see.
const OFFLINE_MAPBOX_DEEPEST = 15;
// Rough sizes of one tile, for the estimate: OS's maps are busier than the world
// map, and Mapbox's are big images, the satellite ones photographs.
const OS_TILE_BYTES = 45_000;
const TOPO_TILE_BYTES = 25_000;
const OSM_TILE_BYTES = 20_000;
const MAPBOX_TILE_BYTES: Record<string, number> = {
    Satellite: 250_000,
    Hybrid: 280_000,
    'Mapbox Outdoors': 120_000,
};

function tileTemplate(layer: BaseLayer): TileTemplate {
    const prefix = `${appConfig.apiBase}/tiles/`;
    return {
        path: layer.url.startsWith(prefix) ? layer.url.slice(prefix.length) : layer.url,
        crs: layer.projection === 'bng' ? bngCrs : L.CRS.EPSG3857,
        wraps: layer.projection === 'web',
    };
}

// `deepest` is in the tile URL's own numbering. For Mapbox's 512-point tiles that
// is one below the map's zoom (its zoomOffset), and a tile there covers what a
// 256-point tile does at the same number, so the grid is the usual one.
function tileGroup(layer: BaseLayer, bounds: OfflineBounds, outline: OutlinePoint[] | null, deepest: number): TileGroup {
    const template = tileTemplate(layer);
    const last = Math.min(deepest, (layer.maxNativeZoom ?? layer.maxZoom) + (layer.zoomOffset ?? 0));
    return {path: template.path, ranges: tileRanges(template, bounds, outline, 0, last)};
}

/** A layer the area page offers to download, and what it would take. */
export interface OfflineLayerChoice {
    name: string;
    // Null when it can't be downloaded here, with `note` saying why.
    request: OfflineLayerRequest | null;
    note: string | null;
}

function offlineRequest(name: string, groups: [TileGroup, number][]): OfflineLayerRequest {
    const counted = groups.map(([group, tileBytes]) => ({group, tiles: countRanges(group.ranges), tileBytes}));
    return {
        name,
        groups: counted.map(({group}) => group),
        tileCount: counted.reduce((sum, {tiles}) => sum + tiles, 0),
        estimatedBytes: counted.reduce((sum, {tiles, tileBytes}) => sum + tiles * tileBytes, 0),
    };
}

/**
 * The layers that can be downloaded over an area, as the 2D map would draw them
 * there: Topographic as OS's British National Grid map over Great Britain, and
 * the world map elsewhere; Road and Light only over Great Britain, as OS has
 * nothing else; and the Mapbox and OpenStreetMap layers anywhere.
 */
export function offlineLayerChoices(bounds: OfflineBounds, outline: OutlinePoint[] | null = null): OfflineLayerChoice[] {
    // What is framed on the screen goes by its middle, as the map itself does. A drawn
    // area can be bigger than any one view of it, so it goes by everywhere it reaches:
    // one that runs off Britain takes the world map as deep as the grid map.
    const samples = outline
        ? outlineSamples(outline)
        : [{lat: (bounds.south + bounds.north) / 2, lng: (bounds.west + bounds.east) / 2}];
    const britain = samples.some(({lat, lng}) => inBritain(lat, lng));
    const beyond = !samples.every(({lat, lng}) => inBritain(lat, lng));
    return BASE_LAYERS.map((layer): OfflineLayerChoice => {
        if (layer === TOPO_LAYER) {
            const groups: [TileGroup, number][] = britain && layer.inBritain
                ? [
                    [tileGroup(layer.inBritain, bounds, outline, OFFLINE_OS_DEEPEST), OS_TILE_BYTES],
                    [tileGroup(layer, bounds, outline, beyond ? OFFLINE_TOPO_DEEPEST : OFFLINE_OVERVIEW_DEEPEST), TOPO_TILE_BYTES],
                ]
                : [[tileGroup(layer, bounds, outline, OFFLINE_TOPO_DEEPEST), TOPO_TILE_BYTES]];
            return {name: layer.name, request: offlineRequest(layer.name, groups), note: null};
        }
        if (layer.projection === 'bng' && layer.authenticated) {
            return britain
                ? {
                    name: layer.name,
                    request: offlineRequest(layer.name, [[tileGroup(layer, bounds, outline, OFFLINE_OS_DEEPEST), OS_TILE_BYTES]]),
                    note: null,
                }
                : {name: layer.name, request: null, note: 'Only covers Great Britain'};
        }
        if (layer.url.startsWith(MAPBOX_TILE_URL.slice(0, MAPBOX_TILE_URL.indexOf('{layer}')))) {
            const tileBytes = MAPBOX_TILE_BYTES[layer.name] ?? 150_000;
            return {
                name: layer.name,
                request: offlineRequest(layer.name, [[tileGroup(layer, bounds, outline, OFFLINE_MAPBOX_DEEPEST), tileBytes]]),
                note: null,
            };
        }
        // OpenStreetMap: downloadable only through the app, which is the only place
        // this page is shown.
        const template = tileTemplate(layer);
        if (template.path.includes('://')) {
            return {name: layer.name, request: null, note: 'Not available offline'};
        }
        return {
            name: layer.name,
            request: offlineRequest(layer.name, [[tileGroup(layer, bounds, outline, OFFLINE_TOPO_DEEPEST), OSM_TILE_BYTES]]),
            note: null,
        };
    });
}

const GB_CENTER: [number, number] = [54.5, -2.5];
const DEFAULT_ZOOM = 2;
const LAYER_STORAGE_KEY = 'map-base-layer';
const VIEWPORT_STORAGE_KEY = 'map-viewport';
const TERRAIN_STORAGE_KEY = 'map-terrain';

// Ground resolution (m/px) of EPSG:3857 zoom 0 at the equator.
const WEB_EQUATOR_RESOLUTION = 156543.03392804097;

interface Viewport {
    lat: number;
    lng: number;
    zoom: number;
    projection: Projection;
    // Degrees the map is turned clockwise on the screen, 0 being north up.
    bearing: number;
}

function clamp(value: number, min: number, max: number): number {
    return Math.min(Math.max(value, min), max);
}

// Web Mercator resolution is latitude-dependent, so both conversions below go
// via true ground resolution — that is what keeps the view at the same apparent
// scale when the map is rebuilt in the other projection.
function webResolution(zoom: number, lat: number): number {
    return (WEB_EQUATOR_RESOLUTION * Math.cos((lat * Math.PI) / 180)) / 2 ** zoom;
}

function bngZoomToWeb(zoom: number, lat: number): number {
    const level = Math.round(zoom);
    // Below the grid's coarsest level, as the Topographic layer goes on its way out.
    const resolution = level < 0 ? resolutions[0] * 2 ** -level : resolutions[Math.min(level, BNG_MAX_ZOOM)];
    const web = Math.log2((WEB_EQUATOR_RESOLUTION * Math.cos((lat * Math.PI) / 180)) / resolution);
    return clamp(Math.round(web), 0, WEB_MAX_ZOOM);
}

function webZoomToBng(zoom: number, lat: number): number {
    const target = webResolution(zoom, lat);
    let nearest = 0;
    for (let i = 1; i < resolutions.length; i++) {
        if (Math.abs(Math.log(resolutions[i] / target)) < Math.abs(Math.log(resolutions[nearest] / target))) {
            nearest = i;
        }
    }
    return nearest;
}

function convertZoom(zoom: number, from: Projection, to: Projection, lat: number): number {
    if (from === to) return zoom;
    return to === 'web' ? bngZoomToWeb(zoom, lat) : webZoomToBng(zoom, lat);
}

function savedLayer(): BaseLayer {
    const saved = localStorage.getItem(LAYER_STORAGE_KEY);
    return BASE_LAYERS.find((l) => l.name === saved) ?? BASE_LAYERS[0];
}

// Only honoured while the layer has a 3D form, so a layer without one opens flat.
function savedTerrain(layer: BaseLayer): boolean {
    return localStorage.getItem(TERRAIN_STORAGE_KEY) === 'true' && layer.terrain !== undefined;
}

// Where the map opens with nothing saved: Great Britain, whole.
const DEFAULT_PLACE: Viewport = {lat: GB_CENTER[0], lng: GB_CENTER[1], zoom: DEFAULT_ZOOM, projection: 'bng', bearing: 0};

/**
 * What the 2D map draws for a layer with the view at a place: its British National
 * Grid form while the view is centred over Great Britain, and no further out than
 * that grid's coarsest level, and the layer itself everywhere else. Zooming out
 * past that level, the grid map goes one level below it, which hands over to the
 * layer itself.
 */
function drawnLayer(layer: BaseLayer, place: Viewport): BaseLayer {
    if (!layer.inBritain) return layer;
    const closeEnough = place.projection === 'bng' ? place.zoom >= 0 : place.zoom >= bngZoomToWeb(0, place.lat);
    return closeEnough && inBritain(place.lat, place.lng) ? layer.inBritain : layer;
}

// The projection the map is actually drawn in: the 3D view is always Web
// Mercator, whatever the layer's own 2D projection.
function shownProjection(layer: BaseLayer, terrain: boolean, place: Viewport): Projection {
    return terrain ? 'web' : drawnLayer(layer, place).projection;
}

function savedViewport(): Viewport | null {
    try {
        const raw = localStorage.getItem(VIEWPORT_STORAGE_KEY);
        if (!raw) return null;
        const {lat, lng, zoom, projection, bearing} = JSON.parse(raw);
        if (typeof lat === 'number' && typeof lng === 'number' && typeof zoom === 'number') {
            // Viewports written before the world layer existed have no
            // projection recorded, and were always British National Grid.
            return {
                lat,
                lng,
                zoom,
                projection: projection === 'web' ? 'web' : 'bng',
                bearing: typeof bearing === 'number' ? bearing : 0,
            };
        }
    } catch { /* ignore */ }
    return null;
}

function initialViewport(layer: BaseLayer, terrain: boolean): Viewport {
    const place = savedViewport() ?? DEFAULT_PLACE;
    const projection = shownProjection(layer, terrain, place);
    return {
        ...place,
        zoom: convertZoom(place.zoom, place.projection, projection, place.lat),
        projection,
    };
}

const BOUNDS_DEBOUNCE_MS = 400;

// Leaflet reads minZoom only when the map is made, and the grid map is kept when
// changing between grid layers, so later changes are applied here.
function MinZoom({zoom}: {zoom: number}) {
    const map = useMap();
    useEffect(() => {
        map.setMinZoom(zoom);
    }, [map, zoom]);
    return null;
}

// Leaflet only notices the window changing size, not a panel beside the map being
// slid out of the way.
function MapResize() {
    const map = useMap();
    useEffect(() => {
        const observer = new ResizeObserver(() => map.invalidateSize({pan: false}));
        observer.observe(map.getContainer());
        return () => observer.disconnect();
    }, [map]);
    return null;
}

/**
 * The compass: it shows which way north is, turns the map when dragged and puts
 * north back at the top when clicked. On a phone, where two fingers turn the map,
 * it only appears once the map is turned.
 */
function Compass({mobile}: {mobile: boolean}) {
    const map = useMap();
    useEffect(() => {
        const control = L.control.rotate({
            position: mobile ? 'topright' : 'bottomright',
            closeOnZeroBearing: mobile,
            visualizePitch: false,
        });
        control.addTo(map);
        return () => {
            control.remove();
        };
    }, [map, mobile]);
    return null;
}

function MapPersistence({projection, onMove, onTurn}: {
    projection: Projection;
    onMove: (viewport: Viewport) => void;
    onTurn: (bearing: number) => void;
}) {
    const map = useMap();
    const setBounds = useWorkoutStore((state) => state.setBounds);

    useEffect(() => {
        // Leaflet reports bounds in WGS84 lat/lng whatever the map's CRS, so the
        // British National Grid layers need no reprojection before this is queried on.
        const publishBounds = () => {
            const bounds = map.getBounds();
            setBounds({
                min_lat: bounds.getSouth(),
                max_lat: bounds.getNorth(),
                min_lon: bounds.getWest(),
                max_lon: bounds.getEast(),
            });
        };

        let timer: number | undefined;
        const publishSoon = () => {
            window.clearTimeout(timer);
            timer = window.setTimeout(publishBounds, BOUNDS_DEBOUNCE_MS);
        };
        const onMoveEnd = () => {
            const {lat, lng} = map.getCenter();
            onMove({lat, lng, zoom: map.getZoom(), projection, bearing: map.getBearing()});
            publishSoon();
        };
        // Turning the map brings other ground into its corners, but is no move: it
        // also happens part way through a pinch, before the view has settled.
        const onRotate = () => {
            onTurn(map.getBearing());
            publishSoon();
        };

        // The first load has to be scoped too, or the map would fetch the whole
        // country before the user has touched it.
        publishBounds();

        map.on('moveend', onMoveEnd);
        map.on('rotate', onRotate);
        return () => {
            window.clearTimeout(timer);
            map.off('moveend', onMoveEnd);
            map.off('rotate', onRotate);
        };
    }, [map, projection, onMove, onTurn, setBounds]);
    return null;
}

const NO_TERRAIN_HINT = 'Only available in British National Grid, so not in 3D';

// Layers without a 3D form are disabled while the 3D view is on, and the 3D
// toggle while one of them is selected, rather than switching anything silently.
function LayerControl({active, terrain, onSelect, onToggleTerrain}: {
    active: BaseLayer;
    terrain: boolean;
    onSelect: (layer: BaseLayer) => void;
    // Left out where the map only comes in 2D.
    onToggleTerrain?: () => void;
}) {
    return (
        <div className="rounded-lg border border-slate-700 bg-slate-900/90 p-1 shadow-lg backdrop-blur">
            {BASE_LAYERS.map((layer) => {
                const unavailable = terrain && !layer.terrain;
                return (
                    <button
                        key={layer.name}
                        type="button"
                        onClick={() => onSelect(layer)}
                        disabled={unavailable}
                        title={unavailable ? NO_TERRAIN_HINT : undefined}
                        className={`block w-full rounded px-3 py-1.5 text-left text-sm ${
                            layer.name === active.name
                                ? 'bg-slate-700 text-slate-100'
                                : unavailable
                                    ? 'cursor-not-allowed text-slate-600'
                                    : 'text-slate-300 hover:bg-slate-800 hover:text-slate-100'
                        }`}
                    >
                        {layer.name}
                    </button>
                );
            })}
            {onToggleTerrain && <div className="my-1 border-t border-slate-700"/>}
            {onToggleTerrain && <button
                type="button"
                onClick={onToggleTerrain}
                disabled={!active.terrain}
                title={active.terrain ? undefined : `${active.name}: ${NO_TERRAIN_HINT.toLowerCase()}`}
                className={`block w-full rounded px-3 py-1.5 text-left text-sm ${
                    terrain
                        ? 'bg-sky-700 text-slate-100'
                        : active.terrain
                            ? 'text-slate-300 hover:bg-slate-800 hover:text-slate-100'
                            : 'cursor-not-allowed text-slate-600'
                }`}
            >
                3D terrain
            </button>}
        </div>
    );
}

/** The layer picker as a phone has it: the same choices, in a sheet with rows big enough to tap. */
function LayerSheet({active, terrain, onSelect, onToggleTerrain, onClose}: {
    active: BaseLayer;
    terrain: boolean;
    onSelect: (layer: BaseLayer) => void;
    // Left out where the map only comes in 2D.
    onToggleTerrain?: () => void;
    onClose: () => void;
}) {
    return (
        <BottomSheet title="Map layers" onClose={onClose}>
            <div className="mt-2 flex flex-col gap-1">
                {BASE_LAYERS.map((layer) => {
                    const unavailable = terrain && !layer.terrain;
                    const current = layer.name === active.name;
                    return (
                        <button
                            key={layer.name}
                            type="button"
                            disabled={unavailable}
                            aria-pressed={current}
                            onClick={() => {
                                onSelect(layer);
                                onClose();
                            }}
                            className={`flex min-h-12 items-center justify-between gap-3 rounded-xl px-4 text-left text-base ${
                                current
                                    ? 'bg-slate-800 font-medium text-slate-100'
                                    : unavailable
                                        ? 'text-slate-500'
                                        : 'text-slate-200 active:bg-slate-800'
                            }`}
                        >
                            <span>
                                {layer.name}
                                {unavailable && <span className="block text-xs text-slate-400">Not available in 3D</span>}
                            </span>
                            {current && <CheckIcon className="h-5 w-5 flex-none text-sky-400"/>}
                        </button>
                    );
                })}
            </div>
            {onToggleTerrain && <div className="mt-3 border-t border-slate-800 pt-3">
                <button
                    type="button"
                    role="switch"
                    aria-checked={terrain}
                    disabled={!active.terrain}
                    onClick={onToggleTerrain}
                    className="flex min-h-12 w-full items-center justify-between gap-3 rounded-xl px-4 text-left"
                >
                    <span>
                        <span className={`block text-base ${active.terrain ? 'text-slate-100' : 'text-slate-500'}`}>3D terrain</span>
                        {!active.terrain && (
                            <span className="block text-xs text-slate-400">{active.name} is only available flat</span>
                        )}
                    </span>
                    <span className={`relative h-7 w-12 flex-none rounded-full ${terrain ? 'bg-sky-600' : 'bg-slate-700'}`}>
                        <span className={`absolute top-1 h-5 w-5 rounded-full bg-white transition-all ${terrain ? 'left-6' : 'left-1'}`}/>
                    </span>
                </button>
            </div>}
        </BottomSheet>
    );
}

// How close the map comes in on your location, in Web Mercator zoom numbering:
// close enough to see the paths around you. It never zooms out to get there.
const LOCATE_ZOOM = 15;
// How long the flight there takes, in seconds, however far it is. Left to itself, the
// map takes longer the further it goes.
const LOCATE_SECONDS = 1;

/** Where the map should fly to, zoom in Leaflet's Web Mercator numbering. */
export interface FlyTo {
    lat: number;
    lng: number;
    zoom: number;
}

function LocateButton({onLocate, className, label = false}: {
    onLocate: () => void;
    className: string;
    // The desktop button names itself; the phone toolbar's is an icon alone.
    label?: boolean;
}) {
    const locating = useLocationStore((state) => state.locating);
    const Icon = locating ? SpinnerIcon : LocateIcon;

    return (
        <button
            type="button"
            onClick={onLocate}
            aria-label="Show my location"
            title="Show my location"
            aria-busy={locating}
            className={className}
        >
            <Icon className={`h-5 w-5 flex-none ${locating ? 'animate-spin text-slate-400' : 'text-sky-400'}`}/>
            {label && <span>My location</span>}
        </button>
    );
}

/** Why the location could not be found, until it times out or is tapped away. */
function LocateError() {
    const error = useLocationStore((state) => state.error);
    const clearError = useLocationStore((state) => state.clearError);
    if (!error) return null;

    return (
        <button
            type="button"
            onClick={clearError}
            role="alert"
            className="absolute inset-x-3 top-3 z-[1300] rounded-2xl border border-amber-700 bg-slate-900/95 px-4 py-3 text-left text-sm text-amber-200 shadow-lg backdrop-blur md:inset-x-auto md:bottom-6 md:left-1/2 md:top-auto md:max-w-sm md:-translate-x-1/2 md:rounded-lg"
        >
            {error}
        </button>
    );
}

/**
 * The "you are here" marker with its accuracy ring. Put on the map directly rather
 * than as react-leaflet elements, which redraw on any render: Leaflet draws a
 * shape moved during a zoom as if the zoom had finished, so it jumps away from its
 * place until it has. Positions that come in during a zoom wait for its end.
 */
function LocationLayer() {
    const map = useMap();

    useEffect(() => {
        const {element, setHeading} = createLocationMarker();
        const marker = L.marker([0, 0], {
            icon: L.divIcon({html: element, className: '', iconSize: [0, 0]}),
            interactive: false,
            keyboard: false,
            // The heading is from north, wherever that is on the screen.
            rotateWithView: true,
            // Under the markers that can be tapped.
            zIndexOffset: -1000,
        });
        const ring = L.circle([0, 0], {
            radius: 0,
            interactive: false,
            color: '#38bdf8',
            weight: 1,
            opacity: 0.6,
            fillColor: '#38bdf8',
            fillOpacity: 0.12,
        });

        let zooming = false;
        const place = () => {
            if (zooming) return;
            const {located} = useLocationStore.getState();
            if (!located) {
                marker.remove();
                ring.remove();
                return;
            }
            ring.setLatLng([located.lat, located.lng]).setRadius(located.accuracy).addTo(map);
            marker.setLatLng([located.lat, located.lng]).addTo(map);
        };
        const onZoomStart = () => {
            zooming = true;
        };
        // Rather than zoomend, which a flight stopped part way by a touch never gets to.
        const onMoveEnd = () => {
            if (!zooming) return;
            zooming = false;
            place();
        };

        setHeading(useLocationStore.getState().heading);
        place();
        map.on('zoomstart', onZoomStart);
        map.on('moveend', onMoveEnd);
        const unsubscribe = useLocationStore.subscribe((state, previous) => {
            if (state.heading !== previous.heading) setHeading(state.heading);
            if (state.located !== previous.located) place();
        });
        return () => {
            unsubscribe();
            map.off('zoomstart', onZoomStart);
            map.off('moveend', onMoveEnd);
            marker.remove();
            ring.remove();
        };
    }, [map]);

    return null;
}

/**
 * The flight to your location when the locate button asks. Handed back once made,
 * so a remount for a projection change does not fly there all over again.
 */
function FlightLayer({projection, flyTo, onFlown}: {
    projection: Projection;
    flyTo: FlyTo | null;
    onFlown: () => void;
}) {
    const map = useMap();

    useEffect(() => {
        if (!flyTo) return;
        const target = convertZoom(flyTo.zoom, 'web', projection, flyTo.lat);
        map.flyTo([flyTo.lat, flyTo.lng], Math.min(Math.max(map.getZoom(), target), map.getMaxZoom()), {
            duration: LOCATE_SECONDS,
        });
        onFlown();
    }, [map, flyTo, onFlown, projection]);

    return null;
}

/**
 * Ground to bring into view, and the band of the map that is still showing it.
 * A phone page can cover most of the map and leave a strip uncovered; this fits
 * the ground into that strip rather than into the whole map, half of it hidden.
 */
export interface MapFocus {
    south: number;
    west: number;
    north: number;
    east: number;
    // Pixels from the top of the map to the top of the uncovered strip, and how
    // tall it is. Left out, the whole map.
    top?: number;
    height?: number;
    // Pixels covered at the bottom of the map, by the toolbar say, in place of a
    // height. Only the 2D map reads it.
    bottom?: number;
    // Room left around the ground, in pixels. Left out, FOCUS_PADDING.
    padding?: number;
}

// Room left around the ground, so a track does not run right up to the edges.
const FOCUS_PADDING = 24;
// No closer than this, Web Mercator numbering, for a walk round the block.
const FOCUS_MAX_ZOOM = 16;

function FocusLayer({projection, focus}: {projection: Projection; focus: MapFocus | null}) {
    const map = useMap();

    useEffect(() => {
        if (!focus) return;
        const top = focus.top ?? 0;
        const below = focus.bottom ?? Math.max(map.getSize().y - (top + (focus.height ?? map.getSize().y)), 0);
        const padding = focus.padding ?? FOCUS_PADDING;
        const topLeft = L.point(padding, top + padding);
        const bottomRight = L.point(padding, below + padding);
        const bounds = L.latLngBounds([focus.south, focus.west], [focus.north, focus.east]);
        const zoom = Math.min(
            map.getBoundsZoom(bounds, false, topLeft.add(bottomRight)),
            convertZoom(FOCUS_MAX_ZOOM, 'web', projection, bounds.getCenter().lat),
        );
        // Not fitBounds, which shifts the ground clear of the padding as if north were
        // up. The shift is one across the screen, so it has to be turned with the map.
        const shift = map
            .containerPointToLayerPoint(bottomRight.subtract(topLeft).divideBy(2))
            .subtract(map.containerPointToLayerPoint([0, 0]));
        const middle = map
            .project(bounds.getSouthWest(), zoom)
            .add(map.project(bounds.getNorthEast(), zoom))
            .divideBy(2);
        map.setView(map.unproject(middle.add(shift), zoom), zoom);
    }, [map, focus, projection]);

    return null;
}

// Classes for the round buttons in the phone toolbar.
export const TOOLBAR_BUTTON =
    'flex h-12 w-12 flex-none items-center justify-center rounded-full text-slate-100 active:bg-slate-800 disabled:text-slate-600';

/**
 * Places something just above the phone toolbar, which runs from 36px to 96px
 * up from the bottom of the map.
 */
export const ABOVE_TOOLBAR = 'bottom-[108px]';

// Leaflet's SVG paths have no click tolerance, so a 3px line is fiddly to hit.
// Each track therefore also gets a wide fully-transparent stroke underneath it:
// stroke-opacity 0 still receives pointer events.
const HIT_WEIGHT = 14;

// Track colours have to work over whatever the base map happens to show, and a
// bare line disappears against busy or dark ground.
// So every line is drawn over a wider white casing, which keeps
// the colour itself untouched but always separates it from the map.
const CASING_PANE = 'track-casing';
const CASING_COLOR = '#ffffff';
const CASING_EXTRA_WEIGHT = 3;

function trackPositions(workout: Workout): [number, number][] {
    return workout.route_points.map((p) => [p.lat, p.lon]);
}

function trackWeight(selected: boolean): number {
    return selected ? 5 : 3;
}

// Leaflet re-fires a layer's mouse events on the map by default, so without
// bubblingMouseEvents={false} below, MapClickClear would wipe the selection in
// the very click that made it.

// The casings live in their own pane, below the pane holding the lines. Within
// one pane Leaflet paints in insertion order, so a casing drawn there would
// cover the line of any track added before it.
function TrackCasing({workout, selected, dimmed}: {workout: Workout; selected: boolean; dimmed: boolean}) {
    return (
        <Polyline
            positions={trackPositions(workout)}
            interactive={false}
            pathOptions={{
                color: CASING_COLOR,
                weight: trackWeight(selected) + CASING_EXTRA_WEIGHT,
                opacity: dimmed ? 0.25 : 0.9,
            }}
        />
    );
}

function Track({workout, color, selected, dimmed, onSelect}: {
    workout: Workout;
    color: string;
    selected: boolean;
    dimmed: boolean;
    onSelect: () => void;
}) {
    const positions = trackPositions(workout);
    const handlers = {click: onSelect};

    return (
        <>
            <Polyline
                positions={positions}
                pathOptions={{color, weight: HIT_WEIGHT, opacity: 0}}
                eventHandlers={handlers}
                bubblingMouseEvents={false}
            />
            <Polyline
                positions={positions}
                pathOptions={{color, weight: trackWeight(selected), opacity: dimmed ? 0.3 : selected ? 1 : 0.8}}
                eventHandlers={handlers}
                bubblingMouseEvents={false}
            />
            {selected && (
                <>
                    <CircleMarker
                        center={positions[0]}
                        radius={6}
                        pathOptions={{color: '#ffffff', weight: 2, fillColor: '#22c55e', fillOpacity: 1}}
                    />
                    <CircleMarker
                        center={positions[positions.length - 1]}
                        radius={6}
                        pathOptions={{color: '#ffffff', weight: 2, fillColor: '#ef4444', fillOpacity: 1}}
                    />
                </>
            )}
        </>
    );
}

// Where the elevation profile is being scrubbed, marked on the route itself.
// Subscribed to the index on its own so that dragging along the profile re-renders
// this one marker rather than every track on the map.
function ScrubMarker({workout}: {workout: Workout}) {
    const index = useWorkoutStore((state) => state.scrubbedPointIndex);
    // A reload while the pointer is down replaces the workout, and the profile's
    // index can briefly outrun the track it came from.
    const point = index === null ? undefined : workout.route_points[index];
    if (!point) return null;

    return (
        <CircleMarker
            center={[point.lat, point.lon]}
            radius={6}
            interactive={false}
            pathOptions={{color: '#ffffff', weight: 3, fillColor: '#38bdf8', fillOpacity: 1}}
        />
    );
}

// The tracks already drawn stay put while a new query runs, so without this there
// is nothing on screen to say the map is fetching a fresh set after a pan.
function LoadingIndicator() {
    return (
        <div className="pointer-events-none absolute left-1/2 top-3 z-[1000] -translate-x-1/2 rounded-full border border-slate-700 bg-slate-900/90 px-3 py-1.5 shadow-lg backdrop-blur">
            <span className="flex items-center gap-2 text-sm text-slate-300">
                <svg className="h-4 w-4 animate-spin text-slate-400" viewBox="0 0 24 24" fill="none">
                    <circle className="opacity-25" cx="12" cy="12" r="10" stroke="currentColor" strokeWidth="4"/>
                    <path className="opacity-75" fill="currentColor"
                          d="M4 12a8 8 0 0 1 8-8v4a4 4 0 0 0-4 4H4z"/>
                </svg>
                Loading tracks…
            </span>
        </div>
    );
}

// Clicking bare map clears the selection. Leaflet stops propagation on
// interactive layers, so this does not fire when a track itself is clicked.
function MapClickClear({onClear}: {onClear: () => void}) {
    useMapEvent('click', onClear);
    return null;
}

function WorkoutTracks() {
    // Selected field by field rather than as one object: the scrub index also lives
    // in this store and changes as fast as the pointer moves, and subscribing to the
    // whole state would redraw every polyline along with it.
    const workouts = useWorkoutStore((state) => state.workouts);
    const selectedWorkoutId = useWorkoutStore((state) => state.selectedWorkoutId);
    const selectWorkout = useWorkoutStore((state) => state.selectWorkout);

    const drawable = workouts
        .map((workout) => ({workout, color: trackColor(workout.id)}))
        .filter(({workout}) => (workout.route_points?.length ?? 0) >= 2);

    // Leaflet's SVG renderer paints in insertion order, so the selected track is
    // rendered last to keep it above its neighbours.
    const ordered = [
        ...drawable.filter(({workout}) => workout.id !== selectedWorkoutId),
        ...drawable.filter(({workout}) => workout.id === selectedWorkoutId),
    ];
    const selected = drawable.find(({workout}) => workout.id === selectedWorkoutId)?.workout;

    return (
        <>
            <MapClickClear onClear={() => selectWorkout(null)}/>
            {/* Between the tiles (200) and the default overlay pane (400). */}
            <Pane name={CASING_PANE} pane={ROTATE_PANE} style={{zIndex: 350}}>
                {ordered.map(({workout}) => (
                    <TrackCasing
                        key={workout.id}
                        workout={workout}
                        selected={workout.id === selectedWorkoutId}
                        dimmed={selectedWorkoutId !== null && workout.id !== selectedWorkoutId}
                    />
                ))}
            </Pane>
            {ordered.map(({workout, color}) => (
                <Track
                    key={workout.id}
                    workout={workout}
                    color={color}
                    selected={workout.id === selectedWorkoutId}
                    dimmed={selectedWorkoutId !== null && workout.id !== selectedWorkoutId}
                    onSelect={() => selectWorkout(workout.id)}
                />
            ))}
            {/* Last, so insertion order keeps it painted over the tracks. */}
            {selected && <ScrubMarker workout={selected}/>}
        </>
    );
}

const FIELD_PANE = 'score-field';
// Screen pixels per pixel of the picture. The scores vary over kilometres, so a
// coarse picture stretched smooth looks the same as a fine one and paints faster.
const FIELD_SCALE = 4;
// How far past the viewport the picture runs, as a fraction of its size, so a
// drag does not at once pull a bare edge into view. Redrawn when the drag ends.
const FIELD_PADDING = 0.25;
// See-through enough to read the map under it, even where the colour is solid.
const FIELD_OPACITY = 0.65;
const FIELD_TURN_DEBOUNCE_MS = 100;

/**
 * Colours the map by a field of scores. Drawn on a canvas of its own rather than
 * as a Leaflet image overlay, which could only stretch a picture between two
 * corners: here every pixel is asked where on the ground it is, so the gradient
 * is right in British National Grid as well as Web Mercator.
 */
function ScoreFieldLayer({field}: {field: ScoreField}) {
    const map = useMap();

    useEffect(() => {
        const pane = map.getPane(FIELD_PANE) ?? map.createPane(FIELD_PANE, map.getPane(ROTATE_PANE));
        // Between the tiles (200) and everything drawn over them.
        pane.style.zIndex = '250';
        pane.style.pointerEvents = 'none';

        // Hidden while a zoom animates, as it is not scaled along with the tiles.
        const canvas = L.DomUtil.create('canvas', 'leaflet-zoom-hide', pane);
        canvas.style.opacity = String(FIELD_OPACITY);

        const draw = () => {
            const size = map.getSize();
            const padding = size.multiplyBy(FIELD_PADDING);
            const far = size.add(padding);
            // The canvas turns with the map, so on a turned map it takes a bigger one,
            // square to the ground, to cover the viewport.
            const area = L.bounds(
                [[-padding.x, -padding.y], [far.x, -padding.y], [-padding.x, far.y], [far.x, far.y]].map(([x, y]) =>
                    map.containerPointToLayerPoint([x, y])),
            );
            const corner = area.min!.round();
            canvas.width = Math.ceil(area.getSize().x / FIELD_SCALE);
            canvas.height = Math.ceil(area.getSize().y / FIELD_SCALE);
            canvas.style.width = `${canvas.width * FIELD_SCALE}px`;
            canvas.style.height = `${canvas.height * FIELD_SCALE}px`;
            // The pane moves with the map as it is dragged, so the canvas is put
            // back over the viewport each time it is repainted.
            L.DomUtil.setPosition(canvas, corner);
            paintField(canvas, field, (x, y) => {
                const {lat, lng} = map.layerPointToLatLng([corner.x + x * FIELD_SCALE, corner.y + y * FIELD_SCALE]);
                return [lat, lng];
            });
        };
        // Once the turning pauses, as painting is too slow for every step of it.
        let timer: number | undefined;
        const onRotate = () => {
            window.clearTimeout(timer);
            timer = window.setTimeout(draw, FIELD_TURN_DEBOUNCE_MS);
        };

        draw();
        map.on('moveend', draw);
        map.on('rotate', onRotate);
        return () => {
            window.clearTimeout(timer);
            map.off('rotate', onRotate);
            map.off('moveend', draw);
            canvas.remove();
        };
    }, [map, field]);

    return null;
}

// A point chosen by clicking the map, for a page that asks about a place rather
// than a track.
export interface PickedPoint {
    lat: number;
    lng: number;
}

function PickLayer({picked, onPick}: {picked: PickedPoint | null; onPick: (lat: number, lng: number) => void}) {
    const map = useMap();

    // Wrapped, as a Web Mercator map scrolled round the world reports longitudes
    // beyond ±180.
    useMapEvent('click', (event) => {
        const {lat, lng} = event.latlng.wrap();
        onPick(lat, lng);
    });

    // Leaflet's grab cursor says the map can be dragged; this says a click on it
    // does something. Set inline, as Leaflet's own stylesheet outranks ours.
    useEffect(() => {
        const container = map.getContainer();
        container.style.cursor = 'crosshair';
        return () => {
            container.style.cursor = '';
        };
    }, [map]);

    if (!picked) return null;
    return (
        <CircleMarker
            center={[picked.lat, picked.lng]}
            radius={7}
            interactive={false}
            pathOptions={{color: '#ffffff', weight: 3, fillColor: '#f97316', fillOpacity: 1}}
        />
    );
}

/**
 * Something to mark at a point, drawn as HTML so the 2D and 3D maps can share
 * it. The map gives it a zero-sized box at the point, which it overflows.
 */
export interface MapMarker {
    id: string;
    lat: number;
    lng: number;
    html: string;
    // Said on hover and to a screen reader.
    title: string;
}

function MarkerItem({marker, onSelect}: {marker: MapMarker; onSelect?: (id: string) => void}) {
    // A new icon only when the marker looks different, as Leaflet rebuilds the
    // element whenever it is handed one.
    const icon = useMemo(
        () => L.divIcon({html: marker.html, className: '', iconSize: [0, 0]}),
        [marker.html],
    );
    return (
        <Marker
            position={[marker.lat, marker.lng]}
            icon={icon}
            title={marker.title}
            alt={marker.title}
            // Not passed on to the map, which would take the click for its own.
            bubblingMouseEvents={false}
            eventHandlers={{click: () => onSelect?.(marker.id)}}
        />
    );
}

interface MapViewProps {
    // Whether the workout tracks are drawn over the map.
    tracks: boolean;
    // Given together to make the map clickable: each click reports where it
    // landed, and the last point chosen stays marked.
    picked?: PickedPoint | null;
    onPick?: (lat: number, lng: number) => void;
    // Scores to colour the map with, under the tracks and markers.
    field?: ScoreField | null;
    // Whatever floats over the map. Rendered outside MapContainer, like the layer
    // control, so the projection remount does not tear it down mid-edit.
    children?: ReactNode;
    // The page's own controls for the start of the phone toolbar, ahead of the
    // layer and location buttons every map has. Unused on a desktop, where the
    // page floats its controls over the map itself.
    toolbar?: ReactNode;
    // Ground to fit into view whenever a new one is given.
    focus?: MapFocus | null;
    // Things marked on the map, over everything else, and what to do when one is clicked.
    markers?: MapMarker[];
    onMarker?: (id: string) => void;
    // Keeps the map in 2D, whatever was last chosen, and offers no 3D.
    flat?: boolean;
    // Leaflet layers of the page's own, drawn on the 2D map.
    overlay?: ReactNode;
}

/**
 * The map itself: the base layers, the 2D and 3D views and the saved viewport,
 * shared by every page that shows one.
 */
export function MapView({tracks, picked = null, onPick, field = null, children, toolbar, focus = null, markers, onMarker, flat = false, overlay}: MapViewProps) {
    const mobile = useIsMobile();
    const [ready, setReady] = useState(false);
    const [layersOpen, setLayersOpen] = useState(false);
    const locate = useLocationStore((state) => state.locate);
    const follow = useLocationStore((state) => state.follow);
    useEffect(() => follow(), [follow]);
    // Set by the locate button and cleared by whichever map makes the flight.
    const [flyTo, setFlyTo] = useState<FlyTo | null>(null);
    const onFlown = useCallback(() => setFlyTo(null), []);
    const onLocate = useCallback(async () => {
        const position = await locate();
        if (position) setFlyTo({lat: position.lat, lng: position.lng, zoom: LOCATE_ZOOM});
    }, [locate]);
    const [layer, setLayer] = useState(savedLayer);
    const [terrain, setTerrain] = useState(() => !flat && savedTerrain(savedLayer()));
    const [viewport, setViewport] = useState(() => {
        const initial = savedLayer();
        return initialViewport(initial, !flat && savedTerrain(initial));
    });
    const accessToken = useAccessToken();

    // An area the app's Settings asked to see. Held for a moment, long enough for a
    // projection change on the way there to fit it again, then let go so that later
    // remounts don't fly back to it.
    const nativeFocus = useNativeFocus();
    const areaFocus = useMemo<MapFocus | null>(() => (nativeFocus ? {...nativeFocus} : null), [nativeFocus]);
    useEffect(() => {
        if (!nativeFocus) return;
        const timer = window.setTimeout(clearNativeFocus, 2_000);
        return () => window.clearTimeout(timer);
    }, [nativeFocus]);
    const shownFocus = focus ?? areaFocus;

    // Tracks the live view so a projection switch can carry it across, without
    // re-rendering the map on every pan.
    const viewportRef = useRef(viewport);
    // The layer and 3D setting, for the move handler, which outlives renders.
    const layerRef = useRef(layer);
    const terrainRef = useRef(terrain);
    useEffect(() => {
        layerRef.current = layer;
        terrainRef.current = terrain;
    }, [layer, terrain]);

    // Carries the live view into a newly mounted map, converting its zoom if that
    // map is drawn in the other projection.
    const remountIn = useCallback((projection: Projection) => {
        const {lat, lng, zoom, projection: from, bearing} = viewportRef.current;
        const converted: Viewport = {lat, lng, zoom: convertZoom(zoom, from, projection, lat), projection, bearing};
        viewportRef.current = converted;
        setViewport(converted);
        setReady(false);
    }, []);

    // A layer with a British National Grid form changes projection as the view
    // comes to Great Britain or leaves it, once a move has finished.
    const onMove = useCallback((next: Viewport) => {
        localStorage.setItem(VIEWPORT_STORAGE_KEY, JSON.stringify(next));
        viewportRef.current = next;
        if (terrainRef.current) return;
        const projection = drawnLayer(layerRef.current, next).projection;
        if (projection !== next.projection) {
            remountIn(projection);
        }
    }, [remountIn]);

    const onTurn = useCallback((bearing: number) => {
        viewportRef.current = {...viewportRef.current, bearing};
        localStorage.setItem(VIEWPORT_STORAGE_KEY, JSON.stringify(viewportRef.current));
    }, []);

    const onTerrainMove = useCallback((lat: number, lng: number, zoom: number, bearing: number) => {
        onMove({lat, lng, zoom, projection: 'web', bearing});
    }, [onMove]);

    const onTerrainReady = useCallback(() => setReady(true), []);

    // Tiles are the one place an expired token can't be caught from a response: they
    // load as images, so all we get is a bare error event. `renewIfExpired` decides
    // whether it really was the token; this only makes sure a viewport's worth of
    // tiles failing together asks once rather than twenty times. The renewal is the
    // retry — a new token rebuilds the URL and Leaflet re-requests from there.
    const renewedFor = useRef<string | null>(null);
    const onTileError = useCallback(() => {
        if (!accessToken || renewedFor.current === accessToken) {
            return;
        }
        renewedFor.current = accessToken;
        renewIfExpired();
    }, [accessToken]);

    const selectLayer = (next: BaseLayer) => {
        if (terrain && !next.terrain) return;
        localStorage.setItem(LAYER_STORAGE_KEY, next.name);
        // In 3D every layer is Web Mercator, so the 3D map swaps it in place.
        const place = viewportRef.current;
        if (shownProjection(next, terrain, place) !== shownProjection(layer, terrain, place)) {
            remountIn(shownProjection(next, terrain, place));
        }
        setLayer(next);
    };

    // Always a remount, even between two Web Mercator maps: 2D is Leaflet and 3D
    // is MapLibre.
    const toggleTerrain = () => {
        const next = !terrain;
        if (next && !layer.terrain) return;
        localStorage.setItem(TERRAIN_STORAGE_KEY, String(next));
        remountIn(shownProjection(layer, next, viewportRef.current));
        setTerrain(next);
    };

    // The 2D map's own layer, which for Topographic depends on where the view is. The
    // viewport only changes on a remount, which is exactly when that can change.
    const drawn = drawnLayer(layer, viewport);
    // Drawing a layer's grid form over Britain, the map may go one level past the
    // grid's coarsest, which is where it switches to the world map.
    const minZoom = drawn !== layer && drawn.projection === 'bng' ? -1 : 0;

    return (
        <div className="relative h-full">
            {!ready && (
                <div className="absolute inset-0 z-[1000] flex items-center justify-center bg-slate-950 text-sm text-slate-500">
                    Loading map...
                </div>
            )}
            {children}
            {mobile ? (
                <>
                    {/* Clear of the bottom 36px, where the maps keep their attribution. */}
                    <div
                        role="toolbar"
                        aria-label="Map tools"
                        className="absolute inset-x-3 bottom-9 z-[1000] flex h-15 items-center gap-1 rounded-full border border-slate-700 bg-slate-900/95 p-1.5 shadow-xl backdrop-blur"
                    >
                        <div className="flex min-w-0 flex-1 items-center gap-1">{toolbar}</div>
                        <button
                            type="button"
                            aria-label="Map layers"
                            aria-haspopup="dialog"
                            onClick={() => setLayersOpen(true)}
                            className={TOOLBAR_BUTTON}
                        >
                            <LayersIcon className="h-[22px] w-[22px]"/>
                        </button>
                        <LocateButton onLocate={() => void onLocate()} className={TOOLBAR_BUTTON}/>
                    </div>
                    {layersOpen && (
                        <LayerSheet
                            active={layer}
                            terrain={terrain}
                            onSelect={selectLayer}
                            onToggleTerrain={flat ? undefined : toggleTerrain}
                            onClose={() => setLayersOpen(false)}
                        />
                    )}
                </>
            ) : (
                <div className="absolute right-3 top-3 z-[1000] flex flex-col items-stretch gap-2">
                    <LayerControl active={layer} terrain={terrain} onSelect={selectLayer} onToggleTerrain={flat ? undefined : toggleTerrain}/>
                    <LocateButton
                        label
                        onLocate={() => void onLocate()}
                        className="flex items-center gap-2 rounded-lg border border-slate-700 bg-slate-900/90 px-3 py-1.5 text-left text-sm text-slate-300 shadow-lg backdrop-blur hover:text-slate-100"
                    />
                </div>
            )}
            <LocateError/>
            {terrain && layer.terrain ? (
                <Suspense>
                    <TerrainMap
                        base={layer.terrain}
                        lat={viewport.lat}
                        lng={viewport.lng}
                        zoom={viewport.zoom}
                        bearing={viewport.bearing}
                        maxZoom={WEB_MAX_ZOOM}
                        tracks={tracks}
                        picked={picked}
                        onPick={onPick}
                        field={field}
                        fieldOpacity={FIELD_OPACITY}
                        flyTo={flyTo}
                        flySeconds={LOCATE_SECONDS}
                        onFlown={onFlown}
                        focus={shownFocus}
                        markers={markers}
                        onMarker={onMarker}
                        focusMaxZoom={FOCUS_MAX_ZOOM}
                        focusPadding={FOCUS_PADDING}
                        compactControls={mobile}
                        onMove={onTerrainMove}
                        onReady={onTerrainReady}
                        onTileError={onTileError}
                    />
                </Suspense>
            ) : (
                <MapContainer
                    // Remounts the map when the projection changes; Leaflet cannot
                    // swap a live map's CRS.
                    key={drawn.projection}
                    center={[viewport.lat, viewport.lng]}
                    zoom={viewport.zoom}
                    minZoom={minZoom}
                    maxZoom={drawn.maxZoom}
                    crs={drawn.projection === 'bng' ? bngCrs : L.CRS.EPSG3857}
                    className="h-full w-full"
                    // Leaflet's own zoom control sits top-left, where it is drawn over
                    // the filter bar floating in the same corner. The map's controls
                    // always paint above the overlays, so it is moved rather than
                    // stacked around: bottom-right is the one corner nothing else uses.
                    zoomControl={false}
                    rotate
                    bearing={viewport.bearing}
                    touchRotate
                    // Shift and the wheel, which the 3D view doesn't have either.
                    shiftKeyRotate={false}
                    // Added by Compass, which places it.
                    rotateControl={false}
                    whenReady={() => setReady(true)}
                >
                    {/* A phone pinches to zoom, and the toolbar has that corner. */}
                    {!mobile && <ZoomControl position="bottomright"/>}
                    <Compass mobile={mobile}/>
                    <MinZoom zoom={minZoom}/>
                    <MapResize/>
                    <MapPersistence projection={drawn.projection} onMove={onMove} onTurn={onTurn}/>
                    {tracks && <WorkoutTracks/>}
                    {onPick && <PickLayer picked={picked} onPick={onPick}/>}
                    {field && <ScoreFieldLayer field={field}/>}
                    <LocationLayer/>
                    <FlightLayer projection={drawn.projection} flyTo={flyTo} onFlown={onFlown}/>
                    <FocusLayer projection={drawn.projection} focus={shownFocus}/>
                    {overlay}
                    {markers?.map((marker) => <MarkerItem key={marker.id} marker={marker} onSelect={onMarker}/>)}
                    <TileLayer
                        key={drawn.url}
                        url={tileUrl(drawn, accessToken)}
                        maxZoom={drawn.maxZoom}
                        // Below zoom 0, only on the way out of the grid, the level 0 tiles are shrunk.
                        minNativeZoom={0}
                        maxNativeZoom={drawn.maxNativeZoom}
                        tileSize={drawn.tileSize ?? 256}
                        zoomOffset={drawn.zoomOffset ?? 0}
                        eventHandlers={{tileerror: onTileError}}
                    />
                </MapContainer>
            )}
        </div>
    );
}

export default function MapPage() {
    // Field by field, for the same reason as WorkoutTracks: this component renders
    // the whole map, and must not be woken by the scrub index changing.
    const workouts = useWorkoutStore((state) => state.workouts);
    const selectedWorkoutId = useWorkoutStore((state) => state.selectedWorkoutId);
    const selectWorkout = useWorkoutStore((state) => state.selectWorkout);
    const setScope = useWorkoutStore((state) => state.setScope);
    const loading = useWorkoutStore((state) => state.loading);
    const needsLoad = useWorkoutStore((state) => state.needsLoad);
    const load = useWorkoutStore((state) => state.load);
    const generation = useWorkoutStore((state) => state.generation);
    // A filter change marks the results stale a render before the request starts, so
    // `loading` alone would blink the indicator off in between.
    const fetching = loading || needsLoad;
    const selectedWorkout = workouts.find((w) => w.id === selectedWorkoutId) ?? null;

    // Tells the store to apply the viewport bounds while this page is the one mounted.
    useEffect(() => {
        setScope('map');
    }, [setScope]);

    // The search answers with every match at once — the viewport bounds keep that
    // small. `generation` re-runs this whenever a filter changes. Up here rather
    // than in either map, as both the 2D and 3D views draw what it loads.
    useEffect(() => {
        if (!loading && needsLoad) {
            load();
        }
    }, [loading, needsLoad, load, generation]);

    const mobile = useIsMobile();
    const focus = useWorkoutFocus(mobile ? selectedWorkout : null);

    if (mobile) {
        return (
            <MapView tracks focus={focus} toolbar={<DateRangeButton/>}>
                <InViewCount fetching={fetching}/>
                {selectedWorkout && (
                    <WorkoutPage workout={selectedWorkout} onBack={() => selectWorkout(null)}/>
                )}
            </MapView>
        );
    }

    return (
        <MapView tracks>
            <WorkoutFilterBar floating/>
            {fetching && <LoadingIndicator/>}
            {selectedWorkout && (
                <WorkoutDetailPanel workout={selectedWorkout} onClose={() => selectWorkout(null)}/>
            )}
        </MapView>
    );
}

/**
 * Where to put the map while a workout's page is open on a phone: its whole
 * track in the strip of map the page leaves showing. Worked out once per track:
 * the workout is replaced by an equal copy whenever the results reload, and a
 * new focus for each would fight the person panning that strip.
 */
function useWorkoutFocus(workout: Workout | null): MapFocus | null {
    const last = useRef<{id: string; focus: MapFocus} | null>(null);
    if (!workout || (workout.route_points?.length ?? 0) < 2) return null;
    if (last.current?.id !== workout.id) {
        const lats = workout.route_points.map((p) => p.lat);
        const lons = workout.route_points.map((p) => p.lon);
        last.current = {
            id: workout.id,
            focus: {
                south: Math.min(...lats),
                north: Math.max(...lats),
                west: Math.min(...lons),
                east: Math.max(...lons),
                top: WORKOUT_PAGE_MAP_TOP,
                height: WORKOUT_PAGE_MAP_HEIGHT,
            },
        };
    }
    return last.current.focus;
}

/** How many workouts the map is showing, or that it is fetching them. */
function InViewCount({fetching}: {fetching: boolean}) {
    const totalElements = useWorkoutStore((state) => state.totalElements);
    return (
        <div
            aria-live="polite"
            className="pointer-events-none absolute left-3 top-3 z-[1000] flex items-center gap-2 rounded-full bg-slate-900/90 px-3 py-2 text-sm text-slate-300 shadow-lg backdrop-blur"
        >
            {fetching ? (
                <>
                    <SpinnerIcon className="h-4 w-4 animate-spin text-slate-400"/>
                    Loading tracks…
                </>
            ) : (
                `${totalElements} ${totalElements === 1 ? 'workout' : 'workouts'} in view`
            )}
        </div>
    );
}

/** The date range in the phone toolbar, opening the sheet that changes it. */
function DateRangeButton() {
    const filters = useWorkoutStore((state) => state.filters);
    const [open, setOpen] = useState(false);

    return (
        <>
            <button
                type="button"
                aria-haspopup="dialog"
                onClick={() => setOpen(true)}
                className="flex h-12 min-w-0 flex-1 items-center gap-2 rounded-full bg-slate-800 px-4 text-left active:bg-slate-700"
            >
                <CalendarIcon className="h-5 w-5 flex-none text-slate-400"/>
                <span className="truncate text-sm font-semibold text-slate-100">{rangeLabel(filters)}</span>
                <ChevronUpIcon className="ml-auto h-4 w-4 flex-none text-slate-400"/>
            </button>
            {open && <DateRangeSheet onClose={() => setOpen(false)}/>}
        </>
    );
}
