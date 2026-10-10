import type { Browser, Page } from '@playwright/test';
import { expectAccessible } from './a11y';
import { apiBaseUrl, expect, login, type Tenant } from './fixtures';
import { call, createUser, hydrated, loginAs, probe, revalidate, siteTest as test, unique, visitor } from './support/site-helpers';

const platformEmail = process.env.E2E_PLATFORM_EMAIL;
const platformPassword = process.env.E2E_PLATFORM_PASSWORD;

/** Rellena título y mensaje en el idioma por defecto (y en inglés si la institución lo tiene). */
async function writeTexts(page: Page, title: string, message: string): Promise<void> {
  await page.getByLabel(/^Título/).fill(title);
  await page.getByLabel(/^Mensaje/).fill(message);
  const english = page.getByRole('tab', { name: 'English' });
  if (await english.count()) {
    await english.click();
    await page.getByLabel(/^Título/).fill(`${title} (en)`);
    await page.getByLabel(/^Mensaje/).fill(`${message} (en)`);
    await page.getByRole('tab', { name: 'Español' }).click();
  }
}

async function openForm(page: Page, t: Tenant): Promise<void> {
  await page.goto(`http://${t.host}/admin/maintenance`);
  await hydrated(page);
  await expect(page.getByRole('switch', { name: 'Activar modo mantenimiento' })).toBeVisible();
}

async function save(page: Page): Promise<void> {
  const saved = page.waitForResponse((r) => r.request().method() === 'PUT' && r.url().includes('/site/maintenance'));
  await page.getByRole('button', { name: 'Guardar cambios' }).click();
  expect((await saved).ok()).toBe(true);
  await expect(page.getByText('Mantenimiento guardado', { exact: true })).toBeVisible();
}

/** El BFF cachea el estado un rato: guardar revalida, pero se espera con reintentos en vez de dormir. */
async function expectVisitorMaintenance(page: Page, t: Tenant, title: string): Promise<void> {
  await expect(async () => {
    await page.goto(`http://${t.host}/`);
    await expect(page).toHaveURL(/\/maintenance$/, { timeout: 3_000 });
    await expect(page.getByRole('heading', { level: 1, name: title })).toBeVisible({ timeout: 3_000 });
  }).toPass({ timeout: 45_000, intervals: [1_000, 2_000, 5_000] });
}

async function expectVisitorHome(page: Page, t: Tenant, timeout = 45_000): Promise<void> {
  await expect(async () => {
    await page.goto(`http://${t.host}/`);
    await expect(page).not.toHaveURL(/\/maintenance/, { timeout: 3_000 });
    await expect(page.getByRole('link', { name: 'Ingresar' }).first()).toBeVisible({ timeout: 3_000 });
  }).toPass({ timeout, intervals: [1_000, 2_000, 5_000] });
}

async function studentStatus(student: Page): Promise<{ status: number; body: unknown }> {
  return probe(student, 'tenant/me/courses');
}

async function newStudent(page: Page, browser: Browser, t: Tenant, username: string) {
  await createUser(page, t, username);
  const ctx = await browser.newContext();
  const student = await ctx.newPage();
  await loginAs(student, t, username);
  await student.waitForURL(`http://${t.host}/`);
  return { ctx, student };
}

