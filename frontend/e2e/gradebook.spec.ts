import { readFile } from 'node:fs/promises';
import type { Browser, BrowserContext, Locator, Page } from '@playwright/test';
import { expectAccessible } from './a11y';
import { expect, login, test, type Tenant } from './fixtures';
import { submitAs } from './support/course-fixtures';
import { call, createUser, hydrated, hydratedControl, loginAs, unique } from './support/site-helpers';

/**
 * El calificador (frente E, entrega 1) de punta a punta. La institución fija la escala sobre 10 con dos equivalencias y una plantilla de
 * tres trimestres; el profesor aplica la plantilla a un curso que ya tenía su libro, crea notas manuales, califica la tarea en su pantalla y
 * las manuales en la cuadrícula, publica una y exonera con motivo; la estudiante ve «Mis notas» sin lo oculto; el profesor cierra el
 * Trimestre 1 (la vista previa lista los 0) y una tarea calificada después sale marcada; exporta e importa CSV con vista previa; y el
 * certificado de aprobación usa la nota oficial. La API prepara los datos (curso, personas, entregas) y el navegador recorre cada paso.
 *
 * Números: tarea «Ensayo final» (sobre 10, fecha en el Trimestre 1) y dos manuales en el Trimestre 1 (sobre 10): «Prueba escrita»
 * (publicada) y «Lección oral» (oculta). A: tarea 8, prueba 9, lección 2 → oficial (8 + 9) / 20 = 8,50 (85 %); con lo oculto
 * (8 + 9 + 2) / 30 = 6,33. B: sin entrega (0 al cerrar), prueba 6, lección exonerada → oficial (0 + 6) / 20 = 3,00 (30 %).
 * Con el cálculo de antes (solo tareas obligatorias) A tendría 80 %: el 85 % del certificado sale del libro.
 */
const abiertos: BrowserContext[] = [];
async function pageAs(browser: Browser, tenant: Tenant, username: string): Promise<Page> {
  const ctx = await browser.newContext();
  abiertos.push(ctx);
  const page = await ctx.newPage();
  await loginAs(page, tenant, username);
  await page.waitForURL(`http://${tenant.host}/`);
  return page;
}

/** Fecha `YYYY-MM-DD` a `days` días de hoy (UTC): los trimestres se fijan alrededor de hoy para que la tarea caiga en el primero. */
const day = (days: number) => new Date(Date.now() + days * 86_400_000).toISOString().slice(0, 10);

/** La fila de una persona en la cuadrícula (por su cabecera de fila). */
const gridRow = (page: Page, username: string) => page.getByRole('grid', { name: 'Calificaciones' }).locator('tbody tr', { has: page.getByRole('rowheader', { name: `Persona ${username}`, exact: true }) });

/** La celda de una persona en un ítem: la columna se busca por el nombre del ítem en la segunda fila de la cabecera. */
async function gridCell(page: Page, username: string, item: string): Promise<Locator> {
  const grid = page.getByRole('grid', { name: 'Calificaciones' });
  await expect(grid.locator('thead tr').nth(1).locator('th', { hasText: item })).toHaveCount(1);
  const c = await grid.evaluate((table, name) => Array.from(table.querySelectorAll('thead tr:nth-child(2) th')).findIndex((th) => (th.textContent ?? '').trim().startsWith(name)), item);
  return gridRow(page, username).locator(`td[data-c="${c}"]`);
}

/** Escribe una nota en una celda manual con el teclado (doble clic abre el editor, Intro confirma) y espera a verla guardada. */
async function typeGrade(page: Page, username: string, item: string, value: string, shown: string): Promise<void> {
  const cell = await gridCell(page, username, item);
  await hydratedControl(cell);
  await cell.dblclick();
  const input = cell.getByRole('textbox', { name: `${item} — Persona ${username}` });
  await input.fill(value);
  await input.press('Enter');
  await expect(input).toHaveCount(0);
  await expect(cell).toContainText(shown);
}

