import { useRouter } from 'next/navigation';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, within } from '@/test/render';
import type { PlatformWithdrawalRow } from '@/lib/platform-withdrawals/types';
import es from '../../../../../../messages/es.json';
import en from '../../../../../../messages/en.json';
import { WithdrawalsQueue } from './withdrawals-queue';

const row = (over: Partial<PlatformWithdrawalRow> = {}): PlatformWithdrawalRow => ({
  id: 'w-1', status: 'REQUESTED', grossCents: 10_000, commissionPct: 10, commissionCents: 1_000, netCents: 9_000, method: 'BANK', destinationHint: '···· 5566',
  requestedAt: '2026-10-14T10:00:00Z', decidedAt: null, paidAt: null, paidReference: null, rejectReason: null,
  tenantId: 't-1', tenantSlug: 'instituto-a', tenantName: 'Instituto A', tenantAvailableCents: 0, ...over,
});
const ROWS = [row(), row({ id: 'w-2', tenantId: 't-2', tenantSlug: 'colegio-b', tenantName: 'Colegio B', tenantAvailableCents: -3_000 })];

describe('WithdrawalsQueue', () => {
  beforeEach(() => {
    vi.restoreAllMocks();
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) =>
      (String(input).includes('withdrawals/counts') ? Response.json({ requested: 2, approved: 1 }) : Response.json(ROWS)));
  });

  it('shows the counters and the rows without destination data, flagging a negative balance', async () => {
    const { container } = render(<WithdrawalsQueue initialRows={ROWS} initialCounts={{ requested: 2, approved: 1 }} status="REQUESTED" page={0} />);
    expect(screen.getByText('Por revisar')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Instituto A' })).toHaveAttribute('href', '/console/billing/withdrawals/w-1');
    const b = screen.getByRole('row', { name: /Colegio B/ });
    expect(within(b).getByText('Negativo')).toBeInTheDocument();
    expect(screen.queryByText('220133445566')).toBeNull();
    await expectNoA11yViolations(container);
  });

  it('only shows the hint of the destination in the list', () => {
    render(<WithdrawalsQueue initialRows={ROWS} initialCounts={{ requested: 2, approved: 1 }} status="REQUESTED" page={0} />);
    expect(screen.getAllByText(/···· 5566/)).toHaveLength(2);
  });

  it('the status filter rewrites the URL (REQUESTED is the default and is omitted)', async () => {
    render(<WithdrawalsQueue initialRows={ROWS} initialCounts={{ requested: 2, approved: 1 }} status="REQUESTED" page={0} />);
    await userEvent.click(screen.getByRole('combobox', { name: 'Estado' }));
    await userEvent.click(await screen.findByRole('option', { name: 'Aprobada' }));
    expect(useRouter().replace).toHaveBeenLastCalledWith('/?status=APPROVED');
    await userEvent.click(screen.getByRole('combobox', { name: 'Estado' }));
    await userEvent.click(await screen.findByRole('option', { name: 'Todas' }));
    expect(useRouter().replace).toHaveBeenLastCalledWith('/?status=ALL');
  });
});

describe('platformWithdrawals messages', () => {
  it('keeps es and en in parity', () => {
    const keys = (o: Record<string, unknown>) => Object.keys(o).sort();
    expect(keys(en.platformWithdrawals)).toEqual(keys(es.platformWithdrawals));
  });
});
