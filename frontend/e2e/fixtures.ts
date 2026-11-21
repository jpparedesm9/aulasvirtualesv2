import { randomBytes } from 'node:crypto';
import { test as base, expect, type Page, type PlaywrightWorkerArgs } from '@playwright/test';

/** Las pruebas que suben archivos necesitan un S3 externo (R2) de desarrollo: backend con S3_* y E2E_STORAGE_ORIGINS con sus orígenes. */
export const hasStorage = Boolean(process.env.E2E_STORAGE_ORIGINS);
export const NO_STORAGE_REASON = 'Necesita un S3 externo de desarrollo: define E2E_STORAGE_ORIGINS y arranca el backend con S3_*';

export interface Tenant { slug: string; host: string; adminEmail: string; adminPassword: string; name: string }

// Backend real (perfil dev). El Host debe ser uno de `app.tenancy.platform-hosts` (localhost).
export const apiBaseUrl = process.env.E2E_API_BASE_URL ?? 'http://localhost:8080';
const apiHost = new URL(apiBaseUrl).host;
/** Puerto del servidor de desarrollo del frontend (`<slug>.localhost:<puerto>`); configurable para máquinas con el 3000 ocupado. */
export const frontendPort = process.env.E2E_FRONTEND_PORT ?? '3000';

/** Registra una institución nueva por la API pública (con reintento si la ventana de 1 minuto del límite por IP está llena). */
export async function registerTenant(playwright: PlaywrightWorkerArgs['playwright']): Promise<Tenant> {
  // Sufijo aleatorio: dos workers que arrancan en el mismo ms no deben colisionar (SLUG_TAKEN). Subdominio válido: [a-z0-9-], ≤ 63.
  const slug = `e2e-${Date.now().toString(36)}${randomBytes(3).toString('hex')}`;
  const t: Tenant = { slug, host: `${slug}.localhost:${frontendPort}`, adminEmail: `admin@${slug}.test`, adminPassword: 'AdminClave123!', name: `Instituto ${slug}` };
  const request = await playwright.request.newContext();
  await expect(async () => {
    const res = await request.post(`${apiBaseUrl}/api/public/registrations`, {
      headers: { Host: apiHost, 'Content-Type': 'application/json' },
      data: { institutionName: t.name, slug, adminEmail: t.adminEmail, adminPassword: t.adminPassword, adminDisplayName: 'Admin E2E', locale: 'es' },
    });
    expect(res.status(), await res.text()).toBe(201);
  }).toPass({ intervals: [2_000, 5_000, 10_000], timeout: 80_000 });
  await request.dispose();
  return t;
}

// Un tenant por worker: el registro público tiene límite por IP (5/min) y los flujos de administración son independientes entre sí.
export const test = base.extend<object, { tenant: Tenant }>({
  tenant: [
    async ({ playwright }, use) => {
      await use(await registerTenant(playwright));
    },
    { scope: 'worker', timeout: 100_000 },
  ],
});
export { expect };

export async function login(page: Page, t: Tenant): Promise<void> {
  await page.goto(`http://${t.host}/login`);
  await page.getByLabel(/Correo o usuario/).fill(t.adminEmail);
  await page.getByLabel(/^Contraseña/).fill(t.adminPassword);
  await page.getByRole('button', { name: 'Entrar' }).click();
  await page.waitForURL(`http://${t.host}/`);
}
