import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { render as rtlRender } from '@testing-library/react';
import { NextIntlClientProvider } from 'next-intl';
import { expectNoA11yViolations } from '@/test/a11y';
import { expectStackedLabels } from '@/test/stacked-table';
import { renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { ToastProvider, TooltipProvider } from '@/components/ui';
import { formatUsd } from '@/lib/billing/money';
import type { WithdrawalSummary, WithdrawalView } from '@/lib/withdrawals/types';
import es from '../../../../../../messages/es.json';
import en from '../../../../../../messages/en.json';
import { WithdrawalsView } from './withdrawals-view';

/** `Intl` separa el símbolo con un espacio duro; Testing Library lo normaliza a un espacio normal. */
const usd = (cents: number) => formatUsd(cents, 'es').replace(/\s/g, ' ');
const summary = (over: Partial<WithdrawalSummary> = {}): WithdrawalSummary => ({
  availableCents: 10_000, pendingCents: 2_500, minCents: 2_000, commissionPct: 10, processingHours: 24, open: null, ...over,
});
const wd = (over: Partial<WithdrawalView> = {}): WithdrawalView => ({
  id: 'w-1', status: 'REQUESTED', grossCents: 10_000, commissionPct: 10, commissionCents: 1_000, netCents: 9_000, method: 'PAYPAL',
  destinationHint: 'pa***@instituto.test', requestedAt: '2026-10-14T10:00:00Z', decidedAt: null, paidAt: null, paidReference: null, rejectReason: null, ...over,
});

interface Call { url: string; method: string; body: unknown }
let calls: Call[];
/** Responde por «MÉTODO ruta» (sin query); el resto: el resumen por defecto o una lista vacía. */
function mockApi(routes: Record<string, () => Response> = {}) {
  calls = [];
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const method = init?.method ?? 'GET';
    const url = String(input).replace('/bff/', '');
    calls.push({ url, method, body: init?.body ? JSON.parse(String(init.body)) : undefined });
    const route = routes[`${method} ${url.split('?')[0]}`];
    if (route) return route();
    if (url.startsWith('tenant/withdrawals/summary')) return Response.json(summary());
    return Response.json([]);
  });
}
const writes = () => calls.filter((c) => c.method !== 'GET');
const amount = () => screen.getByLabelText('Importe a retirar (USD)');
const problem = (status: number, code: string, extra: Record<string, unknown> = {}) =>
  new Response(JSON.stringify({ status, code, title: code, detail: 'detalle crudo del servidor', ...extra }), { status, headers: { 'content-type': 'application/problem+json' } });

