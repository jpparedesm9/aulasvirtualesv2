import { join } from 'node:path';
import type { Browser, BrowserContext, Locator, Page } from '@playwright/test';
import { expectAccessible } from './a11y';
import { expect, hasStorage, login, NO_STORAGE_REASON, test, type Tenant } from './fixtures';
import { call, createUser, hydrated, hydratedControl, loginAs, probe, unique } from './support/site-helpers';

/**
 * Cuestionarios (frente E, entrega 2) de punta a punta, como pide spec §15:
 *  1. El docente importa `banco.gift` (la vista previa dice cuántas se importan, omite una y simplifica otra), crea el cuestionario desde
 *     «Evaluación de la unidad» con 3 preguntas fijas y 2 al azar, 2 minutos, 2 intentos y «Nota solo después del cierre», lo prueba con
 *     la vista previa y lo publica.
 *  2. La estudiante A (con una excepción de 1 minuto) lo empieza, responde, recarga a mitad sin perder nada, marca una pregunta y deja que
 *     el tiempo venza: el intento se envía solo.
 *  3. El docente califica el ensayo; la columna aparece en el calificador («Oculta hasta el cierre») y «Mis notas» no la muestra.
 *  4. Corrige la clave de una pregunta en el banco y la recalifica (vista previa y aplicación).
 *  5. Con el cierre adelantado por API, «Mis notas» muestra la nota; cerrar el trimestre se rechaza mientras la excepción de B lo
 *     mantiene abierto.
 *  6. axe en cada pantalla.
 *
 * Números: preguntas fijas «Capital» (opción única), «Planeta plano» (verdadero o falso, con la clave mal puesta: Verdadero) y
 * «Fotosíntesis» (ensayo), y 2 al azar de «Banco al azar»; todas valen 1 punto (5 en total) y la nota máxima es 10. A acierta «Capital»,
 * responde «Falso» en «Planeta plano», escribe el ensayo (1 de 1) y deja las del azar sin responder: (1 + 0 + 1) / 5 × 10 = 4,00. Con la
 * clave corregida, (1 + 1 + 1) / 5 × 10 = 6,00.
 */
const FIXTURES = join(__dirname, 'fixtures', 'quiz');

const abiertos: BrowserContext[] = [];
async function pageAs(browser: Browser, tenant: Tenant, username: string): Promise<Page> {
  const ctx = await browser.newContext();
  abiertos.push(ctx);
  const page = await ctx.newPage();
  await loginAs(page, tenant, username);
  await page.waitForURL(`http://${tenant.host}/`);
  return page;
}

/** Fecha `YYYY-MM-DD` a `days` días de hoy (UTC). */
const day = (days: number) => new Date(Date.now() + days * 86_400_000).toISOString().slice(0, 10);
/** Valor de un `<input type="datetime-local">` (hora local del navegador, que es la de este proceso) a `days` días de ahora. */
const localDateTime = (days: number) => {
  const d = new Date(Date.now() + days * 86_400_000);
  return new Date(d.getTime() - d.getTimezoneOffset() * 60_000).toISOString().slice(0, 16);
};

/** Los avisos (toasts) se van solos: se aparta el puntero (Radix los retiene si está encima) y se espera a que no quede ninguno. */
async function sinAvisos(page: Page): Promise<void> {
  await page.mouse.move(0, 0);
  await expect(page.getByRole('region', { name: /^Notifications/ }).getByRole('status')).toHaveCount(0, { timeout: 15_000 });
}

/** axe con la página asentada: sin avisos encima. */
async function accesible(page: Page): Promise<void> {
  await sinAvisos(page);
  await expectAccessible(page);
}

/** La fila de una persona en la cuadrícula del calificador (por su cabecera de fila). */
const gridRow = (page: Page, username: string) => page.getByRole('grid', { name: 'Calificaciones' }).locator('tbody tr', { has: page.getByRole('rowheader', { name: `Persona ${username}`, exact: true }) });

/** La celda de una persona en un ítem: la columna se busca por el nombre del ítem en la segunda fila de la cabecera. */
async function gridCell(page: Page, username: string, item: string): Promise<Locator> {
  const grid = page.getByRole('grid', { name: 'Calificaciones' });
  await expect(grid.locator('thead tr').nth(1).locator('th', { hasText: item })).toHaveCount(1);
  const c = await grid.evaluate((table, name) => Array.from(table.querySelectorAll('thead tr:nth-child(2) th')).findIndex((th) => (th.textContent ?? '').trim().startsWith(name)), item);
  return gridRow(page, username).locator(`td[data-c="${c}"]`);
}

