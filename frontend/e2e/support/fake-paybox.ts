import type { Page } from '@playwright/test';

/** Los dos scripts que carga `/pagar` en el sandbox (los fija el backend en `PayboxDataBuilder` y el cargador en `paybox-loader.ts`). */
export const PAYBOX_SANDBOX_URL = 'https://sandbox-paybox.pagoplux.com/paybox/index_angular.js';
export const JQUERY_URL = 'https://code.jquery.com/jquery-3.4.1.min.js';

/** Lo que el script simulado deja en `window.__fakePaybox` para que la prueba lo lea. */
export interface FakePayboxState {
  /** Veces que la página llamó a `Data.init` / `Data.reload`. */
  inits: number;
  reloads: number;
  /** Los datos que la página pasó al último `Data.init` / `Data.reload`, sin funciones (importes en dólares, `PayboxBase0`, `PayBoxClientIdentification`…). */
  data: Record<string, unknown> | null;
  /** Clics que recibió `#pay` y veces que la ventana simulada llegó a abrirse (un clic con la ventana ya abierta no abre otra). */
  clicks: number;
  opens: number;
  /** La ventana simulada está pintada en `#modalPaybox`. */
  open: boolean;
  /** Total que cobraría el Paybox en centavos (`PayboxBase0 + PayboxBase12`) y el `id_transaccion` que entregó a `onAuthorize`; nulos hasta «pagar». */
  amountCents: number | null;
  transactionId: string | null;
  /** Valores de `integrity` que el cargador puso a sus scripts (se anulan en la página: el jQuery de la prueba no es el real). */
  integrity: string[];
}

/**
 * Cuerpo del script del Paybox simulado. Hace lo mínimo que usa la página: `window.Data.init(d)` engancha el botón `#pay` (el que la página
 * pulsa sola tras iniciar el Paybox) y `Data.reload(d)` cambia los datos del pedido. Un clic en `#pay` «abre la ventana»: pinta un diálogo
 * dentro de `#modalPaybox`, que es lo que la página mira para saber que se abrió. Desde la prueba, `__fakePaybox.pay(id)` cobra en esa
 * ventana (entrega a `d.onAuthorize` un cobro «aprobado» con ese `id_transaccion` y la cierra) y `__fakePaybox.close()` la cierra sin
 * pagar. No habla con nadie y no prueba nada por sí mismo: igual que el real, su `onAuthorize` solo aporta el id que la página reclama;
 * que el pago ocurrió lo dice únicamente el aviso autenticado al backend.
 */
export function fakePayboxScript(): string {
  return `(function () {
  var state = window.__fakePaybox;
  var current = null;
  var copy = function (d) { var out = {}; Object.keys(d).forEach(function (k) { if (typeof d[k] !== 'function') out[k] = d[k]; }); return out; };
  var modal = function () { return document.getElementById('modalPaybox'); };
  var close = function () { var m = modal(); if (m) m.replaceChildren(); state.open = false; };
  var openWindow = function () {
    state.clicks += 1;
    var m = modal();
    if (!m) throw new Error('fake paybox: no hay #modalPaybox');
    if (state.open) return;
    var box = document.createElement('div');
    box.setAttribute('role', 'dialog');
    box.setAttribute('aria-label', 'PagoPlux (simulado)');
    box.setAttribute('data-fake-paybox', '');
    box.className = 'rounded-lg border border-border-subtle p-6 text-sm text-fg-primary';
    var p = document.createElement('p');
    p.textContent = 'Ventana de pago de PagoPlux (simulada): ' + current.PayboxBase0 + ' USD';
    box.appendChild(p);
    m.appendChild(box);
    state.open = true;
    state.opens += 1;
  };
  state.pay = function (transactionId) {
    if (!state.open || !current) throw new Error('fake paybox: la ventana no está abierta');
    var d = current;
    var cents = Math.round(parseFloat(d.PayboxBase0 || '0') * 100) + Math.round(parseFloat(d.PayboxBase12 || '0') * 100);
    state.amountCents = cents;
    state.transactionId = transactionId;
    close();
    d.onAuthorize({ status: 'succeeded', id_transaccion: transactionId, amount: cents / 100 });
  };
  state.close = close;
  window.Data = {
    init: function (d) {
      state.inits += 1;
      state.data = copy(d);
      current = d;
      var pay = document.getElementById('pay');
      if (!pay) throw new Error('fake paybox: no hay #pay');
      pay.addEventListener('click', openWindow);
    },
    reload: function (d) { state.reloads += 1; state.data = copy(d); current = d; },
  };
})();`;
}

