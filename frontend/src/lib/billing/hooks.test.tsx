import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { renderHook, waitFor } from '@testing-library/react';
import type { ReactNode } from 'react';
import { billingOverviewKey, useBillingOverview, useCancelPlan } from './hooks';
import type { BillingOverview } from './types';
import { ENTITLEMENT_V2, PAGOPLUX_OFF } from '@/test/billing-fixtures';

const overview: BillingOverview = {
  entitlement: { planCode: 'FREE', kind: 'FREE', maxUsers: 5, usedUsers: 2, aiEnabled: false, sellingEnabled: false, status: null, periodEnd: null, cancelAtPeriodEnd: false, ...ENTITLEMENT_V2 },
  current: null, scheduled: null, pending: null, plans: [], annualDiscountPct: 15, salesContactUrl: null, payments: [], paypalConfigured: false, annualFreeMonths: 2, packs: [], credits: [], keepAvailable: false, ...PAGOPLUX_OFF,
};

function setup() {
  const qc = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const wrapper = ({ children }: { children: ReactNode }) => <QueryClientProvider client={qc}>{children}</QueryClientProvider>;
  return { qc, wrapper };
}

describe('billing hooks', () => {
  afterEach(() => vi.restoreAllMocks());

  it('loads the overview through the BFF under billingOverviewKey', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json(overview));
    const { qc, wrapper } = setup();
    const { result } = renderHook(() => useBillingOverview(), { wrapper });
    await waitFor(() => expect(result.current.data?.entitlement.planCode).toBe('FREE'));
    expect(spy.mock.calls[0]![0]).toBe('/bff/tenant/billing');
    expect(qc.getQueryData(billingOverviewKey)).toEqual(overview);
  });

  it('cancel posts to the BFF and invalidates the overview and the session (me)', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json(overview));
    const { qc, wrapper } = setup();
    const invalidate = vi.spyOn(qc, 'invalidateQueries');
    const { result } = renderHook(() => useCancelPlan(), { wrapper });
    await result.current.mutateAsync();
    expect(spy.mock.calls[0]![0]).toBe('/bff/tenant/billing/cancel');
    expect((spy.mock.calls[0]![1] as RequestInit).method).toBe('POST');
    const keys = invalidate.mock.calls.map((c) => c[0]?.queryKey);
    expect(keys).toContainEqual([...billingOverviewKey]);
    expect(keys).toContainEqual(['me']);
  });
});
