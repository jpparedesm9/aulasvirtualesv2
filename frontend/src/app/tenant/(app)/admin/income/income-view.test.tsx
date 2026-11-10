import { expectNoA11yViolations } from '@/test/a11y';
import { expectStackedLabels } from '@/test/stacked-table';
import { renderWithProviders as render, screen, userEvent, within } from '@/test/render';
import type { IncomeView as Income, MemberRow, MembershipPaymentRow } from '@/lib/membership/types';
import { IncomeView } from './income-view';

const months = Array.from({ length: 12 }, (_, i) => ({ month: `2026-${String(i + 1).padStart(2, '0')}`, grossCents: i === 11 ? 3000 : 0, refundsCents: i === 11 ? 500 : 0,
  feesCents: i === 11 ? 252 : 0, commissionCents: i === 11 ? 300 : 0, netCents: i === 11 ? 1948 : 0 }));
const income: Income = { availableCents: 1200, pendingCents: 3000, months, activeMembers: 2, mrrCents: 3000, holdDays: 7 };
const member: MemberRow = { subscriptionId: 's1', userId: 'u1', displayName: 'Ana Pérez', email: 'ana@x.test', status: 'ACTIVE', source: 'PAYPAL', priceCents: 1500,
  currentPeriodEnd: '2099-11-14T00:00:00Z', cancelAtPeriodEnd: true, createdAt: '2026-10-14T00:00:00Z',
  cancelRequestedAt: null, cancelOrigin: null, cancelReasonCode: null, cancelReasonText: null, cancelPending: false };
const payment: MembershipPaymentRow = { id: 'p1', memberName: null, amountCents: 1500, status: 'REFUNDED', paidAt: '2026-10-14T00:00:00Z', refundedAt: '2026-10-15T00:00:00Z',
  feeCents: 111, commissionCents: 150, netCents: 1239 };

function mockApi(view: Income = income) {
  const urls: string[] = [];
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
    const url = String(input);
    urls.push(url);
    if (url.includes('/membership/members')) return Response.json({ content: [member], totalElements: 1, page: 0, size: 20 });
    if (url.includes('/membership/payments')) return Response.json({ content: [payment], totalElements: 1, page: 0, size: 20 });
    return Response.json(view);
  });
  return urls;
}

type Resp = () => Response | Promise<Response>;
const page = (content: unknown[]) => Response.json({ content, totalElements: content.length, page: 0, size: 20 });
/** Cada consulta responde por separado (resumen, miembros, pagos) para probar carga, error, vacío y datos. */
function mockRoutes(routes: { income?: Resp; members?: Resp; payments?: Resp }) {
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
    const url = String(input);
    const route = url.includes('/membership/members') ? routes.members : url.includes('/membership/payments') ? routes.payments : routes.income;
    if (route) return route();
    return url.includes('/membership/members') || url.includes('/membership/payments') ? page([]) : Response.json(income);
  });
}
const failing = () => new Response(JSON.stringify({ status: 500, code: 'INTERNAL', detail: 'x' }), { status: 500, headers: { 'content-type': 'application/problem+json' } });
const never: Resp = () => new Promise<Response>(() => undefined);

