import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { act, renderHook, waitFor } from '@testing-library/react';
import type { ReactNode } from 'react';
import { periodsKey, useCreatePeriod, useDeletePeriod, usePeriods, useSetPeriodStatus, useUpdatePeriod } from './hooks';

function setup() {
  const qc = new QueryClient({ defaultOptions: { queries: { retry: false }, mutations: { retry: false } } });
  const wrapper = ({ children }: { children: ReactNode }) => <QueryClientProvider client={qc}>{children}</QueryClientProvider>;
  return { qc, wrapper };
}
const json = (body: unknown) => new Response(JSON.stringify(body), { status: 200 });
const invalidated = (inv: { mock: { calls: unknown[][] } }) => inv.mock.calls.map((c) => (c[0] as { queryKey: unknown }).queryKey);

describe('hooks de periodos', () => {
  afterEach(() => vi.restoreAllMocks());

  it('la clave es estable', () => expect(periodsKey).toEqual(['periods']));

  it('usePeriods lee la lista y respeta enabled', async () => {
    const { wrapper } = setup();
    const spy = vi.spyOn(globalThis, 'fetch').mockImplementation(async () => json([{ id: 'p1', name: '2026' }]));
    const off = renderHook(() => usePeriods({ enabled: false }), { wrapper });
    expect(off.result.current.fetchStatus).toBe('idle');
    expect(spy).not.toHaveBeenCalled();
    const { result } = renderHook(() => usePeriods(), { wrapper });
    await waitFor(() => expect(result.current.data?.[0]?.name).toBe('2026'));
  });

  it('crear, editar y borrar refrescan solo los periodos', async () => {
    const { qc, wrapper } = setup();
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => json({}));
    const inv = vi.spyOn(qc, 'invalidateQueries');
    const create = renderHook(() => useCreatePeriod(), { wrapper });
    await act(() => create.result.current.mutateAsync({ name: 'A' }));
    const update = renderHook(() => useUpdatePeriod(), { wrapper });
    await act(() => update.result.current.mutateAsync({ id: 'p1', input: { name: 'B' } }));
    const del = renderHook(() => useDeletePeriod(), { wrapper });
    await act(() => del.result.current.mutateAsync('p1'));
    expect(invalidated(inv)).toEqual([['periods'], ['periods'], ['periods']]);
  });

  it('cambiar el estado refresca también los cursos', async () => {
    const { qc, wrapper } = setup();
    const spy = vi.spyOn(globalThis, 'fetch').mockImplementation(async () => json({}));
    const inv = vi.spyOn(qc, 'invalidateQueries');
    const { result } = renderHook(() => useSetPeriodStatus(), { wrapper });
    await act(() => result.current.mutateAsync({ id: 'p1', status: 'CLOSED' }));
    expect(String(spy.mock.calls[0]![0])).toBe('/bff/tenant/periods/p1/status');
    expect(invalidated(inv)).toEqual([['periods'], ['courses'], ['course']]);
  });
});
