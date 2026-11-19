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
/** Un importe dentro de una frase (las frases se buscan por expresión regular). */
const withAmount = (cents: number) => new RegExp(usd(cents).replace(/[$]/g, '\\$&'));
const T1 = '00000000-0000-4000-8000-0000000000a1';
const T2 = '00000000-0000-4000-8000-0000000000b2';
const mv = (over: Partial<UnifiedPaymentRow>): UnifiedPaymentRow => ({
  type: 'PLATFORM_PLAN', id: 'pay-1', tenantId: T1, tenantSlug: 'instituto-a', at: '2026-10-02T10:00:00Z', amountCents: 2_500, commissionCents: null,
  reference: 'SALE-1', status: 'COMPLETED', provider: 'PAYPAL', ...over,
});
const PAGE: PaymentsPage = {
  rows: [mv({}), mv({ type: 'WITHDRAWAL', id: 'w-1', tenantId: T2, tenantSlug: 'colegio-b', amountCents: -9_000, commissionCents: 1_000, reference: 'PP-123', status: 'PAID', provider: null })],
  totals: { platformPlanCents: 2_500, addonPackCents: 0, membershipCents: 0, refundCents: 0, withdrawalCents: -9_000, commissionCents: 1_000, cashFlowCents: -6_500 },
};
const EMPTY_PAGE: PaymentsPage = { rows: [], totals: { platformPlanCents: 0, addonPackCents: 0, membershipCents: 0, refundCents: 0, withdrawalCents: 0, commissionCents: 0, cashFlowCents: 0 } };

