import { useRouter } from 'next/navigation';
import type { TenantSubscriptionRow } from '@/lib/api/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { SubscriptionsView } from './subscriptions-view';

const ID_A = '00000000-0000-4000-8000-0000000000a1';
const ID_B = '00000000-0000-4000-8000-0000000000b2';
const row = (over: Partial<TenantSubscriptionRow['tenant']>, usedUsers = 4): TenantSubscriptionRow => ({
  tenant: { tenantId: ID_A, slug: 'instituto-a', name: 'Instituto A', planCode: 'BASIC', period: 'MONTHLY', source: 'PAYPAL', status: 'ACTIVE',
    currentPeriodEnd: '2026-11-20T00:00:00Z', cancelAtPeriodEnd: false, maxUsers: 5, ...over },
  usedUsers,
  exempt: false,
});
const ROWS = [
  row({}),
  row({ tenantId: ID_B, slug: 'colegio-b', name: 'Colegio B', planCode: 'FREE', period: null, source: null, status: null, currentPeriodEnd: null, maxUsers: null }, 2),
];

describe('SubscriptionsView', () => {
  beforeEach(() => {
    vi.restoreAllMocks();
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json(ROWS));
  });

  it('shows institution, plan, period, status, users and renewal, and links each row to the detail', async () => {
    const { container } = render(<SubscriptionsView initial={ROWS} status="" query="" page={0} />);
    const a = screen.getByRole('row', { name: /Instituto A/ });
    expect(within(a).getByRole('link', { name: /Instituto A/ })).toHaveAttribute('href', `/console/billing/subscriptions/${ID_A}`);
    expect(within(a).getByText('BASIC')).toBeInTheDocument();
    expect(within(a).getByText('Mensual')).toBeInTheDocument();
    expect(within(a).getByText('Activa')).toBeInTheDocument();
    expect(within(a).getByText('4/5')).toBeInTheDocument();
    expect(within(a).getByText(/20 nov 2026/)).toBeInTheDocument();
    const b = screen.getByRole('row', { name: /Colegio B/ });
    expect(within(b).getByRole('link', { name: /Colegio B/ })).toHaveAttribute('href', `/console/billing/subscriptions/${ID_B}`);
    expect(within(b).getByText('Gratuito')).toBeInTheDocument();
    expect(within(b).getByText(/2 \(sin tope\)/)).toBeInTheDocument();
    await expectNoA11yViolations(container);
  });

  it('puts the chosen status in the URL and goes back to the first page', async () => {
    render(<SubscriptionsView initial={ROWS} status="" query="" page={2} />);
    await userEvent.click(screen.getByRole('combobox', { name: 'Estado' }));
    await userEvent.click(await screen.findByRole('option', { name: 'Pago vencido' }));
    expect(useRouter().replace).toHaveBeenCalledWith('/?status=PAST_DUE');
  });

  it('puts the search text in the URL once the person stops typing', async () => {
    render(<SubscriptionsView initial={ROWS} status="PAST_DUE" query="" page={0} />);
    await userEvent.type(screen.getByRole('searchbox', { name: /Buscar institución/ }), 'insti');
    await waitFor(() => expect(useRouter().replace).toHaveBeenCalledWith('/?status=PAST_DUE&query=insti'));
    expect(vi.mocked(useRouter().replace).mock.calls.filter(([u]) => String(u).includes('query=in') && !String(u).includes('query=insti'))).toHaveLength(0);
  });

  it('shows the filtered empty state', () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json([]));
    render(<SubscriptionsView initial={[]} status="PAST_DUE" query="zzz" page={0} />);
    expect(screen.getByText('Ninguna institución coincide con los filtros')).toBeInTheDocument();
  });

  it('pages through the server: next goes to page=1 and keeps the filters', async () => {
    const full = Array.from({ length: 50 }, (_, i) => row({ tenantId: `00000000-0000-4000-8000-${String(i).padStart(12, '0')}`, slug: `i-${i}`, name: `Inst ${i}` }));
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json(full));
    render(<SubscriptionsView initial={full} status="ACTIVE" query="" page={0} />);
    await userEvent.click(screen.getByRole('button', { name: /Siguiente/ }));
    expect(useRouter().replace).toHaveBeenCalledWith('/?status=ACTIVE&page=1');
  });
});
