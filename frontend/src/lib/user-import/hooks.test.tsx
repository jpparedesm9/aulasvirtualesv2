import { onlineManager, QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { act, renderHook, waitFor } from '@testing-library/react';
import { useState, type ReactNode } from 'react';
import { useActiveImport } from './hooks';
import type { UserImportJob } from './types';

const job = (over: Partial<UserImportJob> = {}): UserImportJob => ({
  id: 'j1', status: 'RUNNING', sendWelcome: true, totalRows: 4, totalPeople: 3, processedPeople: 1, createdCount: 1, existingCount: 0, errorRows: 1,
  welcomesQueued: 1, welcomesDelivered: 0, welcomesFailed: 0, createdBy: 'u1', createdAt: '2026-11-11T10:00:00Z', startedAt: '2026-11-11T10:00:01Z',
  finishedAt: null, error: null, ...over,
});

function Wrapper({ children }: { children: ReactNode }) {
  const [client] = useState(() => new QueryClient({ defaultOptions: { queries: { retry: false } } }));
  return <QueryClientProvider client={client}>{children}</QueryClientProvider>;
}

describe('useActiveImport', () => {
  beforeEach(() => vi.restoreAllMocks());
  afterEach(() => vi.useRealTimers());

  it('retoma el trabajo activo de la institución al abrir', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
      const url = String(input);
      if (url === '/bff/tenant/user-imports') return Response.json([job({ id: 'j2', status: 'RUNNING' }), job({ id: 'j1', status: 'COMPLETED' })]);
      return Response.json(job({ id: 'j2', processedPeople: 2 }));
    });
    const { result } = renderHook(() => useActiveImport(null), { wrapper: Wrapper });
    expect(result.current.checking).toBe(true);
    await waitFor(() => expect(result.current.job?.id).toBe('j2'));
    expect(result.current.checking).toBe(false);
    await waitFor(() => expect(result.current.job?.processedPeople).toBe(2));
  });

  it('sin trabajo activo no devuelve ninguno (solo terminados en la lista)', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json([job({ status: 'COMPLETED' }), job({ id: 'j0', status: 'FAILED' })]));
    const { result } = renderHook(() => useActiveImport(null), { wrapper: Wrapper });
    await waitFor(() => expect(result.current.checking).toBe(false));
    expect(result.current.job).toBeNull();
  });

  it('sin trabajo activo da la última carga terminada (la más reciente de la lista) para volver a su informe', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json([job({ id: 'j3', status: 'FAILED' }), job({ id: 'j2', status: 'COMPLETED' })]));
    const { result } = renderHook(() => useActiveImport(null), { wrapper: Wrapper });
    await waitFor(() => expect(result.current.lastFinished?.id).toBe('j3'));
    expect(result.current.job).toBeNull();
  });

  it('con un trabajo activo o recién lanzado no da ninguna última carga', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) =>
      String(input) === '/bff/tenant/user-imports' ? Response.json([job({ id: 'j2' }), job({ id: 'j1', status: 'COMPLETED' })]) : Response.json(job({ id: 'j2' })));
    const resumed = renderHook(() => useActiveImport(null), { wrapper: Wrapper });
    await waitFor(() => expect(resumed.result.current.job?.id).toBe('j2'));
    expect(resumed.result.current.lastFinished).toBeNull();

    const started = renderHook(() => useActiveImport(job({ id: 'j5', status: 'PENDING' })), { wrapper: Wrapper });
    expect(started.result.current.lastFinished).toBeNull();
  });

  it('sigue el trabajo recién lanzado sin leer la lista', async () => {
    const urls: string[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => { urls.push(String(input)); return Response.json(job({ status: 'PENDING' })); });
    const { result } = renderHook(() => useActiveImport(job({ status: 'PENDING', processedPeople: 0 })), { wrapper: Wrapper });
    expect(result.current.checking).toBe(false);
    expect(result.current.job?.id).toBe('j1');
    await waitFor(() => expect(urls).toContain('/bff/tenant/user-imports/j1'));
    expect(urls).not.toContain('/bff/tenant/user-imports');
  });

  it('sondea cada 3 s mientras está en marcha y deja de sondear al terminar', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    const states = [job({ status: 'RUNNING', processedPeople: 1 }), job({ status: 'RUNNING', processedPeople: 2 }), job({ status: 'COMPLETED', processedPeople: 3, welcomesDelivered: 1 })];
    let gets = 0;
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json(states[Math.min(gets++, states.length - 1)]));
    const { result } = renderHook(() => useActiveImport(job({ status: 'PENDING', processedPeople: 0 })), { wrapper: Wrapper });
    await waitFor(() => expect(gets).toBe(1));
    await act(async () => { await vi.advanceTimersByTimeAsync(3_000); });
    await waitFor(() => expect(gets).toBe(2));
    await act(async () => { await vi.advanceTimersByTimeAsync(3_000); });
    await waitFor(() => expect(result.current.job?.status).toBe('COMPLETED'));
    const after = gets;
    await act(async () => { await vi.advanceTimersByTimeAsync(15_000); });
    expect(gets).toBe(after);
    expect(result.current.job?.processedPeople).toBe(3);
  });

  it('un trabajo retomado de la lista se sigue por su id aunque la lista se vuelva a leer sin activos (reconexión)', async () => {
    let listed = [job({ id: 'j2', status: 'RUNNING' })];
    let state = job({ id: 'j2', status: 'RUNNING' });
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => (String(input) === '/bff/tenant/user-imports' ? Response.json(listed) : Response.json(state)));
    const { result } = renderHook(() => useActiveImport(null), { wrapper: Wrapper });
    await waitFor(() => expect(result.current.job?.id).toBe('j2'));
    listed = [job({ id: 'j2', status: 'COMPLETED' })];
    state = job({ id: 'j2', status: 'COMPLETED', processedPeople: 3 });
    await act(async () => { onlineManager.setOnline(false); });
    await act(async () => { onlineManager.setOnline(true); });
    await act(async () => { await new Promise((r) => setTimeout(r, 50)); });
    expect(result.current.job?.id).toBe('j2');
  });

  it('terminado, sigue leyendo cada 15 s mientras queden bienvenidas por entregar y para cuando se asientan', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    const states = [
      job({ status: 'COMPLETED', processedPeople: 3, welcomesQueued: 3, welcomesDelivered: 1 }),
      job({ status: 'COMPLETED', processedPeople: 3, welcomesQueued: 3, welcomesDelivered: 2 }),
      job({ status: 'COMPLETED', processedPeople: 3, welcomesQueued: 3, welcomesDelivered: 2, welcomesFailed: 1 }),
    ];
    let gets = 0;
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json(states[Math.min(gets++, states.length - 1)]));
    const { result } = renderHook(() => useActiveImport(job({ status: 'RUNNING' })), { wrapper: Wrapper });
    await waitFor(() => expect(gets).toBe(1));
    await act(async () => { await vi.advanceTimersByTimeAsync(3_000); });
    expect(gets).toBe(1);
    await act(async () => { await vi.advanceTimersByTimeAsync(12_000); });
    await waitFor(() => expect(result.current.job?.welcomesDelivered).toBe(2));
    await act(async () => { await vi.advanceTimersByTimeAsync(15_000); });
    await waitFor(() => expect(result.current.job?.welcomesFailed).toBe(1));
    const after = gets;
    await act(async () => { await vi.advanceTimersByTimeAsync(60_000); });
    expect(gets).toBe(after);
  });

  it('deja de leer las bienvenidas al desmontarse (el diálogo se cierra)', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    let gets = 0;
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => { gets++; return Response.json(job({ status: 'COMPLETED', welcomesQueued: 3, welcomesDelivered: 0 })); });
    const { unmount } = renderHook(() => useActiveImport(job({ status: 'COMPLETED', welcomesQueued: 3 })), { wrapper: Wrapper });
    await waitFor(() => expect(gets).toBe(1));
    unmount();
    await act(async () => { await vi.advanceTimersByTimeAsync(60_000); });
    expect(gets).toBe(1);
  });

  it('si falla una lectura del avance lo dice, conserva el último estado y se recupera en la siguiente', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    let gets = 0;
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => {
      gets++;
      if (gets === 2) return new Response(JSON.stringify({ status: 503, code: 'UNAVAILABLE' }), { status: 503, headers: { 'content-type': 'application/problem+json' } });
      return Response.json(job({ processedPeople: gets }));
    });
    const { result } = renderHook(() => useActiveImport(job({ status: 'PENDING', processedPeople: 0 })), { wrapper: Wrapper });
    await waitFor(() => expect(result.current.job?.processedPeople).toBe(1));
    expect(result.current.pollFailed).toBe(false);
    await act(async () => { await vi.advanceTimersByTimeAsync(3_000); });
    await waitFor(() => expect(result.current.pollFailed).toBe(true));
    expect(result.current.job?.processedPeople).toBe(1);
    await act(async () => { await vi.advanceTimersByTimeAsync(3_000); });
    await waitFor(() => expect(result.current.pollFailed).toBe(false));
    expect(result.current.job?.processedPeople).toBe(3);
  });
});
