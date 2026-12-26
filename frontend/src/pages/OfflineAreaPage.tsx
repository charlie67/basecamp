import {useEffect, useMemo, useState} from 'react';
import {MapView, offlineLayerChoices} from './MapPage.tsx';
import {CheckIcon} from '../components/icons.tsx';
import {useIsMobile} from '../lib/useIsMobile.ts';
import {useWorkoutStore} from '../store/workoutStore.ts';
import {AreaOutline, OutlineEditor} from '../components/AreaOutline.tsx';
import SlidePanel from '../components/SlidePanel.tsx';
import {boundsOutline, onRealWorld, outlineBounds} from '../lib/offlineTiles.ts';
import {areaToExtend, closeAreaPage, downloadArea, type OfflineBounds, type OutlinePoint, type SavedArea} from '../offline.ts';

// Past either of these a download gets a warning, though it still goes ahead.
const LARGE_BYTES = 500e6;
const LARGE_TILES = 30_000;

export function formatBytes(bytes: number): string {
    if (bytes >= 1e9) return `${(bytes / 1e9).toFixed(1)} GB`;
    if (bytes >= 1e7) return `${Math.round(bytes / 1e6)} MB`;
    if (bytes >= 1e6) return `${(bytes / 1e6).toFixed(1)} MB`;
    return `${Math.max(Math.round(bytes / 1e3), bytes > 0 ? 1 : 0)} KB`;
}

function defaultName(): string {
    return `Area saved ${new Date().toLocaleDateString(undefined, {day: 'numeric', month: 'short'})}`;
}

type Mode = 'screen' | 'draw';

const FLOATING = 'border border-slate-700 bg-slate-900/95 shadow-lg backdrop-blur';

/**
 * Choosing an area to download, in the iOS app's Settings: either what the map
 * shows or a shape drawn on it, and the layers ticked are what is downloaded of
 * it, with the size worked out as you go. Opened for an area already downloaded,
 * it offers the layers that one hasn't got.
 */
