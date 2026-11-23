import { act, renderHook, waitFor } from '@/test/render';
import { payboxSucceeded } from '@/test/paybox';
import { loadPaybox } from './paybox-loader';
import type { Payer, PayboxResponse } from './types';
import { transactionIdOf, usePagoPluxCheckout, type CheckoutOptions } from './hooks';

vi.mock('./paybox-loader', async (original) => ({
  ...(await original<typeof import('./paybox-loader')>()), loadPaybox: vi.fn(async () => undefined), removePaybox: vi.fn(),
}));

const SCRIPTS = { jquery: 'https://code.jquery.com/jquery-3.4.1.min.js', paybox: 'https://sandbox-paybox.pagoplux.com/paybox/index_angular.js' };
const INTENT_A = '3f0c9a52-7d1e-4b6a-9c2f-0e8d7b6a5c4d';
const INTENT_B = '8a7b6c5d-4e3f-4a1b-8c9d-0e1f2a3b4c5d';
const PAYER: Payer = { identification: '1710034065', name: 'Ana Pérez', phone: '0991234567', address: 'Av. Amazonas N34', email: 'ana@x.test' };
const PAGAR_URL = '/pagar?purpose=PLAN&ref=BASIC%3AMONTHLY&return=%2Fadmin%2Fbilling';

interface Call { url: string; method: string }
/** Cada POST de pedido devuelve el siguiente id de `ids` (el último se repite); el reclamo y el estado responden `status` del pedido. */
function mockApi({ ids = [INTENT_A, INTENT_B], status = 'CLAIMED' }: { ids?: string[]; status?: string } = {}) {
  const calls: Call[] = [];
  let created = 0;
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const method = init?.method ?? 'GET';
    const url = String(input);
    calls.push({ url, method });
    if (method === 'POST' && url.endsWith('/pagoplux/intents')) {
      const intentId = ids[Math.min(created++, ids.length - 1)]!;
      return Response.json({ intentId, environment: 'sandbox', scripts: SCRIPTS, data: { PayboxDescription: 'Plan Básico' } });
    }
    const id = method === 'POST' && url === '/bff/public/pagoplux/claim' ? JSON.parse(String(init!.body)).intentId : url.split('/').pop();
    return Response.json({ id, status, purpose: 'PLAN' });
  });
  return calls;
}
const intentPosts = (calls: Call[]) => calls.filter((c) => c.method === 'POST' && c.url.endsWith('/pagoplux/intents'));

/**
 * Las anclas que pinta la vista y el Paybox real (medido en el sandbox el 2026-11-21): `#pay` lo vigila el script, y `#modalPaybox` es donde,
 * a los pocos cientos de milisegundos de `Data.init`, pinta su ventana OCULTA (`#paybox_modal`, `visibility:hidden`, con su iframe). Un clic en
 * `#pay` antes de eso no abre nada; después solo empieza un intercambio con la API de PagoPlux y la ventana se muestra de 7 a 20 s más tarde.
 * Aquí la ventana se pinta a los `mountMs` (0: ya pintada). Con `paints`, un clic en `#pay` con la ventana pintada la muestra (el intercambio
 * terminó); sin él la deja oculta (aún en camino). `show` y `close` hacen lo que el Paybox cuando el iframe pide mostrarla y cuando la persona
 * la cierra: la ventana sigue pintada, pero oculta.
 */
function anchors({ paints = true, mountMs = 0 }: { paints?: boolean; mountMs?: number } = {}) {
  const modal = document.createElement('div');
  modal.id = 'modalPaybox';
  const pay = document.createElement('button');
  pay.id = 'pay';
  pay.type = 'button';
  const window_ = () => modal.firstElementChild as HTMLElement | null;
  const hide = (box: HTMLElement | null) => { if (box) { box.style.display = 'none'; box.style.visibility = 'hidden'; } };
  const show = () => { const box = window_(); if (box) { box.style.display = ''; box.style.visibility = ''; } };
  const close = () => hide(window_());
  const mount = () => {
    const box = document.createElement('div');
    box.id = 'paybox_modal';
    box.appendChild(document.createElement('iframe')).id = 'iframePaybox';
    hide(box);
    modal.appendChild(box);
  };
  const clicks = vi.fn(() => { if (paints && window_()) show(); });
  pay.addEventListener('click', clicks);
  document.body.append(modal, pay);
  if (mountMs > 0) setTimeout(mount, mountMs);
  else mount();
  return { modal, pay, clicks, show, close };
}

