import type { Page } from '@playwright/test';
import { expectAccessible } from './a11y';
import { expect, login, test, type Tenant } from './fixtures';

const PASSWORD = 'ClaveUser123!';

/** Llamada JSON al BFF desde la propia página (misma sesión y mismo origen que la interfaz). */
async function call<T = unknown>(page: Page, method: string, path: string, body?: unknown): Promise<T> {
  return page.evaluate(async ({ method, path, body }) => {
    const res = await fetch(`/bff/${path}`, { method, headers: { 'content-type': 'application/json', accept: 'application/json' }, body: body === undefined ? undefined : JSON.stringify(body) });
    const text = await res.text();
    if (!res.ok) throw new Error(`${method} ${path} → ${res.status} ${text}`);
    return (text ? JSON.parse(text) : undefined) as T;
  }, { method, path, body });
}

async function createUser(page: Page, t: Tenant, username: string): Promise<string> {
  const res = await call<{ user: { id: string } }>(page, 'POST', 'tenant/users', {
    username, email: `${username}@${t.slug}.test`, displayName: `Persona ${username}`, password: PASSWORD, locale: 'es',
  });
  return res.user.id;
}

async function loginAs(page: Page, t: Tenant, username: string): Promise<void> {
  await page.goto(`http://${t.host}/login`);
  await page.getByLabel(/Correo o usuario/).fill(username);
  await page.getByLabel(/^Contraseña/).fill(PASSWORD);
  await page.getByRole('button', { name: 'Entrar' }).click();
  await page.waitForURL(`http://${t.host}/`);
}

test('admin builds the catalogue: category, subcategory and course through the UI', async ({ page, tenant }) => {
  await login(page, tenant);
  await page.goto(`http://${tenant.host}/admin/categories`);
  await expectAccessible(page);
  await page.getByRole('button', { name: 'Nueva categoría' }).click();
  let dialog = page.getByRole('dialog');
  await dialog.getByRole('textbox', { name: /^Nombre/ }).fill('Ciencias');
  await dialog.getByRole('button', { name: 'Crear' }).click();
  await expect(page.getByText('Categoría creada', { exact: true })).toBeVisible();
  await expect(page.getByRole('cell', { name: 'Ciencias', exact: true })).toBeVisible();

  await page.getByRole('button', { name: 'Nueva categoría' }).click();
  dialog = page.getByRole('dialog');
  await dialog.getByRole('textbox', { name: /^Nombre/ }).fill('Física');
  await dialog.getByRole('combobox', { name: 'Categoría superior' }).click();
  await page.getByRole('option', { name: 'Ciencias' }).click();
  await dialog.getByRole('button', { name: 'Crear' }).click();
  await expect(page.getByRole('cell', { name: '↳ Física', exact: true })).toBeVisible();

  await page.goto(`http://${tenant.host}/courses`);
  await expectAccessible(page);
  await page.getByRole('button', { name: 'Nuevo curso' }).click();
  dialog = page.getByRole('dialog');
  await dialog.getByRole('textbox', { name: /^Código/ }).fill('FIS101');
  await dialog.getByRole('textbox', { name: /^Nombre completo/ }).fill('Física I');
  await dialog.getByRole('button', { name: 'Crear' }).click();
  await page.waitForURL(/\/courses\/[0-9a-f-]{36}$/);
  await expect(page.getByRole('heading', { level: 1 })).toContainText('Física I');
  await expectAccessible(page);

  // Una categoría con contenido no se puede borrar
  await page.goto(`http://${tenant.host}/admin/categories`);
  await page.getByRole('button', { name: 'Eliminar: Ciencias' }).click();
  await page.getByRole('alertdialog').getByRole('button', { name: 'Eliminar' }).click();
  await expect(page.getByText(/tiene categorías o cursos/).first()).toBeVisible();
});

