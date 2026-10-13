import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { act, renderHook, waitFor } from '@testing-library/react';
import type { ReactNode } from 'react';
import { useCompleteOnOpen, useProgressBeacon } from './hooks';

const { sendBeat, markComplete } = vi.hoisted(() => ({ sendBeat: vi.fn(), markComplete: vi.fn() }));
vi.mock('./api', async (orig) => ({ ...(await orig<typeof import('./api')>()), sendBeat, markComplete }));

let qc: QueryClient;
const wrapper = ({ children }: { children: ReactNode }) => <QueryClientProvider client={qc}>{children}</QueryClientProvider>;
const done = (completed = false) => ({ itemId: 'i1', completed, position: 0 });

beforeEach(() => {
  qc = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  sendBeat.mockReset(); sendBeat.mockResolvedValue(done());
  markComplete.mockReset(); markComplete.mockResolvedValue(done(true));
});

describe('useProgressBeacon', () => {
  it('con enabled=false no envía nada', () => {
    const { result, unmount } = renderHook(() => useProgressBeacon('c1', 'i1', false), { wrapper });
    result.current.onTick(0, 100); result.current.onTick(1, 100); result.current.onStop(1);
    unmount();
    expect(sendBeat).not.toHaveBeenCalled();
  });

  it('con enabled=true envía el latido al parar', () => {
    const { result } = renderHook(() => useProgressBeacon('c1', 'i1', true), { wrapper });
    result.current.onTick(0, 100); result.current.onTick(1, 100); result.current.onStop(1);
    expect(sendBeat).toHaveBeenCalledWith('c1', 'i1', { deltaSeconds: 1, position: 1, duration: 100 }, { keepalive: false });
  });

  it('montar y desmontar sin reproducir no envía nada', () => {
    const { unmount } = renderHook(() => useProgressBeacon('c1', 'i1', true), { wrapper });
    unmount();
    expect(sendBeat).not.toHaveBeenCalled();
  });

  it('al desmontar tras reproducir envía lo pendiente una sola vez', () => {
    const { result, unmount } = renderHook(() => useProgressBeacon('c1', 'i1', true), { wrapper });
    result.current.onTick(0, 100); result.current.onTick(1, 100); result.current.onTick(2, 100);
    unmount();
    expect(sendBeat).toHaveBeenCalledTimes(1);
    expect(sendBeat).toHaveBeenCalledWith('c1', 'i1', { deltaSeconds: 2, position: 2, duration: 100 }, { keepalive: false });
  });

  it('al cambiar de ítem envía lo pendiente al ítem anterior', () => {
    const { result, rerender } = renderHook(({ id }) => useProgressBeacon('c1', id, true), { wrapper, initialProps: { id: 'a' } });
    result.current.onTick(0, 100); result.current.onTick(1, 100);
    rerender({ id: 'b' });
    expect(sendBeat).toHaveBeenCalledTimes(1);
    expect(sendBeat.mock.calls[0]![1]).toBe('a');
  });

  it('al ocultar la pestaña envía con keepalive', () => {
    const { result, unmount } = renderHook(() => useProgressBeacon('c1', 'i1', true), { wrapper });
    result.current.onTick(0, 100); result.current.onTick(1, 100);
    const spy = vi.spyOn(document, 'visibilityState', 'get').mockReturnValue('hidden');
    act(() => { document.dispatchEvent(new Event('visibilitychange')); });
    spy.mockRestore();
    expect(sendBeat).toHaveBeenCalledWith('c1', 'i1', { deltaSeconds: 1, position: 1, duration: 100 }, { keepalive: true });
    unmount();
  });

  it('un latido rechazado se descarta sin rechazo no manejado', async () => {
    sendBeat.mockRejectedValue(new Error('boom'));
    const { result } = renderHook(() => useProgressBeacon('c1', 'i1', true), { wrapper });
    result.current.onTick(0, 100); result.current.onTick(1, 100); result.current.onStop(1);
    await act(async () => { await Promise.resolve(); await Promise.resolve(); });
    expect(sendBeat).toHaveBeenCalledTimes(1);
  });

  it('invalida el progreso solo en la transición a completado', async () => {
    sendBeat.mockResolvedValue(done(true));
    const inv = vi.spyOn(qc, 'invalidateQueries');
    const { result } = renderHook(() => useProgressBeacon('c1', 'i1', true), { wrapper });
    result.current.onTick(0, 100); result.current.onTick(1, 100); result.current.onStop(1);
    await waitFor(() => expect(inv).toHaveBeenCalledTimes(1));
    result.current.onTick(2, 100); result.current.onTick(3, 100); result.current.onStop(3);
    await act(async () => { await Promise.resolve(); await Promise.resolve(); });
    expect(sendBeat).toHaveBeenCalledTimes(2);
    expect(inv).toHaveBeenCalledTimes(1);
  });
});

describe('useCompleteOnOpen', () => {
  it('marca completado una sola vez por montaje', async () => {
    const { rerender } = renderHook(() => useCompleteOnOpen('c1', 'i1', true), { wrapper });
    rerender();
    await waitFor(() => expect(markComplete).toHaveBeenCalledTimes(1));
    expect(markComplete).toHaveBeenCalledWith('c1', 'i1');
  });

  it('no hace nada con enabled=false', () => {
    renderHook(() => useCompleteOnOpen('c1', 'i1', false), { wrapper });
    expect(markComplete).not.toHaveBeenCalled();
  });

  it('absorbe el rechazo', async () => {
    markComplete.mockRejectedValue(new Error('boom'));
    renderHook(() => useCompleteOnOpen('c1', 'i1', true), { wrapper });
    await act(async () => { await Promise.resolve(); await Promise.resolve(); });
    expect(markComplete).toHaveBeenCalledTimes(1);
  });
});