const fakeData = () => ({ init: vi.fn(), reload: vi.fn() });
type Init = { onAuthorize: (r: PayboxResponse) => void };

function renderCheckout(options: Partial<CheckoutOptions> = {}) {
  return renderHook(() => usePagoPluxCheckout({ purpose: 'PLAN', ref: 'BASIC:MONTHLY', nonce: 'n0nce', signedIn: true, pollMs: 5, pollTimeoutMs: 400, openTimeoutMs: 60, ...options }));
}

describe('usePagoPluxCheckout', () => {
  beforeEach(() => {
    vi.restoreAllMocks();
    vi.mocked(loadPaybox).mockReset().mockResolvedValue(undefined);
    window.Data = fakeData();
    window.history.replaceState(null, '', PAGAR_URL);
    window.sessionStorage.clear();
  });
  afterEach(() => {
    delete window.Data;
    document.body.innerHTML = '';
    window.history.replaceState(null, '', '/');
  });

  it('opensThePayboxWithoutASecondClick', async () => {
    mockApi();
    const { clicks } = anchors();
    const { result } = renderCheckout();
    await act(() => result.current.submit(PAYER));
    expect(result.current.phase).toBe('ready');
    expect(window.Data!.init).toHaveBeenCalledTimes(1);
    // el clic en #pay llega solo, en el siguiente cuadro: sin pantalla intermedia ni un segundo clic de la persona
    await waitFor(() => expect(clicks).toHaveBeenCalledTimes(1));
    // la ventana se mostró: no hay respaldo manual ni un clic de más, ni siquiera pasado el tiempo de espera
    await act(() => new Promise((r) => setTimeout(r, 120)));
    expect(clicks).toHaveBeenCalledTimes(1);
    expect(result.current.manualOpen).toBe(false);
    expect(result.current.phase).toBe('ready');
  });

  it('still presses #pay once when the first frame lands after the open timeout (busy main thread)', async () => {
    mockApi();
    // Regression for the flake seen only in the full suite: with every worker busy, the first animation frame arrived after `openTimeoutMs` (60 ms
    // here) and the hook gave up on the already painted window without clicking. The frame is delayed on purpose to make that deterministic.
    vi.spyOn(window, 'requestAnimationFrame').mockImplementation((cb) => window.setTimeout(() => cb(0), 90) as unknown as number);
    const { clicks } = anchors();
    const { result } = renderCheckout();
    await act(() => result.current.submit(PAYER));
    await waitFor(() => expect(clicks).toHaveBeenCalledTimes(1));
    await waitFor(() => expect(result.current.opening).toBe(false));
    expect(result.current.manualOpen).toBe(false);
    expect(clicks).toHaveBeenCalledTimes(1);
  });

  it('waits for the Paybox to paint its window before pressing #pay, and presses it only once', async () => {
    mockApi();
    // el Paybox real engancha #pay al instante pero pinta su ventana (y el iframe al que habla) unos cientos de ms después de Data.init: un clic
    // antes de eso falla dentro del script y no abre nada (con el clic a ciegas, la página daba por hecha una ventana que nunca llegaba)
    const { clicks } = anchors({ mountMs: 150 });
    const { result } = renderCheckout({ openTimeoutMs: 1_000 });
    await act(() => result.current.submit(PAYER));
    await act(() => new Promise((r) => setTimeout(r, 100)));
    expect(clicks).not.toHaveBeenCalled();
    expect(result.current.opening).toBe(true);
    expect(result.current.manualOpen).toBe(false);
    // pintada la ventana: un solo clic, y ni uno más después (cada clic lanza otro intercambio con la API de PagoPlux)
    await waitFor(() => expect(clicks).toHaveBeenCalledTimes(1));
    await waitFor(() => expect(result.current.opening).toBe(false));
    await act(() => new Promise((r) => setTimeout(r, 250)));
    expect(clicks).toHaveBeenCalledTimes(1);
    expect(result.current.manualOpen).toBe(false);
  });

  it('keeps the button busy while the Paybox has painted its window but is not showing it yet', async () => {
    mockApi();
    // el Paybox pinta la ventana oculta y tarda de 7 a 20 s en mostrarla: «pintada» no es «abierta»; sin la ventana visible la página sigue
    // abriéndose (antes daba por abierta cualquier ventana pintada y volvía a dejar pulsar «Pagar» sin que se viera nada)
    const { clicks, show } = anchors({ paints: false });
    const { result } = renderCheckout({ openTimeoutMs: 1_000 });
    await act(() => result.current.submit(PAYER));
    await waitFor(() => expect(clicks).toHaveBeenCalledTimes(1));
    await act(() => new Promise((r) => setTimeout(r, 200)));
    expect(result.current.opening).toBe(true);
    expect(result.current.manualOpen).toBe(false);
    expect(clicks).toHaveBeenCalledTimes(1);
    // el iframe pide mostrarla: termina la espera sin respaldo manual ni otro clic
    act(() => show());
    await waitFor(() => expect(result.current.opening).toBe(false));
    expect(result.current.manualOpen).toBe(false);
    expect(clicks).toHaveBeenCalledTimes(1);
  });

  it('fallsBackToManualOpenAfterTimeout', async () => {
    const calls = mockApi();
    const { show, clicks } = anchors({ paints: false });
    const { result } = renderCheckout();
    await act(() => result.current.submit(PAYER));
    expect(result.current.manualOpen).toBe(false);
    await waitFor(() => expect(result.current.manualOpen).toBe(true));
    // la fase no cambia: sigue habiendo un pedido listo y la vista ofrece abrir la ventana a mano
    expect(result.current.phase).toBe('ready');
    expect(result.current.error).toBeNull();
    expect(clicks).toHaveBeenCalled();
    // el clic manual abre la ventana: el respaldo deja de hacer falta
    clicks.mockImplementation(show);
    act(() => result.current.open());
    await waitFor(() => expect(result.current.manualOpen).toBe(false));
    expect(intentPosts(calls)).toHaveLength(1);
  });

  it('falls back to the manual button, without any click, when the Paybox never paints its window', async () => {
    mockApi();
    const { clicks } = anchors({ mountMs: 10_000 });
    const { result } = renderCheckout();
    await act(() => result.current.submit(PAYER));
    await waitFor(() => expect(result.current.manualOpen).toBe(true));
    expect(result.current.opening).toBe(false);
    expect(clicks).not.toHaveBeenCalled();
    expect(result.current.phase).toBe('ready');
  });

  it('opening is true from the launch until the window shows up or the manual fallback takes over', async () => {
    mockApi();
    const { show, clicks } = anchors({ paints: false });
    const { result } = renderCheckout({ openTimeoutMs: 200 });
    expect(result.current.opening).toBe(false);
    await act(() => result.current.submit(PAYER));
    // abriéndose: la vista mantiene el botón ocupado para que otro clic no vuelva a pulsar #pay
    expect(result.current.opening).toBe(true);
    await waitFor(() => expect(clicks).toHaveBeenCalled());
    expect(result.current.opening).toBe(true);
    // sin ventana al agotar la espera: deja de estar abriéndose y pasa al botón manual
    await waitFor(() => expect(result.current.manualOpen).toBe(true));
    expect(result.current.opening).toBe(false);
    // abrir a mano vuelve a estar abriéndose hasta que la ventana aparece
    clicks.mockImplementation(show);
    act(() => result.current.open());
    expect(result.current.opening).toBe(true);
    await waitFor(() => expect(result.current.opening).toBe(false));
    expect(result.current.manualOpen).toBe(false);
  });

  it('a payment that starts while opening is no longer opening', async () => {
    mockApi();
    anchors({ paints: false });
    const { result } = renderCheckout({ openTimeoutMs: 400 });
    await act(() => result.current.submit(PAYER));
    expect(result.current.opening).toBe(true);
    const data = vi.mocked(window.Data!.init).mock.calls[0]![0] as unknown as Init;
    act(() => data.onAuthorize(payboxSucceeded('tx-1')));
    expect(result.current.opening).toBe(false);
    expect(result.current.phase).toBe('processing');
  });

  it('samePayerReopensWithoutNewIntent', async () => {
    const calls = mockApi();
    const { close, clicks } = anchors();
    const { result } = renderCheckout();
    await act(() => result.current.submit(PAYER));
    await waitFor(() => expect(clicks).toHaveBeenCalledTimes(1));
    // la persona cerró la ventana sin pagar (el Paybox la oculta) y vuelve a pulsar con los mismos datos, aunque con espacios de más
    close();
    await act(() => result.current.submit({ ...PAYER, name: ' Ana Pérez ', email: 'ana@x.test  ' }));
    await waitFor(() => expect(clicks).toHaveBeenCalledTimes(2));
    expect(intentPosts(calls)).toHaveLength(1);
    expect(window.Data!.init).toHaveBeenCalledTimes(1);
    expect(window.Data!.reload).not.toHaveBeenCalled();
    expect(result.current.intentId).toBe(INTENT_A);
    expect(result.current.phase).toBe('ready');
  });

  it('changedPayerCreatesNewIntentAndReloads', async () => {
    const calls = mockApi();
    const { close, clicks } = anchors();
    const { result } = renderCheckout();
    await act(() => result.current.submit(PAYER));
    await waitFor(() => expect(clicks).toHaveBeenCalledTimes(1));
    // la persona cierra la ventana para corregir un dato y vuelve a pulsar «Pagar» (con la ventana abierta no podría)
    close();
    await act(() => result.current.submit({ ...PAYER, phone: '0987654321' }));
    expect(intentPosts(calls)).toHaveLength(2);
    expect(window.Data!.init).toHaveBeenCalledTimes(1);
    expect(window.Data!.reload).toHaveBeenCalledTimes(1);
    expect(typeof (vi.mocked(window.Data!.reload).mock.calls[0]![0] as unknown as Init).onAuthorize).toBe('function');
    expect(result.current.intentId).toBe(INTENT_B);
    expect(new URLSearchParams(window.location.search).get('intent')).toBe(INTENT_B);
    await waitFor(() => expect(clicks).toHaveBeenCalledTimes(2));
    expect(result.current.phase).toBe('ready');
  });

  it('rejectedCallbackKeepsReady', async () => {
    const calls = mockApi();
    const { close, clicks } = anchors();
    const { result } = renderCheckout();
    await act(() => result.current.submit(PAYER));
    const data = vi.mocked(window.Data!.init).mock.calls[0]![0] as unknown as Init;
    await waitFor(() => expect(clicks).toHaveBeenCalledTimes(1));
    act(() => data.onAuthorize({ status: 'failed', id_transaccion: 'tx-1' }));
    // el pedido sigue listo y la vista muestra el aviso con el mismo botón: nada se reclama
    expect(result.current.phase).toBe('ready');
    expect(result.current.error).toEqual({ kind: 'callback' });
    expect(calls.some((c) => c.url.includes('claim'))).toBe(false);
    // reintentar con los mismos datos reabre el mismo pedido y quita el aviso
    close();
    await act(() => result.current.submit(PAYER));
    expect(result.current.error).toBeNull();
    await waitFor(() => expect(clicks).toHaveBeenCalledTimes(2));
    expect(intentPosts(calls)).toHaveLength(1);
    // un pago aceptado en el reintento sí se reclama sobre ese mismo pedido
    act(() => data.onAuthorize(payboxSucceeded('tx-2')));
    expect(result.current.phase).toBe('processing');
    await waitFor(() => expect(calls.some((c) => c.url === '/bff/public/pagoplux/claim')).toBe(true));
  });

  it('restartFromExpired', async () => {
    mockApi({ status: 'EXPIRED' });
    anchors();
    const { result } = renderCheckout();
    await act(() => result.current.submit(PAYER));
    const data = vi.mocked(window.Data!.init).mock.calls[0]![0] as unknown as Init;
    act(() => data.onAuthorize(payboxSucceeded('tx-1')));
    await waitFor(() => expect(result.current.phase).toBe('expired'));
    act(() => result.current.restart());
    expect(result.current.phase).toBe('form');
    expect(result.current.intentId).toBeNull();
    expect(result.current.error).toBeNull();
    expect(new URLSearchParams(window.location.search).has('intent')).toBe(false);
    // el pedido nuevo usa el Paybox ya iniciado
    await act(() => result.current.submit(PAYER));
    expect(window.Data!.reload).toHaveBeenCalledTimes(1);
    expect(result.current.phase).toBe('ready');
  });

  it('opening never throws without the anchors and still falls back to the manual button', async () => {
    mockApi();
    const { result } = renderCheckout();
    await act(() => result.current.submit(PAYER));
    await waitFor(() => expect(result.current.manualOpen).toBe(true));
    expect(() => act(() => result.current.open())).not.toThrow();
    expect(result.current.phase).toBe('ready');
  });

  it('unmounting cancels a pending opening', async () => {
    mockApi();
    const { clicks } = anchors({ paints: false });
    // los cuadros quedan en cola hasta vaciarla a mano: así se ve que el desmontaje cancela el que iba a pulsar #pay
    const frames = new Map<number, FrameRequestCallback>();
    let next = 0;
    vi.spyOn(window, 'requestAnimationFrame').mockImplementation((cb) => { frames.set(++next, cb); return next; });
    const cancel = vi.spyOn(window, 'cancelAnimationFrame').mockImplementation((id) => { frames.delete(id); });
    const { result, unmount } = renderCheckout();
    await act(() => result.current.submit(PAYER));
    expect(frames.size).toBe(1);
    const [pending] = [...frames.keys()];
    unmount();
    expect(cancel).toHaveBeenCalledWith(pending);
    for (const cb of frames.values()) cb(performance.now());
    await new Promise((r) => setTimeout(r, 120));
    expect(clicks).not.toHaveBeenCalled();
  });

  describe('the success response of the real Paybox (captured in the sandbox, 2026-11-21)', () => {
    const REAL_ID = '2cab8bb5-6f0e-4a8e-9c53-1d2f3a4b5c6d';
    const claimBody = () => {
      const call = vi.mocked(globalThis.fetch).mock.calls.find(([url, init]) => String(url) === '/bff/public/pagoplux/claim' && init?.method === 'POST');
      return call ? JSON.parse(String(call[1]!.body)) : null;
    };

    it('claimsTheIdTransaccionThatComesInsideDetail', async () => {
      mockApi({ status: 'CLAIMED' });
      anchors();
      const { result } = renderCheckout();
      await act(() => result.current.submit(PAYER));
      const data = vi.mocked(window.Data!.init).mock.calls[0]![0] as unknown as Init;
      // `{ code, description, status: 'succeeded', detail: { id_transaccion, … } }`: sin id en el nivel superior
      act(() => data.onAuthorize(payboxSucceeded(REAL_ID)));
      // antes: «PagoPlux no confirmó el pago» con un pago aprobado, sin reclamo, y la página invitaba a pagar otra vez
      expect(result.current.phase).toBe('processing');
      expect(result.current.error).toBeNull();
      await waitFor(() => expect(claimBody()).toEqual({ intentId: INTENT_A, transactionId: REAL_ID }));
    });

    it('the modalclose the Paybox sends right after a success changes nothing', async () => {
      mockApi({ status: 'CLAIMED' });
      anchors();
      const { result } = renderCheckout();
      await act(() => result.current.submit(PAYER));
      const data = vi.mocked(window.Data!.init).mock.calls[0]![0] as unknown as Init;
      act(() => data.onAuthorize(payboxSucceeded(REAL_ID)));
      act(() => data.onAuthorize({ modal: 'modalclose', process: 'success' }));
      expect(result.current.phase).toBe('processing');
      expect(result.current.error).toBeNull();
    });

    it('a top-level id_transaccion, as the guide lists the fields, still claims', async () => {
      mockApi({ status: 'CLAIMED' });
      anchors();
      const { result } = renderCheckout();
      await act(() => result.current.submit(PAYER));
      const data = vi.mocked(window.Data!.init).mock.calls[0]![0] as unknown as Init;
      act(() => data.onAuthorize({ status: 'succeeded', id_transaccion: REAL_ID }));
      expect(result.current.phase).toBe('processing');
      await waitFor(() => expect(claimBody()).toEqual({ intentId: INTENT_A, transactionId: REAL_ID }));
    });

    it('transactionIdOf takes the id from detail, trims it and rejects everything else', () => {
      expect(transactionIdOf(payboxSucceeded(REAL_ID))).toBe(REAL_ID);
      expect(transactionIdOf(payboxSucceeded(`  ${REAL_ID} `))).toBe(REAL_ID);
      // `detail` manda sobre el nivel superior
      expect(transactionIdOf({ status: 'succeeded', id_transaccion: 'top', detail: { id_transaccion: 'inner' } })).toBe('inner');
      for (const odd of [null, undefined, 'succeeded', 42, {}, { status: 'succeeded' }, { status: 'succeeded', detail: null }, { status: 'succeeded', detail: 'x' }, { status: 'succeeded', detail: {} },
        { status: 'succeeded', detail: { id_transaccion: 7 } }, { status: 'succeeded', detail: { id_transaccion: '  ' } }, { status: 'succeeded', detail: { id_transaccion: 'x'.repeat(129) } },
        { status: 'Failed', detail: { id_transaccion: REAL_ID } }, { modal: 'modalclose', process: 'success' }]) {
        expect(transactionIdOf(odd)).toBeNull();
      }
    });
  });

  it('a payment in progress stops watching the opening', async () => {
    mockApi();
    const { clicks } = anchors({ paints: false });
    const { result } = renderCheckout({ openTimeoutMs: 400 });
    await act(() => result.current.submit(PAYER));
    await waitFor(() => expect(clicks).toHaveBeenCalledTimes(1));
    const data = vi.mocked(window.Data!.init).mock.calls[0]![0] as unknown as Init;
    act(() => data.onAuthorize(payboxSucceeded('tx-1')));
    // ni el clic de reintento ni el respaldo manual llegan una vez que hay un pago que esperar
    await act(() => new Promise((r) => setTimeout(r, 500)));
    expect(clicks).toHaveBeenCalledTimes(1);
    expect(result.current.manualOpen).toBe(false);
  });

  describe('a payment of the ready order that starts while a changed payer creates a new order wins', () => {
    /** Pedido A listo; otro pagador envía y la espera indicada queda retenida; llega el succeeded de A; se suelta la espera. */
    async function raceWith(hold: 'createIntent' | 'loadPaybox' | 'createIntentFails') {
      const calls = mockApi({ status: 'CLAIMED' });
      const { clicks } = anchors();
      const { result } = renderCheckout({ pollTimeoutMs: 10_000 });
      await act(() => result.current.submit(PAYER));
      await waitFor(() => expect(clicks).toHaveBeenCalledTimes(1));
      const dataA = vi.mocked(window.Data!.init).mock.calls[0]![0] as unknown as Init;
      let release!: () => void;
      const gate = new Promise<void>((resolve) => { release = resolve; });
      if (hold === 'loadPaybox') vi.mocked(loadPaybox).mockImplementationOnce(() => gate);
      else {
        const base = vi.mocked(globalThis.fetch).getMockImplementation()!;
        vi.mocked(globalThis.fetch).mockImplementation(async (input, init) => {
          if (init?.method === 'POST' && String(input).endsWith('/pagoplux/intents')) {
            await gate;
            if (hold === 'createIntentFails') return new Response(JSON.stringify({ status: 500, code: 'X', detail: 'x' }), { status: 500, headers: { 'content-type': 'application/problem+json' } });
          }
          return base(input, init);
        });
      }
      let pending!: Promise<void>;
      act(() => { pending = result.current.submit({ ...PAYER, phone: '0987654321' }); });
      expect(result.current.phase).toBe('loading');
      act(() => dataA.onAuthorize(payboxSucceeded('tx-A')));
      expect(result.current.phase).toBe('processing');
      await act(async () => { release(); await pending; });
      return { calls, clicks, result };
    }

    for (const hold of ['createIntent', 'loadPaybox', 'createIntentFails'] as const) {
      it(`while waiting for ${hold}`, async () => {
        const { calls, clicks, result } = await raceWith(hold);
        // la página sigue con el pago de A: ni el Paybox de B, ni su id en la URL o en el estado, ni un error encima
        expect(result.current.phase).toBe('processing');
        expect(result.current.error).toBeNull();
        expect(result.current.intentId).toBe(INTENT_A);
        expect(new URLSearchParams(window.location.search).get('intent')).toBe(INTENT_A);
        expect(window.Data!.reload).not.toHaveBeenCalled();
        await act(() => new Promise((r) => setTimeout(r, 120)));
        expect(clicks).toHaveBeenCalledTimes(1);
        expect(result.current.manualOpen).toBe(false);
        // y el pago de A se reclama y se sigue consultando
        const claims = calls.filter((c) => c.url === '/bff/public/pagoplux/claim');
        expect(claims).toHaveLength(1);
        expect(calls.some((c) => c.url === `/bff/public/pagoplux/intents/${INTENT_A}`)).toBe(true);
        expect(window.sessionStorage.getItem(`pagoplux:claim:${INTENT_A}`)).toBeNull();
      });
    }
  });
});
