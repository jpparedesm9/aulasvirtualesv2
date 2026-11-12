import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { act, renderHook, waitFor } from '@testing-library/react';
import type { ReactNode } from 'react';
import { certificateParticipantsKey, certificatesKey, myCertificateKey, useCertificateParticipants, useCertificateSettings, useEndorse, useMyCertificate, useOrdersProgress, useSaveCertificateSettings } from './hooks';

function setup() {
  const qc = new QueryClient({ defaultOptions: { queries: { retry: false }, mutations: { retry: false } } });
  const wrapper = ({ children }: { children: ReactNode }) => <QueryClientProvider client={qc}>{children}</QueryClientProvider>;
  return { qc, wrapper };
}
const json = (body: unknown) => new Response(JSON.stringify(body), { status: 200 });
const invalidated = (inv: { mock: { calls: unknown[][] } }) => inv.mock.calls.map((c) => (c[0] as { queryKey: unknown }).queryKey);

describe('hooks del certificado', () => {
  afterEach(() => vi.restoreAllMocks());

  it('las claves cuelgan de [certificates, curso]', () => {
    expect(certificatesKey('c1')).toEqual(['certificates', 'c1']);
    expect(certificateParticipantsKey('c1', { group: 'g1', state: 'all' })).toEqual(['certificates', 'c1', 'participants', 'g1', 'all']);
    expect(myCertificateKey('c1')).toEqual(['certificates', 'c1', 'me']);
  });

  it('lee configuración, lista y «Tu certificado» (enabled respetado)', async () => {
    const { wrapper } = setup();
    const spy = vi.spyOn(globalThis, 'fetch').mockImplementation(async () => json({ enabled: false, restricted: false, rows: [] }));
    const s = renderHook(() => useCertificateSettings('c1'), { wrapper });
    const p = renderHook(() => useCertificateParticipants('c1', { group: null, state: 'all' }), { wrapper });
    const off = renderHook(() => useMyCertificate('c1', { enabled: false }), { wrapper });
    const me = renderHook(() => useMyCertificate('c1'), { wrapper });
    await waitFor(() => expect(s.result.current.isSuccess && p.result.current.isSuccess && me.result.current.isSuccess).toBe(true));
    expect(off.result.current.fetchStatus).toBe('idle');
    expect(spy).toHaveBeenCalledTimes(3);
  });

  it('«Tu certificado» no reintenta un 404 (un editor que no es estudiante lo recibe en cada ficha)', async () => {
    const qc = new QueryClient({ defaultOptions: { queries: { retry: 1, retryDelay: 0 } } });
    const wrapper = ({ children }: { children: ReactNode }) => <QueryClientProvider client={qc}>{children}</QueryClientProvider>;
    const spy = vi.spyOn(globalThis, 'fetch').mockImplementation(async () => new Response(JSON.stringify({ status: 404 }), { status: 404, headers: { 'content-type': 'application/problem+json' } }));
    const me = renderHook(() => useMyCertificate('c1'), { wrapper });
    await waitFor(() => expect(me.result.current.isError).toBe(true));
    expect(spy).toHaveBeenCalledTimes(1);
  });

  it('guardar y dar visto bueno invalidan todo lo del curso', async () => {
    const { qc, wrapper } = setup();
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => json({ changed: 1 }));
    const inv = vi.spyOn(qc, 'invalidateQueries');
    const save = renderHook(() => useSaveCertificateSettings('c1'), { wrapper });
    await act(() => save.result.current.mutateAsync({ participation: true, approval: false, minAttendancePercent: null, minGradePercent: 60, requireEndorsement: false, templateId: null }));
    const endorse = renderHook(() => useEndorse('c1'), { wrapper });
    await act(() => endorse.result.current.mutateAsync({ userIds: ['u1'], endorsed: true }));
    expect(invalidated(inv)).toEqual([['certificates', 'c1'], ['certificates', 'c1']]);
  });

  it('un visto bueno que falla refresca igual la lista (un lote pudo cambiar a medias)', async () => {
    const { qc, wrapper } = setup();
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => new Response('{}', { status: 500 }));
    const inv = vi.spyOn(qc, 'invalidateQueries');
    const endorse = renderHook(() => useEndorse('c1'), { wrapper });
    await act(() => expect(endorse.result.current.mutateAsync({ userIds: ['u1'], endorsed: true })).rejects.toThrow());
    expect(invalidated(inv)).toEqual([['certificates', 'c1']]);
  });
});

describe('useOrdersProgress', () => {
  const orderCalls = (spy: { mock: { calls: unknown[][] } }) => spy.mock.calls.length;
  beforeEach(() => vi.useFakeTimers());
  afterEach(() => { vi.useRealTimers(); vi.restoreAllMocks(); });

  it('sondea cada 2 s y deja de hacerlo al terminar (DONE)', async () => {
    const { wrapper } = setup();
    const polls = [{ status: 'RUNNING', done: 1, failed: 0, total: 2 }, { status: 'DONE', done: 2, failed: 0, total: 2 }];
    const spy = vi.spyOn(globalThis, 'fetch').mockImplementation(async () => json(polls[Math.min(spy.mock.calls.length, polls.length) - 1]));
    const { result } = renderHook(() => useOrdersProgress('c1', ['o1']), { wrapper });
    await act(async () => { await vi.advanceTimersByTimeAsync(0); });
    expect(result.current.progress?.finished).toBe(false);
    await act(async () => { await vi.advanceTimersByTimeAsync(2000); });
    await act(async () => { await vi.advanceTimersByTimeAsync(50); });
    expect(spy).toHaveBeenCalledTimes(2);
    expect(result.current.progress?.finished).toBe(true);
    const n = orderCalls(spy);
    await act(async () => { await vi.advanceTimersByTimeAsync(10_000); });
    expect(orderCalls(spy)).toBe(n);
  });

  it('deja de sondear si la consulta falla y lo expone; reintentar vuelve a consultar', async () => {
    const { wrapper } = setup();
    let fail = true;
    const spy = vi.spyOn(globalThis, 'fetch').mockImplementation(async () => (fail ? new Response(JSON.stringify({ status: 500 }), { status: 500, headers: { 'content-type': 'application/problem+json' } }) : json({ status: 'DONE', done: 1, failed: 0, total: 1 })));
    const { result } = renderHook(() => useOrdersProgress('c1', ['o1']), { wrapper });
    await act(async () => { await vi.advanceTimersByTimeAsync(0); });
    expect(result.current.isError).toBe(true);
    expect(result.current.progress).toBeNull();
    const n = orderCalls(spy);
    await act(async () => { await vi.advanceTimersByTimeAsync(10_000); });
    expect(orderCalls(spy)).toBe(n);
    fail = false;
    await act(async () => { result.current.retry(); await vi.advanceTimersByTimeAsync(0); });
    expect(result.current.isError).toBe(false);
    expect(result.current.progress?.finished).toBe(true);
  });

  it('deja de sondear al desmontar', async () => {
    const { wrapper } = setup();
    const spy = vi.spyOn(globalThis, 'fetch').mockImplementation(async () => json({ status: 'RUNNING', done: 0, failed: 0, total: 2 }));
    const { unmount } = renderHook(() => useOrdersProgress('c1', ['o1']), { wrapper });
    await act(async () => { await vi.advanceTimersByTimeAsync(2000); });
    unmount();
    const n = orderCalls(spy);
    await act(async () => { await vi.advanceTimersByTimeAsync(10_000); });
    expect(orderCalls(spy)).toBe(n);
  });
});
