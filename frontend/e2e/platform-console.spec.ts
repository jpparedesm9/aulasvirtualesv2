import { expect, test } from '@playwright/test';
import { expectAccessible } from './a11y';

const email = process.env.E2E_PLATFORM_EMAIL;
const password = process.env.E2E_PLATFORM_PASSWORD;

test.skip(!email || !password, 'E2E_PLATFORM_EMAIL / E2E_PLATFORM_PASSWORD no definidas');

test('platform console: cancelling the suspend dialog leaves the page interactive', async ({ page }) => {
  await page.goto('/login');
  await expectAccessible(page);
  await page.getByLabel(/Correo o usuario/).fill(email ?? '');
  await page.getByLabel(/^Contraseña/).fill(password ?? '');
  await page.getByRole('button', { name: 'Entrar' }).click();
  await page.waitForURL(/\/console\/tenants/);
  await expect(page.getByRole('heading', { level: 1 })).toBeVisible();
  await expectAccessible(page);

  // Menú de acciones de la primera fila -> Suspender -> Cancelar.
  await page.getByRole('button', { name: /^Acciones:/ }).first().click();
  await page.getByRole('menuitem', { name: 'Suspender' }).click();
  const dialog = page.getByRole('alertdialog');
  await expect(dialog).toBeVisible();
  await dialog.getByRole('button', { name: 'Cancelar' }).click();
  await expect(dialog).toBeHidden();

  // Radix no debe dejar `pointer-events: none` en el body y un clic posterior debe funcionar.
  await expect.poll(() => page.evaluate(() => getComputedStyle(document.body).pointerEvents)).not.toBe('none');
  await page.getByRole('button', { name: /^Acciones:/ }).first().click();
  await expect(page.getByRole('menuitem', { name: 'Suspender' })).toBeVisible();
  await page.keyboard.press('Escape');
  await expect(page.getByRole('menuitem', { name: 'Suspender' })).toBeHidden();
  // «Temas» vive en el agrupador plegable «Apariencia» del menú lateral.
  await page.getByRole('button', { name: 'Apariencia' }).first().click();
  await page.getByRole('link', { name: 'Temas' }).first().click();
  await expect(page).toHaveURL(/\/console\/themes/);
});
