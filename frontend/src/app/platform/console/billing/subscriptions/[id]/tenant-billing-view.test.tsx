import type { BillingPlanView, PlatformSubscriptionView, TenantBillingDetail } from '@/lib/api/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, fireEvent, screen, userEvent, waitFor, within } from '@/test/render';
import { ENTITLEMENT_V2, PLAN_V2, quota } from '@/test/billing-fixtures';
import { TenantBillingView } from './tenant-billing-view';

const ID = '00000000-0000-4000-8000-0000000000a1';
const sub = (over: Partial<PlatformSubscriptionView>): PlatformSubscriptionView => ({
  id: 's1', planCode: 'BASIC', planName: 'Básico', period: 'MONTHLY', source: 'MANUAL', status: 'ACTIVE', effectiveFrom: '2026-10-01T00:00:00Z',
  currentPeriodStart: '2026-10-01T00:00:00Z', currentPeriodEnd: '2026-12-01T00:00:00Z', cancelAtPeriodEnd: false, note: 'Factura 0012',
  cancelRequestedAt: null, cancelOrigin: null, cancelReasonCode: null, cancelReasonText: null, ...over,
});
const base: TenantBillingDetail = {
  tenant: { tenant: { tenantId: ID, slug: 'instituto-a', name: 'Instituto A', planCode: 'BASIC', period: 'MONTHLY', source: 'MANUAL', status: 'ACTIVE',
    currentPeriodEnd: '2026-12-01T00:00:00Z', cancelAtPeriodEnd: false, maxUsers: 25 }, usedUsers: 4, exempt: false },
  current: sub({}),
  scheduled: null,
  history: [sub({}), sub({ id: 's0', planCode: 'FREE', planName: 'Gratuito', source: 'PAYPAL', status: 'EXPIRED', note: null, effectiveFrom: '2026-01-01T00:00:00Z', currentPeriodEnd: '2026-09-30T00:00:00Z' })],
  payments: [{ id: 'pay1', tenantId: ID, tenantSlug: 'instituto-a', planCode: 'BASIC', amountCents: 2000, status: 'COMPLETED', paidAt: '2026-10-02T10:00:00Z', refundedAt: null }],
  entitlement: { planCode: 'BASIC', kind: 'TIERED', maxUsers: 25, usedUsers: 4, aiEnabled: true, sellingEnabled: true, status: 'ACTIVE', periodEnd: '2026-12-01T00:00:00Z', cancelAtPeriodEnd: false, ...ENTITLEMENT_V2, quotas: { ...ENTITLEMENT_V2.quotas, aiCalls: quota(1000, 120, 50) } },
  exemptionNote: null,
  credits: [],
};
const plan = (over: Partial<BillingPlanView>): BillingPlanView => ({
  id: 'p', code: 'BASIC', name: 'Básico', kind: 'TIERED', maxUsers: 25, monthlyPriceCents: 2000, annualPriceCents: 20400, annualAllowed: true, active: true, sortOrder: 1,
  description: null, paypalMonthlyReady: true, paypalAnnualReady: true, ...PLAN_V2, ...over,
});
const PLANS = [
  plan({ id: 'p0', code: 'FREE', name: 'Gratuito', kind: 'FREE', monthlyPriceCents: 0, annualPriceCents: 0 }),
  plan({}),
  plan({ id: 'p2', code: 'PRO', name: 'Profesional', monthlyPriceCents: 5000, annualAllowed: false }),
  plan({ id: 'p3', code: 'OLD', name: 'Antiguo', active: false }),
];

const problem = (status: number, code: string, detail = '') => Response.json({ status, code, detail }, { status, headers: { 'content-type': 'application/problem+json' } });
interface Call { url: string; method: string; body: Record<string, unknown> | null }
let calls: Call[];
const writes = () => calls.filter((c) => c.method !== 'GET');

function mockApi(onWrite?: (c: Call) => Response) {
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const method = init?.method ?? 'GET';
    const call = { url: String(input), method, body: init?.body ? JSON.parse(String(init.body)) : null };
    calls.push(call);
    if (method !== 'GET' && onWrite) return onWrite(call);
    if (method === 'DELETE') return Response.json({ ...base, current: null });
    if (method === 'POST') return Response.json({ ...base, current: sub({ planCode: 'PRO', planName: 'Profesional' }) });
    return Response.json(base);
  });
}

