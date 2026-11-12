import type { Page } from '@playwright/test';
import { expectAccessible } from './a11y';
import { expect, hasStorage, login, NO_STORAGE_REASON, test, type Tenant } from './fixtures';
import { recordWebm } from './support/record-webm';

const PASSWORD = 'ClaveUser123!';
const STORAGE = process.env.E2E_STORAGE_ORIGINS?.split(/\s+/)[0] ?? '';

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

test('a teacher uploads a video straight to storage and a student plays it natively', async ({ page, browser, tenant }) => {
  test.skip(!hasStorage, NO_STORAGE_REASON);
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
  await addToUnit1Resources(page);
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

  await publish(page, 'Acciones de la unidad «Unidad 1»');
  await publish(page, 'Acciones de «clase»');

  const ctx = await browser.newContext();
  const phone = await ctx.newPage();
  await loginAs(phone, tenant, 'alumna-s3');
  await phone.goto(`http://${tenant.host}/courses/${course.id}`);
  await openResource(phone, course.id, /clase/);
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
