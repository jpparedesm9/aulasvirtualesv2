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
const view = (id: string, status: string) => Response.json({ id, status, purpose: 'PLAN' });

interface Call { url: string; method: string; body: unknown }
/**
 * Responde por «MÉTODO ruta»; `statuses` es la secuencia de GET del estado de `i1` (el último se repite) y `others` la de otros pedidos
 * por id (un pedido que no está ahí es 404, como uno de otra institución). Registra las llamadas.
 */
function mockApi({ create = () => Response.json(CREATED), claim = () => view('i1', 'CLAIMED'), statuses = ['CLAIMED'], others = {} }:
  { create?: () => Response; claim?: () => Response; statuses?: string[]; others?: Record<string, string[]> } = {}) {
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
      return view(other, seq[Math.min(n, seq.length - 1)]!);
    }
    return problem(404, 'NOT_FOUND');
  });
  return calls;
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
  await screen.findByRole('button', { name: 'Pagar' });
  const init = window.Data!.init as ReturnType<typeof vi.fn>;
  expect(init).toHaveBeenCalledTimes(1);
  return init.mock.calls[0]![0] as Record<string, unknown> & { onAuthorize: (r: PayboxResponse) => void };
}

const authorize = (data: { onAuthorize: (r: PayboxResponse) => void }, r: unknown) => act(() => { data.onAuthorize(r as PayboxResponse); });

describe('CheckoutView', () => {
  beforeEach(() => {
    vi.restoreAllMocks();
    vi.mocked(loadPaybox).mockReset().mockResolvedValue(undefined);
    window.Data = fakeData();
    window.history.replaceState(null, '', PAGAR_URL);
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
    renderView();
    await fillRest();
    await userEvent.click(screen.getByRole('button', { name: 'Continuar al pago' }));
    expect(await screen.findByText('Ya hay un pago en curso para este concepto: te mostramos su estado en lugar de cobrarte otra vez.')).toBeInTheDocument();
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
    const data = await startPaybox();
    expect(calls[0]).toEqual({
      url: '/bff/tenant/pagoplux/intents', method: 'POST',
      body: { purpose: 'PLAN', ref: 'BASIC:MONTHLY', payer: { identification: '1710034065', name: 'Ana Pérez', phone: '0991234567', address: 'Av. Amazonas N34', email: 'ana@x.test' } },
    });
    expect(loadPaybox).toHaveBeenCalledWith(SCRIPTS, 'n0nce');
    expect(data).toMatchObject(CREATED.data);
    expect(typeof data.onAuthorize).toBe('function');
    // «Pagar» abre el modal pulsando el botón #pay que vigila el Paybox
    const clicked = vi.fn();
    container.querySelector('button#pay')!.addEventListener('click', clicked);
    await userEvent.click(screen.getByRole('button', { name: 'Pagar' }));
    expect(clicked).toHaveBeenCalledTimes(1);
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
    await screen.findByRole('button', { name: 'Pagar' });
    expect(window.Data!.init).toHaveBeenCalledTimes(1);
  });

  it('never stores billing data in web storage', async () => {
    mockApi({ statuses: ['PAID'] });
    const setLocal = vi.spyOn(Storage.prototype, 'setItem');
    renderView();
    const data = await startPaybox();
    await authorize(data, { status: 'succeeded', id_transaccion: 'tx-1' });
    await screen.findByText('Pago confirmado');
    expect(setLocal).not.toHaveBeenCalled();
  });

  it('sanitizes the return link again on the client', () => {
    mockApi();
    renderView({ returnTo: '//evil.example' });
    expect(screen.getByRole('link', { name: 'Volver' })).toHaveAttribute('href', '/');
  });
});
