import type { Browser, BrowserContext, Page } from '@playwright/test';
import { expectAccessible } from './a11y';
import { expect, login, test, type Tenant } from './fixtures';
import { addSections, buildCourseFixture, type CourseFixture, type SectionsFixture } from './support/course-fixtures';
import { call, createUser, hydrated, hydratedControl, loginAs, probe, unique } from './support/site-helpers';

/**
 * Paralelos del curso, de punta a punta: la API prepara los datos (rápido) y el navegador recorre solo lo que cada escenario prueba.
 * Cada escenario construye su propio curso para no depender del orden ni de los otros.
 */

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

async function groupsPage(page: Page, host: string, courseId: string): Promise<void> {
  await page.goto(`http://${host}/courses/${courseId}/groups`);
  await hydrated(page);
}

test.describe('paralelos', () => {
  test.afterEach(async () => { await Promise.all(abiertos.splice(0).map((c) => c.close().catch(() => undefined))); });

  test('un administrador crea un paralelo, añade a una persona y separa el curso', async ({ browser, tenant }) => {
    test.setTimeout(120_000);
    const page = await adminPage(browser, tenant);
    const tag = unique('G');
    const fx: CourseFixture = await buildCourseFixture(page, browser, tenant, tag.toUpperCase());

    // Se llega por el menú «Gestionar» del curso, como lo haría una persona.
    await page.goto(`http://${tenant.host}/courses/${fx.courseId}`);
    await hydrated(page);
    const manage = page.getByRole('button', { name: 'Gestionar' });
    await hydratedControl(manage);
    await manage.click();
    await page.getByRole('menuitem', { name: 'Paralelos' }).click();
    await page.waitForURL(`**/courses/${fx.courseId}/groups`);
    await expect(page.getByRole('heading', { name: 'Paralelos del curso' })).toBeVisible();

    // Curso nuevo: sin paralelos, el estado vacío ofrece crear el primero.
    await expect(page.getByText('Este curso aún no tiene paralelos')).toBeVisible();
    const create = page.getByRole('button', { name: 'Crear paralelo' });
    await hydratedControl(create);
    await create.click();
    const dialog = page.getByRole('dialog');
    await dialog.getByLabel(/^Nombre/).fill('Matutino');
    await dialog.getByRole('button', { name: 'Crear', exact: true }).click();
    await expect(dialog).toHaveCount(0);
    const row = page.getByRole('row', { name: /Matutino/ });
    await expect(row).toBeVisible();

    // Abre el paralelo y añade a la alumna matriculada.
    await row.getByRole('button', { name: 'Matutino', exact: true }).click();
    await expect(page.getByRole('heading', { name: 'Miembros de Matutino' })).toBeVisible();
    const add = page.getByRole('button', { name: 'Añadir personas' });
    await hydratedControl(add);
    await add.click();
    const adding = page.getByRole('dialog');
    await adding.getByLabel('Buscar personas').fill(fx.studentUsername);
    await adding.getByRole('checkbox', { name: new RegExp(fx.studentUsername) }).check();
    await adding.getByRole('button', { name: 'Añadir', exact: true }).click();
    await expect(adding.getByText('Añadido')).toBeVisible();
    await adding.getByRole('button', { name: 'Listo' }).click();
    await expect(page.getByRole('list', { name: 'Estudiantes' }).getByText(`Persona ${fx.studentUsername}`)).toBeVisible();
    await expect(row.getByRole('cell').filter({ hasText: /^1$/ }).first()).toBeVisible();

    // Cambia el modo a «Separados» y comprueba que el servidor lo guardó.
    const separate = page.getByRole('radio', { name: /^Separados/ });
    await hydratedControl(separate);
    // El valor del grupo de radios viene del servidor y cambia al terminar de guardar: se hace clic y se espera al aviso, no a `check()`.
    await separate.click();
    await expect(separate).toBeChecked();
    await expect(page.getByRole('status').filter({ hasText: 'Modo guardado' })).toBeVisible();
    expect((await call<{ groupMode: string }>(page, 'GET', `tenant/courses/${fx.courseId}`)).groupMode).toBe('SEPARATE');
    // La docente del fixture sigue sin paralelo: la pantalla avisa que ve todo hasta que se le asigne uno.
    await expect(page.getByText('Docentes sin paralelo asignado ven todos los paralelos')).toBeVisible();

    await expectAccessible(page);
  });

  test('la docente sin edición del paralelo A ve y califica solo a los suyos y no edita el contenido', async ({ browser, tenant }) => {
    test.setTimeout(180_000);
    const admin = await adminPage(browser, tenant);
    const tag = unique('S');
    const fx: SectionsFixture = await addSections(admin, browser, tenant, await buildCourseFixture(admin, browser, tenant, tag.toUpperCase()), tag);
    await call(admin, 'PUT', `tenant/courses/${fx.courseId}/groups/mode`, { mode: 'SEPARATE' });

    const ctx = await abrir(browser);
    const page = await ctx.newPage();
    await loginAs(page, tenant, fx.assistantUsername);
    await page.waitForURL(`http://${tenant.host}/`);

    // Entregas: aparece la alumna del A y no la del B.
    await page.goto(`http://${tenant.host}/courses/${fx.courseId}/assignments/${fx.assignmentId}`);
    await hydrated(page);
    const table = page.getByRole('table', { name: 'Entregas de los estudiantes' });
    await expect(table.getByRole('button', { name: `Persona ${fx.studentUsername}` })).toBeVisible();
    await expect(table.getByText(`Persona ${fx.studentBUsername}`)).toHaveCount(0);
    // Sin permiso de edición: ni «Editar tarea» aquí ni «Editar contenido» en el curso.
    await expect(page.getByRole('button', { name: 'Editar tarea' })).toHaveCount(0);

    // La entrega del B por su dirección directa (la API que lee el panel): no existe para ella.
    const other = await probe(page, `tenant/courses/${fx.courseId}/assignments/${fx.assignmentId}/submissions/${fx.studentBId}`);
    expect(other.status).toBe(404);
    const own = await probe(page, `tenant/courses/${fx.courseId}/assignments/${fx.assignmentId}/submissions/${fx.studentAId}`);
    expect(own.status).toBe(200);
    // Y calificar al B tampoco: 404, no 403 ni una nota guardada.
    await expect(call(page, 'PUT', `tenant/courses/${fx.courseId}/assignments/${fx.assignmentId}/submissions/${fx.studentBId}/grade`, { points: 5, feedback: null })).rejects.toThrow(/404/);

    // Califica a la suya por la interfaz.
    const student = table.getByRole('button', { name: `Persona ${fx.studentUsername}` });
    await hydratedControl(student);
    await student.click();
    const sheet = page.getByRole('dialog');
    await sheet.getByLabel(/^Puntos/).fill('8');
    await sheet.getByRole('button', { name: 'Guardar calificación' }).click();
    await expect(page.getByText('Calificación guardada', { exact: true })).toBeVisible();
    await expect(sheet).toHaveCount(0);
    await expect(table.getByRole('row', { name: new RegExp(`Persona ${fx.studentUsername}`) })).toContainText('Calificada');

    await page.goto(`http://${tenant.host}/courses/${fx.courseId}`);
    await hydrated(page);
    // La ficha ya cargó para ella (el menú de unidades está), y aun así no ofrece editar el contenido.
    await expect(page.getByRole('link', { name: /Unidad 1 con un título largo/ }).first()).toBeVisible();
    await expect(page.getByRole('button', { name: 'Editar contenido' })).toHaveCount(0);
    // Control: la administradora sí lo tiene, así que el selector casa con algo.
    await admin.goto(`http://${tenant.host}/courses/${fx.courseId}`);
    await hydrated(admin);
    await expect(admin.getByRole('button', { name: 'Editar contenido' })).toBeVisible();

    // Y la administradora sigue viéndolos a los dos.
    await page.goto(`http://${tenant.host}/courses/${fx.courseId}/assignments/${fx.assignmentId}`);
    await hydrated(page);
    await expectAccessible(page);
    await admin.goto(`http://${tenant.host}/courses/${fx.courseId}/assignments/${fx.assignmentId}`);
    await hydrated(admin);
    const adminTable = admin.getByRole('table', { name: 'Entregas de los estudiantes' });
    await expect(adminTable.getByText(`Persona ${fx.studentUsername}`)).toBeVisible();
    await expect(adminTable.getByText(`Persona ${fx.studentBUsername}`)).toBeVisible();
    await ctx.close();
  });

  test('el docente con edición del paralelo A ve el aviso de restricción y ningún control de gestión', async ({ browser, tenant }) => {
    test.setTimeout(180_000);
    const admin = await adminPage(browser, tenant);
    const tag = unique('R');
    const fx = await addSections(admin, browser, tenant, await buildCourseFixture(admin, browser, tenant, tag.toUpperCase()), tag);
    await call(admin, 'PUT', `tenant/courses/${fx.courseId}/groups/mode`, { mode: 'SEPARATE' });

    const ctx = await abrir(browser);
    const page = await ctx.newPage();
    await loginAs(page, tenant, fx.editingTeacherUsername);
    await page.waitForURL(`http://${tenant.host}/`);
    await groupsPage(page, tenant.host, fx.courseId);
    await expect(page.getByText(/^Ves solo tus paralelos/)).toBeVisible();
    await expect(page.getByRole('row', { name: new RegExp(fx.groupAName) })).toBeVisible();
    await expect(page.getByRole('row', { name: new RegExp(fx.groupBName) })).toHaveCount(0);
    await expect(page.getByRole('button', { name: 'Crear paralelo' })).toHaveCount(0);
    await expect(page.getByRole('radio')).toHaveCount(0);
    await expect(page.getByRole('button', { name: /^(Editar|Eliminar):/ })).toHaveCount(0);
    await expectAccessible(page);
    await ctx.close();
  });

  test('una cohorte conectada con paralelo de destino deja a sus miembros en ese paralelo', async ({ browser, tenant }) => {
    test.setTimeout(150_000);
    const admin = await adminPage(browser, tenant);
    const tag = unique('C');
    const fx = await addSections(admin, browser, tenant, await buildCourseFixture(admin, browser, tenant, tag.toUpperCase()), tag);
    const newcomer = `coh-${tag.toLowerCase()}`;
    const newcomerId = await createUser(admin, tenant, newcomer);
    const cohort = await call<{ id: string }>(admin, 'POST', 'tenant/cohorts', { name: `Cohorte ${tag}`, idNumber: `COH-${tag}` });
    await call(admin, 'POST', `tenant/cohorts/${cohort.id}/members`, { userIds: [newcomerId] });
    await call(admin, 'POST', `tenant/courses/${fx.courseId}/enrol-methods`, { type: 'COHORT', cohortId: cohort.id, roleCode: 'student', groupId: fx.groupBId });

    await groupsPage(admin, tenant.host, fx.courseId);
    await admin.getByRole('row', { name: new RegExp(fx.groupBName) }).getByRole('button', { name: fx.groupBName, exact: true }).click();
    const students = admin.getByRole('list', { name: 'Estudiantes' });
    const member = students.getByRole('listitem').filter({ hasText: `Persona ${newcomer}` });
    await expect(member).toBeVisible();
    // Lo fija el método: la interfaz lo dice y no ofrece quitarlo a mano.
    await expect(member.getByText('por matrícula')).toBeVisible();
    await expect(member.getByRole('button', { name: /^Quitar/ })).toHaveCount(0);
    // La alumna puesta a mano en B sí se puede quitar.
    await expect(students.getByRole('listitem').filter({ hasText: `Persona ${fx.studentBUsername}` }).getByRole('button', { name: /^Quitar/ })).toBeVisible();
    await expectAccessible(admin);
  });

  test('un evento para el paralelo A no aparece en el calendario de la alumna del B', async ({ browser, tenant }) => {
    test.setTimeout(180_000);
    const admin = await adminPage(browser, tenant);
    const tag = unique('E');
    const fx = await addSections(admin, browser, tenant, await buildCourseFixture(admin, browser, tenant, tag.toUpperCase()), tag);
    const startsAt = new Date(Date.now() + 3 * 24 * 3600 * 1000).toISOString();
    const title = `Clase solo del A ${tag}`;
    const common = { description: '', startsAt, durationMinutes: 60, timezone: 'America/Guayaquil', locationKind: 'ONLINE', locationUrl: 'https://example.org/clase' };
    await call(admin, 'POST', `tenant/courses/${fx.courseId}/events`, { ...common, title, audience: { cohortId: null, groupId: fx.groupAId } });
    const everyone = `Clase para todo el curso ${tag}`;
    await call(admin, 'POST', `tenant/courses/${fx.courseId}/events`, { ...common, title: everyone, audience: { cohortId: null, groupId: null } });

    for (const [username, sees] of [[fx.studentUsername, true], [fx.studentBUsername, false]] as const) {
      const ctx = await abrir(browser);
      const page = await ctx.newPage();
      await loginAs(page, tenant, username);
      await page.waitForURL(`http://${tenant.host}/`);
      await page.goto(`http://${tenant.host}/calendar`);
      await hydrated(page);
      // El evento de todo el curso llega a las dos: así «no ve el del A» no puede deberse a un calendario aún vacío.
      await expect(page.getByText(everyone).first()).toBeVisible();
      await expect(page.getByText(title)).toHaveCount(sees ? 1 : 0);
      await expectAccessible(page);
      await ctx.close();
    }
  });
});
