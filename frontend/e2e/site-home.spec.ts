import type { Page } from '@playwright/test';
import { expectAccessible } from './a11y';
import { expect, hasStorage, login, NO_STORAGE_REASON } from './fixtures';
import { applyTemplate, call, editAndSave, hydrated, hydratedControl, openEditor, publishHome, selectBlock, setHeroTitle, revalidate, siteTest as test, TINY_PNG, unique, visitor } from './support/site-helpers';

/** La portada pública se cachea en el BFF: tras publicar se recarga hasta ver el cambio (publicar llama a /bff/revalidate). */
async function expectVisitorHeading(page: Page, host: string, title: string): Promise<void> {
  await expect(async () => {
    await page.goto(`http://${host}/`);
    await expect(page.getByRole('heading', { level: 1, name: title })).toBeVisible({ timeout: 3_000 });
  }).toPass({ timeout: 30_000 });
}

test('the admin edits the home with a template and a visitor sees the published page', async ({ page, browser, tenant }) => {
  await openEditor(page, tenant);
  await expectAccessible(page);
  await applyTemplate(page, 'Mínima');
  const title = `Portada ${unique('t')}`;
  await setHeroTitle(page, title);
  await publishHome(page, 'Primera versión');

  const { ctx, page: guest } = await visitor(browser);
  await expectVisitorHeading(guest, tenant.host, title);
  const signIn = guest.getByRole('link', { name: 'Ingresar' }).first();
  await expect(signIn).toHaveAttribute('href', '/login');
  await expect(guest.getByRole('heading', { level: 1 })).toHaveCount(1);
  await expectAccessible(guest);
  await signIn.click();
  await expect(guest).toHaveURL(/\/login/);
  await ctx.close();
});

test('an image uploaded through the editor is stored, saved and published', async ({ page, browser, tenant }) => {
  test.skip(!hasStorage, NO_STORAGE_REASON);
  await openEditor(page, tenant);
  await applyTemplate(page, 'Mínima');
  await page.getByRole('button', { name: /^Imagen Una imagen/ }).click();
  const dialog = page.getByRole('dialog');
  const saved = page.waitForResponse((r) => r.request().method() === 'PUT' && r.url().includes('/site/home/draft'));
  await dialog.getByLabel(/^Subir imagen/).setInputFiles({ name: 'pixel.png', mimeType: 'image/png', buffer: TINY_PNG });
  await expect(dialog).toHaveCount(0);
  expect((await saved).ok()).toBe(true);
  // La vista previa del panel muestra la imagen subida al almacenamiento.
  const preview = page.getByRole('region', { name: 'Propiedades del bloque' }).locator('figure img');
  await expect(preview).toHaveCount(1);
  const src = await preview.getAttribute('src');
  expect(src).toBeTruthy();
  // El lienzo del editor muestra la imagen (solo cuenta si se descarga de verdad).
  const block = page.locator('[data-canvas-block][data-type="image"]');
  await expect(block).toHaveCount(1);
  await expect(block.locator('img')).toHaveCount(1);
  await expect.poll(() => block.locator('img').evaluate((img: HTMLImageElement) => img.complete && img.naturalWidth)).toBeGreaterThan(0);
  // La imagen nace decorativa; se le da texto alternativo.
  await selectBlock(page, 'image');
  const panel = page.getByRole('region', { name: 'Propiedades del bloque' });
  // Sin «decorativa» y sin alt el documento es inválido y no se guarda: el guardado llega al escribir el texto alternativo.
  await panel.getByRole('switch', { name: 'Imagen decorativa' }).click();
  await editAndSave(page, () => panel.getByRole('textbox', { name: /^Texto alternativo/ }).fill('Un píxel de prueba'));
  // axe con la página asentada: un aviso (toast) que tapa a medias un botón da `target-size` bajo carga. Se aparta el puntero (Radix
  // retiene los avisos si está encima) y se espera a que se vayan.
  await page.mouse.move(0, 0);
  await expect(page.getByRole('region', { name: /^Notifications/ }).getByRole('status')).toHaveCount(0, { timeout: 15_000 });
  await expectAccessible(page);
  await publishHome(page);
  const published = await call<{ draft: { blocks: { type: string; props: { image: { assetId: string; alt?: Record<string, string> } } }[] }; assets: Record<string, string> }>(page, 'GET', 'tenant/site/home');
  const image = published.draft.blocks.find((b) => b.type === 'image');
  expect(image?.props.image.alt?.es).toBe('Un píxel de prueba');
  expect(published.assets[image?.props.image.assetId ?? '']).toBe(src);

  const { ctx, page: guest } = await visitor(browser);
  try {
    const img = guest.getByRole('img', { name: 'Un píxel de prueba' });
    await expect(async () => {
      await guest.goto(`http://${tenant.host}/`);
      await expect(img).toBeVisible({ timeout: 3_000 });
    }).toPass({ timeout: 30_000 });
    // La imagen se descarga de verdad (no queda rota por la CSP o por la URL).
    await expect.poll(() => img.evaluate((el: HTMLImageElement) => el.complete && el.naturalWidth)).toBeGreaterThan(0);
  } finally {
    await ctx.close();
  }
});

