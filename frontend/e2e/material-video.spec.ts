import { createHmac } from 'node:crypto';
import type { Page } from '@playwright/test';
import { expectAccessible } from './a11y';
import { apiBaseUrl as API, expect, login, test, type Tenant } from './fixtures';
import { BUNNY, startFakeBunnyApi, type FakeBunnyApi } from './support/fake-bunny-api';

const PLATFORM_EMAIL = process.env.E2E_PLATFORM_EMAIL;
const PLATFORM_PASSWORD = process.env.E2E_PLATFORM_PASSWORD;
const PASSWORD = 'ClaveUser123!';

test.skip(!PLATFORM_EMAIL || !PLATFORM_PASSWORD, 'Necesita E2E_PLATFORM_EMAIL/E2E_PLATFORM_PASSWORD para configurar Bunny');

let bunny: FakeBunnyApi;

/** Configura Bunny como el superadministrador (API de plataforma del backend de desarrollo, host localhost = plataforma). */
async function platform<T = unknown>(method: string, path: string, body?: unknown): Promise<T> {
  const auth = await fetch(`${API}/api/auth/login`, { method: 'POST', headers: { 'content-type': 'application/json' },
    body: JSON.stringify({ login: PLATFORM_EMAIL, password: PLATFORM_PASSWORD }) });
  if (!auth.ok) throw new Error(`login de plataforma → ${auth.status}`);
  const { accessToken } = (await auth.json()) as { accessToken: string };
  const res = await fetch(`${API}${path}`, { method, headers: { 'content-type': 'application/json', authorization: `Bearer ${accessToken}` }, body: body ? JSON.stringify(body) : undefined });
  if (!res.ok) throw new Error(`${method} ${path} → ${res.status}`);
  const text = await res.text();
  return (text ? JSON.parse(text) : undefined) as T;
}

/** Destino de vídeo de la institución del test (`null` = por defecto de la plataforma; spec VIDEO_SERVICE §3.2). */
async function setVideoProvider(t: Tenant, videoProvider: 'BUNNY' | null) {
  const page = await platform<{ content: { id: string; slug: string }[] }>('GET', '/api/platform/tenants?size=200');
  const id = page.content.find((x) => x.slug === t.slug)?.id;
  if (!id) throw new Error(`institución ${t.slug} no encontrada`);
  await platform('PUT', `/api/platform/tenants/${id}/video-provider`, { videoProvider });
}

/** Institución a la que este spec asignó Bunny (la del worker, que comparten otros specs): vuelve al destino por defecto al terminar. */
let bunnyTenant: Tenant | undefined;

/** Bunny solo con permiso (ADR-0028): el superadmin se lo asigna a la institución del test. */
async function enableBunnyFor(t: Tenant) {
  bunnyTenant = t;
  await setVideoProvider(t, 'BUNNY');
}

test.afterEach(async () => {
  if (!bunnyTenant) return;
  const t = bunnyTenant;
  bunnyTenant = undefined;
  await setVideoProvider(t, null);
});

test.beforeAll(async () => {
  bunny = await startFakeBunnyApi();
  await platform('PUT', '/api/platform/settings/bunny', { libraryId: BUNNY.libraryId, apiKey: BUNNY.apiKey, tokenKey: BUNNY.tokenKey, readonlyKey: BUNNY.readonlyKey, cdnHost: BUNNY.cdnHost });
});

test.afterAll(async () => {
  try {
    await platform('PUT', '/api/platform/settings/bunny', { libraryId: '' });   // biblioteca en blanco = «sin configurar»
  } finally {
    await bunny?.close();
  }
});

async function call<T = unknown>(page: Page, method: string, path: string, body?: unknown): Promise<T> {
  return page.evaluate(async ({ method, path, body }) => {
    const res = await fetch(`/bff/${path}`, { method, headers: { 'content-type': 'application/json', accept: 'application/json' }, body: body === undefined ? undefined : JSON.stringify(body) });
    const text = await res.text();
    if (!res.ok) throw new Error(`${method} ${path} → ${res.status} ${text}`);
    return (text ? JSON.parse(text) : undefined) as T;
  }, { method, path, body });
}