describe('WithdrawalsView', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('shows the balance, the 24 h notice and previews the net with the backend rounding', async () => {
    mockApi();
    const { container } = render(<WithdrawalsView initialSummary={summary()} initialHistory={[]} />);
    expect(screen.getByText(usd(10_000))).toBeInTheDocument();
    expect(screen.getByText('El pago no es instantáneo: se procesa en hasta 24 h desde que lo solicitas.')).toBeInTheDocument();
    await userEvent.type(amount(), '100');
    expect(screen.getByText(`Recibirás aprox. ${usd(9_000)} (comisión del 10 %). Se procesa en hasta 24 h.`)).toBeInTheDocument();
    await userEvent.clear(amount());
    await userEvent.type(amount(), '1.05');   // 10,5 c de comisión → 11
    expect(screen.getByText(`Recibirás aprox. ${usd(94)} (comisión del 10 %). Se procesa en hasta 24 h.`)).toBeInTheDocument();
    await expectNoA11yViolations(container);
  });

  it('submits a PayPal request with the amount in cents', async () => {
    mockApi({ 'POST tenant/withdrawals': () => Response.json(wd(), { status: 201 }) });
    render(<WithdrawalsView initialSummary={summary()} initialHistory={[]} />);
    await userEvent.type(amount(), '100');
    expect(screen.getByLabelText('Correo de PayPal')).toHaveAttribute('autocomplete', 'off');   // F5: dato de cobro, sin autocompletar
    await userEvent.type(screen.getByLabelText('Correo de PayPal'), 'pagos@instituto.test');
    await userEvent.click(screen.getByRole('button', { name: 'Solicitar retiro' }));
    await waitFor(() => expect(writes()).toHaveLength(1));
    expect(writes()[0]).toEqual({ url: 'tenant/withdrawals', method: 'POST',
      body: { amountCents: 10_000, expectedCommissionPct: 10, method: 'PAYPAL', destination: { paypalEmail: 'pagos@instituto.test' } } });
    expect(await screen.findByText('Solicitud enviada. Te avisaremos cuando se procese.')).toBeInTheDocument();
  });

  it('masks the account number, normalizes it and does not keep it after sending', async () => {
    mockApi({ 'POST tenant/withdrawals': () => Response.json(wd({ method: 'BANK', destinationHint: '···· 5566' }), { status: 201 }) });
    render(<WithdrawalsView initialSummary={summary()} initialHistory={[]} />);
    await userEvent.type(amount(), '50');
    await userEvent.click(screen.getByRole('radio', { name: 'Transferencia bancaria' }));
    const account = screen.getByLabelText('Número de cuenta');
    expect(account).toHaveAttribute('type', 'password');
    expect(account).toHaveAttribute('autocomplete', 'off');
    await userEvent.type(screen.getByLabelText('Titular de la cuenta'), 'Instituto Andino');
    await userEvent.type(screen.getByLabelText('Banco'), 'Banco del Pacífico');
    await userEvent.type(screen.getByLabelText('País'), 'ec');
    await userEvent.type(account, '2201 3344-5566');
    await userEvent.type(screen.getByLabelText('Documento del titular'), '1790012345001');
    await userEvent.click(screen.getByRole('button', { name: 'Solicitar retiro' }));
    await waitFor(() => expect(writes()).toHaveLength(1));
    expect(writes()[0]!.body).toEqual({ amountCents: 5_000, expectedCommissionPct: 10, method: 'BANK', destination: {
      holderName: 'Instituto Andino', bankName: 'Banco del Pacífico', country: 'EC', accountType: 'SAVINGS', accountNumber: '220133445566', documentId: '1790012345001' } });
    await waitFor(() => expect(screen.queryByDisplayValue('2201 3344-5566')).toBeNull());
  });

  it('keeps no trace of the destination: nothing in storage, no URL values and no mutation cache entry', async () => {
    mockApi({ 'POST tenant/withdrawals': () => Response.json(wd({ method: 'BANK', destinationHint: '···· 5566' }), { status: 201 }) });
    const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
    rtlRender(
      <NextIntlClientProvider locale="es" messages={es} timeZone="UTC">
        <QueryClientProvider client={client}><TooltipProvider><ToastProvider><WithdrawalsView initialSummary={summary()} initialHistory={[]} /></ToastProvider></TooltipProvider></QueryClientProvider>
      </NextIntlClientProvider>,
    );
    await userEvent.type(amount(), '50');
    await userEvent.click(screen.getByRole('radio', { name: 'Transferencia bancaria' }));
    await userEvent.type(screen.getByLabelText('Titular de la cuenta'), 'Instituto Andino');
    await userEvent.type(screen.getByLabelText('Banco'), 'Banco del Pacífico');
    await userEvent.type(screen.getByLabelText('País'), 'EC');
    await userEvent.type(screen.getByLabelText('Número de cuenta'), '220133445566');
    await userEvent.type(screen.getByLabelText('Documento del titular'), '1790012345001');
    await userEvent.click(screen.getByRole('button', { name: 'Solicitar retiro' }));
    await waitFor(() => expect(writes()).toHaveLength(1));
    await screen.findByText('Solicitud enviada. Te avisaremos cuando se procese.');
    await waitFor(() => expect(client.getMutationCache().getAll()).toHaveLength(0));
    const dump = JSON.stringify([...Object.entries(localStorage), ...Object.entries(sessionStorage)]) + JSON.stringify(client.getQueryCache().getAll().map((q) => q.state.data)) + window.location.href;
    expect(dump).not.toContain('220133445566');
    expect(dump).not.toContain('1790012345001');
    expect(calls.every((c) => !c.url.includes('220133445566'))).toBe(true);
  });

  it('validates the amount against the minimum and the available balance before sending', async () => {
    mockApi();
    render(<WithdrawalsView initialSummary={summary()} initialHistory={[]} />);
    await userEvent.type(amount(), '10');
    await userEvent.type(screen.getByLabelText('Correo de PayPal'), 'pagos@instituto.test');
    await userEvent.click(screen.getByRole('button', { name: 'Solicitar retiro' }));
    expect(await screen.findByText(`El retiro mínimo es ${usd(2_000)}.`)).toBeInTheDocument();
    await userEvent.clear(amount());
    await userEvent.type(amount(), '150');
    await userEvent.click(screen.getByRole('button', { name: 'Solicitar retiro' }));
    expect(await screen.findByText(`Supera tu saldo disponible (${usd(10_000)}).`)).toBeInTheDocument();
    expect(writes()).toHaveLength(0);
  });

  it('when the commission changed since the preview it refetches the terms, explains it and confirms the new commission next time', async () => {
    let posts = 0;
    mockApi({
      'POST tenant/withdrawals': () => (++posts === 1 ? problem(409, 'WITHDRAWAL_TERMS_CHANGED', { commissionPct: 15, minCents: 2_000 })
        : Response.json(wd({ commissionPct: 15, commissionCents: 1_500, netCents: 8_500 }), { status: 201 })),
      'GET tenant/withdrawals/summary': () => Response.json(summary({ commissionPct: 15 })),
    });
    const { container } = render(<WithdrawalsView initialSummary={summary()} initialHistory={[]} />);
    await userEvent.type(amount(), '100');
    await userEvent.type(screen.getByLabelText('Correo de PayPal'), 'pagos@instituto.test');
    await userEvent.click(screen.getByRole('button', { name: 'Solicitar retiro' }));
    expect(await screen.findByText('Las condiciones cambiaron: revisa la comisión actual y vuelve a confirmar.')).toBeInTheDocument();
    expect(screen.queryByText('detalle crudo del servidor')).toBeNull();
    expect(await screen.findByText(`Recibirás aprox. ${usd(8_500)} (comisión del 15 %). Se procesa en hasta 24 h.`)).toBeInTheDocument();
    expect(writes()[0]!.body).toMatchObject({ expectedCommissionPct: 10 });
    await expectNoA11yViolations(container);
    await userEvent.click(screen.getByRole('button', { name: 'Solicitar retiro' }));
    await waitFor(() => expect(writes()).toHaveLength(2));
    expect(writes()[1]!.body).toMatchObject({ amountCents: 10_000, expectedCommissionPct: 15 });
  });

  it.each([
    ['WITHDRAWAL_UNAVAILABLE', 422, {}, /Los retiros no están disponibles ahora mismo/],
    ['WITHDRAWAL_OPEN', 409, {}, /Ya tienes una solicitud de retiro en curso/],
    ['WITHDRAWAL_BELOW_MIN', 422, { minCents: 3_000 }, `El retiro mínimo es ${usd(3_000)}.`],
    ['WITHDRAWAL_INSUFFICIENT', 422, { availableCents: 4_000 }, `Supera tu saldo disponible (${usd(4_000)}).`],
    ['RATE_LIMITED', 429, {}, /Espera un minuto/],
  ])('maps the backend code %s to its own message', async (code, status, extra, text) => {
    mockApi({ 'POST tenant/withdrawals': () => problem(status, code, extra) });
    render(<WithdrawalsView initialSummary={summary()} initialHistory={[]} />);
    await userEvent.type(amount(), '100');
    await userEvent.type(screen.getByLabelText('Correo de PayPal'), 'pagos@instituto.test');
    await userEvent.click(screen.getByRole('button', { name: 'Solicitar retiro' }));
    expect(await screen.findByText(text)).toBeInTheDocument();
    expect(screen.queryByText('detalle crudo del servidor')).toBeNull();
  });

  it('an open request replaces the form, shows only the hint and can be cancelled while REQUESTED', async () => {
    mockApi({ 'POST tenant/withdrawals/w-1/cancel': () => Response.json(wd({ status: 'CANCELLED' })) });
    const { container } = render(<WithdrawalsView initialSummary={summary({ availableCents: 0, open: wd() })} initialHistory={[wd()]} />);
    expect(screen.queryByLabelText('Importe a retirar (USD)')).toBeNull();
    expect(screen.getByText('Solicitud en curso')).toBeInTheDocument();
    expect(screen.getAllByText(/pa\*\*\*@instituto\.test/).length).toBeGreaterThan(0);
    await expectNoA11yViolations(container);
    await userEvent.click(screen.getByRole('button', { name: 'Cancelar solicitud' }));
    const dialog = await screen.findByRole('alertdialog');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Cancelar solicitud' }));
    await waitFor(() => expect(writes()).toEqual([{ url: 'tenant/withdrawals/w-1/cancel', method: 'POST', body: {} }]));
  });

  it('an approved request cannot be cancelled from here', () => {
    mockApi();
    render(<WithdrawalsView initialSummary={summary({ open: wd({ status: 'APPROVED' }) })} initialHistory={[]} />);
    expect(screen.queryByRole('button', { name: 'Cancelar solicitud' })).toBeNull();
    expect(screen.getByText(/La plataforma aprobó tu retiro/)).toBeInTheDocument();
  });

  it('below the minimum or with a negative balance there is no form', () => {
    mockApi();
    const { unmount } = render(<WithdrawalsView initialSummary={summary({ availableCents: 1_500 })} initialHistory={[]} />);
    expect(screen.getByText(`Necesitas al menos ${usd(2_000)} disponibles para solicitar un retiro.`)).toBeInTheDocument();
    unmount();
    render(<WithdrawalsView initialSummary={summary({ availableCents: -3_000 })} initialHistory={[]} />);
    expect(screen.getByText(/Tu saldo es negativo/)).toBeInTheDocument();
    expect(screen.queryByLabelText('Importe a retirar (USD)')).toBeNull();
  });

  it('without commission it shows no fee in the description, the preview or the history', async () => {
    mockApi();
    render(<WithdrawalsView initialSummary={summary({ commissionPct: 0 })} initialHistory={[wd({ commissionPct: 0, commissionCents: 0, netCents: 10_000 })]} />);
    expect(screen.getByText(`Mínimo ${usd(2_000)}. Retirar no tiene comisión.`)).toBeInTheDocument();
    await userEvent.type(amount(), '100');
    expect(screen.getByText(`Recibirás ${usd(10_000)}, sin comisión. Se procesa en hasta 24 h.`)).toBeInTheDocument();
    expect(screen.queryByRole('columnheader', { name: 'Comisión' })).toBeNull();
  });

  it('the history shows the status, the payment reference and the rejection reason', () => {
    mockApi();
    render(<WithdrawalsView initialSummary={summary()} initialHistory={[
      wd({ id: 'w-2', status: 'PAID', paidReference: 'PP-123', paidAt: '2026-10-15T10:00:00Z' }),
      wd({ id: 'w-3', status: 'REJECTED', rejectReason: 'Correo incorrecto' }),
    ]} />);
    expect(screen.getByText('Pagado')).toBeInTheDocument();
    expect(screen.getByText(/Referencia PP-123/)).toBeInTheDocument();
    expect(screen.getByText('Motivo: Correo incorrecto')).toBeInTheDocument();
  });

  it('an empty first page says there are no withdrawals yet', () => {
    mockApi();
    render(<WithdrawalsView initialSummary={summary()} initialHistory={[]} />);
    expect(screen.getByText('Aún no has solicitado retiros.')).toBeInTheDocument();
  });

  it('a failed history page shows the error with retry and never the «no withdrawals» text', async () => {
    const full = Array.from({ length: 20 }, (_, i) => wd({ id: `w-${i}` }));
    mockApi({ 'GET tenant/withdrawals': () => problem(500, 'INTERNAL') });
    render(<WithdrawalsView initialSummary={summary()} initialHistory={full} />);
    await userEvent.click(screen.getByRole('button', { name: 'Siguiente' }));
    expect(await screen.findByText('No se pudo cargar el historial de retiros.')).toBeInTheDocument();
    expect(screen.queryByText('Aún no has solicitado retiros.')).toBeNull();
    expect(screen.queryByText('No hay más solicitudes.')).toBeNull();
    await userEvent.click(screen.getByRole('button', { name: 'Reintentar' }));
    await waitFor(() => expect(calls.filter((c) => c.url.startsWith('tenant/withdrawals?page=1')).length).toBeGreaterThan(1));
  });

  it('a successful but empty later page says there are no more requests', async () => {
    const full = Array.from({ length: 20 }, (_, i) => wd({ id: `w-${i}` }));
    mockApi({ 'GET tenant/withdrawals': () => Response.json([]) });
    render(<WithdrawalsView initialSummary={summary()} initialHistory={full} />);
    await userEvent.click(screen.getByRole('button', { name: 'Siguiente' }));
    expect(await screen.findByText('No hay más solicitudes.')).toBeInTheDocument();
  });

  it('a cancel that loses the race says so, refreshes the balance and shows the load error with retry if that fails', async () => {
    mockApi({
      'POST tenant/withdrawals/w-1/cancel': () => problem(409, 'WITHDRAWAL_STATE'),
      'GET tenant/withdrawals/summary': () => problem(500, 'INTERNAL'),
    });
    render(<WithdrawalsView initialSummary={summary({ availableCents: 7_000, open: wd() })} initialHistory={[]} />);
    await userEvent.click(screen.getByRole('button', { name: 'Cancelar solicitud' }));
    const dialog = await screen.findByRole('alertdialog');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Cancelar solicitud' }));
    expect(await screen.findByText('La solicitud ya no se puede cancelar: la plataforma la está procesando.')).toBeInTheDocument();
    expect(await screen.findByText('No se pudo cargar tu saldo de retiros.')).toBeInTheDocument();
    expect(screen.getByText(usd(7_000))).toBeInTheDocument();   // se conserva el último saldo conocido
    expect(screen.getByRole('button', { name: 'Reintentar' })).toBeInTheDocument();
  });

  it('cada celda de datos lleva la etiqueta de su columna', () => {
    mockApi();
    render(<WithdrawalsView initialSummary={summary()} initialHistory={[wd({})]} />);
    expectStackedLabels();
  });
});

describe('admin.withdrawals messages', () => {
  it('keeps es and en in parity', () => {
    const keys = (o: Record<string, unknown>) => Object.keys(o).sort();
    expect(keys(en.admin.withdrawals)).toEqual(keys(es.admin.withdrawals));
  });
});