/**
 * Los avisos (toasts) se apilan abajo a la derecha y Radix los mantiene abiertos mientras el puntero está encima (el clic en «Crear» de un
 * diálogo lo deja ahí): taparían los menús de la estructura y axe lo marcaría. Se aparta el puntero y se espera a que se vayan solos.
 */
async function sinAvisos(page: Page): Promise<void> {
  await page.mouse.move(0, 0);
  await expect(page.getByRole('region', { name: /^Notifications/ }).getByRole('status')).toHaveCount(0, { timeout: 15_000 });
}

/**
 * axe con la página asentada: sin avisos encima y desde arriba (la barra superior es fija: tras desplazarse, el menú del nodo raíz queda
 * medio tapado por ella y axe lo cuenta como un objetivo táctil pequeño).
 */
async function accesible(page: Page): Promise<void> {
  await sinAvisos(page);
  await page.evaluate(() => window.scrollTo(0, 0));
  await expectAccessible(page);
}

async function gradesPage(page: Page, host: string, courseId: string): Promise<void> {
  await page.goto(`http://${host}/courses/${courseId}/grades`);
  await hydrated(page);
  await expect(page.getByRole('grid', { name: 'Calificaciones' })).toBeVisible();
}

/** Descarga una exportación desde el menú «Exportar CSV» y devuelve el texto (con su BOM). */
async function exportCsv(page: Page, view: 'Notas oficiales' | 'Libro completo'): Promise<string> {
  const trigger = page.getByRole('button', { name: 'Exportar CSV' });
  await hydratedControl(trigger);
  await trigger.click();
  const download = page.waitForEvent('download');
  await page.getByRole('menuitem', { name: view }).click();
  return (await readFile(await (await download).path())).toString('utf8');
}

/** Una línea del CSV en celdas (`;`; los valores de este curso no llevan `;` ni saltos, solo comillas alrededor de los decimales). */
const cellsOf = (line: string) => line.split(';');

