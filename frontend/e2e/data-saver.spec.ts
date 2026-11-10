import type { Browser, BrowserContext, Page } from '@playwright/test';
import { expect, login, test, type Tenant } from './fixtures';
import { buildCourseFixture, type CourseFixture } from './support/course-fixtures';
import { hydrated } from './support/site-helpers';

/**
 * Ahorro de datos (spec §3.5): con la cookie `av_ds=on` (o `Save-Data: on` sin cookie) ni vídeos ni imágenes de terceros se piden antes de un clic.
 * Los orígenes de YouTube se sirven simulados (la suite no debe depender de internet): las sumas de bytes miden, por tanto, lo que la propia
 * aplicación transfiere más el documento mínimo del reproductor, no el peso real de YouTube (que en modo normal se suma encima).
 */
test.describe.configure({ mode: 'serial' });
// Cada prueba hace login y recorre tres pantallas con el servidor de desarrollo (compilación en frío): el tope por defecto se queda corto.
test.setTimeout(90_000);

let fixture: CourseFixture;

test.beforeAll(async ({ browser, tenant }) => {
  test.setTimeout(90_000);
  const ctx = await browser.newContext();
  const page = await ctx.newPage();
  await login(page, tenant);
  fixture = await buildCourseFixture(page, browser, tenant, 'AHO101');
  await ctx.close();
});

async function stubYouTube(context: BrowserContext) {
  await context.route('https://www.youtube-nocookie.com/**', (r) => r.fulfill({ status: 200, contentType: 'text/html', body: '<!doctype html><title>Reproductor</title>' }));
  await context.route('https://i.ytimg.com/**', (r) => r.fulfill({ status: 404 }));
}

interface Medido { externos: string[]; terceros: number; bytes: number; iframes: number }

/** Recorre las tres pantallas y devuelve las peticiones de imagen/medio a otros orígenes, los bytes recibidos y los `iframe[src]` vistos (sin clics). */
async function recorrer(page: Page, t: Tenant): Promise<Medido> {
  const propio = `http://${t.host}`;
  const externos: string[] = [];
  let terceros = 0;
  const cuerpos: Promise<number>[] = [];
  page.on('request', (req) => {
    if (/^https?:/.test(req.url()) && !req.url().startsWith(propio)) terceros += 1;
    const tipo = req.resourceType();
    // El logotipo de la institución es identidad de marca, no contenido: se excluye por su URL.
    if ((tipo === 'image' || tipo === 'media') && !req.url().startsWith(propio) && !/logo/i.test(req.url())) externos.push(`${tipo} ${req.url()}`);
  });
  // Solo cuentan las peticiones terminadas (las de flujo continuo, como el HMR del servidor de desarrollo, nunca terminan); lo redirigido o abortado suma 0.
  page.on('requestfinished', (req) => {
    cuerpos.push(req.sizes().then((z) => Math.max(z.responseBodySize, 0) + Math.max(z.responseHeadersSize, 0)).catch(() => 0));
  });
  let iframes = 0;
  const rutas = ['/courses', `/courses/${fixture.courseId}`, `/courses/${fixture.courseId}/learn?item=${fixture.videoId}`];
  for (const ruta of rutas) {
    await page.goto(`${propio}${ruta}`);
    await page.getByRole('main').first().waitFor();
    // Con el servidor de desarrollo nunca hay «red en reposo» (HMR, sondeos): se espera a la hidratación y a que salgan las peticiones diferidas.
    await hydrated(page);
    await page.waitForTimeout(1_500);
    iframes += await page.locator('iframe[src]').count();
  }
  const bytes = (await Promise.all(cuerpos)).reduce((a, b) => a + b, 0);
  return { externos, terceros, bytes, iframes };
}

async function contexto(browser: Browser, t: Tenant, opciones: { cookie?: 'on' | 'off'; saveData?: boolean }) {
  const context = await browser.newContext({ ...(opciones.saveData ? { extraHTTPHeaders: { 'Save-Data': 'on' } } : {}) });
  if (opciones.cookie) await context.addCookies([{ name: 'av_ds', value: opciones.cookie, url: `http://${t.host}` }]);
  await stubYouTube(context);
  const page = await context.newPage();
  await login(page, t);
  return { context, page };
}

const totales: Record<string, number> = {};

test('con av_ds=on no hay reproductores ni imágenes de terceros antes de cualquier clic', async ({ browser, tenant }) => {
  const { context, page } = await contexto(browser, tenant, { cookie: 'on' });
  const medido = await recorrer(page, tenant);
  expect(medido.iframes, 'iframes con src sin haber pulsado «Cargar vídeo»').toBe(0);
  expect(medido.externos).toEqual([]);
  await expect(page.getByRole('button', { name: 'Cargar vídeo' })).toBeVisible();
  expect(medido.terceros, 'peticiones a otros orígenes con el ahorro activo').toBe(0);
  totales.activo = medido.bytes;
  await context.close();
});

test('sin cookie ni cabecera el vídeo se carga solo; se registran los bytes de las dos pasadas', async ({ browser, tenant }) => {
  const { context, page } = await contexto(browser, tenant, {});
  const medido = await recorrer(page, tenant);
  expect(medido.iframes, 'el reproductor de YouTube debe cargarse en modo normal').toBeGreaterThan(0);
  expect(medido.terceros, 'en modo normal el reproductor sí pide a YouTube').toBeGreaterThan(0);
  totales.normal = medido.bytes;
  await context.close();

  // Sin aserción sobre la diferencia: con el servidor de desarrollo la carga propia (JS sin minificar) pesa megabytes y los terceros van simulados.
  const resumen = `ahorro activo: ${totales.activo} B; modo normal: ${totales.normal} B (rutas /courses, ficha del curso y aula con el vídeo; Pixel 7, servidor de desarrollo, terceros simulados)`;
  test.info().annotations.push({ type: 'bytes', description: resumen });
  console.log(`[data-saver] ${resumen}`);
});

test('la cabecera Save-Data: on sin cookie activa el modo y muestra el aviso', async ({ browser, tenant }) => {
  const { context, page } = await contexto(browser, tenant, { saveData: true });
  await page.goto(`http://${tenant.host}/courses`);
  await expect(page.getByText('Ahorro de datos activo').first()).toBeVisible();
  await context.close();
});
