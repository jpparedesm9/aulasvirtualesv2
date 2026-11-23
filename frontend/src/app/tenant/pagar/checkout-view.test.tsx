import { expectNoA11yViolations } from '@/test/a11y';
import { act, fireEvent, renderWithProviders as render, screen, userEvent, within } from '@/test/render';
import { loadPaybox, PayboxLoadError } from '@/lib/pagoplux/paybox-loader';
import { payboxSucceeded } from '@/test/paybox';
import type { BillingProfile, ProfileListing, ReadableProfile } from '@/lib/billing-profiles/types';
import type { CheckoutMethod, CheckoutSummary } from '@/lib/billing/checkout-options';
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
type Handler = (url: string, body: unknown) => Response | Promise<Response>;
/**
 * Responde por «MÉTODO ruta»; `statuses` es la secuencia de GET del estado de `i1` (el último se repite) y `others` la de otros pedidos
 * por id (un pedido que no está ahí es 404, como uno de otra institución), con el propósito `othersPurpose`. Registra las llamadas.
 */
function mockApi({ create = () => Response.json(CREATED), claim = () => view('i1', 'CLAIMED'), statuses = ['CLAIMED'], others = {}, othersPurpose = 'PLAN', extra = {} }:
  { create?: () => Response; claim?: () => Response; statuses?: string[]; others?: Record<string, string[]>; othersPurpose?: string; extra?: Record<string, Handler> } = {}) {
  const calls: Call[] = [];
  let polled = 0;
  const polledOthers: Record<string, number> = {};
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const method = init?.method ?? 'GET';
    const url = String(input);
    const body = init?.body ? JSON.parse(String(init.body)) : undefined;
    calls.push({ url, method, body });
    // «MÉTODO ruta» exacta, o «MÉTODO ruta*» por prefijo (perfiles, checkout de PayPal, previsualización)
    const handler = extra[`${method} ${url}`] ?? Object.entries(extra).find(([k]) => k.endsWith('*') && `${method} ${url}`.startsWith(k.slice(0, -1)))?.[1];
    if (handler) return handler(url, body);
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

const PAGOPLUX: CheckoutMethod = { provider: 'PAGOPLUX', available: true, reason: null, periodEnd: null };
const PAYPAL: CheckoutMethod = { provider: 'PAYPAL', available: true, reason: null, periodEnd: null };
const SUMMARY: CheckoutSummary = { title: 'Plan Básico', lines: ['Hasta 50 usuarios activos al mes'], amountCents: 2000, taxIncluded: false, recurrence: 'PREPAID_MONTH' };
const PACK_SUMMARY: CheckoutSummary = { title: 'Paquete de IA', lines: ['1000 consultas de IA'], amountCents: 700, taxIncluded: true, recurrence: 'ONE_TIME' };
const NO_PROFILES: ProfileListing = { profiles: [], canSave: true, max: 5 };
const SAVED: ReadableProfile = {
  id: 'p1', label: 'Institución', isDefault: true, readable: true, updatedAt: '2026-11-20T10:00:00Z',
  data: { idType: 'RUC', identification: '1791234561001', name: 'Unidad Educativa Demo', address: 'Av. Siempre Viva 742', phone: '022345678', email: 'facturacion@demo.edu.ec' },
};
const withSaved = (...profiles: BillingProfile[]): ProfileListing => ({ profiles, canSave: true, max: 5 });
const SAVED_PAYER = { identification: '1791234561001', name: 'Unidad Educativa Demo', phone: '022345678', address: 'Av. Siempre Viva 742', email: 'facturacion@demo.edu.ec' };

/** El botón principal con PagoPlux: «Pagar 20,00 US$ con PagoPlux» (el importe con el formato del idioma). */
const PAY = /^Pagar .+ con PagoPlux$/;

function renderView(props: Partial<Parameters<typeof CheckoutView>[0]> = {}) {
  return render(<CheckoutView purpose="PLAN" purposeRef="BASIC:MONTHLY" returnTo="/admin/billing" nonce="n0nce" signedIn locale="es" tenantName="Unidad Educativa Demo"
    summary={SUMMARY} methods={[PAGOPLUX]} profiles={NO_PROFILES} scope="INSTITUTION" prefill={PREFILL} pollMs={5} pollTimeoutMs={400} {...props} />);
}

async function fillRest() {
  await userEvent.type(screen.getByLabelText(/Teléfono/), '0991234567');
  await userEvent.type(screen.getByLabelText(/Dirección/), 'Av. Amazonas N34');
}

/** Envía el formulario y espera a que el Paybox quede iniciado; devuelve el objeto que recibió `Data.init`. */
async function startPaybox() {
  await fillRest();
  await userEvent.click(screen.getByRole('button', { name: PAY }));
  const init = window.Data!.init as ReturnType<typeof vi.fn>;
  await vi.waitFor(() => expect(init).toHaveBeenCalledTimes(1));
  return init.mock.calls[0]![0] as Record<string, unknown> & { onAuthorize: (r: PayboxResponse) => void };
}

const authorize = (data: { onAuthorize: (r: PayboxResponse) => void }, r: unknown) => act(() => { data.onAuthorize(r as PayboxResponse); });

/**
 * Como el script real (medido en el sandbox el 2026-11-21): el Paybox pinta su ventana OCULTA dentro de `#modalPaybox` al terminar de
 * cargar y un clic en `#pay` con la ventana pintada acaba mostrándola (la vista deja de estar «abriéndose»). Con `shows: false` el intercambio
 * con PagoPlux sigue en camino y la ventana no llega a mostrarse. Devuelve los clics y `close`, que la oculta como cuando la persona la
 * cierra sin pagar.
 */
function payboxWindow(container: HTMLElement, { shows = true }: { shows?: boolean } = {}) {
  const box = document.createElement('div');
  box.id = 'paybox_modal';
  const hide = () => { box.style.display = 'none'; box.style.visibility = 'hidden'; };
  hide();
  container.querySelector('#modalPaybox')!.appendChild(box);
  const clicked = vi.fn(() => { if (shows) { box.style.display = ''; box.style.visibility = ''; } });
  container.querySelector('button#pay')!.addEventListener('click', clicked);
  return { clicked, close: () => act(() => { hide(); }) };
}

describe('CheckoutView', () => {
  beforeEach(() => {
    vi.restoreAllMocks();
    vi.mocked(loadPaybox).mockReset().mockResolvedValue(undefined);
    window.Data = fakeData();
    window.history.replaceState(null, '', PAGAR_URL);
    window.sessionStorage.clear();
    window.localStorage.clear();
  });
  afterEach(() => { delete window.Data; vi.unstubAllGlobals(); window.history.replaceState(null, '', '/'); });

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
    expect(screen.queryByRole('button', { name: PAY })).toBeNull();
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
    expect(screen.queryByRole('button', { name: PAY })).toBeNull();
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
    await userEvent.click(screen.getByRole('button', { name: PAY }));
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
    await userEvent.click(screen.getByRole('button', { name: PAY }));
    expect(await screen.findByRole('alert')).toHaveTextContent('No se puede iniciar este pago: hay una suscripción o un pago en curso que lo impide.');
    expect(search().has('intent')).toBe(false);
  });

  it('unknownIntentInTheUrlFallsBackToTheForm', async () => {
    // desconocido, inválido o de otra institución: el servidor responde 404 y la página vuelve al formulario sin el parámetro
    window.history.replaceState(null, '', `${PAGAR_URL}&intent=${INTENT_B}`);
    const calls = mockApi();
    renderView({ resumeIntent: INTENT_B });
    expect(await screen.findByRole('button', { name: PAY })).toBeEnabled();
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
      expect(await screen.findByRole('button', { name: PAY })).toBeEnabled();
      expect(screen.getByText(/Tu pedido anterior no se completó/)).toBeInTheDocument();
      expect(calls).toHaveLength(1);
      r.unmount();
    }
  });

  it('renders the billing form prefilled and the hidden Paybox anchors', async () => {
    mockApi();
    const { container } = renderView();
    expect(screen.getByLabelText(/^Identificación/)).toHaveValue('1710034065');
    expect(screen.getByLabelText(/Nombre completo/)).toHaveValue('Ana Pérez');
    expect(screen.getByLabelText(/Correo electrónico/)).toHaveValue('ana@x.test');
    // con la interfaz en español no hace falta avisar de que la ventana de PagoPlux solo está en español
    expect(screen.queryByText('La ventana de pago de PagoPlux solo está disponible en español.')).toBeNull();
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
    const { clicked } = payboxWindow(container);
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
    expect(screen.queryByRole('button', { name: 'Abrir la ventana de pago' })).toBeNull();
    // ya con la ventana pintada el botón vuelve a estar disponible (para reabrirla si se cierra)
    await vi.waitFor(() => expect(screen.getByRole('button', { name: PAY })).toBeEnabled());
    await expectNoA11yViolations(container);
  });

  it('the pay button stays busy while the Paybox window is opening, so another click does not press #pay again', async () => {
    mockApi();
    const { container } = renderView({ openTimeoutMs: 300 });
    const { clicked } = payboxWindow(container, { shows: false });
    await startPaybox();
    await vi.waitFor(() => expect(clicked).toHaveBeenCalledTimes(1));
    // el Paybox aún no pinta su ventana: el botón sigue ocupado y ni un clic ni un Enter vuelven a pulsar #pay
    expect(screen.getByRole('button', { name: PAY })).toBeDisabled();
    fireEvent.submit(screen.getByRole('form', { name: 'Finalizar compra' }));
    await act(() => new Promise((r) => setTimeout(r, 50)));
    expect(clicked).toHaveBeenCalledTimes(1);
    expect(window.Data!.init).toHaveBeenCalledTimes(1);
    // agotada la espera: el botón manual, ya disponible
    expect(await screen.findByRole('button', { name: 'Abrir la ventana de pago' })).toBeEnabled();
    expect(clicked).toHaveBeenCalledTimes(1);
  });

  it('offers opening the Paybox by hand when its window does not show up', async () => {
    mockApi();
    const { container } = renderView({ openTimeoutMs: 60 });
    const { clicked } = payboxWindow(container, { shows: false });
    await startPaybox();
    // la ventana pintada sigue oculta (el Paybox no la muestra): pasado el tiempo, el mismo botón pasa a «Abrir la ventana de pago»
    const pay = await screen.findByRole('button', { name: 'Abrir la ventana de pago' });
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
    renderView({ purpose: 'MEMBERSHIP', purposeRef: 'sub-1', signedIn: false, scope: null, profiles: null, prefill: undefined, returnTo: '/unirse/retorno?sub=0b6f4d1e-2c3a-4b5d-8e9f-a1b2c3d4e5f6' });
    await userEvent.type(screen.getByLabelText(/^Identificación/), '1710034065');
    await userEvent.type(screen.getByLabelText(/Nombre completo/), 'Ana Pérez');
    await userEvent.type(screen.getByLabelText(/Correo electrónico/), 'ana@x.test');
    // sin sesión no hay perfiles ni casilla de guardar: los datos solo se usan para este pago
    expect(screen.queryByRole('checkbox')).toBeNull();
    expect(screen.getByText('Solo se usan para este pago.')).toBeInTheDocument();
    await startPaybox();
    expect(calls[0]!.url).toBe('/bff/public/pagoplux/intents');
    expect(calls[0]!.body).toMatchObject({ purpose: 'MEMBERSHIP', ref: 'sub-1' });
    expect(screen.getByRole('link', { name: 'Volver' })).toHaveAttribute('href', '/unirse/retorno?sub=0b6f4d1e-2c3a-4b5d-8e9f-a1b2c3d4e5f6');
  });

  it('a signed-in membership renewal uses the tenant endpoint', async () => {
    const calls = mockApi();
    renderView({ purpose: 'MEMBERSHIP', purposeRef: 'sub-1', signedIn: true, scope: 'PERSONAL', returnTo: '/profile/membership' });
    await startPaybox();
    expect(calls[0]!.url).toBe('/bff/tenant/pagoplux/intents');
  });

  it('claimsAfterSucceededAuthorize', async () => {
    const calls = mockApi({ statuses: ['PAID'] });
    renderView();
    const data = await startPaybox();
    await authorize(data, payboxSucceeded('tx-123'));
    await vi.waitFor(() => expect(calls.some((c) => c.url === '/bff/public/pagoplux/claim')).toBe(true));
    const claim = calls.find((c) => c.url === '/bff/public/pagoplux/claim')!;
    expect(claim).toEqual({ url: '/bff/public/pagoplux/claim', method: 'POST', body: { intentId: 'i1', transactionId: 'tx-123' } });
    // un segundo onAuthorize no reclama otra vez
    await authorize(data, payboxSucceeded('tx-999'));
    await screen.findByText('Pago confirmado');
    expect(calls.filter((c) => c.url === '/bff/public/pagoplux/claim')).toHaveLength(1);
  });

  it('pollsUntilPaid', async () => {
    const calls = mockApi({ statuses: ['CLAIMED', 'SETTLING', 'PAID'] });
    renderView();
    const data = await startPaybox();
    await authorize(data, payboxSucceeded('tx-1'));
    expect(await screen.findByText('Pago confirmado')).toBeInTheDocument();
    expect(calls.filter((c) => c.url === '/bff/public/pagoplux/intents/i1')).toHaveLength(3);
    expect(screen.getByRole('link', { name: 'Volver a Plan y pagos' })).toHaveAttribute('href', '/admin/billing');
  });

  it('neverShowsPaidFromCallbackAlone', async () => {
    const calls = mockApi({ claim: () => view('i1', 'CLAIMED'), statuses: ['CLAIMED'] });
    renderView({ pollTimeoutMs: 10_000 });
    const data = await startPaybox();
    await authorize(data, payboxSucceeded('tx-1'));
    expect(await screen.findByText(/Procesando el pago/)).toBeInTheDocument();
    await vi.waitFor(() => expect(calls.filter((c) => c.method === 'GET').length).toBeGreaterThanOrEqual(3));
    expect(screen.queryByText('Pago confirmado')).toBeNull();
    expect(screen.getByText(/Procesando el pago/)).toBeInTheDocument();
  });

  it('keeps polling even if the claim fails (the processor notice can still settle it)', async () => {
    mockApi({ claim: () => problem(409, 'CONFLICT'), statuses: ['REVIEW'] });
    renderView();
    const data = await startPaybox();
    await authorize(data, payboxSucceeded('tx-1', { id_transaction: 'x' }));
    expect(await screen.findByText('Pago en revisión')).toBeInTheDocument();
  });

  it('retries a failed claim inside the poll while the order is still PENDING, then stops claiming', async () => {
    // el primer reclamo cae (red o 429): sin repetirlo, la liquidación dependería del casado automático
    const claims = [() => problem(429, 'RATE_LIMITED'), () => view('i1', 'CLAIMED')];
    let claimed = 0;
    const calls = mockApi({ claim: () => claims[Math.min(claimed++, claims.length - 1)]!(), statuses: ['PENDING', 'CLAIMED', 'PAID'] });
    renderView();
    const data = await startPaybox();
    await authorize(data, payboxSucceeded('tx-7'));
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
    await authorize(data, payboxSucceeded('tx-8'));
    expect(await screen.findByText('Pago en revisión')).toBeInTheDocument();
    expect(calls.filter((c) => c.url === '/bff/public/pagoplux/claim')).toHaveLength(2);
  });

  it('does not claim again once the server no longer reports the order as PENDING', async () => {
    const calls = mockApi({ claim: () => problem(503, 'UNAVAILABLE'), statuses: ['SETTLING', 'PAID'] });
    renderView();
    const data = await startPaybox();
    await authorize(data, payboxSucceeded('tx-9'));
    expect(await screen.findByText('Pago confirmado')).toBeInTheDocument();
    // el primero falló sin estado conocido: se repite una vez en el siguiente tic; tras ver SETTLING ya no
    expect(calls.filter((c) => c.url === '/bff/public/pagoplux/claim')).toHaveLength(2);
  });

  it('showsReviewAndExpired', async () => {
    mockApi({ statuses: ['CLAIMED', 'REVIEW'] });
    const first = renderView();
    let data = await startPaybox();
    await authorize(data, payboxSucceeded('tx-1'));
    expect(await screen.findByText('Pago en revisión')).toBeInTheDocument();
    expect(screen.queryByText('Pago confirmado')).toBeNull();
    first.unmount();

    vi.restoreAllMocks();
    window.Data = fakeData();
    mockApi({ statuses: ['EXPIRED'] });
    renderView();
    data = await startPaybox();
    await authorize(data, payboxSucceeded('tx-2'));
    expect(await screen.findByText('El pedido caducó')).toBeInTheDocument();
    expect(screen.queryByText('Pago confirmado')).toBeNull();
  });

  it('a callback with an odd shape does not claim and shows an error', async () => {
    for (const odd of [{ status: 'succeeded' }, { status: 'succeeded', id_transaccion: '' }, { status: 'succeeded', id_transaccion: '   ' }, { status: 'succeeded', id_transaccion: 42 },
      { status: 'succeeded', id_transaccion: 'x'.repeat(129) }, { status: 'failed', id_transaccion: 'tx-1' }, null, 'succeeded',
      // la forma real (el id dentro de `detail`) con un id inválido, sin id, o de un cobro que no se aprobó
      { status: 'succeeded', detail: {} }, { status: 'succeeded', detail: { id_transaccion: '' } }, { status: 'succeeded', detail: { id_transaccion: 42 } },
      { status: 'succeeded', detail: { id_transaccion: 'x'.repeat(129) } }, { status: 'Failed', detail: { id_transaccion: 'tx-1' } }, { modal: 'modalclose', process: 'success' }]) {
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
      expect(screen.getByRole('button', { name: PAY })).toBeEnabled();
      expect(screen.getByLabelText(/Teléfono/)).toHaveValue('0991234567');
      r.unmount();
    }
  });

  it('stops waiting after the timeout without claiming success', async () => {
    mockApi({ statuses: ['CLAIMED'] });
    renderView({ pollTimeoutMs: 60 });
    const data = await startPaybox();
    await authorize(data, payboxSucceeded('tx-1'));
    expect(await screen.findByText(/Aún no recibimos la confirmación de PagoPlux/)).toBeInTheDocument();
    expect(screen.queryByText('Pago confirmado')).toBeNull();
  });

  it('invalidIdentificationBlocksSubmit', async () => {
    const calls = mockApi();
    renderView({ prefill: { ...PREFILL, identification: '1710034066' } });
    await fillRest();
    await userEvent.click(screen.getByRole('button', { name: PAY }));
    expect(await screen.findByText('La cédula o el RUC no es válido.')).toBeInTheDocument();
    expect(screen.getByLabelText(/^Identificación/)).toHaveAttribute('aria-invalid', 'true');
    expect(calls).toHaveLength(0);
    expect(loadPaybox).not.toHaveBeenCalled();
  });

  it('requires every field and a valid email before calling the backend', async () => {
    const calls = mockApi();
    renderView({ prefill: {} });
    await userEvent.click(screen.getByRole('button', { name: PAY }));
    expect(await screen.findAllByText('Este campo es obligatorio.')).toHaveLength(5);
    await userEvent.type(screen.getByLabelText(/Correo electrónico/), 'no-es-correo');
    await userEvent.click(screen.getByRole('button', { name: PAY }));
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
    await userEvent.click(screen.getByRole('button', { name: PAY }));
    expect(await screen.findByRole('alert')).toHaveTextContent(message);
    expect(loadPaybox).not.toHaveBeenCalled();
    expect(window.Data!.init).not.toHaveBeenCalled();
    // el formulario sigue disponible para reintentar
    expect(screen.getByRole('button', { name: PAY })).toBeEnabled();
  });

  it('a script that fails to load shows an error and lets the user retry', async () => {
    mockApi();
    vi.mocked(loadPaybox).mockRejectedValueOnce(new PayboxLoadError('script'));
    renderView();
    await fillRest();
    await userEvent.click(screen.getByRole('button', { name: PAY }));
    expect(await screen.findByRole('alert')).toHaveTextContent('No se pudo cargar la ventana de pago de PagoPlux.');
    await userEvent.click(screen.getByRole('button', { name: PAY }));
    await vi.waitFor(() => expect(window.Data!.init).toHaveBeenCalledTimes(1));
  });

  it('never stores billing data in web storage', async () => {
    mockApi({ statuses: ['PAID'] });
    const setItem = vi.spyOn(Storage.prototype, 'setItem');
    renderView();
    const data = await startPaybox();
    // nada antes del onAuthorize: los datos del pagador solo viven en memoria
    expect(setItem).not.toHaveBeenCalled();
    await authorize(data, payboxSucceeded('tx-1'));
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
    await authorize(data, payboxSucceeded('tx-5'));
    expect(await screen.findByText('Estamos verificando tu pago')).toBeInTheDocument();
    expect(screen.getByText(/No vuelvas a pagar/)).toHaveTextContent(/soporte/);
    expect(calls.filter((c) => c.url === '/bff/public/pagoplux/claim')).toHaveLength(2);
    expect(screen.queryByText('El pedido caducó')).toBeNull();
    expect(screen.queryByText(/inícialo de nuevo/)).toBeNull();
    expect(screen.queryByText('Pago confirmado')).toBeNull();
    expect(screen.queryByRole('button', { name: PAY })).toBeNull();
    // el reclamo nunca se aceptó: el id_transaccion sigue en la pestaña y recargar vuelve a reclamarlo (el servidor admite reclamar un caducado)
    expect(window.sessionStorage.getItem('pagoplux:claim:i1')).toBe('tx-5');
  });

  it('focusMovesToTheResultWhenTheFormUnmounts', async () => {
    mockApi({ statuses: ['CLAIMED', 'CLAIMED', 'CLAIMED', 'CLAIMED', 'CLAIMED', 'PAID'] });
    renderView({ pollMs: 40, pollTimeoutMs: 2_000 });
    const data = await startPaybox();
    // con el pedido listo el formulario sigue en pantalla: el botón que se pulsó conserva el foco
    expect(screen.getByRole('button', { name: PAY })).toHaveFocus();
    // al pasar a procesar el formulario se desmonta: el foco pasa al resultado, no se pierde en <body>
    await authorize(data, payboxSucceeded('tx-1'));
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
    await authorize(data, payboxSucceeded('tx-1'));
    await screen.findByText(/Procesando el pago/);
    expect(unloadBlocked()).toBe(true);    // reclamado y sin resultado final
    await screen.findByText(/Aún no recibimos la confirmación de PagoPlux/);
    // The listener is removed by a passive effect that can run a moment after the text appears (slow CI runners), so wait for it.
    await vi.waitFor(() => expect(unloadBlocked()).toBe(false));   // se dejó de esperar
    first.unmount();

    vi.restoreAllMocks();
    window.Data = fakeData();
    mockApi({ statuses: ['CLAIMED', 'PAID'] });
    const second = renderView();
    await authorize(await startPaybox(), payboxSucceeded('tx-2'));
    await screen.findByText('Pago confirmado');
    await vi.waitFor(() => expect(unloadBlocked()).toBe(false));   // resultado final (same passive-effect timing as above)
    second.unmount();
    expect(unloadBlocked()).toBe(false);   // y el oyente no sobrevive al desmontaje
  });

  it('a resumed intent of another purpose is treated like an unknown one', async () => {
    // un enlace /pagar?purpose=PLAN&…&intent=<pedido PAGADO de un PACK> no puede mostrar «Pago confirmado» de algo que no se compró
    window.history.replaceState(null, '', `${PAGAR_URL}&intent=${INTENT_A}`);
    const calls = mockApi({ others: { [INTENT_A]: ['PAID'] }, othersPurpose: 'PACK' });
    renderView({ resumeIntent: INTENT_A });
    expect(await screen.findByRole('button', { name: PAY })).toBeEnabled();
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
    expect(await screen.findByRole('button', { name: PAY })).toBeEnabled();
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
      await userEvent.click(screen.getByRole('button', { name: PAY }));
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
    expect(screen.queryByRole('button', { name: PAY })).toBeNull();
    await userEvent.click(screen.getByRole('button', { name: 'Empezar de nuevo' }));
    expect(await screen.findByRole('button', { name: PAY })).toBeEnabled();
    expect(search().has('intent')).toBe(false);
    expect(search().get('purpose')).toBe('PLAN');
    expect(screen.queryByRole('alert')).toBeNull();
    // el foco no se pierde con el botón que desaparece: va al primer campo del formulario
    expect(screen.getByLabelText(/Tipo de identificación/)).toHaveFocus();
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
    await userEvent.click(screen.getByRole('button', { name: PAY }));
    expect(await screen.findByText(/Aún no recibimos la confirmación de PagoPlux/)).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Empezar de nuevo' })).toBeNull();
    expect(screen.queryByRole('button', { name: PAY })).toBeNull();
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
      await userEvent.click(screen.getByRole('button', { name: PAY }));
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
    await userEvent.click(screen.getByRole('button', { name: PAY }));
    const alerts = await screen.findAllByRole('alert');
    expect(alerts).toHaveLength(2);
    for (const alert of alerts) expect(alert).toHaveTextContent('La cédula o el RUC no es válido.');
    expect(screen.getByLabelText(/^Identificación/)).toHaveAttribute('aria-invalid', 'true');
    expect(screen.getByLabelText(/^Identificación/)).toHaveFocus();
  });

  it('a timeout after paying in this page never offers starting again', async () => {
    mockApi({ statuses: ['CLAIMED'] });
    renderView({ pollTimeoutMs: 60 });
    await authorize(await startPaybox(), payboxSucceeded('tx-1'));
    expect(await screen.findByText(/Aún no recibimos la confirmación de PagoPlux/)).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Empezar de nuevo' })).toBeNull();
  });

  it('the transaction id is stored before the claim is sent and cleared once the claim is accepted', async () => {
    let storedAtClaim: string | null = 'unset';
    mockApi({ claim: () => { storedAtClaim = window.sessionStorage.getItem('pagoplux:claim:i1'); return view('i1', 'CLAIMED'); }, statuses: ['CLAIMED'] });
    renderView({ pollTimeoutMs: 10_000 });
    await authorize(await startPaybox(), payboxSucceeded('tx-3'));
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
      await authorize(await startPaybox(), payboxSucceeded('tx-4'));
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
    expect(await screen.findByRole('button', { name: PAY })).toBeEnabled();
    expect(screen.getByText(/Tu pedido anterior no se completó/)).toBeInTheDocument();
    expect(calls.some((c) => c.url.includes('claim'))).toBe(false);
  });

  it('a blocked sessionStorage does not break paying nor resuming', async () => {
    vi.spyOn(window, 'sessionStorage', 'get').mockImplementation(() => { throw new DOMException('blocked', 'SecurityError'); });
    mockApi({ statuses: ['CLAIMED', 'PAID'] });
    const first = renderView();
    await authorize(await startPaybox(), payboxSucceeded('tx-6'));
    expect(await screen.findByText('Pago confirmado')).toBeInTheDocument();
    first.unmount();

    window.history.replaceState(null, '', `${PAGAR_URL}&intent=${INTENT_A}`);
    mockApi({ others: { [INTENT_A]: ['PENDING'] } });
    renderView({ resumeIntent: INTENT_A });
    expect(await screen.findByRole('button', { name: PAY })).toBeEnabled();
    expect(screen.getByText(/Tu pedido anterior no se completó/)).toBeInTheDocument();
  });

  it('sanitizes the return link again on the client', () => {
    mockApi();
    renderView({ returnTo: '//evil.example' });
    expect(screen.getByRole('link', { name: 'Volver' })).toHaveAttribute('href', '/');
  });
  describe('checkout único', () => {
    const CREATED_PROFILE: ReadableProfile = {
      id: 'p9', label: null, isDefault: true, readable: true, updatedAt: '2026-11-21T10:00:00Z',
      data: { idType: 'CEDULA', identification: '1710034065', name: 'Ana Pérez', address: 'Av. Amazonas N34', phone: '0991234567', email: 'ana@x.test' },
    };
    const TYPED_PAYER = { identification: '1710034065', name: 'Ana Pérez', phone: '0991234567', address: 'Av. Amazonas N34', email: 'ana@x.test' };
    const writes = (calls: Call[]) => calls.filter((c) => c.method !== 'GET');
    const intentsPosted = (calls: Call[]) => calls.filter((c) => c.method === 'POST' && c.url.endsWith('/pagoplux/intents'));
    const relist = (profile: BillingProfile) => ({ 'GET /bff/tenant/billing-profiles*': () => Response.json(withSaved(profile)) });

    it('firstPurchaseShowsSummaryMethodsAndForm', async () => {
      mockApi();
      const { container } = renderView({ purpose: 'PACK', purposeRef: 'AI_1000', summary: PACK_SUMMARY, methods: [PAGOPLUX, PAYPAL] });
      const summary = screen.getByRole('region', { name: 'Resumen' });
      expect(within(summary).getByText('Paquete de IA')).toBeInTheDocument();
      expect(within(summary).getByText('1000 consultas de IA')).toBeInTheDocument();
      expect(within(summary).getByText('Pago único')).toBeInTheDocument();
      expect(within(summary).getByText(/^7,00\sUS\$$/)).toBeInTheDocument();
      expect(within(summary).getByText('IVA incluido')).toBeInTheDocument();
      // los dos medios como radios, PagoPlux por delante y elegido
      expect(screen.getAllByRole('radio')).toHaveLength(2);
      expect(screen.getByRole('radio', { name: /PagoPlux/ })).toBeChecked();
      expect(screen.getByRole('radio', { name: /PayPal/ })).not.toBeChecked();
      // formulario prellenado y la casilla de guardar SIN marcar, con el texto del consentimiento
      expect(screen.getByLabelText(/^Identificación/)).toHaveValue('1710034065');
      expect(screen.getByRole('checkbox', { name: 'Guardar estos datos para futuras compras' })).not.toBeChecked();
      expect(screen.getByText(/Los verán quienes administran los cobros de Unidad Educativa Demo/)).toBeInTheDocument();
      expect(screen.getByRole('button', { name: /^Pagar 7,00\sUS\$ con PagoPlux$/ })).toBeEnabled();
      await expectNoA11yViolations(container);
    });

    it('savedProfilePaysWithOneClickAndNoTyping', async () => {
      const calls = mockApi();
      const { container } = renderView({ profiles: withSaved(SAVED) });
      const { clicked } = payboxWindow(container);
      // la tarjeta del predeterminado, con la identificación enmascarada: ningún campo que teclear
      expect(screen.queryByRole('textbox')).toBeNull();
      expect(screen.getByText('Unidad Educativa Demo')).toBeInTheDocument();
      expect(screen.getByText(/^RUC •+1001$/)).toBeInTheDocument();
      await expectNoA11yViolations(container);
      await userEvent.click(screen.getByRole('button', { name: PAY }));
      await vi.waitFor(() => expect(window.Data!.init).toHaveBeenCalledTimes(1));
      expect(writes(calls)).toEqual([{ url: '/bff/tenant/pagoplux/intents', method: 'POST', body: { purpose: 'PLAN', ref: 'BASIC:MONTHLY', payer: SAVED_PAYER } }]);
      await vi.waitFor(() => expect(clicked).toHaveBeenCalled());
    });

    it('savingProfileSendsConsentThenCreatesIntent', async () => {
      const calls = mockApi({ extra: { 'POST /bff/tenant/billing-profiles': () => Response.json(CREATED_PROFILE), ...relist(CREATED_PROFILE) } });
      const { container } = renderView();
      const { clicked, close } = payboxWindow(container);
      await fillRest();
      await userEvent.click(screen.getByRole('checkbox', { name: 'Guardar estos datos para futuras compras' }));
      await userEvent.click(screen.getByRole('button', { name: PAY }));
      await vi.waitFor(() => expect(window.Data!.init).toHaveBeenCalledTimes(1));
      const posts = calls.filter((c) => c.method === 'POST');
      expect(posts.map((c) => c.url)).toEqual(['/bff/tenant/billing-profiles', '/bff/tenant/pagoplux/intents']);
      expect(posts[0]!.body).toEqual({ scope: 'INSTITUTION', consent: true, idType: 'CEDULA', ...TYPED_PAYER });
      expect((posts[1]!.body as { payer: unknown }).payer).toEqual(TYPED_PAYER);
      // ya guardado: se muestra como tarjeta y otro clic (ventana cerrada) no lo vuelve a crear
      expect(await screen.findByRole('button', { name: 'Editar' })).toBeInTheDocument();
      await vi.waitFor(() => expect(screen.getByRole('button', { name: PAY })).toBeEnabled());
      close();
      await userEvent.click(screen.getByRole('button', { name: PAY }));
      await vi.waitFor(() => expect(clicked).toHaveBeenCalledTimes(2));
      expect(calls.filter((c) => c.method === 'POST' && c.url === '/bff/tenant/billing-profiles')).toHaveLength(1);
      expect(intentsPosted(calls)).toHaveLength(1);
    });

    it('after saving, the payer is the one the server saved, so reopening reuses the same order', async () => {
      // el servidor normaliza la identificación (quita guiones y espacios): el primer pedido ya lleva lo guardado, igual que los siguientes
      const calls = mockApi({ extra: { 'POST /bff/tenant/billing-profiles': () => Response.json(CREATED_PROFILE), ...relist(CREATED_PROFILE) } });
      const { container } = renderView({ prefill: { ...PREFILL, identification: '17-1003406 5' } });
      const { clicked, close } = payboxWindow(container);
      await fillRest();
      await userEvent.click(screen.getByRole('checkbox', { name: 'Guardar estos datos para futuras compras' }));
      await userEvent.click(screen.getByRole('button', { name: PAY }));
      await vi.waitFor(() => expect(window.Data!.init).toHaveBeenCalledTimes(1));
      expect((calls.find((c) => c.method === 'POST' && c.url === '/bff/tenant/billing-profiles')!.body as { identification: string }).identification).toBe('17-1003406 5');
      expect((intentsPosted(calls)[0]!.body as { payer: unknown }).payer).toEqual(TYPED_PAYER);
      await screen.findByRole('button', { name: 'Editar' });
      await vi.waitFor(() => expect(screen.getByRole('button', { name: PAY })).toBeEnabled());
      close();
      await userEvent.click(screen.getByRole('button', { name: PAY }));
      await vi.waitFor(() => expect(clicked).toHaveBeenCalledTimes(2));
      expect(intentsPosted(calls)).toHaveLength(1);
      expect(window.Data!.reload).not.toHaveBeenCalled();
    });

    it('a failed save is not retried on later clicks: they pay with the typed data, just this once', async () => {
      const calls = mockApi({ extra: { 'POST /bff/tenant/billing-profiles': () => problem(500, 'INTERNAL') } });
      const first = renderView();
      const painted = payboxWindow(first.container);
      await fillRest();
      await userEvent.click(screen.getByRole('checkbox', { name: 'Guardar estos datos para futuras compras' }));
      await userEvent.click(screen.getByRole('button', { name: PAY }));
      await vi.waitFor(() => expect(window.Data!.init).toHaveBeenCalledTimes(1));
      // la casilla desaparece: en este checkout ya no se vuelve a intentar guardar
      expect(screen.queryByRole('checkbox')).toBeNull();
      await vi.waitFor(() => expect(screen.getByRole('button', { name: PAY })).toBeEnabled());
      painted.close();
      await userEvent.click(screen.getByRole('button', { name: PAY }));
      await vi.waitFor(() => expect(painted.clicked).toHaveBeenCalledTimes(2));
      expect(calls.filter((c) => c.url === '/bff/tenant/billing-profiles')).toHaveLength(1);
      expect(intentsPosted(calls)).toHaveLength(1);
      first.unmount();

      // igual al editar un perfil guardado: un PUT que falla no se repite y lo editado se usa solo esta vez
      vi.restoreAllMocks();
      window.Data = fakeData();
      const again = mockApi({ extra: { 'PUT /bff/tenant/billing-profiles/p1': () => problem(500, 'INTERNAL') } });
      const second = renderView({ profiles: withSaved(SAVED) });
      const painted2 = payboxWindow(second.container);
      await userEvent.click(screen.getByRole('button', { name: 'Editar' }));
      await userEvent.clear(screen.getByLabelText(/Teléfono/));
      await userEvent.type(screen.getByLabelText(/Teléfono/), '0987654321');
      await userEvent.click(screen.getByRole('button', { name: PAY }));
      await vi.waitFor(() => expect(window.Data!.init).toHaveBeenCalledTimes(1));
      expect(screen.getByText('No pudimos guardar tus datos de facturación. El pago sigue con los datos de la pantalla.')).toBeInTheDocument();
      expect(screen.queryByText('Los cambios se guardan al pagar.')).toBeNull();
      expect(screen.getByText('Solo se usan para este pago.')).toBeInTheDocument();
      await vi.waitFor(() => expect(screen.getByRole('button', { name: PAY })).toBeEnabled());
      painted2.close();
      await userEvent.click(screen.getByRole('button', { name: PAY }));
      await vi.waitFor(() => expect(painted2.clicked).toHaveBeenCalledTimes(2));
      expect(again.filter((c) => c.method === 'PUT')).toHaveLength(1);
      expect(intentsPosted(again)).toHaveLength(1);
      expect((intentsPosted(again)[0]!.body as { payer: unknown }).payer).toEqual({ ...SAVED_PAYER, phone: '0987654321' });
    });

    it('profiles that can no longer be read are not offered but count toward the limit', async () => {
      const ghost = (id: string): BillingProfile => ({ id, label: null, isDefault: id === 'g0', readable: false, data: null, updatedAt: '2026-11-19T10:00:00Z' });
      mockApi();
      const first = renderView({ profiles: { profiles: [ghost('g0')], canSave: true, max: 5 } });
      // solo hay uno ilegible: el formulario (prellenado) y la casilla de guardar, sin tarjeta ni «Usar datos guardados»
      expect(screen.getByLabelText(/^Identificación/)).toHaveValue('1710034065');
      expect(screen.queryByRole('button', { name: 'Editar' })).toBeNull();
      expect(screen.queryByRole('button', { name: 'Usar datos guardados' })).toBeNull();
      expect(screen.getByRole('checkbox', { name: 'Guardar estos datos para futuras compras' })).not.toBeChecked();
      first.unmount();

      // cinco contando los ilegibles: el servidor rechazaría otro, así que no se ofrece guardar
      renderView({ profiles: { profiles: [ghost('g0'), ghost('g1'), ghost('g2'), ghost('g3'), ghost('g4')], canSave: true, max: 5 } });
      expect(screen.getByLabelText(/^Identificación/)).toBeInTheDocument();
      expect(screen.queryByRole('checkbox')).toBeNull();
      expect(screen.getByText(/Ya guardaste el máximo de datos de facturación/)).toBeInTheDocument();
    });

    it('profileSaveFailureStillPays', async () => {
      const calls = mockApi({ extra: { 'POST /bff/tenant/billing-profiles': () => problem(500, 'INTERNAL') } });
      renderView();
      await fillRest();
      await userEvent.click(screen.getByRole('checkbox', { name: 'Guardar estos datos para futuras compras' }));
      await userEvent.click(screen.getByRole('button', { name: PAY }));
      await vi.waitFor(() => expect(window.Data!.init).toHaveBeenCalledTimes(1));
      expect(screen.getByText('No pudimos guardar tus datos de facturación. El pago sigue con los datos de la pantalla.')).toBeInTheDocument();
      expect(intentsPosted(calls)).toHaveLength(1);
      expect((intentsPosted(calls)[0]!.body as { payer: unknown }).payer).toEqual(TYPED_PAYER);
    });

    it('editedProfileIsUpdatedBeforePaying', async () => {
      const updated = { ...SAVED, data: { ...SAVED.data, phone: '0987654321' } };
      const calls = mockApi({ extra: { 'PUT /bff/tenant/billing-profiles/p1': () => Response.json(updated), ...relist(updated) } });
      const first = renderView({ profiles: withSaved(SAVED) });
      await userEvent.click(screen.getByRole('button', { name: 'Editar' }));
      expect(screen.getByText('Los cambios se guardan al pagar.')).toBeInTheDocument();
      await userEvent.clear(screen.getByLabelText(/Teléfono/));
      await userEvent.type(screen.getByLabelText(/Teléfono/), '0987654321');
      await userEvent.click(screen.getByRole('button', { name: PAY }));
      await vi.waitFor(() => expect(window.Data!.init).toHaveBeenCalledTimes(1));
      expect(writes(calls).map((c) => `${c.method} ${c.url}`)).toEqual(['PUT /bff/tenant/billing-profiles/p1', 'POST /bff/tenant/pagoplux/intents']);
      // la etiqueta se conserva y el predeterminado no se toca (sin isDefault)
      expect(writes(calls)[0]!.body).toEqual({ ...SAVED.data, phone: '0987654321', label: 'Institución' });
      expect((writes(calls)[1]!.body as { payer: unknown }).payer).toEqual({ ...SAVED_PAYER, phone: '0987654321' });
      first.unmount();

      // otra persona borró el perfil con el checkout abierto (404): se paga igual con los datos de la pantalla, solo esta vez
      vi.restoreAllMocks();
      window.Data = fakeData();
      const again = mockApi({ extra: { 'PUT /bff/tenant/billing-profiles/p1': () => problem(404, 'NOT_FOUND') } });
      renderView({ profiles: withSaved(SAVED) });
      await userEvent.click(screen.getByRole('button', { name: 'Editar' }));
      await userEvent.clear(screen.getByLabelText(/Teléfono/));
      await userEvent.type(screen.getByLabelText(/Teléfono/), '0987654321');
      await userEvent.click(screen.getByRole('button', { name: PAY }));
      await vi.waitFor(() => expect(window.Data!.init).toHaveBeenCalledTimes(1));
      expect(screen.getByText('Esos datos guardados ya no existen. Pagamos con los datos de la pantalla solo esta vez.')).toBeInTheDocument();
      expect((intentsPosted(again)[0]!.body as { payer: unknown }).payer).toEqual({ ...SAVED_PAYER, phone: '0987654321' });
      expect(screen.getByLabelText(/Teléfono/)).toHaveValue('0987654321');
    });

    it('invalidSavedProfileOpensInEditWithFieldError', async () => {
      // un perfil guardado que ya no pasa la validación: se abre en edición con el error en su campo, sin llamar al servidor
      const broken = { ...SAVED, data: { ...SAVED.data, idType: 'CEDULA' as const, identification: '1710034066' } };
      const calls = mockApi();
      const first = renderView({ profiles: withSaved(broken) });
      await userEvent.click(screen.getByRole('button', { name: PAY }));
      const id = await screen.findByLabelText(/^Identificación/);
      expect(id).toHaveValue('1710034066');
      expect(id).toHaveAttribute('aria-invalid', 'true');
      await vi.waitFor(() => expect(id).toHaveFocus());
      expect(screen.getByText('La cédula o el RUC no es válido.')).toBeInTheDocument();
      expect(screen.getByText('Revisa estos datos guardados: ya no son válidos para pagar.')).toBeInTheDocument();
      expect(calls).toHaveLength(0);
      first.unmount();

      // el pedido rechaza un dato de un perfil guardado (422 payer.name): el perfil se abre en edición con ese error
      vi.restoreAllMocks();
      window.Data = fakeData();
      mockApi({ create: () => new Response(JSON.stringify({ status: 422, code: 'VALIDATION', detail: 'x', field: 'payer.name' }),
        { status: 422, headers: { 'content-type': 'application/problem+json' } }) });
      renderView({ profiles: withSaved(SAVED) });
      await userEvent.click(screen.getByRole('button', { name: PAY }));
      const name = await screen.findByLabelText(/Razón social|Nombre completo/);
      expect(name).toHaveValue('Unidad Educativa Demo');
      expect(name).toHaveAttribute('aria-invalid', 'true');
      await vi.waitFor(() => expect(name).toHaveFocus());
      expect(screen.getAllByText('Revisa tu nombre: no es válido para PagoPlux.')).toHaveLength(2);
    });

    it('doubleClickCreatesOneProfileAndOneIntent', async () => {
      let release!: () => void;
      const gate = new Promise<void>((resolve) => { release = resolve; });
      const calls = mockApi({ extra: { 'POST /bff/tenant/billing-profiles': async () => { await gate; return Response.json(CREATED_PROFILE); }, ...relist(CREATED_PROFILE) } });
      renderView();
      await fillRest();
      await userEvent.click(screen.getByRole('checkbox', { name: 'Guardar estos datos para futuras compras' }));
      await userEvent.dblClick(screen.getByRole('button', { name: PAY }));
      // Enter repetido: el formulario se envía otra vez aunque el botón ya esté ocupado
      const form = screen.getByRole('form', { name: 'Finalizar compra' });
      fireEvent.submit(form);
      fireEvent.submit(form);
      release();
      await vi.waitFor(() => expect(window.Data!.init).toHaveBeenCalledTimes(1));
      await screen.findByRole('button', { name: 'Editar' });
      expect(calls.filter((c) => c.method === 'POST' && c.url === '/bff/tenant/billing-profiles')).toHaveLength(1);
      expect(intentsPosted(calls)).toHaveLength(1);
    });

    it('otherDetailsNeverPreCheckTheSaveBox', async () => {
      const calls = mockApi();
      renderView({ profiles: withSaved(SAVED) });
      await userEvent.click(screen.getByRole('button', { name: 'Cambiar' }));
      // una sola acción: «Añadir otro» y «solo esta vez» eran lo mismo con la casilla sin marcar
      expect(screen.queryByRole('button', { name: /Añadir otro|solo esta vez/ })).toBeNull();
      await userEvent.click(screen.getByRole('button', { name: 'Usar otros datos' }));
      const save = screen.getByRole('checkbox', { name: 'Guardar estos datos para futuras compras' });
      expect(save).not.toBeChecked();
      expect(screen.getByLabelText(/^Identificación/)).toHaveValue('');
      await userEvent.type(screen.getByLabelText(/^Identificación/), '1710034065');
      await userEvent.type(screen.getByLabelText(/Nombre completo/), 'Ana Pérez');
      await userEvent.type(screen.getByLabelText(/Correo electrónico/), 'ana@x.test');
      await fillRest();
      await userEvent.click(screen.getByRole('button', { name: PAY }));
      await vi.waitFor(() => expect(window.Data!.init).toHaveBeenCalledTimes(1));
      // sin marcar la casilla no se guarda nada
      expect(calls.some((c) => c.url.includes('billing-profiles'))).toBe(false);
      expect((intentsPosted(calls)[0]!.body as { payer: unknown }).payer).toEqual(TYPED_PAYER);
    });

    it('at the profile limit there is no save box, only a note', async () => {
      mockApi();
      const five = Array.from({ length: 5 }, (_, i) => ({ ...SAVED, id: `p${i}`, isDefault: i === 0 }));
      renderView({ profiles: { profiles: five, canSave: true, max: 5 } });
      await userEvent.click(screen.getByRole('button', { name: 'Cambiar' }));
      await userEvent.click(screen.getByRole('button', { name: 'Usar otros datos' }));
      expect(screen.queryByRole('checkbox')).toBeNull();
      // la nota dice dónde se gestionan: en Plan y pagos (institución) o en Mi membresía (personales)
      expect(screen.getByText('Ya guardaste el máximo de datos de facturación. Puedes editarlos o borrarlos en Plan y pagos.')).toBeInTheDocument();
    });

    it('at the personal profile limit the note points to Mi membresía', async () => {
      mockApi();
      const five = Array.from({ length: 5 }, (_, i) => ({ ...SAVED, id: `p${i}`, isDefault: i === 0 }));
      renderView({ purpose: 'MEMBERSHIP', purposeRef: 'sub-1', scope: 'PERSONAL', returnTo: '/profile/membership', profiles: { profiles: five, canSave: true, max: 5 },
        summary: { title: 'Club', lines: [], amountCents: 1500, taxIncluded: false, recurrence: 'MEMBERSHIP' } });
      await userEvent.click(screen.getByRole('button', { name: 'Cambiar' }));
      await userEvent.click(screen.getByRole('button', { name: 'Usar otros datos' }));
      expect(screen.getByText('Ya guardaste el máximo de datos de facturación. Puedes editarlos o borrarlos en Mi membresía.')).toBeInTheDocument();
    });

    it('anEditedProfileCanBeUsedJustOnceWithoutSavingIt', async () => {
      const calls = mockApi();
      renderView({ profiles: withSaved(SAVED) });
      await userEvent.click(screen.getByRole('button', { name: 'Editar' }));
      await userEvent.clear(screen.getByLabelText(/Teléfono/));
      await userEvent.type(screen.getByLabelText(/Teléfono/), '0987654321');
      await userEvent.click(screen.getByRole('button', { name: 'Usar estos datos solo esta vez' }));
      // lo tecleado se conserva y ya no se dice que se guardará
      expect(screen.getByLabelText(/Teléfono/)).toHaveValue('0987654321');
      expect(screen.queryByText('Los cambios se guardan al pagar.')).toBeNull();
      expect(screen.queryByRole('checkbox')).toBeNull();
      await userEvent.click(screen.getByRole('button', { name: PAY }));
      await vi.waitFor(() => expect(window.Data!.init).toHaveBeenCalledTimes(1));
      expect(calls.some((c) => c.url.includes('billing-profiles'))).toBe(false);
      expect((intentsPosted(calls)[0]!.body as { payer: unknown }).payer).toEqual({ ...SAVED_PAYER, phone: '0987654321' });
    });

    it('paypalCallsCheckoutAndNavigates', async () => {
      for (const [purpose, purposeRef, url, body] of [
        ['PACK', 'AI_1000', '/bff/tenant/billing/packs/AI_1000/checkout', {}],
        ['PLAN', 'PRO:ANNUAL', '/bff/tenant/billing/checkout', { planCode: 'PRO', period: 'ANNUAL' }],
      ] as const) {
        vi.restoreAllMocks();
        window.sessionStorage.clear();
        window.localStorage.clear();
        const assign = vi.fn();
        vi.stubGlobal('location', { ...window.location, assign });
        const calls = mockApi({ extra: { [`POST ${url}`]: () => Response.json({ orderId: 'o1', subscriptionId: 's1', approveUrl: 'https://www.paypal.com/approve/1' }) } });
        const r = renderView({ purpose, purposeRef, summary: purpose === 'PACK' ? PACK_SUMMARY : SUMMARY, methods: [PAGOPLUX, PAYPAL] });
        await userEvent.click(screen.getByRole('radio', { name: /PayPal/ }));
        // PayPal pide sus propios datos: sin formulario de facturación
        expect(screen.queryByRole('region', { name: 'Datos de facturación' })).toBeNull();
        expect(screen.queryByLabelText(/^Identificación/)).toBeNull();
        await userEvent.click(screen.getByRole('button', { name: 'Continuar con PayPal' }));
        await vi.waitFor(() => expect(assign).toHaveBeenCalledWith('https://www.paypal.com/approve/1'));
        expect(calls).toEqual([{ url, method: 'POST', body }]);
        expect(JSON.parse(window.sessionStorage.getItem('checkout:last')!)).toEqual({ purpose, ref: purposeRef });
        expect(window.localStorage.getItem('checkout:provider')).toBe('PAYPAL');
        // ocupado mientras el navegador sale hacia PayPal: un segundo clic no repite el checkout
        expect(screen.getByRole('button', { name: 'Continuar con PayPal' })).toBeDisabled();
        r.unmount();
        vi.unstubAllGlobals();
      }
    });

    it('a PayPal checkout that fails shows why and lets the person try again', async () => {
      mockApi({ extra: { 'POST /bff/tenant/billing/packs/AI_1000/checkout': () => problem(429, 'RATE_LIMITED') } });
      renderView({ purpose: 'PACK', purposeRef: 'AI_1000', summary: PACK_SUMMARY, methods: [PAGOPLUX, PAYPAL] });
      await userEvent.click(screen.getByRole('radio', { name: /PayPal/ }));
      await userEvent.click(screen.getByRole('button', { name: 'Continuar con PayPal' }));
      expect(await screen.findByRole('alert')).toHaveTextContent('Demasiados intentos. Espera un momento e inténtalo de nuevo.');
      expect(screen.getByRole('button', { name: 'Continuar con PayPal' })).toBeEnabled();
      expect(window.sessionStorage.getItem('checkout:last')).toBeNull();
    });

    it('a PayPal error is cleared when the method changes or the person tries again', async () => {
      let attempt = 0;
      let release!: () => void;
      const gate = new Promise<void>((resolve) => { release = resolve; });
      mockApi({ extra: { 'POST /bff/tenant/billing/packs/AI_1000/checkout': async () => {
        attempt += 1;
        if (attempt === 2) await gate;
        return problem(429, 'RATE_LIMITED');
      } } });
      renderView({ purpose: 'PACK', purposeRef: 'AI_1000', summary: PACK_SUMMARY, methods: [PAGOPLUX, PAYPAL] });
      const error = 'Demasiados intentos. Espera un momento e inténtalo de nuevo.';
      await userEvent.click(screen.getByRole('radio', { name: /PayPal/ }));
      await userEvent.click(screen.getByRole('button', { name: 'Continuar con PayPal' }));
      expect(await screen.findByText(error)).toBeInTheDocument();
      // otro medio: el aviso ya no habla de lo que hay en pantalla
      await userEvent.click(screen.getByRole('radio', { name: /PagoPlux/ }));
      expect(screen.queryByText(error)).toBeNull();
      await userEvent.click(screen.getByRole('radio', { name: /PayPal/ }));
      expect(screen.queryByText(error)).toBeNull();
      // al volver a intentarlo el aviso anterior se va mientras se espera la respuesta nueva
      await userEvent.click(screen.getByRole('button', { name: 'Continuar con PayPal' }));
      await userEvent.click(screen.getByRole('button', { name: 'Continuar con PayPal' }));
      expect(screen.queryByText(error)).toBeNull();
      release();
      expect(await screen.findByText(error)).toBeInTheDocument();
    });

    it('an approveUrl that is not https does not navigate and shows the error', async () => {
      const assign = vi.fn();
      vi.stubGlobal('location', { ...window.location, assign });
      mockApi({ extra: { 'POST /bff/tenant/billing/packs/AI_1000/checkout': () => Response.json({ orderId: 'o1', subscriptionId: 's1', approveUrl: 'http://www.paypal.com/approve/1' }) } });
      renderView({ purpose: 'PACK', purposeRef: 'AI_1000', summary: PACK_SUMMARY, methods: [PAGOPLUX, PAYPAL] });
      await userEvent.click(screen.getByRole('radio', { name: /PayPal/ }));
      await userEvent.click(screen.getByRole('button', { name: 'Continuar con PayPal' }));
      expect(await screen.findByText('No pudimos iniciar el pago. Inténtalo de nuevo.')).toBeInTheDocument();
      expect(assign).not.toHaveBeenCalled();
      expect(window.sessionStorage.getItem('checkout:last')).toBeNull();
    });

    const MEMBERSHIP_SUMMARY: CheckoutSummary = { title: 'Club', lines: [], amountCents: 1500, taxIncluded: false, recurrence: 'MEMBERSHIP' };

    it('a public membership sign-up with PayPal configured links back to /unirse for whoever has no cédula or RUC', async () => {
      mockApi();
      const anonymous = { purpose: 'MEMBERSHIP' as const, purposeRef: 'sub-1', signedIn: false, scope: null, profiles: null, prefill: undefined,
        returnTo: '/unirse/retorno?sub=3f0c9a52-7d1e-4b6a-9c2f-0e8d7b6a5c4d', summary: MEMBERSHIP_SUMMARY };
      const first = renderView({ ...anonymous, membershipPayPal: true });
      expect(screen.getByText(/No tienes cédula ni RUC/)).toBeInTheDocument();
      // a la página de alta, donde se elige PayPal (no al regreso del pago); navegación completa: la CSP de pago no sale de /pagar
      expect(screen.getByRole('link', { name: 'Vuelve y elige PayPal al unirte.' })).toHaveAttribute('href', '/unirse');
      expect(screen.queryByRole('button', { name: 'Paga con PayPal' })).toBeNull();
      await expectNoA11yViolations(first.container);
      first.unmount();

      // sin PayPal configurado, nada
      renderView(anonymous);
      expect(screen.queryByText(/No tienes cédula ni RUC/)).toBeNull();
    });

    it('a signed-in membership checkout never shows the PayPal hint (its method is already fixed)', () => {
      mockApi();
      renderView({ purpose: 'MEMBERSHIP', purposeRef: 'sub-1', scope: 'PERSONAL', returnTo: '/profile/membership', summary: MEMBERSHIP_SUMMARY, membershipPayPal: true });
      expect(screen.getByLabelText(/^Identificación/)).toBeInTheDocument();
      expect(screen.queryByText(/No tienes cédula ni RUC/)).toBeNull();
      expect(screen.queryByRole('link', { name: 'Vuelve y elige PayPal al unirte.' })).toBeNull();
    });

    it('planChangeWithPayPalExplainsTheCredit', async () => {
      mockApi({ extra: { 'GET /bff/tenant/billing/checkout/preview*': () => Response.json({ upgrade: true, creditCents: 1250, firstChargeAt: '2026-12-21T12:00:00Z' }) } });
      renderView({ methods: [PAGOPLUX, PAYPAL], currentPlanSource: 'PAYPAL' });
      expect(screen.queryByText(/se descuenta en días/)).toBeNull();
      await userEvent.click(screen.getByRole('radio', { name: /PayPal/ }));
      expect(await screen.findByText(/Lo que queda de tu plan actual \(12,50\sUS\$\) se descuenta en días: el primer cobro será el 21 dic 2026\./)).toBeInTheDocument();
      // con PayPal un plan es una suscripción que se renueva
      expect(screen.getByText('Suscripción mensual, se renueva hasta que la canceles')).toBeInTheDocument();
    });

    it('unavailableMethodIsDisabledWithReason', async () => {
      mockApi();
      const { container } = renderView({ methods: [PAGOPLUX, { provider: 'PAYPAL', available: false, reason: 'PAGOPLUX_PREPAID', periodEnd: '2026-12-03T12:00:00Z' }] });
      const paypal = screen.getByRole('radio', { name: /PayPal/ });
      expect(paypal).toBeDisabled();
      expect(screen.getByRole('radio', { name: /PagoPlux/ })).toBeChecked();
      // el motivo es la descripción accesible del radio y está FUERA de la tarjeta deshabilitada (que se atenúa): se lee con todo el contraste
      const reason = screen.getByText('PayPal: No disponible: tu plan prepago sigue vigente hasta el 3 dic 2026.');
      expect(paypal).toHaveAccessibleDescription('PayPal: No disponible: tu plan prepago sigue vigente hasta el 3 dic 2026.');
      expect(reason.closest('label')).toBeNull();
      expect(paypal.closest('label')).toHaveClass('opacity-50');
      expect(reason.closest('.opacity-50')).toBeNull();
      // sin PayPal disponible no se le ofrece a quien no tiene cédula ni RUC
      expect(screen.queryByText(/No tienes cédula ni RUC/)).toBeNull();
      await expectNoA11yViolations(container);
    });

    it('noMethodAvailableShowsReasonAndBack', async () => {
      const calls = mockApi();
      renderView({ methods: [{ ...PAGOPLUX, available: false, reason: 'PAYPAL_ACTIVE' }, { ...PAYPAL, available: false, reason: 'SCHEDULED_CHANGE' }] });
      expect(screen.getByText('Ahora no puedes pagar esta compra')).toBeInTheDocument();
      expect(screen.getByText(/cancela antes tu suscripción de PayPal/)).toBeInTheDocument();
      expect(screen.getByText(/ya tienes un cambio programado/)).toBeInTheDocument();
      expect(screen.getByText('Plan Básico')).toBeInTheDocument();
      expect(screen.queryByRole('radio')).toBeNull();
      expect(screen.queryByRole('textbox')).toBeNull();
      expect(screen.queryByRole('button', { name: PAY })).toBeNull();
      expect(screen.queryByRole('button', { name: 'Continuar con PayPal' })).toBeNull();
      expect(screen.getByRole('link', { name: 'Volver' })).toHaveAttribute('href', '/admin/billing');
      expect(calls).toHaveLength(0);
    });

    it('lastProviderIsPreselectedWhenAvailable', async () => {
      mockApi();
      window.localStorage.setItem('checkout:provider', 'PAYPAL');
      const first = renderView({ methods: [PAGOPLUX, PAYPAL] });
      await vi.waitFor(() => expect(screen.getByRole('radio', { name: /PayPal/ })).toBeChecked());
      expect(screen.getByRole('button', { name: 'Continuar con PayPal' })).toBeInTheDocument();
      first.unmount();
      // el último usado no está disponible para esta compra: el primero disponible
      renderView({ methods: [PAGOPLUX, { ...PAYPAL, available: false, reason: 'SCHEDULED_CHANGE' }] });
      expect(screen.getByRole('radio', { name: /PagoPlux/ })).toBeChecked();
      expect(screen.getByRole('button', { name: PAY })).toBeInTheDocument();
    });

    it('blockedStorageFallsBackToDefault', async () => {
      vi.spyOn(Storage.prototype, 'getItem').mockImplementation(() => { throw new DOMException('blocked', 'SecurityError'); });
      vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => { throw new DOMException('blocked', 'SecurityError'); });
      const calls = mockApi();
      renderView({ methods: [PAGOPLUX, PAYPAL] });
      expect(screen.getByRole('radio', { name: /PagoPlux/ })).toBeChecked();
      // y se paga normalmente: recordar el medio falla en silencio
      await startPaybox();
      expect(intentsPosted(calls)).toHaveLength(1);
    });

    it('closedPayboxKeepsDataAndRetries', async () => {
      const calls = mockApi();
      const { container } = renderView();
      const { clicked, close } = payboxWindow(container);
      const data = await startPaybox();
      await vi.waitFor(() => expect(clicked).toHaveBeenCalled());
      await authorize(data, { status: 'failed' });
      // la persona cierra la ventana para volver a intentarlo (abierta, tapa la página y no puede pulsar «Pagar»)
      close();
      expect(await screen.findByText('PagoPlux no confirmó el pago. Puedes intentarlo de nuevo.')).toBeInTheDocument();
      expect(screen.getByLabelText(/Teléfono/)).toHaveValue('0991234567');
      expect(screen.getByLabelText(/Dirección/)).toHaveValue('Av. Amazonas N34');
      const pay = screen.getByRole('button', { name: PAY });
      expect(pay).toBeEnabled();
      const before = clicked.mock.calls.length;
      await userEvent.click(pay);
      // mismo pagador: reabre el mismo pedido, sin crear otro
      await vi.waitFor(() => expect(clicked.mock.calls.length).toBeGreaterThan(before));
      expect(intentsPosted(calls)).toHaveLength(1);
    });

    it('expiredOffersStartAgain', async () => {
      mockApi({ statuses: ['EXPIRED'] });
      renderView();
      await authorize(await startPaybox(), payboxSucceeded('tx-2'));
      expect(await screen.findByText('El pedido caducó')).toBeInTheDocument();
      await userEvent.click(screen.getByRole('button', { name: 'Empezar de nuevo' }));
      expect(await screen.findByRole('button', { name: PAY })).toBeEnabled();
      expect(screen.getByLabelText(/Tipo de identificación/)).toHaveFocus();
      expect(search().has('intent')).toBe(false);
    });

    it('paidLinksBackAndToHistory', async () => {
      mockApi({ statuses: ['PAID'] });
      const first = renderView({ purpose: 'PACK', purposeRef: 'AI_1000', summary: PACK_SUMMARY });
      await authorize(await startPaybox(), payboxSucceeded('tx-1'));
      expect(await screen.findByText('Pago confirmado')).toBeInTheDocument();
      expect(screen.getByText('PagoPlux confirmó el pago de Paquete de IA.')).toBeInTheDocument();
      expect(screen.getByRole('link', { name: 'Volver a Plan y pagos' })).toHaveAttribute('href', '/admin/billing');
      expect(screen.getByRole('link', { name: 'Ver historial de pagos' })).toHaveAttribute('href', '/admin/billing#billing-payments-title');
      expect(screen.queryByRole('link', { name: 'Volver' })).toBeNull();
      await expectNoA11yViolations(first.container);
      first.unmount();

      // la membresía vuelve a su pantalla y no tiene historial de cobros de la institución
      vi.restoreAllMocks();
      window.Data = fakeData();
      mockApi({ statuses: ['PAID'] });
      renderView({ purpose: 'MEMBERSHIP', purposeRef: 'sub-1', scope: 'PERSONAL', returnTo: '/profile/membership',
        summary: { title: 'Club', lines: [], amountCents: 1500, taxIncluded: false, recurrence: 'MEMBERSHIP' } });
      expect(screen.queryByRole('radio')).toBeNull();
      await authorize(await startPaybox(), payboxSucceeded('tx-2'));
      expect(await screen.findByRole('link', { name: 'Continuar' })).toHaveAttribute('href', '/profile/membership');
      expect(screen.queryByRole('link', { name: 'Ver historial de pagos' })).toBeNull();
    });

    it('foreignPayerHintSelectsPayPal', async () => {
      mockApi();
      renderView({ methods: [PAGOPLUX, PAYPAL] });
      expect(screen.getByText(/No tienes cédula ni RUC/)).toBeInTheDocument();
      await userEvent.click(screen.getByRole('button', { name: 'Paga con PayPal' }));
      expect(screen.getByRole('radio', { name: /PayPal/ })).toBeChecked();
      await vi.waitFor(() => expect(screen.getByRole('button', { name: 'Continuar con PayPal' })).toHaveFocus());
    });

    it('the Spanish-only line appears under the button only with PagoPlux and another interface language', async () => {
      mockApi();
      renderView({ locale: 'en', methods: [PAGOPLUX, PAYPAL] });
      expect(screen.getByText('La ventana de pago de PagoPlux solo está disponible en español.')).toBeInTheDocument();
      await userEvent.click(screen.getByRole('radio', { name: /PayPal/ }));
      expect(screen.queryByText('La ventana de pago de PagoPlux solo está disponible en español.')).toBeNull();
    });
  });
});
