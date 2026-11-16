import type { Browser, BrowserContext, Page } from '@playwright/test';
import { expectAccessible } from './a11y';
import { expect, login, test, type Tenant } from './fixtures';
import { assignPeriod, buildCourseFixture, createPeriod, setPeriodStatus, type CourseFixture } from './support/course-fixtures';
import { call, hydrated, hydratedControl, loginAs, probe, unique } from './support/site-helpers';

/**
 * Periodo académico, de punta a punta (spec §9 punto 1): crear, asignar y activar; cerrar (el curso pasa a solo lectura);
 * el curso cerrado sale de la lista por defecto y va a «Anteriores»; reabrir devuelve la escritura.
 * La API prepara lo que el escenario no prueba; cada escenario construye su propio curso y su propio periodo.
 */

const AVISO = 'Periodo cerrado: este curso es de solo lectura';

/** Contextos abiertos por el escenario en curso: se cierran todos al terminar, pase o falle. */
const abiertos: BrowserContext[] = [];
async function abrir(browser: Browser): Promise<BrowserContext> {
  const ctx = await browser.newContext();
  abiertos.push(ctx);
  return ctx;
}

async function adminPage(browser: Browser, tenant: Tenant): Promise<Page> {
  const page = await (await abrir(browser)).newPage();
  await login(page, tenant);
  return page;
}

async function userPage(browser: Browser, tenant: Tenant, username: string): Promise<Page> {
  const page = await (await abrir(browser)).newPage();
  await loginAs(page, tenant, username);
  await page.waitForURL(`http://${tenant.host}/`);
  return page;
}

async function periodsPage(page: Page, host: string): Promise<void> {
  await page.goto(`http://${host}/admin/periods`);
  await hydrated(page);
}

/** Un curso del fixture dentro de un periodo activo, creado y asignado por la API. */
async function courseInActivePeriod(admin: Page, browser: Browser, tenant: Tenant, prefix: string): Promise<{ fx: CourseFixture; tag: string; periodId: string; periodName: string }> {
  const tag = unique(prefix).toUpperCase();
  const fx = await buildCourseFixture(admin, browser, tenant, tag);
  const periodName = `Semestre ${tag}`;
  const periodId = await createPeriod(admin, periodName);
  await assignPeriod(admin, fx.courseId, periodId);
  await setPeriodStatus(admin, periodId, 'ACTIVE');
  return { fx, tag, periodId, periodName };
}

const submissionPath = (fx: CourseFixture) => `tenant/courses/${fx.courseId}/assignments/${fx.assignmentId}/submission`;

/** Abre la entrega de la alumna en el panel del docente y devuelve la hoja de calificación. */
async function openGradeSheet(page: Page, host: string, fx: CourseFixture) {
  await page.goto(`http://${host}/courses/${fx.courseId}/assignments/${fx.assignmentId}`);
  await hydrated(page);
  const student = page.getByRole('table', { name: 'Entregas de los estudiantes' }).getByRole('button', { name: `Persona ${fx.studentUsername}` });
  await hydratedControl(student);
  await student.click();
  const sheet = page.getByRole('dialog');
  await expect(sheet.getByLabel(/^Puntos/)).toBeVisible();
  return sheet;
}

