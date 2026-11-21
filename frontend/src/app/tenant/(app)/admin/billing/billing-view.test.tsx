import { expectNoA11yViolations } from '@/test/a11y';
import { expectStackedLabels } from '@/test/stacked-table';
import { renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { useRouter } from 'next/navigation';
import type { BillingOverview, SubscriptionView } from '@/lib/billing/types';
import { ENTITLEMENT_V2, PAGOPLUX_OFF, PRICE_V2 } from '@/test/billing-fixtures';
import { lastCheckout, rememberCheckout } from '@/lib/billing/checkout-memory';
import { BillingView } from './billing-view';

const plans: BillingOverview['plans'] = [
  { code: 'FREE', name: 'Gratis', kind: 'FREE', maxUsers: 5, monthlyPriceCents: 0, annualPriceCents: 0, annualAllowed: true, active: true, description: null, ...PRICE_V2 },
  { code: 'BASIC', name: 'Básico', kind: 'TIERED', maxUsers: 20, monthlyPriceCents: 2000, annualPriceCents: 20400, annualAllowed: true, active: true, description: null, ...PRICE_V2 },
  { code: 'PRO', name: 'Pro', kind: 'TIERED', maxUsers: 100, monthlyPriceCents: 6000, annualPriceCents: 61200, annualAllowed: true, active: true, description: null, ...PRICE_V2 },
];
const freeOverview: BillingOverview = {
  entitlement: { planCode: 'FREE', kind: 'FREE', maxUsers: 5, usedUsers: 2, aiEnabled: false, sellingEnabled: false, status: null, periodEnd: null, cancelAtPeriodEnd: false, ...ENTITLEMENT_V2 },
  current: null, scheduled: null, pending: null, plans, annualDiscountPct: 15, salesContactUrl: null, payments: [], paypalConfigured: true, annualFreeMonths: 2, packs: [], credits: [], keepAvailable: false, ...PAGOPLUX_OFF,
};
const sub = (over: Partial<SubscriptionView>): SubscriptionView => ({
  id: 'sub-1', planCode: 'BASIC', planName: 'Básico', period: 'MONTHLY', source: 'PAYPAL', status: 'ACTIVE', effectiveFrom: '2026-10-01T00:00:00Z',
  currentPeriodStart: '2026-10-01T00:00:00Z', currentPeriodEnd: '2026-11-01T00:00:00Z', cancelAtPeriodEnd: false,
  cancelRequestedAt: null, cancelOrigin: null, cancelReasonCode: null, cancelReasonText: null, ...over,
});
const paid = (over: Partial<BillingOverview> = {}): BillingOverview => ({
  ...freeOverview,
  entitlement: { planCode: 'BASIC', kind: 'TIERED', maxUsers: 20, usedUsers: 4, aiEnabled: true, sellingEnabled: true, status: 'ACTIVE', periodEnd: '2026-11-01T00:00:00Z', cancelAtPeriodEnd: false, ...ENTITLEMENT_V2 },
  current: sub({}), ...over,
});
const problem = (status: number, code: string) => new Response(JSON.stringify({ status, code, detail: code }), { status, headers: { 'content-type': 'application/problem+json' } });

interface Call { url: string; method: string; body: unknown }
/** Responde por «MÉTODO ruta»; lo no declarado devuelve el resumen inicial. Registra las llamadas. */
function mockApi(routes: Record<string, () => Response>, fallback: BillingOverview = freeOverview) {
  const calls: Call[] = [];
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const method = init?.method ?? 'GET';
    const url = String(input).replace('/bff/', '');
    calls.push({ url, method, body: init?.body ? JSON.parse(String(init.body)) : undefined });
    const route = routes[`${method} ${url}`];
    return route ? route() : Response.json(fallback);
  });
  return calls;
}
const ok = (body: BillingOverview) => () => Response.json(body);

