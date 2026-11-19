import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent } from '@/test/render';
import type { OfferView } from '@/lib/membership/types';
import { OfferForm } from './offer-form';

const base: OfferView = { enabled: false, priceCents: 1500, title: 'Comunidad', benefits: 'Todo', sellingEnabled: true, paypalConfigured: true, estimatedNetCents: 1239, pagoPluxEnabled: false };
const NOT_CONFIGURED = 'Los cobros con PayPal aún no están configurados en la plataforma: solo puedes abrir una membresía gratuita.';
const problem = (status: number, code: string) => new Response(JSON.stringify({ status, code, detail: code }), { status, headers: { 'content-type': 'application/problem+json' } });

describe('OfferForm', () => {
  afterEach(() => vi.restoreAllMocks());

  it('without the Community plan points to the plans and keeps a closed offer closed', async () => {
    const { container } = render(<main><OfferForm initial={{ ...base, sellingEnabled: false }} publicUrl="https://demo.test/unirse" /></main>);
    expect(screen.getByText('Necesitas el plan Comunidad')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Ver planes' })).toHaveAttribute('href', '/admin/billing');
    expect(screen.getByRole('switch', { name: 'Venta abierta' })).toBeDisabled();
    expect(screen.getByLabelText(/Precio mensual/)).toBeEnabled();
    expect(screen.getByRole('button', { name: 'Guardar' })).toBeEnabled();
    await expectNoA11yViolations(container);
  });

  it('after a plan lapse lets the admin close an open offer and edit the price, but never save it open', async () => {
    const lapsed: OfferView = { ...base, enabled: true, sellingEnabled: false };
    const spy = vi.spyOn(globalThis, 'fetch').mockImplementation(async (_url, init) =>
      Response.json(init?.method === 'PUT' ? { ...lapsed, enabled: false, priceCents: 2000 } : lapsed));
    render(<OfferForm initial={lapsed} publicUrl="https://demo.test/unirse" />);
    const sw = screen.getByRole('switch', { name: 'Venta abierta' });
    expect(sw).toBeEnabled();
    expect(sw).toBeChecked();
    const price = screen.getByLabelText(/Precio mensual/);
    await userEvent.clear(price);
    await userEvent.type(price, '20');
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('desactívala para guardar los cambios');
    expect(spy.mock.calls.some(([, init]) => init?.method === 'PUT')).toBe(false);
    await userEvent.click(sw);
    expect(sw).not.toBeChecked();
    await userEvent.click(sw);
    expect(sw).not.toBeChecked();
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    expect(await screen.findByText('Membresía guardada')).toBeInTheDocument();
    const put = spy.mock.calls.find(([, init]) => init?.method === 'PUT')!;
    expect(JSON.parse(String(put[1]?.body))).toEqual({ enabled: false, priceCents: 2000, title: 'Comunidad', benefits: 'Todo' });
  });

  it('saves the price in cents and opens the sale', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockImplementation(async (_url, init) =>
      Response.json(init?.method === 'PUT' ? { ...base, enabled: true, priceCents: 1990 } : base));
    render(<OfferForm initial={base} publicUrl="https://demo.test/unirse" />);
    await userEvent.click(screen.getByRole('switch', { name: 'Venta abierta' }));
    const price = screen.getByLabelText(/Precio mensual/);
    await userEvent.clear(price);
    await userEvent.type(price, '19,90');
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    expect(await screen.findByText('Membresía guardada')).toBeInTheDocument();
    const put = spy.mock.calls.find(([, init]) => init?.method === 'PUT')!;
    expect(put[0]).toBe('/bff/tenant/membership/offer');
    expect(JSON.parse(String(put[1]?.body))).toEqual({ enabled: true, priceCents: 1990, title: 'Comunidad', benefits: 'Todo' });
  });

  it('rejects an invalid price locally and explains a missing plan from the backend', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockImplementation(async (_url, init) => (init?.method === 'PUT' ? problem(409, 'MEMBERSHIP_NOT_IN_PLAN') : Response.json(base)));
    render(<OfferForm initial={base} publicUrl="https://demo.test/unirse" />);
    const price = screen.getByLabelText(/Precio mensual/);
    await userEvent.clear(price);
    await userEvent.type(price, '15.555');
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    expect(await screen.findByText('Escribe un importe entre 0 y 1000, con hasta dos decimales.')).toBeInTheDocument();
    expect(spy.mock.calls.some(([, init]) => init?.method === 'PUT')).toBe(false);
    await userEvent.clear(price);
    await userEvent.type(price, '15');
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('Para vender membresías la institución necesita el plan Comunidad.');
  });

  it('tells the institution what it receives per charge at the saved price, and hides the estimate while the price is being edited', async () => {
    render(<OfferForm initial={base} publicUrl="https://demo.test/unirse" />);
    expect(screen.getByText(/Recibes ≈/)).toHaveTextContent(/Recibes ≈ .*12,39.* por cobro/);
    const price = screen.getByLabelText(/Precio mensual/);
    await userEvent.clear(price);
    await userEvent.type(price, '20');
    expect(screen.queryByText(/Recibes ≈/)).toBeNull();
  });

  it('shows no estimate for a free offer', () => {
    render(<OfferForm initial={{ ...base, priceCents: 0, estimatedNetCents: 0 }} publicUrl="https://demo.test/unirse" />);
    expect(screen.queryByText(/Recibes ≈/)).toBeNull();
  });

  it('has no axe violations', async () => {
    const { container } = render(<main><OfferForm initial={{ ...base, enabled: true }} publicUrl="https://demo.test/unirse" /></main>);
    await expectNoA11yViolations(container);
  });

  it('payPalAlertHiddenWhenPagoPluxEnabled: PagoPlux alone is enough to charge, so the not-configured notice does not show', () => {
    render(<OfferForm initial={{ ...base, paypalConfigured: false, pagoPluxEnabled: true }} publicUrl="https://demo.test/unirse" />);
    expect(screen.queryByText(NOT_CONFIGURED)).toBeNull();
  });

  it('the not-configured notice shows only when neither PayPal nor PagoPlux is available', () => {
    const { unmount } = render(<OfferForm initial={{ ...base, paypalConfigured: false, pagoPluxEnabled: false }} publicUrl="https://demo.test/unirse" />);
    expect(screen.getByText(NOT_CONFIGURED)).toBeInTheDocument();
    unmount();
    render(<OfferForm initial={base} publicUrl="https://demo.test/unirse" />);
    expect(screen.queryByText(NOT_CONFIGURED)).toBeNull();
  });

  it('a PAYPAL_NOT_CONFIGURED answer on save keeps its message', async () => {
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(problem(503, 'PAYPAL_NOT_CONFIGURED'));
    render(<OfferForm initial={{ ...base, paypalConfigured: false, pagoPluxEnabled: false }} publicUrl="https://demo.test/unirse" />);
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    expect((await screen.findAllByText(NOT_CONFIGURED)).length).toBeGreaterThanOrEqual(1);
  });
});
