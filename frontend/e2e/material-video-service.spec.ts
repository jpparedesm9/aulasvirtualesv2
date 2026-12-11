import type { Page } from '@playwright/test';
import { expectAccessible } from './a11y';
import { apiBaseUrl as API, expect, login, test, type Tenant } from './fixtures';
import { signWebhook, startFakeVideoServiceApi, VIDEO_SERVICE, type FakeVideoServiceApi } from './support/fake-video-service-api';
import { recordWebm } from './support/record-webm';

const PLATFORM_EMAIL = process.env.E2E_PLATFORM_EMAIL;
const PLATFORM_PASSWORD = process.env.E2E_PLATFORM_PASSWORD;
const PASSWORD = 'ClaveUser123!';

test.skip(!PLATFORM_EMAIL || !PLATFORM_PASSWORD, 'Necesita E2E_PLATFORM_EMAIL/E2E_PLATFORM_PASSWORD para configurar el servicio de vídeo');
// Once configured, the service is the default destination of ALL institutions: playwright.config runs this in its own project, after
// the other specs (which upload to S3), and here in series.
test.describe.configure({ mode: 'serial' });

let service: FakeVideoServiceApi;

/** Platform API of the development backend as the super administrator (host localhost = platform). */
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
  // http is only valid on loopback (the validator accepts it); delivery is https and the spec serves it with page.route. No analysis.
  const view = await platform<{ configured: boolean; deliveryOrigin: string }>('PUT', '/api/platform/settings/video-service', {
    apiBaseUrl: service.url, apiKey: VIDEO_SERVICE.apiKey, analysis: 'off',
  });
  expect(view.configured).toBe(true);
  expect(view.deliveryOrigin).toBe(VIDEO_SERVICE.deliveryOrigin);
});

