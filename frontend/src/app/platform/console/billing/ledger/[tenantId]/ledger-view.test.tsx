import { expectNoA11yViolations } from '@/test/a11y';
import { useRouter } from 'next/navigation';
import { renderWithProviders as render, screen, userEvent, within } from '@/test/render';
import type { TenantLedgerView } from '@/lib/platform-withdrawals/types';
import { LedgerView } from './ledger-view';

const LEDGER: TenantLedgerView = {
  tenantId: 't-1', slug: 'instituto-a', name: 'Instituto A', availableCents: -3_000, pendingCents: 500,
  entries: [
    { id: 'e1', kind: 'SALE', amountCents: 2_000, availableAt: '2026-10-21T10:00:00Z', createdAt: '2026-10-14T10:00:00Z', paymentId: 'p1', withdrawalId: null, note: null },
    { id: 'e2', kind: 'WITHDRAWAL', amountCents: -9_000, availableAt: '1970-01-01T00:00:00Z', createdAt: '2026-10-14T11:00:00Z', paymentId: null, withdrawalId: 'w-1', note: 'retiro w-1' },
  ],
};

describe('LedgerView', () => {
  beforeEach(() => {
    vi.restoreAllMocks();
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json(LEDGER));
  });

  it('shows the balance, each entry with its kind, future availability only and a link to the withdrawal', async () => {
    const { container } = render(<LedgerView tenantId="t-1" initial={LEDGER} />);
    expect(screen.getByText(/saldo de la institución es negativo/)).toBeInTheDocument();
    const sale = screen.getByRole('row', { name: /Venta/ });
    expect(within(sale).getByText(/21 oct 2026/)).toBeInTheDocument();
    const w = screen.getByRole('row', { name: /Retiro/ });
    expect(within(w).queryByText(/1970/)).toBeNull();
    expect(within(w).getByRole('link', { name: 'Ver retiro' })).toHaveAttribute('href', '/console/billing/withdrawals/w-1');
    await expectNoA11yViolations(container);
  });

  it('shows a retryable error, not the empty ledger, when it cannot be loaded', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json({ status: 500, code: 'INTERNAL' }, { status: 500 }));
    const { container } = render(<LedgerView tenantId="t-1" initial={undefined as unknown as TenantLedgerView} />);
    expect(await screen.findByText('No se pudo cargar el libro mayor.')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Reintentar' })).toBeInTheDocument();
    expect(screen.queryByText('La institución aún no tiene asientos.')).toBeNull();
    await expectNoA11yViolations(container);
  });

  it('shows the empty text only for a successfully loaded ledger without entries', () => {
    render(<LedgerView tenantId="t-1" initial={{ ...LEDGER, availableCents: 0, pendingCents: 0, entries: [] }} />);
    expect(screen.getByText('La institución aún no tiene asientos.')).toBeInTheDocument();
  });

  it('on a later page that comes back empty says there are no more entries (not «sin asientos») and keeps «Anterior» working', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json({ ...LEDGER, entries: [] }));
    render(<LedgerView tenantId="t-1" initial={{ ...LEDGER, entries: [] }} page={2} />);
    expect(screen.getByText('No hay más asientos.')).toBeInTheDocument();
    expect(screen.queryByText('La institución aún no tiene asientos.')).toBeNull();
    await userEvent.click(screen.getByRole('button', { name: 'Anterior' }));
    expect(useRouter().replace).toHaveBeenLastCalledWith('/?page=1');
  });
});
