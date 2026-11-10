import type { BillingPlanView, BillingSettingsView } from '@/lib/api/types';
import { formatUsd } from '@/lib/billing/money';

/** `Intl` separa el símbolo con un espacio duro; el DOM de Testing Library lo normaliza a un espacio normal. */
const usd = (cents: number) => formatUsd(cents, 'es').replace(/\s/g, ' ');
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { PLAN_V2 } from '@/test/billing-fixtures';
import { PlansView } from './plans-view';

const plan = (over: Partial<BillingPlanView>): BillingPlanView => ({
  id: 'p-basic', code: 'BASIC', name: 'Básico', kind: 'TIERED', maxUsers: 25, monthlyPriceCents: 2000, annualPriceCents: 20400, annualAllowed: true,
  active: true, sortOrder: 10, description: null, paypalMonthlyReady: true, paypalAnnualReady: false, ...PLAN_V2, ...over,
});
const FREE = plan({ id: 'p-free', code: 'FREE', name: 'Gratuito', kind: 'FREE', maxUsers: 5, monthlyPriceCents: 0, annualPriceCents: 0, annualAllowed: false, sortOrder: 0 });
const BASIC = plan({});
const COMMUNITY = plan({ id: 'p-com', code: 'COMUNIDAD', name: 'Comunidad', kind: 'COMMUNITY', maxUsers: null, monthlyPriceCents: 9900, annualPriceCents: 100980, sortOrder: 20 });
const settings: BillingSettingsView = { annualDiscountPct: 17, annualFreeMonths: 2, graceDays: 7, salesContactUrl: 'https://ventas.example.com', withdrawalCommissionPct: 5, withdrawalMinCents: 2000, contactEmail: null, holdDays: 7 };

interface Call { url: string; method: string; body: Record<string, unknown> | null }
let calls: Call[];

function mockApi() {
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const method = init?.method ?? 'GET';
    calls.push({ url: String(input), method, body: init?.body ? JSON.parse(String(init.body)) : null });
    const url = String(input);
    if (method === 'PATCH') return Response.json({ ...BASIC, ...JSON.parse(String(init?.body)) });
    if (method === 'POST') return Response.json({ ...BASIC, id: 'p-new' }, { status: 201 });
    if (method === 'PUT') return Response.json({ ...settings, ...JSON.parse(String(init?.body)) });
    if (url.endsWith('/settings')) return Response.json(settings);
    return Response.json([FREE, BASIC, COMMUNITY]);
  });
}
const writes = () => calls.filter((c) => c.method !== 'GET');

