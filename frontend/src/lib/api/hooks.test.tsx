import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { act, renderHook, waitFor } from '@testing-library/react';
import type { ReactNode } from 'react';
import { useApiMutation, useApiQuery, useMe } from './hooks';

const setup = () => {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const wrapper = ({ children }: { children: ReactNode }) => <QueryClientProvider client={client}>{children}</QueryClientProvider>;
  return { client, wrapper };
};

describe('api hooks', () => {
  beforeEach(() => { vi.restoreAllMocks(); });

  it('useApiQuery fetches through the BFF and honours enabled', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json([{ id: 'd1' }]));
    const { wrapper } = setup();
    const off = renderHook(() => useApiQuery<{ id: string }[]>(['domains'], 'tenant/domains', { enabled: false }), { wrapper });
    expect(off.result.current.fetchStatus).toBe('idle');
    expect(spy).not.toHaveBeenCalled();
    const on = renderHook(() => useApiQuery<{ id: string }[]>(['domains'], 'tenant/domains'), { wrapper });
    await waitFor(() => expect(on.result.current.data).toEqual([{ id: 'd1' }]));
    expect(spy.mock.calls[0]![0]).toBe('/bff/tenant/domains');
  });

  it('useMe reads auth/me', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json({ id: 'u1', capabilities: [] }));
    const { wrapper } = setup();
    const { result } = renderHook(() => useMe(), { wrapper });
    await waitFor(() => expect(result.current.data?.id).toBe('u1'));
    expect(spy.mock.calls[0]![0]).toBe('/bff/auth/me');
  });

  it('useApiMutation invalidates the given keys before calling onSuccess', async () => {
    const { client, wrapper } = setup();
    const invalidate = vi.spyOn(client, 'invalidateQueries');
    const onSuccess = vi.fn();
    const { result } = renderHook(() => useApiMutation(async (n: number) => n * 2, [['users'], ['me']], { onSuccess }), { wrapper });
    await act(async () => { await result.current.mutateAsync(21); });
    expect(invalidate).toHaveBeenCalledWith({ queryKey: ['users'] });
    expect(invalidate).toHaveBeenCalledWith({ queryKey: ['me'] });
    expect(onSuccess).toHaveBeenCalledWith(42, 21, undefined, expect.anything());
  });
});
