import { expectNoA11yViolations } from '@/test/a11y';
import { act, renderWithProviders as render, screen, userEvent } from '@/test/render';
import { loadPaybox, PayboxLoadError } from '@/lib/pagoplux/paybox-loader';
import type { PayboxResponse } from '@/lib/pagoplux/types';
import { CheckoutView } from './checkout-view';

vi.mock('@/lib/pagoplux/paybox-loader', async (original) => ({
  ...(await original<typeof import('@/lib/pagoplux/paybox-loader')>()), loadPaybox: vi.fn(async () => undefined), removePaybox: vi.fn(),
}));

const SCRIPTS = { jquery: 'https://code.jquery.com/jquery-3.4.1.min.js', paybox: 'https://sandbox-paybox.pagoplux.com/paybox/index_angular.js' };
const CREATED = {
  intentId: 'i1', environment: 'sandbox', scripts: SCRIPTS,
  data: { PayboxRemail: 'cobros@inst.test', PayboxSendmail: 'ana@x.test', PayboxBase0: '20.00', PayboxBase12: '0.00', PayboxDescription: 'Plan Básico' },
};
const problem = (status: number, code: string, headers: Record<string, string> = {}) =>
  new Response(JSON.stringify({ status, code, detail: code }), { status, headers: { 'content-type': 'application/problem+json', ...headers } });
const view = (id: string, status: string, purpose = 'PLAN') => Response.json({ id, status, purpose });

interface Call { url: string; method: string; body: unknown }
/**
 * Responde por «MÉTODO ruta»; `statuses` es la secuencia de GET del estado de `i1` (el último se repite) y `others` la de otros pedidos
 * por id (un pedido que no está ahí es 404, como uno de otra institución), con el propósito `othersPurpose`. Registra las llamadas.
 */
function mockApi({ create = () => Response.json(CREATED), claim = () => view('i1', 'CLAIMED'), statuses = ['CLAIMED'], others = {}, othersPurpose = 'PLAN' }:
  { create?: () => Response; claim?: () => Response; statuses?: string[]; others?: Record<string, string[]>; othersPurpose?: string } = {}) {
  const calls: Call[] = [];
  let polled = 0;
  const polledOthers: Record<string, number> = {};
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const method = init?.method ?? 'GET';
    const url = String(input);
    calls.push({ url, method, body: init?.body ? JSON.parse(String(init.body)) : undefined });
    if (method === 'POST' && url.endsWith('/pagoplux/intents')) return create();
    if (method === 'POST' && url === '/bff/public/pagoplux/claim') return claim();
    if (method === 'GET' && url === '/bff/public/pagoplux/intents/i1') return view('i1', statuses[Math.min(polled++, statuses.length - 1)]!);
    const other = method === 'GET' && url.startsWith('/bff/public/pagoplux/intents/') ? decodeURIComponent(url.slice('/bff/public/pagoplux/intents/'.length)) : null;
    if (other && others[other]) {
      const seq = others[other]!;
      const n = polledOthers[other] ?? 0;
      polledOthers[other] = n + 1;
      return view(other, seq[Math.min(n, seq.length - 1)]!, othersPurpose);
    }
    return problem(404, 'NOT_FOUND');
  });
  return calls;
}

/**
 * Retiene las consultas del estado de `id` hasta llamar a la función devuelta: así una prueba comprueba lo que se ve MIENTRAS se espera
 * al servidor sin depender de cuántos milisegundos tarda la consulta (se llama tras `mockApi`, al que envuelve).
 */
function holdStatusOf(id: string): () => void {
  const base = vi.mocked(globalThis.fetch).getMockImplementation()!;
  let release!: () => void;
  const gate = new Promise<void>((resolve) => { release = resolve; });
  vi.mocked(globalThis.fetch).mockImplementation(async (input, init) => {
    if ((init?.method ?? 'GET') === 'GET' && String(input) === `/bff/public/pagoplux/intents/${id}`) await gate;
    return base(input, init);
  });
  return release;
}

const INTENT_A = '3f0c9a52-7d1e-4b6a-9c2f-0e8d7b6a5c4d';
const INTENT_B = '8a7b6c5d-4e3f-4a1b-8c9d-0e1f2a3b4c5d';
const PAGAR_URL = '/pagar?purpose=PLAN&ref=BASIC%3AMONTHLY&return=%2Fadmin%2Fbilling';
const search = () => new URLSearchParams(window.location.search);

const fakeData = () => ({ init: vi.fn(), reload: vi.fn() });
const PREFILL = { identification: '1710034065', name: 'Ana Pérez', email: 'ana@x.test' };

function renderView(props: Partial<Parameters<typeof CheckoutView>[0]> = {}) {
  return render(<CheckoutView purpose="PLAN" purposeRef="BASIC:MONTHLY" returnTo="/admin/billing" nonce="n0nce" signedIn prefill={PREFILL} pollMs={5} pollTimeoutMs={400} {...props} />);
}

async function fillRest() {
  await userEvent.type(screen.getByLabelText(/Teléfono/), '0991234567');
  await userEvent.type(screen.getByLabelText(/Dirección/), 'Av. Amazonas N34');
}

/** Envía el formulario y espera a que el Paybox quede iniciado; devuelve el objeto que recibió `Data.init`. */
async function startPaybox() {
  await fillRest();
  await userEvent.click(screen.getByRole('button', { name: 'Continuar al pago' }));
  const init = window.Data!.init as ReturnType<typeof vi.fn>;
  await vi.waitFor(() => expect(init).toHaveBeenCalledTimes(1));
  return init.mock.calls[0]![0] as Record<string, unknown> & { onAuthorize: (r: PayboxResponse) => void };
}

const authorize = (data: { onAuthorize: (r: PayboxResponse) => void }, r: unknown) => act(() => { data.onAuthorize(r as PayboxResponse); });

