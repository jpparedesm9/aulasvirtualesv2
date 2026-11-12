import { randomBytes, randomUUID } from 'node:crypto';
import type { Browser, BrowserContext, Page } from '@playwright/test';
import { expectAccessible } from './a11y';
import { expect, login, registerTenant, test, type Tenant } from './fixtures';
import { FAKE_OIDC_PORT, MICROSOFT_PERSONAL_TID, OIDC_APPS, startFakeOidc, type FakeOidc, type Person } from './support/fake-oidc';
import { clearSsoApps, configureSsoApps, platform } from './support/platform-api';
import { call, createUser, unique } from './support/site-helpers';

/**
 * Inicio de sesión con Google y Microsoft contra un proveedor OIDC simulado (127.0.0.1:18092). El backend de e2e debe arrancar con
 * SSO_GOOGLE_ISSUER=http://127.0.0.1:18092/google, SSO_MICROSOFT_AUTHORITY=http://127.0.0.1:18092/microsoft,
 * SSO_CALLBACK_BASE_URL=http://localhost:3000, SSO_RETURN_SCHEME=http y SSO_RETURN_PORT=3000 (ver docs/deploy.md §44).
 * Recorre la cadena completa: institución → proveedor → dominio principal → institución, con la cookie av_sso en SameSite=Lax.
 */
const PLATFORM_EMAIL = process.env.E2E_PLATFORM_EMAIL;
const PLATFORM_PASSWORD = process.env.E2E_PLATFORM_PASSWORD;

test.skip(!PLATFORM_EMAIL || !PLATFORM_PASSWORD, 'Necesita E2E_PLATFORM_EMAIL/E2E_PLATFORM_PASSWORD para guardar las credenciales de prueba de Google y Microsoft');
test.describe.configure({ mode: 'serial' });

let tenant: Tenant;
let oidc: FakeOidc;
let adminCtx: BrowserContext;
let admin: Page;

test.beforeAll(async ({ browser, playwright }) => {
  test.setTimeout(240_000);
  tenant = await registerTenant(playwright);   // propia: la activación de los proveedores no debe llegar a otros specs del worker
  oidc = await startFakeOidc(FAKE_OIDC_PORT, 180_000);   // mobile-reflow.spec.ts usa el mismo simulador; el puerto hace de cerrojo
  await configureSsoApps(OIDC_APPS);
  adminCtx = await browser.newContext();
  admin = await adminCtx.newPage();
  await login(admin, tenant);
  for (const provider of ['google', 'microsoft']) await signIn(provider, 'ANYONE');
});

test.afterAll(async () => {
  try {
    await clearSsoApps();
  } finally {
    await adminCtx?.close();
    await oidc?.close();
  }
});

/** Activa el proveedor en la institución con la regla de alta indicada. */
async function signIn(provider: string, signup: 'ANYONE' | 'DOMAINS' | 'NONE', domains: string[] = []): Promise<void> {
  await call(admin, 'PUT', `tenant/sign-in/${provider}`, { enabled: true, signup, domains });
}

/** Una persona nueva, con la sesión vacía, pulsa el botón del proveedor y vuelve (o no) a la institución. */
async function pressProvider(browser: Browser, t: Tenant, provider: 'Google' | 'Microsoft', who: Person, next = '/courses') {
  const ctx = await browser.newContext();
  const page = await ctx.newPage();
  oidc.choose(who);
  await page.goto(`http://${t.host}/login?next=${encodeURIComponent(next)}`);
  const started = page.waitForResponse((r) => new URL(r.url()).pathname.startsWith('/bff/sso/start/'));
  await page.getByRole('link', { name: `Entrar con ${provider}` }).click();
  return { ctx, page, started: await started };
}

const emailOf = (tag: string) => `${tag}.${randomBytes(3).toString('hex')}@ejemplo-e2e.test`;