test('maintenance mode blocks visitors and students, keeps the admin working and can be turned off', async ({ page, browser, tenant }) => {
  await login(page, tenant);
  await page.goto(`http://${tenant.host}/courses`);
  const username = unique('alumno');
  const { ctx: studentCtx, student } = await newStudent(page, browser, tenant, username);
  expect((await studentStatus(student)).status).toBe(200);

  await openForm(page, tenant);
  await expectAccessible(page);
  const title = `Cerrado por obras ${unique('m')}`;
  const message = 'Volvemos pronto con **mejoras**.';
  await writeTexts(page, title, message);
  await page.getByRole('switch', { name: 'Activar modo mantenimiento' }).click();
  await save(page);
  await expect(page.getByTestId('maintenance-status')).toHaveText('Activo ahora');
  await expect(page.getByText('Modo mantenimiento activo', { exact: false }).first()).toBeVisible();

  // Visitante: redirigido a /maintenance con el mensaje y sin indexar; /login sigue disponible.
  const { ctx, page: guest } = await visitor(browser);
  await expectVisitorMaintenance(guest, tenant, title);
  await expect(guest.getByText('mejoras')).toBeVisible();
  await expect(guest.locator('meta[name="robots"]')).toHaveAttribute('content', /noindex/);
  await expectAccessible(guest);
  const loginRes = await guest.goto(`http://${tenant.host}/login`);
  expect(loginRes?.status()).toBe(200);
  await expect(guest.getByRole('button', { name: 'Entrar' })).toBeVisible();

  // Alumno con sesión: la API responde 503 MAINTENANCE y la aplicación lo lleva a la pantalla.
  await expect.poll(async () => (await studentStatus(student)).status, { timeout: 45_000, intervals: [1_000, 2_000, 5_000] }).toBe(503);
  const blocked = await studentStatus(student);
  expect(blocked.body).toMatchObject({ code: 'MAINTENANCE' });
  await student.goto(`http://${tenant.host}/courses`);
  await expect(student).toHaveURL(/\/maintenance$/);
  await expect(student.getByRole('heading', { level: 1, name: title })).toBeVisible();

  // El administrador sigue trabajando y ve el aviso.
  await page.goto(`http://${tenant.host}/admin/users`);
  await expect(page.getByText('Modo mantenimiento activo', { exact: false }).first()).toBeVisible();
  expect((await probe(page, 'tenant/me/courses')).status).toBe(200);
  await expectAccessible(page);

  // Apagar lo restaura todo.
  await openForm(page, tenant);
  await page.getByRole('switch', { name: 'Activar modo mantenimiento' }).click();
  await save(page);
  await expect(page.getByTestId('maintenance-status')).toHaveText('Inactivo');
  await expectVisitorHome(guest, tenant);
  await expect.poll(async () => (await studentStatus(student)).status, { timeout: 45_000, intervals: [1_000, 2_000, 5_000] }).toBe(200);
  await student.goto(`http://${tenant.host}/`);
  await expect(student).not.toHaveURL(/\/maintenance/);
  await ctx.close();
  await studentCtx.close();
});

test('a maintenance window that already ended is expired and the site keeps working', async ({ page, browser, tenant }) => {
  await login(page, tenant);
  await openForm(page, tenant);
  await writeTexts(page, 'Ventana vencida', 'Esta ventana ya terminó.');
  await page.getByRole('switch', { name: 'Activar modo mantenimiento' }).click();
  const pad = (n: number) => String(n).padStart(2, '0');
  const past = new Date(Date.now() - 2 * 24 * 3600 * 1000);
  const startPast = new Date(Date.now() - 3 * 24 * 3600 * 1000);
  const local = (d: Date) => `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}T${pad(d.getHours())}:${pad(d.getMinutes())}`;
  await page.getByLabel(/^Inicio/).fill(local(startPast));
  await page.getByLabel(/^Fin/).fill(local(past));
  await save(page);
  await expect(page.getByTestId('maintenance-status')).toHaveText('Vencido');
  await expectAccessible(page);

  const { ctx, page: guest } = await visitor(browser);
  await expectVisitorHome(guest, tenant);
  expect((await probe(page, 'tenant/me/courses')).status).toBe(200);
  await ctx.close();
});