interface Call { url: string; method: string; body?: unknown }
let calls: Call[];
const writes = () => calls.filter((c) => c.method !== 'GET');
const baseProps = { initial: PAGE, type: '' as const, provider: '' as const, from: '', to: '', tenant: '', tenantId: '', tenantUnresolved: false, page: 0 };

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

  describe('provider (PagoPlux)', () => {
    const pagoplux = (over: Partial<UnifiedPaymentRow> = {}) => mv({ type: 'MEMBERSHIP', id: 'm-1', tenantSlug: 'membresia-pp', amountCents: 1_500, reference: 'TX-9001', provider: 'PAGOPLUX', ...over });

    it('showsProviderColumn', async () => {
      const rows = [mv({}), pagoplux(), PAGE.rows[1]!];
      const { container } = render(<PaymentsView {...baseProps} initial={{ ...PAGE, rows }} />);
      expect(screen.getByRole('columnheader', { name: 'Proveedor' })).toBeInTheDocument();
      expect(within(screen.getByRole('row', { name: /instituto-a/ })).getByText('PayPal')).toBeInTheDocument();
      const pp = screen.getByRole('row', { name: /membresia-pp/ });
      expect(within(pp).getByText('PagoPlux')).toBeInTheDocument();
      expect(within(pp).getByText('TX-9001')).toBeInTheDocument();   // la referencia es la transacción de PagoPlux
      // un retiro no es cobro de ningún procesador
      expect(within(screen.getByRole('row', { name: /colegio-b/ })).getByText('—')).toBeInTheDocument();
      await expectNoA11yViolations(container);
    });

    it('providerFilterSendsQuery', async () => {
      render(<PaymentsView {...baseProps} provider="PAGOPLUX" initial={undefined as unknown as PaymentsPage} />);
      await waitFor(() => expect(calls.some((c) => c.method === 'GET')).toBe(true));
      const url = new URL(calls.find((c) => c.method === 'GET')!.url, 'http://x');
      expect(url.pathname).toBe('/bff/platform/payments');
      expect(url.searchParams.get('provider')).toBe('PAGOPLUX');
    });

    it('does not send the provider parameter when no provider is chosen', async () => {
      render(<PaymentsView {...baseProps} initial={undefined as unknown as PaymentsPage} />);
      await waitFor(() => expect(calls.some((c) => c.method === 'GET')).toBe(true));
      expect(new URL(calls.find((c) => c.method === 'GET')!.url, 'http://x').searchParams.has('provider')).toBe(false);
    });

    it('the provider filter rewrites the URL', async () => {
      render(<PaymentsView {...baseProps} />);
      await userEvent.click(screen.getByRole('combobox', { name: 'Proveedor' }));
      await userEvent.click(await screen.findByRole('option', { name: 'PagoPlux' }));
      expect(useRouter().replace).toHaveBeenLastCalledWith('/?provider=PAGOPLUX');
    });

    it('a provider filter with no results says no payment matches the filters', () => {
      render(<PaymentsView {...baseProps} provider="PAGOPLUX" initial={EMPTY_PAGE} />);
      expect(screen.getByText('Ningún pago coincide con los filtros')).toBeInTheDocument();
    });

    describe('manual refund', () => {
      const refundable = [
        pagoplux(),
        pagoplux({ id: 'm-2', tenantSlug: 'membresia-pay', provider: 'PAYPAL', reference: 'SALE-2' }),
        pagoplux({ id: 'm-3', tenantSlug: 'membresia-ya', status: 'REFUNDED' }),
        pagoplux({ id: 'p-1', type: 'PLATFORM_PLAN', tenantSlug: 'plan-pp' }),
      ];
      const open = async () => {
        render(<PaymentsView {...baseProps} initial={{ ...PAGE, rows: refundable }} />);
        await userEvent.click(within(screen.getByRole('row', { name: /membresia-pp/ })).getByRole('button', { name: /Reembolso manual/ }));
        const dialog = await screen.findByRole('dialog', { name: 'Reembolso manual' });
        return { dialog, amount: within(dialog).getByLabelText(/Importe/), reference: within(dialog).getByLabelText(/Referencia/), note: within(dialog).getByLabelText(/Nota/),
          submit: within(dialog).getByRole('button', { name: 'Registrar reembolso' }) };
      };
      const fill = async (f: Awaited<ReturnType<typeof open>>, v: { amount?: string; reference?: string; note?: string }) => {
        if (v.amount !== undefined) { await userEvent.clear(f.amount); if (v.amount) await userEvent.type(f.amount, v.amount); }
        if (v.reference !== undefined) await userEvent.type(f.reference, v.reference);
        if (v.note !== undefined) await userEvent.type(f.note, v.note);
      };

      it('is only offered on completed PagoPlux membership payments', () => {
        render(<PaymentsView {...baseProps} initial={{ ...PAGE, rows: refundable }} />);
        expect(screen.getAllByRole('button', { name: /Reembolso manual/ })).toHaveLength(1);
        expect(within(screen.getByRole('row', { name: /membresia-pp/ })).getByRole('button', { name: /Reembolso manual/ })).toBeInTheDocument();
        // ni las de PayPal, ni las ya reembolsadas, ni un plan de PagoPlux (se reembolsa fuera de la aplicación)
        expect(within(screen.getByRole('row', { name: /membresia-pay/ })).queryByRole('button')).toBeNull();
        expect(within(screen.getByRole('row', { name: /membresia-ya/ })).queryByRole('button')).toBeNull();
        expect(within(screen.getByRole('row', { name: /plan-pp/ })).queryByRole('button', { name: /Reembolso manual/ })).toBeNull();
      });

      it('manualRefundDialogValidatesAndPosts', async () => {
        vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
          calls.push({ url: String(input), method: init?.method ?? 'GET', body: typeof init?.body === 'string' ? JSON.parse(init.body) : undefined });
          if (init?.method === 'POST') return Response.json({ paymentId: 'm-1', refundedCents: 550, remainingCents: 950 });
          return Response.json({ ...PAGE, rows: refundable });
        });
        const f = await open();
        expect(within(f.dialog).getByText(new RegExp(`Hasta ${withAmount(1_500).source}`))).toBeInTheDocument();   // el máximo: el importe del cobro
        // vacío: cada campo dice qué falta y no se envía nada
        await userEvent.click(f.submit);
        expect(within(f.dialog).getByText('Indica un importe en USD mayor que 0, con hasta dos decimales.')).toBeInTheDocument();
        expect(within(f.dialog).getByText('La referencia es obligatoria.')).toBeInTheDocument();
        expect(within(f.dialog).getByText('La nota es obligatoria.')).toBeInTheDocument();
        // cero, texto y por encima del cobro
        for (const bad of ['0', 'abc', '-3']) {
          await fill(f, { amount: bad });
          await userEvent.click(f.submit);
          expect(within(f.dialog).getByText('Indica un importe en USD mayor que 0, con hasta dos decimales.')).toBeInTheDocument();
        }
        await fill(f, { amount: '15.01' });
        await userEvent.click(f.submit);
        expect(within(f.dialog).getByText(/No puede superar el importe del cobro/)).toBeInTheDocument();
        expect(writes()).toHaveLength(0);
        await fill(f, { amount: '5,50', reference: '  DEV-123 ', note: 'Devolución por transferencia' });
        await userEvent.click(f.submit);
        await waitFor(() => expect(writes()).toEqual([{
          url: '/bff/platform/payments/m-1/manual-refund', method: 'POST', body: { amountCents: 550, reference: 'DEV-123', note: 'Devolución por transferencia' },
        }]));
        await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
        expect(await screen.findByText('Reembolso manual registrado')).toBeInTheDocument();
        // la lista unificada se volvió a pedir (el pago pasa a Reembolsado si se devolvió entero)
        await waitFor(() => expect(calls.filter((c) => c.method === 'GET' && c.url.startsWith('/bff/platform/payments')).length).toBeGreaterThan(0));
      });

      it('accepts exactly the amount of the payment', async () => {
        vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
          calls.push({ url: String(input), method: init?.method ?? 'GET', body: typeof init?.body === 'string' ? JSON.parse(init.body) : undefined });
          return init?.method === 'POST' ? Response.json({ paymentId: 'm-1', refundedCents: 1_500, remainingCents: 0 }) : Response.json(PAGE);
        });
        const f = await open();
        await fill(f, { amount: '15.00', reference: 'DEV-1', note: 'Todo' });
        await userEvent.click(f.submit);
        await waitFor(() => expect(writes()).toHaveLength(1));
        expect((writes()[0]!.body as { amountCents: number }).amountCents).toBe(1_500);
      });

      it('shows a taken reference on the reference field and keeps the dialog open', async () => {
        vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
          calls.push({ url: String(input), method: init?.method ?? 'GET', body: undefined });
          return init?.method === 'POST' ? Response.json({ status: 409, code: 'CONFLICT', reason: 'REFERENCE_TAKEN', field: 'reference' }, { status: 409 }) : Response.json(PAGE);
        });
        const f = await open();
        await fill(f, { amount: '5', reference: 'DEV-1', note: 'Nota' });
        await userEvent.click(f.submit);
        expect(await within(f.dialog).findByText('Esa referencia ya está asentada, en otro pago o con otro importe.')).toBeInTheDocument();
        expect(f.reference).toBeInvalid();
        expect(screen.getByRole('dialog')).toBeInTheDocument();
        expect(screen.queryByText('Reembolso manual registrado')).toBeNull();
      });

      it('shows what is left to refund when the amount exceeds it', async () => {
        vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
          calls.push({ url: String(input), method: init?.method ?? 'GET', body: undefined });
          return init?.method === 'POST' ? Response.json({ status: 409, code: 'CONFLICT', reason: 'EXCEEDS_REFUNDABLE', refundableCents: 300 }, { status: 409 }) : Response.json(PAGE);
        });
        const f = await open();
        await fill(f, { amount: '5', reference: 'DEV-1', note: 'Nota' });
        await userEvent.click(f.submit);
        expect(await within(f.dialog).findByText(new RegExp(`Solo quedan ${withAmount(300).source} por reembolsar`))).toBeInTheDocument();
        expect(f.amount).toBeInvalid();
      });

      it('shows a generic error in the dialog for any other failure', async () => {
        vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
          calls.push({ url: String(input), method: init?.method ?? 'GET', body: undefined });
          return init?.method === 'POST' ? Response.json({ status: 500, code: 'INTERNAL' }, { status: 500 }) : Response.json(PAGE);
        });
        const f = await open();
        await fill(f, { amount: '5', reference: 'DEV-1', note: 'Nota' });
        await userEvent.click(f.submit);
        expect(await within(f.dialog).findByRole('alert')).toHaveTextContent('Algo ha fallado. Inténtalo de nuevo.');
        expect(screen.getByRole('dialog')).toBeInTheDocument();
      });
    });
  });
});