test('featured courses show on the page and a hidden or deleted course does not break it', async ({ page, browser, tenant }) => {
  await login(page, tenant);
  await page.goto(`http://${tenant.host}/courses`);
  const open = await call<{ id: string }>(page, 'POST', 'tenant/courses', { shortName: 'ABI101', fullName: 'Curso abierto destacado' });
  const hidden = await call<{ id: string }>(page, 'POST', 'tenant/courses', { shortName: 'OCU101', fullName: 'Curso que se oculta' });
  const gone = await call<{ id: string }>(page, 'POST', 'tenant/courses', { shortName: 'BOR101', fullName: 'Curso que se borra' });
  for (const course of [open, hidden, gone]) await call(page, 'PATCH', `tenant/courses/${course.id}`, { visible: true });

  await page.goto(`http://${tenant.host}/admin/site`);
  await hydrated(page);
  await expect(page.locator('[data-save-status="saved"]')).toBeVisible();
  await applyTemplate(page, 'Mínima');
  await page.getByRole('button', { name: /^Cursos destacados Tarjetas/ }).click();
  const dialog = page.getByRole('dialog');
  for (const name of ['Curso abierto destacado', 'Curso que se oculta', 'Curso que se borra']) await dialog.getByRole('checkbox', { name: new RegExp(`^${name}`) }).check();
  const saved = page.waitForResponse((r) => r.request().method() === 'PUT' && r.url().includes('/site/home/draft'));
  await dialog.getByRole('button', { name: 'Añadir cursos' }).click();
  expect((await saved).ok()).toBe(true);
  await expect(page.locator('[data-save-status="saved"]')).toBeVisible();
  await publishHome(page);

  const { ctx, page: guest } = await visitor(browser);
  await expect(async () => {
    await guest.goto(`http://${tenant.host}/`);
    await expect(guest.getByRole('heading', { level: 2, name: 'Cursos destacados' })).toBeVisible({ timeout: 3_000 });
  }).toPass({ timeout: 30_000 });
  for (const name of ['Curso abierto destacado', 'Curso que se oculta', 'Curso que se borra']) await expect(guest.getByRole('link', { name: new RegExp(name) })).toHaveCount(1);
  await expectAccessible(guest);

  // Oculto y borrado: la portada sigue cargando y solo muestra el curso abierto (la caché del BFF caduca sola).
  await call(page, 'PATCH', `tenant/courses/${hidden.id}`, { visible: false });
  await call(page, 'DELETE', `tenant/courses/${gone.id}`);
  await revalidate(page);
  await expect(async () => {
    const res = await guest.goto(`http://${tenant.host}/`);
    expect(res?.status()).toBe(200);
    await expect(guest.getByText('Curso abierto destacado')).toBeVisible({ timeout: 3_000 });
    await expect(guest.getByText('Curso que se oculta')).toHaveCount(0, { timeout: 1_000 });
    await expect(guest.getByText('Curso que se borra')).toHaveCount(0, { timeout: 1_000 });
  }).toPass({ timeout: 45_000, intervals: [2_000, 5_000] });
  await ctx.close();
});

