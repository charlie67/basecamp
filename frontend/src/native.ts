import { create } from 'zustand';
import { getAccessToken, setAccessToken, setRenewHandler } from './auth/token.ts';

// The BaseCamp iOS app shows these pages in a web view, under its own tab bar, and
// signs in natively. It marks the pages before any script runs by setting
// `window.__BASECAMP_NATIVE__`, and answers messages on the `basecamp` handler:
//
//   { type: 'token' }               -> a fresh access token, or null when signed out
//                                      or when the app runs without sign-in
//   { type: 'route', path: '/map' } -> tells the app which page is showing, so its
//                                      tab bar follows navigation made in the page
//
//   { type: 'location.current' }    -> the device's position, from the app
//   { type: 'location.watch' }      -> starts position updates, delivered to
//   { type: 'location.follow' }        `window.__basecampLocation`, and the way the
//   { type: 'location.stop' }          device faces to `window.__basecampHeading`; see
//                                      nativeGeolocation. `follow` never asks for
//                                      permission: updates start once there is some
//   { type: 'offline.*' }           -> downloaded map areas; see offline.ts
//   { type: 'connectivity' }        -> whether the phone has a connection; changes
//                                      arrive at `window.__basecampConnectivity`
//
// It shows a downloaded area on the map by calling `window.__basecampFocus(bounds)`.
//
// It moves between pages by calling `window.__basecampNavigate(path)`.
//
// The app serves the site itself, from its own `basecamp://` address, passing
// requests on to the server and answering from what it has saved on the phone
// when there is no signal. That is what lets the pages and downloaded map areas
// open offline.
//
// In the app the pages never sign in themselves: the app holds the session and
// hands the page its access token, so the two never refresh the same refresh token
// against each other.

interface NativeMessageHandler {
  postMessage(message: unknown): Promise<unknown>;
}

declare global {
  interface Window {
    __BASECAMP_NATIVE__?: { platform?: string };
    __basecampNavigate?: (path: string) => void;
    __basecampLocation?: (update: NativeLocationUpdate) => void;
    __basecampHeading?: (update: { heading: number | null }) => void;
    __basecampConnectivity?: (online: boolean) => void;
    __basecampFocus?: (bounds: NativeFocus) => void;
    webkit?: { messageHandlers?: Record<string, NativeMessageHandler | undefined> };
  }
}

export interface NativeFocus {
  south: number;
  west: number;
  north: number;
  east: number;
}

interface NativeState {
  online: boolean;
  // An area the app asked the map to show, until the map has shown it.
  focus: NativeFocus | null;
}

const useNativeStore = create<NativeState>(() => ({ online: true, focus: null }));

/** Whether the phone has a connection; always true outside the app. */
export function useNativeOnline(): boolean {
  return useNativeStore((state) => state.online);
}

/** An area the app asked the map to show. */
export function useNativeFocus(): NativeFocus | null {
  return useNativeStore((state) => state.focus);
}

export function clearNativeFocus(): void {
  useNativeStore.setState({ focus: null });
}

type NativeLocationUpdate =
  | { lat: number; lng: number; accuracy: number; timestamp: number }
  | { error: 'denied' | 'unavailable' };

function handler(): NativeMessageHandler | null {
  return window.webkit?.messageHandlers?.basecamp ?? null;
}

/** Whether the page is running inside the iOS app. */
export const isNativeApp = window.__BASECAMP_NATIVE__ !== undefined && handler() !== null;

// Ask for a new token this long before the current one runs out. API calls don't
// retry on a 401, so the token has to be replaced before it expires, as
// oidc-client-ts's automatic silent renew does on the web.
const RENEW_AHEAD_MS = 60_000;
// When the token can't be read, or the app gave none, check again after this long.
const RETRY_MS = 60_000;

let renewTimer: number | undefined;
let inFlight: Promise<string | null> | null = null;

function expiresAt(token: string): number | null {
  try {
    const payload = token.split('.')[1].replace(/-/g, '+').replace(/_/g, '/');
    const { exp } = JSON.parse(atob(payload.padEnd(Math.ceil(payload.length / 4) * 4, '=')));
    return typeof exp === 'number' ? exp * 1000 : null;
  } catch {
    return null;
  }
}

function scheduleRenewal(token: string | null): void {
  window.clearTimeout(renewTimer);
  if (!token) {
    return;
  }
  const expiry = expiresAt(token);
  const delay = expiry === null ? RETRY_MS : Math.max(expiry - RENEW_AHEAD_MS - Date.now(), 5_000);
  renewTimer = window.setTimeout(() => void requestNativeToken(), delay);
}

/**
 * Asks the app for a current access token and stores it. Calls made while one
 * request is out share it.
 */
export function requestNativeToken(): Promise<string | null> {
  const native = handler();
  if (!native) {
    return Promise.resolve(null);
  }
  if (!inFlight) {
    inFlight = native
      .postMessage({ type: 'token' })
      .then((reply) => (typeof reply === 'string' && reply.length > 0 ? reply : null))
      .catch((error: unknown) => {
        console.error('The app did not give an access token', error);
        // Keep what we had: it may still be good, and the map renews on a 401.
        return getAccessToken();
      })
      .then((given) => {
        // No token while we hold one means the app couldn't renew it, most likely
        // for want of a signal. Keep the old one and ask again later: the app adds
        // a fresh token to the page's requests itself, and offline the requests are
        // answered from what is saved on the phone. The app only signs out by
        // closing the page.
        const token = given ?? getAccessToken();
        setAccessToken(token);
        if (given === null && token !== null) {
          window.clearTimeout(renewTimer);
          renewTimer = window.setTimeout(() => void requestNativeToken(), RETRY_MS);
        } else {
          scheduleRenewal(token);
        }
        return token;
      })
      .finally(() => {
        inFlight = null;
      });
  }
  return inFlight;
}