async function gradesPage(page: Page, host: string, courseId: string): Promise<void> {
  await page.goto(`http://${host}/courses/${courseId}/grades`);
  await hydrated(page);
}

/** El cuestionario en el aula; el personal ve sus pestañas y la estudiante, «Comenzar» o «Continuar». */
async function classroom(page: Page, host: string, courseId: string, itemId: string): Promise<void> {
  await page.goto(`http://${host}/courses/${courseId}/learn?item=${itemId}`);
  await hydrated(page);
}

/** Abre una pestaña del panel del personal (los trozos se cargan al elegirla). */
async function staffTab(page: Page, name: 'Configuración' | 'Preguntas' | 'Resultados', scope: Page | Locator = page): Promise<void> {
  const tab = scope.getByRole('tab', { name });
  await hydratedControl(tab);
  await tab.click();
  await expect(tab).toHaveAttribute('aria-selected', 'true');
}

/** Elige una opción de un `Select` (Radix: un combobox cuyo listado se pinta en un portal, fuera del diálogo). */
async function pick(page: Page, scope: Locator, label: string | RegExp, option: string): Promise<void> {
  await scope.getByRole('combobox', { name: label }).click();
  await page.getByRole('option', { name: option, exact: true }).click();
  await expect(scope.getByRole('combobox', { name: label })).toHaveText(option);
}

/** Una pregunta del intento por su título («Pregunta 2»): una región con el enunciado y cómo responderla. */
const question = (page: Page, n: number) => page.getByRole('region', { name: `Pregunta ${n}`, exact: true });

