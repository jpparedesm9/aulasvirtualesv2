import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import type { Browser, BrowserContext, FrameLocator, Locator, Page, Response } from '@playwright/test';
import { expectAccessible } from './a11y';
import { expect, hasStorage, login, NO_STORAGE_REASON, test, type Tenant } from './fixtures';
import { createScorm } from './support/course-fixtures';
import { call, createUser, hydrated, hydratedControl, loginAs, unique } from './support/site-helpers';
import { zipFolder } from './support/zip';

/**
 * Contenido SCORM (frente E, entrega 3) de punta a punta, como pide spec §11:
 *  1. El docente agrega «Paquete SCORM» en «Recursos de aprendizaje» con `dos-modulos-2004` (sube el `.zip` desde el diálogo), ve que se
 *     procesa, en «Paquete» la versión 2004 y los dos módulos, lo prueba en vista previa y lo publica.
 *  2. La estudiante lo abre, avanza en el primer módulo (con `Commit`), anota algo SIN `Commit`, vuelve al aula por la navegación de la
 *     aplicación (la contenedora desaparece) y, al entrar de nuevo, el módulo retoma en su página con la nota: el `terminate` que el
 *     módulo envía al descargarse llegó y se guardó (Tarea 12, «Salir del reproductor»).
 *  3. Termina los dos módulos desde el índice.
 *  4. La nota 7,00 (promedio de 0,8 y 0,6 sobre 10) aparece en el calificador y en «Mis notas».
 *  5. «Resultados»: su fila «Terminado», el detalle por módulo (el tiempo de sesión no se cuenta dos veces) y el CSV.
 *  6. axe en cada pantalla propia, sin el `iframe` del paquete (es de un tercero).
 * Segundo caso (Review Focus 2): `una-12` (1.2, `score.raw=85` sin `min` ni `max`) termina con 8,50.
 *
 * El backend de la e2e sirve el contenido por su espejo de desarrollo (`SCORM_CONTENT_BASE_URL=<backend>/api/dev/scorm`) y necesita
 * almacén: sin `E2E_STORAGE_ORIGINS` estas pruebas se omiten.
 */
const FIXTURES = join(__dirname, 'fixtures', 'scorm');
/** El `iframe` del paquete no es nuestro: axe no lo mira. */
const SIN_PAQUETE = { exclude: ['iframe'] };

const abiertos: BrowserContext[] = [];
async function pageAs(browser: Browser, tenant: Tenant, username: string): Promise<Page> {
  const ctx = await browser.newContext();
  abiertos.push(ctx);
  const page = await ctx.newPage();
  await loginAs(page, tenant, username);
  await page.waitForURL(`http://${tenant.host}/`);
  return page;
}

/** Los avisos (toasts) se van solos: se aparta el puntero (Radix los retiene si está encima) y se espera a que no quede ninguno. */
async function sinAvisos(page: Page): Promise<void> {
  await page.mouse.move(0, 0);
  await expect(page.getByRole('region', { name: /^Notifications/ }).getByRole('status')).toHaveCount(0, { timeout: 15_000 });
}

/** axe con la página asentada: sin avisos encima, arriba del todo y sin el contenido del paquete. */
async function accesible(page: Page): Promise<void> {
  await sinAvisos(page);
  await page.evaluate(() => window.scrollTo(0, 0));
  await expectAccessible(page, SIN_PAQUETE);
}

/** El módulo abierto: la contenedora (`iframe` con el título de la actividad) y, dentro, el módulo (`iframe` «Contenido»). */
const modulo = (page: Page, title: string): FrameLocator => page.frameLocator(`iframe[title="${title}"]`).frameLocator('iframe[title="Contenido"]');

/** Un `PUT` de seguimiento de la actividad (un `commit` o un `terminate` del módulo) que el servidor aceptó. */
const guardado = (page: Page, itemId: string, terminate?: boolean) => page.waitForResponse((r: Response) => {
  if (r.request().method() !== 'PUT' || !r.url().includes(`/scorm/${itemId}/attempts/`) || !r.ok()) return false;
  return terminate === undefined || (r.request().postDataJSON() as { terminate: boolean }).terminate === terminate;
});

/**
 * «Volver al aula» del reproductor, con el teclado: con el servidor de desarrollo bajo carga, el indicador de Next (`nextjs-portal`, solo
 * en desarrollo) se queda en la esquina superior izquierda, encima del enlace, y se traga el clic. Enter sobre el enlace es lo mismo.
 */
