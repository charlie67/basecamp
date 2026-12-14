import { StrictMode } from 'react';
import { createRoot } from 'react-dom/client';
import { AuthProvider } from 'react-oidc-context';
import './index.css';
import App from './App.tsx';
import { oidcConfig } from './auth/oidcConfig.ts';
import { appConfig } from './config.ts';
import { isNativeApp } from './native.ts';

createRoot(document.getElementById('root')!).render(
  <StrictMode>
    {/* In the iOS app the app signs in, not the page; see native.ts. */}
    {appConfig.authEnabled && !isNativeApp ? (
      <AuthProvider {...oidcConfig}>
        <App />
      </AuthProvider>
    ) : (
      <App />
    )}
  </StrictMode>,
);