test.afterAll(async () => {
  try {
    // Without URLs the service becomes «not configured» and the default destination goes back to S3 for the other specs. Blank secrets are
    // kept (that is how the API works) and project_id cannot be cleared once VIDEO_SERVICE videos exist: it stays (a test constant).
    const view = await platform<{ configured: boolean }>('PUT', '/api/platform/settings/video-service', { apiBaseUrl: '', analysis: '' });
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

/** The embedded player (https, delivery origin) is served by the fake: `/embed/{vid}` → `fake/delivery/embed/{vid}`. */
async function stubDelivery(page: Page, embeds?: string[]) {
  await page.route(`${VIDEO_SERVICE.deliveryOrigin}/**`, async (route) => {
    const u = new URL(route.request().url());
    if (!u.pathname.startsWith('/embed/')) return route.fulfill({ status: 404 });
    embeds?.push(route.request().url());
    return route.fulfill({ response: await route.fetch({ url: `${service.url}/delivery${u.pathname}` }) });
  });
}

/** axe measures contrast with the composed colour: waits for the entry fades to finish. */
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

/** Service notification signed like the service does: HMAC-SHA256 over the raw `ts + "." + body` with the webhook secret. */
async function postWebhook(event: string, videoId: string) {
  const body = service.webhookBody(videoId, event);
  const ts = Math.floor(Date.now() / 1000);
  return fetch(`${API}/api/webhooks/video-service`, { method: 'POST', body, headers: { 'content-type': 'application/json',
    'x-video-event': event, 'x-video-timestamp': String(ts), 'x-video-signature': signWebhook(VIDEO_SERVICE.webhookSecret, ts, body) } });
}


/** «Editar contenido» opens the editor by blocks; the file goes in through the «Agregar» of «Recursos de aprendizaje» in «Unidad 1». */
async function addToUnit1Resources(page: Page) {
  await page.getByRole('button', { name: 'Editar contenido' }).click();
  await page.getByRole('button', { name: 'Agregar a «Recursos de aprendizaje» de «Unidad 1»' }).click();
}

/** The course home is the grid of units: the student enters «Unidad 1» and opens the resource `title`. */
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
  // Default destination with the service configured and no provider assigned to the institution (spec §3.2).
  const quota = await call<{ videoProvider: string }>(page, 'GET', `tenant/courses/${course.id}/material/quota`);
  expect(quota.videoProvider).toBe('VIDEO_SERVICE');
  await call(page, 'POST', `tenant/courses/${course.id}/enrollments`, { userIds: [student.user.id], roleCode: 'student' });
  await call(page, 'POST', `tenant/courses/${course.id}/sections`, { title: 'Unidad 1' });

  await page.goto(`http://${tenant.host}/courses/${course.id}`);
  await addToUnit1Resources(page);
  await page.getByRole('menuitem', { name: 'Archivo' }).click();
  const dialog = page.getByRole('dialog');
  await expect(dialog).toBeVisible();
  // The bytes go from the browser to the fake «bucket» (CSP connect-src from VIDEO_SERVICE_ORIGINS), never to the backend.
  const putToBucket = page.waitForResponse((r) => r.request().method() === 'PUT' && r.url().startsWith(`${service.url}/bucket/`));
  await dialog.getByLabel(/^Archivo/).setInputFiles({ name: 'clase.webm', mimeType: 'video/webm', buffer: webm! });
  await dialog.getByRole('button', { name: 'Subir' }).click();
  const put = await putToBucket;
  expect(put.status()).toBe(200);
  expect(put.request().headers()['content-type']).toBe('video/webm');  // exactly the signed Content-Type of the ticket
  await expect(dialog).toHaveCount(0);

  const [video] = [...service.videos.values()];
  expect(video).toBeDefined();
  expect(video!.title).toBe('clase');
  expect(video!.uploadedBytes).toBe(webm!.length);
  // complete → 202 processing: the row shows the processing (upload done, the service transcodes).
  await expect.poll(() => service.videos.get(video!.id)?.status, { timeout: 30_000 }).toBe('processing');
  await expect(page.getByRole('progressbar')).toHaveCount(0, { timeout: 30_000 });
  await expect(page.getByText('Procesando', { exact: true }).or(page.getByText('Procesando el vídeo…')).first()).toBeVisible({ timeout: 30_000 });
  await settled(page);
  await expectAccessible(page);

  // The service finishes and notifies by webhook (the scheduled PT2M poll is too slow for e2e): the backend rereads the video via API.
  service.setStatus(video!.id, 'ready', 60, webm!.length);   // the same duration the fake player announces (the server clamps the position to it)
  // The backend ignores notifications for a video read < 10 s ago (WEBHOOK_DEBOUNCE, right after complete): resent until it rereads READY.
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

  // The fake player starts by itself and emits `timeupdate` every second; pausing it (inside the iframe) sends the heartbeat.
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
  expect(saved.position).toBe(sent.position);                          // progress recorded on the server

  await settled(phone);
  await expectAccessible(phone);
  await ctx.close();
});

test('an editor requests the transcription of a video uploaded without analysis and sees «Transcribiendo…» then «Transcrito»', async ({ page, tenant }) => {
  // With `analysis: 'off'` (beforeAll) the upload asks for no analysis: the video ends READY with `analysisStatus = none`.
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

  // «Transcribir»: asks for the analysis (without `reanalyze`) and the row moves to «Transcribiendo…» without reloading.
  const row = page.locator('[data-item-id]').filter({ hasText: 'charla' });
  await row.getByRole('button', { name: 'Transcribir' }).click();
  await expect(row.getByText('Transcribiendo…')).toBeVisible();
  await expect(row.getByRole('button', { name: 'Transcribir' })).toHaveCount(0);
  expect(video.analysisRequests).toEqual([{ reanalyze: false }]);
  expect(service.videos.get(video.id)?.analysis?.status).toBe('queued');

  // The service finishes and notifies; the periodic backend ingestion (`app.media.videoservice.knowledge-delay`, 1 min by default) publishes the knowledge and the badge changes by itself (10 s poll).
  service.finishAnalysis(video.id);
  await expect(async () => {
    expect((await postWebhook('video.analysis_ready', video.id)).status).toBe(200);
    expect((await current())?.analysisStatus).toBe('ready');
  }).toPass({ intervals: [3_000], timeout: 40_000 });
  await expect(row.getByText('Transcrito', { exact: true })).toBeVisible({ timeout: 3.5 * 60_000 });
  await expect(row.getByText('Transcribiendo…')).toHaveCount(0);
});
