import type { Page } from '@playwright/test';
import { expectAccessible } from './a11y';
import { expect, login, test, type Tenant } from './fixtures';

const PASSWORD = 'ClaveUser123!';
const STORAGE = process.env.E2E_STORAGE_ORIGINS ?? 'http://localhost:9000';

async function call<T = unknown>(page: Page, method: string, path: string, body?: unknown): Promise<T> {
  return page.evaluate(async ({ method, path, body }) => {
    const res = await fetch(`/bff/${path}`, { method, headers: { 'content-type': 'application/json', accept: 'application/json' }, body: body === undefined ? undefined : JSON.stringify(body) });
    const text = await res.text();
    if (!res.ok) throw new Error(`${method} ${path} → ${res.status} ${text}`);
    return (text ? JSON.parse(text) : undefined) as T;
  }, { method, path, body });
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

/**
 * Un WebM real de ~1,5 s grabado en el propio navegador (MediaRecorder sobre un canvas). Chromium de Playwright no trae H.264, así que
 * un MP4 no se podría reproducir aquí; el camino MP4 lo cubren las pruebas de backend y de componentes (conflicto 5 del plan).
 */
async function recordWebm(page: Page): Promise<Buffer | null> {
  const b64 = await page.evaluate(async () => {
    if (typeof MediaRecorder === 'undefined' || !MediaRecorder.isTypeSupported('video/webm')) return null;
    const canvas = document.createElement('canvas');
    canvas.width = 160;
    canvas.height = 90;
    const ctx = canvas.getContext('2d')!;
    const rec = new MediaRecorder(canvas.captureStream(15), { mimeType: 'video/webm' });
    const chunks: Blob[] = [];
    rec.ondataavailable = (e) => { if (e.data.size) chunks.push(e.data); };
    const stopped = new Promise<void>((resolve) => { rec.onstop = () => resolve(); });
    let frame = 0;
    const timer = setInterval(() => { ctx.fillStyle = frame++ % 2 ? 'blue' : 'orange'; ctx.fillRect(0, 0, 160, 90); }, 66);
    rec.start(100);
    await new Promise((resolve) => setTimeout(resolve, 1500));
    clearInterval(timer);
    rec.stop();
    await stopped;
    const bytes = new Uint8Array(await new Blob(chunks, { type: 'video/webm' }).arrayBuffer());
    let s = '';
    for (const b of bytes) s += String.fromCharCode(b);
    return btoa(s);
  });
  return b64 ? Buffer.from(b64, 'base64') : null;
}

test('a teacher uploads a video straight to storage and a student plays it natively', async ({ page, browser, tenant }) => {
  await login(page, tenant);
  await page.goto(`http://${tenant.host}/courses`);
  const webm = await recordWebm(page);
  test.skip(!webm, 'MediaRecorder sin WebM en este navegador: no se puede generar el vídeo de prueba');
  const student = await call<{ user: { id: string } }>(page, 'POST', 'tenant/users',
    { username: 'alumna-s3', email: `alumna-s3@${tenant.slug}.test`, displayName: 'Alumna S3', password: PASSWORD, locale: 'es' });
  const course = await call<{ id: string }>(page, 'POST', 'tenant/courses', { shortName: 'S3V101', fullName: 'Vídeo S3 101' });
  await call(page, 'POST', `tenant/courses/${course.id}/enrollments`, { userIds: [student.user.id], roleCode: 'student' });
  await call(page, 'POST', `tenant/courses/${course.id}/sections`, { title: 'Unidad 1' });

  await page.goto(`http://${tenant.host}/courses/${course.id}`);
  await page.getByRole('button', { name: 'Agregar a «Unidad 1»' }).click();
  await page.getByRole('menuitem', { name: 'Archivo' }).click();
  const dialog = page.getByRole('dialog');
  await expect(dialog).toBeVisible();
  // Un .mov se rechaza antes de pedir nada (sin permiso de Bunny solo MP4/WebM).
  await dialog.getByLabel(/^Archivo/).setInputFiles({ name: 'clase.mov', mimeType: 'video/quicktime', buffer: Buffer.alloc(16, 1) });
  await expect(dialog.getByText(/Este formato de vídeo no se puede subir/)).toBeVisible();

  const putToStorage = page.waitForRequest((r) => r.method() === 'PUT' && r.url().startsWith(STORAGE));
  await dialog.getByLabel(/^Archivo/).setInputFiles({ name: 'clase.webm', mimeType: 'video/webm', buffer: webm! });
  await dialog.getByRole('button', { name: 'Subir' }).click();
  await expect(dialog).toHaveCount(0);
  expect((await putToStorage).url()).toContain('X-Amz-Signature');          // los bytes van directos al almacenamiento
  await expect(page.getByRole('progressbar')).toHaveCount(0, { timeout: 30_000 });
  await expect(page.getByText('Esperando la subida')).toHaveCount(0);
  await settled(page);
  await expectAccessible(page);

  await publish(page, 'Acciones de la sección «Unidad 1»');
  await publish(page, 'Acciones de «clase»');

  const ctx = await browser.newContext();
  const phone = await ctx.newPage();
  await loginAs(phone, tenant, 'alumna-s3');
  await phone.goto(`http://${tenant.host}/courses/${course.id}`);
  await phone.getByRole('button', { name: /clase/ }).click();
  const player = phone.getByLabel('Vídeo: clase');
  await expect(player).toBeVisible();
  const src = await player.getAttribute('src');
  expect(src).toMatch(new RegExp(`^${STORAGE.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')}/`));
  await expect.poll(() => player.evaluate((v: HTMLVideoElement) => v.readyState), { timeout: 15_000 }).toBeGreaterThan(0);
  const range = await phone.request.get(src!, { headers: { Range: 'bytes=0-15' } });
  expect(range.status()).toBe(206);                                          // streaming progresivo
  expect(range.headers()['content-type']).toBe('video/webm');
  await settled(phone);
  await expectAccessible(phone);
  await ctx.close();
});