test('showToSignedIn puts the published home above the dashboard', async ({ page, tenant }) => {
  await openEditor(page, tenant);
  await applyTemplate(page, 'Mínima');
  const title = `Portada interna ${unique('t')}`;
  await setHeroTitle(page, title);
  await publishHome(page);

  // Interruptor apagado: solo el panel.
  await page.goto(`http://${tenant.host}/`);
  await expect(page.getByRole('heading', { level: 1 })).toHaveCount(1);
  await expect(page.getByRole('heading', { name: title })).toHaveCount(0);

  await page.goto(`http://${tenant.host}/admin/site`);
  await hydrated(page);
  const toggle = page.getByRole('switch', { name: 'Mostrar la portada también a quien ya ingresó' });
  const setting = page.waitForResponse((r) => r.request().method() === 'PUT' && r.url().endsWith('/bff/tenant/site/home/settings') && r.ok());
  await hydratedControl(toggle);
  await toggle.click();
  await setting;
  await expect(toggle).toBeChecked();

  await expect(async () => {
    await page.goto(`http://${tenant.host}/`);
    await expect(page.getByRole('heading', { level: 2, name: title })).toBeVisible({ timeout: 3_000 });
  }).toPass({ timeout: 30_000 });
  // Un solo h1 (el saludo del panel): la portada rebaja sus títulos a h2 y va por encima del panel.
  await expect(page.getByRole('heading', { level: 1 })).toHaveCount(1);
  await expect(page.getByRole('heading', { level: 1 })).toHaveText(/^Hola,/);
  const homeFirst = await page.evaluate((text) => {
    const hero = [...document.querySelectorAll('main h2')].find((h) => h.textContent === text);
    const greeting = document.querySelector('main h1');
    return hero && greeting ? Boolean(hero.compareDocumentPosition(greeting) & Node.DOCUMENT_POSITION_FOLLOWING) : null;
  }, title);
  expect(homeFirst).toBe(true);
  await expectAccessible(page);

  // De nuevo apagado: solo el panel.
  await page.goto(`http://${tenant.host}/admin/site`);
  await hydrated(page);
  const off = page.waitForResponse((r) => r.request().method() === 'PUT' && r.url().endsWith('/bff/tenant/site/home/settings') && r.ok());
  await hydratedControl(toggle);
  await toggle.click();
  await off;
  await expect(toggle).not.toBeChecked();
  await expect(async () => {
    await page.goto(`http://${tenant.host}/`);
    await expect(page.getByRole('heading', { name: title })).toHaveCount(0, { timeout: 2_000 });
    await expect(page.getByRole('heading', { level: 1 })).toHaveCount(1, { timeout: 2_000 });
  }).toPass({ timeout: 30_000 });
});

test('restoring a revision changes the draft but not what visitors see until publishing', async ({ page, browser, tenant }) => {
  await openEditor(page, tenant);
  await applyTemplate(page, 'Mínima');
  const first = `Versión uno ${unique('a')}`;
  const second = `Versión dos ${unique('b')}`;
  await setHeroTitle(page, first);
  await publishHome(page, 'uno');
  await setHeroTitle(page, second);
  await publishHome(page, 'dos');

  const { ctx, page: guest } = await visitor(browser);
  await expectVisitorHeading(guest, tenant.host, second);

  await page.getByRole('button', { name: 'Historial' }).click();
  const dialog = page.getByRole('dialog');
  await expect(dialog.getByRole('radio')).toHaveCount(2);
  // Las versiones se numeran en el servidor (la primera publicación no tiene por qué ser la 1): se elige por su nota.
  await dialog.getByRole('radio', { name: /Nota: uno$/ }).check();
  await expect(dialog.getByRole('region', { name: /^Vista previa de la versión/ })).toContainText(first);
  await dialog.getByRole('button', { name: 'Restaurar al borrador' }).click();
  await dialog.getByRole('button', { name: 'Restaurar', exact: true }).click();
  await expect(page.getByText(/^Versión \d+ restaurada en el borrador$/)).toBeVisible();
  await expect(page.getByRole('button', { name: 'Publicar', exact: true })).toBeEnabled();
  await expect(page.locator('[data-canvas-block][data-type="hero"]').first()).toContainText(first);

  // Lo publicado no cambia hasta publicar.
  await guest.reload();
  await expect(guest.getByRole('heading', { level: 1, name: second })).toBeVisible();
  await publishHome(page, 'vuelta a uno');
  await expectVisitorHeading(guest, tenant.host, first);
  await ctx.close();
});

test('a conflict between two editors offers to reload the other version', async ({ page, browser, tenant }) => {
  await openEditor(page, tenant);
  await applyTemplate(page, 'Mínima');
  await setHeroTitle(page, `Base ${unique('c')}`);

  // Segunda sesión del mismo administrador, con la misma versión del borrador.
  const ctx2 = await browser.newContext();
  const other = await ctx2.newPage();
  await openEditor(other, tenant);
  const winner = `Gana la primera ${unique('d')}`;
  await setHeroTitle(page, winner);

  // La segunda edita sobre una versión vieja: el guardado da 409.
  await selectBlock(other, 'hero');
  await other.getByRole('region', { name: 'Propiedades del bloque' }).getByRole('textbox', { name: /^Título/ }).fill('Pierde la segunda');
  const dialog = other.getByRole('dialog');
  await expect(dialog.getByText('Otra sesión guardó cambios en esta portada.')).toBeVisible();
  await expectAccessible(other);
  await dialog.getByRole('button', { name: 'Recargar la versión del servidor' }).click();
  await dialog.getByRole('button', { name: 'Sí, recargar y perder mis cambios' }).click();
  await expect(other.getByRole('dialog')).toHaveCount(0);
  await expect(other.locator('[data-canvas-block][data-type="hero"]').first()).toContainText(winner);
  await expect(other.locator('[data-save-status="saved"]')).toBeVisible();
  await ctx2.close();
});
