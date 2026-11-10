import { expect, test } from './fixtures';
import { expectAccessible } from './a11y';

test('registers an institution through the wizard and logs in on its subdomain', async ({ page }) => {
  const slug = `ui-${Date.now().toString(36)}`;
  await page.goto('/');
  await expectAccessible(page);
  // La portada pide el nombre y comprueba la dirección en vivo; al enviar lleva al asistente ya en el paso «Acceso».
  await page.locator('#landing-name').fill(slug);
  await expect(page.getByText('Disponible. Será la dirección de tu aula.')).toBeVisible();
  await page.locator('#landing-name').locator('xpath=ancestor::form').getByRole('button', { name: 'Crear mi aula' }).click();
  await page.waitForURL(/\/register/);
  await expect(page.getByLabel(/Subdominio/)).toHaveValue(slug);
  await expect(page.getByText(`Disponible: ${slug}.localhost`)).toBeVisible();
  await expectAccessible(page);
  await page.getByRole('button', { name: 'Continuar' }).click();
  await page.getByLabel(/Tu nombre/).fill('Ana Admin');
  await page.getByLabel(/Tu correo/).fill(`ana@${slug}.test`);
  await page.getByLabel(/^Contraseña/).fill('AdminClave123!');
  await page.getByRole('button', { name: 'Crear institución' }).click();
  await expect(page.getByRole('heading', { name: 'Tu institución está lista' })).toBeVisible();
  await expectAccessible(page);

  await page.goto(`http://${slug}.localhost:3000/login`);
  await expectAccessible(page);
  await page.getByLabel(/Correo o usuario/).fill(`ana@${slug}.test`);
  await page.getByLabel(/^Contraseña/).fill('wrong');
  await page.getByRole('button', { name: 'Entrar' }).click();
  await expect(page.getByRole('alert').filter({ hasText: /incorrectos/ })).toBeVisible();
  await page.getByLabel(/^Contraseña/).fill('AdminClave123!');
  await page.getByRole('button', { name: 'Entrar' }).click();
  await expect(page.getByRole('heading', { level: 1 })).toContainText('Hola, Ana');
  await expectAccessible(page);
  // Desde la propia página: el navegador resuelve *.localhost (el resolvedor de Node no lo hace en todos los entornos).
  const csp = await page.evaluate(async () => (await fetch('/', { credentials: 'same-origin' })).headers.get('content-security-policy'));
  expect(csp ?? '').toContain("script-src 'self' 'nonce-");
});
