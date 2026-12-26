import {useRef, useState, type PointerEvent, type ReactNode} from 'react';
import {ChevronDownIcon, ChevronUpIcon} from './icons.tsx';

// Movement before a press on the header is a slide and not a tap, and how far a
// slide has to go to open or close the panel.
const SLIDE_START = 6;
const SLIDE_ENOUGH = 40;

/**
 * A panel under the map that slides down out of its way, leaving its header to
 * bring it back: by dragging the header, or with its button.
 */
export default function SlidePanel({title, summary, action, open, onOpenChange, children}: {
    title: string;
    // Under the title while the panel is down.
    summary: string;
    action: ReactNode;
    open: boolean;
    onOpenChange: (open: boolean) => void;
    children: ReactNode;
}) {
    const body = useRef<HTMLDivElement>(null);
    const press = useRef<{y: number; height: number; sliding: boolean} | null>(null);
    // The body's height in pixels while a finger has hold of it.
    const [height, setHeight] = useState<number | null>(null);

    const onPointerDown = (event: PointerEvent<HTMLElement>) => {
        if (!event.isPrimary) return;
        press.current = {y: event.clientY, height: body.current?.offsetHeight ?? 0, sliding: false};
    };
    const onPointerMove = (event: PointerEvent<HTMLElement>) => {
        const from = press.current;
        if (!from || !event.isPrimary) return;
        const up = from.y - event.clientY;
        if (!from.sliding) {
            if (Math.abs(up) < SLIDE_START) return;
            from.sliding = true;
            // Only now: captured from the start, the header's buttons would get no taps.
            event.currentTarget.setPointerCapture(event.pointerId);
        }
        setHeight(Math.min(Math.max(from.height + up, 0), window.innerHeight * 0.45));
    };
    const onPointerEnd = (event: PointerEvent<HTMLElement>) => {
        const from = press.current;
        if (!from || !event.isPrimary) return;
        press.current = null;
        setHeight(null);
        const up = from.y - event.clientY;
        if (from.sliding && event.type === 'pointerup' && Math.abs(up) > SLIDE_ENOUGH) onOpenChange(up > 0);
    };

    const Chevron = open ? ChevronDownIcon : ChevronUpIcon;
    return (
        <section aria-label={title} className="flex-none border-t border-slate-700 bg-slate-900">
            <header
                onPointerDown={onPointerDown}
                onPointerMove={onPointerMove}
                onPointerUp={onPointerEnd}
                onPointerCancel={onPointerEnd}
                className={`touch-none select-none px-4 pt-2 ${open ? 'pb-1' : 'pb-[calc(0.5rem+env(safe-area-inset-bottom))]'}`}
            >
                <div className="mx-auto h-1.5 w-10 rounded-full bg-slate-600"/>
                <div className="mt-1 flex items-center gap-2">
                    <div className="min-w-0 flex-1">
                        <h1 className="truncate text-lg font-semibold text-slate-100">{title}</h1>
                        {!open && <p className="truncate text-sm text-slate-400">{summary}</p>}
                    </div>
                    <button
                        type="button"
                        aria-expanded={open}
                        aria-label={open ? 'Hide the panel' : 'Show the panel'}
                        onClick={() => onOpenChange(!open)}
                        className="flex h-11 w-11 flex-none items-center justify-center rounded-full text-slate-300 active:bg-slate-800"
                    >
                        <Chevron className="h-5 w-5"/>
                    </button>
                    {action}
                </div>
            </header>
            <div
                ref={body}
                // Out of reach of the keyboard and screen readers while it's down.
                inert={!open && height === null}
                style={{height: height ?? (open ? '45dvh' : 0)}}
                className={`overflow-y-auto px-4 ${height === null ? 'transition-[height] duration-200' : ''}`}
            >
                <div className="pb-[calc(1rem+env(safe-area-inset-bottom))]">{children}</div>
            </div>
        </section>
    );
}
