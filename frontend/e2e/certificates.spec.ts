import type { Browser, BrowserContext, Page } from '@playwright/test';
import { expectAccessible } from './a11y';
import { apiBaseUrl, expect, login, test, type Tenant } from './fixtures';
import { addSections, buildCourseFixture, type SectionsFixture } from './support/course-fixtures';
import { call, hydrated, hydratedControl, loginAs, revalidate, unique, visitor } from './support/site-helpers';

/**
 * Certificados del curso (entrega 1), de punta a punta: el profesor activa la participación con visto bueno, la estudiante ve qué le falta,
 * el profesor da el visto bueno y la estudiante ve que ya cumple; una docente restringida a su paralelo no ve a la del otro.
 * La API prepara los datos (curso, paralelos, avance de la estudiante) y el navegador recorre lo que cada paso prueba.
 */
const abiertos: BrowserContext[] = [];
async function abrir(browser: Browser): Promise<BrowserContext> {
  const ctx = await browser.newContext();
  abiertos.push(ctx);
  return ctx;
}

async function pageAs(browser: Browser, tenant: Tenant, username: string): Promise<Page> {
  const page = await (await abrir(browser)).newPage();
  await loginAs(page, tenant, username);
  await page.waitForURL(`http://${tenant.host}/`);
  return page;
}

/**
 * La vista previa del PDF tiene que pintarse de verdad en Chromium, no quedar en el marcador de «contenido bloqueado» que deja `object-src 'none'`
 * (Ruling 8). El visor de PDF de Chromium es una extensión interna: monta su propio marco `chrome-extension://…` dentro del `<iframe>` y, si la CSP del
 * documento lo permite, carga ahí el complemento del PDF (`<embed type="application/x-google-chrome-pdf">`). Un visor bloqueado deja el marco sin ese
 * complemento o muestra la página de error. Hace falta un Chromium con visor de PDF (no el «headless shell» de Playwright): véase `E2E_CHROMIUM` en frontend/README.md.
 */
async function expectPdfRenders(page: Page): Promise<void> {
  // El «headless shell» que Playwright usa por defecto no trae visor de PDF: allí no hay nada que comprobar (se anota en el informe).
  if (!(await page.evaluate(() => navigator.pdfViewerEnabled))) {
    test.info().annotations.push({ type: 'vista previa del PDF', description: 'Chromium sin visor de PDF (headless shell): no se pudo comprobar; use E2E_CHROMIUM con un Chromium completo' });
    return;
  }
  await expect.poll(async () => {
    const viewer = page.frames().find((f) => f.url().startsWith('chrome-extension://'));
    if (!viewer) return `sin visor; marcos: ${page.frames().map((f) => f.url()).join(' | ')}`;
    const state = await viewer.evaluate(() => {
      // El visor es un componente web con «shadow DOM»: se busca el complemento del PDF en todos los niveles.
      const deep = (root: ParentNode): Element | null => {
        const hit = root.querySelector('embed');
        if (hit) return hit;
        for (const el of Array.from(root.querySelectorAll('*'))) { const found = el.shadowRoot ? deep(el.shadowRoot) : null; if (found) return found; }
        return null;
      };
      return { embed: deep(document)?.getAttribute('type') ?? null, blocked: /bloquead|blocked/i.test(document.body?.innerText ?? '') };
    }).catch((e: unknown) => ({ error: String(e) }));
    return JSON.stringify(state);
  }, { timeout: 20_000, message: 'el visor de PDF de Chromium no pintó la vista previa (¿bloqueado por object-src?)' }).toMatch(/"embed":"application\/(x-google-chrome-pdf|pdf)","blocked":false/);
}

const PLATFORM_EMAIL = process.env.E2E_PLATFORM_EMAIL;
const PLATFORM_PASSWORD = process.env.E2E_PLATFORM_PASSWORD;

/** API de la consola de plataforma como el superadministrador (host del backend = plataforma), como en material-video-service.spec.ts. */
async function platform(method: string, path: string): Promise<void> {
  const auth = await fetch(`${apiBaseUrl}/api/auth/login`, { method: 'POST', headers: { 'content-type': 'application/json' },
    body: JSON.stringify({ login: PLATFORM_EMAIL, password: PLATFORM_PASSWORD }) });
  if (!auth.ok) throw new Error(`login de plataforma → ${auth.status}`);
  const { accessToken } = (await auth.json()) as { accessToken: string };
  const res = await fetch(`${apiBaseUrl}${path}`, { method, headers: { authorization: `Bearer ${accessToken}` } });
  if (!res.ok) throw new Error(`${method} ${path} → ${res.status} ${await res.text()}`);
}

