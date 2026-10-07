import { defineConfig, devices } from '@playwright/test';

// URL del backend real (perfil dev). Configurable para máquinas con el 8080 ocupado.
const apiBaseUrl = process.env.E2E_API_BASE_URL ?? 'http://localhost:8080';
const storageOrigins = process.env.E2E_STORAGE_ORIGINS ?? 'http://localhost:9000';

export default defineConfig({
  testDir: './e2e',
  timeout: 60_000,
  retries: 0,
  reporter: [['list'], ['html', { open: 'never' }]],
  use: { baseURL: 'http://localhost:3000', trace: 'retain-on-failure', locale: 'es-ES' },
  webServer: {
    command: 'pnpm dev',
    url: 'http://localhost:3000/api/health',
    reuseExistingServer: true,
    timeout: 120_000,
    env: {
      API_BASE_URL: apiBaseUrl,
      BFF_PROXY_TOKEN: process.env.BFF_PROXY_TOKEN ?? 'dev-proxy-token',
      APP_BASE_DOMAIN: 'localhost',
      CLIENT_IP_HEADER: 'x-forwarded-for',
      COOKIE_SECURE: 'false',
      STORAGE_ORIGINS: storageOrigins,
    },
  },
  projects: [{ name: 'chromium', use: { ...devices['Desktop Chrome'] } }],
});
