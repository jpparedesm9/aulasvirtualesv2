import { randomUUID } from 'node:crypto';
import type { APIRequestContext, Page } from '@playwright/test';
import { expectAccessible } from './a11y';
import { apiBaseUrl, expect, login, test } from './fixtures';
import { installFakePaybox, readFakePaybox } from './support/fake-paybox';
import { platform } from './support/platform-api';

const email = process.env.E2E_PLATFORM_EMAIL;
const password = process.env.E2E_PLATFORM_PASSWORD;

test.skip(!email || !password, 'E2E_PLATFORM_EMAIL / E2E_PLATFORM_PASSWORD no definidas');

/**
 * Cobro con PagoPlux de punta a punta con el Paybox simulado (spec docs/superpowers/specs/2026-11-18-pagoplux-diseno.md §4.4 y §4.5): una
 * institución compra un paquete de créditos en `/pagar`. El navegador «paga» (el script simulado llama a `onAuthorize`) pero eso no acredita
 * nada: solo el aviso con Basic Auth que PagoPlux envía al backend lo hace, aquí enviado por la propia prueba.
 *
 * Necesita, en el backend de e2e: `SETTINGS_MASTER_KEY` (cifra el secreto del webhook; sin ella falla al activar) y `APP_PAGOPLUX_HASH_PEPPER`
 * (sin ella no se puede activar PagoPlux: como sus hermanas con el entorno que falta, la spec se OMITE con un mensaje que la nombra). SOBRESCRIBE los ajustes `pagoplux.*` de la plataforma (solo contra una base desechable o de desarrollo) y al terminar
 * deja PagoPlux apagado y sin credenciales; las dos tarifas de PagoPlux (grupo de cobros) no se pueden borrar por la API y se conservan.
 */

/** Credencial de prueba del webhook (fija: si dos procesos de la suite la guardan a la vez, guardan lo mismo). */
const WEBHOOK = { id: 'e2e-pagoplux-webhook', secret: 'e2e-pagoplux-webhook-secret-0000' };
/** Paquete del catálogo sembrado (V42): 1000 usos de IA a 7,00 USD. */
const PACK = { code: 'AI_1000', units: 1000 };
/** Cédula de prueba válida (dígito verificador correcto): la del pedido y la que el procesador repite en el aviso. */
const PAYER = { identification: '1710034065', name: 'Cristian Prueba', phone: '0999999999', address: 'Av. Amazonas N24-03, Quito', email: 'pagador@e2e.test' };

const PAGOPLUX_SETTINGS = '/api/platform/settings/pagoplux';
/** Cómo nombra `GET /api/platform/settings/pagoplux` (campo `missing`) la pimienta, que no es un ajuste sino una variable de entorno del backend. */
const PEPPER_PROPERTY = 'app.pagoplux.hash-pepper';

interface BillingCredits {
  credits: { kind: string; units: number; source: string; reference: string | null }[];
  packs: { code: string; priceCents: number }[];
  entitlement: { quotas: { aiCalls: { credits: number } } };
}

/** Llamada a la API de la institución con la sesión del navegador (BFF). */
async function call<T = unknown>(page: Page, method: string, path: string): Promise<T> {
  return page.evaluate(async ({ method, path }) => {
    const res = await fetch(`/bff/${path}`, { method, headers: { accept: 'application/json' } });
    const text = await res.text();
    if (!res.ok) throw new Error(`${method} ${path} → ${res.status} ${text}`);
    return (text ? JSON.parse(text) : undefined) as T;
  }, { method, path });
}

/** «Fecha» del aviso: hora de Ecuador con el formato del manual (`uuuu-MM-dd HH:mm:ss`). */
function guayaquilNow(): string {
  return new Date().toLocaleString('sv-SE', { timeZone: 'America/Guayaquil' });
}

/** Aviso «Hook para Pago» como el del manual de PagoPlux: el importe va como número de dos decimales (`7.00`). */
function paymentNotice(transactionId: string, amountCents: number, state = 'PAGADO'): string {
  const amount = `${Math.floor(amountCents / 100)}.${String(amountCents % 100).padStart(2, '0')}`;
  return `{"amount": ${amount}, "cardInfo": "XXXX XXXX XXXX 0000", "cardIssuer": "VISA", "cardType": "credit", "clientID": "${PAYER.identification}", `
    + `"clientName": "CRISTIAN PRUEBA", "fecha": "${guayaquilNow()}", "id_transaccion": "${transactionId}", "state": "${state}", `
    + `"token": "088021-200826-000019", "tipoPago": "TARJETA"}`;
}