/**
 * TUS de Bunny, su reproductor y su CDN simulados en la red del navegador (con CORS, como el Bunny real: lo comprobó la Task 1).
 * Nada sale a internet; los bytes van del navegador al TUS simulado, nunca al backend.
 */
async function stubBunnyNetwork(page: Page, received?: { bytes: number }) {
  const cors = { 'access-control-allow-origin': '*', 'access-control-allow-headers': '*', 'access-control-allow-methods': 'POST, PATCH, HEAD, OPTIONS',
    'access-control-expose-headers': 'Location, Upload-Offset, Upload-Length, Tus-Resumable', 'tus-resumable': '1.0.0' };
  await page.route('https://video.bunnycdn.com/tusupload**', async (route) => {
    const req = route.request();
    if (req.method() === 'OPTIONS') return route.fulfill({ status: 204, headers: cors });
    if (req.method() === 'POST') return route.fulfill({ status: 201, headers: { ...cors, location: 'https://video.bunnycdn.com/tusupload/e2e-upload' } });
    if (req.method() === 'PATCH') {
      const chunk = req.postDataBuffer()?.length ?? 0;
      if (received) received.bytes += chunk;
      return route.fulfill({ status: 204, headers: { ...cors, 'upload-offset': String(Number(req.headers()['upload-offset'] ?? 0) + chunk) } });
    }
    return route.fulfill({ status: 200, headers: { ...cors, 'upload-offset': '0' } });
  });
  await page.route('https://player.mediadelivery.net/**', (r) => r.fulfill({ status: 200, contentType: 'text/html', body: '<!doctype html><title>Reproductor</title>' }));
  await page.route(`https://${BUNNY.cdnHost}/**`, (r) => r.fulfill({ status: 404 }));
}

/** axe mide el contraste con el color ya compuesto: espera a que terminen los fundidos de entrada (animate-in). */
async function settled(page: Page) {
  await page.evaluate(() => Promise.race([
    Promise.all(document.getAnimations().filter((a) => a.effect?.getComputedTiming().iterations !== Infinity).map((a) => a.finished.catch(() => undefined))),
    new Promise((resolve) => setTimeout(resolve, 2000)),
  ]));
}

/** Publica desde el menú «Acciones» y espera la respuesta del PUT .../publication antes de seguir. */
async function publish(page: Page, menuLabel: string) {
  await page.getByRole('button', { name: menuLabel }).click();
  const saved = page.waitForResponse((res) => res.request().method() === 'PUT' && res.url().includes('/publication'));
  await page.getByRole('menuitem', { name: 'Publicar' }).click();
  expect((await saved).ok()).toBe(true);
}

async function loginAs(page: Page, t: Tenant, username: string) {
  await page.goto(`http://${t.host}/login`);
  await page.getByLabel(/Correo o usuario/).fill(username);
  await page.getByLabel(/^Contraseña/).fill(PASSWORD);
  await page.getByRole('button', { name: 'Entrar' }).click();
  await page.waitForURL(`http://${t.host}/`);
}


/** «Editar contenido» abre el editor por apartados; el archivo entra por el «Agregar» de «Recursos de aprendizaje» de «Unidad 1». */
async function addToUnit1Resources(page: Page) {
  await page.getByRole('button', { name: 'Editar contenido' }).click();
  await page.getByRole('button', { name: 'Agregar a «Recursos de aprendizaje» de «Unidad 1»' }).click();
}

/** La portada de la ficha es la rejilla de Unidades: el estudiante entra en «Unidad 1» y abre el recurso `title`. */
async function openResource(page: Page, courseId: string, title: RegExp) {
  await page.getByRole('link', { name: /Unidad 1/ }).click();
  await page.waitForURL(new RegExp(`/courses/${courseId}/units/[^/?]+`));
  await page.getByRole('region', { name: 'Recursos de aprendizaje' }).getByRole('button', { name: title }).click();
}

