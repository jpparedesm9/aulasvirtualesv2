import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent } from '@/test/render';
import type { OfferView } from '@/lib/membership/types';
import { OfferForm } from './offer-form';

const base: OfferView = { enabled: false, priceCents: 1500, title: 'Comunidad', benefits: 'Todo', sellingEnabled: true, paypalConfigured: true };
const problem = (status: number, code: string) => new Response(JSON.stringify({ status, code, detail: code }), { status, headers: { 'content-type': 'application/problem+json' } });

describe('OfferForm', () => {
  afterEach(() => vi.restoreAllMocks());

  it('without the Community plan points to the plans and disables the form', async () => {
    const { container } = render(<main><OfferForm initial={{ ...base, sellingEnabled: false }} publicUrl="https://demo.test/unirse" /></main>);
    expect(screen.getByText('Necesitas el plan Comunidad')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Ver planes' })).toHaveAttribute('href', '/admin/billing');
    expect(screen.getByRole('switch', { name: 'Venta abierta' })).toBeDisabled();
    expect(screen.getByLabelText(/Precio mensual/)).toBeDisabled();
    expect(screen.getByRole('button', { name: 'Guardar' })).toBeDisabled();
    await expectNoA11yViolations(container);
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

  it('has no axe violations', async () => {
    const { container } = render(<main><OfferForm initial={{ ...base, enabled: true }} publicUrl="https://demo.test/unirse" /></main>);
    await expectNoA11yViolations(container);
  });
});