test.describe('periodo académico', () => {
  test.afterEach(async () => { await Promise.all(abiertos.splice(0).map((c) => c.close().catch(() => undefined))); });

  test('el administrador crea un periodo, lo asigna a un curso desde Ajustes y lo activa', async ({ browser, tenant }) => {
    test.setTimeout(150_000);
    const admin = await adminPage(browser, tenant);
    const tag = unique('PC').toUpperCase();
    const fx = await buildCourseFixture(admin, browser, tenant, tag);
    const name = `Año lectivo ${tag}`;

    // Crear: «Periodos» → «Nuevo periodo».
    await periodsPage(admin, tenant.host);
    const create = admin.getByRole('button', { name: 'Nuevo periodo' });
    await hydratedControl(create);
    await create.click();
    const dialog = admin.getByRole('dialog');
    await dialog.getByLabel(/^Nombre/).fill(name);
    await dialog.getByLabel(/^Código/).fill(tag);
    await dialog.getByRole('button', { name: 'Crear', exact: true }).click();
    await expect(dialog).toHaveCount(0);
    const row = admin.getByRole('row', { name: new RegExp(name) });
    await expect(row.getByText('Planificado')).toBeVisible();
    await expectAccessible(admin);

    // Asignar desde los Ajustes del curso (un periodo planificado admite cursos).
    await admin.goto(`http://${tenant.host}/courses/${fx.courseId}?tab=settings`);
    await hydrated(admin);
    const selector = admin.getByRole('combobox', { name: 'Periodo' });
    await hydratedControl(selector);
    await selector.click();
    await admin.getByRole('option', { name: `${name} · Planificado` }).click();
    await admin.getByRole('button', { name: 'Guardar', exact: true }).click();
    await expect(admin.getByText('Cambios guardados', { exact: true })).toBeVisible();
    const periodId = (await call<{ periodId: string | null }>(admin, 'GET', `tenant/courses/${fx.courseId}`)).periodId;
    expect(periodId).not.toBeNull();

    // Activar: la fila cuenta el curso y pasa a «Activo».
    await periodsPage(admin, tenant.host);
    await expect(row.getByRole('cell', { name: '1', exact: true })).toBeVisible();
    const activate = row.getByRole('button', { name: `Activar ${name}` });
    await hydratedControl(activate);
    await activate.click();
    await expect(admin.getByText('Periodo activado', { exact: true })).toBeVisible();
    await expect(row.getByText('Activo', { exact: true })).toBeVisible();
    await expect(row.getByRole('button', { name: `Cerrar ${name}` })).toBeVisible();
    expect((await call<{ id: string; status: string }[]>(admin, 'GET', 'tenant/periods')).find((p) => p.id === periodId)?.status).toBe('ACTIVE');
  });

  test('al cerrarlo, la confirmación cuenta los cursos, la alumna no puede entregar y el docente no puede calificar', async ({ browser, tenant }) => {
    test.setTimeout(180_000);
    const admin = await adminPage(browser, tenant);
    const { fx, periodName } = await courseInActivePeriod(admin, browser, tenant, 'PX');

    // Cerrar por la interfaz: la confirmación dice cuántos cursos quedan en solo lectura.
    await periodsPage(admin, tenant.host);
    const row = admin.getByRole('row', { name: new RegExp(periodName) });
    const close = row.getByRole('button', { name: `Cerrar ${periodName}` });
    await hydratedControl(close);
    await close.click();
    const confirm = admin.getByRole('alertdialog');
    await expect(confirm.getByText('1 curso quedará en solo lectura.')).toBeVisible();
    await expect(confirm.getByText('Nadie podrá modificarlos hasta que reabras el periodo.')).toBeVisible();
    await expectAccessible(admin);
    await confirm.getByRole('button', { name: 'Cerrar periodo' }).click();
    await expect(admin.getByText('Periodo cerrado', { exact: true })).toBeVisible();
    await expect(row.getByText('Cerrado', { exact: true })).toBeVisible();
    await expect(row.getByRole('button', { name: `Reabrir ${periodName}` })).toBeVisible();

    // La alumna abre la tarea: lee el aviso, ve su entrega y no tiene formulario ni «Reemplazar entrega».
    const student = await userPage(browser, tenant, fx.studentUsername);
    await student.goto(`http://${tenant.host}/courses/${fx.courseId}/learn?item=${fx.assignmentId}`);
    await hydrated(student);
    await expect(student.getByText(AVISO).first()).toBeVisible();
    await expect(student.getByRole('region', { name: 'Tu entrega' })).toBeVisible();
    await expect(student.getByRole('button', { name: 'Reemplazar entrega' })).toHaveCount(0);
    await expect(student.getByRole('button', { name: 'Entregar', exact: true })).toHaveCount(0);
    await expectAccessible(student);
    // Y por la API, el servidor lo rechaza con el código del periodo.
    const submit = await probe(student, submissionPath(fx), 'PUT', { text: 'Intento con el periodo cerrado.', linkUrl: null, assetIds: [] });
    expect(submit.status).toBe(409);
    expect(submit.body).toMatchObject({ code: 'COURSE_READ_ONLY' });

    // El docente ve la entrega, con el aviso, y la calificación está desactivada.
    const teacher = await userPage(browser, tenant, fx.teacherUsername);
    const sheet = await openGradeSheet(teacher, tenant.host, fx);
    await expect(teacher.getByText(AVISO).first()).toBeVisible();
    await expect(sheet.getByText('Mi ensayo sobre la unidad, con un texto de ejemplo.')).toBeVisible();
    await expect(sheet.getByLabel(/^Puntos/)).toBeDisabled();
    await expect(sheet.getByRole('button', { name: 'Guardar calificación' })).toBeDisabled();
    await expectAccessible(teacher);
    const studentId = (await call<{ content: { user: { id: string } }[] }>(admin, 'GET', `tenant/courses/${fx.courseId}/participants?size=50&query=${encodeURIComponent(fx.studentUsername)}`)).content[0]!.user.id;
    const grade = await probe(teacher, `tenant/courses/${fx.courseId}/assignments/${fx.assignmentId}/submissions/${studentId}/grade`, 'PUT', { points: 7, feedback: null });
    expect(grade.status).toBe(409);
    expect(grade.body).toMatchObject({ code: 'COURSE_READ_ONLY' });
  });

  test('un curso cerrado pasa a «Anteriores» en «Mis cursos» y sale de la lista por defecto; «Todos los periodos» lo trae', async ({ browser, tenant }) => {
    test.setTimeout(150_000);
    const admin = await adminPage(browser, tenant);
    const { fx, tag, periodId } = await courseInActivePeriod(admin, browser, tenant, 'PA');
    const card = (page: Page) => page.getByRole('link', { name: new RegExp(`Curso ${tag}`) });

    // Lista por defecto del administrador (periodos activos): con el periodo activo el curso está; se busca por su código para no depender de la página.
    await admin.goto(`http://${tenant.host}/courses`);
    await hydrated(admin);
    const search = admin.getByRole('textbox', { name: 'Buscar cursos' });
    await hydratedControl(search);
    await search.fill(tag);
    await expect(card(admin)).toBeVisible();

    await setPeriodStatus(admin, periodId, 'CLOSED');
    await admin.reload();
    await hydrated(admin);
    await hydratedControl(search);
    await search.fill(tag);
    await expect(admin.getByText('No hay cursos que mostrar')).toBeVisible();
    await expect(card(admin)).toHaveCount(0);
    const filter = admin.getByRole('combobox', { name: 'Periodo' });
    await hydratedControl(filter);
    await filter.click();
    await admin.getByRole('option', { name: 'Todos los periodos' }).click();
    await expect(card(admin)).toBeVisible();

    // La alumna: en «Mis cursos» y en el inicio el curso va a «Anteriores».
    const student = await userPage(browser, tenant, fx.studentUsername);
    await expect(student.getByRole('region', { name: 'Anteriores' }).getByRole('link', { name: new RegExp(`Curso ${tag}`) })).toBeVisible();
    await student.goto(`http://${tenant.host}/courses`);
    await hydrated(student);
    const previous = student.getByRole('region', { name: 'Anteriores' });
    await expect(previous.getByRole('link', { name: new RegExp(`Curso ${tag}`) })).toBeVisible();
    await expectAccessible(student);
  });

  test('al reabrir el periodo, la alumna vuelve a entregar y el docente califica', async ({ browser, tenant }) => {
    test.setTimeout(180_000);
    const admin = await adminPage(browser, tenant);
    const { fx, periodId, periodName } = await courseInActivePeriod(admin, browser, tenant, 'PR');
    await setPeriodStatus(admin, periodId, 'CLOSED');

    // Reabrir por la interfaz.
    await periodsPage(admin, tenant.host);
    const row = admin.getByRole('row', { name: new RegExp(periodName) });
    const reopen = row.getByRole('button', { name: `Reabrir ${periodName}` });
    await hydratedControl(reopen);
    await reopen.click();
    await expect(admin.getByText('Periodo reabierto', { exact: true })).toBeVisible();
    await expect(row.getByText('Activo', { exact: true })).toBeVisible();

    // La alumna reemplaza su entrega por la interfaz; el aviso ya no está.
    const student = await userPage(browser, tenant, fx.studentUsername);
    await student.goto(`http://${tenant.host}/courses/${fx.courseId}/learn?item=${fx.assignmentId}`);
    await hydrated(student);
    const replace = student.getByRole('button', { name: 'Reemplazar entrega' });
    await hydratedControl(replace);
    await expect(student.getByText(AVISO)).toHaveCount(0);
    await replace.click();
    await student.getByRole('textbox', { name: /^Texto/ }).fill('Mi ensayo corregido tras reabrir el periodo.');
    await student.getByRole('button', { name: 'Entregar', exact: true }).click();
    await expect(student.getByTestId('assignment-status')).toContainText('Entregada');
    await expect(student.getByRole('region', { name: 'Tu entrega' })).toContainText('Mi ensayo corregido tras reabrir el periodo.');

    // El docente la califica.
    const teacher = await userPage(browser, tenant, fx.teacherUsername);
    const sheet = await openGradeSheet(teacher, tenant.host, fx);
    await expect(teacher.getByText(AVISO)).toHaveCount(0);
    await expect(sheet.getByText('Mi ensayo corregido tras reabrir el periodo.')).toBeVisible();
    await sheet.getByLabel(/^Puntos/).fill('9');
    await sheet.getByRole('button', { name: 'Guardar calificación' }).click();
    await expect(teacher.getByText('Calificación guardada', { exact: true })).toBeVisible();
    await expect(sheet).toHaveCount(0);
    await expect(teacher.getByRole('table', { name: 'Entregas de los estudiantes' }).getByRole('row', { name: new RegExp(`Persona ${fx.studentUsername}`) })).toContainText('Calificada');
  });
});