describe('CheckoutView', () => {
  beforeEach(() => {
    vi.restoreAllMocks();
    vi.mocked(loadPaybox).mockReset().mockResolvedValue(undefined);
    window.Data = fakeData();
    window.history.replaceState(null, '', PAGAR_URL);
    window.sessionStorage.clear();
    window.localStorage.clear();
  });
  afterEach(() => { delete window.Data; window.history.replaceState(null, '', '/'); });

  it('noPayerDataIsPutInTheUrl', async () => {
    mockApi({ create: () => Response.json({ ...CREATED, intentId: INTENT_A }) });
    const replace = vi.spyOn(window.history, 'replaceState');
    const push = vi.spyOn(window.history, 'pushState');
    renderView();
    await startPaybox();
    // solo el id del pedido se añade, con replaceState (sin recargar ni dejar una entrada nueva en el historial); el resto de la URL se conserva
    expect(replace).toHaveBeenCalled();
    expect(push).not.toHaveBeenCalled();
    expect(window.location.pathname).toBe('/pagar');
    expect([...search().keys()].sort()).toEqual(['intent', 'purpose', 'ref', 'return']);
    expect(search().get('intent')).toBe(INTENT_A);
    expect(search().get('purpose')).toBe('PLAN');
    expect(search().get('ref')).toBe('BASIC:MONTHLY');
    expect(search().get('return')).toBe('/admin/billing');
    const href = decodeURIComponent(window.location.href);
    for (const v of ['1710034065', 'Ana', 'Pérez', '0991234567', 'Amazonas', 'ana@x.test']) expect(href).not.toContain(v);
  });

  it('an intent id that is not a UUID never reaches the URL', async () => {
    mockApi();
    renderView();
    await startPaybox();
    expect(search().has('intent')).toBe(false);
  });

  it('reloadingWithIntentInTheUrlResumesPolling', async () => {
    window.history.replaceState(null, '', `${PAGAR_URL}&intent=${INTENT_A}`);
    const calls = mockApi({ others: { [INTENT_A]: ['CLAIMED', 'SETTLING', 'PAID'] } });
    renderView({ resumeIntent: INTENT_A });
    // sin formulario mientras el servidor responde: el pedido ya está en curso
    expect(screen.queryByRole('button', { name: 'Continuar al pago' })).toBeNull();
    expect(await screen.findByText('Pago confirmado')).toBeInTheDocument();
    // solo consultó el estado: ni un pedido nuevo, ni un reclamo, ni el Paybox
    expect(calls.every((c) => c.method === 'GET' && c.url === `/bff/public/pagoplux/intents/${INTENT_A}`)).toBe(true);
    expect(calls.length).toBeGreaterThanOrEqual(3);
    expect(loadPaybox).not.toHaveBeenCalled();
    expect(window.Data!.init).not.toHaveBeenCalled();
    expect(search().get('intent')).toBe(INTENT_A);
  });

  it('a resumed order is never shown as paid until the server says so', async () => {
    mockApi({ others: { [INTENT_A]: ['CLAIMED'] } });
    renderView({ resumeIntent: INTENT_A, pollTimeoutMs: 80 });
    expect(await screen.findByText(/Procesando el pago/)).toBeInTheDocument();
    expect(await screen.findByText(/Aún no recibimos la confirmación de PagoPlux/)).toBeInTheDocument();
    expect(screen.queryByText('Pago confirmado')).toBeNull();
    // tras el tiempo de espera el pedido sigue en la URL: recargar lo vuelve a consultar en lugar de ofrecer otro cobro
    expect(search().get('intent')).toBe(INTENT_A);
    expect(screen.queryByRole('button', { name: 'Continuar al pago' })).toBeNull();
  });

  it('a409ResumesTheReportedIntent', async () => {
    const calls = mockApi({
      create: () => new Response(JSON.stringify({ status: 409, code: 'PAYMENT_IN_PROGRESS', detail: 'x', intentId: INTENT_A }),
        { status: 409, headers: { 'content-type': 'application/problem+json' } }),
      others: { [INTENT_A]: ['SETTLING', 'PAID'] },
    });
    // el aviso se quita al llegar a PAID: la consulta del estado queda retenida hasta haberlo visto (determinista, sin depender del reloj)
    const release = holdStatusOf(INTENT_A);
    renderView();
    await fillRest();
    await userEvent.click(screen.getByRole('button', { name: 'Continuar al pago' }));
    expect(await screen.findByText('Ya hay un pago en curso para este concepto: te mostramos su estado en lugar de cobrarte otra vez.')).toBeInTheDocument();
    release();
    expect(await screen.findByText('Pago confirmado')).toBeInTheDocument();
    expect(search().get('intent')).toBe(INTENT_A);
    expect(calls.filter((c) => c.method === 'POST')).toHaveLength(1);
    expect(calls.some((c) => c.url.includes('claim'))).toBe(false);
    expect(loadPaybox).not.toHaveBeenCalled();
  });

  it('a 409 PAYMENT_IN_PROGRESS without a usable id is a plain conflict', async () => {
    mockApi({ create: () => new Response(JSON.stringify({ status: 409, code: 'PAYMENT_IN_PROGRESS', detail: 'x', intentId: '../../admin' }),
      { status: 409, headers: { 'content-type': 'application/problem+json' } }) });
    renderView();
    await fillRest();
    await userEvent.click(screen.getByRole('button', { name: 'Continuar al pago' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('No se puede iniciar este pago: hay una suscripción o un pago en curso que lo impide.');
    expect(search().has('intent')).toBe(false);
  });

  it('unknownIntentInTheUrlFallsBackToTheForm', async () => {
    // desconocido, inválido o de otra institución: el servidor responde 404 y la página vuelve al formulario sin el parámetro
    window.history.replaceState(null, '', `${PAGAR_URL}&intent=${INTENT_B}`);
    const calls = mockApi();
    renderView({ resumeIntent: INTENT_B });
    expect(await screen.findByRole('button', { name: 'Continuar al pago' })).toBeEnabled();
    expect(search().has('intent')).toBe(false);
    expect(search().get('purpose')).toBe('PLAN');
    expect(calls).toEqual([{ url: `/bff/public/pagoplux/intents/${INTENT_B}`, method: 'GET', body: undefined }]);
    // y se puede pagar normalmente
    await startPaybox();
  });

  it('a resumed order that is still PENDING (or expired) shows the form again with a warning', async () => {
    for (const status of ['PENDING', 'EXPIRED']) {
      vi.restoreAllMocks();
      window.Data = fakeData();
      window.history.replaceState(null, '', `${PAGAR_URL}&intent=${INTENT_A}`);
      const calls = mockApi({ others: { [INTENT_A]: [status] } });
      const r = renderView({ resumeIntent: INTENT_A });
      expect(await screen.findByRole('button', { name: 'Continuar al pago' })).toBeEnabled();
      expect(screen.getByText(/Tu pedido anterior no se completó/)).toBeInTheDocument();
      expect(calls).toHaveLength(1);
      r.unmount();
    }
  });

  it('renders the billing form prefilled, the hidden Paybox anchors and the Spanish-only notice', async () => {
    mockApi();
    const { container } = renderView();
    expect(screen.getByLabelText(/Cédula o RUC/)).toHaveValue('1710034065');
    expect(screen.getByLabelText(/Nombre completo/)).toHaveValue('Ana Pérez');
    expect(screen.getByLabelText(/Correo electrónico/)).toHaveValue('ana@x.test');
    expect(screen.getByText('La ventana de pago de PagoPlux solo está disponible en español.')).toBeInTheDocument();
    expect(container.querySelector('#modalPaybox')).not.toBeNull();
    const pay = container.querySelector('button#pay')!;
    expect(pay).toHaveAttribute('type', 'submit');
    expect(pay.closest('form')).toBeNull();
    expect(screen.getByRole('link', { name: 'Volver' })).toHaveAttribute('href', '/admin/billing');
    await expectNoA11yViolations(container);
  });

  it('submitsBillingDataAndInitsPaybox', async () => {
    const calls = mockApi();
    const { container } = renderView();
    const clicked = vi.fn();
    container.querySelector('button#pay')!.addEventListener('click', clicked);
    const data = await startPaybox();
    expect(calls[0]).toEqual({
      url: '/bff/tenant/pagoplux/intents', method: 'POST',
      body: { purpose: 'PLAN', ref: 'BASIC:MONTHLY', payer: { identification: '1710034065', name: 'Ana Pérez', phone: '0991234567', address: 'Av. Amazonas N34', email: 'ana@x.test' } },
    });
    expect(loadPaybox).toHaveBeenCalledWith(SCRIPTS, 'n0nce');
    expect(data).toMatchObject(CREATED.data);
    expect(typeof data.onAuthorize).toBe('function');
    // el mismo clic abre el modal: la página pulsa el botón #pay que vigila el Paybox, sin una pantalla intermedia con «Pagar»
    await vi.waitFor(() => expect(clicked).toHaveBeenCalled());
    expect(screen.queryByRole('button', { name: 'Pagar' })).toBeNull();
    expect(screen.getByRole('button', { name: 'Continuar al pago' })).toBeEnabled();
    await expectNoA11yViolations(container);
  });

  it('offers opening the Paybox by hand when its window does not show up', async () => {
    mockApi();
    const { container } = renderView({ openTimeoutMs: 60 });
    const clicked = vi.fn();
    container.querySelector('button#pay')!.addEventListener('click', clicked);
    await startPaybox();
    // #modalPaybox sigue vacío (el Paybox no pintó su ventana): pasado el tiempo, «Pagar» la abre con un clic de la persona
    const pay = await screen.findByRole('button', { name: 'Pagar' });
    const before = clicked.mock.calls.length;
    await userEvent.click(pay);
    await vi.waitFor(() => expect(clicked.mock.calls.length).toBeGreaterThan(before));
    expect(window.Data!.init).toHaveBeenCalledTimes(1);
    await expectNoA11yViolations(container);
  });

  it('trims the billing data before sending it', async () => {
    const calls = mockApi();
    renderView({ prefill: { identification: ' 1710034065 ', name: ' Ana Pérez ', email: 'ana@x.test ' } });
    await startPaybox();
    expect((calls[0]!.body as { payer: unknown }).payer).toEqual({ identification: '1710034065', name: 'Ana Pérez', phone: '0991234567', address: 'Av. Amazonas N34', email: 'ana@x.test' });
  });

  it('uses the public endpoint for an anonymous membership sign-up', async () => {
    const calls = mockApi();
    renderView({ purpose: 'MEMBERSHIP', purposeRef: 'sub-1', signedIn: false, returnTo: '/unirse/retorno?sub=0b6f4d1e-2c3a-4b5d-8e9f-a1b2c3d4e5f6' });
    await startPaybox();
    expect(calls[0]!.url).toBe('/bff/public/pagoplux/intents');
    expect(calls[0]!.body).toMatchObject({ purpose: 'MEMBERSHIP', ref: 'sub-1' });
    expect(screen.getByRole('link', { name: 'Volver' })).toHaveAttribute('href', '/unirse/retorno?sub=0b6f4d1e-2c3a-4b5d-8e9f-a1b2c3d4e5f6');
  });

  it('a signed-in membership renewal uses the tenant endpoint', async () => {
    const calls = mockApi();
    renderView({ purpose: 'MEMBERSHIP', purposeRef: 'sub-1', signedIn: true, returnTo: '/profile/membership' });
    await startPaybox();
    expect(calls[0]!.url).toBe('/bff/tenant/pagoplux/intents');
  });

  it('claimsAfterSucceededAuthorize', async () => {
    const calls = mockApi({ statuses: ['PAID'] });
    renderView();
    const data = await startPaybox();
    await authorize(data, { status: 'succeeded', id_transaccion: 'tx-123', amount: 20 });
    await vi.waitFor(() => expect(calls.some((c) => c.url === '/bff/public/pagoplux/claim')).toBe(true));
    const claim = calls.find((c) => c.url === '/bff/public/pagoplux/claim')!;
    expect(claim).toEqual({ url: '/bff/public/pagoplux/claim', method: 'POST', body: { intentId: 'i1', transactionId: 'tx-123' } });
    // un segundo onAuthorize no reclama otra vez
    await authorize(data, { status: 'succeeded', id_transaccion: 'tx-999' });
    await screen.findByText('Pago confirmado');
    expect(calls.filter((c) => c.url === '/bff/public/pagoplux/claim')).toHaveLength(1);
  });

  it('pollsUntilPaid', async () => {
    const calls = mockApi({ statuses: ['CLAIMED', 'SETTLING', 'PAID'] });
    renderView();
    const data = await startPaybox();
    await authorize(data, { status: 'succeeded', id_transaccion: 'tx-1' });
    expect(await screen.findByText('Pago confirmado')).toBeInTheDocument();
    expect(calls.filter((c) => c.url === '/bff/public/pagoplux/intents/i1')).toHaveLength(3);
    expect(screen.getByRole('link', { name: 'Volver' })).toHaveAttribute('href', '/admin/billing');
  });

  it('neverShowsPaidFromCallbackAlone', async () => {
    const calls = mockApi({ claim: () => view('i1', 'CLAIMED'), statuses: ['CLAIMED'] });
    renderView({ pollTimeoutMs: 10_000 });
    const data = await startPaybox();
    await authorize(data, { status: 'succeeded', id_transaccion: 'tx-1' });
    expect(await screen.findByText(/Procesando el pago/)).toBeInTheDocument();
    await vi.waitFor(() => expect(calls.filter((c) => c.method === 'GET').length).toBeGreaterThanOrEqual(3));
    expect(screen.queryByText('Pago confirmado')).toBeNull();
    expect(screen.getByText(/Procesando el pago/)).toBeInTheDocument();
  });

  it('keeps polling even if the claim fails (the processor notice can still settle it)', async () => {
    mockApi({ claim: () => problem(409, 'CONFLICT'), statuses: ['REVIEW'] });
    renderView();
    const data = await startPaybox();
    await authorize(data, { status: 'succeeded', id_transaction: 'x', id_transaccion: 'tx-1' });
    expect(await screen.findByText('Pago en revisión')).toBeInTheDocument();
  });

  it('retries a failed claim inside the poll while the order is still PENDING, then stops claiming', async () => {
    // el primer reclamo cae (red o 429): sin repetirlo, la liquidación dependería del casado automático
    const claims = [() => problem(429, 'RATE_LIMITED'), () => view('i1', 'CLAIMED')];
    let claimed = 0;
    const calls = mockApi({ claim: () => claims[Math.min(claimed++, claims.length - 1)]!(), statuses: ['PENDING', 'CLAIMED', 'PAID'] });
    renderView();
    const data = await startPaybox();
    await authorize(data, { status: 'succeeded', id_transaccion: 'tx-7' });
    expect(await screen.findByText('Pago confirmado')).toBeInTheDocument();
    const sent = calls.filter((c) => c.url === '/bff/public/pagoplux/claim');
    expect(sent).toHaveLength(2);
    expect(sent.every((c) => (c.body as { transactionId: string }).transactionId === 'tx-7')).toBe(true);
  });

  it('a network failure of the claim is retried too, but a 409 (the server decided) is not', async () => {
    let claimed = 0;
    const calls = mockApi({
      claim: () => { claimed++; if (claimed === 1) throw new TypeError('Failed to fetch'); return problem(409, 'CONFLICT'); },
      statuses: ['PENDING', 'PENDING', 'PENDING', 'REVIEW'],
    });
    renderView();
    const data = await startPaybox();
    await authorize(data, { status: 'succeeded', id_transaccion: 'tx-8' });
    expect(await screen.findByText('Pago en revisión')).toBeInTheDocument();
    expect(calls.filter((c) => c.url === '/bff/public/pagoplux/claim')).toHaveLength(2);
  });

  it('does not claim again once the server no longer reports the order as PENDING', async () => {
    const calls = mockApi({ claim: () => problem(503, 'UNAVAILABLE'), statuses: ['SETTLING', 'PAID'] });
    renderView();
    const data = await startPaybox();
    await authorize(data, { status: 'succeeded', id_transaccion: 'tx-9' });
    expect(await screen.findByText('Pago confirmado')).toBeInTheDocument();
    // el primero falló sin estado conocido: se repite una vez en el siguiente tic; tras ver SETTLING ya no
    expect(calls.filter((c) => c.url === '/bff/public/pagoplux/claim')).toHaveLength(2);
  });

  it('showsReviewAndExpired', async () => {
    mockApi({ statuses: ['CLAIMED', 'REVIEW'] });
    const first = renderView();
    let data = await startPaybox();
    await authorize(data, { status: 'succeeded', id_transaccion: 'tx-1' });
    expect(await screen.findByText('Pago en revisión')).toBeInTheDocument();
    expect(screen.queryByText('Pago confirmado')).toBeNull();
    first.unmount();

    vi.restoreAllMocks();
    window.Data = fakeData();
    mockApi({ statuses: ['EXPIRED'] });
    renderView();
    data = await startPaybox();
    await authorize(data, { status: 'succeeded', id_transaccion: 'tx-2' });
    expect(await screen.findByText('El pedido caducó')).toBeInTheDocument();
    expect(screen.queryByText('Pago confirmado')).toBeNull();
  });

  it('a callback with an odd shape does not claim and shows an error', async () => {
    for (const odd of [{ status: 'succeeded' }, { status: 'succeeded', id_transaccion: '' }, { status: 'succeeded', id_transaccion: '   ' }, { status: 'succeeded', id_transaccion: 42 },
      { status: 'succeeded', id_transaccion: 'x'.repeat(129) }, { status: 'failed', id_transaccion: 'tx-1' }, null, 'succeeded']) {
      vi.restoreAllMocks();
      window.Data = fakeData();
      const calls = mockApi();
      const r = renderView();
      const data = await startPaybox();
      await authorize(data, odd);
      expect(await screen.findByText('PagoPlux no confirmó el pago. Puedes intentarlo de nuevo.')).toBeInTheDocument();
      expect(calls.some((c) => c.url.includes('claim'))).toBe(false);
      expect(screen.queryByText(/Procesando el pago/)).toBeNull();
      // el pedido sigue listo: el formulario, con sus datos, vuelve a abrir la ventana
      expect(screen.getByRole('button', { name: 'Continuar al pago' })).toBeEnabled();
      expect(screen.getByLabelText(/Teléfono/)).toHaveValue('0991234567');
      r.unmount();
    }
  });

  it('stops waiting after the timeout without claiming success', async () => {
    mockApi({ statuses: ['CLAIMED'] });
    renderView({ pollTimeoutMs: 60 });
    const data = await startPaybox();
    await authorize(data, { status: 'succeeded', id_transaccion: 'tx-1' });
    expect(await screen.findByText(/Aún no recibimos la confirmación de PagoPlux/)).toBeInTheDocument();
    expect(screen.queryByText('Pago confirmado')).toBeNull();
  });

  it('invalidIdentificationBlocksSubmit', async () => {
    const calls = mockApi();
    renderView({ prefill: { ...PREFILL, identification: '1710034066' } });
    await fillRest();
    await userEvent.click(screen.getByRole('button', { name: 'Continuar al pago' }));
    expect(await screen.findByText('La cédula o el RUC no es válido.')).toBeInTheDocument();
    expect(screen.getByLabelText(/Cédula o RUC/)).toHaveAttribute('aria-invalid', 'true');
    expect(calls).toHaveLength(0);
    expect(loadPaybox).not.toHaveBeenCalled();
  });

  it('requires every field and a valid email before calling the backend', async () => {
    const calls = mockApi();
    renderView({ prefill: {} });
    await userEvent.click(screen.getByRole('button', { name: 'Continuar al pago' }));
    expect(await screen.findAllByText('Este campo es obligatorio.')).toHaveLength(5);
    await userEvent.type(screen.getByLabelText(/Correo electrónico/), 'no-es-correo');
    await userEvent.click(screen.getByRole('button', { name: 'Continuar al pago' }));
    expect(await screen.findByText('Introduce un correo válido.')).toBeInTheDocument();
    expect(calls).toHaveLength(0);
  });

  it.each([
    [() => problem(503, 'PAGOPLUX_NOT_CONFIGURED'), 'Los pagos con PagoPlux no están disponibles en este momento.'],
    [() => problem(409, 'CONFLICT'), 'No se puede iniciar este pago: hay una suscripción o un pago en curso que lo impide.'],
    [() => problem(422, 'VALIDATION'), 'Revisa los datos de facturación: no son válidos para PagoPlux.'],
    [() => problem(429, 'RATE_LIMITED', { 'retry-after': '30' }), 'Demasiados intentos. Espera 30 s e inténtalo de nuevo.'],
    [() => problem(403, 'FORBIDDEN'), 'No tienes permiso para realizar este pago.'],
    [() => problem(500, 'INTERNAL'), 'No pudimos iniciar el pago. Inténtalo de nuevo.'],
  ])('maps create errors to messages (%#)', async (create, message) => {
    mockApi({ create });
    renderView();
    await fillRest();
    await userEvent.click(screen.getByRole('button', { name: 'Continuar al pago' }));
    expect(await screen.findByRole('alert')).toHaveTextContent(message);
    expect(loadPaybox).not.toHaveBeenCalled();
    expect(window.Data!.init).not.toHaveBeenCalled();
    // el formulario sigue disponible para reintentar
    expect(screen.getByRole('button', { name: 'Continuar al pago' })).toBeEnabled();
  });

  it('a script that fails to load shows an error and lets the user retry', async () => {
    mockApi();
    vi.mocked(loadPaybox).mockRejectedValueOnce(new PayboxLoadError('script'));
    renderView();
    await fillRest();
    await userEvent.click(screen.getByRole('button', { name: 'Continuar al pago' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('No se pudo cargar la ventana de pago de PagoPlux.');
    await userEvent.click(screen.getByRole('button', { name: 'Continuar al pago' }));
    await vi.waitFor(() => expect(window.Data!.init).toHaveBeenCalledTimes(1));
  });

  it('never stores billing data in web storage', async () => {
    mockApi({ statuses: ['PAID'] });
    const setItem = vi.spyOn(Storage.prototype, 'setItem');
    renderView();
    const data = await startPaybox();
    // nada antes del onAuthorize: los datos del pagador solo viven en memoria
    expect(setItem).not.toHaveBeenCalled();
    await authorize(data, { status: 'succeeded', id_transaccion: 'tx-1' });
    await screen.findByText('Pago confirmado');
    // lo único que se guarda (y solo en sessionStorage) es el id_transaccion, bajo una clave del id del pedido
    expect(setItem.mock.calls).toEqual([['pagoplux:claim:i1', 'tx-1']]);
    expect(setItem.mock.contexts.every((s) => s === window.sessionStorage)).toBe(true);
    expect(window.localStorage).toHaveLength(0);
    const stored = JSON.stringify(setItem.mock.calls);
    for (const v of ['1710034065', 'Ana', 'Pérez', '0991234567', 'Amazonas', 'ana@x.test']) expect(stored).not.toContain(v);
  });

  it('expiredAfterASuccessfulAuthorizeShowsVerifyingNotRestart', async () => {
    // el comprador pagó en el Paybox, los dos reclamos cayeron (503) y el pedido caducó: no se le invita a pagar otra vez
    const calls = mockApi({ claim: () => problem(503, 'UNAVAILABLE'), statuses: ['EXPIRED'] });
    renderView();
    const data = await startPaybox();
    await authorize(data, { status: 'succeeded', id_transaccion: 'tx-5' });
    expect(await screen.findByText('Estamos verificando tu pago')).toBeInTheDocument();
    expect(screen.getByText(/No vuelvas a pagar/)).toHaveTextContent(/soporte/);
    expect(calls.filter((c) => c.url === '/bff/public/pagoplux/claim')).toHaveLength(2);
    expect(screen.queryByText('El pedido caducó')).toBeNull();
    expect(screen.queryByText(/inícialo de nuevo/)).toBeNull();
    expect(screen.queryByText('Pago confirmado')).toBeNull();
    expect(screen.queryByRole('button', { name: 'Continuar al pago' })).toBeNull();
    // el reclamo nunca se aceptó: el id_transaccion sigue en la pestaña y recargar vuelve a reclamarlo (el servidor admite reclamar un caducado)
    expect(window.sessionStorage.getItem('pagoplux:claim:i1')).toBe('tx-5');
  });

  it('focusMovesToTheResultWhenTheFormUnmounts', async () => {
    mockApi({ statuses: ['CLAIMED', 'CLAIMED', 'CLAIMED', 'CLAIMED', 'CLAIMED', 'PAID'] });
    renderView({ pollMs: 40, pollTimeoutMs: 2_000 });
    const data = await startPaybox();
    // con el pedido listo el formulario sigue en pantalla: el botón que se pulsó conserva el foco
    expect(screen.getByRole('button', { name: 'Continuar al pago' })).toHaveFocus();
    // al pasar a procesar el formulario se desmonta: el foco pasa al resultado, no se pierde en <body>
    await authorize(data, { status: 'succeeded', id_transaccion: 'tx-1' });
    await vi.waitFor(() => expect(document.activeElement).toHaveTextContent(/Procesando el pago/));
    await screen.findByText('Pago confirmado');
    await vi.waitFor(() => expect(document.activeElement).toHaveTextContent('Pago confirmado'));
    expect(document.activeElement).not.toBe(document.body);
  });

  it('warnsBeforeUnloadWhileProcessing', async () => {
    const unloadBlocked = () => {
      const e = new Event('beforeunload', { cancelable: true });
      window.dispatchEvent(e);
      return e.defaultPrevented;
    };
    mockApi({ statuses: ['CLAIMED'] });
    const first = renderView({ pollTimeoutMs: 400 });
    expect(unloadBlocked()).toBe(false);   // formulario
    const data = await startPaybox();
    expect(unloadBlocked()).toBe(false);   // Paybox listo, sin pago reclamado
    await authorize(data, { status: 'succeeded', id_transaccion: 'tx-1' });
    await screen.findByText(/Procesando el pago/);
    expect(unloadBlocked()).toBe(true);    // reclamado y sin resultado final
    await screen.findByText(/Aún no recibimos la confirmación de PagoPlux/);
    expect(unloadBlocked()).toBe(false);   // se dejó de esperar
    first.unmount();

    vi.restoreAllMocks();
    window.Data = fakeData();
    mockApi({ statuses: ['CLAIMED', 'PAID'] });
    const second = renderView();
    await authorize(await startPaybox(), { status: 'succeeded', id_transaccion: 'tx-2' });
    await screen.findByText('Pago confirmado');
    expect(unloadBlocked()).toBe(false);   // resultado final
    second.unmount();
    expect(unloadBlocked()).toBe(false);   // y el oyente no sobrevive al desmontaje
  });

  it('a resumed intent of another purpose is treated like an unknown one', async () => {
    // un enlace /pagar?purpose=PLAN&…&intent=<pedido PAGADO de un PACK> no puede mostrar «Pago confirmado» de algo que no se compró
    window.history.replaceState(null, '', `${PAGAR_URL}&intent=${INTENT_A}`);
    const calls = mockApi({ others: { [INTENT_A]: ['PAID'] }, othersPurpose: 'PACK' });
    renderView({ resumeIntent: INTENT_A });
    expect(await screen.findByRole('button', { name: 'Continuar al pago' })).toBeEnabled();
    expect(search().has('intent')).toBe(false);
    expect(search().get('purpose')).toBe('PLAN');
    expect(screen.queryByText('Pago confirmado')).toBeNull();
    expect(screen.queryByText(/Tu pedido anterior no se completó/)).toBeNull();
    expect(calls).toEqual([{ url: `/bff/public/pagoplux/intents/${INTENT_A}`, method: 'GET', body: undefined }]);
  });

  it('a resumed intent of another purpose is never re-claimed with a stored transaction', async () => {
    window.sessionStorage.setItem(`pagoplux:claim:${INTENT_A}`, 'tx-55');
    const calls = mockApi({ others: { [INTENT_A]: ['PENDING'] }, othersPurpose: 'PACK' });
    renderView({ resumeIntent: INTENT_A });
    expect(await screen.findByRole('button', { name: 'Continuar al pago' })).toBeEnabled();
    expect(calls.some((c) => c.url.includes('claim'))).toBe(false);
  });

  it('the in-progress notice is cleared when the checkout reaches a final phase', async () => {
    for (const [status, final] of [['PAID', 'Pago confirmado'], ['REVIEW', 'Pago en revisión'], ['EXPIRED', 'El pedido caducó']] as const) {
      vi.restoreAllMocks();
      window.Data = fakeData();
      mockApi({
        create: () => new Response(JSON.stringify({ status: 409, code: 'PAYMENT_IN_PROGRESS', detail: 'x', intentId: INTENT_A }),
          { status: 409, headers: { 'content-type': 'application/problem+json' } }),
        others: { [INTENT_A]: ['SETTLING', status] },
      });
      const release = holdStatusOf(INTENT_A);
      const r = renderView();
      await fillRest();
      await userEvent.click(screen.getByRole('button', { name: 'Continuar al pago' }));
      expect(await screen.findByText(/Ya hay un pago en curso para este concepto/)).toBeInTheDocument();
      release();
      expect(await screen.findByText(final)).toBeInTheDocument();
      expect(screen.queryByText(/Ya hay un pago en curso para este concepto/)).toBeNull();
      r.unmount();
    }
  });

  it('a stale resumed order offers starting again after the timeout', async () => {
    window.history.replaceState(null, '', `${PAGAR_URL}&intent=${INTENT_A}`);
    const calls = mockApi({ others: { [INTENT_A]: ['CLAIMED'] } });
    renderView({ resumeIntent: INTENT_A, pollTimeoutMs: 80 });
    expect(await screen.findByText(/Aún no recibimos la confirmación de PagoPlux/)).toBeInTheDocument();
    expect(search().get('intent')).toBe(INTENT_A);
    expect(screen.queryByRole('button', { name: 'Continuar al pago' })).toBeNull();
    await userEvent.click(screen.getByRole('button', { name: 'Empezar de nuevo' }));
    expect(await screen.findByRole('button', { name: 'Continuar al pago' })).toBeEnabled();
    expect(search().has('intent')).toBe(false);
    expect(search().get('purpose')).toBe('PLAN');
    expect(screen.queryByRole('alert')).toBeNull();
    // el foco no se pierde con el botón que desaparece: va al primer campo del formulario
    expect(screen.getByLabelText(/Cédula o RUC/)).toHaveFocus();
    expect(calls.every((c) => c.method === 'GET')).toBe(true);
    // y se puede pagar normalmente
    await startPaybox();
  });

  it('a 409 to an order this tab already paid never offers starting again after the timeout', async () => {
    // M3: la pestaña guardó el id_transaccion del pedido que reporta el 409 (CLAIMED): agotado el tiempo, no se invita a pagar otra vez
    window.sessionStorage.setItem(`pagoplux:claim:${INTENT_A}`, 'tx-59');
    mockApi({
      create: () => new Response(JSON.stringify({ status: 409, code: 'PAYMENT_IN_PROGRESS', detail: 'x', intentId: INTENT_A }),
        { status: 409, headers: { 'content-type': 'application/problem+json' } }),
      others: { [INTENT_A]: ['CLAIMED'] },
    });
    renderView({ pollTimeoutMs: 60 });
    await fillRest();
    await userEvent.click(screen.getByRole('button', { name: 'Continuar al pago' }));
    expect(await screen.findByText(/Aún no recibimos la confirmación de PagoPlux/)).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Empezar de nuevo' })).toBeNull();
    expect(screen.queryByRole('button', { name: 'Continuar al pago' })).toBeNull();
  });

  it('a 422 naming a payer field shows its own message and marks and focuses the field', async () => {
    // M4: el servidor nombra el campo (propiedad field de un VALIDATION, o errors[] de la validación del cuerpo), nunca el valor
    const invalid = (body: object) => () => new Response(JSON.stringify({ status: 422, code: 'VALIDATION', detail: 'x', ...body }),
      { status: 422, headers: { 'content-type': 'application/problem+json' } });
    for (const [body, label, message] of [
      [{ field: 'payer.name' }, /Nombre/, 'Revisa tu nombre: no es válido para PagoPlux.'],
      [{ field: 'payer.email' }, /Correo electrónico/, 'Revisa tu correo: no es válido para PagoPlux.'],
      [{ errors: [{ field: 'payer.address', message: 'size must be between 1 and 200' }] }, /Dirección/, 'Revisa tu dirección: no es válida para PagoPlux.'],
      [{ field: 'payer.phone' }, /Teléfono/, 'Revisa tu teléfono: no es válido para PagoPlux.'],
    ] as const) {
      vi.restoreAllMocks();
      mockApi({ create: invalid(body) });
      const r = renderView();
      await fillRest();
      await userEvent.click(screen.getByRole('button', { name: 'Continuar al pago' }));
      // el aviso de arriba y el error del propio campo (también role=alert), con el mismo texto
      const alerts = await screen.findAllByRole('alert');
      expect(alerts).toHaveLength(2);
      for (const alert of alerts) expect(alert).toHaveTextContent(message);
      expect(screen.getByLabelText(label)).toHaveAttribute('aria-invalid', 'true');
      expect(screen.getByLabelText(label)).toHaveFocus();
      expect(loadPaybox).not.toHaveBeenCalled();
      r.unmount();
    }
  });

  it('a 422 naming the identification marks the identification field', async () => {
    mockApi({ create: () => new Response(JSON.stringify({ status: 422, code: 'VALIDATION', detail: 'x', field: 'payer.identification' }),
      { status: 422, headers: { 'content-type': 'application/problem+json' } }) });
    renderView();
    await fillRest();
    await userEvent.click(screen.getByRole('button', { name: 'Continuar al pago' }));
    const alerts = await screen.findAllByRole('alert');
    expect(alerts).toHaveLength(2);
    for (const alert of alerts) expect(alert).toHaveTextContent('La cédula o el RUC no es válido.');
    expect(screen.getByLabelText(/Cédula o RUC/)).toHaveAttribute('aria-invalid', 'true');
    expect(screen.getByLabelText(/Cédula o RUC/)).toHaveFocus();
  });

  it('a timeout after paying in this page never offers starting again', async () => {
    mockApi({ statuses: ['CLAIMED'] });
    renderView({ pollTimeoutMs: 60 });
    await authorize(await startPaybox(), { status: 'succeeded', id_transaccion: 'tx-1' });
    expect(await screen.findByText(/Aún no recibimos la confirmación de PagoPlux/)).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Empezar de nuevo' })).toBeNull();
  });

  it('the transaction id is stored before the claim is sent and cleared once the claim is accepted', async () => {
    let storedAtClaim: string | null = 'unset';
    mockApi({ claim: () => { storedAtClaim = window.sessionStorage.getItem('pagoplux:claim:i1'); return view('i1', 'CLAIMED'); }, statuses: ['CLAIMED'] });
    renderView({ pollTimeoutMs: 10_000 });
    await authorize(await startPaybox(), { status: 'succeeded', id_transaccion: 'tx-3' });
    await vi.waitFor(() => expect(storedAtClaim).toBe('tx-3'));
    await vi.waitFor(() => expect(window.sessionStorage.getItem('pagoplux:claim:i1')).toBeNull());
  });

  it('the stored transaction id is cleared when the order reaches a final state', async () => {
    for (const status of ['PAID', 'REVIEW']) {
      vi.restoreAllMocks();
      window.Data = fakeData();
      window.sessionStorage.clear();
      // el reclamo nunca se acepta: solo el estado final del servidor quita la clave
      mockApi({ claim: () => problem(409, 'CONFLICT'), statuses: ['PENDING', status] });
      const r = renderView();
      await authorize(await startPaybox(), { status: 'succeeded', id_transaccion: 'tx-4' });
      await screen.findByText(status === 'PAID' ? 'Pago confirmado' : 'Pago en revisión');
      expect(window.sessionStorage.getItem('pagoplux:claim:i1')).toBeNull();
      r.unmount();
    }
  });

  it('storedTransactionIsReclaimedOnResume', async () => {
    // recarga entre el pago en el Paybox y el reclamo: el pedido sigue PENDING, pero la pestaña guarda el id_transaccion
    window.history.replaceState(null, '', `${PAGAR_URL}&intent=${INTENT_A}`);
    window.sessionStorage.setItem(`pagoplux:claim:${INTENT_A}`, 'tx-55');
    const calls = mockApi({ claim: () => view(INTENT_A, 'CLAIMED'), others: { [INTENT_A]: ['PENDING', 'CLAIMED', 'PAID'] } });
    renderView({ resumeIntent: INTENT_A });
    // el éxito solo llega con el PAID del servidor, nunca por el reclamo
    expect(await screen.findByText('Pago confirmado')).toBeInTheDocument();
    expect(calls.filter((c) => c.method === 'POST')).toEqual([
      { url: '/bff/public/pagoplux/claim', method: 'POST', body: { intentId: INTENT_A, transactionId: 'tx-55' } },
    ]);
    expect(loadPaybox).not.toHaveBeenCalled();
    expect(screen.queryByText(/Tu pedido anterior no se completó/)).toBeNull();
    expect(window.sessionStorage.getItem(`pagoplux:claim:${INTENT_A}`)).toBeNull();
  });

  it('a stored transaction of an expired order is re-claimed too (the server still accepts it)', async () => {
    window.sessionStorage.setItem(`pagoplux:claim:${INTENT_A}`, 'tx-56');
    const calls = mockApi({ claim: () => view(INTENT_A, 'CLAIMED'), others: { [INTENT_A]: ['EXPIRED', 'PAID'] } });
    renderView({ resumeIntent: INTENT_A });
    expect(await screen.findByText('Pago confirmado')).toBeInTheDocument();
    expect(calls.filter((c) => c.url === '/bff/public/pagoplux/claim')).toHaveLength(1);
  });

  it('a re-claim refused with 409 on resume keeps polling without showing success', async () => {
    window.sessionStorage.setItem(`pagoplux:claim:${INTENT_A}`, 'tx-57');
    const calls = mockApi({ claim: () => problem(409, 'CONFLICT'), others: { [INTENT_A]: ['PENDING'] } });
    renderView({ resumeIntent: INTENT_A, pollTimeoutMs: 80 });
    expect(await screen.findByText(/Aún no recibimos la confirmación de PagoPlux/)).toBeInTheDocument();
    expect(calls.filter((c) => c.url === '/bff/public/pagoplux/claim')).toHaveLength(1);
    expect(screen.queryByText('Pago confirmado')).toBeNull();
    // con un id_transaccion en juego no se ofrece empezar de nuevo
    expect(screen.queryByRole('button', { name: 'Empezar de nuevo' })).toBeNull();
  });

  it('without a stored transaction a PENDING resume shows the form (a key of another order does not count)', async () => {
    window.sessionStorage.setItem(`pagoplux:claim:${INTENT_B}`, 'tx-58');
    const calls = mockApi({ others: { [INTENT_A]: ['PENDING'] } });
    renderView({ resumeIntent: INTENT_A });
    expect(await screen.findByRole('button', { name: 'Continuar al pago' })).toBeEnabled();
    expect(screen.getByText(/Tu pedido anterior no se completó/)).toBeInTheDocument();
    expect(calls.some((c) => c.url.includes('claim'))).toBe(false);
  });

  it('a blocked sessionStorage does not break paying nor resuming', async () => {
    vi.spyOn(window, 'sessionStorage', 'get').mockImplementation(() => { throw new DOMException('blocked', 'SecurityError'); });
    mockApi({ statuses: ['CLAIMED', 'PAID'] });
    const first = renderView();
    await authorize(await startPaybox(), { status: 'succeeded', id_transaccion: 'tx-6' });
    expect(await screen.findByText('Pago confirmado')).toBeInTheDocument();
    first.unmount();

    window.history.replaceState(null, '', `${PAGAR_URL}&intent=${INTENT_A}`);
    mockApi({ others: { [INTENT_A]: ['PENDING'] } });
    renderView({ resumeIntent: INTENT_A });
    expect(await screen.findByRole('button', { name: 'Continuar al pago' })).toBeEnabled();
    expect(screen.getByText(/Tu pedido anterior no se completó/)).toBeInTheDocument();
  });

  it('sanitizes the return link again on the client', () => {
    mockApi();
    renderView({ returnTo: '//evil.example' });
    expect(screen.getByRole('link', { name: 'Volver' })).toHaveAttribute('href', '/');
  });
});
