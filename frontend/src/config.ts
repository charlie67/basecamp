// App configuration resolved in two tiers:
//   1. window.__APP_CONFIG__ — injected at container startup from environment
//      variables (docker/start.sh writes /srv/www/config.js), so a deployed
//      image can be reconfigured without rebuilding the JS bundle.
//   2. import.meta.env.VITE_* — Vite build-time vars, used for local dev via
//      frontend/.env.local.
// Runtime values win when present; otherwise fall back to the build-time vars.

interface RuntimeConfig {
  authEnabled: boolean;
  authAuthority: string;
  authClientId: string;
  apiBase: string;
}

declare global {
  interface Window {
    __APP_CONFIG__?: Partial<RuntimeConfig>;
  }
}

const runtime = window.__APP_CONFIG__ ?? {};

export const appConfig = {
  authEnabled: runtime.authEnabled ?? import.meta.env.VITE_AUTH_ENABLED !== 'false',
  authAuthority: runtime.authAuthority || import.meta.env.VITE_AUTH_AUTHORITY || '',
  authClientId: runtime.authClientId || import.meta.env.VITE_AUTH_CLIENT_ID || '',
  apiBase: nativeApiBase(runtime.apiBase || import.meta.env.VITE_API_BASE || '/api'),
};

// Inside the iOS app the site is served from the app's own address, which passes
// API calls to the server (and answers them from what it saved when offline). So
// the API has to be on that same address: keep only the path of an absolute base.
function nativeApiBase(base: string): string {
  if (!(window as { __BASECAMP_NATIVE__?: unknown }).__BASECAMP_NATIVE__) return base;
  try {
    return new URL(base).pathname.replace(/\/$/, '') || '/api';
  } catch {
    return base;
  }
}

if (appConfig.authEnabled && !appConfig.authAuthority) {
  console.error(
    'Auth is not configured: set VITE_AUTH_AUTHORITY + VITE_AUTH_CLIENT_ID in ' +
      'frontend/.env.local (local dev), or provide runtime config via the ' +
      'container (docker/start.sh writes /srv/www/config.js from env vars).',
  );
}
