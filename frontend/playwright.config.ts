import { defineConfig, devices } from '@playwright/test';

// URL del backend real (perfil dev). Configurable para máquinas con el 8080 ocupado.
const apiBaseUrl = process.env.E2E_API_BASE_URL ?? 'http://localhost:8080';
// Puerto del servidor de desarrollo del frontend (y de los tenants `<slug>.localhost:<puerto>`): para máquinas con el 3000 ocupado.
const frontendPort = process.env.E2E_FRONTEND_PORT ?? '3000';
// Sin S3 externo no hay valor por defecto: las pruebas que suben archivos se omiten (ver `hasStorage` en e2e/fixtures.ts).
const storageOrigins = process.env.E2E_STORAGE_ORIGINS ?? '';
// Servicio de vídeo simulado (material-video-service.spec.ts): «bucket» del PUT en el fake (connect-src) y entrega https servida con
// page.route (frame-src). Mismos valores por defecto que e2e/support/fake-video-service-api.ts.
const videoServiceOrigins = process.env.E2E_VIDEO_SERVICE_ORIGINS
  ?? `http://127.0.0.1:${process.env.E2E_VIDEO_SERVICE_PORT ?? 18091} ${process.env.E2E_VIDEO_SERVICE_DELIVERY_ORIGIN ?? 'https://vp-delivery.e2e.test'}`;
// Contenido SCORM: en la e2e la contenedora la sirve el espejo de desarrollo del backend (`/api/dev/scorm/…`), así que su origen es el del
// backend (frame-src). El backend necesita SCORM_CONTENT_BASE_URL=<backend>/api/dev/scorm y SCORM_SIGNING_KEY.
const scormContentOrigin = process.env.E2E_SCORM_CONTENT_ORIGIN ?? new URL(apiBaseUrl).origin;
const chromium = { ...devices['Desktop Chrome'], ...(process.env.E2E_CHROMIUM ? { launchOptions: { executablePath: process.env.E2E_CHROMIUM } } : {}) };
// Con el servicio de vídeo configurado, es el destino por defecto de TODAS las instituciones: su spec va en un proyecto aparte, como
// `teardown` de chromium, para que corra cuando el resto (que sube a S3/Bunny) ha terminado, aunque algo haya fallado, y nunca a la vez.
// Lo deja «sin configurar» al acabar. Un filtro de fichero lo sigue incluyendo detrás (y sin E2E_PLATFORM_* se omite).
const VIDEO_SERVICE_SPEC = /material-video-service\.spec\.ts$/;
// Suite móvil (Pixel 7, 320 px): reflow y ahorro de datos. Va en su propio proyecto (`make e2e-mobile`) y `chromium` no la repite.
const MOBILE_SPECS = /(mobile-reflow|data-saver)\.spec\.ts$/;

export default defineConfig({
  testDir: './e2e',
  timeout: 60_000,
  globalSetup: './e2e/global-setup.ts',
  retries: 0,
  reporter: [['list'], ['html', { open: 'never' }]],
  use: { baseURL: `http://localhost:${frontendPort}`, trace: 'retain-on-failure', locale: 'es-ES' },
  webServer: {
    command: process.env.E2E_DEV_COMMAND ?? (frontendPort === '3000' ? 'pnpm dev' : `pnpm exec next dev --port ${frontendPort}`),
    url: `http://localhost:${frontendPort}/api/health`,
    reuseExistingServer: true,
    timeout: 120_000,
    env: {
      API_BASE_URL: apiBaseUrl,
      BFF_PROXY_TOKEN: process.env.BFF_PROXY_TOKEN ?? 'dev-proxy-token',
      APP_BASE_DOMAIN: 'localhost',
      CLIENT_IP_HEADER: 'x-forwarded-for',
      COOKIE_SECURE: 'false',
      STORAGE_ORIGINS: storageOrigins,
      VIDEO_SERVICE_ORIGINS: videoServiceOrigins,
      SCORM_CONTENT_ORIGIN: scormContentOrigin,
      // Página de pago (/pagar): orígenes extra de la CSP además de los fijos del Paybox y jQuery.
      PAGOPLUX_ORIGINS: process.env.E2E_PAGOPLUX_ORIGINS ?? '',
    },
  },
  // E2E_CHROMIUM: ruta a un Chromium ya instalado (entornos sin acceso a la descarga de Playwright).
  projects: [
    { name: 'chromium', use: chromium, testIgnore: [VIDEO_SERVICE_SPEC, MOBILE_SPECS], teardown: 'video-service' },
    { name: 'video-service', use: chromium, testMatch: VIDEO_SERVICE_SPEC },
    { name: 'mobile', use: { ...devices['Pixel 7'], ...(process.env.E2E_CHROMIUM ? { launchOptions: { executablePath: process.env.E2E_CHROMIUM } } : {}) }, testMatch: MOBILE_SPECS },
  ],
});
