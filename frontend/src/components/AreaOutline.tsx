import {useEffect, useMemo, useState} from 'react';
import L from 'leaflet';
import {Marker, Polygon, Polyline, useMap, useMapEvent} from 'react-leaflet';
import {fillSides} from '../lib/offlineTiles.ts';
import type {OutlinePoint} from '../offline.ts';

const STYLE: L.PathOptions = {color: '#38bdf8', weight: 3, fillColor: '#38bdf8', fillOpacity: 0.18};

// The dot is small enough to see the map round it; the box is a fingertip wide.
const CORNER = L.divIcon({
    className: '',
    iconSize: [44, 44],
    html: '<span style="display:block;width:18px;height:18px;margin:13px;border-radius:9px;background:#0ea5e9;border:3px solid #fff;box-sizing:border-box;box-shadow:0 1px 4px rgb(2 6 23 / .6)"></span>',
});

function toLatLngs(points: OutlinePoint[]): [number, number][] {
    return points.map(({lat, lng}) => [lat, lng]);
}

/** A map area's outline, drawn on the 2D map. */
export function AreaOutline({points}: {points: OutlinePoint[]}) {
    const positions = useMemo(() => toLatLngs(points.length > 2 ? fillSides(points) : points), [points]);
    if (points.length < 2) return null;
    return points.length > 2
        ? <Polygon positions={positions} pathOptions={STYLE} interactive={false}/>
        : <Polyline positions={positions} pathOptions={{...STYLE, dashArray: '6 6', fill: false}} interactive={false}/>;
}

/**
 * Drawing an outline: a tap on the map adds a corner after the last, and corners
 * drag to where they're wanted. The map still moves and zooms in between, so an
 * area can be bigger than the screen.
 */
export function OutlineEditor({points, onChange}: {points: OutlinePoint[]; onChange: (points: OutlinePoint[]) => void}) {
    const map = useMap();
    // The outline while a corner is being dragged; the page hears once it's let go,
    // as it counts the tiles again each time.
    const [dragged, setDragged] = useState<OutlinePoint[] | null>(null);

    useMapEvent('click', ({latlng}) => onChange([...points, {lat: latlng.lat, lng: latlng.lng}]));

    // Two quick taps are two corners.
    useEffect(() => {
        map.doubleClickZoom.disable();
        return () => {
            map.doubleClickZoom.enable();
        };
    }, [map]);

    const shown = dragged ?? points;
    const moved = (index: number, event: L.LeafletEvent) => {
        const {lat, lng} = (event.target as L.Marker).getLatLng();
        return points.map((point, i) => (i === index ? {lat, lng} : point));
    };

    return (
        <>
            <AreaOutline points={shown}/>
            {/* The dragged place too, or each redraw would put the corner back where it was. */}
            {shown.map((point, index) => (
                <Marker
                    key={index}
                    position={[point.lat, point.lng]}
                    icon={CORNER}
                    draggable
                    title={`Corner ${index + 1}`}
                    alt={`Corner ${index + 1}`}
                    eventHandlers={{
                        drag: (event) => setDragged(moved(index, event)),
                        dragend: (event) => {
                            setDragged(null);
                            onChange(moved(index, event));
                        },
                    }}
                />
            ))}
        </>
    );
}
