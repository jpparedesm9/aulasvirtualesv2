import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { formatUsd } from '@/lib/billing/money';
import type { PlatformWithdrawalDetail, PlatformWithdrawalRow } from '@/lib/platform-withdrawals/types';
import { WithdrawalDetail } from './withdrawal-detail';

const usd = (cents: number) => formatUsd(cents, 'es').replace(/\s/g, ' ');
const row = (over: Partial<PlatformWithdrawalRow> = {}): PlatformWithdrawalRow => ({
  id: 'w-1', status: 'REQUESTED', grossCents: 10_000, commissionPct: 10, commissionCents: 1_000, netCents: 9_000, method: 'BANK', destinationHint: '···· 5566',
  requestedAt: '2026-10-14T10:00:00Z', decidedAt: null, paidAt: null, paidReference: null, rejectReason: null,
  tenantId: 't-1', tenantSlug: 'instituto-a', tenantName: 'Instituto A', tenantAvailableCents: 0, ...over,
});
const detail = (over: Partial<PlatformWithdrawalDetail> = {}): PlatformWithdrawalDetail => ({
  withdrawal: row(),
  destination: { method: 'BANK', paypalEmail: null, holderName: 'Instituto Andino', bankName: 'Banco del Pacífico', country: 'EC', accountType: 'SAVINGS',
    accountNumber: '220133445566', documentId: '1790012345001' },
  destinationReadable: true,
  destinationIssue: null,
  tenantPendingCents: 0,
  events: [{ action: 'REQUESTED', actorKind: 'TENANT_USER', actorId: 'u-1', at: '2026-10-14T10:00:00Z', detail: null }],
  ...over,
});

interface Call { url: string; method: string; body: unknown }
let calls: Call[];
function mockApi(routes: Record<string, () => Response>) {
  calls = [];
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const method = init?.method ?? 'GET';
    const url = String(input).replace('/bff/', '');
    calls.push({ url, method, body: init?.body ? JSON.parse(String(init.body)) : undefined });
    const route = routes[`${method} ${url.split('?')[0]}`];
    return route ? route() : Response.json([]);
  });
}
const problem = (status: number, code: string) => new Response(JSON.stringify({ status, code, detail: code }), { status, headers: { 'content-type': 'application/problem+json' } });
const detailGets = () => calls.filter((c) => c.method === 'GET' && c.url === 'platform/withdrawals/w-1');
const posts = () => calls.filter((c) => c.method === 'POST');