test.describe('calificador', () => {
  test.afterEach(async () => { await Promise.all(abiertos.splice(0).map((c) => c.close().catch(() => undefined))); });

  test('esquema y plantilla, cuadrícula, «Mis notas», cierre del trimestre, CSV y certificado de aprobación', async ({ browser, tenant }) => {
    test.setTimeout(420_000);
    const ctx = await browser.newContext();
    abiertos.push(ctx);
    const admin = await ctx.newPage();
    await login(admin, tenant);
    const tag = unique('GB').toUpperCase();
    const low = tag.toLowerCase();

    // Un curso que ya existía: su libro se creó antes de la plantilla (raíz «Suma de puntos»), así que el profesor la aplica a mano.
    await admin.goto(`http://${tenant.host}/courses`);
    const course = await call<{ id: string }>(admin, 'POST', 'tenant/courses', { shortName: tag, fullName: `Curso ${tag} del calificador` });
    const section = await call<{ id: string }>(admin, 'POST', `tenant/courses/${course.id}/sections`, { title: 'Unidad 1' });
    const dueAt = `${day(7)}T17:00:00Z`;
    const task = await call<{ itemId: string }>(admin, 'POST', `tenant/courses/${course.id}/assignments/sections/${section.id}`, {
      title: 'Ensayo final', instructions: 'Escribe un ensayo sobre la unidad.', acceptFiles: false, acceptText: true, acceptLink: false, maxPoints: 10, dueAt,
    });
    await call(admin, 'PUT', `tenant/sections/${section.id}/publication`, { status: 'PUBLISHED' });
    await call(admin, 'PUT', `tenant/items/${task.itemId}/publication`, { status: 'PUBLISHED' });
    const a = `alu-${low}`;
    const b = `alub-${low}`;
    const prof = `prof-${low}`;
    const aId = await createUser(admin, tenant, a);
    const bId = await createUser(admin, tenant, b);
    const profId = await createUser(admin, tenant, prof);
    await call(admin, 'POST', `tenant/courses/${course.id}/enrollments`, { userIds: [aId, bId], roleCode: 'student' });
    await call(admin, 'POST', `tenant/courses/${course.id}/enrollments`, { userIds: [profId], roleCode: 'teacher' });
    const before = await call<{ root: { method: string; categories: unknown[] } }>(admin, 'GET', `tenant/courses/${course.id}/gradebook/structure`);
    expect(before.root).toMatchObject({ method: 'SUM', categories: [] });
    await submitAs(browser, tenant, a, course.id, task.itemId);

    // 1. La institución: escala sobre 10, nota mínima 7 y dos equivalencias; plantilla de tres trimestres (33,33 + 33,33 + 33,34).
    await admin.goto(`http://${tenant.host}/admin/grading`);
    await hydrated(admin);
    const scheme = admin.getByRole('region', { name: 'Esquema de calificación' });
    const addBand = scheme.getByRole('button', { name: 'Añadir rango' });
    await hydratedControl(addBand);
    await scheme.getByLabel('Escala', { exact: true }).selectOption('10');
    await scheme.getByLabel('Nota mínima para aprobar', { exact: true }).fill('7');
    await addBand.click();
    const band1 = scheme.getByRole('group', { name: 'Rango 1' });
    await band1.getByLabel('Hasta', { exact: true }).fill('6,99');
    await band1.getByLabel('Etiqueta', { exact: true }).fill('Próximo a alcanzar');
    await addBand.click();
    const band2 = scheme.getByRole('group', { name: 'Rango 2' });
    await expect(band2.getByLabel('Desde', { exact: true })).toHaveValue('7');
    await band2.getByLabel('Etiqueta', { exact: true }).fill('Domina los aprendizajes');
    await scheme.getByRole('button', { name: 'Guardar el esquema' }).click();
    await expect(admin.getByText('Esquema guardado.').first()).toBeVisible();

    const template = admin.getByRole('region', { name: 'Plantilla de estructura' });
    const trimestres = [
      { name: 'Trimestre 1', weight: '33,33', from: day(-60), to: day(30) },
      { name: 'Trimestre 2', weight: '33,33', from: day(31), to: day(120) },
      { name: 'Trimestre 3', weight: '33,34', from: day(121), to: day(210) },
    ];
    for (const _ of trimestres) await template.getByRole('button', { name: 'Añadir bloque' }).click();
    const nodes = template.getByRole('list', { name: 'Primer nivel' }).getByRole('listitem');
    await expect(nodes).toHaveCount(3);
    for (const [i, tr] of trimestres.entries()) {
      const node = nodes.nth(i);
      await node.getByLabel('Nombre', { exact: true }).fill(tr.name);
      await node.getByLabel('Porcentaje', { exact: true }).fill(tr.weight);
      await node.getByLabel('Desde', { exact: true }).fill(tr.from);
      await node.getByLabel('Hasta', { exact: true }).fill(tr.to);
    }
    await expect(template.getByText(/^Los porcentajes suman 100/)).toBeVisible();
    await template.getByRole('button', { name: 'Guardar la plantilla' }).click();
    await expect(admin.getByText('Plantilla guardada.').first()).toBeVisible();
    // Cada bloque guardado tiene su identificador (el cierre por periodo empareja por él).
    await expect(template.getByText(/^Identificador /)).toHaveCount(3);
    await accesible(admin);

    // 2. El profesor entra por la cabecera del curso a «Calificaciones» → «Estructura» y aplica la plantilla.
    const teacher = await pageAs(browser, tenant, prof);
    await teacher.goto(`http://${tenant.host}/courses/${course.id}`);
    await hydrated(teacher);
    const toGrades = teacher.getByRole('main').getByRole('link', { name: 'Calificaciones' });
    await hydratedControl(toGrades);
    await toGrades.click();
    await teacher.waitForURL(`**/courses/${course.id}/grades`);
    await hydrated(teacher);
    const structureTab = teacher.getByRole('tab', { name: 'Estructura' });
    await hydratedControl(structureTab);
    await structureTab.click();
    await expect(teacher.getByRole('list', { name: 'Estructura del libro' })).toBeVisible();
    await expect(teacher.getByRole('group', { name: 'Trimestre 1' })).toHaveCount(0);
    await teacher.getByRole('button', { name: 'Aplicar la plantilla de la institución' }).click();
    await teacher.getByRole('alertdialog').getByRole('button', { name: 'Aplicar la plantilla' }).click();
    await expect(teacher.getByText('Plantilla aplicada.').first()).toBeVisible();
    for (const tr of trimestres) await expect(teacher.getByRole('group', { name: tr.name })).toBeVisible();
    // La tarea cae sola en el Trimestre 1 por su fecha de entrega.
    await expect(teacher.getByRole('list', { name: 'Contenido de «Trimestre 1»' }).getByText('Ensayo final')).toBeVisible();

    // Dos notas manuales en el Trimestre 1 y una en el Trimestre 2; nacen ocultas.
    const addItem = async (block: string, name: string) => {
      await teacher.getByRole('button', { name: `Acciones de «${block}»` }).click();
      await teacher.getByRole('menuitem', { name: 'Añadir ítem' }).click();
      const dialog = teacher.getByRole('dialog', { name: `Nuevo ítem en «${block}»` });
      await expect(dialog.getByText('Nace oculto para los estudiantes: publícalo cuando quieras.')).toBeVisible();
      await dialog.getByLabel('Nombre', { exact: true }).fill(name);
      await dialog.getByLabel('Puntos máximos').fill('10');
      await dialog.getByRole('button', { name: 'Crear' }).click();
      await expect(dialog).toHaveCount(0);
      await expect(teacher.getByRole('list', { name: `Contenido de «${block}»` }).getByText(name, { exact: true })).toBeVisible();
    };
    await addItem('Trimestre 1', 'Prueba escrita');
    await addItem('Trimestre 1', 'Lección oral');
    await addItem('Trimestre 2', 'Proyecto');
    await accesible(teacher);

    // 3. Califica la tarea de A en su pantalla de siempre.
    await teacher.goto(`http://${tenant.host}/courses/${course.id}/assignments/${task.itemId}`);
    await hydrated(teacher);
    const submitted = teacher.getByRole('table', { name: 'Entregas de los estudiantes' }).getByRole('button', { name: `Persona ${a}` });
    await hydratedControl(submitted);
    await submitted.click();
    const sheet = teacher.getByRole('dialog');
    await sheet.getByLabel(/^Puntos/).fill('8');
    await sheet.getByRole('button', { name: 'Guardar calificación' }).click();
    await expect(teacher.getByText('Calificación guardada', { exact: true })).toBeVisible();

    // 4. En la cuadrícula: las manuales con el teclado, publicar «Prueba escrita» y exonerar a B en «Lección oral» con motivo.
    await gradesPage(teacher, tenant.host, course.id);
    await expect(await gridCell(teacher, a, 'Ensayo final')).toContainText('8,00');
    await typeGrade(teacher, a, 'Prueba escrita', '9', '9,00');
    await typeGrade(teacher, a, 'Lección oral', '2', '2,00');
    await typeGrade(teacher, b, 'Prueba escrita', '6', '6,00');
    await teacher.getByRole('button', { name: 'Publicar «Prueba escrita»' }).click();
    await expect(teacher.getByRole('button', { name: 'Ocultar «Prueba escrita»' })).toBeVisible();
    await expect(teacher.getByRole('button', { name: 'Publicar «Lección oral»' })).toBeVisible();
    const exemptCell = await gridCell(teacher, b, 'Lección oral');
    await exemptCell.click();
    const selected = teacher.getByRole('region', { name: 'Celda seleccionada' });
    await expect(selected).toContainText(`Persona ${b} · Lección oral`);
    await selected.getByRole('button', { name: 'Exonerar' }).click();
    const exempt = teacher.getByRole('dialog', { name: `Exonerar a Persona ${b} en «Lección oral»` });
    await exempt.getByRole('button', { name: 'Exonerar' }).click();
    await expect(exempt.getByText('Escribe el motivo.')).toBeVisible();
    await exempt.getByLabel('Motivo').fill('Certificado médico');
    await exempt.getByRole('button', { name: 'Exonerar' }).click();
    await expect(exempt).toHaveCount(0);
    await expect(exemptCell).toContainText('Exonerado');
    // Totales del curso: la vista previa cuenta lo oculto (6,33); la oficial, solo lo publicado (8,50).
    const rowA = gridRow(teacher, a);
    await expect(rowA.locator('td').nth(-2)).toHaveText(/^6,33/);
    await expect(rowA.locator('td').last()).toHaveText(/^8,50/);
    await accesible(teacher);

    // 5. La estudiante A ve «Mis notas» desde la cabecera del curso: lo publicado y la tarea, nada de lo oculto.
    const studentA = await pageAs(browser, tenant, a);
    await studentA.goto(`http://${tenant.host}/courses/${course.id}`);
    await hydrated(studentA);
    const toMine = studentA.getByRole('main').getByRole('link', { name: 'Mis notas' });
    await hydratedControl(toMine);
    await toMine.click();
    await studentA.waitForURL(`**/courses/${course.id}/grades`);
    await expect(studentA.getByRole('heading', { level: 1, name: 'Mis notas' })).toBeVisible();
    await expect(studentA.getByText('8,50', { exact: true })).toBeVisible();
    await expect(studentA.getByText('Equivalencia: Domina los aprendizajes')).toBeVisible();
    const t1 = studentA.getByRole('region', { name: 'Trimestre 1' });
    await expect(t1.getByRole('rowheader', { name: /^Prueba escrita/ })).toBeVisible();
    await expect(t1.getByRole('rowheader', { name: /^Ensayo final/ })).toBeVisible();
    await expect(t1.getByText('9,00 de 10')).toBeVisible();
    await expect(studentA.getByText('Lección oral')).toHaveCount(0);
    await expect(studentA.getByText('Proyecto')).toHaveCount(0);
    await expect(studentA.getByText('6,33')).toHaveCount(0);
    await accesible(studentA);

    // 6. El profesor cierra el Trimestre 1: la vista previa dice cuántas notas guarda y qué contará 0 (la tarea que B no entregó).
    await gradesPage(teacher, tenant.host, course.id);
    const closeT1 = teacher.getByRole('button', { name: 'Cerrar «Trimestre 1»' });
    await hydratedControl(closeT1);
    await closeT1.click();
    const closing = teacher.getByRole('dialog', { name: 'Cerrar «Trimestre 1»' });
    await expect(closing.getByText('Se guardará la nota de 2 estudiantes.')).toBeVisible();
    const zeros = closing.getByRole('list', { name: 'Contarán 0 al cerrar' }).getByRole('listitem');
    await expect(zeros).toHaveText([`Persona ${b} — Ensayo final`]);
    await expect(closing.getByText('Entregas sin calificar')).toHaveCount(0);
    await accesible(teacher);
    await closing.getByRole('button', { name: 'Cerrar bloque' }).click();
    await expect(teacher.getByText('«Trimestre 1» cerrado.').first()).toBeVisible();
    await expect(teacher.getByRole('button', { name: 'Reabrir «Trimestre 1»' })).toBeVisible();
    await expect(await gridCell(teacher, b, 'Ensayo final')).toContainText('0,00');

    // 7. B entrega después del cierre y el profesor la califica: la foto manda (sigue 0) y la celda sale marcada.
    await submitAs(browser, tenant, b, course.id, task.itemId);
    await call(teacher, 'PUT', `tenant/courses/${course.id}/assignments/${task.itemId}/submissions/${bId}/grade`, { points: 7, feedback: null });
    await gradesPage(teacher, tenant.host, course.id);
    const late = await gridCell(teacher, b, 'Ensayo final');
    await expect(late).toContainText('0,00');
    await expect(late.getByText('Cambió después del cierre')).toHaveCount(1);
    await expect((await gridCell(teacher, a, 'Ensayo final')).getByText('Cambió después del cierre')).toHaveCount(0);

    // 8. Exportar: la oficial solo trae lo publicado (y las tareas), con BOM, «;» y coma decimal; la completa, también lo oculto.
    const official = await exportCsv(teacher, 'Notas oficiales');
    expect(official.charCodeAt(0)).toBe(0xfeff);
    const officialLines = official.slice(1).split(/\r?\n/).filter(Boolean);
    const officialHeader = cellsOf(officialLines[0]!);
    expect(officialHeader.slice(0, 2)).toEqual(['Usuario', 'Nombre']);
    expect(officialHeader).toEqual(expect.arrayContaining(['Ensayo final', 'Prueba escrita', 'Total del curso']));
    expect(officialHeader).not.toContain('Lección oral');
    expect(officialHeader).not.toContain('Proyecto');
    const officialA = cellsOf(officialLines.find((l) => l.startsWith(`${a};`))!);
    expect(officialA[officialHeader.indexOf('Total del curso')]).toBe('"8,50"');

    const full = await exportCsv(teacher, 'Libro completo');
    const fullLines = full.slice(1).split(/\r?\n/).filter(Boolean);
    const header = cellsOf(fullLines[0]!);
    expect(header).toEqual(expect.arrayContaining(['Lección oral', 'Proyecto']));

    // 9. Importar el libro completo exportado con «Proyecto» rellenado (y una persona que no es del curso): vista previa y luego aplicar.
    const proyecto = header.indexOf('Proyecto');
    const withProject = (username: string, value: string) => {
      const cells = cellsOf(fullLines.find((l) => l.startsWith(`${username};`))!);
      cells[proyecto] = value;
      return cells.join(';');
    };
    const stranger = header.map((_, i) => (i === 0 ? 'nadie-del-curso' : i === proyecto ? '5' : ''));
    const csv = `﻿${[fullLines[0], withProject(a, '9,5'), withProject(b, '7'), stranger.join(';')].join('\r\n')}\r\n`;
    await teacher.getByRole('button', { name: 'Importar CSV' }).click();
    const importing = teacher.getByRole('dialog', { name: 'Importar notas' });
    await importing.getByLabel('Archivo CSV').setInputFiles({ name: 'notas.csv', mimeType: 'text/csv', buffer: Buffer.from(csv, 'utf8') });
    await importing.getByRole('button', { name: 'Vista previa' }).click();
    await expect(importing.getByText('3 filas · 1 con errores · 2 con cambios (2 notas)')).toBeVisible();
    await expect(importing.getByText(/«Ensayo final»: es una tarea; se califica en su pantalla.$/)).toBeVisible();
    const preview = importing.getByRole('table', { name: 'Filas del archivo' });
    await expect(preview.getByRole('row', { name: /nadie-del-curso/ })).toContainText('No es estudiante del curso o no la ves.');
    await expect(preview.getByRole('row', { name: new RegExp(`Persona ${a}`) })).toContainText('Con cambios');
    await accesible(teacher);
    await importing.getByRole('button', { name: 'Importar', exact: true }).click();
    await expect(teacher.getByText('2 notas importadas.').first()).toBeVisible();
    await expect(importing).toHaveCount(0);
    await expect(await gridCell(teacher, a, 'Proyecto')).toContainText('9,50');
    await expect(await gridCell(teacher, b, 'Proyecto')).toContainText('7,00');

    // 10. El certificado de aprobación usa la nota oficial del libro: A 85 % (no el 80 % de solo la tarea), B 30 % (la foto del cierre,
    //     aunque su tarea ya tenga 7). «Proyecto» sigue oculto: no entra.
    await call(admin, 'PUT', `tenant/courses/${course.id}/certificate`, { participation: false, approval: true, minAttendancePercent: null, minGradePercent: 70, requireEndorsement: false });
    await teacher.goto(`http://${tenant.host}/courses/${course.id}/certificates`);
    await hydrated(teacher);
    const participants = teacher.getByRole('table', { name: 'Participantes' });
    await expect(participants.getByRole('row', { name: new RegExp(`Persona ${a}`) })).toContainText('85%');
    await expect(participants.getByRole('row', { name: new RegExp(`Persona ${b}`) })).toContainText('30%');
  });
});
