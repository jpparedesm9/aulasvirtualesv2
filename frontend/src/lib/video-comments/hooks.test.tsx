import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { renderHook, waitFor } from '@testing-library/react';
import type { ReactNode } from 'react';
import { videoSpaceKey } from './keys';
import { useVideoSpace } from './hooks';

const setup = () => {
  const qc = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return { qc, wrapper: ({ children }: { children: ReactNode }) => <QueryClientProvider client={qc}>{children}</QueryClientProvider> };
};
const problem = (status: number) => new Response(JSON.stringify({ type: 'about:blank', title: 'x', status, code: 'X' }), { status, headers: { 'content-type': 'application/problem+json' } });

describe('useVideoSpace', () => {
  afterEach(() => vi.restoreAllMocks());

  it('usesTheBffRouteAndKey', async () => {
    const { qc, wrapper } = setup();
    const fetchSpy = vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json({ spaceId: 's1', durationSeconds: 600, writable: true }));
    const { result } = renderHook(() => useVideoSpace('c1', 'i1', true), { wrapper });
    await waitFor(() => expect(result.current.data).toEqual({ spaceId: 's1', durationSeconds: 600, writable: true }));
    expect(String(fetchSpy.mock.calls[0]![0])).toBe('/bff/tenant/courses/c1/forum/video/by-item/i1');
    expect(qc.getQueryData(videoSpaceKey('c1', 'i1'))).toBeDefined();
    expect(videoSpaceKey('c1', 'i1')).not.toEqual(videoSpaceKey('c1', 'i2'));
  });

  it('treats a 404 as no panel, not as an error', async () => {
    const { wrapper } = setup();
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => problem(404));
    const { result } = renderHook(() => useVideoSpace('c1', 'i1', true), { wrapper });
    await waitFor(() => expect(result.current.isSuccess).toBe(true));
    expect(result.current.data).toBeNull();
    expect(result.current.isError).toBe(false);
  });

  it('surfaces other failures and does not fetch when disabled', async () => {
    const { wrapper } = setup();
    const fetchSpy = vi.spyOn(globalThis, 'fetch').mockImplementation(async () => problem(500));
    const off = renderHook(() => useVideoSpace('c1', 'i1', false), { wrapper });
    expect(off.result.current.fetchStatus).toBe('idle');
    expect(fetchSpy).not.toHaveBeenCalled();
    const on = renderHook(() => useVideoSpace('c1', 'i2', true), { wrapper });
    await waitFor(() => expect(on.result.current.isError).toBe(true));
  });
});
