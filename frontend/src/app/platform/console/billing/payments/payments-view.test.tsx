/*
 * Cobertura heredada de A (payments-view.test.tsx previo a C): se conservan importe, institución, fecha, estado «Cobrado»/«Reembolsado»,
 * el botón solo en cobros completados, la confirmación con la aclaración «solo marca», el POST, el cierre del diálogo, el botón oculto
 * y la fila «Reembolsado» tras el reembolso, el 409 y el vacío por institución inexistente.
 * NO se pueden conservar dos aserciones de A porque el endpoint unificado (`UnifiedPaymentRow`) no trae esos campos:
 *  - el código del plan (`BASIC`): la fila unificada no tiene `planCode`;
 *  - «Reembolsado el {fecha}» (`refundedOn`): la fila de plan no trae `refundedAt` (la fecha del reembolso viaja en su fila REFUND aparte).
 * Limitación del contrato del backend, aparcada por el coordinador; no se inventan datos para cubrirla.
 */
import { useRouter } from 'next/navigation';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, fireEvent, screen, userEvent, waitFor, within } from '@/test/render';
import { formatUsd } from '@/lib/billing/money';
import type { PaymentsPage, UnifiedPaymentRow } from '@/lib/platform-withdrawals/types';
import { PaymentsView } from './payments-view';

const usd = (cents: number) => formatUsd(cents, 'es').replace(/\s/g, ' ');
const T1 = '00000000-0000-4000-8000-0000000000a1';
const T2 = '00000000-0000-4000-8000-0000000000b2';
const mv = (over: Partial<UnifiedPaymentRow>): UnifiedPaymentRow => ({
  type: 'PLATFORM_PLAN', id: 'pay-1', tenantId: T1, tenantSlug: 'instituto-a', at: '2026-10-02T10:00:00Z', amountCents: 2_500, commissionCents: null,
  reference: 'SALE-1', status: 'COMPLETED', ...over,
});
const PAGE: PaymentsPage = {
  rows: [mv({}), mv({ type: 'WITHDRAWAL', id: 'w-1', tenantId: T2, tenantSlug: 'colegio-b', amountCents: -9_000, commissionCents: 1_000, reference: 'PP-123', status: 'PAID' })],
  totals: { platformPlanCents: 2_500, addonPackCents: 0, membershipCents: 0, refundCents: 0, withdrawalCents: -9_000, commissionCents: 1_000, cashFlowCents: -6_500 },
};
const EMPTY_PAGE: PaymentsPage = { rows: [], totals: { platformPlanCents: 0, addonPackCents: 0, membershipCents: 0, refundCents: 0, withdrawalCents: 0, commissionCents: 0, cashFlowCents: 0 } };

interface Call { url: string; method: string }
let calls: Call[];
const writes = () => calls.filter((c) => c.method !== 'GET');
const baseProps = { initial: PAGE, type: '' as const, from: '', to: '', tenant: '', tenantId: '', tenantUnresolved: false, page: 0 };