test('una persona con cuenta entra con Google, vuelve a la página de donde venía y la cookie av_sso se borra', async ({ browser }) => {
  const username = unique('goog');
  await createUser(admin, tenant, username);
  const email = `${username}@${tenant.slug}.test`;
  const { ctx, page, started } = await pressProvider(browser, tenant, 'Google', { email, email_verified: true, name: 'Persona Google' }, '/courses');
  try {
    // La cookie del navegador nace con SameSite=Lax, HttpOnly, solo en /bff/sso y 10 minutos (spec §5.1).
    const setCookie = (await started.headersArray()).filter((h) => h.name.toLowerCase() === 'set-cookie').map((h) => h.value).join('\n');
    expect(setCookie).toMatch(/av_sso=/);
    expect(setCookie).toMatch(/SameSite=Lax/i);
    expect(setCookie).toMatch(/HttpOnly/i);
    expect(setCookie).toMatch(/Path=\/bff\/sso/i);
    // Cadena completa: institución → proveedor simulado → dominio principal (localhost) → institución → next.
    await page.waitForURL(`http://${tenant.host}/courses`);
    const me = await call<{ email: string }>(page, 'GET', 'auth/me');
    expect(me.email).toBe(email);
    const cookies = await ctx.cookies();
    expect(cookies.map((c) => c.name)).not.toContain('av_sso');
    expect(cookies.map((c) => c.name)).toContain('av_at');
  } finally { await ctx.close(); }
});

test('una persona nueva crea su cuenta con Google (Cualquiera, por defecto) y la ve vinculada en su perfil', async ({ browser }) => {
  const email = emailOf('nueva');
  const { ctx, page } = await pressProvider(browser, tenant, 'Google', { email, email_verified: true, name: 'Nora Nueva' });
  try {
    await page.waitForURL(`http://${tenant.host}/courses`);
    const me = await call<{ email: string; displayName: string }>(page, 'GET', 'auth/me');
    expect(me.email).toBe(email);
    expect(me.displayName).toBe('Nora Nueva');
    await page.goto(`http://${tenant.host}/profile`);
    await expect(page.getByRole('heading', { name: 'Cuentas vinculadas', level: 2 })).toBeVisible();
    await expect(page.getByRole('listitem').filter({ hasText: email })).toBeVisible();
    // Quitar el vínculo desde el perfil: pide confirmación y la lista queda vacía; la cuenta sigue siendo suya.
    await page.getByRole('button', { name: 'Quitar vínculo con Google' }).click();
    await page.getByRole('alertdialog').getByRole('button', { name: 'Quitar vínculo', exact: true }).click();
    await expect(page.getByText('No tienes cuentas vinculadas.')).toBeVisible();
    expect((await call<unknown[]>(page, 'GET', 'auth/me/identities'))).toHaveLength(0);
  } finally { await ctx.close(); }
});

test('con «Solo dominios», una cuenta personal de otro dominio recibe domain_not_allowed y una cuenta administrada del dominio entra', async ({ browser }) => {
  await signIn('google', 'DOMAINS', ['colegio-e2e.edu.test']);
  try {
    const personal = await pressProvider(browser, tenant, 'Google', { email: emailOf('personal').replace('ejemplo-e2e.test', 'gmail.com'), email_verified: true, name: 'Pablo Personal' });
    try {
      await personal.page.waitForURL(new RegExp(`^http://${tenant.host.replace('.', '\\.')}/login\\?.*sso_error=domain_not_allowed`));
      await expect(personal.page.locator('[role=alert][data-tone]')).toContainText('solo permite entrar con cuentas de su organización');
    } finally { await personal.ctx.close(); }

    // Cuenta administrada por Google Workspace: correo del dominio declarado con `hd` en la lista.
    const email = emailOf('alumna').replace('ejemplo-e2e.test', 'colegio-e2e.edu.test');
    const managed = await pressProvider(browser, tenant, 'Google', { email, email_verified: true, hd: 'colegio-e2e.edu.test', name: 'Ana Alumna' });
    try {
      await managed.page.waitForURL(`http://${tenant.host}/courses`);
      expect((await call<{ email: string }>(managed.page, 'GET', 'auth/me')).email).toBe(email);
    } finally { await managed.ctx.close(); }
  } finally { await signIn('google', 'ANYONE'); }
});

