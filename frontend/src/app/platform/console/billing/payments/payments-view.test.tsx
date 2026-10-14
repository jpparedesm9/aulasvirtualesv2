import { useRouter } from 'next/navigation';
import type { PaymentRow } from '@/lib/api/types';
import { formatUsd } from '@/lib/billing/money';

/** `Intl` separa el símbolo con un espacio duro; el DOM de Testing Library lo normaliza a un espacio normal. */
const usd = (cents: number) => formatUsd(cents, 'es').replace(/\s/g, ' ');
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, fireEvent, screen, userEvent, waitFor, within } from '@/test/render';
import { PaymentsView } from './payments-view';

const T1 = '00000000-0000-4000-8000-0000000000a1';
const pay = (over: Partial<PaymentRow>): PaymentRow => ({
  id: 'pay-1', tenantId: T1, tenantSlug: 'instituto-a', planCode: 'BASIC', amountCents: 2500, status: 'COMPLETED', paidAt: '2026-10-02T10:00:00Z', refundedAt: null, ...over,
});
const ROWS = [pay({}), pay({ id: 'pay-2', tenantSlug: 'colegio-b', planCode: 'PRO', amountCents: 5000, status: 'REFUNDED', refundedAt: '2026-10-05T10:00:00Z' })];

interface Call { url: string; method: string }
let calls: Call[];
const writes = () => calls.filter((c) => c.method !== 'GET');
const baseProps = { initial: ROWS, from: '', to: '', tenant: '', tenantId: '', tenantUnresolved: false, page: 0 };

describe('PaymentsView', () => {
  beforeEach(() => {
    vi.restoreAllMocks();
    calls = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
      calls.push({ url: String(input), method: init?.method ?? 'GET' });
      if (init?.method === 'POST') return new Response(null, { status: 200 });
      return Response.json(ROWS);
    });
  });

  it('lists date, institution, plan, amount and status; only completed payments have the refund button', async () => {
    const { container } = render(<PaymentsView {...baseProps} />);
    const a = screen.getByRole('row', { name: /instituto-a/ });
    expect(within(a).getByText('BASIC')).toBeInTheDocument();
    expect(within(a).getByText(usd(2500))).toBeInTheDocument();
    expect(within(a).getByText('Cobrado')).toBeInTheDocument();
    expect(within(a).getByText(/2 oct 2026/)).toBeInTheDocument();
    expect(within(a).getByRole('button', { name: /Marcar reembolsado/ })).toBeInTheDocument();
    const b = screen.getByRole('row', { name: /colegio-b/ });
    expect(within(b).getByText('Reembolsado')).toBeInTheDocument();
    expect(within(b).queryByRole('button', { name: /Marcar reembolsado/ })).toBeNull();
    await expectNoA11yViolations(container);
  });

  it('writes the date range and the institution into the URL', async () => {
    render(<PaymentsView {...baseProps} />);
    fireEvent.change(screen.getByLabelText('Desde'), { target: { value: '2026-10-01' } });
    expect(useRouter().replace).toHaveBeenLastCalledWith('/?from=2026-10-01');
    fireEvent.change(screen.getByLabelText('Hasta'), { target: { value: '2026-10-31' } });
    expect(useRouter().replace).toHaveBeenLastCalledWith('/?to=2026-10-31');
    await userEvent.type(screen.getByLabelText(/Institución/), 'instituto-a');
    await waitFor(() => expect(useRouter().replace).toHaveBeenLastCalledWith('/?tenant=instituto-a'));
  });

  it('refreshes with ISO instants (the end date includes its whole day) and the resolved tenant id', async () => {
    render(<PaymentsView {...baseProps} from="2026-10-01" to="2026-10-31" tenant="instituto-a" tenantId={T1} />);
    await userEvent.click(within(screen.getByRole('row', { name: /instituto-a/ })).getByRole('button', { name: /Marcar reembolsado/ }));
    await userEvent.click(within(await screen.findByRole('alertdialog')).getByRole('button', { name: 'Marcar reembolsado' }));
    await waitFor(() => expect(calls.some((c) => c.method === 'GET')).toBe(true));
    const url = new URL(calls.find((c) => c.method === 'GET')!.url, 'http://x');
    expect(url.pathname).toBe('/bff/platform/billing/payments');
    expect(url.searchParams.get('from')).toBe('2026-10-01T00:00:00.000Z');
    expect(url.searchParams.get('to')).toBe('2026-11-01T00:00:00.000Z');
    expect(url.searchParams.get('tenantId')).toBe(T1);
  });

  it('confirms before marking a refund, says it is only a local flag, and hides the button afterwards', async () => {
    render(<PaymentsView {...baseProps} />);
    await userEvent.click(within(screen.getByRole('row', { name: /instituto-a/ })).getByRole('button', { name: /Marcar reembolsado/ }));
    const dialog = await screen.findByRole('alertdialog');
    expect(within(dialog).getByText('Esto solo marca el pago como reembolsado en la plataforma. El reembolso real se hace en PayPal.')).toBeInTheDocument();
    expect(writes()).toHaveLength(0);
    await userEvent.click(within(dialog).getByRole('button', { name: 'Marcar reembolsado' }));
    await waitFor(() => expect(writes()).toHaveLength(1));
    expect(writes()[0]).toEqual({ url: '/bff/platform/billing/payments/pay-1/refunded', method: 'POST' });
    await waitFor(() => expect(screen.queryByRole('alertdialog')).toBeNull());
    await waitFor(() => expect(within(screen.getByRole('row', { name: /instituto-a/ })).queryByRole('button', { name: /Marcar reembolsado/ })).toBeNull());
    expect(within(screen.getByRole('row', { name: /instituto-a/ })).getByText('Reembolsado')).toBeInTheDocument();
  });

  it('shows the empty state and does not call the backend when the institution slug was not found', () => {
    render(<PaymentsView {...baseProps} initial={[]} tenant="no-existe" tenantUnresolved />);
    expect(screen.getByText(/No hay ninguna institución activa con el identificador «no-existe»/)).toBeInTheDocument();
    expect(calls).toHaveLength(0);
  });

  it('shows the empty state when there are no payments', () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json([]));
    render(<PaymentsView {...baseProps} initial={[]} />);
    expect(screen.getByText('Aún no hay pagos')).toBeInTheDocument();
  });
});
