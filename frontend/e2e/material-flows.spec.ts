import type { Page } from '@playwright/test';
import { expectAccessible } from './a11y';
import { expect, hasStorage, login, NO_STORAGE_REASON, test, type Tenant } from './fixtures';

const PASSWORD = 'ClaveUser123!';

async function call<T = unknown>(page: Page, method: string, path: string, body?: unknown): Promise<T> {
  return page.evaluate(async ({ method, path, body }) => {
    const res = await fetch(`/bff/${path}`, { method, headers: { 'content-type': 'application/json', accept: 'application/json' }, body: body === undefined ? undefined : JSON.stringify(body) });
    const text = await res.text();
    if (!res.ok) throw new Error(`${method} ${path} → ${res.status} ${text}`);
    return (text ? JSON.parse(text) : undefined) as T;
  }, { method, path, body });
}

async function createUser(page: Page, t: Tenant, username: string): Promise<string> {
  const res = await call<{ user: { id: string } }>(page, 'POST', 'tenant/users', { username, email: `${username}@${t.slug}.test`, displayName: `Persona ${username}`, password: PASSWORD, locale: 'es' });
  return res.user.id;
}

async function loginAs(page: Page, t: Tenant, username: string): Promise<void> {
  await page.goto(`http://${t.host}/login`);
  await page.getByLabel(/Correo o usuario/).fill(username);
  await page.getByLabel(/^Contraseña/).fill(PASSWORD);
  await page.getByRole('button', { name: 'Entrar' }).click();
  await page.waitForURL(`http://${t.host}/`);
}

/** Ni YouTube ni miniaturas reales: el reproductor se sirve vacío desde la red simulada. */
async function stubYouTube(page: Page) {
  await page.route('https://www.youtube-nocookie.com/**', (r) => r.fulfill({ status: 200, contentType: 'text/html', body: '<!doctype html><title>Reproductor</title>' }));
  await page.route('https://i.ytimg.com/**', (r) => r.fulfill({ status: 404 }));
}

/** axe mide el contraste con el color ya compuesto: espera a que terminen los fundidos de entrada del visor (animate-in). */
async function settled(page: Page) {
  // Se ignoran las animaciones infinitas (spinners) y hay un tope para que nunca cuelgue.
  await page.evaluate(() => Promise.race([
    Promise.all(document.getAnimations().filter((a) => a.effect?.getComputedTiming().iterations !== Infinity).map((a) => a.finished.catch(() => undefined))),
    new Promise((resolve) => setTimeout(resolve, 2000)),
  ]));
}

/** Publica desde el menú «Acciones» y espera la respuesta del PUT .../publication antes de seguir. */
async function publish(page: Page, menuLabel: string) {
  await page.getByRole('button', { name: menuLabel }).click();
  const saved = page.waitForResponse((res) => res.request().method() === 'PUT' && res.url().includes('/publication'));
  await page.getByRole('menuitem', { name: 'Publicar' }).click();
  expect((await saved).ok()).toBe(true);
}

/** «Agregar» de un apartado de «Unidad 1» en el editor por apartados. */
async function addFromBlock(page: Page, block: string, option: string) {
  await page.getByRole('button', { name: `Agregar a «${block}» de «Unidad 1»` }).click();
  await page.getByRole('menuitem', { name: option }).click();
  const dialog = page.getByRole('dialog');
  await expect(dialog).toBeVisible();
  return dialog;
}

/** Desde la rejilla de Unidades (portada de la ficha) entra en la unidad cuya tarjeta coincide con `card`. */
async function openUnit(page: Page, courseId: string, card: RegExp) {
  await page.getByRole('link', { name: card }).click();
  await page.waitForURL(new RegExp(`/courses/${courseId}/units/[^/?]+`));
}