export default function OfflineAreaPage() {
    const visible = useWorkoutStore((state) => state.bounds);
    // Undefined until the app has said which it is.
    const [saved, setSaved] = useState<SavedArea | null | undefined>(undefined);
    const [mode, setMode] = useState<Mode>('screen');
    const [corners, setCorners] = useState<OutlinePoint[]>([]);
    const [panelOpen, setPanelOpen] = useState(true);
    const [picked, setPicked] = useState<Set<string>>(() => new Set(['Topographic']));
    const [name, setName] = useState(defaultName);
    const [starting, setStarting] = useState(false);
    const [error, setError] = useState<string | null>(null);

    useEffect(() => {
        let current = true;
        void areaToExtend().then((area) => {
            if (!current) return;
            setSaved(area);
            if (area) setPicked(new Set());
        });
        return () => {
            current = false;
        };
    }, []);

    const drawing = saved === null && mode === 'draw';
    const outline = useMemo<OutlinePoint[] | null>(() => {
        if (saved) return saved.outline;
        return drawing && corners.length > 2 ? onRealWorld(corners) : null;
    }, [saved, drawing, corners]);
    const bounds = useMemo<OfflineBounds | null>(() => {
        if (saved) return saved.bounds;
        if (saved === undefined) return null;
        if (drawing) return outline && outlineBounds(outline);
        return visible && {south: visible.min_lat, west: visible.min_lon, north: visible.max_lat, east: visible.max_lon};
    }, [saved, drawing, outline, visible]);
    const choices = useMemo(
        () => (bounds ? offlineLayerChoices(bounds, outline) : []).map((choice) =>
            saved?.layers.includes(choice.name) ? {...choice, request: null, note: 'Already in this area'} : choice),
        [bounds, outline, saved],
    );

    // Clear of the phone toolbar, which reaches 96px up the map.
    const mobile = useIsMobile();
    const focus = useMemo(() => (saved ? {...saved.bounds, bottom: mobile ? 96 : 0} : null), [saved, mobile]);

    const changeMode = (next: Mode) => {
        setMode(next);
        // Drawing wants the room; the panel is a slide away.
        setPanelOpen(next === 'screen');
    };

    const chosen = choices.filter((choice) => choice.request && picked.has(choice.name));
    const tiles = chosen.reduce((sum, choice) => sum + (choice.request?.tileCount ?? 0), 0);
    const bytes = chosen.reduce((sum, choice) => sum + (choice.request?.estimatedBytes ?? 0), 0);
    const large = bytes > LARGE_BYTES || tiles > LARGE_TILES;

    const toggle = (layer: string) =>
        setPicked((current) => {
            const next = new Set(current);
            if (next.has(layer)) next.delete(layer);
            else next.add(layer);
            return next;
        });

    const start = async () => {
        if (!bounds || chosen.length === 0) return;
        setStarting(true);
        setError(null);
        try {
            await downloadArea({
                name: saved?.name ?? (name.trim() || defaultName()),
                bounds,
                outline,
                areaId: saved?.id,
                layers: chosen.flatMap((choice) => (choice.request ? [choice.request] : [])),
            });
            // The app closes this page and shows the download in Settings.
        } catch (cause) {
            setError(cause instanceof Error ? cause.message : String(cause));
            setStarting(false);
        }
    };

    const total = `${tiles.toLocaleString()} tiles, about ${formatBytes(bytes)}`;
    const drawHint = corners.length === 0
        ? 'Tap the map to add corners. Move and zoom as you go.'
        : corners.length < 3
            ? `Add ${3 - corners.length} more to make an area.`
            : 'Tap to add more corners, or drag one to move it.';
    const summary = !bounds ? (drawing ? 'Draw the area on the map' : '') : chosen.length === 0 ? 'No layers ticked' : total;

    return (
        <div className="flex h-full flex-col">
            <div className="relative min-h-0 flex-1">
                <MapView
                    tracks={false}
                    flat
                    focus={focus}
                    overlay={
                        saved
                            ? <AreaOutline points={saved.outline ?? boundsOutline(saved.bounds)}/>
                            : drawing && <OutlineEditor points={corners} onChange={setCorners}/>
                    }
                >
                    {saved === null && (
                        <div className="absolute left-3 top-[calc(0.75rem+env(safe-area-inset-top))] z-[1000] flex max-w-[calc(100%-1.5rem)] flex-col items-start gap-2 md:max-w-sm">
                            <div role="group" aria-label="Area to download" className={`flex rounded-full p-1 ${FLOATING}`}>
                                {([['screen', 'On screen'], ['draw', 'Draw']] as const).map(([value, label]) => (
                                    <button
                                        key={value}
                                        type="button"
                                        aria-pressed={mode === value}
                                        onClick={() => changeMode(value)}
                                        className={`h-10 rounded-full px-4 text-sm font-medium ${
                                            mode === value ? 'bg-sky-700 text-slate-100' : 'text-slate-300 active:bg-slate-800'
                                        }`}
                                    >
                                        {label}
                                    </button>
                                ))}
                            </div>
                            {drawing && (
                                <p role="status" className={`rounded-2xl px-4 py-2 text-sm text-slate-200 ${FLOATING}`}>{drawHint}</p>
                            )}
                            {drawing && corners.length > 0 && (
                                <div className={`flex rounded-full p-1 ${FLOATING}`}>
                                    <button
                                        type="button"
                                        onClick={() => setCorners(corners.slice(0, -1))}
                                        className="h-10 rounded-full px-4 text-sm text-slate-200 active:bg-slate-800"
                                    >
                                        Undo
                                    </button>
                                    <button
                                        type="button"
                                        onClick={() => setCorners([])}
                                        className="h-10 rounded-full px-4 text-sm text-slate-200 active:bg-slate-800"
                                    >
                                        Clear
                                    </button>
                                </div>
                            )}
                        </div>
                    )}
                </MapView>
            </div>
            <SlidePanel
                title={saved ? `Add layers to ${saved.name}` : 'Download an area'}
                summary={summary}
                open={panelOpen}
                onOpenChange={setPanelOpen}
                action={
                    <button
                        type="button"
                        onClick={closeAreaPage}
                        className="-mr-2 h-11 flex-none rounded-lg px-3 text-sm text-slate-300 active:bg-slate-800"
                    >
                        Cancel
                    </button>
                }
            >
                <p className="text-sm text-slate-400">
                    {saved
                        ? 'Tick the layers to download as well, over the same area.'
                        : drawing
                            ? 'Only the map inside your shape is downloaded, even where it runs off the screen. It will draw with no signal, in 2D.'
                            : 'Move and zoom the map to frame the area, or draw one. It will draw with no signal, in 2D.'}
                </p>
                {!saved && (
                    <label className="mt-3 block">
                        <span className="text-xs text-slate-400">Name</span>
                        <input
                            value={name}
                            onChange={(event) => setName(event.target.value)}
                            className="mt-1 block h-11 w-full rounded-xl border border-slate-700 bg-slate-950 px-3 text-base text-slate-100 outline-none focus:border-sky-600"
                        />
                    </label>
                )}
                <div className="mt-3 flex flex-col gap-1" role="group" aria-label="Layers">
                    {choices.map((choice) => {
                        const on = choice.request !== null && picked.has(choice.name);
                        return (
                            <button
                                key={choice.name}
                                type="button"
                                role="checkbox"
                                aria-checked={on}
                                disabled={!choice.request}
                                onClick={() => toggle(choice.name)}
                                className={`flex min-h-12 items-center justify-between gap-3 rounded-xl px-4 text-left ${
                                    on ? 'bg-slate-800 text-slate-100' : choice.request ? 'text-slate-200 active:bg-slate-800' : 'text-slate-500'
                                }`}
                            >
                                <span>
                                    <span className="block text-base">{choice.name}</span>
                                    <span className="block text-xs text-slate-400">
                                        {choice.request
                                            ? `${choice.request.tileCount.toLocaleString()} tiles, about ${formatBytes(choice.request.estimatedBytes)}`
                                            : choice.note}
                                    </span>
                                </span>
                                <span
                                    className={`flex h-6 w-6 flex-none items-center justify-center rounded-md border ${
                                        on ? 'border-sky-500 bg-sky-600' : 'border-slate-600'
                                    }`}
                                >
                                    {on && <CheckIcon className="h-4 w-4 text-white"/>}
                                </span>
                            </button>
                        );
                    })}
                </div>
                <p className="mt-3 text-sm text-slate-300">
                    {!bounds
                        ? drawing && 'Draw an area of at least three corners to see its layers.'
                        : chosen.length === 0
                            ? 'Tick a layer to download.'
                            : `In all: ${total}.`}
                </p>
                {large && (
                    <p role="alert" className="mt-2 rounded-xl border border-amber-700 px-3 py-2 text-sm text-amber-200">
                        That's a big download, about {formatBytes(bytes)}. It will take a while and use a lot of space on
                        your iPhone, so it's best done on Wi-Fi. {saved
                            ? 'Tick fewer layers, or download it anyway.'
                            : drawing
                                ? 'Draw a smaller area, or download it anyway.'
                                : 'Zoom in for a smaller area, or download it anyway.'}
                    </p>
                )}
                {error && <p className="mt-2 text-sm text-amber-200">{error}</p>}
                <button
                    type="button"
                    disabled={!bounds || chosen.length === 0 || starting}
                    onClick={() => void start()}
                    className="mt-3 flex h-12 w-full items-center justify-center rounded-xl bg-sky-700 text-base font-semibold text-slate-100 active:bg-sky-600 disabled:bg-slate-800 disabled:text-slate-500"
                >
                    {starting ? 'Starting…' : large ? 'Download anyway' : 'Download'}
                </button>
            </SlidePanel>
        </div>
    );
}
