import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { renderHook, waitFor } from '@testing-library/react';
import type { ReactNode } from 'react';
import { courseBadgesKey, useCourseBadges } from './students';

const items = [{ userId: 'u1', badges: ['FIRST_PARTICIPATION'] }];

describe('useCourseBadges', () => {
  afterEach(() => vi.restoreAllMocks());

  it('usesBffRouteAndKey: one request through the BFF, cached per course', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json({ items }));
    const qc = new QueryClient({ defaultOptions: { queries: { retry: false } } });
    const wrapper = ({ children }: { children: ReactNode }) => <QueryClientProvider client={qc}>{children}</QueryClientProvider>;
    const { result } = renderHook(() => useCourseBadges('c1'), { wrapper });
    await waitFor(() => expect(result.current.data).toEqual({ items }));
    expect(spy).toHaveBeenCalledTimes(1);
    expect(spy.mock.calls[0]![0]).toBe('/bff/tenant/courses/c1/gamification/students');
    expect(qc.getQueryData(courseBadgesKey('c1'))).toEqual({ items });
    expect(courseBadgesKey('c1')).toEqual(['gamification', 'course', 'c1', 'students']);
  });
});