async function volverAlAula(page: Page, courseId: string, itemId: string): Promise<void> {
  const back = page.getByRole('link', { name: 'Volver al aula' });
  await back.focus();
  await page.keyboard.press('Enter');
  await page.waitForURL(new RegExp(`/courses/${courseId}/learn\\?item=${itemId}`));
}

async function classroom(page: Page, host: string, courseId: string, itemId: string): Promise<void> {
  await page.goto(`http://${host}/courses/${courseId}/learn?item=${itemId}`);
  await hydrated(page);
}

/** Abre una pestaña del panel del personal (los trozos se cargan al elegirla). */
async function staffTab(scope: Page | Locator, name: 'Configuración' | 'Paquete' | 'Resultados'): Promise<void> {
  const tab = scope.getByRole('tab', { name });
  await hydratedControl(tab);
  await tab.click();
  await expect(tab).toHaveAttribute('aria-selected', 'true');
}

/** La celda de una persona en un ítem del calificador: la columna se busca por el nombre del ítem en la segunda fila de la cabecera. */
async function gridCell(page: Page, username: string, item: string): Promise<Locator> {
  const grid = page.getByRole('grid', { name: 'Calificaciones' });
  await expect(grid.locator('thead tr').nth(1).locator('th', { hasText: item })).toHaveCount(1);
  const c = await grid.evaluate((table, name) => Array.from(table.querySelectorAll('thead tr:nth-child(2) th')).findIndex((th) => (th.textContent ?? '').trim().startsWith(name)), item);
  return grid.locator('tbody tr', { has: page.getByRole('rowheader', { name: `Persona ${username}`, exact: true }) }).locator(`td[data-c="${c}"]`);
}

/** Un curso con una unidad publicada, un profesor con edición y una estudiante, por la API. */
async function curso(admin: Page, tenant: Tenant, tag: string): Promise<{ courseId: string; sectionId: string; prof: string; alu: string }> {
  const low = tag.toLowerCase();
  await admin.goto(`http://${tenant.host}/courses`);
  const course = await call<{ id: string }>(admin, 'POST', 'tenant/courses', { shortName: tag, fullName: `Curso ${tag} de contenido SCORM` });
  const section = await call<{ id: string }>(admin, 'POST', `tenant/courses/${course.id}/sections`, { title: 'Unidad 1' });
  await call(admin, 'PUT', `tenant/sections/${section.id}/publication`, { status: 'PUBLISHED' });
  const alu = `alu-${low}`;
  const prof = `prof-${low}`;
  const aluId = await createUser(admin, tenant, alu);
  const profId = await createUser(admin, tenant, prof);
  await call(admin, 'POST', `tenant/courses/${course.id}/enrollments`, { userIds: [aluId], roleCode: 'student' });
  await call(admin, 'POST', `tenant/courses/${course.id}/enrollments`, { userIds: [profId], roleCode: 'teacher' });
  return { courseId: course.id, sectionId: section.id, prof, alu };
}