test.describe('platform hold', () => {
  test.skip(!platformEmail || !platformPassword, 'E2E_PLATFORM_EMAIL / E2E_PLATFORM_PASSWORD no definidas');

  test('keeps the institution in maintenance and only the platform can lift it', async ({ page, browser, playwright, tenant }) => {
    const lookup = await playwright.request.newContext();
    const info = await lookup.get(`${apiBaseUrl}/api/public/tenant`, { headers: { 'X-Forwarded-Host': tenant.host, 'X-Proxy-Token': process.env.BFF_PROXY_TOKEN ?? 'dev-proxy-token' } });
    expect(info.ok(), await info.text()).toBe(true);
    const { id } = (await info.json()) as { id: string };
    await lookup.dispose();

    const platformCtx = await browser.newContext();
    const platform = await platformCtx.newPage();
    const guestSession = await visitor(browser);
    const guest = guestSession.page;
    const platformMessage = `Mantenimiento de plataforma ${unique('p')}`;
    try {
      await platform.goto('/login');
      await platform.getByLabel(/Correo o usuario/).fill(platformEmail ?? '');
      await platform.getByLabel(/^Contraseña/).fill(platformPassword ?? '');
      await platform.getByRole('button', { name: 'Entrar' }).click();
      await platform.waitForURL(/\/console\/tenants/);
      await platform.goto(`/console/tenants/${id}`);
      const holdSwitch = platform.getByRole('switch', { name: /^Mantener esta institución en mantenimiento/ });
      await expect(holdSwitch).toBeVisible();
      await expectAccessible(platform);
      await holdSwitch.click();
      await platform.getByLabel(/^Mensaje para los usuarios/).fill(platformMessage);
      const holdForm = platform.locator('form').filter({ has: holdSwitch });
      await holdForm.getByRole('button', { name: 'Guardar', exact: true }).click();
      await expect(platform.getByText('Institución en mantenimiento por la plataforma', { exact: true })).toBeVisible();

      // La consola vive en otro host y no puede invalidar la caché del BFF de la institución: lo hace la sesión del administrador.
      await login(page, tenant);
      await revalidate(page);
      const expectHeld = async () => {
        await expect(async () => {
          await guest.goto(`http://${tenant.host}/`);
          await expect(guest).toHaveURL(/\/maintenance$/, { timeout: 3_000 });
          await expect(guest.getByText(platformMessage)).toBeVisible({ timeout: 3_000 });
        }).toPass({ timeout: 20_000, intervals: [1_000, 2_000] });
      };
      await expectHeld();

      // El administrador de la institución entiende por qué y no puede levantarlo.
      await openForm(page, tenant);
      await expect(page.getByText('La plataforma ha puesto esta institución en mantenimiento; solo ella puede levantarlo.')).toBeVisible();
      await expect(page.getByText(platformMessage).first()).toBeVisible();
      await expect(page.getByRole('switch', { name: 'Activar modo mantenimiento' })).toBeDisabled();
      await expect(page.getByTestId('maintenance-status')).toHaveText('Impuesto por la plataforma');
      await expectAccessible(page);
      expect((await probe(page, 'tenant/me/courses')).status).toBe(200);
      // Aunque lo intentara por la API, la retención sigue: los visitantes siguen en /maintenance.
      const putStatus = await page.evaluate(async () => (await fetch('/bff/tenant/site/maintenance', { method: 'PUT', headers: { 'content-type': 'application/json' }, body: JSON.stringify({ enabled: false, title: { es: 'x' }, message: { es: 'y' }, showEndsAt: false }) })).status);
      // El servidor puede aceptarla (la retención manda) o rechazarla (4xx), pero nunca fallar.
      expect(putStatus).toBeLessThan(500);
      await expect(await call(page, 'GET', 'tenant/site/maintenance')).toMatchObject({ platformHold: true, active: true });
      await revalidate(page);
      // La retención fija el motivo: los visitantes siguen viendo el mensaje de la plataforma, no el texto que acaba de mandar la institución.
      await expectHeld();
      await expect(guest.getByText('y', { exact: true })).toHaveCount(0);
      await expect(guest.getByText('x', { exact: true })).toHaveCount(0);
      await expect(guest.getByText(platformMessage)).toBeVisible();

      // La plataforma lo levanta y todo vuelve.
      await holdSwitch.click();
      await holdForm.getByRole('button', { name: 'Guardar', exact: true }).click();
      await expect(platform.getByText('Retención de plataforma levantada', { exact: true })).toBeVisible();
      await revalidate(page);
      await expectVisitorHome(guest, tenant, 20_000);
    } finally {
      // Que un fallo no deje la retención puesta: se levanta por la API como usuario de plataforma.
      await platform.evaluate(async (tenantId) => { await fetch(`/bff/platform/tenants/${tenantId}/maintenance`, { method: 'PUT', headers: { 'content-type': 'application/json' }, body: JSON.stringify({ hold: false, message: null }) }); }, id).catch(() => undefined);
      await guestSession.ctx.close();
      await platformCtx.close();
    }
  });
});
