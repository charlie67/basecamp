import { create } from 'zustand';
import { startCompass } from '../lib/compass.ts';
import { isNativeApp, nativeGeolocation } from '../native.ts';

// In the iOS app the app finds the position: see nativeGeolocation.
const geolocation = () => (isNativeApp ? nativeGeolocation : navigator.geolocation);

export interface Located {
  lat: number;
  lng: number;
  // Radius in metres the browser is 95% sure the device is within.
  accuracy: number;
}

interface LocationState {
  // The device's last known position, kept up to date while it is being watched.
  located: Located | null;
  // The way the device faces, in degrees clockwise from true north. Null when that
  // isn't known, and always on a desktop.
  heading: number | null;
  locating: boolean;
  error: string | null;
  /**
   * Asks for the device's position, prompting for permission the first time, and
   * answers at once when it is already being watched.
   * Resolves with it, or null when it could not be had (the reason is in
   * `error`). The first success also starts a watch that moves the "you are
   * here" marker as you walk. Kept in a store, not a page, so the marker and the
   * watch stay on when you change tab.
   */
  locate: () => Promise<Located | null>;
  /**
   * In the iOS app, starts that watch without being asked, if the app is already
   * allowed the device's position, and otherwise as soon as it is. Never prompts,
   * and does nothing in a browser.
   */
  follow: () => void;
  clearError: () => void;
}

// Long enough to get a first GPS fix outdoors. Desktop browsers answer from
// Wi-Fi or the IP address, which takes about a second.
const LOCATE_TIMEOUT_MS = 20_000;
// A quick, rough position is good enough to go to within this many metres: the map
// then still has you on the screen.
const ROUGH_ACCURACY_M = 500;
const ERROR_SHOWN_MS = 6_000;

function describe(error: GeolocationPositionError): string {
  switch (error.code) {
    case error.PERMISSION_DENIED:
      return isNativeApp
        ? 'Location is off for BaseCamp. Allow it in Settings › BaseCamp › Location and try again.'
        : 'Location is blocked for this site. Allow it in your browser settings and try again.';
    case error.POSITION_UNAVAILABLE:
      return 'Your location is not available right now.';
    case error.TIMEOUT:
      return 'Finding your location took too long. Try again.';
    default:
      return 'Could not find your location.';
  }
}

function fromPosition(position: GeolocationPosition): Located {
  return {
    lat: position.coords.latitude,
    lng: position.coords.longitude,
    accuracy: position.coords.accuracy,
  };
}

let watchId: number | null = null;
let following = false;
let errorTimer: number | undefined;

export const useLocationStore = create<LocationState>((set, get) => {
  const fail = (message: string) => {
    window.clearTimeout(errorTimer);
    set({ locating: false, error: message });
    errorTimer = window.setTimeout(() => set({ error: null }), ERROR_SHOWN_MS);
  };

  const stopWatching = () => {
    if (watchId !== null) geolocation().clearWatch(watchId);
    watchId = null;
  };

  // The app's watch is kept, as it picks up again by itself if permission is
  // given back in Settings.
  const denied = () => {
    if (!isNativeApp) stopWatching();
    set({ located: null, heading: null });
  };

  const onPosition = (position: GeolocationPosition) => set({ located: fromPosition(position) });

  // Errors after the first fix are left alone, apart from permission being
  // taken away: a watch reports a timeout or a lost signal every so often, and
  // the marker staying where it last was is the right answer to those.
  const onWatchError = (error: GeolocationPositionError) => {
    if (error.code === error.PERMISSION_DENIED) denied();
  };

  if (isNativeApp) nativeGeolocation.onHeading((heading) => set({ heading }));

  const startWatching = () => {
    if (watchId !== null) return;
    watchId = geolocation().watchPosition(onPosition, onWatchError, { enableHighAccuracy: true, maximumAge: 10_000 });
  };

  return {
    located: null,
    heading: null,
    locating: false,
    error: null,

    follow: () => {
      if (!isNativeApp || following) return;
      following = true;
      nativeGeolocation
        .followPosition(onPosition, onWatchError)
        .then((id) => {
          // The locate button may have started a watch of its own meanwhile.
          if (watchId === null) watchId = id;
          else nativeGeolocation.clearWatch(id);
        })
        // An app from before this: the marker waits for the locate button.
        .catch(() => undefined);
    },

    clearError: () => set({ error: null }),

    locate: () => {
      // Browsers only give a position to pages served over HTTPS (or localhost),
      // and say nothing useful when they refuse for that reason.
      if (!isNativeApp && !window.isSecureContext) {
        fail('Your location is only available when the site is served over HTTPS.');
        return Promise.resolve(null);
      }
      if (!isNativeApp && !('geolocation' in navigator)) {
        fail('This browser cannot share your location.');
        return Promise.resolve(null);
      }

      // Before anything is waited for, as it may ask permission, which takes a tap.
      if (!isNativeApp) {
        startCompass((heading) => {
          if (heading !== get().heading) set({ heading });
        });
      }

      window.clearTimeout(errorTimer);
      // Already being watched, so the marker is where the device is: no need to wait
      // for a fresh fix, which can take GPS many seconds.
      const { located: known } = get();
      if (known && watchId !== null) {
        set({ locating: false, error: null });
        return Promise.resolve(known);
      }

      set({ locating: true, error: null });
      return new Promise((resolve) => {
        let settled = false;
        let rough: Located | null = null;
        const found = (located: Located) => {
          settled = true;
          set({ located, locating: false });
          // Goes on improving the marker from here.
          startWatching();
          resolve(located);
        };

        // Wi-Fi or a recent position usually answers long before GPS does, and is
        // enough to go to when it is close. The app answers in its own way, just once.
        if (!isNativeApp) {
          geolocation().getCurrentPosition(
            (position) => {
              if (settled) return;
              rough = fromPosition(position);
              if (rough.accuracy <= ROUGH_ACCURACY_M) found(rough);
            },
            // The precise request below reports what went wrong.
            () => undefined,
            { enableHighAccuracy: false, timeout: LOCATE_TIMEOUT_MS, maximumAge: 60_000 },
          );
        }

        geolocation().getCurrentPosition(
          (position) => {
            // Too late to be the answer, and the watch has the marker by now.
            if (!settled) found(fromPosition(position));
          },
          (error) => {
            if (settled) return;
            if (error.code === error.PERMISSION_DENIED) {
              denied();
            } else if (rough) {
              // Better than nothing: its ring shows how rough it is.
              found(rough);
              return;
            }
            settled = true;
            fail(describe(error));
            resolve(null);
          },
          { enableHighAccuracy: true, timeout: LOCATE_TIMEOUT_MS, maximumAge: 30_000 },
        );
      });
    },
  };
});