test('the teacher builds the content and the student only sees what is published', async ({ page, browser, tenant }) => {
  test.skip(!hasStorage, NO_STORAGE_REASON);
  await stubYouTube(page);
  await login(page, tenant);
  await page.goto(`http://${tenant.host}/courses`);
  const studentId = await createUser(page, tenant, 'alumna-mat');
  const course = await call<{ id: string }>(page, 'POST', 'tenant/courses', { shortName: 'BIO101', fullName: 'Biología 101' });
  await call(page, 'POST', `tenant/courses/${course.id}/enrollments`, { userIds: [studentId], roleCode: 'student' });

  await page.goto(`http://${tenant.host}/courses/${course.id}`);
  // La pestaña Unidades (rejilla) es la portada; «Editar contenido» abre el editor por apartados.
  await expect(page.getByRole('tab', { name: 'Unidades' })).toHaveAttribute('aria-selected', 'true');
  await page.getByRole('button', { name: 'Editar contenido' }).click();
  await page.getByRole('button', { name: 'Nueva unidad' }).click();
  await page.getByRole('button', { name: 'Renombrar «Unidad 1»' }).click();
  await page.getByRole('textbox', { name: 'Título' }).fill('Unidad 1');
  await page.keyboard.press('Enter');
  await expect(page.getByRole('button', { name: 'Renombrar «Unidad 1»' })).toBeVisible();

  let dialog = await addFromBlock(page, 'Recursos de aprendizaje', 'Enlace o vídeo de YouTube');
  await dialog.getByRole('textbox', { name: /Dirección/ }).fill('https://youtu.be/dQw4w9WgXcQ');
  await expect(dialog.getByText('Vídeo de YouTube detectado')).toBeVisible();
  await dialog.getByRole('textbox', { name: 'Título' }).fill('Clase grabada');
  await dialog.getByRole('button', { name: 'Agregar' }).click();
  await expect(dialog).toHaveCount(0);
  await expect(page.getByRole('button', { name: 'Renombrar «Clase grabada»' })).toBeVisible();

  dialog = await addFromBlock(page, 'Recursos de aprendizaje', 'Enlace o vídeo de YouTube');
  await dialog.getByRole('textbox', { name: /Dirección/ }).fill('https://example.org/libro');
  await dialog.getByRole('textbox', { name: 'Título' }).fill('Bibliografía');
  await dialog.getByRole('button', { name: 'Agregar' }).click();
  await expect(dialog).toHaveCount(0);
  await expect(page.getByRole('button', { name: 'Renombrar «Bibliografía»' })).toBeVisible();

  dialog = await addFromBlock(page, 'Recursos de aprendizaje', 'Archivo');
  await dialog.getByLabel(/^Archivo/).setInputFiles({ name: 'guia.pdf', mimeType: 'application/pdf', buffer: Buffer.from('%PDF-1.4\n%%EOF\n') });
  await dialog.getByRole('button', { name: 'Subir' }).click();
  await expect(dialog).toHaveCount(0);
  await expect(page.getByRole('button', { name: 'Renombrar «guia»' })).toBeVisible();
  // Las cuotas van plegadas en un resumen: se despliegan para ver la barra.
  await page.getByRole('button', { name: /Espacio usado/ }).click();
  await expect(page.getByRole('meter', { name: 'Espacio de archivos de la institución' })).toBeVisible();
  await settled(page);
  await expectAccessible(page);

  // Reordenar con el teclado: la bibliografía sube al primer lugar
  await page.getByRole('button', { name: 'Reordenar «Bibliografía»' }).focus();
  await page.keyboard.press('Space');
  await page.keyboard.press('ArrowUp');
  await page.keyboard.press('Space');
  const items = page.getByRole('list', { name: 'Recursos de aprendizaje de «Unidad 1»' }).getByRole('listitem');
  await expect(items.first()).toContainText('Bibliografía');
  // El orden persiste en el servidor (la dirección conserva `?edit=1`: la recarga vuelve al editor)
  await page.reload();
  await expect(items.first()).toContainText('Bibliografía');

  // Publicar unidad, vídeo y PDF; la bibliografía queda en borrador
  await publish(page, 'Acciones de la unidad «Unidad 1»');
  for (const title of ['Clase grabada', 'guia']) await publish(page, `Acciones de «${title}»`);
  // La vista previa muestra la rejilla del estudiante: la unidad publicada como tarjeta.
  await page.getByRole('switch', { name: 'Ver como estudiante' }).click();
  await expect(page.getByRole('link', { name: /Unidad 1/ })).toBeVisible();

  const ctx = await browser.newContext();
  const student = await ctx.newPage();
  await stubYouTube(student);
  await loginAs(student, tenant, 'alumna-mat');
  await student.goto(`http://${tenant.host}/courses/${course.id}`);
  await expect(student.getByRole('switch', { name: 'Ver como estudiante' })).toHaveCount(0);
  await openUnit(student, course.id, /Unidad 1/);
  const resources = student.getByRole('region', { name: 'Recursos de aprendizaje' });
  await expect(resources.getByRole('button', { name: /Clase grabada/ })).toBeVisible();
  await expect(resources.getByRole('button', { name: /guia/ })).toBeVisible();
  await expect(student.getByRole('button', { name: /Bibliografía/ })).toHaveCount(0);
  await resources.getByRole('button', { name: /Clase grabada/ }).click();
  await expect(student.locator('iframe[src^="https://www.youtube-nocookie.com/embed/dQw4w9WgXcQ"]')).toBeVisible();
  await student.getByRole('button', { name: 'Siguiente' }).click();
  await expect(student.getByRole('heading', { name: 'guia' })).toBeVisible();
  await expect(student.locator('iframe[title="Documento: guia"]')).toBeVisible();
  await settled(student);
  await expectAccessible(student);
  await ctx.close();
});

