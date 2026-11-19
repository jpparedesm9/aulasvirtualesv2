import { expectNoA11yViolations } from '@/test/a11y';
import { expectStackedLabels } from '@/test/stacked-table';
import { renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { useRouter } from 'next/navigation';
import type { BillingOverview, SubscriptionView } from '@/lib/billing/types';
import { formatUsd } from '@/lib/billing/money';
import { ENTITLEMENT_V2, PAGOPLUX_OFF, PRICE_V2 } from '@/test/billing-fixtures';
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
const previewUrl = (plan: string, period = 'MONTHLY') => `tenant/billing/checkout/preview?planCode=${plan}&period=${period}`;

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

  it('checkout confirms, posts the plan and period and goes to PayPal', async () => {
    const assign = vi.fn();
    vi.stubGlobal('location', { ...window.location, assign });
    const calls = mockApi({ 'POST tenant/billing/checkout': () => Response.json({ subscriptionId: 'sub-9', approveUrl: 'https://paypal.test/approve/abc' }) });
    render(<BillingView initial={freeOverview} locale="es" paypalReturn={null} />);
    await userEvent.click(screen.getByRole('radio', { name: /Anual/ }));
    await userEvent.click(within(screen.getByRole('heading', { name: 'Básico' }).closest('[data-plan]') as HTMLElement).getByRole('button', { name: 'Elegir' }));
    const dialog = await screen.findByRole('alertdialog');
    expect(within(dialog).getByText('Cambiar a Básico')).toBeInTheDocument();
    expect(within(dialog).getByText(/Te llevamos a PayPal/)).toBeInTheDocument();
    await userEvent.click(within(dialog).getByRole('button', { name: 'Continuar a PayPal' }));
    await waitFor(() => expect(assign).toHaveBeenCalledWith('https://paypal.test/approve/abc'));
    expect(calls.find((c) => c.url === 'tenant/billing/checkout')?.body).toEqual({ planCode: 'BASIC', period: 'ANNUAL' });
  });

  it.each([
    [409, 'BILLING_STATE', 'Ya tienes un cambio programado. Cancélalo para elegir otro plan.'],
    [429, 'RATE_LIMITED', 'Demasiados intentos. Inténtalo más tarde.'],
    [503, 'PAYPAL_NOT_CONFIGURED', 'Los cobros aún no están configurados en la plataforma.'],
    [503, 'SERVICE_BUSY', 'Algo ha fallado. Inténtalo de nuevo.'],   // servidor saturado (ADR-0129): no es un fallo de la configuración de cobros
    [502, 'PAYPAL_ERROR', 'PayPal no respondió. Inténtalo de nuevo en unos minutos.'],
    [422, 'VALIDATION', 'Algo ha fallado. Inténtalo de nuevo.'],
  ])('maps checkout error %i %s to a message', async (status, code, message) => {
    const assign = vi.fn();
    vi.stubGlobal('location', { ...window.location, assign });
    mockApi({ 'POST tenant/billing/checkout': () => problem(status, code) });
    render(<BillingView initial={freeOverview} locale="es" paypalReturn={null} />);
    await userEvent.click(within(screen.getByRole('heading', { name: 'Pro' }).closest('[data-plan]') as HTMLElement).getByRole('button', { name: 'Elegir' }));
    await userEvent.click(within(await screen.findByRole('alertdialog')).getByRole('button', { name: 'Continuar a PayPal' }));
    expect(await screen.findByRole('alert')).toHaveTextContent(message);
    expect(assign).not.toHaveBeenCalled();
  });

  it('uses the downgrade text with the first charge date of the preview when moving to a smaller plan', async () => {
    mockApi({ [`GET ${previewUrl('BASIC')}`]: () => Response.json({ upgrade: false, creditCents: 0, firstChargeAt: '2026-11-20T12:00:00Z' }) });
    const pro = paid({ entitlement: { ...paid().entitlement, planCode: 'PRO', maxUsers: 100 }, current: sub({ planCode: 'PRO', planName: 'Pro' }) });
    render(<BillingView initial={pro} locale="es" paypalReturn={null} />);
    await userEvent.click(within(screen.getByRole('heading', { name: 'Básico' }).closest('[data-plan]') as HTMLElement).getByRole('button', { name: 'Elegir' }));
    const day = new Intl.DateTimeFormat('es', { dateStyle: 'medium' }).format(new Date('2026-11-20T12:00:00Z'));
    expect(await within(await screen.findByRole('alertdialog')).findByText(`Conservas tu plan actual hasta el ${day}; ese día pasas a Básico.`)).toBeInTheDocument();
  });

  describe('upgrade with credit in days', () => {
    const openPro = async () => {
      await userEvent.click(within(screen.getByRole('heading', { name: 'Pro' }).closest('[data-plan]') as HTMLElement).getByRole('button', { name: 'Elegir' }));
      return within(await screen.findByRole('alertdialog'));
    };

    it('asks the preview when the dialog opens and shows the credit as money and the first charge date', async () => {
      const calls = mockApi({ [`GET ${previewUrl('PRO')}`]: () => Response.json({ upgrade: true, creditCents: 22_877, firstChargeAt: '2026-12-29T12:00:00Z' }) }, paid());
      render(<BillingView initial={paid()} locale="es" paypalReturn={null} />);
      const dialog = await openPro();
      const credit = formatUsd(22_877, 'es');
      const day = new Intl.DateTimeFormat('es', { dateStyle: 'medium' }).format(new Date('2026-12-29T12:00:00Z'));
      expect(await dialog.findByText(`El nuevo plan se activa ahora mismo. Lo que queda de tu plan actual (${credit}) se descuenta en días: el primer cobro será el ${day}.`.replace(/\s+/g, ' '))).toBeInTheDocument();   // el DOM normaliza los espacios duros del importe
      expect(calls.some((c) => c.method === 'GET' && c.url === previewUrl('PRO'))).toBe(true);
      expect(calls.some((c) => c.url === 'tenant/billing/checkout')).toBe(false);   // la previsualización no crea nada en PayPal
    });

    it('shows a loading state, not stale text, while the preview is on its way', async () => {
      vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => (String(input).includes('checkout/preview') ? new Promise<Response>(() => {}) : Response.json(paid())));
      render(<BillingView initial={paid()} locale="es" paypalReturn={null} />);
      const dialog = await openPro();
      expect(dialog.getByText('Cargando…')).toBeInTheDocument();
      expect(screen.getByRole('alertdialog').textContent).not.toMatch(/se descuenta|se cobra ahora|termine el periodo/);
    });

    it('a failed preview falls back to a neutral text (neither upgrade nor downgrade) and still lets the purchase go on', async () => {
      const assign = vi.fn();
      vi.stubGlobal('location', { ...window.location, assign });
      const calls = mockApi({
        [`GET ${previewUrl('PRO')}`]: () => problem(500, 'INTERNAL'),
        'POST tenant/billing/checkout': () => Response.json({ subscriptionId: 'sub-9', approveUrl: 'https://paypal.test/approve/abc' }),
      }, paid());
      render(<BillingView initial={paid()} locale="es" paypalReturn={null} />);
      const dialog = await openPro();
      expect(await dialog.findByText('Te llevamos a PayPal para aprobar el pago. Vuelves aquí al terminar.')).toBeInTheDocument();
      expect(screen.getByRole('alertdialog').textContent).not.toMatch(/se activa ahora|Conservas tu plan/);
      await userEvent.click(dialog.getByRole('button', { name: 'Continuar a PayPal' }));
      await waitFor(() => expect(assign).toHaveBeenCalledWith('https://paypal.test/approve/abc'));
      expect(calls.find((c) => c.url === 'tenant/billing/checkout')?.body).toEqual({ planCode: 'PRO', period: 'MONTHLY' });
    });

    it('the backend decides: a plan with more users that the preview calls no upgrade gets the downgrade text and date', async () => {
      const calls = mockApi({ [`GET ${previewUrl('PRO')}`]: () => Response.json({ upgrade: false, creditCents: 0, firstChargeAt: '2026-11-01T12:00:00Z' }) }, paid());
      render(<BillingView initial={paid()} locale="es" paypalReturn={null} />);
      const dialog = await openPro();
      const day = new Intl.DateTimeFormat('es', { dateStyle: 'medium' }).format(new Date('2026-11-01T12:00:00Z'));
      expect(await dialog.findByText(`Conservas tu plan actual hasta el ${day}; ese día pasas a Pro.`)).toBeInTheDocument();
      expect(screen.getByRole('alertdialog').textContent).not.toMatch(/se activa|se descuenta/);
      expect(calls.some((c) => c.method === 'GET' && c.url === previewUrl('PRO'))).toBe(true);
    });

    it('the backend decides: a plan with fewer users that the preview calls an upgrade gets the upgrade text', async () => {
      mockApi({ [`GET ${previewUrl('BASIC')}`]: () => Response.json({ upgrade: true, creditCents: 0, firstChargeAt: '2026-10-15T00:00:00Z' }) });
      const pro = paid({ entitlement: { ...paid().entitlement, planCode: 'PRO', maxUsers: 100 }, current: sub({ planCode: 'PRO', planName: 'Pro' }) });
      render(<BillingView initial={pro} locale="es" paypalReturn={null} />);
      await userEvent.click(within(screen.getByRole('heading', { name: 'Básico' }).closest('[data-plan]') as HTMLElement).getByRole('button', { name: 'Elegir' }));
      expect(await within(await screen.findByRole('alertdialog')).findByText('El nuevo plan se activa y se cobra ahora mismo.')).toBeInTheDocument();
      expect(screen.getByRole('alertdialog').textContent).not.toMatch(/Conservas tu plan/);
    });
  });

  describe('non-PayPal current plan (coupon / manual)', () => {
    const gift = (source: 'COUPON' | 'MANUAL', over: Partial<SubscriptionView> = {}) => paid({ current: sub({ source, ...over }) });
    const chooseIn = async (name: string) => {
      await userEvent.click(within(screen.getByRole('heading', { name }).closest('[data-plan]') as HTMLElement).getByRole('button', { name: 'Elegir' }));
      return within(await screen.findByRole('alertdialog'));
    };

    it('COUPON + upgrade: a gift gives no credit, so the new plan is charged now and never claims a paid period', async () => {
      mockApi({ [`GET ${previewUrl('PRO')}`]: () => Response.json({ upgrade: true, creditCents: 0, firstChargeAt: '2026-10-15T00:00:00Z' }) });
      render(<BillingView initial={gift('COUPON')} locale="es" paypalReturn={null} />);
      const dialog = await chooseIn('Pro');
      expect(await dialog.findByText('El nuevo plan se activa y se cobra ahora mismo.')).toBeInTheDocument();
      expect(screen.getByRole('alertdialog').textContent).not.toMatch(/ya pagaste|termine tu cupón|se descuenta/);
    });

    it('MANUAL + same plan: continuation copy with the assigned plan end, not the downgrade text', async () => {
      mockApi({ [`GET ${previewUrl('BASIC')}`]: () => Response.json({ upgrade: false, creditCents: 0, firstChargeAt: '2026-11-01T12:00:00Z' }) });
      render(<BillingView initial={gift('MANUAL')} locale="es" paypalReturn={null} />);
      const dialog = await chooseIn('Básico');
      const day = new Intl.DateTimeFormat('es', { dateStyle: 'medium' }).format(new Date('2026-11-01T12:00:00Z'));
      expect(await dialog.findByText(`El nuevo plan empezará a cobrarse cuando termine tu plan asignado el ${day}.`)).toBeInTheDocument();
      expect(screen.getByRole('alertdialog').textContent).not.toMatch(/ese día pasas|ya pagaste/);
    });

    it('shows the source instead of a paid period in the card and a source badge on the plan card, with «Elegir» enabled', () => {
      mockApi({});
      render(<BillingView initial={gift('COUPON')} locale="es" paypalReturn={null} />);
      const header = screen.getByRole('heading', { name: 'Plan actual' }).closest('section') as HTMLElement;
      expect(within(header).getByText('Cupón')).toBeInTheDocument();
      expect(within(header).queryByText('Mensual')).toBeNull();
      const basic = screen.getByRole('heading', { name: 'Básico' }).closest('[data-plan]') as HTMLElement;
      expect(within(basic).getByText('Tu plan (cupón)')).toBeInTheDocument();
      expect(within(basic).getByRole('button', { name: 'Elegir' })).toBeEnabled();
    });

    it('PAYPAL keeps the paid-period texts', async () => {
      mockApi({ [`GET ${previewUrl('PRO')}`]: () => Response.json({ upgrade: true, creditCents: 1_234, firstChargeAt: '2026-10-20T00:00:00Z' }) });
      render(<BillingView initial={paid()} locale="es" paypalReturn={null} />);
      expect(within(screen.getByRole('heading', { name: 'Plan actual' }).closest('section') as HTMLElement).getByText('Mensual')).toBeInTheDocument();
      const dialog = await chooseIn('Pro');
      expect(await dialog.findByText(/Lo que queda de tu plan actual .* se descuenta en días/)).toBeInTheDocument();
    });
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

describe('BillingView · medio de pago (PagoPlux y PayPal)', () => {
  const PAGOPLUX_PLAN_URL = '/pagar?purpose=PLAN&ref=BASIC%3AMONTHLY&return=%2Fadmin%2Fbilling';
  const both = (over: Partial<BillingOverview> = {}): BillingOverview => ({ ...freeOverview, paypalConfigured: true, pagoPluxEnabled: true, ...over });
  const pack: BillingOverview['packs'][number] = { code: 'AI_1000', name: 'IA 1000', kind: 'AI', units: 1000, bonusKind: null, bonusUnits: null, priceCents: 1500, active: true, sortOrder: 1 };
  const openPlan = async (name = 'Básico') => {
    await userEvent.click(within(screen.getByRole('heading', { name }).closest('[data-plan]') as HTMLElement).getByRole('button', { name: 'Elegir' }));
    return within(await screen.findByRole('alertdialog'));
  };
  const openPack = async () => {
    await userEvent.click(within(screen.getByRole('heading', { name: 'IA 1000' }).closest('[data-pack]') as HTMLElement).getByRole('button', { name: 'Comprar' }));
    return within(await screen.findByRole('alertdialog'));
  };
  beforeEach(() => vi.restoreAllMocks());
  afterEach(() => vi.unstubAllGlobals());

  it('offersPagoPluxAndPaypalWhenBothEnabled', async () => {
    mockApi({});
    render(<BillingView initial={both()} locale="es" paypalReturn={null} />);
    const dialog = await openPlan();
    await expectNoA11yViolations(screen.getByRole('alertdialog'));
    const primary = dialog.getByRole('button', { name: 'Pagar con PagoPlux' });
    expect(primary).toHaveAttribute('data-variant', 'primary');
    expect(dialog.getByRole('button', { name: 'Pagar con PayPal' })).toHaveAttribute('data-variant', 'secondary');
    expect(dialog.queryByRole('button', { name: 'Continuar a PayPal' })).toBeNull();
    expect(dialog.getByRole('button', { name: 'Cancelar' })).toBeInTheDocument();
    expect(dialog.getByText(/por adelantado y no se renueva solo/)).toBeInTheDocument();
  });

  it('pagoPluxChoiceNavigatesToPagar', async () => {
    const assign = vi.fn();
    vi.stubGlobal('location', { ...window.location, assign });
    const calls = mockApi({});
    render(<BillingView initial={both()} locale="es" paypalReturn={null} />);
    const dialog = await openPlan();
    await userEvent.click(dialog.getByRole('button', { name: 'Pagar con PagoPlux' }));
    await waitFor(() => expect(assign).toHaveBeenCalledWith(PAGOPLUX_PLAN_URL));
    expect(assign).toHaveBeenCalledTimes(1);
    expect(calls.some((c) => c.url === 'tenant/billing/checkout')).toBe(false);
  });

  it('the annual period goes in the ref of the PagoPlux checkout', async () => {
    const assign = vi.fn();
    vi.stubGlobal('location', { ...window.location, assign });
    mockApi({});
    render(<BillingView initial={both()} locale="es" paypalReturn={null} />);
    await userEvent.click(screen.getByRole('radio', { name: /Anual/ }));
    const dialog = await openPlan();
    expect(dialog.getByText(/por adelantado/)).toHaveTextContent('un año');
    await userEvent.click(dialog.getByRole('button', { name: 'Pagar con PagoPlux' }));
    await waitFor(() => expect(assign).toHaveBeenCalledWith('/pagar?purpose=PLAN&ref=BASIC%3AANNUAL&return=%2Fadmin%2Fbilling'));
  });

  it('packPagoPluxChoice', async () => {
    const assign = vi.fn();
    vi.stubGlobal('location', { ...window.location, assign });
    const calls = mockApi({});
    render(<BillingView initial={both({ packs: [pack] })} locale="es" paypalReturn={null} />);
    const dialog = await openPack();
    expect(dialog.getByRole('button', { name: 'Pagar con PayPal' })).toBeInTheDocument();
    expect(dialog.queryByText(/Te llevamos a PayPal/)).toBeNull();
    await userEvent.click(dialog.getByRole('button', { name: 'Pagar con PagoPlux' }));
    await waitFor(() => expect(assign).toHaveBeenCalledWith('/pagar?purpose=PACK&ref=AI_1000&return=%2Fadmin%2Fbilling'));
    expect(calls.some((c) => c.url.includes('packs/'))).toBe(false);
  });

  it('paypalPathUnchanged: with both enabled «Pagar con PayPal» still posts the checkout and goes to the approval URL', async () => {
    const assign = vi.fn();
    vi.stubGlobal('location', { ...window.location, assign });
    const calls = mockApi({
      'POST tenant/billing/checkout': () => Response.json({ subscriptionId: 'sub-9', approveUrl: 'https://paypal.test/approve/abc' }),
      'POST tenant/billing/packs/AI_1000/checkout': () => Response.json({ orderId: 'o-1', approveUrl: 'https://paypal.test/approve/pack' }),
    });
    const { unmount } = render(<BillingView initial={both({ packs: [pack] })} locale="es" paypalReturn={null} />);
    await userEvent.click((await openPlan()).getByRole('button', { name: 'Pagar con PayPal' }));
    await waitFor(() => expect(assign).toHaveBeenCalledWith('https://paypal.test/approve/abc'));
    expect(calls.find((c) => c.url === 'tenant/billing/checkout')?.body).toEqual({ planCode: 'BASIC', period: 'MONTHLY' });
    unmount();
    render(<BillingView initial={both({ packs: [pack] })} locale="es" paypalReturn={null} />);
    await userEvent.click((await openPack()).getByRole('button', { name: 'Pagar con PayPal' }));
    await waitFor(() => expect(assign).toHaveBeenCalledWith('https://paypal.test/approve/pack'));
  });

  it('a PayPal checkout refused over a prepaid PagoPlux period says until when it is paid instead of the generic 409', async () => {
    const assign = vi.fn();
    vi.stubGlobal('location', { ...window.location, assign });
    const refused = { status: 409, code: 'BILLING_STATE', detail: 'BILLING_STATE', reason: 'PAGOPLUX_PREPAID', periodEnd: '2026-12-01T12:00:00Z' };
    mockApi({
      [`GET ${previewUrl('PRO')}`]: () => Response.json({ upgrade: true, creditCents: 0, firstChargeAt: '2026-11-20T12:00:00Z' }),
      'POST tenant/billing/checkout': () => new Response(JSON.stringify(refused), { status: 409, headers: { 'content-type': 'application/problem+json' } }),
    });
    const prepaid = both({ ...paid({ current: sub({ source: 'PAGOPLUX', currentPeriodEnd: '2026-12-01T12:00:00Z' }) }), pagoPluxEnabled: true });
    render(<BillingView initial={prepaid} locale="es" paypalReturn={null} />);
    await userEvent.click((await openPlan('Pro')).getByRole('button', { name: 'Pagar con PayPal' }));
    const alert = await screen.findByRole('alert');
    expect(alert).toHaveTextContent('Tu plan actual está pagado con PagoPlux hasta el 1 dic 2026. Cámbialo a PayPal cuando venza o pide ayuda a soporte.');
    expect(alert).not.toHaveTextContent('cambio programado');
    expect(assign).not.toHaveBeenCalled();
  });

  it('with PagoPlux disabled the dialogs are the PayPal-only ones of always', async () => {
    mockApi({});
    render(<BillingView initial={{ ...freeOverview, packs: [pack] }} locale="es" paypalReturn={null} />);
    const plan = await openPlan();
    expect(plan.getByRole('button', { name: 'Continuar a PayPal' })).toBeInTheDocument();
    expect(plan.queryByRole('button', { name: /PagoPlux/ })).toBeNull();
    await userEvent.click(plan.getByRole('button', { name: 'Cancelar' }));
    await waitFor(() => expect(screen.queryByRole('alertdialog')).toBeNull());
    const packDialog = await openPack();
    expect(packDialog.getByRole('button', { name: 'Continuar a PayPal' })).toBeInTheDocument();
    expect(packDialog.getByText(/Te llevamos a PayPal/)).toBeInTheDocument();
    expect(packDialog.queryByRole('button', { name: /PagoPlux/ })).toBeNull();
  });

  it('onlyPagoPluxWhenPaypalNotConfigured', async () => {
    const assign = vi.fn();
    vi.stubGlobal('location', { ...window.location, assign });
    mockApi({});
    render(<BillingView initial={both({ paypalConfigured: false, packs: [pack] })} locale="es" paypalReturn={null} />);
    expect(screen.queryByText('Los cobros aún no están configurados en la plataforma.')).toBeNull();
    for (const b of screen.getAllByRole('button', { name: 'Elegir' })) expect(b).toBeEnabled();
    expect(screen.getByRole('button', { name: 'Comprar' })).toBeEnabled();
    const dialog = await openPlan();
    expect(dialog.getByRole('button', { name: 'Pagar con PagoPlux' })).toBeInTheDocument();
    expect(dialog.queryByRole('button', { name: /PayPal/ })).toBeNull();
    await userEvent.click(dialog.getByRole('button', { name: 'Pagar con PagoPlux' }));
    await waitFor(() => expect(assign).toHaveBeenCalledWith(PAGOPLUX_PLAN_URL));
  });

  it('with neither provider nothing can be bought and the platform message shows', () => {
    mockApi({});
    render(<BillingView initial={both({ paypalConfigured: false, pagoPluxEnabled: false, packs: [pack] })} locale="es" paypalReturn={null} />);
    expect(screen.getByText('Los cobros aún no están configurados en la plataforma.')).toBeInTheDocument();
    for (const b of screen.getAllByRole('button', { name: 'Elegir' })) expect(b).toBeDisabled();
    expect(screen.getByRole('button', { name: 'Comprar' })).toBeDisabled();
  });

  it('a PagoPlux plan shows its source, when it ends, and can be paid again', () => {
    mockApi({});
    const prepaid = both({ current: sub({ source: 'PAGOPLUX' }), entitlement: { ...paid().entitlement } });
    render(<BillingView initial={prepaid} locale="es" paypalReturn={null} />);
    expect(screen.getByText('PagoPlux', { selector: 'span' })).toBeInTheDocument();
    expect(screen.getByText(/Termina el/)).toBeInTheDocument();
    expect(screen.queryByText(/Se renueva el/)).toBeNull();
    expect(screen.getByText('Tu plan (PagoPlux)')).toBeInTheDocument();
    expect(within(screen.getByRole('heading', { name: 'Básico' }).closest('[data-plan]') as HTMLElement).getByRole('button', { name: 'Elegir' })).toBeEnabled();
  });

  it('pagoPluxHiddenWhileAPayPalPlanIsLive: with a live PayPal plan the plan dialog keeps only the PayPal action and its text', async () => {
    const preview = { upgrade: true, creditCents: 500, firstChargeAt: '2026-11-20T12:00:00Z' };
    mockApi({ [`GET ${previewUrl('PRO')}`]: () => Response.json(preview) });
    render(<BillingView initial={both({ ...paid(), pagoPluxEnabled: true })} locale="es" paypalReturn={null} />);
    const dialog = await openPlan('Pro');
    expect(dialog.getByRole('button', { name: 'Continuar a PayPal' })).toBeInTheDocument();
    expect(dialog.queryByRole('button', { name: /PagoPlux/ })).toBeNull();
    expect(dialog.queryByText(/por adelantado/)).toBeNull();
    expect(await dialog.findByText(/Lo que queda de tu plan actual/)).toBeInTheDocument();
  });

  it('pagoPluxHiddenWhileAPayPalPlanIsLive: also when that PayPal plan is already cancelled for the end of the period', async () => {
    mockApi({ [`GET ${previewUrl('PRO')}`]: () => Response.json({ upgrade: false, creditCents: 0, firstChargeAt: '2026-11-20T12:00:00Z' }) });
    render(<BillingView initial={both({ ...paid({ current: sub({ cancelAtPeriodEnd: true }) }), pagoPluxEnabled: true })} locale="es" paypalReturn={null} />);
    const dialog = await openPlan('Pro');
    expect(dialog.queryByRole('button', { name: /PagoPlux/ })).toBeNull();
    expect(dialog.getByRole('button', { name: 'Continuar a PayPal' })).toBeInTheDocument();
  });

  it('a live PayPal plan does not hide PagoPlux for packs (the backend does not block them)', async () => {
    mockApi({});
    render(<BillingView initial={both({ ...paid(), packs: [pack], pagoPluxEnabled: true })} locale="es" paypalReturn={null} />);
    const dialog = await openPack();
    expect(dialog.getByRole('button', { name: 'Pagar con PagoPlux' })).toBeInTheDocument();
    expect(dialog.getByRole('button', { name: 'Pagar con PayPal' })).toBeInTheDocument();
  });

  it.each<[string, Partial<BillingOverview> | null]>([
    ['no plan (free)', null],
    ['a coupon plan', { current: sub({ source: 'COUPON' }) }],
    ['an assigned plan', { current: sub({ source: 'MANUAL' }) }],
    ['a PagoPlux plan', { current: sub({ source: 'PAGOPLUX' }) }],
  ])('pagoPluxShownWhenNoLivePayPalPlan: with %s both actions are offered', async (_name, over) => {
    mockApi({ [`GET ${previewUrl('PRO')}`]: () => Response.json({ upgrade: false, creditCents: 0, firstChargeAt: '2026-11-20T12:00:00Z' }) });
    const initial = over ? both({ ...paid(over), pagoPluxEnabled: true }) : both();
    render(<BillingView initial={initial} locale="es" paypalReturn={null} />);
    const dialog = await openPlan('Pro');
    expect(dialog.getByRole('button', { name: 'Pagar con PagoPlux' })).toBeInTheDocument();
    expect(dialog.getByRole('button', { name: 'Pagar con PayPal' })).toBeInTheDocument();
  });

  it('with a live PayPal plan and no PayPal configured PagoPlux stays (there would be no action left)', async () => {
    mockApi({});
    render(<BillingView initial={both({ ...paid(), paypalConfigured: false, pagoPluxEnabled: true })} locale="es" paypalReturn={null} />);
    const dialog = await openPlan('Pro');
    expect(dialog.getByRole('button', { name: 'Pagar con PagoPlux' })).toBeInTheDocument();
    expect(dialog.queryByRole('button', { name: /PayPal/ })).toBeNull();
  });

  it('a double click on a PagoPlux action navigates once and the dialog stays busy while the browser leaves', async () => {
    const assign = vi.fn();
    vi.stubGlobal('location', { ...window.location, assign });
    mockApi({});
    render(<BillingView initial={both({ packs: [pack] })} locale="es" paypalReturn={null} />);
    const plan = await openPlan();
    const go = plan.getByRole('button', { name: 'Pagar con PagoPlux' });
    await userEvent.dblClick(go);
    expect(assign).toHaveBeenCalledTimes(1);
    expect(go).toBeDisabled();
    expect(plan.getByRole('button', { name: 'Pagar con PayPal' })).toBeDisabled();
    expect(plan.getByRole('button', { name: 'Cancelar' })).toBeDisabled();
  });

  it('a double click on the PagoPlux action of a pack navigates once', async () => {
    const assign = vi.fn();
    vi.stubGlobal('location', { ...window.location, assign });
    mockApi({});
    render(<BillingView initial={both({ packs: [pack] })} locale="es" paypalReturn={null} />);
    const dialog = await openPack();
    await userEvent.dblClick(dialog.getByRole('button', { name: 'Pagar con PagoPlux' }));
    expect(assign).toHaveBeenCalledTimes(1);
  });

  it('a PagoPlux credit in the history shows its source', () => {
    mockApi({});
    const credit = { id: 'c1', kind: 'AI' as const, units: 1000, source: 'PAGOPLUX' as const, reference: 'PAGOPLUX t-1', note: null, createdAt: '2026-10-01T00:00:00Z' };
    render(<BillingView initial={both({ packs: [pack], credits: [credit] })} locale="es" paypalReturn={null} />);
    expect(within(screen.getAllByRole('table')[0]!).getByText('PagoPlux')).toBeInTheDocument();
  });
});