/** Id de la institución por la API pública del tenant (como maintenance.spec.ts). */
async function tenantId(tenant: Tenant): Promise<string> {
  const res = await fetch(`${apiBaseUrl}/api/public/tenant`, { headers: { 'X-Forwarded-Host': tenant.host, 'X-Proxy-Token': process.env.BFF_PROXY_TOKEN ?? 'dev-proxy-token' } });
  if (!res.ok) throw new Error(`tenant → ${res.status} ${await res.text()}`);
  return ((await res.json()) as { id: string }).id;
}

async function certificatesPage(page: Page, host: string, courseId: string): Promise<void> {
  await page.goto(`http://${host}/courses/${courseId}/certificates`);
  await hydrated(page);
}

test.describe('certificados del curso', () => {
  test.afterEach(async () => { await Promise.all(abiertos.splice(0).map((c) => c.close().catch(() => undefined))); });

  test('configuración, avance de la estudiante, visto bueno y paralelos', async ({ browser, tenant }) => {
    test.setTimeout(240_000);
    const admin = await (await abrir(browser)).newPage();
    await login(admin, tenant);
    const tag = unique('C');
    const fx: SectionsFixture = await addSections(admin, browser, tenant, await buildCourseFixture(admin, browser, tenant, tag.toUpperCase()), tag.toUpperCase());
    // Con los paralelos separados, la docente sin edición (paralelo A) solo ve a las estudiantes del A; el profesor sin paralelo las ve todas.
    await call(admin, 'PUT', `tenant/courses/${fx.courseId}/groups/mode`, { mode: 'SEPARATE' });

    // 1. El profesor entra por «Gestionar» → «Certificados» y activa la participación con visto bueno.
    const teacher = await pageAs(browser, tenant, fx.teacherUsername);
    await teacher.goto(`http://${tenant.host}/courses/${fx.courseId}`);
    await hydrated(teacher);
    const manage = teacher.getByRole('button', { name: 'Gestionar' });
    await hydratedControl(manage);
    await manage.click();
    await teacher.getByRole('menuitem', { name: 'Certificados' }).click();
    await teacher.waitForURL(`**/courses/${fx.courseId}/certificates`);
    await expect(teacher.getByRole('heading', { name: 'Certificados' }).first()).toBeVisible();
    const participation = teacher.getByRole('checkbox', { name: 'Certificado de participación' });
    await hydratedControl(participation);
    await participation.setChecked(true);
    await teacher.getByRole('checkbox', { name: 'Exigir visto bueno del instructor' }).setChecked(true);
    await teacher.getByRole('button', { name: 'Guardar configuración' }).click();
    await expect(teacher.getByText('Configuración guardada.')).toBeVisible();
    // Fixture: un enlace, un vídeo y una tarea, todos obligatorios por defecto.
    await expect(teacher.getByText('3 ítems obligatorios')).toBeVisible();

    // 2. La estudiante del paralelo A ve qué le falta.
    const student = await pageAs(browser, tenant, fx.studentUsername);
    await student.goto(`http://${tenant.host}/courses/${fx.courseId}`);
    await hydrated(student);
    const card = student.getByRole('region', { name: 'Tu certificado' });
    await expect(card.getByText(/^Te falta completar:/)).toBeVisible();
    // La tarea ya entregada cuenta como completada; faltan el enlace y el vídeo.
    await expect(card.getByText('1 de 3 ítems obligatorios')).toBeVisible();
    await expect(card.getByText('Te falta completar: Lectura, Clase grabada')).toBeVisible();

    // 3. Completa los obligatorios: ahora solo falta el visto bueno.
    for (const itemId of [fx.linkId, fx.videoId]) await call(student, 'POST', `tenant/courses/${fx.courseId}/items/${itemId}/progress/complete`);
    await student.reload();
    await hydrated(student);
    await expect(student.getByRole('region', { name: 'Tu certificado' }).getByText('Cumples los requisitos; falta el visto bueno del instructor.')).toBeVisible();

    // 4. El profesor filtra «Falta visto bueno», marca a la estudiante y da el visto bueno.
    await certificatesPage(teacher, tenant.host, fx.courseId);
    const stateFilter = teacher.getByRole('combobox', { name: 'Estado' });
    await hydratedControl(stateFilter);
    await stateFilter.click();
    await teacher.getByRole('option', { name: 'Falta visto bueno' }).click();
    const rowA = teacher.getByRole('row', { name: new RegExp(`Persona ${fx.studentUsername}`) });
    await expect(rowA).toBeVisible();
    await expect(teacher.getByRole('row', { name: new RegExp(`Persona ${fx.studentBUsername}`) })).toHaveCount(0);
    await expectAccessible(teacher);
    await teacher.getByRole('checkbox', { name: `Seleccionar a Persona ${fx.studentUsername}` }).check();
    await teacher.getByRole('button', { name: 'Dar visto bueno' }).click();
    // La única fila del filtro sale de la lista al quedar con visto bueno y la confirmación se anuncia aunque la lista quede vacía.
    await expect(rowA).toHaveCount(0);
    await expect(teacher.getByRole('status').filter({ hasText: 'Visto bueno actualizado a 1 estudiante.' })).toBeVisible();
    await expect(teacher.getByText('Ningún estudiante coincide con los filtros.')).toBeVisible();
    await stateFilter.click();
    await teacher.getByRole('option', { name: 'Cumple' }).click();
    await expect(rowA.getByText('Sí')).toBeVisible();

    // 5. La estudiante ya cumple.
    await student.reload();
    await hydrated(student);
    await expect(student.getByRole('region', { name: 'Tu certificado' }).getByText('Ya cumples los requisitos del certificado de participación.')).toBeVisible();
    await expectAccessible(student);

    // 6a. Sin filtro, el profesor sin paralelo ve a las dos estudiantes: así «no ve a la del B» de la docente restringida no es vacío.
    await stateFilter.click();
    await teacher.getByRole('option', { name: 'Todos los estados' }).click();
    await expect(teacher.getByRole('row', { name: new RegExp(`Persona ${fx.studentUsername}`) })).toBeVisible();
    await expect(teacher.getByRole('row', { name: new RegExp(`Persona ${fx.studentBUsername}`) })).toBeVisible();

    // 6. La docente sin edición, del paralelo A, no ve a la estudiante del B (y sí a la del A).
    const assistant = await pageAs(browser, tenant, fx.assistantUsername);
    await certificatesPage(assistant, tenant.host, fx.courseId);
    await expect(assistant.getByText('Ves solo a los estudiantes de tus paralelos.')).toBeVisible();
    await expect(assistant.getByRole('row', { name: new RegExp(`Persona ${fx.studentUsername}`) })).toBeVisible();
    await expect(assistant.getByRole('row', { name: new RegExp(`Persona ${fx.studentBUsername}`) })).toHaveCount(0);
    // Sin curso:update no configura: la configuración se lee, no se edita.
    await expect(assistant.getByRole('button', { name: 'Guardar configuración' })).toHaveCount(0);
  });

  test('plantilla, emisión automática, descarga, verificación pública, revocación y «Emitir a todos»', async ({ browser, tenant }) => {
    test.setTimeout(360_000);
    const admin = await (await abrir(browser)).newPage();
    await login(admin, tenant);
    const tag = unique('E').toUpperCase();
    const fx: SectionsFixture = await addSections(admin, browser, tenant, await buildCourseFixture(admin, browser, tenant, tag), tag);

    // 1. El administrador crea una plantilla (estilo, color, firma), mira la vista previa y la deja por defecto.
    await admin.goto(`http://${tenant.host}/admin/certificates`);
    await hydrated(admin);
    const nueva = admin.getByRole('button', { name: 'Nueva plantilla' });
    await hydratedControl(nueva);
    await nueva.click();
    await admin.locator('#ct-name').fill(`Moderna ${tag}`);
    await admin.getByRole('radio', { name: /Moderno/ }).click();
    await admin.locator('#ct-accent').fill('#0f766e');
    await admin.getByRole('button', { name: 'Añadir firma' }).click();
    await admin.getByLabel('Nombre de la firma 1').fill('Dra. Ana Ejemplo');
    await admin.getByLabel('Cargo de la firma 1').fill('Rectora');
    await admin.getByRole('switch', { name: 'Plantilla por defecto' }).click();
    // Vista previa: el PDF de ejemplo se pinta dentro del <iframe> blob: (el visor de PDF de Chromium no puede estar bloqueado por la CSP).
    await admin.getByRole('button', { name: 'Actualizar vista previa' }).click();
    const frame = admin.locator('iframe[title="Vista previa del certificado"]');
    await expect(frame).toBeVisible();
    await expect(frame).toHaveAttribute('src', /^blob:/);
    await expectPdfRenders(admin);
    await expectAccessible(admin);
    await admin.getByRole('button', { name: 'Guardar', exact: true }).click();
    await expect(admin.getByText('Plantilla creada').first()).toBeVisible();
    await expect(admin.getByRole('row', { name: new RegExp(`Moderna ${tag}`) }).getByText('Por defecto')).toBeVisible();
    await expectAccessible(admin);

    // 2. La estudiante B completa lo obligatorio ANTES de que se active el certificado: ya cumplirá cuando el profesor lo active, pero nadie se lo emite solo.
    const studentB = await pageAs(browser, tenant, fx.studentBUsername);
    for (const itemId of [fx.linkId, fx.videoId]) await call(studentB, 'POST', `tenant/courses/${fx.courseId}/items/${itemId}/progress/complete`);

    // 3. El profesor activa el certificado de participación (sin visto bueno) desde su pantalla.
    const teacher = await pageAs(browser, tenant, fx.teacherUsername);
    await certificatesPage(teacher, tenant.host, fx.courseId);
    const participation = teacher.getByRole('checkbox', { name: 'Certificado de participación' });
    await hydratedControl(participation);
    await participation.setChecked(true);
    await teacher.getByRole('button', { name: 'Guardar configuración' }).click();
    await expect(teacher.getByText('Configuración guardada.')).toBeVisible();

    // 4. La estudiante A completa lo obligatorio (su acto encola la revisión); el trabajo emite en ≤ 30 s. Sondeo con tope de 90 s.
    const studentA = await pageAs(browser, tenant, fx.studentUsername);
    for (const itemId of [fx.linkId, fx.videoId]) await call(studentA, 'POST', `tenant/courses/${fx.courseId}/items/${itemId}/progress/complete`);
    let code = '';
    await expect.poll(async () => {
      const me = await call<{ enabled: boolean; participationCertificate?: { code: string } | null }>(studentA, 'GET', `tenant/courses/${fx.courseId}/certificate/me`);
      code = me.participationCertificate?.code ?? '';
      return code;
    }, { timeout: 90_000, intervals: [2_000] }).toMatch(/^[0-9A-Z]{4}-[0-9A-Z]{4}-[0-9A-Z]{4}$/);

    // 5. En el curso ve «Descargar PDF» (un PDF de verdad) y en «Mis certificados» el certificado.
    await studentA.goto(`http://${tenant.host}/courses/${fx.courseId}`);
    await hydrated(studentA);
    const card = studentA.getByRole('region', { name: 'Tu certificado' });
    const download = card.getByRole('link', { name: 'Descargar PDF' });
    await expect(download).toBeVisible();
    const pdf = await studentA.request.get(`http://${tenant.host}${await download.getAttribute('href')}`);
    expect(pdf.status()).toBe(200);
    expect(pdf.headers()['content-type']).toContain('application/pdf');
    expect((await pdf.body()).subarray(0, 5).toString()).toBe('%PDF-');
    await studentA.goto(`http://${tenant.host}/profile/certificates`);
    await hydrated(studentA);
    await expect(studentA.getByText(code)).toBeVisible();
    await expect(studentA.getByRole('link', { name: /^Descargar PDF de/ })).toBeVisible();
    await expectAccessible(studentA);

    // 6. Un visitante sin sesión verifica el código.
    const { ctx: vctx, page: guest } = await visitor(browser);
    abiertos.push(vctx);
    await guest.goto(`http://${tenant.host}/verificar/${code}`);
    await expect(guest.getByText('Certificado válido')).toBeVisible();
    await expectAccessible(guest);

    // 7. La estudiante B cumple pero no tiene certificado: «Emitir a todos» no toca a la A (vigente) y emite a la B.
    await certificatesPage(teacher, tenant.host, fx.courseId);
    const rowB = teacher.getByRole('row', { name: new RegExp(`Persona ${fx.studentBUsername}`) });
    await expect(rowB.getByText('Cumple')).toBeVisible();
    await expect(rowB.getByText(/^Emitido /)).toHaveCount(0);

    // 8. El administrador revoca el de la A con motivo; la verificación pasa a «Revocado».
    await admin.goto(`http://${tenant.host}/admin/certificates`);
    await hydrated(admin);
    const emitidos = admin.getByRole('tab', { name: 'Emitidos' });
    await hydratedControl(emitidos);
    await emitidos.click();
    await expect(admin.getByText(code, { exact: true })).toBeVisible();
    await expectAccessible(admin);
    await admin.getByRole('button', { name: `Revocar ${code}` }).click();
    await admin.getByLabel('Motivo').fill('Emitido por error en la prueba');
    await admin.getByRole('dialog').getByRole('button', { name: 'Revocar', exact: true }).click();
    await expect(admin.getByText('Certificado revocado').first()).toBeVisible();
    await guest.reload();
    await expect(guest.getByText(/Revocado el/)).toBeVisible();
    await expect(guest.getByText('Certificado válido')).toHaveCount(0);
    // Un revocado no se reemite solo: el botón cuenta solo a la B.
    await certificatesPage(teacher, tenant.host, fx.courseId);
    const issueAll = teacher.getByRole('button', { name: 'Emitir a todos los que cumplen (1)' });
    await expect(issueAll).toBeEnabled();
    await issueAll.click();
    await expect(teacher.getByText(/^Terminada: 1 de 1/)).toBeVisible({ timeout: 90_000 });
    await expect(teacher.getByRole('row', { name: new RegExp(`Persona ${fx.studentBUsername}`) }).getByText(/^Emitido /)).toBeVisible();
    await expectAccessible(teacher);

    // 9. Con la institución suspendida la verificación pública sigue funcionando (spec §10): el formulario, el certificado vigente de la B y su PDF;
    //    el resto de la institución, no. Se invalida la caché del tenant del BFF para que la página no se apoye en la institución activa de antes.
    if (!PLATFORM_EMAIL || !PLATFORM_PASSWORD) {
      test.info().annotations.push({ type: 'institución suspendida', description: 'E2E_PLATFORM_EMAIL / E2E_PLATFORM_PASSWORD no definidas: no se comprobó la verificación con la institución suspendida' });
      return;
    }
    const codeB = (await call<{ participationCertificate?: { code: string } | null }>(studentB, 'GET', `tenant/courses/${fx.courseId}/certificate/me`))
      .participationCertificate?.code ?? '';
    expect(codeB).toMatch(/^[0-9A-Z]{4}-[0-9A-Z]{4}-[0-9A-Z]{4}$/);
    const id = await tenantId(tenant);
    await platform('POST', `/api/platform/tenants/${id}/suspend`);
    // La caché del tenant del BFF dura 60 s y una petición en vuelo de otra pestaña puede volver a llenarla con la institución activa tras
    // invalidarla: primero se comprueba que el frontend ya la ve suspendida (/login da 404), invalidando y reintentando; sin eso, que
    // /verificar funcione no probaría nada.
    const loginStatus = async () => (await guest.goto(`http://${tenant.host}/login`))?.status();
    try {
      await expect(async () => {
        await revalidate(admin);
        expect(await loginStatus()).toBe(404);
      }).toPass({ timeout: 30_000, intervals: [1_000, 2_000, 5_000] });
      await guest.goto(`http://${tenant.host}/verificar/${codeB}`);
      await expect(guest.getByText('Certificado válido')).toBeVisible();
      await expect(guest.getByText(codeB, { exact: true })).toBeVisible();
      await expectAccessible(guest);
      const pdfB = await guest.request.get(`http://${tenant.host}/api/public/certificates/${codeB}/pdf`);
      expect(pdfB.status()).toBe(200);
      expect((await pdfB.body()).subarray(0, 5).toString()).toBe('%PDF-');
      await guest.goto(`http://${tenant.host}/verificar`);
      await expect(guest.getByRole('heading', { level: 1, name: 'Verificar un certificado' })).toBeVisible();
    } finally {
      // Reactivar y esperar a que el frontend la vuelva a ver activa: el tenant de la e2e es por worker y lo usan otros specs.
      await platform('POST', `/api/platform/tenants/${id}/activate`);
      await expect(async () => {
        await revalidate(admin);
        expect(await loginStatus()).toBe(200);
      }).toPass({ timeout: 30_000, intervals: [1_000, 2_000, 5_000] });
    }
  });
});