describe('BillingView', () => {
  beforeEach(() => vi.restoreAllMocks());
  afterEach(() => vi.unstubAllGlobals());

  it('shows the free plan, the user usage meter and the AI-off notice', async () => {
    mockApi({});
    const { container } = render(<BillingView initial={freeOverview} locale="es" paypalReturn={null} />);
    expect(screen.getByText('Gratis', { selector: 'p' })).toBeInTheDocument();
    expect(screen.getByRole('meter', { name: 'Usuarios activos este mes' })).toHaveAttribute('aria-valuetext', '2 de 5');
    expect(screen.getByRole('meter', { name: 'Consultas de IA' })).toBeInTheDocument();
    expect(screen.getByText('La plataforma incluye inteligencia artificial. Se activa con un plan de pago.')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Cancelar plan' })).toBeNull();
    expect(screen.getByText('Aún no hay pagos.')).toBeInTheDocument();
    await expectNoA11yViolations(container);
  });

  it('shows unlimited users without a limit status', () => {
    mockApi({});
    const community = paid({ entitlement: { ...paid().entitlement, kind: 'COMMUNITY', planCode: 'COMMUNITY', maxUsers: null, usedUsers: 130 } });
    render(<BillingView initial={community} locale="es" paypalReturn={null} />);
    expect(screen.getByRole('meter', { name: 'Usuarios activos este mes' })).toHaveAttribute('aria-valuetext', '130 (sin límite)');
    expect(screen.queryByText('Cerca del tope')).toBeNull();
  });

  it('PAST_DUE shows the payment warning', () => {
    mockApi({});
    render(<BillingView initial={paid({ current: sub({ status: 'PAST_DUE' }) })} locale="es" paypalReturn={null} />);
    expect(screen.getByText(/PayPal no pudo cobrar la renovación/)).toBeInTheDocument();
  });

  it('an ACTIVE scheduled change disables choosing, explains why and offers to cancel it', async () => {
    const scheduled = sub({ id: 'sub-2', planCode: 'PRO', planName: 'Pro', status: 'ACTIVE', effectiveFrom: '2026-11-01T00:00:00Z' });
    const calls = mockApi({ 'POST tenant/billing/cancel': ok(paid()) });
    const { container } = render(<BillingView initial={paid({ scheduled, current: sub({ cancelAtPeriodEnd: true }) })} locale="es" paypalReturn={null} />);
    expect(screen.getByText('Cambio programado')).toBeInTheDocument();
    await expectNoA11yViolations(container);
    expect(screen.getByText('Ya tienes un cambio programado. Cancélalo para elegir otro plan.')).toBeInTheDocument();
    for (const b of screen.getAllByRole('button', { name: 'Elegir' })) expect(b).toBeDisabled();
    // el plan actual ya está marcado «cancelar al final»: solo se ofrece cancelar el cambio programado
    expect(screen.queryByRole('button', { name: 'Cancelar plan' })).toBeNull();
    await userEvent.click(screen.getByRole('button', { name: 'Cancelar cambio programado' }));
    const dialog = await screen.findByRole('alertdialog');
    await expectNoA11yViolations(dialog);
    expect(within(dialog).getByText(/Mantendrás tu plan actual hasta el .*Después pasarás al plan gratuito: nadie pierde acceso, pero se limita el alta de usuarios y se apaga la IA\. Puedes volver a elegir un plan cuando quieras\./)).toBeInTheDocument();
    await userEvent.click(within(dialog).getByRole('button', { name: 'Sí, cancelar' }));
    await waitFor(() => expect(calls.some((c) => c.url === 'tenant/billing/cancel' && c.method === 'POST')).toBe(true));
    await waitFor(() => expect(screen.queryByRole('alertdialog')).toBeNull());
  });

  it('a PENDING checkout is shown as waiting for PayPal, not as a scheduled change, and does not block choosing', () => {
    const pending = sub({ id: 'sub-3', planCode: 'PRO', planName: 'Pro', status: 'PENDING', currentPeriodEnd: null, effectiveFrom: '2026-10-14T00:00:00Z' });
    mockApi({});
    render(<BillingView initial={paid({ pending })} locale="es" paypalReturn={null} />);
    expect(screen.getByText('Esperando la aprobación en PayPal')).toBeInTheDocument();
    expect(screen.queryByText('Cambio programado')).toBeNull();
    expect(screen.queryByRole('button', { name: 'Cancelar cambio programado' })).toBeNull();
    expect(screen.getAllByRole('button', { name: 'Elegir' }).some((b) => !(b as HTMLButtonElement).disabled)).toBe(true);
  });

  it('a FREE tenant with an open checkout shows it as waiting for PayPal', () => {
    // el backend nunca pone una PENDING en current ni en scheduled: sin plan vigente solo aparece en `pending`
    mockApi({});
    render(<BillingView initial={{ ...freeOverview, pending: sub({ id: 'sub-4', status: 'PENDING', currentPeriodEnd: null }) }} locale="es" paypalReturn={null} />);
    expect(screen.getByText('Esperando la aprobación en PayPal')).toBeInTheDocument();
    expect(screen.getByText('Gratis', { selector: 'p' })).toBeInTheDocument();
  });

  it('cancels the current plan after confirming and tells what happens next', async () => {
    const calls = mockApi({ 'POST tenant/billing/cancel': ok(paid({ current: sub({ cancelAtPeriodEnd: true }) })) }, paid());
    render(<BillingView initial={paid()} locale="es" paypalReturn={null} />);
    await userEvent.click(screen.getByRole('button', { name: 'Cancelar plan' }));
    const dialog = await screen.findByRole('alertdialog');
    expect(within(dialog).getByText(/plan gratuito/)).toBeInTheDocument();
    await userEvent.click(within(dialog).getByRole('button', { name: 'Sí, cancelar' }));
    await waitFor(() => expect(calls.some((c) => c.url === 'tenant/billing/cancel' && c.method === 'POST')).toBe(true));
    expect(await screen.findByText('Plan cancelado')).toBeInTheDocument();
  });

  it('cancelling without a reason still takes two clicks and sends an empty body', async () => {
    const calls = mockApi({ 'POST tenant/billing/cancel': ok(paid({ current: sub({ cancelAtPeriodEnd: true }) })) }, paid());
    render(<BillingView initial={paid()} locale="es" paypalReturn={null} />);
    await userEvent.click(screen.getByRole('button', { name: 'Cancelar plan' }));
    const dialog = await screen.findByRole('alertdialog');
    expect(within(dialog).getByLabelText('Motivo (opcional)')).toBeInTheDocument();
    await userEvent.click(within(dialog).getByRole('button', { name: 'Sí, cancelar' }));
    await waitFor(() => expect(calls.some((c) => c.url === 'tenant/billing/cancel' && c.method === 'POST')).toBe(true));
    expect(calls.find((c) => c.url === 'tenant/billing/cancel')?.body).toEqual({});
  });

  it('cancelling sends the optional reason code and the trimmed free text', async () => {
    const calls = mockApi({ 'POST tenant/billing/cancel': ok(paid({ current: sub({ cancelAtPeriodEnd: true }) })) }, paid());
    render(<BillingView initial={paid()} locale="es" paypalReturn={null} />);
    await userEvent.click(screen.getByRole('button', { name: 'Cancelar plan' }));
    const dialog = await screen.findByRole('alertdialog');
    await userEvent.click(within(dialog).getByLabelText('Motivo (opcional)'));
    await userEvent.click(await screen.findByRole('option', { name: 'Falta una función que necesito' }));
    await userEvent.type(within(dialog).getByLabelText('Cuéntanos más (opcional)'), '  Necesito informes  ');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Sí, cancelar' }));
    await waitFor(() => expect(calls.some((c) => c.url === 'tenant/billing/cancel')).toBe(true));
    expect(calls.find((c) => c.url === 'tenant/billing/cancel')?.body).toEqual({ reasonCode: 'MISSING_FEATURE', reasonText: 'Necesito informes' });
  });

  it('a cancelled plan offers "Mantener mi plan" instead of cancelling and goes to PayPal', async () => {
    const assign = vi.fn();
    vi.stubGlobal('location', { ...window.location, assign });
    const cancelled = paid({ current: sub({ cancelAtPeriodEnd: true, cancelRequestedAt: '2026-10-20T00:00:00Z', cancelOrigin: 'SELF' }), keepAvailable: true });
    const calls = mockApi({ 'POST tenant/billing/keep': () => Response.json({ subscriptionId: 'sub-9', approveUrl: 'https://www.paypal.com/approve/1' }) }, cancelled);
    render(<BillingView initial={cancelled} locale="es" paypalReturn={null} />);
    expect(screen.queryByRole('button', { name: 'Cancelar plan' })).toBeNull();
    await userEvent.click(screen.getByRole('button', { name: 'Mantener mi plan' }));
    const dialog = await screen.findByRole('alertdialog');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Continuar a PayPal' }));
    await waitFor(() => expect(assign).toHaveBeenCalledWith('https://www.paypal.com/approve/1'));
    expect(calls.some((c) => c.url === 'tenant/billing/keep' && c.method === 'POST')).toBe(true);
  });

  it('"Mantener mi plan" is hidden when the backend says keeping is not available', () => {
    mockApi({});
    render(<BillingView initial={paid({ current: sub({ cancelAtPeriodEnd: true }), keepAvailable: false })} locale="es" paypalReturn={null} />);
    expect(screen.queryByRole('button', { name: 'Mantener mi plan' })).toBeNull();
  });

  it('shows the source instead of a paid period in the card and a source badge on the plan card, with «Elegir» enabled', () => {
    mockApi({});
    render(<BillingView initial={paid({ current: sub({ source: 'COUPON' }) })} locale="es" paypalReturn={null} />);
    const header = screen.getByRole('heading', { name: 'Plan actual' }).closest('section') as HTMLElement;
    expect(within(header).getByText('Cupón')).toBeInTheDocument();
    expect(within(header).queryByText('Mensual')).toBeNull();
    const basic = screen.getByRole('heading', { name: 'Básico' }).closest('[data-plan]') as HTMLElement;
    expect(within(basic).getByText('Tu plan (cupón)')).toBeInTheDocument();
    expect(within(basic).getByRole('button', { name: 'Elegir' })).toBeEnabled();
  });

  describe('PayPal return', () => {
    const pending = sub({ id: 'sub-new', status: 'PENDING', currentPeriodEnd: null });
    const waiting = (over: Partial<BillingOverview> = {}): BillingOverview => ({ ...freeOverview, pending, ...over });

    it('posts the id of the pending checkout of a FREE tenant and announces the activation', async () => {
      const calls = mockApi({ 'POST tenant/billing/return': ok(paid({ current: sub({ id: 'sub-new' }) })) });
      render(<BillingView initial={waiting()} locale="es" paypalReturn="return" />);
      expect(await screen.findByText('Plan activado')).toBeInTheDocument();
      expect(calls.find((c) => c.url === 'tenant/billing/return')?.body).toEqual({ subscriptionId: 'sub-new' });
      await waitFor(() => expect(useRouter().replace).toHaveBeenCalledWith('/admin/billing'));
    });

    it('polls the overview while still PENDING and shows «Activando tu plan…»', async () => {
      let gets = 0;
      const calls = mockApi({
        'POST tenant/billing/return': ok(waiting()),
        'GET tenant/billing': () => Response.json(++gets < 2 ? waiting() : paid({ current: sub({ id: 'sub-new' }) })),
      });
      render(<BillingView initial={waiting()} locale="es" paypalReturn="return" pollMs={10} pollMaxMs={2000} />);
      expect(await screen.findByText('Activando tu plan…')).toBeInTheDocument();
      expect(await screen.findByText('Plan activado')).toBeInTheDocument();
      expect(calls.filter((c) => c.method === 'GET' && c.url === 'tenant/billing').length).toBeGreaterThanOrEqual(2);
      expect(screen.queryByText('Activando tu plan…')).toBeNull();
    });

    it('gives up polling and asks to reload when PayPal never confirms', async () => {
      mockApi({}, waiting());
      render(<BillingView initial={waiting()} locale="es" paypalReturn="return" pollMs={10} pollMaxMs={60} />);
      expect(await screen.findByText(/PayPal aún no confirmó el pago/)).toBeInTheDocument();
      await waitFor(() => expect(useRouter().replace).toHaveBeenCalledWith('/admin/billing'));
    });

    it('rereads the overview once when the page loaded without the pending checkout and then posts its id', async () => {
      const calls = mockApi({ 'GET tenant/billing': ok(waiting()), 'POST tenant/billing/return': ok(paid({ current: sub({ id: 'sub-new' }) })) });
      render(<BillingView initial={freeOverview} locale="es" paypalReturn="return" />);
      expect(await screen.findByText('Plan activado')).toBeInTheDocument();
      expect(calls.find((c) => c.url === 'tenant/billing/return')?.body).toEqual({ subscriptionId: 'sub-new' });
    });

    it('a pending checkout that disappears after /return asks to reload instead of saying the payment failed', async () => {
      mockApi({ 'POST tenant/billing/return': ok(freeOverview) });
      render(<BillingView initial={waiting()} locale="es" paypalReturn="return" />);
      expect(await screen.findByText(/PayPal aún no confirmó el pago/)).toBeInTheDocument();
      expect(screen.queryByText('No se completó el pago en PayPal. Puedes intentarlo de nuevo.')).toBeNull();
    });

    it('with nothing pending it does not call /return and does not claim an activation, even with an active plan', async () => {
      const calls = mockApi({}, paid());
      render(<BillingView initial={paid()} locale="es" paypalReturn="return" />);
      expect(await screen.findByText(/No hay ningún pago pendiente de confirmar/)).toBeInTheDocument();
      expect(calls.some((c) => c.url === 'tenant/billing/return')).toBe(false);
      expect(screen.queryByText('Plan activado')).toBeNull();
      await waitFor(() => expect(useRouter().replace).toHaveBeenCalledWith('/admin/billing'));
    });

    it('cancel shows a neutral warning and cleans the URL', async () => {
      mockApi({});
      render(<BillingView initial={freeOverview} locale="es" paypalReturn="cancel" />);
      expect(screen.getByText('No se completó el pago en PayPal. Puedes intentarlo de nuevo.')).toBeInTheDocument();
      await waitFor(() => expect(useRouter().replace).toHaveBeenCalledWith('/admin/billing'));
    });
  });

  describe('coupon', () => {
    it.each([
      [422, 'COUPON_INVALID', 'El cupón no es válido.'],
      [409, 'COUPON_NOT_APPLICABLE', 'No se puede canjear mientras tengas un plan de pago vigente.'],
      [429, 'RATE_LIMITED', 'Demasiados intentos. Espera unos minutos.'],
    ])('maps %i %s', async (status, code, message) => {
      mockApi({ 'POST tenant/billing/coupon': () => problem(status, code) });
      const { container } = render(<BillingView initial={freeOverview} locale="es" paypalReturn={null} />);
      await userEvent.type(screen.getByLabelText('Código del cupón'), 'ABC123');
      await userEvent.click(screen.getByRole('button', { name: 'Canjear' }));
      expect(await screen.findByText(message)).toBeInTheDocument();
      await expectNoA11yViolations(container);
    });

    it('redeems a valid coupon', async () => {
      const calls = mockApi({ 'POST tenant/billing/coupon': ok(paid({ current: sub({ source: 'COUPON' }) })) });
      render(<BillingView initial={freeOverview} locale="es" paypalReturn={null} />);
      await userEvent.type(screen.getByLabelText('Código del cupón'), 'abc123');
      await userEvent.click(screen.getByRole('button', { name: 'Canjear' }));
      expect(await screen.findByText('Cupón canjeado')).toBeInTheDocument();
      expect(calls.find((c) => c.url === 'tenant/billing/coupon')?.body).toEqual({ code: 'abc123' });
    });
  });

  it('lists payments with amount and status', () => {
    mockApi({});
    render(<BillingView initial={paid({ payments: [{ id: 'p1', amountCents: 2000, status: 'COMPLETED', paidAt: '2026-10-01T00:00:00Z', planCode: 'BASIC' }, { id: 'p2', amountCents: 2000, status: 'REFUNDED', paidAt: '2026-09-01T00:00:00Z', planCode: 'BASIC' }] })} locale="es" paypalReturn={null} />);
    const table = screen.getByRole('table');
    expect(within(table).getByText('Cobrado')).toBeInTheDocument();
    expect(within(table).getByText('Reembolsado')).toBeInTheDocument();
    expect(within(table).getAllByText(/20,00/)).toHaveLength(2);
  });

  it('cada celda de datos lleva la etiqueta de su columna', () => {
    mockApi({});
    render(<BillingView initial={paid({ payments: [{ id: 'p1', amountCents: 2000, status: 'COMPLETED', paidAt: '2026-10-01T00:00:00Z', planCode: 'BASIC' }] })} locale="es" paypalReturn={null} />);
    expectStackedLabels();
  });
});

describe('BillingView · compra directa al checkout', () => {
  const both = (over: Partial<BillingOverview> = {}): BillingOverview => ({ ...freeOverview, paypalConfigured: true, pagoPluxEnabled: true, ...over });
  const pack: BillingOverview['packs'][number] = { code: 'AI_1000', name: 'IA 1000', kind: 'AI', units: 1000, bonusKind: null, bonusUnits: null, priceCents: 1500, active: true, sortOrder: 1 };
  const planCard = (name: string) => within(screen.getByRole('heading', { name }).closest('[data-plan]') as HTMLElement);
  const packCard = () => within(screen.getByRole('heading', { name: 'IA 1000' }).closest('[data-pack]') as HTMLElement);
  beforeEach(() => { vi.restoreAllMocks(); window.sessionStorage.clear(); });
  afterEach(() => vi.unstubAllGlobals());

  it('buyNavigatesStraightToCheckout: «Comprar» opens no dialog and goes to /pagar without calling PayPal', async () => {
    const assign = vi.fn();
    vi.stubGlobal('location', { ...window.location, assign });
    const calls = mockApi({});
    render(<BillingView initial={both({ packs: [pack] })} locale="es" paypalReturn={null} />);
    await userEvent.click(packCard().getByRole('button', { name: 'Comprar' }));
    expect(assign).toHaveBeenCalledExactlyOnceWith('/pagar?purpose=PACK&ref=AI_1000&return=%2Fadmin%2Fbilling');
    expect(screen.queryByRole('alertdialog')).toBeNull();
    expect(calls.some((c) => c.url.includes('packs/') || c.url === 'tenant/billing/checkout')).toBe(false);
  });

  it('choosePlanNavigatesWithPeriod: «Elegir» carries the plan code as it comes and the selected period', async () => {
    const assign = vi.fn();
    vi.stubGlobal('location', { ...window.location, assign });
    mockApi({});
    const { unmount } = render(<BillingView initial={both()} locale="es" paypalReturn={null} />);
    await userEvent.click(planCard('Básico').getByRole('button', { name: 'Elegir' }));
    expect(assign).toHaveBeenLastCalledWith('/pagar?purpose=PLAN&ref=BASIC%3AMONTHLY&return=%2Fadmin%2Fbilling');
    expect(screen.queryByRole('alertdialog')).toBeNull();
    unmount();
    render(<BillingView initial={both()} locale="es" paypalReturn={null} />);
    await userEvent.click(screen.getByRole('radio', { name: /Anual/ }));
    await userEvent.click(planCard('Pro').getByRole('button', { name: 'Elegir' }));
    expect(assign).toHaveBeenLastCalledWith('/pagar?purpose=PLAN&ref=PRO%3AANNUAL&return=%2Fadmin%2Fbilling');
  });

  it('it navigates too when only PayPal is configured (the method is chosen in /pagar)', async () => {
    const assign = vi.fn();
    vi.stubGlobal('location', { ...window.location, assign });
    mockApi({});
    render(<BillingView initial={{ ...freeOverview, packs: [pack] }} locale="es" paypalReturn={null} />);
    await userEvent.click(planCard('Básico').getByRole('button', { name: 'Elegir' }));
    expect(assign).toHaveBeenCalledExactlyOnceWith('/pagar?purpose=PLAN&ref=BASIC%3AMONTHLY&return=%2Fadmin%2Fbilling');
  });

  it('with only PagoPlux the buttons are enabled and there is no «cobros sin configurar» notice', () => {
    mockApi({});
    render(<BillingView initial={both({ paypalConfigured: false, packs: [pack] })} locale="es" paypalReturn={null} />);
    expect(screen.queryByText('Los cobros aún no están configurados en la plataforma.')).toBeNull();
    for (const b of screen.getAllByRole('button', { name: 'Elegir' })) expect(b).toBeEnabled();
    expect(screen.getByRole('button', { name: 'Comprar' })).toBeEnabled();
  });

  it('with neither provider nothing can be bought and the platform message shows', () => {
    mockApi({});
    render(<BillingView initial={both({ paypalConfigured: false, pagoPluxEnabled: false, packs: [pack] })} locale="es" paypalReturn={null} />);
    expect(screen.getByText('Los cobros aún no están configurados en la plataforma.')).toBeInTheDocument();
    for (const b of screen.getAllByRole('button', { name: 'Elegir' })) expect(b).toBeDisabled();
    expect(screen.getByRole('button', { name: 'Comprar' })).toBeDisabled();
  });

  it('a double click navigates once and every buying button stays busy while the browser leaves', async () => {
    const assign = vi.fn();
    vi.stubGlobal('location', { ...window.location, assign });
    mockApi({});
    render(<BillingView initial={both({ packs: [pack] })} locale="es" paypalReturn={null} />);
    await userEvent.dblClick(planCard('Básico').getByRole('button', { name: 'Elegir' }));
    expect(assign).toHaveBeenCalledTimes(1);
    expect(planCard('Básico').getByRole('button', { name: 'Elegir' })).toBeDisabled();
    expect(planCard('Pro').getByRole('button', { name: 'Elegir' })).toBeDisabled();
    expect(screen.getByRole('button', { name: 'Comprar' })).toBeDisabled();
  });

  it('a double click on «Comprar» navigates once', async () => {
    const assign = vi.fn();
    vi.stubGlobal('location', { ...window.location, assign });
    mockApi({});
    render(<BillingView initial={both({ packs: [pack] })} locale="es" paypalReturn={null} />);
    await userEvent.dblClick(screen.getByRole('button', { name: 'Comprar' }));
    expect(assign).toHaveBeenCalledTimes(1);
  });

  it('a scheduled change still blocks choosing and says why', () => {
    mockApi({});
    const scheduled = sub({ id: 'sub-2', planCode: 'PRO', planName: 'Pro', status: 'ACTIVE', effectiveFrom: '2026-11-01T00:00:00Z' });
    render(<BillingView initial={both({ ...paid(), scheduled, current: sub({ cancelAtPeriodEnd: true }) })} locale="es" paypalReturn={null} />);
    for (const b of screen.getAllByRole('button', { name: 'Elegir' })) expect(b).toBeDisabled();
    expect(screen.getByText('Ya tienes un cambio programado. Cancélalo para elegir otro plan.')).toBeInTheDocument();
  });

  it('a PagoPlux plan shows its source, when it ends, and can be paid again', () => {
    mockApi({});
    const prepaid = both({ current: sub({ source: 'PAGOPLUX' }), entitlement: { ...paid().entitlement } });
    render(<BillingView initial={prepaid} locale="es" paypalReturn={null} />);
    expect(screen.getByText('PagoPlux', { selector: 'span' })).toBeInTheDocument();
    expect(screen.getByText(/Termina el/)).toBeInTheDocument();
    expect(screen.queryByText(/Se renueva el/)).toBeNull();
    expect(screen.getByText('Tu plan (PagoPlux)')).toBeInTheDocument();
    expect(planCard('Básico').getByRole('button', { name: 'Elegir' })).toBeEnabled();
  });

  it('a PagoPlux credit in the history shows its source', () => {
    mockApi({});
    const credit = { id: 'c1', kind: 'AI' as const, units: 1000, source: 'PAGOPLUX' as const, reference: 'PAGOPLUX t-1', note: null, createdAt: '2026-10-01T00:00:00Z' };
    render(<BillingView initial={both({ packs: [pack], credits: [credit] })} locale="es" paypalReturn={null} />);
    expect(within(screen.getAllByRole('table')[0]!).getByText('PagoPlux')).toBeInTheDocument();
  });

  describe('«Volver al checkout» tras cancelar en PayPal', () => {
    it('cancelledPackOffersBackToCheckout: the pack alert links back to the same product', async () => {
      rememberCheckout({ purpose: 'PACK', ref: 'AI_1000' });
      mockApi({});
      render(<BillingView initial={both({ packs: [pack] })} locale="es" paypalReturn={null} packReturn={{ kind: 'cancel' }} />);
      expect(screen.getByText('No se completó el pago del paquete en PayPal.')).toBeInTheDocument();
      expect(await screen.findByRole('link', { name: 'Volver al checkout' })).toHaveAttribute('href', '/pagar?purpose=PACK&ref=AI_1000&return=%2Fadmin%2Fbilling');
    });

    it('cancelledPlanOffersBackToCheckout: the plan alert links back with the period in the ref', async () => {
      rememberCheckout({ purpose: 'PLAN', ref: 'PRO:ANNUAL' });
      mockApi({});
      render(<BillingView initial={both()} locale="es" paypalReturn="cancel" />);
      expect(await screen.findByRole('link', { name: 'Volver al checkout' })).toHaveAttribute('href', '/pagar?purpose=PLAN&ref=PRO%3AANNUAL&return=%2Fadmin%2Fbilling');
    });

    it('without a remembered purchase, or with a membership one, the alert has no link', async () => {
      mockApi({});
      const { unmount } = render(<BillingView initial={both()} locale="es" paypalReturn="cancel" />);
      expect(screen.getByText('No se completó el pago en PayPal. Puedes intentarlo de nuevo.')).toBeInTheDocument();
      expect(screen.queryByRole('link', { name: 'Volver al checkout' })).toBeNull();
      unmount();
      rememberCheckout({ purpose: 'MEMBERSHIP', ref: '3f6b1c1e-8d0a-4b1e-9c53-0d1f6d2f1a11' });
      render(<BillingView initial={both()} locale="es" paypalReturn="cancel" />);
      await waitFor(() => expect(useRouter().replace).toHaveBeenCalled());
      expect(screen.queryByRole('link', { name: 'Volver al checkout' })).toBeNull();
    });

    it('blockedStorageShowsPlainCancelAlert: a browser that blocks sessionStorage still gets the plain alert', async () => {
      vi.spyOn(Storage.prototype, 'getItem').mockImplementation(() => { throw new Error('blocked'); });
      mockApi({});
      render(<BillingView initial={both()} locale="es" paypalReturn="cancel" />);
      expect(screen.getByText('No se completó el pago en PayPal. Puedes intentarlo de nuevo.')).toBeInTheDocument();
      await waitFor(() => expect(useRouter().replace).toHaveBeenCalledWith('/admin/billing'));
      expect(screen.queryByRole('link', { name: 'Volver al checkout' })).toBeNull();
    });

    it('a normal visit (no PayPal return) never shows it', () => {
      rememberCheckout({ purpose: 'PLAN', ref: 'PRO:MONTHLY' });
      mockApi({});
      render(<BillingView initial={both()} locale="es" paypalReturn={null} />);
      expect(screen.queryByRole('link', { name: 'Volver al checkout' })).toBeNull();
    });
  });

  describe('successfulReturnForgetsCheckout', () => {
    it('an activated plan clears the remembered purchase', async () => {
      rememberCheckout({ purpose: 'PLAN', ref: 'BASIC:MONTHLY' });
      const pending = sub({ id: 'sub-new', status: 'PENDING', currentPeriodEnd: null });
      mockApi({ 'POST tenant/billing/return': ok(paid({ current: sub({ id: 'sub-new' }) })) });
      render(<BillingView initial={{ ...freeOverview, pending }} locale="es" paypalReturn="return" />);
      expect(await screen.findByText('Plan activado')).toBeInTheDocument();
      expect(lastCheckout()).toBeNull();
    });

    it('a credited pack clears the remembered purchase', async () => {
      rememberCheckout({ purpose: 'PACK', ref: 'AI_1000' });
      mockApi({ 'POST tenant/billing/packs/return': ok(paid({ packs: [pack] })) });
      render(<BillingView initial={both({ packs: [pack] })} locale="es" paypalReturn={null} packReturn={{ kind: 'return', orderId: '3f6b1c1e-8d0a-4b1e-9c53-0d1f6d2f1a11' }} />);
      expect(await screen.findByText('Paquete añadido')).toBeInTheDocument();
      expect(lastCheckout()).toBeNull();
    });

    it('a plan that is still pending keeps it (the person may still need to go back)', async () => {
      rememberCheckout({ purpose: 'PLAN', ref: 'BASIC:MONTHLY' });
      const pending = sub({ id: 'sub-new', status: 'PENDING', currentPeriodEnd: null });
      mockApi({ 'POST tenant/billing/return': ok({ ...freeOverview, pending }), 'GET tenant/billing': ok({ ...freeOverview, pending }) });
      render(<BillingView initial={{ ...freeOverview, pending }} locale="es" paypalReturn="return" pollMs={5} pollMaxMs={10} />);
      expect(await screen.findByText(/Vuelve a cargar esta página/)).toBeInTheDocument();
      expect(lastCheckout()).not.toBeNull();
    });
  });

  describe('línea de datos de facturación guardados', () => {
    const listing = (n: number) => ({ profiles: Array.from({ length: n }, (_, i) => ({ id: `p${i}`, label: `Perfil ${i}`, isDefault: i === 0, readable: true, data: { idType: 'CEDULA', identification: '1710034065', name: 'Ana Pérez', address: 'Av. Siempre Viva 1', phone: '0999999999', email: 'ana@example.com' }, updatedAt: '2026-11-01T00:00:00Z' })), canSave: true, max: 5 });

    it('profilesLineOpensManager: shows the count and «Gestionar» opens the institution profiles', async () => {
      const calls = mockApi({ 'GET tenant/billing-profiles?scope=INSTITUTION': () => Response.json(listing(2)) });
      render(<BillingView initial={both()} locale="es" paypalReturn={null} />);
      expect(await screen.findByText(/Datos de facturación guardados: 2/)).toBeInTheDocument();
      await userEvent.click(screen.getByRole('button', { name: 'Gestionar' }));
      expect(await screen.findByRole('dialog', { name: 'Datos de facturación guardados' })).toBeInTheDocument();
      expect(calls.some((c) => c.url === 'tenant/billing-profiles?scope=INSTITUTION')).toBe(true);
    });

    it('is placed after the payment history', async () => {
      mockApi({ 'GET tenant/billing-profiles?scope=INSTITUTION': () => Response.json(listing(1)) });
      render(<BillingView initial={both()} locale="es" paypalReturn={null} />);
      const line = await screen.findByText(/Datos de facturación guardados: 1/);
      const history = screen.getByRole('heading', { name: 'Pagos' });
      expect(history.compareDocumentPosition(line) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
    });

    it.each([[403], [500]])('no line and no error when the read fails with %i', async (status) => {
      const calls = mockApi({ 'GET tenant/billing-profiles?scope=INSTITUTION': () => problem(status, 'FORBIDDEN') });
      render(<BillingView initial={both()} locale="es" paypalReturn={null} />);
      await waitFor(() => expect(calls.some((c) => c.url.startsWith('tenant/billing-profiles'))).toBe(true));
      await new Promise((r) => setTimeout(r, 20));
      expect(screen.queryByText(/Datos de facturación guardados/)).toBeNull();
      expect(screen.queryByRole('alert')).toBeNull();
    });
  });
});
