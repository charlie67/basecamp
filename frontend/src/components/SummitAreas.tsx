import {useCallback, useEffect, useState} from 'react';
import {addSummitArea, fetchSummitAreas, removeSummitArea, type SummitArea} from '../api/summits.ts';
import type {MapBounds} from '../api/workouts.ts';

// How often the list is asked for again while an area is still being fetched,
// to move its progress along.
const POLL_MS = 5_000;

function Progress({area}: {area: SummitArea}) {
    const done = area.tiles_fetched >= area.tiles;
    const percent = area.tiles === 0 ? 100 : Math.round((area.tiles_fetched / area.tiles) * 100);
    return (
        <div className="mt-1">
            <div className="h-1.5 overflow-hidden rounded-full bg-slate-700">
                <div className={`h-full ${done ? 'bg-emerald-500' : 'bg-sky-500'}`} style={{width: `${percent}%`}}/>
            </div>
            <p className="mt-1 text-xs text-slate-400">
                {done ? 'All peaks fetched' : `Fetching peaks: ${area.tiles_fetched} of ${area.tiles} parts`}
            </p>
        </div>
    );
}

/**
 * The areas whose peaks are fetched ahead of time, so their summits show at once
 * and still show when OpenStreetMap is down. New ones are the area in view, named.
 */
export default function SummitAreas({bounds, onSelect, large = false}: {
    // What the map shows, saved as the new area.
    bounds: MapBounds | null;
    // Takes the map to an area when its name is clicked.
    onSelect: (area: SummitArea) => void;
    // Rows big enough to tap, for a phone.
    large?: boolean;
}) {
    const [areas, setAreas] = useState<SummitArea[] | null>(null);
    const [error, setError] = useState<string | null>(null);
    const [name, setName] = useState('');
    const [saving, setSaving] = useState(false);

    const load = useCallback((signal?: AbortSignal) => {
        fetchSummitAreas(signal)
            .then((next) => {
                setAreas(next);
                setError(null);
            })
            .catch((failure: unknown) => {
                if (signal?.aborted) return;
                setError(failure instanceof Error ? failure.message : 'Failed to load the saved areas');
            });
    }, []);

    useEffect(() => {
        const controller = new AbortController();
        load(controller.signal);
        return () => controller.abort();
    }, [load]);

    // Kept moving while anything is still being fetched, and left alone after.
    const fetching = areas?.some((area) => area.tiles_fetched < area.tiles) ?? false;
    useEffect(() => {
        if (!fetching) return;
        const timer = window.setInterval(() => load(), POLL_MS);
        return () => window.clearInterval(timer);
    }, [fetching, load]);

    const save = async () => {
        if (!bounds || !name.trim()) return;
        setSaving(true);
        try {
            const round = (value: number) => Math.round(value * 1000) / 1000;
            const added = await addSummitArea({
                name: name.trim(),
                south: round(bounds.min_lat),
                west: round(bounds.min_lon),
                north: round(bounds.max_lat),
                east: round(bounds.max_lon),
            });
            setAreas((current) => [...(current ?? []), added]);
            setName('');
            setError(null);
        } catch (failure) {
            setError(failure instanceof Error ? failure.message : 'Failed to save the area');
        } finally {
            setSaving(false);
        }
    };

    const remove = async (area: SummitArea) => {
        try {
            await removeSummitArea(area.id);
            setAreas((current) => current?.filter((each) => each.id !== area.id) ?? null);
        } catch (failure) {
            setError(failure instanceof Error ? failure.message : 'Failed to remove the area');
        }
    };

    const control = large ? 'min-h-12 text-base' : 'min-h-9 text-sm';
    return (
        <div className="text-sm text-slate-300">
            <p className="text-xs text-slate-400">
                Peaks in these areas are fetched ahead of time and kept up to date, so their summits show at once.
                Anywhere else is fetched the first time you look.
            </p>

            {areas === null && !error && <p className="mt-3 text-xs text-slate-400">Loading…</p>}
            {areas?.length === 0 && <p className="mt-3 text-xs text-slate-400">No saved areas yet.</p>}
            {areas && areas.length > 0 && (
                <ul className="mt-3 flex flex-col gap-3">
                    {areas.map((area) => (
                        <li key={area.id}>
                            <div className="flex items-center justify-between gap-2">
                                <button
                                    type="button"
                                    onClick={() => onSelect(area)}
                                    title={`Show ${area.name} on the map`}
                                    className={`min-w-0 truncate rounded text-left font-medium text-emerald-300 hover:text-emerald-200 hover:underline ${large ? 'min-h-11' : ''}`}
                                >
                                    {area.name}
                                </button>
                                <button
                                    type="button"
                                    onClick={() => void remove(area)}
                                    className={`flex-none rounded px-2 text-xs text-slate-400 hover:bg-slate-800 hover:text-slate-100 ${large ? 'min-h-11' : 'py-1'}`}
                                >
                                    Remove
                                </button>
                            </div>
                            <Progress area={area}/>
                        </li>
                    ))}
                </ul>
            )}

            <form
                className="mt-4 flex gap-2 border-t border-slate-700 pt-3"
                onSubmit={(event) => {
                    event.preventDefault();
                    void save();
                }}
            >
                <input
                    type="text"
                    value={name}
                    onChange={(event) => setName(event.target.value)}
                    placeholder="Name the area in view"
                    aria-label="Name for the area in view"
                    maxLength={100}
                    className={`min-w-0 flex-1 rounded border border-slate-600 bg-slate-800 px-2 text-slate-100 placeholder:text-slate-500 ${control}`}
                />
                <button
                    type="submit"
                    disabled={!bounds || !name.trim() || saving}
                    className={`flex-none rounded bg-emerald-700 px-3 font-medium text-white hover:bg-emerald-600 disabled:bg-slate-700 disabled:text-slate-400 ${control}`}
                >
                    {saving ? 'Saving…' : 'Save'}
                </button>
            </form>
            {error && <p className="mt-2 text-xs text-red-400">{error}</p>}
        </div>
    );
}
