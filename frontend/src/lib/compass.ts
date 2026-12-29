// The compass of a phone or tablet, for the browser. The iOS app has its own: see
// nativeGeolocation.onHeading.

// What TypeScript's own types leave out: Safari gives the heading ready made, and it
// and newer Chromes have to be asked for permission first.
interface CompassEvent extends DeviceOrientationEvent {
  // Degrees clockwise from north that the top of the device points.
  webkitCompassHeading?: number;
  // Degrees it may be out by, negative when the compass needs calibrating.
  webkitCompassAccuracy?: number;
}
type AskingOrientationEvent = typeof DeviceOrientationEvent & {
  requestPermission?: (absolute?: boolean) => Promise<PermissionState>;
};

// By how it is used rather than by the size of its screen: a small window on a
// desktop is still a desktop, and a phone on its side is still a phone.
const HANDHELD = '(hover: none) and (pointer: coarse)';

/** The way the top of the screen faces, or null when the device can't tell. */
function headingOf(event: CompassEvent): number | null {
  let heading: number;
  if (typeof event.webkitCompassHeading === 'number') {
    if ((event.webkitCompassAccuracy ?? 0) < 0) return null;
    heading = event.webkitCompassHeading;
  } else if (event.absolute && event.alpha !== null) {
    // Alpha runs anticlockwise.
    heading = 360 - event.alpha;
  } else {
    // Measured from wherever the device happened to start, not from north.
    return null;
  }
  // Both go by the device's own top edge, which is at the side when it is turned.
  const turned = screen.orientation?.angle ?? 0;
  // Whole degrees, as it reports many times a second and trembles in the hand.
  return Math.round(heading + turned + 360) % 360;
}

let started = false;

/**
 * Starts reporting the way the device faces, once, and only on a phone or tablet.
 * Has to be called straight from a tap, as Safari only asks permission then. If
 * it is refused, nothing is ever reported.
 */
export function startCompass(listener: (heading: number | null) => void): void {
  if (started || typeof DeviceOrientationEvent === 'undefined' || !window.matchMedia(HANDHELD).matches) return;
  started = true;

  const listen = () => {
    // Chrome's plain event isn't measured from north; it has this one for that.
    const name = 'ondeviceorientationabsolute' in window ? 'deviceorientationabsolute' : 'deviceorientation';
    window.addEventListener(name, (event) => listener(headingOf(event as CompassEvent)));
  };

  const { requestPermission } = DeviceOrientationEvent as AskingOrientationEvent;
  if (!requestPermission) {
    listen();
    return;
  }
  requestPermission
    // True for the compass as well as the motion sensors. Safari has no such choice.
    .call(DeviceOrientationEvent, true)
    .then((answer) => {
      if (answer === 'granted') listen();
      else started = false;
    })
    .catch(() => {
      started = false;
    });
}