/** jQuery de mentira: al Paybox real le basta con que exista; el simulado no lo usa. */
const FAKE_JQUERY = 'window.jQuery = window.$ = function () { return {}; };';

/**
 * Sirve el Paybox simulado en la página: `page.route` sobre los scripts de PagoPlux y jQuery (ningún otro host de PagoPlux sale a la red:
 * se aborta). El cargador pone SRI al jQuery (hash del fichero real, que el de la prueba no tiene) y lo ejecutaría el navegador, así que
 * un script de arranque deja sin efecto el atributo `integrity` de los `<script>` y anota su valor en `integrity`. Las pruebas unitarias del
 * cargador son las que cubren el SRI; aquí interesa el flujo. El estado se reinicia en cada documento (cada visita a `/pagar`).
 */
export async function installFakePaybox(page: Page): Promise<void> {
  await page.addInitScript(() => {
    const state: FakePayboxState = { inits: 0, reloads: 0, data: null, clicks: 0, opens: 0, open: false, amountCents: null, transactionId: null, integrity: [] };
    (window as unknown as { __fakePaybox: FakePayboxState }).__fakePaybox = state;
    const setAttribute = Element.prototype.setAttribute;
    Element.prototype.setAttribute = function (name: string, value: string) {
      if (this instanceof HTMLScriptElement && name.toLowerCase() === 'integrity') {
        state.integrity.push(value);
        return;
      }
      return setAttribute.call(this, name, value);
    };
  });
  // Los scripts son de otro origen y el jQuery lleva `crossorigin="anonymous"`: sin CORS en la respuesta el navegador los descartaría.
  const headers = { 'access-control-allow-origin': '*', 'cache-control': 'no-store' };
  await page.route(/^https:\/\/([a-z0-9-]+\.)*pagoplux\.com\//, (route) => route.abort('blockedbyclient'));
  await page.route(PAYBOX_SANDBOX_URL, (route) => route.fulfill({ status: 200, contentType: 'application/javascript', headers, body: fakePayboxScript() }));
  await page.route(JQUERY_URL, (route) => route.fulfill({ status: 200, contentType: 'application/javascript', headers, body: FAKE_JQUERY }));
}

/** Estado del Paybox simulado (sin sus funciones). */
export function readFakePaybox(page: Page): Promise<FakePayboxState> {
  // JSON quita `pay` y `close`, que el script simulado cuelga del mismo objeto
  return page.evaluate(() => JSON.parse(JSON.stringify((window as unknown as { __fakePaybox: FakePayboxState }).__fakePaybox)) as FakePayboxState);
}

/** «Paga» en la ventana abierta: el Paybox entrega a la página un cobro aprobado con ese `id_transaccion` (que no acredita nada). */
export async function payInFakePaybox(page: Page, transactionId: string): Promise<void> {
  await page.evaluate((id) => (window as unknown as { __fakePaybox: { pay: (id: string) => void } }).__fakePaybox.pay(id), transactionId);
}

/** Cierra la ventana sin pagar (como la «X» del Paybox): la página no recibe nada. */
export async function closeFakePaybox(page: Page): Promise<void> {
  await page.evaluate(() => (window as unknown as { __fakePaybox: { close: () => void } }).__fakePaybox.close());
}