/** Sends a message to the app, resolving with its answer. Rejects outside the app. */
export function postNative<T = unknown>(message: Record<string, unknown>): Promise<T> {
  const native = handler();
  if (!native) {
    return Promise.reject(new Error('Not in the app'));
  }
  return native.postMessage(message) as Promise<T>;
}

/** Tells the app which page is showing. */
export function reportNativeRoute(path: string): void {
  void handler()?.postMessage({ type: 'route', path }).catch(() => undefined);
}

/**
 * Starts the token hand-over: the first token, renewals before expiry, a renewal
 * when the map sees an expired one, and a check when the app comes back to the
 * front, as timers don't run while it is in the background.
 */
let started = false;

export function startNativeSession(): Promise<string | null> {
  if (started) {
    return requestNativeToken();
  }
  started = true;
  setRenewHandler(requestNativeToken);
  window.__basecampConnectivity = (online) => useNativeStore.setState({ online });
  window.__basecampFocus = (focus) => useNativeStore.setState({ focus });
  void postNative<boolean>({ type: 'connectivity' })
    .then((online) => useNativeStore.setState({ online: online !== false }))
    .catch(() => undefined);
  document.addEventListener('visibilitychange', () => {
    if (document.visibilityState !== 'visible') {
      return;
    }
    const token = getAccessToken();
    const expiry = token ? expiresAt(token) : null;
    if (token && (expiry === null || Date.now() > expiry - RENEW_AHEAD_MS)) {
      void requestNativeToken();
    }
  });
  return requestNativeToken();
}

// Position errors in the shape the page's location code already understands.
function positionError(code: 1 | 2 | 3, message: string): GeolocationPositionError {
  return { code, message, PERMISSION_DENIED: 1, POSITION_UNAVAILABLE: 2, TIMEOUT: 3 } as GeolocationPositionError;
}

function toPosition(update: { lat: number; lng: number; accuracy: number; timestamp: number }): GeolocationPosition {
  const coords = {
    latitude: update.lat,
    longitude: update.lng,
    accuracy: update.accuracy,
    altitude: null,
    altitudeAccuracy: null,
    heading: null,
    speed: null,
  };
  return { coords, timestamp: update.timestamp, toJSON: () => ({ coords, timestamp: update.timestamp }) } as GeolocationPosition;
}

const watchers = new Map<number, { onPosition: PositionCallback; onError?: PositionErrorCallback | null }>();
let nextWatchId = 1;

function deliver(update: NativeLocationUpdate): void {
  for (const { onPosition, onError } of watchers.values()) {
    if ('error' in update) {
      onError?.(positionError(update.error === 'denied' ? 1 : 2, update.error));
    } else {
      onPosition(toPosition(update));
    }
  }
}

/**
 * The device's position from the app rather than from the web view. The page is
 * served from the app's own address, which isn't one a browser hands positions
 * to, and the app's location works with no signal and asks permission once.
 * Shaped as the parts of `navigator.geolocation` the page uses.
 */
export const nativeGeolocation = {
  getCurrentPosition(onPosition: PositionCallback, onError?: PositionErrorCallback | null, options?: PositionOptions): void {
    const timeout = options?.timeout ?? 30_000;
    let settled = false;
    const timer = window.setTimeout(() => {
      if (settled) return;
      settled = true;
      onError?.(positionError(3, 'timeout'));
    }, timeout);
    postNative<NativeLocationUpdate>({ type: 'location.current' })
      .then((update) => {
        if (settled) return;
        settled = true;
        window.clearTimeout(timer);
        if ('error' in update) {
          onError?.(positionError(update.error === 'denied' ? 1 : 2, update.error));
        } else {
          onPosition(toPosition(update));
        }
      })
      .catch(() => {
        if (settled) return;
        settled = true;
        window.clearTimeout(timer);
        onError?.(positionError(2, 'unavailable'));
      });
  },

  watchPosition(onPosition: PositionCallback, onError?: PositionErrorCallback | null): number {
    const id = nextWatchId++;
    watchers.set(id, { onPosition, onError });
    window.__basecampLocation = deliver;
    if (watchers.size === 1) {
      void postNative({ type: 'location.watch' }).catch(() => undefined);
    }
    return id;
  },

  /**
   * As `watchPosition`, but without asking for permission: positions come only
   * once the app is allowed them. Rejects when the app is too old to do that.
   */
  async followPosition(onPosition: PositionCallback, onError?: PositionErrorCallback | null): Promise<number> {
    const id = nextWatchId++;
    watchers.set(id, { onPosition, onError });
    window.__basecampLocation = deliver;
    try {
      await postNative({ type: 'location.follow' });
    } catch (error) {
      watchers.delete(id);
      throw error;
    }
    return id;
  },

  /**
   * The way the device faces, in degrees clockwise from true north, or null when
   * it can't tell. Comes along with positions while they are being watched.
   */
  onHeading(listener: (heading: number | null) => void): void {
    window.__basecampHeading = ({ heading }) => listener(heading);
  },

  clearWatch(id: number): void {
    watchers.delete(id);
    if (watchers.size === 0) {
      void postNative({ type: 'location.stop' }).catch(() => undefined);
    }
  },
};