test('the student viewer fits a phone screen', async ({ browser, page, tenant }) => {
  await login(page, tenant);
  await page.goto(`http://${tenant.host}/courses`);
  const course = await call<{ id: string }>(page, 'POST', 'tenant/courses', { shortName: 'MOV101', fullName: 'Curso móvil' });
  const section = await call<{ id: string }>(page, 'POST', `tenant/courses/${course.id}/sections`, { title: 'Semana 1 con un título largo para probar el ajuste' });
  const link = await call<{ id: string }>(page, 'POST', `tenant/sections/${section.id}/items`, { kind: 'LINK', url: 'https://example.org/una/ruta/muy/larga/que/no/debe/desbordar', title: 'Lectura' });
  await call(page, 'PUT', `tenant/sections/${section.id}/publication`, { status: 'PUBLISHED' });
  await call(page, 'PUT', `tenant/items/${link.id}/publication`, { status: 'PUBLISHED' });
  const studentId = await createUser(page, tenant, 'alumna-movil');
  await call(page, 'POST', `tenant/courses/${course.id}/enrollments`, { userIds: [studentId], roleCode: 'student' });

  const ctx = await browser.newContext({ viewport: { width: 375, height: 812 } });
  const phone = await ctx.newPage();
  await loginAs(phone, tenant, 'alumna-movil');
  await phone.goto(`http://${tenant.host}/courses/${course.id}`);
  // Rejilla → página de la unidad → fila del ítem → aula; ni la rejilla ni la unidad desbordan a 375 px.
  expect(await phone.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth)).toBe(true);
  await openUnit(phone, course.id, /Semana 1 con un título largo/);
  await expect(phone.getByRole('heading', { level: 1, name: /Semana 1 con un título largo/ })).toBeVisible();
  expect(await phone.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth)).toBe(true);
  await settled(phone);
  await expectAccessible(phone);
  await phone.getByRole('region', { name: 'Recursos de aprendizaje' }).getByRole('button', { name: /Lectura/ }).click();
  await expect(phone.getByRole('link', { name: /Abrir enlace/ })).toBeVisible();
  expect(await phone.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth)).toBe(true);
  await settled(phone);
  await expectAccessible(phone);
  await ctx.close();
});