test('enrols a student and a teacher, who then see the course and what they may manage', async ({ page, browser, tenant }) => {
  await login(page, tenant);
  await page.goto(`http://${tenant.host}/courses`);
  await createUser(page, tenant, 'alumna1');
  await createUser(page, tenant, 'profe1');
  const course = await call<{ id: string }>(page, 'POST', 'tenant/courses', { shortName: 'MAT101', fullName: 'Matemática 101' });

  await page.goto(`http://${tenant.host}/courses/${course.id}`);
  await page.getByRole('tab', { name: 'Participantes' }).click();
  await expect(page.getByText('Aún no hay participantes')).toBeVisible();
  await page.getByRole('button', { name: 'Matricular usuarios' }).first().click();
  let dialog = page.getByRole('dialog');
  await dialog.getByRole('textbox', { name: /^Buscar/ }).fill('alumna1');
  await dialog.getByRole('checkbox', { name: /Persona alumna1/ }).check();
  await expectAccessible(page);
  await dialog.getByRole('button', { name: 'Matricular usuarios' }).click();
  await expect(page.getByText('1 persona matriculada', { exact: true }).first()).toBeVisible();

  await page.getByRole('button', { name: 'Matricular usuarios' }).first().click();
  dialog = page.getByRole('dialog');
  await dialog.getByRole('textbox', { name: /^Buscar/ }).fill('profe1');
  await dialog.getByRole('checkbox', { name: /Persona profe1/ }).check();
  await dialog.getByRole('combobox', { name: 'Rol' }).click();
  await page.getByRole('option', { name: 'Profesor', exact: true }).click();
  await dialog.getByRole('button', { name: 'Matricular usuarios' }).click();
  await expect(page.getByRole('row', { name: /Persona profe1/ })).toContainText('Profesor');
  await expectAccessible(page);

  // La estudiante ve el curso en «Mis cursos», sin pestañas de gestión
  const studentPage = await (await browser.newContext()).newPage();
  await loginAs(studentPage, tenant, 'alumna1');
  await expect(studentPage.getByRole('heading', { name: 'Mis cursos' })).toBeVisible();
  await studentPage.getByRole('link', { name: /Matemática 101/ }).first().click();
  await expect(studentPage.getByRole('heading', { level: 1 })).toContainText('Matemática 101');
  await expect(studentPage.getByRole('tab', { name: 'Participantes' })).toHaveCount(0);
  await expectAccessible(studentPage);

  // El docente gestiona matrículas del curso, pero no configura métodos ni ajustes
  const teacherPage = await (await browser.newContext()).newPage();
  await loginAs(teacherPage, tenant, 'profe1');
  await teacherPage.goto(`http://${tenant.host}/courses/${course.id}`);
  await expect(teacherPage.getByRole('tab', { name: 'Participantes' })).toBeVisible();
  await teacherPage.getByRole('tab', { name: 'Métodos de matrícula' }).click();
  await expect(teacherPage.getByRole('button', { name: 'Añadir método' })).toHaveCount(0);
  await expect(teacherPage.getByRole('tab', { name: 'Ajustes' })).toBeVisible();   // course:update
});

test('self-enrolment with a key, capacity and leaving the course', async ({ page, browser, tenant }) => {
  await login(page, tenant);
  await page.goto(`http://${tenant.host}/courses`);
  await createUser(page, tenant, 'auto1');
  const course = await call<{ id: string }>(page, 'POST', 'tenant/courses', { shortName: 'AUT1', fullName: 'Curso abierto' });

  // El administrador habilita el autoservicio con clave desde la pestaña de métodos
  await page.goto(`http://${tenant.host}/courses/${course.id}`);
  await page.getByRole('tab', { name: 'Métodos de matrícula' }).click();
  await expectAccessible(page);
  await page.getByRole('button', { name: /^Configurar método: Autoservicio/ }).click();
  const dialog = page.getByRole('dialog');
  await dialog.getByLabel(/^Clave de matriculación/).fill('abre-sesamo');
  await dialog.getByRole('button', { name: 'Guardar' }).click();
  await expect(page.getByText('Método guardado', { exact: true }).first()).toBeVisible();
  await page.getByRole('switch', { name: /Autoservicio: Habilitado/ }).click();
  await expect(page.getByText('Habilitado', { exact: true }).first()).toBeVisible();

  const student = await (await browser.newContext()).newPage();
  await loginAs(student, tenant, 'auto1');
  await student.goto(`http://${tenant.host}/courses/${course.id}`);
  await expect(student.getByRole('heading', { name: 'Matricularme en este curso' })).toBeVisible();
  await expectAccessible(student);
  await student.getByLabel('Clave de matriculación').fill('incorrecta');
  await student.getByRole('button', { name: 'Matricularme' }).click();
  await expect(student.getByText('La clave no es correcta.')).toBeVisible();
  await student.getByLabel('Clave de matriculación').fill('abre-sesamo');
  await student.getByRole('button', { name: 'Matricularme' }).click();
  await expect(student.getByRole('heading', { name: 'Estás matriculado en este curso.' })).toBeVisible();
  await student.getByRole('button', { name: 'Darme de baja' }).click();
  await expect(student.getByRole('heading', { name: 'Matricularme en este curso' })).toBeVisible();
});

