import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, within } from '@/test/render';
import type { PendingCancellation } from '@/lib/platform-billing/pending-cancellations';
import { PendingCancellationsView } from './pending-cancellations-view';

const row = (over: Partial<PendingCancellation>): PendingCancellation => ({
  kind: 'MEMBERSHIP', tenantId: 't1', tenantName: 'Instituto A', subscriptionId: 's1', requestedAt: '2026-11-08T10:00:00Z', origin: 'SELF', ageHours: 5, ...over,
});

describe('PendingCancellationsView', () => {
  it('lists each kind with its tenant, origin and age', async () => {
    const rows = [
      row({ kind: 'MEMBERSHIP', ageHours: 30, tenantName: 'Instituto A' }),
      row({ kind: 'PLAN', subscriptionId: 's2', tenantName: 'Colegio B', origin: 'PLATFORM', ageHours: 3 }),
      row({ kind: 'LATE_CHARGE', subscriptionId: 's3', tenantName: 'Liceo C', origin: null, ageHours: 1 }),
    ];
    const { container } = render(<PendingCancellationsView rows={rows} />);
    const a = screen.getByRole('row', { name: /Instituto A/ });
    expect(within(a).getByText('Membresía')).toBeInTheDocument();
    expect(within(a).getByText('Lo pidió el miembro')).toBeInTheDocument();
    expect(within(a).getByText('30 h')).toBeInTheDocument();
    const b = screen.getByRole('row', { name: /Colegio B/ });
    expect(within(b).getByText('Plan de la institución')).toBeInTheDocument();
    expect(within(b).getByText('Lo pidió la plataforma')).toBeInTheDocument();
    const c = screen.getByRole('row', { name: /Liceo C/ });
    expect(within(c).getByText('Cobro tardío sin reembolsar')).toBeInTheDocument();
    expect(within(c).queryByText(/Lo pidió/)).toBeNull();
    await expectNoA11yViolations(container);
  });

  it('highlights the ones older than 24 hours and only those', () => {
    render(<PendingCancellationsView rows={[row({ ageHours: 24, tenantName: 'Vieja' }), row({ subscriptionId: 's2', ageHours: 23, tenantName: 'Reciente' })]} />);
    expect(within(screen.getByRole('row', { name: /Vieja/ })).getByText('Más de 24 h')).toBeInTheDocument();
    expect(within(screen.getByRole('row', { name: /Reciente/ })).queryByText('Más de 24 h')).toBeNull();
  });

  it('renders two late charges of the same subscription without a duplicate key', () => {
    const error = vi.spyOn(console, 'error').mockImplementation(() => {});
    try {
      render(<PendingCancellationsView rows={[
        row({ kind: 'LATE_CHARGE', origin: null, requestedAt: '2026-11-08T10:00:00Z', tenantName: 'Liceo C' }),
        row({ kind: 'LATE_CHARGE', origin: null, requestedAt: '2026-11-09T10:00:00Z', tenantName: 'Liceo C' }),
      ]} />);
      expect(screen.getAllByRole('row', { name: /Liceo C/ })).toHaveLength(2);
      expect(error.mock.calls.flat().join(' ')).not.toMatch(/same key/);
    } finally {
      error.mockRestore();
    }
  });

  it('says there is none when the list is empty', () => {
    render(<PendingCancellationsView rows={[]} />);
    expect(screen.getByText('No hay bajas pendientes.')).toBeInTheDocument();
    expect(screen.queryByRole('table')).toBeNull();
  });
});