test('a teacher uploads a video straight to Bunny and a student plays it with a signed URL', async ({ page, browser, tenant }) => {
  const tus = { bytes: 0 };
  await enableBunnyFor(tenant);
  await stubBunnyNetwork(page, tus);
  await login(page, tenant);
  await page.goto(`http://${tenant.host}/courses`);
  const student = await call<{ user: { id: string } }>(page, 'POST', 'tenant/users',
    { username: 'alumna-video', email: `alumna-video@${tenant.slug}.test`, displayName: 'Alumna vídeo', password: PASSWORD, locale: 'es' });
  const course = await call<{ id: string }>(page, 'POST', 'tenant/courses', { shortName: 'VID101', fullName: 'Vídeo 101' });
  await call(page, 'POST', `tenant/courses/${course.id}/enrollments`, { userIds: [student.user.id], roleCode: 'student' });
  await call(page, 'POST', `tenant/courses/${course.id}/sections`, { title: 'Unidad 1' });

  await page.goto(`http://${tenant.host}/courses/${course.id}`);
  await addToUnit1Resources(page);
  await page.getByRole('menuitem', { name: 'Archivo' }).click();
  const dialog = page.getByRole('dialog');
  await expect(dialog).toBeVisible();
  const video = Buffer.alloc(64 * 1024, 1);
  await dialog.getByLabel(/^Archivo/).setInputFiles({ name: 'clase.mp4', mimeType: 'video/mp4', buffer: video });
  await expect(dialog.getByText(/Se subirá a la biblioteca de vídeo/)).toBeVisible();
  await dialog.getByRole('button', { name: 'Subir' }).click();
  await expect(dialog).toHaveCount(0);
  await expect(page.getByText('Procesando el vídeo…')).toBeVisible({ timeout: 30_000 });
  expect(tus.bytes).toBe(video.length);                       // el vídeo entero fue al TUS (simulado), no al backend
  await settled(page);
  await expectAccessible(page);

  // Bunny termina de codificar y avisa por webhook (firmado con la clave de solo lectura sobre el cuerpo exacto).
  const guid = [...bunny.videos.keys()].at(-1)!;
  expect(bunny.videos.get(guid)?.title).toBe('clase');
  bunny.finish(guid);
  const body = JSON.stringify({ VideoLibraryId: Number(BUNNY.libraryId), VideoGuid: guid, Status: 3 });
  const signature = createHmac('sha256', BUNNY.readonlyKey).update(body).digest('hex');
  const hook = await fetch(`${API}/api/webhooks/bunny-stream`, { method: 'POST', body, headers: { 'content-type': 'application/json',
    'x-bunnystream-signature': signature, 'x-bunnystream-signature-version': 'v1', 'x-bunnystream-signature-algorithm': 'hmac-sha256' } });
  expect(hook.status).toBe(200);
  // El sondeo de la subida (5-15 s) y el refresco de la lista (10 s) recogen el estado READY.
  await expect(page.getByText('Procesando el vídeo…')).toHaveCount(0, { timeout: 30_000 });
  await expect(page.getByText('Procesando', { exact: true })).toHaveCount(0, { timeout: 30_000 });

  await publish(page, 'Acciones de la unidad «Unidad 1»');
  await publish(page, 'Acciones de «clase»');

  const ctx = await browser.newContext();
  const phone = await ctx.newPage();
  await stubBunnyNetwork(phone);
  await loginAs(phone, tenant, 'alumna-video');
  await phone.goto(`http://${tenant.host}/courses/${course.id}`);
  await openResource(phone, course.id, /clase/);
  const frame = phone.locator('iframe[title="Vídeo: clase"]');
  await expect(frame).toBeVisible();
  await expect(frame).toHaveAttribute('src', new RegExp(`^https://player\\.mediadelivery\\.net/embed/${BUNNY.libraryId}/${guid}\\?token=[0-9a-f]{64}&expires=\\d+$`));
  await settled(phone);
  await expectAccessible(phone);
  await ctx.close();
});
