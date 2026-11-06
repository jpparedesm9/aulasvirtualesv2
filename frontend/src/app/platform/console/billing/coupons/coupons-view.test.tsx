import type { BillingPlanView, CouponView } from '@/lib/api/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, fireEvent, screen, userEvent, waitFor, within } from '@/test/render';
import { PLAN_V2 } from '@/test/billing-fixtures';
import { CouponsView } from './coupons-view';

const plan = (over: Partial<BillingPlanView>): BillingPlanView => ({
  id: 'p', code: 'BASIC', name: 'Básico', kind: 'TIERED', maxUsers: 25, monthlyPriceCents: 2000, annualPriceCents: 20400, annualAllowed: true, active: true, sortOrder: 1,
  description: null, paypalMonthlyReady: true, paypalAnnualReady: true, ...PLAN_V2, ...over,
});
const PLANS = [
  plan({ id: 'p0', code: 'FREE', name: 'Gratuito', kind: 'FREE', monthlyPriceCents: 0, annualPriceCents: 0 }),
  plan({}),
  plan({ id: 'p2', code: 'PRO', name: 'Profesional', monthlyPriceCents: 5000, annualAllowed: false }),
];
const coupon = (over: Partial<CouponView>): CouponView => ({
  id: 'c1', code: 'ABCD1234', planCode: 'BASIC', period: 'ANNUAL', maxRedemptions: 10, redeemedCount: 3, expiresAt: '2099-01-01T00:00:00Z', active: true, note: 'Alianza X',
  createdAt: '2026-10-01T00:00:00Z', grantDays: null, recipientEmail: null, sentAt: null, batchId: null, ...over,
});
const COUPONS = [
  coupon({}),
  coupon({ id: 'c2', code: 'ZZZZ9999', planCode: 'PRO', period: 'MONTHLY', maxRedemptions: 1, redeemedCount: 1, expiresAt: null, active: false, note: null }),
  coupon({ id: 'c3', code: 'MAIL00000001', planCode: 'BASIC', period: 'MONTHLY', maxRedemptions: 1, redeemedCount: 0, expiresAt: null, note: null, grantDays: 30, recipientEmail: 'ana@demo.test', sentAt: null, batchId: 'b1' }),
];
const batchResult = { batchId: 'b2', created: 2, sent: 1, failed: ['luis@demo.test'], invalid: ['nada'], coupons: [] };

interface Call { url: string; method: string; body: Record<string, unknown> | null }
let calls: Call[];
const writes = () => calls.filter((c) => c.method !== 'GET');
const problem = (status: number, code: string, detail = '') => Response.json({ status, code, detail }, { status, headers: { 'content-type': 'application/problem+json' } });

function mockApi(onWrite?: (c: Call) => Response) {
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const method = init?.method ?? 'GET';
    const call = { url: String(input), method, body: init?.body ? JSON.parse(String(init.body)) : null };
    calls.push(call);
    if (method !== 'GET' && onWrite) return onWrite(call);
    if (method === 'POST' && call.url.endsWith('/coupons/send')) return Response.json(batchResult);
    if (method === 'POST' && call.url.endsWith('/send')) return Response.json({ ...COUPONS[2]!, sentAt: '2026-11-06T10:00:00Z' });
    if (method === 'POST') return Response.json(coupon({ id: 'c4', code: 'GENERADO2026', planCode: 'BASIC', period: 'MONTHLY', maxRedemptions: 5, redeemedCount: 0, expiresAt: null, note: null }), { status: 201 });
    if (method === 'PATCH') return Response.json({ ...COUPONS[0]!, ...call.body });
    return Response.json(COUPONS);
  });
}

