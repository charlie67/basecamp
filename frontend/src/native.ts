import { getAccessToken, setAccessToken, setRenewHandler } from './auth/token.ts';

// The Base Camp iOS app shows these pages in a web view, under its own tab bar, and
// signs in natively. It marks the pages before any script runs by setting
// `window.__BASECAMP_NATIVE__`, and answers messages on the `basecamp` handler:
//
//   { type: 'token' }               -> a fresh access token, or null when signed out
//                                      or when the app runs without sign-in
//   { type: 'route', path: '/map' } -> tells the app which page is showing, so its
//                                      tab bar follows navigation made in the page
//
// It moves between pages by calling `window.__basecampNavigate(path)`.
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
    webkit?: { messageHandlers?: Record<string, NativeMessageHandler | undefined> };
  }
}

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
      .then((token) => {
        setAccessToken(token);
        scheduleRenewal(token);
        return token;
      })
      .finally(() => {
        inFlight = null;
      });
  }
  return inFlight;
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
