import { randomBytes } from 'node:crypto';
import { test as base, expect, type Browser, type BrowserContext, type Locator, type Page } from '@playwright/test';
import { login, registerTenant, type Tenant } from '../fixtures';

export const USER_PASSWORD = 'ClaveUser123!';

/** PNG de 1x1 píxel (válido para el servidor y para el navegador). */
export const TINY_PNG = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==', 'base64');

export const unique = (prefix: string) => `${prefix}${randomBytes(3).toString('hex')}`;

/** Llamada al BFF desde la página con las cookies de la sesión; lanza si la respuesta no es 2xx. */
export async function call<T = unknown>(page: Page, method: string, path: string, body?: unknown): Promise<T> {
  return page.evaluate(async ({ method, path, body }) => {
    const res = await fetch(`/bff/${path}`, { method, headers: { 'content-type': 'application/json', accept: 'application/json' }, body: body === undefined ? undefined : JSON.stringify(body) });
    const text = await res.text();
    if (!res.ok) throw new Error(`${method} ${path} → ${res.status} ${text}`);
    return (text ? JSON.parse(text) : undefined) as T;
  }, { method, path, body });
}

/** Igual que `call` pero devuelve estado y cuerpo sin lanzar. Por defecto GET; con `method` (y `body`) prueba una escritura. */
export async function probe(page: Page, path: string, method = 'GET', body?: unknown): Promise<{ status: number; body: unknown }> {
  return page.evaluate(async ({ path, method, body }) => {
    const res = await fetch(`/bff/${path}`, { method, headers: { 'content-type': 'application/json', accept: 'application/json' }, body: body === undefined ? undefined : JSON.stringify(body) });
    const text = await res.text();
    let parsed: unknown = text;
    try { parsed = JSON.parse(text); } catch { /* texto plano */ }
    return { status: res.status, body: parsed };
  }, { path, method, body });
}

export async function createUser(page: Page, t: Tenant, username: string): Promise<string> {
  const res = await call<{ user: { id: string } }>(page, 'POST', 'tenant/users', { username, email: `${username}@${t.slug}.test`, displayName: `Persona ${username}`, password: USER_PASSWORD, locale: 'es' });
  return res.user.id;
}

export async function loginAs(page: Page, t: Tenant, username: string): Promise<void> {
  await page.goto(`http://${t.host}/login`);
  await page.getByLabel(/Correo o usuario/).fill(username);
  await page.getByLabel(/^Contraseña/).fill(USER_PASSWORD);
  await page.getByRole('button', { name: 'Entrar' }).click();
}

/** Contexto nuevo sin cookies: un visitante anónimo. */
export async function visitor(browser: Browser): Promise<{ ctx: BrowserContext; page: Page }> {
  const ctx = await browser.newContext();
  return { ctx, page: await ctx.newPage() };
}

/** El HTML llega antes que la hidratación (servidor de desarrollo): React marca los nodos del DOM al hidratar y un clic anterior se perdería. */
export async function hydrated(page: Page): Promise<void> {
  await page.waitForFunction(() => {
    const root = document.querySelector('main');
    return root !== null && Object.keys(root).some((k) => k.startsWith('__reactFiber$'));
  });
}

/**
 * `hydrated` solo prueba que `<main>` ya tiene React. Un control dentro de un trozo de carga diferida (el editor de la
 * portada) se hidrata después: con la suite entera en paralelo el clic llegaba antes y no disparaba nada.
 * Espera a que el propio control tenga sus props de React.
 */
export async function hydratedControl(control: Locator): Promise<void> {
  await expect.poll(() => control.evaluate((el) => Object.keys(el).some((k) => k.startsWith('__reactProps$')))).toBe(true);
}

/** Invalida la caché del BFF de la portada, como hace el editor al publicar (la caché caduca sola a los 60 s). */
export async function revalidate(page: Page): Promise<void> {
  const status = await page.evaluate(async () => (await fetch('/bff/revalidate', { method: 'POST', credentials: 'same-origin' })).status);
  expect(status).toBe(204);
}

export async function openEditor(page: Page, t: Tenant): Promise<void> {
  await login(page, t);
  await page.goto(`http://${t.host}/admin/site`);
  await hydrated(page);
  await expect(page.getByRole('button', { name: 'Publicar' })).toBeVisible();
  await expect(page.locator('[data-save-status="saved"]')).toBeVisible();
}

export async function applyTemplate(page: Page, name: string): Promise<void> {
  // El HTML llega antes de la hidratación (servidor de desarrollo): un clic temprano se pierde, así que se reintenta hasta que el diálogo abre.
  await expect(async () => {
    await page.getByRole('button', { name: 'Plantillas' }).click();
    await expect(page.getByRole('dialog')).toBeVisible({ timeout: 2_000 });
  }).toPass({ timeout: 20_000 });
  await page.getByRole('button', { name: `Usar la plantilla «${name}»` }).click();
  // Con bloques en el editor (la portada de ejemplo inicial lo es) aplicar una plantilla pide confirmar el reemplazo.
  const replace = page.getByRole('alertdialog').getByRole('button', { name: 'Reemplazar' });
  await replace.waitFor({ state: 'visible', timeout: 1_500 }).then(() => replace.click(), () => undefined);
  await expect(page.getByRole('dialog')).toHaveCount(0);
}

const isDraftSave = (res: { request(): { method(): string }; url(): string }) => res.request().method() === 'PUT' && res.url().includes('/site/home/draft');

/** Ejecuta la edición y espera a que el autoguardado llegue al servidor y el estado vuelva a «Guardado». */
export async function editAndSave(page: Page, edit: () => Promise<void>): Promise<void> {
  const saved = page.waitForResponse(isDraftSave);
  await edit();
  expect((await saved).ok()).toBe(true);
  await expect(page.locator('[data-save-status="saved"]')).toBeVisible();
}

export async function selectBlock(page: Page, type: string) {
  // Por la lista de bloques: un bloque cuya vista previa está vacía (imagen sin URL https) no se puede pulsar en el lienzo.
  const id = await page.locator(`[data-canvas-block][data-type="${type}"]`).first().getAttribute('data-canvas-block');
  await page.locator(`[data-outline-select="${id}"]`).click();
}

export async function setHeroTitle(page: Page, title: string): Promise<void> {
  await selectBlock(page, 'hero');
  await editAndSave(page, () => page.getByRole('region', { name: 'Propiedades del bloque' }).getByRole('textbox', { name: /^Título/ }).fill(title));
}

/** Publica desde la barra (nota opcional) y espera la confirmación. */
export async function publishHome(page: Page, note?: string): Promise<void> {
  await page.getByRole('button', { name: 'Publicar', exact: true }).click();
  const dialog = page.getByRole('dialog');
  if (note) await dialog.getByLabel(/^Nota de la publicación/).fill(note);
  await dialog.getByRole('button', { name: 'Publicar', exact: true }).click();
  await expect(dialog).toHaveCount(0);
  await expect(page.getByText(/^Publicado el /)).toBeVisible();
  await expect(page.getByRole('button', { name: 'Publicar', exact: true })).toBeDisabled();
}

/** Una institución propia por test (el borrador de la portada y el mantenimiento son globales de la institución). */
export const siteTest = base.extend<{ tenant: Tenant }>({
  tenant: [async ({ playwright }, use) => { await use(await registerTenant(playwright)); }, { timeout: 100_000 }],
});