describe('PlansView', () => {
  beforeEach(() => { vi.restoreAllMocks(); calls = []; mockApi(); });

  it('lists the plans with monthly and computed annual price', async () => {
    const { container } = render(<PlansView initialPlans={[FREE, BASIC, COMMUNITY]} initialSettings={settings} />);
    const row = screen.getByRole('row', { name: /BASIC/ });
    expect(within(row).getByText(usd(2000))).toBeInTheDocument();
    expect(within(row).getByText(usd(20400))).toBeInTheDocument();
    expect(within(row).getByText('25')).toBeInTheDocument();
    expect(within(screen.getByRole('row', { name: /COMUNIDAD/ })).getByText('Ilimitados')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /Nuevo plan/ })).toBeInTheDocument();
    await expectNoA11yViolations(container);
  });

  it('sends only the changed price in cents and warns that PayPal plans are recreated', async () => {
    render(<PlansView initialPlans={[FREE, BASIC, COMMUNITY]} initialSettings={settings} />);
    await userEvent.click(within(screen.getByRole('row', { name: /BASIC/ })).getByRole('button', { name: /Editar/ }));
    const dialog = await screen.findByRole('dialog');
    expect(within(dialog).getByText(/Al cambiar el precio, los planes de PayPal se vuelven a crear en el próximo pago\. Las suscripciones ya activas conservan su precio\./)).toBeInTheDocument();
    const price = within(dialog).getByLabelText(/Precio mensual/);
    await userEvent.clear(price);
    await userEvent.type(price, '25');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(writes()).toHaveLength(1));
    expect(writes()[0]).toMatchObject({ url: '/bff/platform/billing/plans/p-basic', method: 'PATCH', body: { monthlyPriceCents: 2500 } });
    expect(Object.keys(writes()[0]!.body!)).toEqual(['monthlyPriceCents']);
    expect(await screen.findByText(/Los planes de PayPal se volverán a crear en el próximo pago/)).toBeInTheDocument();
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
  });

  it('keeps the annual price read-only', async () => {
    render(<PlansView initialPlans={[FREE, BASIC, COMMUNITY]} initialSettings={settings} />);
    await userEvent.click(within(screen.getByRole('row', { name: /BASIC/ })).getByRole('button', { name: /Editar/ }));
    expect(within(await screen.findByRole('dialog')).getByLabelText(/Precio anual/)).toHaveAttribute('readonly');
  });

  it('has no active switch nor editable price on the FREE plan', async () => {
    render(<PlansView initialPlans={[FREE, BASIC, COMMUNITY]} initialSettings={settings} />);
    await userEvent.click(within(screen.getByRole('row', { name: /FREE/ })).getByRole('button', { name: /Editar/ }));
    const dialog = await screen.findByRole('dialog');
    expect(within(dialog).queryByRole('switch')).toBeNull();
    expect(within(dialog).getByLabelText(/Precio mensual/)).toBeDisabled();
    await userEvent.click(within(dialog).getByRole('button', { name: 'Cancelar' }));
    await userEvent.click(within(screen.getByRole('row', { name: /BASIC/ })).getByRole('button', { name: /Editar/ }));
    expect(within(await screen.findByRole('dialog')).getByRole('switch', { name: 'Activo' })).toBeChecked();
  });

  it('rejects a lowercase code on create and does not call the API', async () => {
    render(<PlansView initialPlans={[FREE, BASIC]} initialSettings={settings} />);
    await userEvent.click(screen.getByRole('button', { name: /Nuevo plan/ }));
    const dialog = await screen.findByRole('dialog');
    await userEvent.type(within(dialog).getByLabelText(/^Código/), 'pro_50');
    await userEvent.type(within(dialog).getByLabelText(/^Nombre/), 'Pro 50');
    await userEvent.type(within(dialog).getByLabelText(/Usuarios activos al mes/), '50');
    await userEvent.clear(within(dialog).getByLabelText(/Precio mensual/));
    await userEvent.type(within(dialog).getByLabelText(/Precio mensual/), '40');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Guardar' }));
    expect(await within(dialog).findByText(/empezando por una letra \(de 2 a 32 caracteres\)/)).toBeInTheDocument();
    expect(writes()).toHaveLength(0);
  });

  it('creates a tiered plan with the price in cents', async () => {
    render(<PlansView initialPlans={[FREE, BASIC]} initialSettings={settings} />);
    await userEvent.click(screen.getByRole('button', { name: /Nuevo plan/ }));
    const dialog = await screen.findByRole('dialog');
    await userEvent.type(within(dialog).getByLabelText(/^Código/), 'PRO_50');
    await userEvent.type(within(dialog).getByLabelText(/^Nombre/), 'Pro 50');
    await userEvent.type(within(dialog).getByLabelText(/Usuarios activos al mes/), '50');
    await userEvent.type(within(dialog).getByLabelText(/^Consultas de IA/), '500');
    await userEvent.type(within(dialog).getByLabelText(/Comisión por venta \(%\)/), '6');
    await userEvent.clear(within(dialog).getByLabelText(/Precio mensual/));
    await userEvent.type(within(dialog).getByLabelText(/Precio mensual/), '39.9');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(writes()).toHaveLength(1));
    expect(writes()[0]).toMatchObject({ url: '/bff/platform/billing/plans', method: 'POST', body: { code: 'PRO_50', name: 'Pro 50', kind: 'TIERED', maxUsers: 50, monthlyPriceCents: 3990, aiCallsMonth: 500, commissionPct: 6, customDomain: false } });
  });

  it('rejects a price with more than two decimals', async () => {
    render(<PlansView initialPlans={[FREE, BASIC]} initialSettings={settings} />);
    await userEvent.click(within(screen.getByRole('row', { name: /BASIC/ })).getByRole('button', { name: /Editar/ }));
    const dialog = await screen.findByRole('dialog');
    const price = within(dialog).getByLabelText(/Precio mensual/);
    await userEvent.clear(price);
    await userEvent.type(price, '10.999');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Guardar' }));
    expect(await within(dialog).findByText(/hasta dos decimales/)).toBeInTheDocument();
    expect(writes()).toHaveLength(0);
  });

  it('sends only the changed settings fields', async () => {
    render(<PlansView initialPlans={[FREE, BASIC]} initialSettings={settings} />);
    const months = screen.getByLabelText(/Meses gratis del pago anual/);
    expect(months).toHaveValue(2);
    await userEvent.clear(months);
    await userEvent.type(months, '3');
    const form = months.closest('form')!;
    await userEvent.click(within(form).getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(writes()).toHaveLength(1));
    expect(writes()[0]).toEqual({ url: '/bff/platform/billing/settings', method: 'PUT', body: { annualFreeMonths: 3 } });
    expect(screen.getByText(/se aplica a cada venta de membresía/i)).toBeInTheDocument();
  });

  it('sends the withdrawal settings in cents and validates the billing contact', async () => {
    render(<PlansView initialPlans={[FREE, BASIC]} initialSettings={settings} />);
    const fee = screen.getByLabelText(/Comisión por venta \(planes sin comisión propia\)/);
    await userEvent.clear(fee);
    await userEvent.type(fee, '12');
    const min = screen.getByLabelText(/Retiro mínimo/);
    expect(min).toHaveValue('20.00');
    await userEvent.clear(min);
    await userEvent.type(min, '25');
    const contact = screen.getByLabelText(/Contacto de cobros/);
    await userEvent.type(contact, 'Cobros <x@y.test>');
    const form = fee.closest('form')!;
    await userEvent.click(within(form).getByRole('button', { name: 'Guardar' }));
    expect(await screen.findByText('Escribe un correo válido, sin nombre ni ángulos.')).toBeInTheDocument();
    expect(writes()).toHaveLength(0);
    await userEvent.clear(contact);
    await userEvent.type(contact, 'cobros@plataforma.test');
    await userEvent.click(within(form).getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(writes()).toHaveLength(1));
    expect(writes()[0]!.body).toEqual({ withdrawalCommissionPct: 12, withdrawalMinCents: 2500, contactEmail: 'cobros@plataforma.test' });
  });

  it('rejects a withdrawal minimum below one dollar', async () => {
    render(<PlansView initialPlans={[FREE, BASIC]} initialSettings={settings} />);
    const min = screen.getByLabelText(/Retiro mínimo/);
    await userEvent.clear(min);
    await userEvent.type(min, '0.50');
    await userEvent.click(within(min.closest('form')!).getByRole('button', { name: 'Guardar' }));
    expect(await screen.findByText('Indica un importe en USD entre 1 y 100000.')).toBeInTheDocument();
  });

  it('sends only the changed hold days', async () => {
    render(<PlansView initialPlans={[FREE, BASIC]} initialSettings={settings} />);
    const hold = screen.getByLabelText(/Días de retención/);
    expect(hold).toHaveValue(7);
    await userEvent.clear(hold);
    await userEvent.type(hold, '3');
    await userEvent.click(within(hold.closest('form')!).getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(writes()).toHaveLength(1));
    expect(writes()[0]).toEqual({ url: '/bff/platform/billing/settings', method: 'PUT', body: { holdDays: 3 } });
  });

  it('saves 45 hold days and rejects 181', async () => {
    render(<PlansView initialPlans={[FREE, BASIC]} initialSettings={settings} />);
    const hold = screen.getByLabelText(/Días de retención/);
    await userEvent.clear(hold);
    await userEvent.type(hold, '181');
    await userEvent.click(within(hold.closest('form')!).getByRole('button', { name: 'Guardar' }));
    expect(await screen.findByText('Indica un entero entre 0 y 180.')).toBeInTheDocument();
    expect(writes()).toHaveLength(0);
    await userEvent.clear(hold);
    await userEvent.type(hold, '45');
    await userEvent.click(within(hold.closest('form')!).getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(writes()).toHaveLength(1));
    expect(writes()[0]).toEqual({ url: '/bff/platform/billing/settings', method: 'PUT', body: { holdDays: 45 } });
  });

  it('rejects out-of-range free months', async () => {
    render(<PlansView initialPlans={[FREE, BASIC]} initialSettings={settings} />);
    const months = screen.getByLabelText(/Meses gratis del pago anual/);
    await userEvent.clear(months);
    await userEvent.type(months, '9');
    await userEvent.click(within(months.closest('form')!).getByRole('button', { name: 'Guardar' }));
    expect(await screen.findByText(/entre 0 y 6/i)).toBeInTheDocument();
    expect(writes()).toHaveLength(0);
  });

  it('lifting a quota limit travels in `unlimited` and a new value in its field', async () => {
    render(<PlansView initialPlans={[FREE, plan({ aiCallsMonth: 1000, videoGb: 25 })]} initialSettings={settings} />);
    await userEvent.click(within(screen.getByRole('row', { name: /BASIC/ })).getByRole('button', { name: /Editar/ }));
    const dialog = await screen.findByRole('dialog');
    await userEvent.clear(within(dialog).getByLabelText(/^Consultas de IA/));
    await userEvent.clear(within(dialog).getByLabelText(/Vídeo almacenado/));
    await userEvent.type(within(dialog).getByLabelText(/Vídeo almacenado/), '50');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(writes()).toHaveLength(1));
    expect(writes()[0]!.body).toEqual({ videoGb: 50, unlimited: ['aiCallsMonth'] });
  });
});