test('unidades: crear, agregar en dos apartados, publicar y verla como estudiante', async ({ page, browser, tenant }) => {
  await login(page, tenant);
  await page.goto(`http://${tenant.host}/courses`);
  const studentId = await createUser(page, tenant, 'alumna-unidades');
  const course = await call<{ id: string }>(page, 'POST', 'tenant/courses', { shortName: 'UNI101', fullName: 'Curso por unidades' });
  await call(page, 'POST', `tenant/courses/${course.id}/enrollments`, { userIds: [studentId], roleCode: 'student' });

  // Docente: la rejilla de Unidades es la portada; «Editar contenido» abre el editor por apartados.
  await page.goto(`http://${tenant.host}/courses/${course.id}`);
  await expect(page.getByRole('tab', { name: 'Unidades' })).toHaveAttribute('aria-selected', 'true');
  await page.getByRole('button', { name: 'Editar contenido' }).click();
  await page.getByRole('button', { name: 'Nueva unidad' }).click();
  await expect(page.getByRole('button', { name: 'Renombrar «Unidad 1»' })).toBeVisible();

  // Un enlace con el «Agregar» de Recursos y una tarea con el de Evaluación: cada uno cae en su apartado.
  let dialog = await addFromBlock(page, 'Recursos de aprendizaje', 'Enlace o vídeo de YouTube');
  await dialog.getByRole('textbox', { name: /Dirección/ }).fill('https://example.org/lectura');
  await dialog.getByRole('textbox', { name: 'Título' }).fill('Lectura base');
  await dialog.getByRole('button', { name: 'Agregar' }).click();
  await expect(dialog).toHaveCount(0);
  const resources = page.getByRole('list', { name: 'Recursos de aprendizaje de «Unidad 1»' });
  await expect(resources).toContainText('Lectura base');

  dialog = await addFromBlock(page, 'Evaluación de la unidad', 'Tarea');
  await dialog.getByRole('textbox', { name: /^Título/ }).fill('Ensayo final');
  await dialog.getByRole('textbox', { name: /^Enunciado/ }).fill('Escribe un ensayo sobre la unidad.');
  await dialog.getByRole('textbox', { name: /^Puntaje máximo/ }).fill('10');
  await dialog.getByRole('button', { name: 'Crear tarea' }).click();
  await expect(dialog).toHaveCount(0);
  await expect(page.getByRole('list', { name: 'Evaluación de la unidad de «Unidad 1»' })).toContainText('Ensayo final');
  await expect(resources).not.toContainText('Ensayo final');

  await publish(page, 'Acciones de la unidad «Unidad 1»');
  for (const title of ['Lectura base', 'Ensayo final']) await publish(page, `Acciones de «${title}»`);

  // Estudiante: ve la tarjeta «Unidad 1» en la rejilla, entra a la unidad y encuentra cada ítem en su apartado.
  const ctx = await browser.newContext();
  const student = await ctx.newPage();
  await loginAs(student, tenant, 'alumna-unidades');
  await student.goto(`http://${tenant.host}/courses/${course.id}`);
  await expect(student.getByRole('heading', { name: 'Mis unidades de estudio' })).toBeVisible();
  const card = student.getByRole('link', { name: /Unidad 1/ });
  await expect(card).toBeVisible();
  await settled(student);
  await expectAccessible(student);

  await card.click();
  await student.waitForURL(new RegExp(`/courses/${course.id}/units/[^/?]+`));
  await expect(student.getByRole('heading', { level: 1, name: 'Unidad 1' })).toBeVisible();
  const studentResources = student.getByRole('region', { name: 'Recursos de aprendizaje' });
  await expect(studentResources.getByRole('button', { name: /Lectura base/ })).toBeVisible();
  await expect(student.getByRole('region', { name: 'Evaluación de la unidad' }).getByRole('button', { name: /Ensayo final/ })).toBeVisible();
  await expect(studentResources).not.toContainText('Ensayo final');
  await settled(student);
  await expectAccessible(student);

  // Del recurso se vuelve a SU unidad (no a la portada del curso) y la miga del curso sigue llevando a la rejilla.
  await studentResources.getByRole('button', { name: /Lectura base/ }).click();
  await student.waitForURL(/\/learn\?item=/);
  await student.getByRole('link', { name: /^Volver a Unidad 1/ }).click();
  await student.waitForURL(new RegExp(`/courses/${course.id}/units/[^/?]+$`));
  await expect(student.getByRole('heading', { level: 1, name: 'Unidad 1' })).toBeVisible();
  await ctx.close();
});
