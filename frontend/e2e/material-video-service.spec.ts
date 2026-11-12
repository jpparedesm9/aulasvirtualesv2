import type { Page } from '@playwright/test';
import { expectAccessible } from './a11y';
import { apiBaseUrl as API, expect, login, test, type Tenant } from './fixtures';
import { signWebhook, startFakeVideoServiceApi, VIDEO_SERVICE, type FakeVideoServiceApi } from './support/fake-video-service-api';
import { recordWebm } from './support/record-webm';

const PLATFORM_EMAIL = process.env.E2E_PLATFORM_EMAIL;
const PLATFORM_PASSWORD = process.env.E2E_PLATFORM_PASSWORD;
const PASSWORD = 'ClaveUser123!';

test.skip(!PLATFORM_EMAIL || !PLATFORM_PASSWORD, 'Necesita E2E_PLATFORM_EMAIL/E2E_PLATFORM_PASSWORD para configurar el servicio de vídeo');
// Con el servicio configurado es el destino por defecto de TODAS las instituciones: playwright.config lo corre en su propio proyecto,
// después del resto de specs (que suben a S3/Bunny), y aquí en serie.
test.describe.configure({ mode: 'serial' });

let service: FakeVideoServiceApi;

/** API de plataforma del backend de desarrollo como el superadministrador (host localhost = plataforma). */
async function platform<T = unknown>(method: string, path: string, body?: unknown): Promise<T> {
  const auth = await fetch(`${API}/api/auth/login`, { method: 'POST', headers: { 'content-type': 'application/json' },
    body: JSON.stringify({ login: PLATFORM_EMAIL, password: PLATFORM_PASSWORD }) });
  if (!auth.ok) throw new Error(`login de plataforma → ${auth.status}`);
  const { accessToken } = (await auth.json()) as { accessToken: string };
  const res = await fetch(`${API}${path}`, { method, headers: { 'content-type': 'application/json', authorization: `Bearer ${accessToken}` }, body: body ? JSON.stringify(body) : undefined });
  if (!res.ok) throw new Error(`${method} ${path} → ${res.status} ${await res.text()}`);
  const text = await res.text();
  return (text ? JSON.parse(text) : undefined) as T;
}

test.beforeAll(async () => {
  service = await startFakeVideoServiceApi();
  // http solo vale en loopback (el validador lo admite); la entrega es https y el spec la sirve con page.route. Sin análisis.
  const view = await platform<{ configured: boolean; deliveryOrigin: string }>('PUT', '/api/platform/settings/video-service', {
    apiBaseUrl: service.url, deliveryBaseUrl: VIDEO_SERVICE.deliveryOrigin, projectId: VIDEO_SERVICE.projectId, apiKey: VIDEO_SERVICE.apiKey,
    playbackSecret: VIDEO_SERVICE.playbackSecret, webhookSecret: VIDEO_SERVICE.webhookSecret, analysis: 'off',
  });
  expect(view.configured).toBe(true);
  expect(view.deliveryOrigin).toBe(VIDEO_SERVICE.deliveryOrigin);
});