async function openGrant() {
  await userEvent.click(screen.getByRole('button', { name: 'Asignar plan' }));
  return screen.findByRole('dialog');
}

describe('TenantBillingView', () => {
  beforeEach(() => { vi.restoreAllMocks(); calls = []; mockApi(); });

  it('shows the current plan, the history and the payments', async () => {
    const { container } = render(<TenantBillingView tenantId={ID} initial={base} plans={PLANS} />);
    expect(screen.getByRole('heading', { level: 1, name: 'Instituto A' })).toBeInTheDocument();
    expect(screen.getByRole('link', { name: /Ver institución/ })).toHaveAttribute('href', `/console/tenants/${ID}`);
    const current = screen.getByRole('region', { name: 'Plan actual' });
    expect(within(current).getByText('Básico')).toBeInTheDocument();
    expect(within(current).getByText('Manual')).toBeInTheDocument();
    expect(within(current).getByText('4/25')).toBeInTheDocument();
    expect(within(current).getByText('Factura 0012')).toBeInTheDocument();
    expect(screen.getByRole('region', { name: 'Programado' })).toHaveTextContent('No hay ningún cambio de plan programado');
    expect(within(screen.getByRole('region', { name: 'Historial' })).getAllByRole('row')).toHaveLength(3);
    expect(within(screen.getByRole('region', { name: 'Pagos' })).getByText('Cobrado')).toBeInTheDocument();
    await expectNoA11yViolations(container);
  });

  it('shows who cancelled the plan and why, and nothing when it was not cancelled', () => {
    const first = render(<TenantBillingView tenantId={ID} initial={base} plans={PLANS} />);
    expect(screen.queryByText('Baja pedida')).toBeNull();
    first.unmount();
    render(<TenantBillingView tenantId={ID} initial={{ ...base, current: sub({ cancelAtPeriodEnd: true, cancelRequestedAt: '2026-11-05T10:00:00Z', cancelOrigin: 'TENANT_SUSPENDED',
      cancelReasonCode: 'PRICE', cancelReasonText: 'Muy caro para nosotros' }) }} plans={PLANS} />);
    expect(screen.getByText('Baja pedida')).toBeInTheDocument();
    expect(screen.getByText(/5 nov 2026/)).toBeInTheDocument();
    expect(screen.getByText('La institución fue suspendida')).toBeInTheDocument();
    expect(screen.getByText('El precio')).toBeInTheDocument();
    expect(screen.getByText('Muy caro para nosotros')).toBeInTheDocument();
  });

  it('shows the scheduled change when there is one', () => {
    render(<TenantBillingView tenantId={ID} initial={{ ...base, scheduled: sub({ id: 's2', planCode: 'PRO', planName: 'Profesional', status: 'ACTIVE', effectiveFrom: '2026-12-01T00:00:00Z' }) }} plans={PLANS} />);
    expect(within(screen.getByRole('region', { name: 'Programado' })).getByText('Profesional')).toBeInTheDocument();
  });

  it('grants a plan with the plan, the period, the end instant in UTC and the note', async () => {
    render(<TenantBillingView tenantId={ID} initial={base} plans={PLANS} />);
    const dialog = await openGrant();
    expect(within(dialog).getByText('Si hay una suscripción de PayPal vigente se cancelará en PayPal antes de aplicar este plan.')).toBeInTheDocument();
    await userEvent.click(within(dialog).getByRole('combobox', { name: 'Plan' }));
    // FREE y los planes inactivos no se pueden asignar.
    expect(screen.queryByRole('option', { name: /Gratuito/ })).toBeNull();
    expect(screen.queryByRole('option', { name: /Antiguo/ })).toBeNull();
    await userEvent.click(await screen.findByRole('option', { name: /Básico/ }));
    fireEvent.change(within(dialog).getByLabelText(/Vigente hasta/), { target: { value: '2099-01-15T10:30' } });
    await userEvent.type(within(dialog).getByLabelText(/Nota interna/), 'Factura 0099');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Asignar plan' }));
    await waitFor(() => expect(writes()).toHaveLength(1));
    expect(writes()[0]).toEqual({
      url: `/bff/platform/billing/tenants/${ID}/subscription`, method: 'POST',
      body: { planCode: 'BASIC', period: 'MONTHLY', periodEnd: new Date('2099-01-15T10:30').toISOString(), note: 'Factura 0099' },
    });
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    expect(await screen.findByText('Plan asignado')).toBeInTheDocument();
  });

  it('does not allow the annual period for a monthly-only plan', async () => {
    render(<TenantBillingView tenantId={ID} initial={base} plans={PLANS} />);
    const dialog = await openGrant();
    await userEvent.click(within(dialog).getByRole('combobox', { name: 'Plan' }));
    await userEvent.click(await screen.findByRole('option', { name: /Profesional/ }));
    await userEvent.click(within(dialog).getByRole('combobox', { name: 'Periodo' }));
    expect(await screen.findByRole('option', { name: /Anual/ })).toHaveAttribute('aria-disabled', 'true');
  });

  it('rejects a past end date and a missing plan without calling the API', async () => {
    render(<TenantBillingView tenantId={ID} initial={base} plans={PLANS} />);
    const dialog = await openGrant();
    await userEvent.click(within(dialog).getByRole('button', { name: 'Asignar plan' }));
    expect(await within(dialog).findByText('Elige un plan.')).toBeInTheDocument();
    await userEvent.click(within(dialog).getByRole('combobox', { name: 'Plan' }));
    await userEvent.click(await screen.findByRole('option', { name: /Básico/ }));
    fireEvent.change(within(dialog).getByLabelText(/Vigente hasta/), { target: { value: '2001-01-01T10:00' } });
    await userEvent.click(within(dialog).getByRole('button', { name: 'Asignar plan' }));
    expect(await within(dialog).findByText('La fecha de fin debe ser futura.')).toBeInTheDocument();
    expect(writes()).toHaveLength(0);
  });

  it('does not blame PayPal when the server is busy (503 SERVICE_BUSY)', async () => {
    mockApi(() => problem(503, 'SERVICE_BUSY', 'El servicio está atendiendo muchas solicitudes.'));
    render(<TenantBillingView tenantId={ID} initial={base} plans={PLANS} />);
    const dialog = await openGrant();
    await userEvent.click(within(dialog).getByRole('combobox', { name: 'Plan' }));
    await userEvent.click(await screen.findByRole('option', { name: /Básico/ }));
    fireEvent.change(within(dialog).getByLabelText(/Vigente hasta/), { target: { value: '2099-01-15T10:30' } });
    await userEvent.click(within(dialog).getByRole('button', { name: 'Asignar plan' }));
    expect(await within(dialog).findByText(/El servicio está atendiendo muchas solicitudes/)).toBeInTheDocument();
    expect(within(dialog).queryByText(/No se pudo cancelar la suscripción de PayPal/)).not.toBeInTheDocument();
  });

  it.each([
    [422, 'VALIDATION', 'No se pudo asignar el plan'],
    [502, 'PAYPAL_ERROR', 'No se pudo cancelar la suscripción de PayPal'],
    [404, 'NOT_FOUND', 'La institución ya no existe'],
  ])('maps a %i response to a message and keeps the dialog open', async (status, code, text) => {
    mockApi(() => problem(status, code));
    render(<TenantBillingView tenantId={ID} initial={base} plans={PLANS} />);
    const dialog = await openGrant();
    await userEvent.click(within(dialog).getByRole('combobox', { name: 'Plan' }));
    await userEvent.click(await screen.findByRole('option', { name: /Básico/ }));
    fireEvent.change(within(dialog).getByLabelText(/Vigente hasta/), { target: { value: '2099-01-15T10:30' } });
    await userEvent.click(within(dialog).getByRole('button', { name: 'Asignar plan' }));
    expect(await within(dialog).findByText(new RegExp(text))).toBeInTheDocument();
    expect(screen.getByRole('dialog')).toBeInTheDocument();
  });

  it('revokes the manual plan after confirming', async () => {
    render(<TenantBillingView tenantId={ID} initial={base} plans={PLANS} />);
    await userEvent.click(screen.getByRole('button', { name: 'Retirar plan manual' }));
    const dialog = await screen.findByRole('alertdialog');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Retirar plan' }));
    await waitFor(() => expect(writes()).toHaveLength(1));
    expect(writes()[0]).toMatchObject({ url: `/bff/platform/billing/tenants/${ID}/subscription`, method: 'DELETE' });
    await waitFor(() => expect(screen.queryByRole('alertdialog')).toBeNull());
    expect(await screen.findByText('Plan manual retirado')).toBeInTheDocument();
  });

  it('does not offer to revoke a PayPal subscription', () => {
    render(<TenantBillingView tenantId={ID} initial={{ ...base, current: sub({ source: 'PAYPAL', note: null }) }} plans={PLANS} />);
    expect(screen.queryByRole('button', { name: 'Retirar plan manual' })).toBeNull();
  });

  it('maps a 409 on revoke to the no-manual-plan message', async () => {
    mockApi(() => problem(409, 'BILLING_STATE'));
    render(<TenantBillingView tenantId={ID} initial={base} plans={PLANS} />);
    await userEvent.click(screen.getByRole('button', { name: 'Retirar plan manual' }));
    await userEvent.click(within(await screen.findByRole('alertdialog')).getByRole('button', { name: 'Retirar plan' }));
    expect(await screen.findByText('No hay ningún plan manual vigente que retirar.')).toBeInTheDocument();
  });

  describe('ledger adjustment', () => {
    it('opens the dialog, requires a note and refreshes the shown balance on confirm', async () => {
      mockApi((c) => (c.url.endsWith('/ledger-adjustments')
        ? Response.json({ id: 'e1', availableCents: 1500, pendingCents: 300 }, { status: 201 }) : Response.json(base)));
      render(<TenantBillingView tenantId={ID} initial={base} plans={PLANS} />);
      await userEvent.click(screen.getByRole('button', { name: 'Registrar ajuste' }));
      const dialog = await screen.findByRole('dialog');
      await userEvent.type(within(dialog).getByLabelText(/Importe/), '-25.50');
      await userEvent.click(within(dialog).getByRole('button', { name: 'Registrar ajuste' }));
      expect(await within(dialog).findByText('Escribe la nota del ajuste.')).toBeInTheDocument();
      expect(writes()).toHaveLength(0);
      await userEvent.type(within(dialog).getByLabelText(/Nota/), 'Cobro duplicado');
      await userEvent.click(within(dialog).getByRole('button', { name: 'Registrar ajuste' }));
      await waitFor(() => expect(writes()).toHaveLength(1));
      expect(writes()[0]).toEqual({ url: `/bff/platform/billing/tenants/${ID}/ledger-adjustments`, method: 'POST', body: { amountCents: -2550, note: 'Cobro duplicado' } });
      await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
      const balance = screen.getByRole('region', { name: 'Libro mayor' });
      expect(balance).toHaveTextContent(/15,00/);
      expect(balance).toHaveTextContent(/3,00/);
    });

    it('rejects a zero or malformed amount without calling the API', async () => {
      render(<TenantBillingView tenantId={ID} initial={base} plans={PLANS} />);
      await userEvent.click(screen.getByRole('button', { name: 'Registrar ajuste' }));
      const dialog = await screen.findByRole('dialog');
      await userEvent.type(within(dialog).getByLabelText(/Nota/), 'x');
      await userEvent.type(within(dialog).getByLabelText(/Importe/), '0');
      await userEvent.click(within(dialog).getByRole('button', { name: 'Registrar ajuste' }));
      expect(await within(dialog).findByText(/Indica un importe en dólares/)).toBeInTheDocument();
      expect(writes()).toHaveLength(0);
    });

    it('uses a single-line note input and shows a field message when the server rejects the note', async () => {
      mockApi(() => Response.json({ status: 422, code: 'VALIDATION', field: 'note' }, { status: 422, headers: { 'content-type': 'application/problem+json' } }));
      render(<TenantBillingView tenantId={ID} initial={base} plans={PLANS} />);
      await userEvent.click(screen.getByRole('button', { name: 'Registrar ajuste' }));
      const dialog = await screen.findByRole('dialog');
      const note = within(dialog).getByLabelText(/Nota/);
      expect(note.tagName).toBe('INPUT');
      await userEvent.type(within(dialog).getByLabelText(/Importe/), '10');
      await userEvent.type(note, 'Motivo');
      await userEvent.click(within(dialog).getByRole('button', { name: 'Registrar ajuste' }));
      expect(await within(dialog).findByText(/una sola línea/)).toBeInTheDocument();
      expect(screen.getByRole('dialog')).toBeInTheDocument();
    });
  });
});