describe('PaymentsView', () => {
  beforeEach(() => {
    vi.restoreAllMocks();
    calls = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
      calls.push({ url: String(input), method: init?.method ?? 'GET' });
      if (init?.method === 'POST') return new Response(null, { status: 200 });
      return Response.json(PAGE);
    });
  });

  it('lists every movement with its type and the totals; only completed plan payments can be marked refunded', async () => {
    const { container } = render(<PaymentsView {...baseProps} />);
    const a = screen.getByRole('row', { name: /instituto-a/ });
    expect(within(a).getByText('Plan de plataforma')).toBeInTheDocument();
    expect(within(a).getByText(usd(2_500))).toBeInTheDocument();
    expect(within(a).getByText('Cobrado')).toBeInTheDocument();
    expect(within(a).getByText(/2 oct 2026/)).toBeInTheDocument();
    expect(within(a).getByText('SALE-1')).toBeInTheDocument();
    expect(within(a).getByRole('button', { name: /Marcar reembolsado/ })).toBeInTheDocument();
    const w = screen.getByRole('row', { name: /colegio-b/ });
    expect(within(w).getByText('Retiro')).toBeInTheDocument();
    expect(within(w).getByText(usd(-9_000))).toBeInTheDocument();
    expect(within(w).getByText(usd(1_000))).toBeInTheDocument();
    expect(within(w).queryByRole('button')).toBeNull();
    expect(screen.getByText(usd(-6_500))).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'colegio-b' })).toHaveAttribute('href', `/console/billing/ledger/${T2}`);
    await expectNoA11yViolations(container);
  });

  it('filters by credit packs and shows their total and their manual refund button', async () => {
    const packPage: PaymentsPage = { rows: [mv({ type: 'ADDON_PACK', id: 'pack-1', tenantSlug: 'instituto-c', amountCents: 1_900, reference: 'SALE-PK' })],
      totals: { ...EMPTY_PAGE.totals, addonPackCents: 1_900, cashFlowCents: 1_900 } };
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json(packPage));
    render(<PaymentsView {...baseProps} initial={packPage} />);
    const row = screen.getByRole('row', { name: /instituto-c/ });
    expect(within(row).getByText('Paquete de créditos')).toBeInTheDocument();
    expect(within(row).getByRole('button', { name: /Marcar reembolsado/ })).toBeInTheDocument();
    expect(screen.getByText('Paquetes cobrados')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('combobox', { name: 'Tipo' }));
    await userEvent.click(await screen.findByRole('option', { name: 'Paquete de créditos' }));
    expect(useRouter().replace).toHaveBeenLastCalledWith('/?type=ADDON_PACK');
  });

  it('the type filter rewrites the URL', async () => {
    render(<PaymentsView {...baseProps} />);
    await userEvent.click(screen.getByRole('combobox', { name: 'Tipo' }));
    await userEvent.click(await screen.findByRole('option', { name: 'Retiro' }));
    expect(useRouter().replace).toHaveBeenLastCalledWith('/?type=WITHDRAWAL');
  });

  const REFUNDED_PAGE: PaymentsPage = { ...PAGE, rows: [mv({ status: 'REFUNDED' }), PAGE.rows[1]!] };
  const openRefundDialog = async () => {
    await userEvent.click(within(screen.getByRole('row', { name: /instituto-a/ })).getByRole('button', { name: /Marcar reembolsado/ }));
    return screen.findByRole('alertdialog');
  };

  it('marking a plan payment refunded confirms first, uses the A endpoint, closes, hides the button and shows «Reembolsado»', async () => {
    let refunded = false;
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
      calls.push({ url: String(input), method: init?.method ?? 'GET' });
      if (init?.method === 'POST') { refunded = true; return new Response(null, { status: 200 }); }
      return Response.json(refunded ? REFUNDED_PAGE : PAGE);
    });
    render(<PaymentsView {...baseProps} />);
    const dialog = await openRefundDialog();
    expect(within(dialog).getByText('Esto solo marca el pago como reembolsado en la plataforma. El reembolso real se hace en PayPal.')).toBeInTheDocument();
    expect(writes()).toHaveLength(0);
    await userEvent.click(within(dialog).getByRole('button', { name: 'Marcar reembolsado' }));
    await waitFor(() => expect(writes()).toEqual([{ url: '/bff/platform/billing/payments/pay-1/refunded', method: 'POST' }]));
    await waitFor(() => expect(screen.queryByRole('alertdialog')).toBeNull());
    expect(await screen.findByText('Pago marcado como reembolsado')).toBeInTheDocument();
    // la lista unificada se volvió a pedir
    expect(calls.filter((c) => c.method === 'GET' && c.url.startsWith('/bff/platform/payments')).length).toBeGreaterThan(0);
    const a = screen.getByRole('row', { name: /instituto-a/ });
    expect(within(a).queryByRole('button', { name: /Marcar reembolsado/ })).toBeNull();
    expect(within(a).getByText('Reembolsado')).toBeInTheDocument();
    expect(within(a).queryByText('Cobrado')).toBeNull();
  });

  it('marks the row as refunded at once, before the list is read again', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
      calls.push({ url: String(input), method: init?.method ?? 'GET' });
      if (init?.method === 'POST') return new Response(null, { status: 200 });
      if (writes().length > 0) return new Promise<Response>(() => {});   // la relectura queda en vuelo
      return Response.json(PAGE);
    });
    render(<PaymentsView {...baseProps} />);
    const dialog = await openRefundDialog();
    await userEvent.click(within(dialog).getByRole('button', { name: 'Marcar reembolsado' }));
    await waitFor(() => expect(writes()).toHaveLength(1));
    // con el diálogo abierto el resto de la página está oculto para la accesibilidad: se consulta con `hidden`
    await waitFor(() => {
      const a = screen.getByRole('row', { name: /instituto-a/, hidden: true });
      expect(within(a).getByText('Reembolsado')).toBeInTheDocument();
      expect(within(a).queryByRole('button', { name: /Marcar reembolsado/, hidden: true })).toBeNull();
    });
  });

  it('a 409 on the refund closes the dialog, says it was already refunded, reads the list again and does not change the row', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
      calls.push({ url: String(input), method: init?.method ?? 'GET' });
      if (init?.method === 'POST') return Response.json({ status: 409, code: 'CONFLICT', title: 'Conflict' }, { status: 409 });
      return Response.json(PAGE);
    });
    render(<PaymentsView {...baseProps} />);
    const dialog = await openRefundDialog();
    await userEvent.click(within(dialog).getByRole('button', { name: 'Marcar reembolsado' }));
    await waitFor(() => expect(screen.queryByRole('alertdialog')).toBeNull());
    expect(await screen.findByText('Este pago ya estaba marcado como reembolsado.')).toBeInTheDocument();
    await waitFor(() => expect(calls.some((c) => c.method === 'GET' && c.url.startsWith('/bff/platform/payments'))).toBe(true));
    expect(screen.queryByText('Pago marcado como reembolsado')).toBeNull();
    const a = screen.getByRole('row', { name: /instituto-a/ });
    expect(within(a).getByText('Cobrado')).toBeInTheDocument();
    expect(within(a).getByRole('button', { name: /Marcar reembolsado/ })).toBeInTheDocument();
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

  it('asks the unified endpoint with ISO instants (the end date includes its whole day), the type and the resolved tenant id', async () => {
    render(<PaymentsView {...baseProps} type="WITHDRAWAL" from="2026-10-01" to="2026-10-31" tenant="instituto-a" tenantId={T1} />);
    await userEvent.click(within(screen.getByRole('row', { name: /instituto-a/ })).getByRole('button', { name: /Marcar reembolsado/ }));
    await userEvent.click(within(await screen.findByRole('alertdialog')).getByRole('button', { name: 'Marcar reembolsado' }));
    await waitFor(() => expect(calls.some((c) => c.method === 'GET')).toBe(true));
    const url = new URL(calls.find((c) => c.method === 'GET')!.url, 'http://x');
    expect(url.pathname).toBe('/bff/platform/payments');
    expect(url.searchParams.get('type')).toBe('WITHDRAWAL');
    expect(url.searchParams.get('from')).toBe('2026-10-01T00:00:00.000Z');
    expect(url.searchParams.get('to')).toBe('2026-11-01T00:00:00.000Z');
    expect(url.searchParams.get('tenantId')).toBe(T1);
  });

  it('shows the empty state and does not call the backend when the institution slug was not found', () => {
    render(<PaymentsView {...baseProps} initial={EMPTY_PAGE} tenant="no-existe" tenantUnresolved />);
    expect(screen.getByText(/No hay ninguna institución activa con el identificador «no-existe»/)).toBeInTheDocument();
    expect(calls).toHaveLength(0);
  });

  it('shows the empty state when there are no movements', () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json(EMPTY_PAGE));
    render(<PaymentsView {...baseProps} initial={EMPTY_PAGE} />);
    expect(screen.getByText('Aún no hay pagos')).toBeInTheDocument();
  });

  it('never offers the manual refund on membership payments, refunds or non-completed plan payments', () => {
    const rows = [
      mv({ type: 'MEMBERSHIP', id: 'm-1', tenantSlug: 'membresia-x', amountCents: 1_500, status: 'COMPLETED' }),
      mv({ type: 'REFUND', id: 'r-1', tenantSlug: 'reembolso-y', amountCents: -500, status: 'REFUND' }),
      mv({ id: 'p-9', tenantSlug: 'plan-z', status: 'REFUNDED' }),
    ];
    render(<PaymentsView {...baseProps} initial={{ ...PAGE, rows }} />);
    expect(screen.queryByRole('button', { name: /Marcar reembolsado/ })).toBeNull();
    expect(within(screen.getByRole('row', { name: /membresia-x/ })).getByText('Membresía')).toBeInTheDocument();
    expect(within(screen.getByRole('row', { name: /plan-z/ })).getByText('Reembolsado')).toBeInTheDocument();
  });

  it('shows a retryable error, not the empty state, when the list cannot be loaded', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json({ status: 500, code: 'INTERNAL' }, { status: 500 }));
    render(<PaymentsView {...baseProps} initial={undefined as unknown as PaymentsPage} type="REFUND" />);
    expect(await screen.findByText('No se pudieron cargar los pagos.')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Reintentar' })).toBeInTheDocument();
    expect(screen.queryByText('Aún no hay pagos')).toBeNull();
    expect(screen.queryByText('Ningún pago coincide con los filtros')).toBeNull();
  });

  it('shows the busy state while the first page is loading', () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(() => new Promise<Response>(() => {}));
    render(<PaymentsView {...baseProps} initial={undefined as unknown as PaymentsPage} />);
    expect(screen.getByRole('status')).toHaveAttribute('aria-busy', 'true');
    expect(screen.queryByText('Aún no hay pagos')).toBeNull();
  });

  it('explains that totals cover the filter and that manual adjustments understate refunds', () => {
    render(<PaymentsView {...baseProps} />);
    expect(screen.getByText(/ajuste no aparecen como reembolso/)).toBeInTheDocument();
  });
});
