import { defineConfig, devices } from '@playwright/test';

// URL of the real backend (dev profile). Configurable for machines with port 8080 taken.
const apiBaseUrl = process.env.E2E_API_BASE_URL ?? 'http://localhost:8080';
// Port of the frontend development server (and of the `<slug>.localhost:<port>` tenants): for machines with port 3000 taken.
const frontendPort = process.env.E2E_FRONTEND_PORT ?? '3000';
// Without an external S3 there is no default: the tests that upload files are skipped (see `hasStorage` in e2e/fixtures.ts).
const storageOrigins = process.env.E2E_STORAGE_ORIGINS ?? '';
// Fake video service (material-video-service.spec.ts): the PUT «bucket» in the fake (connect-src) and https delivery served with
// page.route (frame-src). Same defaults as e2e/support/fake-video-service-api.ts.
const videoServiceOrigins = process.env.E2E_VIDEO_SERVICE_ORIGINS
  ?? `http://127.0.0.1:${process.env.E2E_VIDEO_SERVICE_PORT ?? 18091} ${process.env.E2E_VIDEO_SERVICE_DELIVERY_ORIGIN ?? 'https://vp-delivery.e2e.test'}`;
// SCORM content: in e2e the container is served by the development mirror of the backend (`/api/dev/scorm/…`), so its origin is the
// backend one (frame-src). The backend needs SCORM_CONTENT_BASE_URL=<backend>/api/dev/scorm and SCORM_SIGNING_KEY.
const scormContentOrigin = process.env.E2E_SCORM_CONTENT_ORIGIN ?? new URL(apiBaseUrl).origin;
const chromium = { ...devices['Desktop Chrome'], ...(process.env.E2E_CHROMIUM ? { launchOptions: { executablePath: process.env.E2E_CHROMIUM } } : {}) };
// Once configured, the video service is the default destination of ALL institutions: its spec goes in a separate project, as the
// `teardown` of chromium, so it runs when the rest (which uploads to S3) has finished, even if something failed, and never at the same
// time. It leaves the service «not configured» when done. A file filter still includes it afterwards (and without E2E_PLATFORM_* it is skipped).
const VIDEO_SERVICE_SPEC = /material-video-service\.spec\.ts$/;
// Mobile suite (Pixel 7, 320 px): reflow and data saver. It has its own project (`make e2e-mobile`) and `chromium` does not repeat it.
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
      // Payment page (/pagar): extra CSP origins besides the fixed Paybox and jQuery ones.
      PAGOPLUX_ORIGINS: process.env.E2E_PAGOPLUX_ORIGINS ?? '',
    },
  },
  // E2E_CHROMIUM: path to an already installed Chromium (environments that cannot download the Playwright one).
  projects: [
    { name: 'chromium', use: chromium, testIgnore: [VIDEO_SERVICE_SPEC, MOBILE_SPECS], teardown: 'video-service' },
    { name: 'video-service', use: chromium, testMatch: VIDEO_SERVICE_SPEC },
    { name: 'mobile', use: { ...devices['Pixel 7'], ...(process.env.E2E_CHROMIUM ? { launchOptions: { executablePath: process.env.E2E_CHROMIUM } } : {}) }, testMatch: MOBILE_SPECS },
  ],
});
