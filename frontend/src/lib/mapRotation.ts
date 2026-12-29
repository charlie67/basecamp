import L from 'leaflet';
// Adds rotation to Leaflet, which has none of its own. It patches Leaflet as it
// loads, so it has to come after it. The overrides below reach into its internals,
// so its version is pinned in package.json.
import 'leaflet-rotate';

// How far two fingers have to twist before the map turns, in degrees. Without it
// every pinch to zoom would leave the map slightly askew.
const TWIST_THRESHOLD = 10;
// Turned to within this many degrees of north, the map settles on north.
const NORTH_SNAP = 5;

/** The pane that turns with the map, for panes of our own that lie on the ground. */
export const ROTATE_PANE = 'rotatePane';

/** An angle in degrees as its equal from -180 up to 180. */
function signedAngle(degrees: number): number {
    return ((((degrees + 180) % 360) + 360) % 360) - 180;
}

interface GestureMap extends L.Map {
    _limitZoom(zoom: number): number;
    _move(center: L.LatLng, zoom: number, data: object): void;
    _moveStart(zoomChanged: boolean, noMoveStart: boolean): void;
}

interface TouchGestures {
    _map: GestureMap;
    _gesture?: string;
    _moved: boolean;
    _startP1: L.Point;
    _startP2: L.Point;
    _startDist: number;
    _startZoom: number;
    _startBearing: number;
    _centerPoint: L.Point;
    _pinchStartLatLng: L.LatLng;
    _center: L.LatLng;
    _zoom: number;
    // Ours: the fingers' angle and the map's bearing when the map began to turn.
    _turnFrom?: {angle: number; bearing: number} | null;
    _moveFrame?: number;
}

interface DragRotate {
    _pitchDelta: number;
}

interface Patchable<T> {
    prototype: T & Record<string, (...args: unknown[]) => unknown>;
    include(methods: ThisType<T> & Record<string, unknown>): void;
}

const {TouchGestures, ShiftKeyRotate} = L.Map as unknown as {
    TouchGestures: Patchable<TouchGestures>;
    ShiftKeyRotate: Patchable<DragRotate>;
};

function fingerAngle(p1: L.Point, p2: L.Point): number {
    return (Math.atan2(p2.y - p1.y, p2.x - p1.x) * 180) / Math.PI;
}

const touchStart = TouchGestures.prototype._onTouchStart;
const touchEnd = TouchGestures.prototype._onTouchEnd;

// The plugin's own pinch finishes a whole zoom, moveend and all, on every frame,
// which here would fetch tracks and even change projection with the fingers still
// down. This one moves the map as Leaflet's does, with the turn added.
TouchGestures.include({
    _onTouchStart(event: TouchEvent) {
        if (!this._gesture) this._turnFrom = null;
        touchStart.call(this, event);
    },

    _onTouchMove(event: TouchEvent) {
        if (event.touches.length !== 2 || !this._gesture) return;
        const map = this._map;
        const p1 = map.mouseEventToContainerPoint(event.touches[0] as unknown as MouseEvent);
        const p2 = map.mouseEventToContainerPoint(event.touches[1] as unknown as MouseEvent);

        const angle = fingerAngle(p1, p2);
        if (!this._turnFrom && Math.abs(signedAngle(angle - fingerAngle(this._startP1, this._startP2))) > TWIST_THRESHOLD) {
            // From here rather than from the start, or the map would jump by the threshold.
            this._turnFrom = {angle, bearing: map.getBearing()};
        }
        if (this._turnFrom) {
            const bearing = signedAngle(this._turnFrom.bearing + angle - this._turnFrom.angle);
            map.setBearing(Math.abs(bearing) < NORTH_SNAP ? 0 : bearing);
        }

        this._zoom = map.getScaleZoom(p1.distanceTo(p2) / this._startDist, this._startZoom);
        // The place first pinched stays between the fingers.
        const middle = p1.add(p2).divideBy(2);
        const offset = map.containerPointToLayerPoint(middle).subtract(map.containerPointToLayerPoint(this._centerPoint));
        this._center = map.unproject(map.project(this._pinchStartLatLng, this._zoom).subtract(offset), this._zoom);

        if (!this._moved) {
            map._moveStart(true, false);
            this._moved = true;
        }
        if (this._moveFrame !== undefined) cancelAnimationFrame(this._moveFrame);
        const {_center: center, _zoom: zoom} = this;
        this._moveFrame = requestAnimationFrame(() => map._move(center, zoom, {pinch: true, round: false}));
        L.DomEvent.preventDefault(event);
    },

    _onTouchEnd() {
        if (this._moveFrame !== undefined) cancelAnimationFrame(this._moveFrame);
        touchEnd.call(this);
    },
});

// Dragging with the right button, or with Ctrl held, turns the map as it does in 3D.
// The plugin tilts it as well, which is what the 3D view is for.
const applyDrag = ShiftKeyRotate.prototype._apply;
ShiftKeyRotate.include({
    _apply() {
        this._pitchDelta = 0;
        applyDrag.call(this);
    },
});
