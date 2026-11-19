import type { Page } from '@playwright/test';

/** Los dos scripts que carga `/pagar` en el sandbox (los fija el backend en `PayboxDataBuilder` y el cargador en `paybox-loader.ts`). */
export const PAYBOX_SANDBOX_URL = 'https://sandbox-paybox.pagoplux.com/paybox/index_angular.js';
export const JQUERY_URL = 'https://code.jquery.com/jquery-3.4.1.min.js';

/** Lo que el script simulado deja en `window.__fakePaybox` para que la prueba lo lea. */
export interface FakePayboxState {
  /** Veces que la página llamó a `Data.init` / `Data.reload`. */
  inits: number;
  reloads: number;
  /** Los datos que la página pasó a `Data.init`, sin funciones (importes en dólares, `PayboxBase0`, `PayBoxClientIdentification`…). */
  data: Record<string, unknown> | null;
  /** Total que cobraría el Paybox en centavos (`PayboxBase0 + PayboxBase12`) y el `id_transaccion` que entregó a `onAuthorize`; nulos hasta pulsar «Pagar». */
  amountCents: number | null;
  transactionId: string | null;
  /** Valores de `integrity` que el cargador puso a sus scripts (se anulan en la página: el jQuery de la prueba no es el real). */
  integrity: string[];
}

/**
 * Cuerpo del script del Paybox simulado. Hace lo mínimo que usa la página: `window.Data.init(d)` engancha el botón `#pay` (el que pulsa el
 * botón visible «Pagar») y, al pulsarlo, entrega a `d.onAuthorize` la respuesta de un cobro «aprobado» con el `id_transaccion` indicado.
 * No habla con nadie y no prueba nada por sí mismo: igual que el real, su `onAuthorize` solo aporta el id que la página reclama; que el
 * pago ocurrió lo dice únicamente el aviso autenticado al backend.
 */
export function fakePayboxScript(transactionId: string): string {
  return `(function () {
  var state = window.__fakePaybox;
  var copy = function (d) { var out = {}; Object.keys(d).forEach(function (k) { if (typeof d[k] !== 'function') out[k] = d[k]; }); return out; };
  window.Data = {
    init: function (d) {
      state.inits += 1;
      state.data = copy(d);
      var pay = document.getElementById('pay');
      if (!pay) throw new Error('fake paybox: no hay #pay');
      pay.addEventListener('click', function () {
        var cents = Math.round(parseFloat(d.PayboxBase0 || '0') * 100) + Math.round(parseFloat(d.PayboxBase12 || '0') * 100);
        state.amountCents = cents;
        state.transactionId = ${JSON.stringify(transactionId)};
        d.onAuthorize({ status: 'succeeded', id_transaccion: state.transactionId, amount: cents / 100 });
      });
    },
    reload: function (d) { state.reloads += 1; state.data = copy(d); },
  };
})();`;
}

/** jQuery de mentira: al Paybox real le basta con que exista; el simulado no lo usa. */
const FAKE_JQUERY = 'window.jQuery = window.$ = function () { return {}; };';

/**
 * Sirve el Paybox simulado en la página: `page.route` sobre los scripts de PagoPlux y jQuery (ningún otro host de PagoPlux sale a la red:
 * se aborta). El cargador pone SRI al jQuery (hash del fichero real, que el de la prueba no tiene) y lo ejecutaría el navegador, así que
 * un script de arranque deja sin efecto el atributo `integrity` de los `<script>` y anota su valor en `integrity`. Las pruebas unitarias del
 * cargador son las que cubren el SRI; aquí interesa el flujo.
 */
export async function installFakePaybox(page: Page, transactionId: string): Promise<void> {
  await page.addInitScript(() => {
    const state: FakePayboxState = { inits: 0, reloads: 0, data: null, amountCents: null, transactionId: null, integrity: [] };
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
  await page.route(PAYBOX_SANDBOX_URL, (route) => route.fulfill({ status: 200, contentType: 'application/javascript', headers, body: fakePayboxScript(transactionId) }));
  await page.route(JQUERY_URL, (route) => route.fulfill({ status: 200, contentType: 'application/javascript', headers, body: FAKE_JQUERY }));
}

export function readFakePaybox(page: Page): Promise<FakePayboxState> {
  return page.evaluate(() => (window as unknown as { __fakePaybox: FakePayboxState }).__fakePaybox);
}