test('con «Nadie nuevo», una persona desconocida recibe not_registered', async ({ browser }) => {
  await signIn('google', 'NONE');
  try {
    const { ctx, page } = await pressProvider(browser, tenant, 'Google', { email: emailOf('desconocida'), email_verified: true, name: 'Dora Desconocida' });
    try {
      await page.waitForURL(new RegExp(`^http://${tenant.host.replace('.', '\\.')}/login\\?.*sso_error=not_registered`));
      await expect(page.locator('[role=alert][data-tone]')).toContainText(`no está registrada en ${tenant.name}`);
    } finally { await ctx.close(); }
  } finally { await signIn('google', 'ANYONE'); }
});

test('si la persona cancela en el proveedor vuelve a la entrada con el aviso cancelled', async ({ browser }) => {
  oidc.failNext('access_denied');
  const { ctx, page } = await pressProvider(browser, tenant, 'Google', { email: emailOf('cancela'), email_verified: true });
  try {
    await page.waitForURL(new RegExp(`^http://${tenant.host.replace('.', '\\.')}/login\\?.*sso_error=cancelled`));
    await expect(page.locator('[role=alert][data-tone]')).toContainText('Cancelaste el ingreso');
  } finally { await ctx.close(); }
});

test('Microsoft: una cuenta de organización (xms_edov) y una cuenta personal crean su cuenta', async ({ browser }) => {
  const orgEmail = emailOf('org');
  const org = await pressProvider(browser, tenant, 'Microsoft', { tid: randomUUID(), oid: randomUUID(), email: orgEmail, preferred_username: orgEmail, xms_edov: true, name: 'Olga Organización' });
  try {
    await org.page.waitForURL(`http://${tenant.host}/courses`);
    expect((await call<{ email: string }>(org.page, 'GET', 'auth/me')).email).toBe(orgEmail);
    await org.page.goto(`http://${tenant.host}/profile`);
    await expect(org.page.getByRole('listitem').filter({ hasText: orgEmail }).getByText('Microsoft')).toBeVisible();
  } finally { await org.ctx.close(); }

  const personalEmail = emailOf('hotmail').replace('ejemplo-e2e.test', 'hotmail.com');
  const personal = await pressProvider(browser, tenant, 'Microsoft', { tid: MICROSOFT_PERSONAL_TID, oid: randomUUID(), email: personalEmail, name: 'Paco Personal' });
  try {
    await personal.page.waitForURL(`http://${tenant.host}/courses`);
    expect((await call<{ email: string }>(personal.page, 'GET', 'auth/me')).email).toBe(personalEmail);
  } finally { await personal.ctx.close(); }
});

test('la pantalla de entrada con los botones y la administración «Inicio de sesión» son accesibles', async ({ browser }) => {
  const ctx = await browser.newContext();
  const page = await ctx.newPage();
  try {
    await page.goto(`http://${tenant.host}/login`);
    await expect(page.getByRole('link', { name: 'Entrar con Google' })).toBeVisible();
    await expect(page.getByRole('link', { name: 'Entrar con Microsoft' })).toBeVisible();
    await expectAccessible(page);
  } finally { await ctx.close(); }
  await admin.goto(`http://${tenant.host}/admin/sign-in`);
  await expect(admin.getByRole('heading', { name: 'Inicio de sesión', level: 1 })).toBeVisible();
  await expect(admin.getByText('Siempre activo')).toBeVisible();
  await expectAccessible(admin);
});

test('el redirect_uri central y el puerto del simulador coinciden con el entorno', async () => {
  const view = await platform<{ redirectUris: { google: string; microsoft: string } }>('GET', '/api/platform/settings/sso');
  expect(view.redirectUris.google).toBe('http://localhost:3000/sso/callback/google');
  expect(view.redirectUris.microsoft).toBe('http://localhost:3000/sso/callback/microsoft');
  expect(oidc.url).toBe(`http://127.0.0.1:${FAKE_OIDC_PORT}`);
});
