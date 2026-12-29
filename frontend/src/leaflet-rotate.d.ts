import 'leaflet';

// leaflet-rotate ships no types. These are the parts of it used here.
declare module 'leaflet' {
    interface MapOptions {
        rotate?: boolean;
        bearing?: number;
        touchRotate?: boolean;
        shiftKeyRotate?: boolean;
        pitchDrag?: boolean;
        rotateControl?: boolean;
    }

    interface Map {
        /** How far the map is turned clockwise on the screen, in degrees from 0 to 360. */
        getBearing(): number;
        setBearing(degrees: number): void;
    }

    interface MarkerOptions {
        rotateWithView?: boolean;
    }

    namespace control {
        function rotate(options: {
            position?: ControlPosition;
            closeOnZeroBearing?: boolean;
            visualizePitch?: boolean;
        }): Control;
    }
}