describe('IncomeView', () => {
  afterEach(() => vi.restoreAllMocks());

  it('shows balance, members and payments', async () => {
    mockApi();
    const { container } = render(<IncomeView initial={income} locale="es" />);
    expect(screen.getByText('Disponible')).toBeInTheDocument();
    expect(screen.getByText('En retención')).toBeInTheDocument();
    expect(screen.getByText(/12,00/)).toBeInTheDocument();
    expect(screen.getByText('Disponible 7 días después de cada cobro')).toBeInTheDocument();
    expect(screen.queryByText(/saldo disponible es negativo/)).not.toBeInTheDocument();
    const members = await screen.findByRole('table', { name: 'Miembros' });
    expect(await within(members).findByText('Ana Pérez')).toBeInTheDocument();
    expect(await within(members).findByText(/Cancelada, termina el/)).toBeInTheDocument();
    const payments = await screen.findByRole('table', { name: 'Pagos' });
    expect(await within(payments).findByText('Reembolsado')).toBeInTheDocument();
    expect(await within(payments).findByText('Miembro eliminado')).toBeInTheDocument();
    await expectNoA11yViolations(container);
  });

  it('says that the monthly series is net by month of the sale', () => {
    mockApi();
    render(<IncomeView initial={income} locale="es" />);
    expect(screen.getByText(/Neto por mes de la venta/)).toBeVisible();
    expect(screen.getByRole('img', { name: 'Ingresos netos por mes' })).toBeInTheDocument();
  });

  it('breaks each month into gross, refunds, fees, commission and what the institution receives', () => {
    mockApi();
    render(<IncomeView initial={income} locale="es" />);
    const table = screen.getByRole('table', { name: 'Detalle por mes' });
    for (const col of ['Bruto', 'Reembolsos', 'Tarifa del procesador', 'Comisión', 'Neto']) expect(within(table).getByRole('columnheader', { name: col })).toBeInTheDocument();
    const row = within(table).getByRole('row', { name: /dic/i });
    expect(row).toHaveTextContent(/30,00/);
    expect(row).toHaveTextContent(/5,00/);
    expect(row).toHaveTextContent(/2,52/);
    expect(row).toHaveTextContent(/3,00/);
    expect(row).toHaveTextContent(/19,48/);
    expect(within(table).getAllByRole('row')).toHaveLength(2);   // solo los meses con movimiento
  });

  it('shows the fee, the commission and the net of each payment', async () => {
    mockApi();
    render(<IncomeView initial={income} locale="es" />);
    const payments = await screen.findByRole('table', { name: 'Pagos' });
    for (const col of ['Tarifa', 'Comisión', 'Neto']) expect(within(payments).getByRole('columnheader', { name: col })).toBeInTheDocument();
    const row = await within(payments).findByRole('row', { name: /Miembro eliminado/ });
    expect(row).toHaveTextContent(/1,11/);
    expect(row).toHaveTextContent(/1,50/);
    expect(row).toHaveTextContent(/1,50/);
    expect(row).not.toHaveTextContent(/12,39/);   // reembolsado: sin neto
  });

  it('explains a negative balance without alarm', async () => {
    const negative = { ...income, availableCents: -1250 };
    mockApi(negative);
    const { container } = render(<IncomeView initial={negative} locale="es" />);
    const note = screen.getByText(/saldo disponible es negativo/);
    expect(note.closest('[role="status"]')).not.toBeNull();
    expect(screen.queryByRole('alert')).not.toBeInTheDocument();
    expect(screen.getByText(/-12,50/)).toBeInTheDocument();
    await screen.findByRole('table', { name: 'Pagos' });
    await expectNoA11yViolations(container);
  });

  it('filters members by status', async () => {
    const urls = mockApi();
    render(<IncomeView initial={income} locale="es" />);
    await screen.findByRole('table', { name: 'Miembros' });
    await userEvent.click(screen.getByRole('combobox', { name: 'Estado' }));
    await userEvent.click(await screen.findByRole('option', { name: 'Vencida' }));
    await vi.waitFor(() => expect(urls.some((u) => u.includes('/members?page=0&size=20&status=EXPIRED'))).toBe(true));
  });

  describe.each([
    { name: 'members', table: 'Miembros', empty: 'Aún no hay miembros.', row: member, cell: 'Ana Pérez' },
    { name: 'payments', table: 'Pagos', empty: 'Aún no hay pagos.', row: payment, cell: 'Reembolsado' },
  ] as const)('$name list', ({ name, table, empty, row, cell }) => {
    const key = name === 'members' ? 'members' : 'payments';

    it('shows a busy state, not the empty text, while loading', () => {
      mockRoutes({ [key]: never });
      render(<IncomeView initial={income} locale="es" />);
      expect(screen.getAllByRole('status', { busy: true }).length).toBeGreaterThan(0);
      expect(screen.queryByText(empty)).not.toBeInTheDocument();
      expect(screen.queryByRole('table', { name: table })).not.toBeInTheDocument();
    });

    it('shows an error with retry instead of the empty text', async () => {
      let fail = true;
      mockRoutes({ [key]: () => (fail ? failing() : page([row])) });
      const { container } = render(<IncomeView initial={income} locale="es" />);
      const alert = await screen.findByRole('alert');
      expect(alert).toHaveTextContent('No pudimos cargar estos datos');
      expect(screen.queryByText(empty)).not.toBeInTheDocument();
      await expectNoA11yViolations(container);
      fail = false;
      await userEvent.click(within(alert).getByRole('button', { name: 'Reintentar' }));
      expect(await within(await screen.findByRole('table', { name: table })).findByText(cell)).toBeInTheDocument();
      expect(screen.queryByRole('alert')).not.toBeInTheDocument();
    });

    it('shows the empty text only on a successful empty page', async () => {
      mockRoutes({ [key]: () => page([]) });
      render(<IncomeView initial={income} locale="es" />);
      expect(await screen.findByText(empty)).toBeInTheDocument();
    });

    it('shows the rows when populated', async () => {
      mockRoutes({ [key]: () => page([row]) });
      render(<IncomeView initial={income} locale="es" />);
      expect(await within(await screen.findByRole('table', { name: table })).findByText(cell)).toBeInTheDocument();
    });
  });

  describe('summary', () => {
    it('shows a busy state while loading and no figures', () => {
      mockRoutes({ income: never });
      render(<IncomeView locale="es" />);
      expect(screen.getAllByRole('status', { busy: true }).length).toBeGreaterThan(0);
      expect(screen.queryByText('Disponible')).not.toBeInTheDocument();
    });

    it('shows an error with retry and then the figures', async () => {
      let fail = true;
      mockRoutes({ income: () => (fail ? failing() : Response.json(income)) });
      const { container } = render(<IncomeView locale="es" />);
      const alert = await screen.findByRole('alert');
      expect(alert).toHaveTextContent('No pudimos cargar estos datos');
      expect(screen.queryByText('Disponible')).not.toBeInTheDocument();
      await expectNoA11yViolations(container);
      fail = false;
      await userEvent.click(within(alert).getByRole('button', { name: 'Reintentar' }));
      expect(await screen.findByText('Disponible')).toBeInTheDocument();
    });

    it('shows the figures when populated, including zero', async () => {
      const zero = { ...income, availableCents: 0, pendingCents: 0, activeMembers: 0, mrrCents: 0 };
      mockRoutes({ income: () => Response.json(zero) });
      render(<IncomeView locale="es" />);
      expect(await screen.findByText('Disponible')).toBeInTheDocument();
      expect(screen.getByText('Miembros activos')).toBeInTheDocument();
    });
  });

  describe('cancellation in the members list', () => {
    const base = { ...member, cancelAtPeriodEnd: false, currentPeriodEnd: '2099-11-14T00:00:00Z' };
    const rows: MemberRow[] = [
      { ...base, subscriptionId: 'a', userId: 'ua', displayName: 'Pendiente Uno', cancelAtPeriodEnd: true, cancelPending: true, cancelRequestedAt: '2026-11-01T00:00:00Z', cancelOrigin: 'SELF' },
      { ...base, subscriptionId: 'b', userId: 'ub', displayName: 'Fallido Dos', status: 'PAST_DUE', cancelAtPeriodEnd: true },
      { ...base, subscriptionId: 'c', userId: 'uc', displayName: 'Cancelada Tres', cancelAtPeriodEnd: true, cancelRequestedAt: '2026-11-02T00:00:00Z', cancelOrigin: 'ADMIN', cancelReasonCode: 'PRICE', cancelReasonText: 'Muy caro' },
      { ...base, subscriptionId: 'd', userId: 'ud', displayName: 'Activa Cuatro' },
    ];
    const rowOf = async (name: string) => within(await screen.findByRole('table', { name: 'Miembros' })).getByRole('row', { name: new RegExp(name) });

    it('picks the status by precedence: pending cancellation, failed payment, cancelled until, active', async () => {
      mockRoutes({ members: () => page(rows) });
      render(<IncomeView initial={income} locale="es" />);
      await screen.findByText('Pendiente Uno');
      expect(await rowOf('Pendiente Uno')).toHaveTextContent('Baja pendiente de confirmar');
      expect(await rowOf('Fallido Dos')).toHaveTextContent('Pago fallido');
      expect(await rowOf('Fallido Dos')).not.toHaveTextContent('Cancelada, termina el');
      expect(await rowOf('Cancelada Tres')).toHaveTextContent(/Cancelada, termina el 14 nov 2099/);
      expect(await rowOf('Activa Cuatro')).toHaveTextContent('Activa');
    });

    it('shows who asked for the cancellation and why', async () => {
      mockRoutes({ members: () => page(rows) });
      render(<IncomeView initial={income} locale="es" />);
      await screen.findByText('Cancelada Tres');
      expect(await rowOf('Cancelada Tres')).toHaveTextContent(/Administración/);
      expect(await rowOf('Cancelada Tres')).toHaveTextContent(/El precio/);
      expect(await rowOf('Cancelada Tres')).toHaveTextContent(/Muy caro/);
      expect(await rowOf('Pendiente Uno')).toHaveTextContent(/El miembro/);
    });

    it('offers to cancel only the members that can still be cancelled', async () => {
      mockRoutes({ members: () => page(rows) });
      render(<IncomeView initial={income} locale="es" />);
      await screen.findByText('Activa Cuatro');
      expect(within(await rowOf('Activa Cuatro')).getByRole('button', { name: /Cancelar suscripción/ })).toBeInTheDocument();
      expect(within(await rowOf('Fallido Dos')).queryByRole('button', { name: /Cancelar suscripción/ })).toBeNull();
      expect(within(await rowOf('Cancelada Tres')).queryByRole('button', { name: /Cancelar suscripción/ })).toBeNull();
      expect(within(await rowOf('Pendiente Uno')).queryByRole('button', { name: /Cancelar suscripción/ })).toBeNull();
    });

    it('opens the cancellation dialog for the member and consults its preview', async () => {
      const urls: string[] = [];
      vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
        const url = String(input);
        urls.push(url);
        if (url.includes('/cancel-preview')) return Response.json({ cancellable: true, periodEnd: '2099-11-14T00:00:00Z', refundable: true, refundDebitCents: 1500, refundBlocked: null });
        if (url.includes('/membership/members')) return page(rows);
        if (url.includes('/membership/payments')) return page([]);
        return Response.json(income);
      });
      render(<IncomeView initial={income} locale="es" />);
      await screen.findByText('Activa Cuatro');
      await userEvent.click(within(await rowOf('Activa Cuatro')).getByRole('button', { name: /Cancelar suscripción/ }));
      const dialog = await screen.findByRole('alertdialog');
      expect(dialog).toHaveTextContent('Activa Cuatro');
      expect(await within(dialog).findByRole('checkbox', { name: /Reembolsar el último pago/ })).toBeEnabled();
      expect(urls).toContain('/bff/tenant/membership/members/ud/cancel-preview');
    });

    it('labels the successor row of a kept subscription so it is not mistaken for a duplicate', async () => {
      const kept = { ...base, userId: 'uk', displayName: 'Mantiene Cinco' };
      mockRoutes({ members: () => page([
        { ...kept, subscriptionId: 'k1', cancelAtPeriodEnd: true, cancelRequestedAt: '2026-11-02T00:00:00Z', cancelOrigin: 'SELF', createdAt: '2026-09-01T00:00:00Z' },
        { ...kept, subscriptionId: 'k2', createdAt: '2026-11-05T00:00:00Z' },
      ]) });
      render(<IncomeView initial={income} locale="es" />);
      await screen.findAllByText('Mantiene Cinco');
      const table = await screen.findByRole('table', { name: 'Miembros' });
      expect(within(table).getAllByText('Continuación de la suscripción cancelada')).toHaveLength(1);
      const [first, second] = within(table).getAllByRole('row').slice(1);
      expect(first).not.toHaveTextContent('Continuación de la suscripción cancelada');
      expect(second).toHaveTextContent('Continuación de la suscripción cancelada');
    });

    it('summarizes the reasons for leaving of the last 30 days', async () => {
      const day = (n: number) => new Date(Date.now() - n * 86_400_000).toISOString();
      mockRoutes({ members: () => page([
        { ...base, subscriptionId: 'r1', userId: 'r1', cancelRequestedAt: day(2), cancelReasonCode: 'PRICE' },
        { ...base, subscriptionId: 'r2', userId: 'r2', cancelRequestedAt: day(5), cancelReasonCode: 'PRICE' },
        { ...base, subscriptionId: 'r3', userId: 'r3', cancelRequestedAt: day(9), cancelReasonCode: 'TECHNICAL' },
        { ...base, subscriptionId: 'r4', userId: 'r4', cancelRequestedAt: day(45), cancelReasonCode: 'CONTENT' },
        { ...base, subscriptionId: 'r5', userId: 'r5', cancelRequestedAt: day(1), cancelReasonCode: null },
      ]) });
      render(<IncomeView initial={income} locale="es" />);
      const list = await screen.findByRole('list', { name: 'Motivos de baja de los últimos 30 días' });
      const items = within(list).getAllByRole('listitem').map((li) => li.textContent);
      expect(items).toEqual(['El precio: 2', 'Problemas técnicos: 1']);
    });

    it('hides the summary when nobody left in the last 30 days', async () => {
      mockRoutes({ members: () => page([base]) });
      render(<IncomeView initial={income} locale="es" />);
      await screen.findByText('Ana Pérez');
      expect(screen.queryByRole('list', { name: 'Motivos de baja de los últimos 30 días' })).toBeNull();
    });
  });

  it('cada celda de datos lleva la etiqueta de su columna', async () => {
    mockApi();
    render(<IncomeView initial={income} locale="es" />);
    await screen.findByRole('table', { name: 'Miembros' });
    await within(await screen.findByRole('table', { name: 'Pagos' })).findByText('Reembolsado');
    expectStackedLabels();
  });
});