test.afterAll(async () => {
  try {
    // Sin URLs el servicio queda «sin configurar» y el destino por defecto vuelve a S3 para los demás specs. Los secretos en blanco se
    // conservan (así es la API) y el project_id no se puede vaciar con vídeos VIDEO_SERVICE creados: se deja (es una constante de prueba).
    const view = await platform<{ configured: boolean }>('PUT', '/api/platform/settings/video-service', { apiBaseUrl: '', deliveryBaseUrl: '', analysis: '' });
    expect(view.configured).toBe(false);
  } finally {
    await service?.close();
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

/** El reproductor incrustado (https, origen de entrega) lo sirve el fake: `/embed/{vid}` → `fake/delivery/embed/{vid}`. */
async function stubDelivery(page: Page, embeds?: string[]) {
  await page.route(`${VIDEO_SERVICE.deliveryOrigin}/**`, async (route) => {
    const u = new URL(route.request().url());
    if (!u.pathname.startsWith('/embed/')) return route.fulfill({ status: 404 });
    embeds?.push(route.request().url());
    return route.fulfill({ response: await route.fetch({ url: `${service.url}/delivery${u.pathname}` }) });
  });
}

/** axe mide el contraste con el color ya compuesto: espera a que terminen los fundidos de entrada. */
async function settled(page: Page) {
  await page.evaluate(() => Promise.race([
    Promise.all(document.getAnimations().filter((a) => a.effect?.getComputedTiming().iterations !== Infinity).map((a) => a.finished.catch(() => undefined))),
    new Promise((resolve) => setTimeout(resolve, 2000)),
  ]));
}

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

/** Aviso del servicio firmado como él: HMAC-SHA256 sobre `ts + "." + cuerpo` crudo con el secreto de webhooks. */
async function postWebhook(event: string, videoId: string) {
  const body = service.webhookBody(videoId, event);
  const ts = Math.floor(Date.now() / 1000);
  return fetch(`${API}/api/webhooks/video-service`, { method: 'POST', body, headers: { 'content-type': 'application/json',
    'x-video-event': event, 'x-video-timestamp': String(ts), 'x-video-signature': signWebhook(VIDEO_SERVICE.webhookSecret, ts, body) } });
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

test('a teacher uploads a video to the video service and a student plays it in the embedded player', async ({ page, browser, tenant }) => {
  await login(page, tenant);
  await page.goto(`http://${tenant.host}/courses`);
  const webm = await recordWebm(page);
  test.skip(!webm, 'MediaRecorder sin WebM en este navegador: no se puede generar el vídeo de prueba');
  const student = await call<{ user: { id: string } }>(page, 'POST', 'tenant/users',
    { username: 'alumna-vs', email: `alumna-vs@${tenant.slug}.test`, displayName: 'Alumna servicio', password: PASSWORD, locale: 'es' });
  const course = await call<{ id: string }>(page, 'POST', 'tenant/courses', { shortName: 'VS101', fullName: 'Servicio de vídeo 101' });
  // Destino por defecto con el servicio configurado y la institución sin proveedor asignado (spec §3.2).
  const quota = await call<{ videoProvider: string }>(page, 'GET', `tenant/courses/${course.id}/material/quota`);
  expect(quota.videoProvider).toBe('VIDEO_SERVICE');
  await call(page, 'POST', `tenant/courses/${course.id}/enrollments`, { userIds: [student.user.id], roleCode: 'student' });
  await call(page, 'POST', `tenant/courses/${course.id}/sections`, { title: 'Unidad 1' });

  await page.goto(`http://${tenant.host}/courses/${course.id}`);
  await addToUnit1Resources(page);
  await page.getByRole('menuitem', { name: 'Archivo' }).click();
  const dialog = page.getByRole('dialog');
  await expect(dialog).toBeVisible();
  // Los bytes van del navegador al «bucket» del fake (CSP connect-src por VIDEO_SERVICE_ORIGINS), nunca al backend.
  const putToBucket = page.waitForResponse((r) => r.request().method() === 'PUT' && r.url().startsWith(`${service.url}/bucket/`));
  await dialog.getByLabel(/^Archivo/).setInputFiles({ name: 'clase.webm', mimeType: 'video/webm', buffer: webm! });
  await dialog.getByRole('button', { name: 'Subir' }).click();
  const put = await putToBucket;
  expect(put.status()).toBe(200);
  expect(put.request().headers()['content-type']).toBe('video/webm');  // exactamente el Content-Type firmado del ticket
  await expect(dialog).toHaveCount(0);

  const [video] = [...service.videos.values()];
  expect(video).toBeDefined();
  expect(video!.title).toBe('clase');
  expect(video!.uploadedBytes).toBe(webm!.length);
  // complete → 202 processing: la fila muestra el procesado (subida terminada, el servicio transcodifica).
  await expect.poll(() => service.videos.get(video!.id)?.status, { timeout: 30_000 }).toBe('processing');
  await expect(page.getByRole('progressbar')).toHaveCount(0, { timeout: 30_000 });
  await expect(page.getByText('Procesando', { exact: true }).or(page.getByText('Procesando el vídeo…')).first()).toBeVisible({ timeout: 30_000 });
  await settled(page);
  await expectAccessible(page);

  // El servicio termina y avisa por webhook (el sondeo programado de PT2M es demasiado lento para el e2e): el backend relee el vídeo por API.
  service.setStatus(video!.id, 'ready', 60, webm!.length);   // la misma duración que anuncia el reproductor simulado (el servidor acota la posición a ella)
  // El backend ignora avisos de un vídeo leído hace < 10 s (WEBHOOK_DEBOUNCE, justo tras el complete): se reenvía hasta que relee READY.
  type Material = { sections: { items: { title: string; video?: { status: string } | null }[] }[] };
  const status = async () => (await call<Material>(page, 'GET', `tenant/courses/${course.id}/material`))
    .sections.flatMap((s) => s.items).find((i) => i.title === 'clase')?.video?.status;
  await expect(async () => {
    const hook = await postWebhook('video.ready', video!.id);
    expect(hook.status).toBe(200);
    expect(await status()).toBe('READY');
  }).toPass({ intervals: [3_000], timeout: 40_000 });
  await expect(page.getByText('Procesando el vídeo…')).toHaveCount(0, { timeout: 30_000 });
  await expect(page.getByText('Procesando', { exact: true })).toHaveCount(0, { timeout: 30_000 });

  await publish(page, 'Acciones de la unidad «Unidad 1»');
  await publish(page, 'Acciones de «clase»');

  const ctx = await browser.newContext();
  const phone = await ctx.newPage();
  const embeds: string[] = [];
  await stubDelivery(phone, embeds);
  await loginAs(phone, tenant, 'alumna-vs');
  await phone.goto(`http://${tenant.host}/courses/${course.id}`);
  const beat = phone.waitForResponse((r) => r.request().method() === 'PUT' && /\/items\/[^/]+\/progress$/.test(new URL(r.url()).pathname));
  await openResource(phone, course.id, /clase/);
  const frame = phone.locator('iframe[title="Vídeo: clase"]');
  await expect(frame).toBeVisible();
  const escapedOrigin = VIDEO_SERVICE.deliveryOrigin.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
  await expect(frame).toHaveAttribute('src', new RegExp(`^${escapedOrigin}/embed/${video!.id}\\?t=${VIDEO_SERVICE.projectId}\\.\\d+\\.[0-9a-f]{64}&progress=5`));
  expect(embeds).toHaveLength(1);

  // El reproductor simulado arranca solo y emite `timeupdate` cada segundo; al pausarlo (dentro del iframe) se envía el latido.
  const player = phone.frameLocator('iframe[title="Vídeo: clase"]');
  await expect.poll(async () => Number(await player.locator('#time').textContent()), { timeout: 15_000 }).toBeGreaterThanOrEqual(3);
  await player.getByRole('button', { name: 'Pausar' }).click();
  const res = await beat;
  expect(res.ok()).toBe(true);
  const sent = res.request().postDataJSON() as { deltaSeconds: number; position: number; duration?: number };
  expect(sent.position).toBeGreaterThanOrEqual(3);
  expect(sent.deltaSeconds).toBeGreaterThan(0);
  expect(sent.duration).toBe(60);
  const saved = (await res.json()) as { position?: number };
  expect(saved.position).toBe(sent.position);                          // progreso registrado en el servidor

  await settled(phone);
  await expectAccessible(phone);
  await ctx.close();
});

test('an editor requests the transcription of a video uploaded without analysis and sees «Transcribiendo…» then «Transcrito»', async ({ page, tenant }) => {
  // Con `analysis: 'off'` (beforeAll) la subida no pide análisis: el vídeo queda READY con `analysisStatus = none`.
  test.setTimeout(5 * 60_000);
  await login(page, tenant);
  await page.goto(`http://${tenant.host}/courses`);
  const webm = await recordWebm(page);
  test.skip(!webm, 'MediaRecorder sin WebM en este navegador: no se puede generar el vídeo de prueba');
  const course = await call<{ id: string }>(page, 'POST', 'tenant/courses', { shortName: 'VS102', fullName: 'Transcripción 102' });
  await call(page, 'POST', `tenant/courses/${course.id}/sections`, { title: 'Unidad 1' });

  await page.goto(`http://${tenant.host}/courses/${course.id}`);
  await addToUnit1Resources(page);
  await page.getByRole('menuitem', { name: 'Archivo' }).click();
  const dialog = page.getByRole('dialog');
  const known = new Set(service.videos.keys());
  await dialog.getByLabel(/^Archivo/).setInputFiles({ name: 'charla.webm', mimeType: 'video/webm', buffer: webm! });
  await dialog.getByRole('button', { name: 'Subir' }).click();
  await expect(dialog).toHaveCount(0);
  const video = [...service.videos.values()].find((v) => !known.has(v.id))!;
  expect(video).toBeDefined();
  expect(video.analysis).toBeNull();
  await expect.poll(() => service.videos.get(video.id)?.status, { timeout: 30_000 }).toBe('processing');
  service.setStatus(video.id, 'ready', 60, webm!.length);
  type Material = { sections: { items: { title: string; video?: { status: string; analysisStatus?: string | null; hasKnowledge?: boolean } | null }[] }[] };
  const current = async () => (await call<Material>(page, 'GET', `tenant/courses/${course.id}/material`)).sections.flatMap((s) => s.items).find((i) => i.title === 'charla')?.video;
  await expect(async () => {
    expect((await postWebhook('video.ready', video.id)).status).toBe(200);
    expect((await current())?.status).toBe('READY');
  }).toPass({ intervals: [3_000], timeout: 40_000 });
  expect((await current())?.analysisStatus).toBe('none');

  // «Transcribir»: pide el análisis (sin `reanalyze`) y la fila pasa a «Transcribiendo…» sin recargar.
  const row = page.locator('[data-item-id]').filter({ hasText: 'charla' });
  await row.getByRole('button', { name: 'Transcribir' }).click();
  await expect(row.getByText('Transcribiendo…')).toBeVisible();
  await expect(row.getByRole('button', { name: 'Transcribir' })).toHaveCount(0);
  expect(video.analysisRequests).toEqual([{ reanalyze: false }]);
  expect(service.videos.get(video.id)?.analysis?.status).toBe('queued');

  // El servicio termina y avisa; la ingesta periódica del backend (`app.media.videoservice.knowledge-delay`, 1 min por defecto) publica el conocimiento y la insignia cambia sola (sondeo de 10 s).
  service.finishAnalysis(video.id);
  await expect(async () => {
    expect((await postWebhook('video.analysis_ready', video.id)).status).toBe(200);
    expect((await current())?.analysisStatus).toBe('ready');
  }).toPass({ intervals: [3_000], timeout: 40_000 });
  await expect(row.getByText('Transcrito', { exact: true })).toBeVisible({ timeout: 3.5 * 60_000 });
  await expect(row.getByText('Transcribiendo…')).toHaveCount(0);
});
