import {useMemo, useState} from 'react';
import {MapView, offlineLayerChoices} from './MapPage.tsx';
import {CheckIcon} from '../components/icons.tsx';
import {useWorkoutStore} from '../store/workoutStore.ts';
import {closeAreaPage, downloadArea, type OfflineBounds} from '../offline.ts';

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

/**
 * Choosing an area to download, in the iOS app's Settings: the map in view is the
 * area, and the layers ticked are what is downloaded of it, with the size worked
 * out as you go.
 */
export default function OfflineAreaPage() {
    const visible = useWorkoutStore((state) => state.bounds);
    const bounds = useMemo<OfflineBounds | null>(
        () => (visible ? {south: visible.min_lat, west: visible.min_lon, north: visible.max_lat, east: visible.max_lon} : null),
        [visible],
    );
    const choices = useMemo(() => (bounds ? offlineLayerChoices(bounds) : []), [bounds]);
    const [picked, setPicked] = useState<Set<string>>(() => new Set(['Topographic']));
    const [name, setName] = useState(defaultName);
    const [starting, setStarting] = useState(false);
    const [error, setError] = useState<string | null>(null);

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
                name: name.trim() || defaultName(),
                bounds,
                layers: chosen.flatMap((choice) => (choice.request ? [choice.request] : [])),
            });
            // The app closes this page and shows the download in Settings.
        } catch (cause) {
            setError(cause instanceof Error ? cause.message : String(cause));
            setStarting(false);
        }
    };

    return (
        <div className="flex h-full flex-col">
            <div className="relative min-h-0 flex-1">
                <MapView tracks={false}/>
            </div>
            <section
                aria-label="Download an area"
                className="max-h-[55%] flex-none overflow-y-auto border-t border-slate-700 bg-slate-900 px-4 pb-4 pt-3"
            >
                <div className="flex items-center justify-between gap-3">
                    <h1 className="text-lg font-semibold text-slate-100">Download an area</h1>
                    <button
                        type="button"
                        onClick={closeAreaPage}
                        className="-mr-2 h-10 rounded-lg px-3 text-sm text-slate-300 active:bg-slate-800"
                    >
                        Cancel
                    </button>
                </div>
                <p className="text-sm text-slate-400">
                    Move and zoom the map to frame the area. It will draw with no signal, in 2D.
                </p>
                <label className="mt-3 block">
                    <span className="text-xs text-slate-400">Name</span>
                    <input
                        value={name}
                        onChange={(event) => setName(event.target.value)}
                        className="mt-1 block h-11 w-full rounded-xl border border-slate-700 bg-slate-950 px-3 text-base text-slate-100 outline-none focus:border-sky-600"
                    />
                </label>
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
                    {chosen.length === 0
                        ? 'Tick a layer to download.'
                        : `In all: ${tiles.toLocaleString()} tiles, about ${formatBytes(bytes)}.`}
                </p>
                {large && (
                    <p role="alert" className="mt-2 rounded-xl border border-amber-700 px-3 py-2 text-sm text-amber-200">
                        That's a big download, about {formatBytes(bytes)}. It will take a while and use a lot of space on
                        your iPhone, so it's best done on Wi-Fi. Zoom in for a smaller area, or download it anyway.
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
            </section>
        </div>
    );
}