describe('CouponsView', () => {
  beforeEach(() => { vi.restoreAllMocks(); calls = []; mockApi(); });

  it('lists the coupons with redeemed/max, plan, period and expiry', async () => {
    const { container } = render(<CouponsView initialCoupons={COUPONS} plans={PLANS} />);
    const a = screen.getByRole('row', { name: /ABCD1234/ });
    expect(within(a).getByText('3/10')).toBeInTheDocument();
    expect(within(a).getByText('BASIC')).toBeInTheDocument();
    expect(within(a).getByText('Anual')).toBeInTheDocument();
    expect(within(a).getByText('Alianza X')).toBeInTheDocument();
    expect(within(screen.getByRole('row', { name: /ZZZZ9999/ })).getByText('Sin caducidad')).toBeInTheDocument();
    expect(within(a).getByRole('switch', { name: /ABCD1234/ })).toBeChecked();
    expect(within(screen.getByRole('row', { name: /ZZZZ9999/ })).getByRole('switch', { name: /ZZZZ9999/ })).not.toBeChecked();
    await expectNoA11yViolations(container);
  });

  it('creates a coupon without code and shows the generated one with a copy field', async () => {
    render(<CouponsView initialCoupons={COUPONS} plans={PLANS} />);
    const form = screen.getByRole('form', { name: 'Nuevo cupón' });
    await userEvent.click(within(form).getByRole('combobox', { name: 'Plan' }));
    // FREE no admite cupones.
    expect(screen.queryByRole('option', { name: /Gratuito/ })).toBeNull();
    await userEvent.click(await screen.findByRole('option', { name: /Básico/ }));
    const max = within(form).getByLabelText(/Canjes máximos/);
    await userEvent.clear(max);
    await userEvent.type(max, '5');
    await userEvent.click(within(form).getByRole('button', { name: 'Crear cupón' }));
    await waitFor(() => expect(writes()).toHaveLength(1));
    expect(writes()[0]).toEqual({ url: '/bff/platform/billing/coupons', method: 'POST', body: { planCode: 'BASIC', period: 'MONTHLY', maxRedemptions: 5 } });
    const alert = await screen.findByText('Cupón creado');
    const box = alert.closest('[role="status"]') as HTMLElement;
    expect(within(box).getByText('GENERADO2026')).toBeInTheDocument();
    expect(within(box).getByRole('button', { name: 'Copiar' })).toBeInTheDocument();
  });

  it('sends the typed code, the expiry as UTC and the note', async () => {
    render(<CouponsView initialCoupons={COUPONS} plans={PLANS} />);
    const form = screen.getByRole('form', { name: 'Nuevo cupón' });
    await userEvent.type(within(form).getByLabelText(/^Código/), 'VERANO2027');
    await userEvent.click(within(form).getByRole('combobox', { name: 'Plan' }));
    await userEvent.click(await screen.findByRole('option', { name: /Básico/ }));
    await userEvent.click(within(form).getByRole('combobox', { name: 'Periodo' }));
    await userEvent.click(await screen.findByRole('option', { name: /Anual/ }));
    fireEvent.change(within(form).getByLabelText(/^Caduca/), { target: { value: '2099-06-30T12:00' } });
    await userEvent.type(within(form).getByLabelText(/^Nota/), 'Campaña verano');
    await userEvent.click(within(form).getByRole('button', { name: 'Crear cupón' }));
    await waitFor(() => expect(writes()).toHaveLength(1));
    expect(writes()[0]!.body).toEqual({
      code: 'VERANO2027', planCode: 'BASIC', period: 'ANNUAL', maxRedemptions: 1, expiresAt: new Date('2099-06-30T12:00').toISOString(), note: 'Campaña verano',
    });
  });

  it('rejects a malformed code and a missing plan without calling the API', async () => {
    render(<CouponsView initialCoupons={COUPONS} plans={PLANS} />);
    const form = screen.getByRole('form', { name: 'Nuevo cupón' });
    await userEvent.type(within(form).getByLabelText(/^Código/), 'corto');
    await userEvent.click(within(form).getByRole('button', { name: 'Crear cupón' }));
    expect(await within(form).findByText(/de 8 a 24 caracteres/)).toBeInTheDocument();
    expect(within(form).getByText('Elige un plan.')).toBeInTheDocument();
    expect(writes()).toHaveLength(0);
  });

  it('disables the annual period for a plan that is monthly only', async () => {
    render(<CouponsView initialCoupons={COUPONS} plans={PLANS} />);
    const form = screen.getByRole('form', { name: 'Nuevo cupón' });
    await userEvent.click(within(form).getByRole('combobox', { name: 'Plan' }));
    await userEvent.click(await screen.findByRole('option', { name: /Profesional/ }));
    await userEvent.click(within(form).getByRole('combobox', { name: 'Periodo' }));
    expect(await screen.findByRole('option', { name: /Anual/ })).toHaveAttribute('aria-disabled', 'true');
  });

  it('deactivates a coupon with a PATCH', async () => {
    render(<CouponsView initialCoupons={COUPONS} plans={PLANS} />);
    await userEvent.click(within(screen.getByRole('row', { name: /ABCD1234/ })).getByRole('switch', { name: /ABCD1234/ }));
    await waitFor(() => expect(writes()).toHaveLength(1));
    expect(writes()[0]).toEqual({ url: '/bff/platform/billing/coupons/c1', method: 'PATCH', body: { active: false } });
  });

  it('shows a message when the backend refuses the coupon', async () => {
    mockApi(() => problem(422, 'COUPON_INVALID', 'Plan no válido'));
    render(<CouponsView initialCoupons={COUPONS} plans={PLANS} />);
    const form = screen.getByRole('form', { name: 'Nuevo cupón' });
    await userEvent.click(within(form).getByRole('combobox', { name: 'Plan' }));
    await userEvent.click(await screen.findByRole('option', { name: /Básico/ }));
    await userEvent.click(within(form).getByRole('button', { name: 'Crear cupón' }));
    expect(await within(form).findByText('Plan no válido')).toBeInTheDocument();
  });

  it('shows the empty state without coupons', () => {
    render(<CouponsView initialCoupons={[]} plans={PLANS} />);
    expect(screen.getByText('Aún no hay cupones')).toBeInTheDocument();
  });

  it('sends a coupon per email with the trial length, the message and the language', async () => {
    render(<CouponsView initialCoupons={COUPONS} plans={PLANS} />);
    const form = screen.getByRole('form', { name: 'Enviar cupones por correo' });
    await userEvent.type(within(form).getByLabelText(/^Correos/), 'ana@demo.test, luis@demo.test\nnada');
    await userEvent.click(within(form).getByRole('combobox', { name: 'Plan' }));
    await userEvent.click(await screen.findByRole('option', { name: /Básico/ }));
    const days = within(form).getByLabelText(/Duración de la prueba/);
    await userEvent.clear(days);
    await userEvent.type(days, '45');
    await userEvent.type(within(form).getByLabelText(/^Mensaje/), 'Pruébala con tu equipo');
    await userEvent.click(within(form).getByRole('button', { name: 'Enviar cupones' }));
    await waitFor(() => expect(writes()).toHaveLength(1));
    expect(writes()[0]).toEqual({ url: '/bff/platform/billing/coupons/send', method: 'POST', body: { emails: ['ana@demo.test', 'luis@demo.test', 'nada'], planCode: 'BASIC', period: 'MONTHLY', grantDays: 45, locale: 'es', message: 'Pruébala con tu equipo' } });
    expect(await screen.findByText('1 de 2 correos enviados.')).toBeInTheDocument();
    expect(screen.getByText(/No se pudo enviar a: luis@demo.test/)).toBeInTheDocument();
    expect(screen.getByText(/Correos no válidos, ignorados: nada/)).toBeInTheDocument();
  });

  it('requires at least one email and a plan before sending', async () => {
    render(<CouponsView initialCoupons={COUPONS} plans={PLANS} />);
    const form = screen.getByRole('form', { name: 'Enviar cupones por correo' });
    await userEvent.click(within(form).getByRole('button', { name: 'Enviar cupones' }));
    expect(await within(form).findByText('Indica al menos un correo.')).toBeInTheDocument();
    expect(within(form).getByText('Elige un plan.')).toBeInTheDocument();
    expect(writes()).toHaveLength(0);
  });

  it('shows the recipient, the duration in days and resends an unsent invitation', async () => {
    render(<CouponsView initialCoupons={COUPONS} plans={PLANS} />);
    const row = screen.getByRole('row', { name: /MAIL00000001/ });
    expect(within(row).getByText('ana@demo.test')).toBeInTheDocument();
    expect(within(row).getByText('Sin enviar')).toBeInTheDocument();
    expect(within(row).getByText('30 días')).toBeInTheDocument();
    expect(within(screen.getByRole('row', { name: /ABCD1234/ })).getByText('Anual')).toBeInTheDocument();
    await userEvent.click(within(row).getByRole('button', { name: 'Reenviar el correo a ana@demo.test' }));
    await waitFor(() => expect(writes()).toHaveLength(1));
    expect(writes()[0]).toEqual({ url: '/bff/platform/billing/coupons/c3/send', method: 'POST', body: {} });
    expect(await screen.findByText('Correo reenviado')).toBeInTheDocument();
  });

  it('sends the optional duration in days of a manual coupon', async () => {
    render(<CouponsView initialCoupons={COUPONS} plans={PLANS} />);
    const form = screen.getByRole('form', { name: 'Nuevo cupón' });
    await userEvent.click(within(form).getByRole('combobox', { name: 'Plan' }));
    await userEvent.click(await screen.findByRole('option', { name: /Básico/ }));
    await userEvent.type(within(form).getByLabelText(/^Duración \(días\)/), '15');
    await userEvent.click(within(form).getByRole('button', { name: 'Crear cupón' }));
    await waitFor(() => expect(writes()).toHaveLength(1));
    expect(writes()[0]!.body).toEqual({ planCode: 'BASIC', period: 'MONTHLY', maxRedemptions: 1, grantDays: 15 });
  });
});
