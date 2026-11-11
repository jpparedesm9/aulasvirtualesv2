import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { act, renderHook, waitFor } from '@testing-library/react';
import type { ReactNode } from 'react';
import { useActiveImport } from './hooks';
import type { UserImportJob } from './types';

const job = (over: Partial<UserImportJob> = {}): UserImportJob => ({
  id: 'j1', status: 'RUNNING', sendWelcome: true, totalRows: 4, totalPeople: 3, processedPeople: 1, createdCount: 1, existingCount: 0, errorRows: 1,
  welcomesQueued: 1, welcomesDelivered: 0, welcomesFailed: 0, createdBy: 'u1', createdAt: '2026-11-11T10:00:00Z', startedAt: '2026-11-11T10:00:01Z',
  finishedAt: null, error: null, ...over,
});

function wrapper({ children }: { children: ReactNode }) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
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
    const { result } = renderHook(() => useActiveImport(null), { wrapper });
    expect(result.current.checking).toBe(true);
    await waitFor(() => expect(result.current.job?.id).toBe('j2'));
    expect(result.current.checking).toBe(false);
    await waitFor(() => expect(result.current.job?.processedPeople).toBe(2));
  });

  it('sin trabajo activo no devuelve ninguno (solo terminados en la lista)', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json([job({ status: 'COMPLETED' }), job({ id: 'j0', status: 'FAILED' })]));
    const { result } = renderHook(() => useActiveImport(null), { wrapper });
    await waitFor(() => expect(result.current.checking).toBe(false));
    expect(result.current.job).toBeNull();
  });

  it('sigue el trabajo recién lanzado sin leer la lista', async () => {
    const urls: string[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => { urls.push(String(input)); return Response.json(job({ status: 'PENDING' })); });
    const { result } = renderHook(() => useActiveImport(job({ status: 'PENDING', processedPeople: 0 })), { wrapper });
    expect(result.current.checking).toBe(false);
    expect(result.current.job?.id).toBe('j1');
    await waitFor(() => expect(urls).toContain('/bff/tenant/user-imports/j1'));
    expect(urls).not.toContain('/bff/tenant/user-imports');
  });

  it('sondea cada 3 s mientras está en marcha y deja de sondear al terminar', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    const states = [job({ status: 'RUNNING', processedPeople: 1 }), job({ status: 'RUNNING', processedPeople: 2 }), job({ status: 'COMPLETED', processedPeople: 3 })];
    let gets = 0;
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json(states[Math.min(gets++, states.length - 1)]));
    const { result } = renderHook(() => useActiveImport(job({ status: 'PENDING', processedPeople: 0 })), { wrapper });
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
});