test.describe('contenido SCORM', () => {
  test.skip(!hasStorage, NO_STORAGE_REASON);
  test.afterEach(async () => { await Promise.all(abiertos.splice(0).map((c) => c.close().catch(() => undefined))); });

  test('subir dos módulos, jugar, salir y retomar, terminar, nota, resultados y CSV', async ({ browser, tenant }) => {
    test.setTimeout(300_000);
    const ctx = await browser.newContext();
    abiertos.push(ctx);
    const admin = await ctx.newPage();
    await login(admin, tenant);
    const tag = unique('SC').toUpperCase();
    const { courseId, sectionId, prof, alu } = await curso(admin, tenant, tag);
    const title = `Paquete de dos módulos ${tag}`;
    const m1 = 'Módulo 1: introducción con un título largo para probar el ajuste';
    const m2 = 'Módulo 2: práctica final con un título largo para probar el ajuste';

    // 1. El profesor agrega el paquete desde el «Agregar» de «Recursos de aprendizaje» y sube el .zip desde el diálogo.
    const teacher = await pageAs(browser, tenant, prof);
    await teacher.goto(`http://${tenant.host}/courses/${courseId}`);
    await hydrated(teacher);
    const editContent = teacher.getByRole('button', { name: 'Editar contenido' });
    await hydratedControl(editContent);
    await editContent.click();
    await teacher.getByRole('button', { name: 'Agregar a «Recursos de aprendizaje» de «Unidad 1»' }).click();
    await teacher.getByRole('menuitem', { name: 'Paquete SCORM' }).click();
    const adding = teacher.getByRole('dialog', { name: 'Paquete SCORM' });
    await adding.getByLabel(/^Paquete \(\.zip\)/).setInputFiles({ name: 'dos-modulos-2004.zip', mimeType: 'application/zip', buffer: zipFolder(join(FIXTURES, 'dos-modulos-2004')) });
    // El título sale del nombre del archivo hasta que la persona escribe el suyo.
    await expect(adding.getByLabel(/^Título/)).toHaveValue('dos modulos 2004');
    await adding.getByLabel(/^Título/).fill(title);
    await accesible(teacher);
    const created = teacher.waitForResponse((r) => r.request().method() === 'POST' && r.url().includes(`/scorm/sections/${sectionId}`));
    const uploaded = teacher.waitForResponse((r) => r.request().method() === 'POST' && /\/scorm\/[^/]+\/package\/[^/]+\/complete$/.test(r.url()));
    await adding.getByRole('button', { name: 'Agregar paquete' }).click();
    const itemId = ((await (await created).json()) as { itemId: string }).itemId;
    expect(((await (await uploaded).json()) as { status: string }).status).toBe('PROCESSING');
    await expect(adding).toHaveCount(0);
    await expect(teacher.getByText('Procesando el paquete…').first()).toBeVisible();
    await expect(teacher.getByRole('list', { name: 'Recursos de aprendizaje de «Unidad 1»' })).toContainText(title);

    // «Configurar» → «Paquete»: el trabajo de fondo lo procesa (la pestaña se relee cada 3 s): SCORM 2004 y sus dos módulos.
    await teacher.getByRole('button', { name: `Configurar «${title}»` }).click();
    const editor = teacher.getByRole('dialog', { name: `Configurar «${title}»` });
    await expect(editor.getByText('Borrador', { exact: true })).toBeVisible();
    await staffTab(editor, 'Paquete');
    await expect(editor.getByText('Listo', { exact: true })).toBeVisible({ timeout: 60_000 });
    await expect(editor.getByText('SCORM 2004', { exact: true })).toBeVisible();
    await expect(editor.getByRole('list', { name: 'Módulos del paquete' }).getByRole('listitem')).toHaveText([new RegExp(`^${m1}`), new RegExp(`^${m2}`)]);
    await accesible(teacher);
    await editor.getByRole('button', { name: 'Cerrar' }).first().click();
    await expect(editor).toHaveCount(0);

    // Lo publica desde su menú de acciones.
    await teacher.getByRole('button', { name: `Acciones de «${title}»` }).click();
    const published = teacher.waitForResponse((r) => r.request().method() === 'PUT' && r.url().includes(`/items/${itemId}/publication`));
    await teacher.getByRole('menuitem', { name: 'Publicar' }).click();
    expect((await published).ok()).toBe(true);

    // La vista previa del personal: el mismo reproductor, sin guardar nada (y de paso deja compilada la ruta).
    await classroom(teacher, tenant.host, courseId, itemId);
    const preview = teacher.getByRole('link', { name: 'Vista previa' });
    await expect(preview).toBeVisible();
    await accesible(teacher);
    await preview.click();
    await teacher.waitForURL(new RegExp(`/courses/${courseId}/scorm/${itemId}\\?preview=1`));
    await expect(teacher.getByText('Vista previa: no se guarda nada')).toBeVisible();
    await expect(modulo(teacher, title).getByRole('status')).toHaveText('Página 1');
    await accesible(teacher);

    // 2. La estudiante lo abre: el índice con los dos módulos y el primero cargado.
    const student = await pageAs(browser, tenant, alu);
    await classroom(student, tenant.host, courseId, itemId);
    const details = student.getByRole('list', { name: 'Datos de la actividad' });
    await expect(details).toContainText('Intentos:0 de 1 usados');
    await accesible(student);
    await student.getByRole('link', { name: 'Comenzar' }).click();
    await student.waitForURL(new RegExp(`/courses/${courseId}/scorm/${itemId}$`));
    await expect(student.getByRole('heading', { level: 1, name: title })).toBeVisible();
    const toc = student.getByRole('navigation', { name: 'Índice del contenido' });
    await expect(toc.getByRole('button', { name: new RegExp(`^${m1}`) })).toHaveAttribute('aria-current', 'true');
    const sco = modulo(student, title);
    await expect(sco.getByRole('heading', { name: 'Módulo 1' })).toBeVisible();
    await expect(sco.getByRole('status')).toHaveText('Página 1');
    await accesible(student);

    // «Avanzar» guarda ubicación y suspend_data con Commit; «Anotar sin guardar» deja un cambio que solo viaja al cerrar el módulo.
    let saved = guardado(student, itemId, false);
    await sco.getByRole('button', { name: 'Avanzar' }).click();
    const commit = await saved;
    expect((commit.request().postDataJSON() as { changes: Record<string, string> }).changes).toMatchObject({ 'cmi.location': '2', 'cmi.suspend_data': 'pagina=2' });
    await expect(sco.getByRole('status')).toHaveText('Página 2');
    await expect(toc.getByRole('button', { name: new RegExp(`^${m1}`) })).toContainText('En curso');
    await sco.getByRole('button', { name: 'Anotar sin guardar' }).click();
    await expect(sco.getByText('Datos guardados: pagina=2;nota=sin-commit')).toBeVisible();

    // Vuelve al aula por la navegación de la aplicación: al quitar la contenedora, el módulo envía su `terminate` (con la nota, `exit`
    // y el tiempo de sesión) y el aula lo guarda aunque el reproductor ya no esté en pantalla.
    const leaving = guardado(student, itemId, true);
    await volverAlAula(student, courseId, itemId);
    const last = (await leaving).request().postDataJSON() as { changes: Record<string, string> };
    expect(last.changes).toMatchObject({ 'cmi.exit': 'suspend', 'cmi.session_time': 'PT30S' });
    await expect(student.getByText('Tienes un intento en curso')).toBeVisible();
    await accesible(student);

    // Entra de nuevo: retoma en la página 2, con la nota que no tuvo `Commit`.
    await student.getByRole('link', { name: 'Continuar' }).click();
    await student.waitForURL(new RegExp(`/courses/${courseId}/scorm/${itemId}$`));
    await expect(sco.getByRole('status')).toHaveText('Página 2');
    await expect(sco.getByText('Datos guardados: pagina=2;nota=sin-commit')).toBeVisible();

    // 3. Termina el primer módulo y, desde el índice, el segundo: el intento termina con la nota.
    saved = guardado(student, itemId, true);
    await sco.getByRole('button', { name: 'Terminar módulo' }).click();
    await saved;
    await expect(sco.getByRole('status')).toHaveText('Módulo terminado');
    await expect(toc.getByRole('button', { name: new RegExp(`^${m1}`) })).toContainText('Completado');
    await toc.getByRole('button', { name: new RegExp(`^${m2}`) }).click();
    await expect(toc.getByRole('button', { name: new RegExp(`^${m2}`) })).toHaveAttribute('aria-current', 'true');
    await expect(sco.getByRole('heading', { name: 'Módulo 2' })).toBeVisible();
    await expect(sco.getByRole('status')).toHaveText('Página 1');
    saved = guardado(student, itemId, true);
    await sco.getByRole('button', { name: 'Terminar módulo' }).click();
    expect(await (await saved).json()).toMatchObject({ attemptFinished: true, grade: 7 });
    await expect(toc.getByRole('button', { name: new RegExp(`^${m2}`) })).toContainText('Completado');
    await accesible(student);

    // En el aula: intento terminado, con su nota; un intento terminado se abre en revisión.
    await volverAlAula(student, courseId, itemId);
    await expect(student.getByText('Ya usaste todos tus intentos')).toBeVisible();
    await expect(details).toContainText('Nota:7 de 10');
    await accesible(student);
    await student.getByRole('link', { name: 'Revisar' }).click();
    await expect(student.getByText('Modo revisión: no se guarda el avance')).toBeVisible();
    await expect(sco.getByRole('heading', { name: 'Módulo 1' })).toBeVisible();

    // 4. La nota en el calificador (columna «Paquete SCORM») y en «Mis notas».
    await teacher.goto(`http://${tenant.host}/courses/${courseId}/grades`);
    await hydrated(teacher);
    await expect(await gridCell(teacher, alu, title)).toContainText('7,00');
    await expect(teacher.getByRole('grid', { name: 'Calificaciones' }).locator('thead tr').nth(1).locator('th', { hasText: title })).toContainText('Paquete SCORM');
    await accesible(teacher);
    await student.goto(`http://${tenant.host}/courses/${courseId}/grades`);
    await hydrated(student);
    await expect(student.getByRole('heading', { level: 1, name: 'Mis notas' })).toBeVisible();
    await expect(student.getByRole('row', { name: new RegExp(title) })).toContainText('7,00 de 10');
    await accesible(student);

    // 5. «Resultados»: la fila «Terminado» con su nota; el detalle por módulo y el CSV.
    await classroom(teacher, tenant.host, courseId, itemId);
    await staffTab(teacher, 'Resultados');
    const results = teacher.getByRole('table', { name: 'Resultados de la actividad SCORM' });
    const row = results.getByRole('row', { name: new RegExp(`Persona ${alu}`) });
    await expect(row).toContainText('Terminado');
    await expect(row).toContainText('7 de 10');
    await accesible(teacher);
    await row.getByRole('button', { name: `Ver los intentos de Persona ${alu}` }).click();
    const detail = teacher.getByRole('dialog', { name: `Intentos de Persona ${alu}` });
    const intento = detail.getByRole('table', { name: 'Intento 1' });
    // Primer módulo: 30 s al salir + 30 s al terminar = 1 min (el tiempo de sesión ya sumado no se vuelve a contar).
    await expect(intento.getByRole('row', { name: new RegExp(`^${m1}`) })).toContainText(/Completado.*80 %.*1 min/);
    await expect(intento.getByRole('row', { name: new RegExp(`^${m2}`) })).toContainText(/Completado.*60 %.*30 s/);
    await accesible(teacher);
    await detail.getByRole('button', { name: 'Cerrar' }).first().click();
    await expect(detail).toHaveCount(0);

    const download = teacher.waitForEvent('download');
    await teacher.getByRole('link', { name: 'Exportar CSV' }).click();
    const csv = await download;
    expect(csv.suggestedFilename()).toMatch(new RegExp(`^scorm-paquete-de-dos-modulos-${tag.toLowerCase()}-\\d{8}\\.csv$`));
    const text = readFileSync(await csv.path()!, 'utf8');
    expect(text.charCodeAt(0)).toBe(0xfeff);
    const lines = text.slice(1).trim().split(/\r?\n/);
    expect(lines[0]).toBe('Nombre;Correo;Paralelo;Estado;Intentos;Nota;Tiempo total (min);Última actividad');
    // Coma decimal: `CsvWriter` cita todo campo con coma, como el CSV del calificador. 1,50 min = 60 s + 30 s (sin contar dos veces).
    expect(lines.find((l) => l.startsWith(`Persona ${alu};`))).toMatch(new RegExp(`^Persona ${alu};${alu}@${tenant.slug}\\.test;;Terminado;1;"7,00";"1,50";\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}$`));
  });

  test('un paquete 1.2 con score.raw 85 sin rango termina con 8,50', async ({ browser, tenant }) => {
    test.setTimeout(180_000);
    const ctx = await browser.newContext();
    abiertos.push(ctx);
    const admin = await ctx.newPage();
    await login(admin, tenant);
    const tag = unique('S12').toUpperCase();
    const { courseId, sectionId, alu } = await curso(admin, tenant, tag);
    const title = `Lección 1.2 ${tag}`;
    const itemId = await createScorm(admin, courseId, sectionId, 'una-12', { title, publish: true });

    const student = await pageAs(browser, tenant, alu);
    await classroom(student, tenant.host, courseId, itemId);
    await student.getByRole('link', { name: 'Comenzar' }).click();
    await student.waitForURL(new RegExp(`/courses/${courseId}/scorm/${itemId}$`));
    // Un solo módulo: sin índice.
    await expect(student.getByRole('navigation', { name: 'Índice del contenido' })).toHaveCount(0);
    const sco = modulo(student, title);
    await expect(sco.getByRole('status')).toHaveText('Lección abierta');
    await accesible(student);
    const saved = guardado(student, itemId, true);
    await sco.getByRole('button', { name: 'Terminar lección' }).click();
    const finish = await saved;
    expect((finish.request().postDataJSON() as { changes: Record<string, string> }).changes).toMatchObject({ 'cmi.core.lesson_status': 'completed', 'cmi.core.score.raw': '85' });
    expect(await finish.json()).toMatchObject({ attemptFinished: true, grade: 8.5 });

    await volverAlAula(student, courseId, itemId);
    await expect(student.getByRole('list', { name: 'Datos de la actividad' })).toContainText('Nota:8,5 de 10');

    await admin.goto(`http://${tenant.host}/courses/${courseId}/grades`);
    await hydrated(admin);
    await expect(await gridCell(admin, alu, title)).toContainText('8,50');
  });
});
