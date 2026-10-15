import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { renderHook, waitFor } from '@testing-library/react';
import type { ReactNode } from 'react';
import { myMembershipKey } from './keys';
import { useCancelMembership, useMyMembership } from './hooks';
import type { MyMembership } from './types';

const mine: MyMembership = {
  offer: { enabled: true, priceCents: 1500, title: 'Comunidad', benefits: null, courses: [] },
  subscription: { id: 's1', status: 'ACTIVE', source: 'PAYPAL', priceCents: 1500, currentPeriodEnd: '2026-11-14T00:00:00Z', cancelAtPeriodEnd: false },
};

function setup() {
  const qc = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const wrapper = ({ children }: { children: ReactNode }) => <QueryClientProvider client={qc}>{children}</QueryClientProvider>;
  return { qc, wrapper };
}

describe('membership hooks', () => {
  afterEach(() => vi.restoreAllMocks());

  it('loads my membership', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json(mine));
    const { wrapper } = setup();
    const { result } = renderHook(() => useMyMembership(), { wrapper });
    await waitFor(() => expect(result.current.data?.subscription?.status).toBe('ACTIVE'));
    expect(spy.mock.calls[0]![0]).toBe('/bff/tenant/membership/me');
  });

  it('cancel posts and refreshes my membership', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json(mine));
    const { qc, wrapper } = setup();
    const invalidate = vi.spyOn(qc, 'invalidateQueries');
    const { result } = renderHook(() => useCancelMembership(), { wrapper });
    await result.current.mutateAsync();
    expect(spy.mock.calls[0]![0]).toBe('/bff/tenant/membership/me/cancel');
    expect(invalidate.mock.calls.map((c) => c[0]?.queryKey)).toContainEqual([...myMembershipKey]);
  });
});