/** Lo que haría PagoPlux: POST directo al backend (sin BFF ni host de institución) con `Authorization: Basic base64(id:secreto)`. */
function sendWebhook(request: APIRequestContext, body: string, credential = WEBHOOK): ReturnType<APIRequestContext['post']> {
  const basic = `Basic ${Buffer.from(`${credential.id}:${credential.secret}`).toString('base64')}`;
  return request.post(`${apiBaseUrl}/api/webhooks/pagoplux`, {
    headers: { Host: new URL(apiBaseUrl).host, 'Content-Type': 'application/json', Authorization: basic },
    data: body,
  });
}

test.describe('PagoPlux: compra de un paquete en /pagar', () => {
  /** Solo se apaga al terminar lo que esta spec encendió: si se omitió o falló al configurar, no se toca nada. */
  let configured = false;

  test.beforeAll(async () => {
    const current = await platform<{ missing: string[] }>('GET', PAGOPLUX_SETTINGS);
    test.skip(current.missing.includes(PEPPER_PROPERTY),
      'El backend de e2e no tiene APP_PAGOPLUX_HASH_PEPPER (app.pagoplux.hash-pepper): arráncalo con APP_PAGOPLUX_HASH_PEPPER=$(openssl rand -hex 32) para correr esta spec');
    try {
      await platform('PUT', PAGOPLUX_SETTINGS, {
        enabled: 'true', mode: 'sandbox', establishmentEmail: 'cobros@e2e.test', establishmentName: 'Aulas E2E',
        webhookClientId: WEBHOOK.id, webhookClientSecret: WEBHOOK.secret, feeBp: 400, feeFixedCents: 30, taxMode: 'BASE0',
      });
      configured = true;
    } catch (e) {
      // la pimienta ya se comprobó arriba: cualquier otro rechazo (p. ej. 422 PAGOPLUX_INCOMPLETE por otro dato, o un 500 sin SETTINGS_MASTER_KEY) es un fallo real
      throw new Error(`No se pudo activar PagoPlux en la plataforma: ¿al backend de e2e le falta SETTINGS_MASTER_KEY? (ver docs/deploy.md, «PagoPlux»). ${String(e)}`);
    }
  });

  test.afterAll(async () => {
    if (!configured) return;
    // apagado y sin credenciales ni datos del establecimiento (un texto vacío borra el ajuste; el secreto y las tarifas se conservan)
    await platform('PUT', PAGOPLUX_SETTINGS, { enabled: 'false', mode: '', establishmentEmail: '', establishmentName: '', webhookClientId: '' })
      .catch((e: unknown) => console.warn(`No se pudo apagar PagoPlux al terminar la e2e: apágalo a mano en /console/settings/pagoplux. ${String(e)}`));
  });

  test('el navegador no acredita el paquete: lo hace el aviso autenticado, una sola vez', async ({ page, request, tenant }) => {
    test.setTimeout(150_000);
    const transactionId = `e2e-${randomUUID()}`;
    await installFakePaybox(page, transactionId);
    await login(page, tenant);

    // 1. Planes y paquetes ofrece PagoPlux (activo en la plataforma) y lleva a /pagar con el paquete elegido.
    await page.goto(`http://${tenant.host}/admin/billing`);
    const pack = page.locator(`[data-pack="${PACK.code}"]`);
    await expect(pack).toBeVisible();
    const before = await call<BillingCredits>(page, 'GET', 'tenant/billing');
    const priceCents = before.packs.find((p) => p.code === PACK.code)?.priceCents ?? 0;
    expect(priceCents, 'el paquete sembrado tiene precio').toBeGreaterThan(0);
    await pack.getByRole('button', { name: 'Comprar' }).click();
    await page.getByRole('alertdialog').getByRole('button', { name: 'Pagar con PagoPlux' }).click();
    await page.waitForURL(new RegExp(`/pagar\\?purpose=PACK&ref=${PACK.code}&return=%2Fadmin%2Fbilling`));

    // 2. Datos de facturación → el servidor crea el pedido (el importe sale del catálogo, no del navegador) y la página carga el Paybox.
    await expect(page.getByRole('heading', { name: 'Datos de facturación' })).toBeVisible();
    await expectAccessible(page);
    await page.getByLabel('Cédula o RUC').fill(PAYER.identification);
    await page.getByLabel('Nombre completo').fill(PAYER.name);
    await page.getByLabel('Teléfono').fill(PAYER.phone);
    await page.getByLabel('Dirección').fill(PAYER.address);
    await page.getByLabel('Correo electrónico').fill(PAYER.email);
    const created = page.waitForResponse((r) => r.request().method() === 'POST' && new URL(r.url()).pathname === '/bff/tenant/pagoplux/intents');
    await page.getByRole('button', { name: 'Continuar al pago' }).click();
    const intent = (await (await created).json()) as { intentId: string; scripts: { jquery: string; paybox: string }; environment: string };
    expect(intent.environment).toBe('sandbox');
    expect(intent.scripts.paybox).toBe('https://sandbox-paybox.pagoplux.com/paybox/index_angular.js');
    const payButton = page.getByRole('button', { name: 'Pagar', exact: true });
    await expect(payButton).toBeVisible();
    const paybox = await readFakePaybox(page);
    expect(paybox.inits).toBe(1);
    expect(paybox.integrity, 'el cargador fija el SRI de jQuery').toEqual([expect.stringMatching(/^sha256-/)]);
    // el importe va entero en la base 0 % (modo de impuesto BASE0) y es el del catálogo
    expect(paybox.data).toMatchObject({ PayboxBase0: (priceCents / 100).toFixed(2), PayboxBase12: '0.00', PayboxProduction: false, PayBoxClientIdentification: PAYER.identification });

    // 3. «Pagar»: el Paybox simulado aprueba, la página reclama el id_transaccion y queda esperando al servidor.
    await payButton.click();
    await expect(page.getByText(/Procesando el pago/)).toBeVisible();
    await expect.poll(async () => (await readFakePaybox(page)).transactionId).toBe(transactionId);
    const amountCents = (await readFakePaybox(page)).amountCents ?? 0;
    expect(amountCents, 'el Paybox cobra el precio del catálogo').toBe(priceCents);
    // el reclamo solo asigna la transacción al pedido: sin aviso, ni pagado ni acreditado (hasta que el servidor lo diga)
    await expect.poll(async () => (await call<{ status: string }>(page, 'GET', `public/pagoplux/intents/${intent.intentId}`)).status).toBe('CLAIMED');
    const claimed = await call<BillingCredits>(page, 'GET', 'tenant/billing');
    expect(claimed.credits).toHaveLength(before.credits.length);
    expect(claimed.entitlement.quotas.aiCalls.credits).toBe(before.entitlement.quotas.aiCalls.credits);
    await expect(page.getByText('Pago confirmado')).toBeHidden();

    // 4. Un aviso con otra credencial se rechaza y no cambia nada.
    const forged = await sendWebhook(request, paymentNotice(transactionId, amountCents), { id: WEBHOOK.id, secret: 'otra-clave' });
    expect(forged.status()).toBe(401);
    expect((await call<{ status: string }>(page, 'GET', `public/pagoplux/intents/${intent.intentId}`)).status).toBe('CLAIMED');

    // 5. El aviso de PagoPlux (Basic Auth) liquida: pedido PAID, paquete acreditado y la página lo muestra tras consultar al servidor.
    const notice = paymentNotice(transactionId, amountCents);
    const accepted = await sendWebhook(request, notice);
    expect(accepted.status(), await accepted.text()).toBe(200);
    await expect(page.getByText('Pago confirmado')).toBeVisible({ timeout: 20_000 });
    await expect.poll(async () => (await call<{ status: string }>(page, 'GET', `public/pagoplux/intents/${intent.intentId}`)).status).toBe('PAID');
    const after = await call<BillingCredits>(page, 'GET', 'tenant/billing');
    expect(after.credits).toHaveLength(before.credits.length + 1);
    expect(after.credits).toContainEqual(expect.objectContaining({ kind: 'AI', units: PACK.units, source: 'PAGOPLUX', reference: `PAGOPLUX ${transactionId}` }));
    expect(after.entitlement.quotas.aiCalls.credits).toBe(before.entitlement.quotas.aiCalls.credits + PACK.units);

    // 6. PagoPlux reintenta el mismo aviso: se acepta (200) y no se acredita otra vez.
    const retry = await sendWebhook(request, notice);
    expect(retry.status()).toBe(200);
    const again = await call<BillingCredits>(page, 'GET', 'tenant/billing');
    expect(again.credits).toHaveLength(before.credits.length + 1);
    expect(again.entitlement.quotas.aiCalls.credits).toBe(before.entitlement.quotas.aiCalls.credits + PACK.units);

    // 7. «Volver» (navegación completa) deja ver el paquete comprado en «Planes y uso».
    await page.getByRole('link', { name: 'Volver' }).click();
    await page.waitForURL(`http://${tenant.host}/admin/billing`);
    await expect(page.getByRole('cell', { name: 'PagoPlux' }).first()).toBeVisible();
  });
});
