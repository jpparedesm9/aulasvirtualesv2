import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { renderHook, waitFor } from '@testing-library/react';
import type { ReactNode } from 'react';
import { myBadgesKey, useMyBadges } from './hooks';

const items = [{ code: 'FIRST_PARTICIPATION', earned: true, awardedAt: '2026-10-12T10:00:00Z', progress: null }];

describe('useMyBadges', () => {
  afterEach(() => vi.restoreAllMocks());

  it('usesBffRouteAndKey: fetches through the BFF and caches under myBadgesKey', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json({ items }));
    const qc = new QueryClient({ defaultOptions: { queries: { retry: false } } });
    const wrapper = ({ children }: { children: ReactNode }) => <QueryClientProvider client={qc}>{children}</QueryClientProvider>;
    const { result } = renderHook(() => useMyBadges(), { wrapper });
    await waitFor(() => expect(result.current.data).toEqual({ items }));
    expect(spy.mock.calls[0]![0]).toBe('/bff/tenant/gamification/me/badges');
    expect(qc.getQueryData(myBadgesKey)).toEqual({ items });
  });
});