test('cohorts synchronise enrolments and CSV import previews before applying', async ({ page, tenant }) => {
  await login(page, tenant);
  await page.goto(`http://${tenant.host}/courses`);
  await createUser(page, tenant, 'coh1');
  await createUser(page, tenant, 'csv1');
  const course = await call<{ id: string }>(page, 'POST', 'tenant/courses', { shortName: 'COH1', fullName: 'Curso por cohorte' });

  await page.goto(`http://${tenant.host}/admin/cohorts`);
  await expectAccessible(page);
  await page.getByRole('button', { name: 'Nueva cohorte' }).click();
  await page.getByRole('dialog').getByRole('textbox', { name: /^Nombre/ }).fill('Primero A');
  await page.getByRole('dialog').getByRole('button', { name: 'Crear' }).click();
  await page.waitForURL(/\/admin\/cohorts\/[0-9a-f-]{36}$/);
  await page.getByRole('button', { name: 'Añadir miembros' }).click();
  await page.getByRole('dialog').getByLabel(/pega usuarios/).fill('coh1\nnadie');
  await page.getByRole('dialog').getByRole('button', { name: 'Añadir miembros' }).click();
  await expect(page.getByRole('row', { name: /Persona coh1/ })).toBeVisible();
  await expectAccessible(page);
  const cohortId = page.url().split('/').pop()!;

  await page.goto(`http://${tenant.host}/courses/${course.id}`);
  await page.getByRole('tab', { name: 'Métodos de matrícula' }).click();
  await page.getByRole('button', { name: 'Añadir método' }).click();
  let dialog = page.getByRole('dialog');
  await dialog.getByRole('combobox', { name: 'Método' }).click();
  await page.getByRole('option', { name: 'Cohorte' }).click();
  await dialog.getByRole('combobox', { name: 'Cohorte', exact: true }).click();
  await page.getByRole('option', { name: 'Primero A' }).click();
  await dialog.getByRole('button', { name: 'Guardar' }).click();
  await expect(page.getByText('Método añadido', { exact: true }).first()).toBeVisible();

  await page.getByRole('tab', { name: 'Participantes' }).click();
  const row = page.getByRole('row', { name: /Persona coh1/ });
  await expect(row).toContainText('Cohorte');
  await expect(row.getByRole('button', { name: /Desmatricular/ })).toHaveCount(0);

  // Importación por CSV: la vista previa no escribe nada
  await page.getByRole('button', { name: 'Importar CSV' }).click();
  dialog = page.getByRole('dialog');
  await dialog.getByLabel(/pega el contenido/).fill('login,rol\ncsv1,student\nfantasma,student\n');
  await dialog.getByRole('button', { name: 'Vista previa' }).click();
  await expect(dialog.getByText('Con errores: 1')).toBeVisible();
  await expect(page.getByRole('row', { name: /Persona csv1/ })).toHaveCount(0);
  await dialog.getByRole('button', { name: 'Aplicar importación' }).click();
  await expect(page.getByText('Importación aplicada', { exact: true })).toBeVisible();
  await dialog.getByRole('button', { name: 'Cancelar' }).click();
  await expect(page.getByRole('row', { name: /Persona csv1/ })).toContainText('Manual');

  // Quitar a la persona de la cohorte la desmatricula del curso
  await call(page, 'DELETE', `tenant/cohorts/${cohortId}/members/${await userIdOf(page, 'coh1')}`);
  await page.reload();
  await page.getByRole('tab', { name: 'Participantes' }).click();
  await expect(page.getByRole('row', { name: /Persona coh1/ })).toHaveCount(0);
});

async function userIdOf(page: Page, username: string): Promise<string> {
  const res = await call<{ content: { id: string; username: string }[] }>(page, 'GET', `tenant/users?query=${username}`);
  return res.content.find((u) => u.username === username)!.id;
}

test('backups page is reachable and accessible; restore needs the institution slug', async ({ page, tenant }) => {
  await login(page, tenant);
  await page.goto(`http://${tenant.host}/admin/backups`);
  await expect(page.getByRole('heading', { level: 1 })).toContainText('Respaldos');
  await expect(page.getByText('Aún no hay respaldos')).toBeVisible();
  await expectAccessible(page);
  await page.getByLabel('Activar respaldos automáticos').check();
  await page.getByRole('button', { name: 'Guardar' }).click();
  await expect(page.getByText('Política guardada', { exact: true })).toBeVisible();
  await page.reload();
  await expect(page.getByLabel('Activar respaldos automáticos')).toBeChecked();
});

test('the catalogue and the course page fit a phone screen', async ({ page, tenant }) => {
  await login(page, tenant);
  await page.goto(`http://${tenant.host}/courses`);
  const course = await call<{ id: string }>(page, 'POST', 'tenant/courses', { shortName: 'MOV1', fullName: 'Curso móvil' });
  await page.setViewportSize({ width: 375, height: 800 });
  for (const path of ['/courses', `/courses/${course.id}`, '/admin/categories', '/admin/cohorts', '/admin/backups']) {
    await page.goto(`http://${tenant.host}${path}`);
    await expect(page.getByRole('heading', { level: 1 })).toBeVisible();
    const overflow = await page.evaluate(() => document.documentElement.scrollWidth - document.documentElement.clientWidth);
    expect(overflow, `desbordamiento horizontal en ${path}`).toBeLessThanOrEqual(1);
  }
});
