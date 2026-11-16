import { expect, login, test } from './fixtures';
import { expectAccessible } from './a11y';

test('theme change is applied as CSS variables', async ({ page, tenant }) => {
  await login(page, tenant);
  await page.goto(`http://${tenant.host}/admin/theme`);
  await expectAccessible(page);
  await page.getByRole('tab', { name: 'Tokens' }).click();
  await page.getByLabel('Acento · default').fill('#112233');
  await page.getByRole('button', { name: 'Guardar' }).click();
  await expect(page.getByText('Tema guardado', { exact: true })).toBeVisible();
  await page.goto(`http://${tenant.host}/`);
  // El tema del tenant llega como hoja externa del mismo origen y gana sobre el valor por defecto.
  await expect(page.locator('link[href^="/theme.css"]')).toHaveCount(1);
  // La hoja puede no haber cargado aún (bajo carga): se espera a que el valor se aplique.
  await expect.poll(() => page.evaluate(() => getComputedStyle(document.documentElement).getPropertyValue('--accent').trim())).toBe('#112233');
});

test('custom domain shows TXT and verify fails with a callout', async ({ page, tenant }) => {
  await login(page, tenant);
  await page.goto(`http://${tenant.host}/admin/domains`);
  await expectAccessible(page);
  await page.getByRole('button', { name: 'Añadir dominio' }).first().click();
  const dialog = page.getByRole('dialog');
  await dialog.getByRole('textbox', { name: /^Dominio/ }).fill(`aulas.${tenant.slug}.test`);
  await dialog.getByRole('button', { name: 'Añadir dominio' }).click();
  await expect(page.getByText(`_aulasvirtuales-verify.aulas.${tenant.slug}.test`)).toBeVisible();
  await page.getByRole('button', { name: 'Verificar' }).click();
  await expect(page.getByRole('alert').filter({ hasText: /TXT/ })).toBeVisible();
});

test('creates a user, assigns a role, and Escape closes the dialog', async ({ page, tenant }) => {
  await login(page, tenant);
  await page.goto(`http://${tenant.host}/admin/users`);
  await expectAccessible(page);
  await page.getByRole('button', { name: 'Nuevo usuario' }).click();
  const dialog = page.getByRole('dialog');
  await expect(dialog).toBeVisible();
  await page.keyboard.press('Escape');
  await expect(dialog).toBeHidden();
  await page.getByRole('button', { name: 'Nuevo usuario' }).click();
  await dialog.getByRole('textbox', { name: /^Usuario/ }).fill('prof1');
  await dialog.getByRole('textbox', { name: /^Correo/ }).fill(`prof1@${tenant.slug}.test`);
  await dialog.getByRole('textbox', { name: /^Nombre/ }).fill('Profe Uno');
  await dialog.getByRole('textbox', { name: /^Contraseña temporal/ }).fill('TempClave123!');
  await dialog.getByRole('button', { name: 'Crear' }).click();
  await expect(page.getByText('Usuario creado', { exact: true })).toBeVisible();
  await page.getByRole('link', { name: 'Profe Uno' }).click();
  // La lista también tiene casillas («Nunca han entrado», selección de filas): se espera a la ficha antes de buscar la del rol.
  await page.waitForURL(/\/admin\/users\/[0-9a-f-]{36}$/);
  await expectAccessible(page);
  await page.getByRole('checkbox').first().check();
  await page.getByRole('button', { name: 'Guardar roles' }).click();
  await expect(page.getByText('Roles actualizados', { exact: true })).toBeVisible();
});

test('logout clears the session', async ({ page, tenant }) => {
  await login(page, tenant);
  await page.getByRole('button', { name: /Admin E2E/ }).click();
  await page.getByRole('menuitem', { name: 'Cerrar sesión' }).click();
  await page.waitForURL(/\/login/);
  await page.goto(`http://${tenant.host}/admin/users`);
  await expect(page).toHaveURL(/\/login\?next=%2Fadmin%2Fusers/);
});
