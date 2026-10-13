import { expect, test } from '@playwright/test';
import { expectAccessible } from './a11y';

const email = process.env.E2E_PLATFORM_EMAIL;
const password = process.env.E2E_PLATFORM_PASSWORD;

test.skip(!email || !password, 'E2E_PLATFORM_EMAIL / E2E_PLATFORM_PASSWORD no definidas');

test('platform console: the storage settings page is accessible and can test the connection', async ({ page }) => {
  await page.goto('/login');
  await page.getByLabel(/Correo o usuario/).fill(email ?? '');
  await page.getByLabel(/^Contraseña/).fill(password ?? '');
  await page.getByRole('button', { name: 'Entrar' }).click();
  await page.waitForURL(/\/console\/tenants/);

  // «Almacenamiento» vive en el agrupador plegable «Servicios» del menú lateral.
  await page.getByRole('button', { name: 'Servicios' }).first().click();
  await page.getByRole('link', { name: 'Almacenamiento' }).first().click();
  await expect(page).toHaveURL(/\/console\/settings\/storage/);
  await expect(page.getByRole('heading', { level: 1, name: /Almacenamiento/ })).toBeVisible();
  await expectAccessible(page);

  await page.getByRole('button', { name: 'Probar conexión' }).click();
  await expect(page.getByRole('status').or(page.getByRole('alert')).filter({ hasText: /Conexión correcta|Falló/ })).toBeVisible();

  await page.getByRole('link', { name: 'Auditoría' }).first().click();
  await expect(page).toHaveURL(/\/console\/audit/);
  await expect(page.getByRole('cell', { name: 'Prueba de conexión' }).first()).toBeVisible();
});
