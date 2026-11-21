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
 * Cuerpo del script del Paybox simulado. Sigue el orden del real (medido en el sandbox el 2026-11-21): `window.Data.init(d)` engancha el
 * botón `#pay` al instante, a los 60 ms pinta dentro de `#modalPaybox` su ventana OCULTA (`#paybox_modal`, `display:none`) y un clic en
 * `#pay` con la ventana pintada empieza un intercambio tras el cual, a los 250 ms, la MUESTRA (el real tarda de 7 a 20 s); un clic antes de
 * pintarla no abre nada. `Data.reload(d)` cambia los datos del pedido. Desde la prueba, `__fakePaybox.pay(id)` cobra en la ventana abierta
 * (entrega a `d.onAuthorize` un cobro «aprobado» con ese `id_transaccion` y la oculta) y `__fakePaybox.close()` la oculta sin pagar (el real
 * la deja pintada). No habla con nadie y no prueba nada por sí mismo: igual que el real, su `onAuthorize` solo aporta el id que la página
 * reclama; que el pago ocurrió lo dice únicamente el aviso autenticado al backend.
 */
export function fakePayboxScript(): string {
  return `(function () {
  var PAINT_MS = 60;
  var SHOW_MS = 250;
  var state = window.__fakePaybox;
  var current = null;
  var copy = function (d) { var out = {}; Object.keys(d).forEach(function (k) { if (typeof d[k] !== 'function') out[k] = d[k]; }); return out; };
  var windowEl = function () { return document.getElementById('paybox_modal'); };
  var hide = function () { var w = windowEl(); if (w) { w.style.display = 'none'; w.style.visibility = 'hidden'; } state.open = false; };
  var paint = function () {
    var m = document.getElementById('modalPaybox');
    if (!m || windowEl()) return;
    var w = document.createElement('div');
    w.id = 'paybox_modal';
    var box = document.createElement('div');
    box.setAttribute('role', 'dialog');
    box.setAttribute('aria-label', 'PagoPlux (simulado)');
    box.setAttribute('data-fake-paybox', '');
    box.className = 'rounded-lg border border-border-subtle p-6 text-sm text-fg-primary';
    box.appendChild(document.createElement('p'));
    w.appendChild(box);
    m.appendChild(w);
    hide();
  };
  var show = function () {
    var w = windowEl();
    if (!w || state.open) return;
    w.querySelector('p').textContent = 'Ventana de pago de PagoPlux (simulada): ' + current.PayboxBase0 + ' USD';
    w.style.display = '';
    w.style.visibility = '';
    state.open = true;
    state.opens += 1;
  };
  var onPay = function () {
    state.clicks += 1;
    // sin la ventana pintada el clic no abre nada (el real falla dentro del script, sin iframe al que hablar)
    if (!windowEl() || state.open) return;
    setTimeout(show, SHOW_MS);
  };
  state.pay = function (transactionId) {
    if (!state.open || !current) throw new Error('fake paybox: la ventana no está abierta');
    var d = current;
    var cents = Math.round(parseFloat(d.PayboxBase0 || '0') * 100) + Math.round(parseFloat(d.PayboxBase12 || '0') * 100);
    state.amountCents = cents;
    state.transactionId = transactionId;
    hide();
    // la forma que entrega el Paybox real (capturada en el sandbox el 2026-11-21): el id va dentro de detail, no en el nivel superior
    d.onAuthorize({ code: 0, description: 'Transacción procesada correctamente.', status: 'succeeded', detail: { id_transaccion: transactionId, state: 'PAGADO', tipoPago: 'TARJETA', amount: cents / 100 } });
  };
  state.close = hide;
  window.Data = {
    init: function (d) {
      state.inits += 1;
      state.data = copy(d);
      current = d;
      var pay = document.getElementById('pay');
      if (!pay) throw new Error('fake paybox: no hay #pay');
      pay.addEventListener('click', onPay);
      setTimeout(paint, PAINT_MS);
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