test.describe('cuestionarios', () => {
  test.afterEach(async () => { await Promise.all(abiertos.splice(0).map((c) => c.close().catch(() => undefined))); });

  test('importar, armar, rendir con tiempo, calificar, recalificar y cerrar', async ({ browser, tenant }) => {
    test.setTimeout(480_000);
    const ctx = await browser.newContext();
    abiertos.push(ctx);
    const admin = await ctx.newPage();
    await login(admin, tenant);
    const tag = unique('QZ').toUpperCase();
    const low = tag.toLowerCase();
    const title = `Examen de la unidad ${tag}`;

    // La API prepara el curso: la unidad publicada, un profesor con edición, dos estudiantes y el libro con un «Trimestre 1» alrededor de
    // hoy (raíz por porcentajes, el trimestre al 100 %) para que la columna del cuestionario caiga en él por su fecha de cierre.
    await admin.goto(`http://${tenant.host}/courses`);
    const course = await call<{ id: string }>(admin, 'POST', 'tenant/courses', { shortName: tag, fullName: `Curso ${tag} de cuestionarios` });
    const section = await call<{ id: string }>(admin, 'POST', `tenant/courses/${course.id}/sections`, { title: 'Unidad 1' });
    await call(admin, 'PUT', `tenant/sections/${section.id}/publication`, { status: 'PUBLISHED' });
    const a = `alu-${low}`;
    const b = `alub-${low}`;
    const prof = `prof-${low}`;
    const aId = await createUser(admin, tenant, a);
    const bId = await createUser(admin, tenant, b);
    const profId = await createUser(admin, tenant, prof);
    await call(admin, 'POST', `tenant/courses/${course.id}/enrollments`, { userIds: [aId, bId], roleCode: 'student' });
    await call(admin, 'POST', `tenant/courses/${course.id}/enrollments`, { userIds: [profId], roleCode: 'teacher' });
    const base = `tenant/courses/${course.id}/gradebook/structure`;
    const before = await call<{ root: { id: string; name: string; version: number } }>(admin, 'GET', base);
    await call(admin, 'PUT', `${base}/categories/${before.root.id}`, { name: before.root.name, method: 'PERCENT', startsOn: null, endsOn: null, version: before.root.version });
    const withBlock = await call<{ root: { categories: { id: string; name: string }[] } }>(admin, 'POST', `${base}/categories`, { parentId: null, kind: 'BLOCK', name: 'Trimestre 1', method: 'SUM', startsOn: day(-30), endsOn: day(30) });
    const blockId = withBlock.root.categories.find((c) => c.name === 'Trimestre 1')!.id;
    await call(admin, 'PUT', `${base}/weights`, { parentId: null, weights: [{ id: blockId, weight: 100 }] });

    // 1a. El profesor importa el banco GIFT: la vista previa cuenta por tipo, lista las categorías nuevas, omite «Rota» y simplifica «Mapa».
    const teacher = await pageAs(browser, tenant, prof);
    await teacher.goto(`http://${tenant.host}/courses/${course.id}/questions`);
    await hydrated(teacher);
    await expect(teacher.getByRole('heading', { level: 1, name: 'Banco de preguntas' })).toBeVisible();
    const importar = teacher.getByRole('button', { name: 'Importar', exact: true });
    await hydratedControl(importar);
    await importar.click();
    const importing = teacher.getByRole('dialog', { name: 'Importar preguntas' });
    await importing.getByLabel('Archivo (Moodle XML o GIFT)').setInputFiles(join(FIXTURES, 'banco.gift'));
    await importing.getByRole('button', { name: 'Vista previa' }).click();
    await expect(importing.getByText('GIFT: se importarán 12 de las 13 preguntas del archivo.')).toBeVisible();
    await expect(importing.getByRole('list', { name: 'Por tipo' }).getByRole('listitem')).toHaveText([
      'Opción única: 1', 'Opción múltiple: 1', 'Verdadero o falso: 5', 'Respuesta corta: 1', 'Numérica: 1', 'Emparejar: 1', 'Ensayo: 1', 'Descripción: 1',
    ]);
    await expect(importing.getByRole('list', { name: 'Categorías que se crearán' }).getByRole('listitem')).toHaveText(['Examen final', 'Banco al azar']);
    await expect(importing.getByRole('list', { name: 'Se omiten (1)' }).getByRole('listitem')).toHaveText(['Pregunta 10 «Rota»: sus respuestas no son válidas.']);
    await expect(importing.getByRole('list', { name: 'Se importan simplificadas (1)' }).getByRole('listitem')).toHaveText(['Pregunta 9 «Mapa»']);
    await accesible(teacher);
    await importing.getByRole('button', { name: 'Importar 12 preguntas' }).click();
    await expect(importing).toHaveCount(0);
    await expect(teacher.getByText('Se importaron 12 preguntas y 2 categorías nuevas.').first()).toBeVisible();
    const categorias = teacher.getByRole('navigation', { name: 'Categorías' });
    await expect(categorias.getByRole('button', { name: /^Examen final/ })).toContainText('9 preguntas');
    await expect(categorias.getByRole('button', { name: /^Banco al azar/ })).toContainText('3 preguntas');
    await expect(teacher.getByRole('button', { name: 'Editar «Planeta plano»' })).toBeVisible();
    await accesible(teacher);

    // 1b. Crea el cuestionario desde el «Agregar» de «Evaluación de la unidad» (el apartado ya viene elegido).
    await teacher.goto(`http://${tenant.host}/courses/${course.id}`);
    await hydrated(teacher);
    const editContent = teacher.getByRole('button', { name: 'Editar contenido' });
    await hydratedControl(editContent);
    await editContent.click();
    await teacher.getByRole('button', { name: 'Agregar a «Evaluación de la unidad» de «Unidad 1»' }).click();
    await teacher.getByRole('menuitem', { name: 'Cuestionario' }).click();
    const adding = teacher.getByRole('dialog', { name: 'Nuevo cuestionario' });
    await expect(adding.getByRole('combobox', { name: 'Apartado' })).toHaveText('Evaluación de la unidad');
    await adding.getByLabel(/^Título/).fill(title);
    const created = teacher.waitForResponse((r) => r.request().method() === 'POST' && r.url().includes(`/quizzes/sections/${section.id}`));
    await adding.getByRole('button', { name: 'Crear cuestionario' }).click();
    const quizId = ((await (await created).json()) as { itemId: string }).itemId;
    await expect(adding).toHaveCount(0);
    await expect(teacher.getByRole('list', { name: 'Evaluación de la unidad de «Unidad 1»' })).toContainText(title);

    // «Configurar»: cierre en dos días, 2 minutos, 2 intentos, todas en una página y la nota solo después del cierre.
    await teacher.getByRole('button', { name: `Configurar «${title}»` }).click();
    const editor = teacher.getByRole('dialog', { name: `Cuestionario «${title}»` });
    await expect(editor.getByText('Borrador: los estudiantes aún no lo ven.')).toBeVisible();
    await editor.getByLabel('Cierra', { exact: true }).fill(localDateTime(2));
    await editor.getByLabel('Límite de tiempo (minutos)').fill('2');
    await pick(teacher, editor, 'Intentos permitidos', '2');
    await pick(teacher, editor, 'Páginas', 'Todas las preguntas en una página');
    await editor.getByRole('checkbox', { name: 'Nota solo después del cierre' }).check();
    await editor.getByRole('button', { name: 'Guardar configuración' }).click();
    await expect(teacher.getByText('Configuración guardada.').first()).toBeVisible();
    await accesible(teacher);

    // «Preguntas»: tres fijas del banco y dos al azar de «Banco al azar».
    await staffTab(teacher, 'Preguntas', editor);
    await editor.getByRole('button', { name: 'Añadir del banco' }).click();
    const picking = teacher.getByRole('dialog', { name: 'Añadir del banco' });
    for (const name of ['Capital', 'Planeta plano', 'Fotosíntesis']) await picking.getByRole('checkbox', { name, exact: true }).check();
    await picking.getByRole('button', { name: 'Añadir 3 preguntas' }).click();
    await expect(picking).toHaveCount(0);
    await editor.getByRole('button', { name: 'Añadir al azar' }).click();
    const random = teacher.getByRole('dialog', { name: 'Añadir al azar' });
    await pick(teacher, random, /^Categoría/, 'Banco al azar (3 preguntas)');
    await random.getByLabel(/^Cuántas/).fill('2');
    await random.getByLabel(/^Puntos de cada una/).fill('1');
    await random.getByRole('button', { name: 'Añadir', exact: true }).click();
    await expect(random).toHaveCount(0);
    await expect(editor.getByText('Al azar de «Banco al azar»')).toHaveCount(2);
    await editor.getByRole('button', { name: 'Guardar preguntas' }).click();
    await expect(teacher.getByText('Preguntas guardadas.').first()).toBeVisible();
    await expect(editor.getByText('5 preguntas · 5 puntos')).toBeVisible();
    await accesible(teacher);
    await editor.getByRole('button', { name: 'Cerrar' }).first().click();
    await expect(editor).toHaveCount(0);

    // Publica el cuestionario desde su menú de acciones.
    await teacher.getByRole('button', { name: `Acciones de «${title}»` }).click();
    const published = teacher.waitForResponse((r) => r.request().method() === 'PUT' && r.url().includes(`/items/${quizId}/publication`));
    await teacher.getByRole('menuitem', { name: 'Publicar' }).click();
    expect((await published).ok()).toBe(true);

    // La vista previa del personal: la misma pantalla del intento, que no cuenta (y de paso deja compilada la ruta del intento).
    await classroom(teacher, tenant.host, course.id, quizId);
    const previewButton = teacher.getByRole('button', { name: 'Vista previa' });
    await hydratedControl(previewButton);
    await accesible(teacher);
    await previewButton.click();
    await teacher.waitForURL(new RegExp(`/courses/${course.id}/quizzes/${quizId}/attempt/`));
    await hydrated(teacher);
    await expect(teacher.getByRole('heading', { level: 1, name: 'Vista previa del cuestionario' })).toBeVisible();
    await expect(teacher.getByRole('timer')).toBeVisible();
    await expect(question(teacher, 5)).toBeVisible();
    await accesible(teacher);
    // «Terminar intento» está en el panel de navegación y al pie de la última página; se usa el del pie.
    await teacher.getByRole('button', { name: 'Terminar intento' }).last().click();
    await teacher.getByRole('alertdialog', { name: '¿Terminar el intento?' }).getByRole('button', { name: 'Enviar y terminar' }).click();
    await expect(teacher.getByText('Enviaste el intento.')).toBeVisible();

    // Excepciones por API: A con 1 minuto (para ver vencer el tiempo) y B con un cierre propio dentro de tres días (paso 5).
    await call(teacher, 'PUT', `tenant/courses/${course.id}/quizzes/${quizId}/overrides/${aId}`, { timeLimitMinutes: 1 });
    await call(teacher, 'PUT', `tenant/courses/${course.id}/quizzes/${quizId}/overrides/${bId}`, { closeAt: new Date(Date.now() + 3 * 86_400_000).toISOString() });

    // 2. La estudiante A empieza: el aviso del tiempo, responde, recarga a mitad, marca una pregunta y deja que el tiempo venza.
    const studentA = await pageAs(browser, tenant, a);
    await classroom(studentA, tenant.host, course.id, quizId);
    const details = studentA.getByRole('list', { name: 'Datos del cuestionario' });
    await expect(details).toContainText('Tiempo:1 minuto');
    await expect(details).toContainText('Intentos:0 de 2 usados');
    const comenzar = studentA.getByRole('button', { name: 'Comenzar', exact: true });
    await hydratedControl(comenzar);
    await accesible(studentA);
    await comenzar.click();
    const aviso = studentA.getByRole('alertdialog', { name: 'Tienes 1 minuto' });
    await expect(aviso).toBeVisible();
    await accesible(studentA);
    await aviso.getByRole('button', { name: 'Comenzar ahora' }).click();
    await studentA.waitForURL(new RegExp(`/courses/${course.id}/quizzes/${quizId}/attempt/`));
    await hydrated(studentA);
    await expect(studentA.getByRole('heading', { level: 1, name: 'Intento 1' })).toBeVisible();
    await expect(studentA.getByRole('timer')).toBeVisible();

    const ensayo = 'La fotosíntesis convierte la luz del sol en alimento para la planta.';
    const saved = (position: number) => studentA.waitForResponse((r) => r.request().method() === 'PUT' && r.url().includes(`/answers/${position}`) && r.ok());
    let wait = saved(0);
    await question(studentA, 1).getByRole('radio', { name: 'Quito' }).check();
    await wait;
    wait = saved(1);
    await question(studentA, 2).getByRole('radio', { name: 'Falso' }).check();
    await wait;
    wait = saved(2);
    await question(studentA, 3).getByRole('textbox').fill(ensayo);
    await wait;
    const flagged = studentA.waitForResponse((r) => r.request().method() === 'PUT' && r.url().includes('/flags/3') && r.ok());
    await question(studentA, 4).getByRole('button', { name: 'Marcar para revisar' }).click();
    await flagged;
    await expect(studentA.getByText('Guardado', { exact: true })).toBeVisible();
    await accesible(studentA);

    await studentA.reload();
    await hydrated(studentA);
    await expect(question(studentA, 1).getByRole('radio', { name: 'Quito' })).toBeChecked();
    await expect(question(studentA, 2).getByRole('radio', { name: 'Falso' })).toBeChecked();
    await expect(question(studentA, 3).getByRole('textbox')).toHaveValue(ensayo);
    await expect(question(studentA, 4).getByRole('button', { name: 'Marcar para revisar' })).toHaveAttribute('aria-pressed', 'true');
    const nav = studentA.getByRole('navigation', { name: 'Preguntas del intento' });
    await expect(nav.getByRole('button', { name: 'Pregunta 3: respondida', exact: true })).toBeVisible();
    await expect(nav.getByRole('button', { name: 'Pregunta 4: sin responder, marcada', exact: true })).toBeVisible();

    // El contador llega a 0 y el navegador envía el intento (la tarea periódica del servidor también lo haría): la revisión con su aviso.
    await expect(studentA.getByText('Se acabó el tiempo: el intento se envió con lo que estaba guardado.')).toBeVisible({ timeout: 90_000 });
    await expect(studentA.getByRole('heading', { level: 1, name: 'Revisión del intento 1' })).toBeVisible();
    await accesible(studentA);

    // 3. El profesor califica el ensayo en «Resultados» → «Calificar ensayos».
    await classroom(teacher, tenant.host, course.id, quizId);
    await staffTab(teacher, 'Resultados');
    const intentos = teacher.getByRole('table', { name: 'Intentos del cuestionario' });
    await expect(intentos.getByRole('row', { name: new RegExp(`Persona ${a}`) })).toContainText('Por calificar');
    await expect(teacher.getByRole('heading', { name: 'Excepciones por estudiante' })).toBeVisible();
    await accesible(teacher);
    await teacher.getByRole('button', { name: 'Calificar ensayos' }).click();
    const grading = teacher.getByRole('dialog', { name: 'Calificar ensayos' });
    await expect(grading.getByText(ensayo)).toBeVisible();
    await grading.getByLabel(/^Puntos \(de 0 a 1\)/).fill('1');
    await grading.getByLabel(/^Comentario para el estudiante/).fill('Bien explicado.');
    await accesible(teacher);
    await grading.getByRole('button', { name: 'Guardar calificación' }).click();
    await expect(teacher.getByText('Calificación guardada.').first()).toBeVisible();
    await expect(grading.getByText('Calificada: 1 de 1')).toBeVisible();
    await grading.getByRole('button', { name: 'Cerrar' }).first().click();
    await expect(grading).toHaveCount(0);
    await expect(intentos.getByRole('row', { name: new RegExp(`Persona ${a}`) })).toContainText('Calificado');

    // La columna del cuestionario en el calificador, con la nota de A y la marca «Oculta hasta el cierre».
    await gradesPage(teacher, tenant.host, course.id);
    await expect(await gridCell(teacher, a, title)).toContainText('4,00');
    const header = teacher.getByRole('grid', { name: 'Calificaciones' }).locator('thead tr').nth(1).locator('th', { hasText: title });
    await expect(header).toContainText('Cuestionario');
    await expect(header).toContainText('Oculta hasta el cierre');
    await accesible(teacher);

    // «Mis notas» de A todavía no la muestra.
    await gradesPage(studentA, tenant.host, course.id);
    await expect(studentA.getByRole('heading', { level: 1, name: 'Mis notas' })).toBeVisible();
    // La ausencia solo dice algo con los datos ya pintados: el nombre del curso sale de la misma respuesta de «Mis notas» (mientras carga
    // hay un esqueleto) y la nota oficial no es definitiva porque la columna oculta cuenta como pendiente hasta el cierre.
    await expect(studentA.getByText(`Curso ${tag} de cuestionarios`, { exact: true })).toBeVisible();
    await expect(studentA.getByText('Nota al día', { exact: true })).toBeVisible();
    await expect(studentA.getByText(title)).toHaveCount(0);
    await accesible(studentA);

    // 4. La clave de «Planeta plano» estaba mal: el profesor la corrige en el banco (avisa de los intentos) y recalifica.
    await teacher.goto(`http://${tenant.host}/courses/${course.id}/questions`);
    await hydrated(teacher);
    const editPlaneta = teacher.getByRole('button', { name: 'Editar «Planeta plano»' });
    await hydratedControl(editPlaneta);
    await editPlaneta.click();
    const questionEditor = teacher.getByRole('dialog', { name: 'Editar pregunta: Verdadero o falso' });
    await expect(questionEditor.getByText('Esta pregunta ya tiene intentos')).toBeVisible();
    await expect(questionEditor.getByRole('radio', { name: 'Verdadero' })).toBeChecked();
    await questionEditor.getByRole('radio', { name: 'Falso' }).click();
    await accesible(teacher);
    await questionEditor.getByRole('button', { name: 'Guardar', exact: true }).click();
    await expect(teacher.getByText('Pregunta guardada').first()).toBeVisible();
    await expect(questionEditor).toHaveCount(0);

    await classroom(teacher, tenant.host, course.id, quizId);
    await staffTab(teacher, 'Resultados');
    await expect(teacher.getByRole('heading', { name: 'Acierto por pregunta' })).toBeVisible();
    await teacher.getByRole('button', { name: 'Recalificar «Planeta plano»' }).click();
    const regrading = teacher.getByRole('dialog', { name: 'Recalificar «Planeta plano»' });
    await expect(regrading.getByText(/^1 cambia, 0 bajan, 0 no cambian/)).toBeVisible();
    await accesible(teacher);
    await regrading.getByRole('button', { name: 'Recalificar', exact: true }).click();
    await expect(teacher.getByText('Recalificado: 1 intento cambió.').first()).toBeVisible();
    await expect(regrading).toHaveCount(0);
    await gradesPage(teacher, tenant.host, course.id);
    await expect(await gridCell(teacher, a, title)).toContainText('6,00');

    // 5. El cierre general se adelanta por API: «Mis notas» ya la muestra, sin intervención, y la columna deja de estar oculta.
    await call(teacher, 'PATCH', `tenant/courses/${course.id}/quizzes/${quizId}`, { closeAt: new Date(Date.now() - 60_000).toISOString() });
    await gradesPage(studentA, tenant.host, course.id);
    const t1 = studentA.getByRole('region', { name: 'Trimestre 1' });
    await expect(t1.getByRole('rowheader', { name: new RegExp(`^${title}`) })).toBeVisible();
    await expect(t1.getByText('6,00 de 10')).toBeVisible();
    await accesible(studentA);

    // Cerrar el trimestre se rechaza: la excepción de B mantiene el cuestionario abierto hasta su cierre propio.
    await gradesPage(teacher, tenant.host, course.id);
    await expect(teacher.getByRole('grid', { name: 'Calificaciones' }).locator('thead tr').nth(1).locator('th', { hasText: title })).not.toContainText('Oculta hasta el cierre');
    const closeT1 = teacher.getByRole('button', { name: 'Cerrar «Trimestre 1»' });
    await hydratedControl(closeT1);
    await closeT1.click();
    const closing = teacher.getByRole('dialog', { name: 'Cerrar «Trimestre 1»' });
    await expect(closing.getByRole('list', { name: 'Actividades todavía abiertas' }).getByRole('listitem')).toHaveText([new RegExp(`^${title} — abierta hasta el `)]);
    await expect(closing.getByRole('button', { name: 'Cerrar bloque' })).toBeDisabled();
    await accesible(teacher);
    const structure = await call<{ root: { categories: { id: string; version: number }[] } }>(teacher, 'GET', base);
    const version = structure.root.categories.find((c) => c.id === blockId)!.version;
    const refused = await probe(teacher, `tenant/courses/${course.id}/gradebook/blocks/${blockId}/close`, 'POST', { version });
    expect(refused.status).toBe(409);
    expect(refused.body).toMatchObject({ code: 'GRADEBOOK_OPEN_ACTIVITIES' });
  });

  test('importar Moodle XML: todos los tipos, uno no soportado y una imagen incrustada', async ({ browser, tenant }) => {
    test.skip(!hasStorage, NO_STORAGE_REASON);
    test.setTimeout(180_000);
    const ctx = await browser.newContext();
    abiertos.push(ctx);
    const admin = await ctx.newPage();
    await login(admin, tenant);
    const tag = unique('QX').toUpperCase();
    await admin.goto(`http://${tenant.host}/courses`);
    const course = await call<{ id: string }>(admin, 'POST', 'tenant/courses', { shortName: tag, fullName: `Curso ${tag} con banco de Moodle` });

    await admin.goto(`http://${tenant.host}/courses/${course.id}/questions`);
    await hydrated(admin);
    const importar = admin.getByRole('button', { name: 'Importar', exact: true });
    await hydratedControl(importar);
    await importar.click();
    const importing = admin.getByRole('dialog', { name: 'Importar preguntas' });
    await importing.getByLabel('Archivo (Moodle XML o GIFT)').setInputFiles(join(FIXTURES, 'banco.xml'));
    await importing.getByRole('button', { name: 'Vista previa' }).click();
    await expect(importing.getByText('Moodle XML: se importarán 9 de las 10 preguntas del archivo.')).toBeVisible();
    await expect(importing.getByRole('list', { name: 'Por tipo' }).getByRole('listitem')).toHaveText([
      'Opción única: 1', 'Opción múltiple: 1', 'Verdadero o falso: 1', 'Respuesta corta: 1', 'Numérica: 1', 'Emparejar: 1', 'Ordenar: 1', 'Ensayo: 1', 'Descripción: 1',
    ]);
    await expect(importing.getByRole('list', { name: 'Se omiten (1)' }).getByRole('listitem')).toHaveText(['Pregunta 10 «Área calculada»: el tipo «calculated» no existe en la plataforma.']);
    await accesible(admin);
    await importing.getByRole('button', { name: 'Importar 9 preguntas' }).click();
    await expect(importing).toHaveCount(0);
    await expect(admin.getByText('Se importaron 9 preguntas y 1 categorías nuevas.').first()).toBeVisible();

    // La imagen incrustada se subió al almacenamiento y se ve tras el enunciado en el editor.
    await admin.getByRole('button', { name: 'Editar «Mitad de ocho»' }).click();
    const editor = admin.getByRole('dialog', { name: 'Editar pregunta: Opción única' });
    const image = editor.getByRole('img', { name: 'Imagen 1 de la pregunta' });
    await expect(image).toBeVisible();
    await expect.poll(() => image.evaluate((img: HTMLImageElement) => img.complete && img.naturalWidth > 0)).toBe(true);
    await accesible(admin);
  });
});
