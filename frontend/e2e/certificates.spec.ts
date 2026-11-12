import type { Browser, BrowserContext, Page } from '@playwright/test';
import { expectAccessible } from './a11y';
import { expect, login, test, type Tenant } from './fixtures';
import { addSections, buildCourseFixture, type SectionsFixture } from './support/course-fixtures';
import { call, hydrated, hydratedControl, loginAs, unique } from './support/site-helpers';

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
});