describe('WithdrawalDetail', () => {
  beforeEach(() => { vi.restoreAllMocks(); localStorage.clear(); sessionStorage.clear(); });

  it('shows the data to pay with copy buttons and warns that opening it is audited', async () => {
    mockApi({});
    const { container } = render(<WithdrawalDetail id="w-1" initial={detail()} />);
    expect(screen.getByText('220133445566')).toBeInTheDocument();
    expect(screen.getByText('1790012345001')).toBeInTheDocument();
    expect(screen.getByText('Datos sensibles: cada vez que se abre esta página queda registrado en la auditoría.')).toBeInTheDocument();
    expect(screen.getAllByRole('button', { name: 'Copiar' })).toHaveLength(2);
    expect(screen.getByRole('link', { name: 'Libro mayor de Instituto A' })).toHaveAttribute('href', '/console/billing/ledger/t-1');
    expect(screen.getByText(usd(9_000))).toBeInTheDocument();
    await expectNoA11yViolations(container);
  });

  it('shows the PayPal email for a PayPal destination and keeps it out of the browser storage', () => {
    mockApi({});
    render(<WithdrawalDetail id="w-1" initial={detail({ withdrawal: row({ method: 'PAYPAL' }),
      destination: { method: 'PAYPAL', paypalEmail: 'pagos@instituto.test', holderName: null, bankName: null, country: null, accountType: null, accountNumber: null, documentId: null } })} />);
    expect(screen.getByText('pagos@instituto.test')).toBeInTheDocument();
    expect(screen.getAllByRole('button', { name: 'Copiar' })).toHaveLength(1);
    expect(JSON.stringify({ ...localStorage })).not.toContain('pagos@instituto.test');
    expect(JSON.stringify({ ...sessionStorage })).not.toContain('pagos@instituto.test');
  });

  it('shows the balance context and the read entries of the history', () => {
    mockApi({});
    render(<WithdrawalDetail id="w-1" initial={detail({ tenantPendingCents: 4_500, events: [
      { action: 'REQUESTED', actorKind: 'TENANT_USER', actorId: 'u-1', at: '2026-10-14T10:00:00Z', detail: null },
      { action: 'DESTINATION_READ', actorKind: 'PLATFORM_USER', actorId: 'p-1', at: '2026-10-14T11:00:00Z', detail: null },
    ] })} />);
    expect(screen.getByText(usd(4_500))).toBeInTheDocument();
    expect(screen.getByText('Datos de pago consultados')).toBeInTheDocument();
  });

  it('approves a requested withdrawal and updates it without asking for the detail again', async () => {
    mockApi({ 'POST platform/withdrawals/w-1/approve': () => Response.json(row({ status: 'APPROVED', decidedAt: '2026-10-14T12:00:00Z' })) });
    render(<WithdrawalDetail id="w-1" initial={detail()} />);
    await userEvent.click(screen.getByRole('button', { name: 'Aprobar' }));
    await userEvent.click(within(await screen.findByRole('alertdialog')).getByRole('button', { name: 'Aprobar' }));
    expect(await screen.findByRole('button', { name: 'Marcar pagado' })).toBeInTheDocument();
    expect(posts()).toEqual([{ url: 'platform/withdrawals/w-1/approve', method: 'POST', body: {} }]);
    expect(detailGets()).toHaveLength(0);
    // La línea de tiempo se completa en la caché y el libro mayor de la institución se relee (no descifra nada)
    expect(screen.getByText('Aprobado')).toBeInTheDocument();
    await waitFor(() => expect(calls.some((c) => c.method === 'GET' && c.url === 'platform/ledger/t-1')).toBe(true));
  });

  it('marks an approved withdrawal as paid with a required reference', async () => {
    mockApi({ 'POST platform/withdrawals/w-1/paid': () => Response.json(row({ status: 'PAID', paidReference: 'PP-123', paidAt: '2026-10-15T10:00:00Z' })) });
    render(<WithdrawalDetail id="w-1" initial={detail({ withdrawal: row({ status: 'APPROVED' }) })} />);
    await userEvent.click(screen.getByRole('button', { name: 'Marcar pagado' }));
    const dialog = await screen.findByRole('dialog');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Marcar pagado' }));
    expect(await within(dialog).findByText('Este campo es obligatorio.')).toBeInTheDocument();
    expect(within(dialog).getByText(/No distingue mayúsculas de minúsculas/)).toBeInTheDocument();   // F4: el backend la normaliza
    await userEvent.type(within(dialog).getByLabelText('Referencia del pago'), 'PP-123');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Marcar pagado' }));
    await waitFor(() => expect(posts()).toEqual([{ url: 'platform/withdrawals/w-1/paid', method: 'POST', body: { reference: 'PP-123' } }]));
    expect(await screen.findByText(/con la referencia PP-123/)).toBeInTheDocument();
    expect(detailGets()).toHaveLength(0);
  });

  it('trims the reference and refuses control characters without calling the backend', async () => {
    mockApi({ 'POST platform/withdrawals/w-1/paid': () => Response.json(row({ status: 'PAID', paidReference: 'PP-1', paidAt: '2026-10-15T10:00:00Z' })) });
    render(<WithdrawalDetail id="w-1" initial={detail({ withdrawal: row({ status: 'APPROVED' }) })} />);
    await userEvent.click(screen.getByRole('button', { name: 'Marcar pagado' }));
    const dialog = await screen.findByRole('dialog');
    const input = within(dialog).getByLabelText('Referencia del pago');
    await userEvent.type(input, 'PP\u202E1');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Marcar pagado' }));
    expect(await within(dialog).findByText('No uses saltos de línea ni caracteres de control.')).toBeInTheDocument();
    expect(posts()).toHaveLength(0);
    await userEvent.clear(input);
    await userEvent.type(input, '  PP-1  ');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Marcar pagado' }));
    await waitFor(() => expect(posts()).toEqual([{ url: 'platform/withdrawals/w-1/paid', method: 'POST', body: { reference: 'PP-1' } }]));
  });

  it('a reference already used elsewhere is explained and the dialog stays open', async () => {
    mockApi({ 'POST platform/withdrawals/w-1/paid': () => problem(409, 'CONFLICT') });
    render(<WithdrawalDetail id="w-1" initial={detail({ withdrawal: row({ status: 'APPROVED' }) })} />);
    await userEvent.click(screen.getByRole('button', { name: 'Marcar pagado' }));
    const dialog = await screen.findByRole('dialog');
    await userEvent.type(within(dialog).getByLabelText('Referencia del pago'), 'PP-1');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Marcar pagado' }));
    expect(await screen.findByText('Esa referencia ya se registró en otro retiro.')).toBeInTheDocument();
    expect(screen.getByRole('dialog')).toBeInTheDocument();
  });

  it('a state change by someone else is explained and closes the dialog', async () => {
    mockApi({ 'POST platform/withdrawals/w-1/reject': () => problem(409, 'WITHDRAWAL_STATE') });
    render(<WithdrawalDetail id="w-1" initial={detail()} />);
    await userEvent.click(screen.getByRole('button', { name: 'Rechazar' }));
    const dialog = await screen.findByRole('dialog');
    await userEvent.type(within(dialog).getByLabelText('Motivo'), 'No coincide');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Rechazar' }));
    expect(await screen.findByText('El retiro cambió de estado. Recarga la página.')).toBeInTheDocument();
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
  });

  it('rejects with a reason', async () => {
    mockApi({ 'POST platform/withdrawals/w-1/reject': () => Response.json(row({ status: 'REJECTED', rejectReason: 'Cuenta no coincide' })) });
    render(<WithdrawalDetail id="w-1" initial={detail()} />);
    await userEvent.click(screen.getByRole('button', { name: 'Rechazar' }));
    const dialog = await screen.findByRole('dialog');
    expect(within(dialog).getByText(/Rechaza solo si el pago NO se envió: el saldo vuelve a la institución/)).toBeInTheDocument();
    await userEvent.type(within(dialog).getByLabelText('Motivo'), 'Cuenta no coincide');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Rechazar' }));
    await waitFor(() => expect(posts()).toEqual([{ url: 'platform/withdrawals/w-1/reject', method: 'POST', body: { reason: 'Cuenta no coincide' } }]));
    expect(await screen.findByText('Rechazado: Cuenta no coincide')).toBeInTheDocument();
  });

  const TOO_MANY = 'Demasiadas solicitudes: espera un minuto e inténtalo de nuevo.';

  it('a 429 on approve explains the wait and closes the confirmation', async () => {
    mockApi({ 'POST platform/withdrawals/w-1/approve': () => problem(429, 'RATE_LIMITED') });
    render(<WithdrawalDetail id="w-1" initial={detail()} />);
    await userEvent.click(screen.getByRole('button', { name: 'Aprobar' }));
    await userEvent.click(within(await screen.findByRole('alertdialog')).getByRole('button', { name: 'Aprobar' }));
    expect(await screen.findByText(TOO_MANY)).toBeInTheDocument();
    await waitFor(() => expect(screen.queryByRole('alertdialog')).toBeNull());
    expect(screen.getByRole('button', { name: 'Aprobar' })).toBeEnabled();
  });

  it.each([['reject', 'Rechazar', 'Motivo', 'Cuenta no coincide', { reason: 'Cuenta no coincide' }, 'REQUESTED'],
    ['paid', 'Marcar pagado', 'Referencia del pago', 'PP-1', { reference: 'PP-1' }, 'APPROVED']] as const)(
    'a 429 on %s explains the wait and keeps the dialog open to retry', async (path, button, label, value, body, status) => {
      mockApi({ [`POST platform/withdrawals/w-1/${path}`]: () => problem(429, 'RATE_LIMITED') });
      render(<WithdrawalDetail id="w-1" initial={detail({ withdrawal: row({ status }) })} />);
      await userEvent.click(screen.getByRole('button', { name: button }));
      const dialog = await screen.findByRole('dialog');
      await userEvent.type(within(dialog).getByLabelText(label), value);
      await userEvent.click(within(dialog).getByRole('button', { name: button }));
      expect(await screen.findByText(TOO_MANY)).toBeInTheDocument();
      expect(posts()).toEqual([{ url: `platform/withdrawals/w-1/${path}`, method: 'POST', body }]);
      expect(screen.getByRole('dialog')).toBeInTheDocument();
      expect(within(screen.getByRole('dialog')).getByRole('button', { name: 'Cancelar' })).toBeEnabled();
    });

  it('cannot be dismissed while the request is pending and a late conflict does not leak into the next opening', async () => {
    calls = [];
    let release!: (r: Response) => void;
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
      const method = init?.method ?? 'GET';
      calls.push({ url: String(input).replace('/bff/', ''), method, body: init?.body ? JSON.parse(String(init.body)) : undefined });
      if (method === 'POST') return new Promise<Response>((resolve) => { release = resolve; });
      return Response.json([]);
    });
    render(<WithdrawalDetail id="w-1" initial={detail({ withdrawal: row({ status: 'APPROVED' }) })} />);
    await userEvent.click(screen.getByRole('button', { name: 'Marcar pagado' }));
    const dialog = await screen.findByRole('dialog');
    await userEvent.type(within(dialog).getByLabelText('Referencia del pago'), 'PP-1');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Marcar pagado' }));
    await waitFor(() => expect(within(dialog).getByRole('button', { name: 'Cancelar' })).toBeDisabled());
    await userEvent.keyboard('{Escape}');
    expect(screen.getByRole('dialog')).toBeInTheDocument();
    release(problem(409, 'CONFLICT'));
    expect(await within(dialog).findByText('Esa referencia ya se registró en otro retiro.')).toBeInTheDocument();
    await userEvent.click(within(dialog).getByRole('button', { name: 'Cancelar' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    await userEvent.click(screen.getByRole('button', { name: 'Marcar pagado' }));
    const again = await screen.findByRole('dialog');
    expect(within(again).queryByText('Esa referencia ya se registró en otro retiro.')).toBeNull();
    expect(within(again).getByLabelText('Referencia del pago')).toHaveValue('');
  });

  it.each([['REQUESTED', 'Aprobar'], ['APPROVED', 'Marcar pagado']] as const)(
    'an unreadable destination on a %s withdrawal is explained, blocks %s and keeps reject available', async (status, blocked) => {
      mockApi({ 'POST platform/withdrawals/w-1/reject': () => Response.json(row({ status: 'REJECTED', rejectReason: 'Destino ilegible' })) });
      const { container } = render(<WithdrawalDetail id="w-1" initial={detail({ withdrawal: row({ status }), destination: null,
        destinationReadable: false, destinationIssue: 'DESTINATION_UNREADABLE' })} />);
      expect(screen.getByText('No se puede leer el destino (clave distinta o dato dañado).')).toBeInTheDocument();
      expect(screen.queryAllByRole('button', { name: 'Copiar' })).toHaveLength(0);
      expect(screen.getByRole('button', { name: blocked })).toBeDisabled();
      await expectNoA11yViolations(container);
      await userEvent.click(screen.getByRole('button', { name: 'Rechazar' }));
      const dialog = await screen.findByRole('dialog');
      await userEvent.type(within(dialog).getByLabelText('Motivo'), 'Destino ilegible');
      await userEvent.click(within(dialog).getByRole('button', { name: 'Rechazar' }));
      await waitFor(() => expect(posts()).toEqual([{ url: 'platform/withdrawals/w-1/reject', method: 'POST', body: { reason: 'Destino ilegible' } }]));
      expect(await screen.findByText('Rechazado: Destino ilegible')).toBeInTheDocument();
    });

  it('a server without the master key says so instead of showing the data', () => {
    mockApi({});
    render(<WithdrawalDetail id="w-1" initial={detail({ destination: null, destinationReadable: false, destinationIssue: 'WITHDRAWAL_UNAVAILABLE' })} />);
    expect(screen.getByText('No se puede leer el destino: este servidor no tiene la clave maestra configurada.')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Aprobar' })).toBeDisabled();
    expect(screen.getByRole('button', { name: 'Rechazar' })).toBeEnabled();
  });

  it('shows no commission stat for a withdrawal without commission', () => {
    mockApi({});
    render(<WithdrawalDetail id="w-1" initial={detail({ withdrawal: row({ commissionPct: 0, commissionCents: 0, netCents: 10_000 }) })} />);
    expect(screen.queryByText(/Comisión/)).toBeNull();
    expect(screen.getAllByText(usd(10_000))).toHaveLength(2);   // bruto y neto iguales
  });

  it('flags a negative balance only while the withdrawal can still be rejected', () => {
    mockApi({});
    const { unmount } = render(<WithdrawalDetail id="w-1" initial={detail({ withdrawal: row({ status: 'REQUESTED', tenantAvailableCents: -3_000 }) })} />);
    expect(screen.getByRole('alert')).toHaveTextContent('El saldo disponible de la institución es negativo. No transfieras: rechaza la solicitud.');
    unmount();
    render(<WithdrawalDetail id="w-1" initial={detail({ withdrawal: row({ status: 'PAID', paidReference: 'PP-9', paidAt: '2026-10-15T10:00:00Z', tenantAvailableCents: -3_000 }) })} />);
    expect(screen.queryByText(/saldo disponible de la institución es negativo/)).toBeNull();
    expect(screen.queryByRole('button', { name: 'Aprobar' })).toBeNull();
    expect(screen.queryByRole('button', { name: 'Rechazar' })).toBeNull();
  });
});
