import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { act, renderHook, waitFor } from '@testing-library/react';
import type { ReactNode } from 'react';
import { progressKey } from './api';
import { useCompleteOnOpen, useProgressBeacon } from './hooks';
import type { CourseProgress } from './types';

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

describe('useProgressBeacon — caché del progreso', () => {
  const cached = (): CourseProgress => ({ tracked: true, course: { done: 0, total: 2, percent: 0 }, sections: [],
    items: [{ itemId: 'i1', completed: false, position: 10 }, { itemId: 'i2', completed: false, position: 7 }] });
  const play = (r: { current: { onTick: (t: number, d?: number) => void; onStop: (t?: number) => void } }) => { r.current.onTick(0, 100); r.current.onTick(1, 100); r.current.onStop(1); };

  it('actualiza la posición y completado del ítem en la caché con la respuesta', async () => {
    qc.setQueryData(progressKey('c1'), cached());
    sendBeat.mockResolvedValue({ itemId: 'i1', completed: false, position: 300 });
    const { result } = renderHook(() => useProgressBeacon('c1', 'i1', true), { wrapper });
    play(result);
    await waitFor(() => expect(qc.getQueryData<CourseProgress>(progressKey('c1'))!.items[0]!.position).toBe(300));
    const after = qc.getQueryData<CourseProgress>(progressKey('c1'))!;
    expect(after.items[1]).toEqual({ itemId: 'i2', completed: false, position: 7 });
    expect(after.tracked).toBe(true);
  });

  it('añade el ítem si la caché aún no lo tenía y no falla con la caché vacía', async () => {
    qc.setQueryData(progressKey('c1'), { ...cached(), items: [] });
    sendBeat.mockResolvedValue({ itemId: 'i1', completed: true, position: 50 });
    const { result } = renderHook(() => useProgressBeacon('c1', 'i1', true), { wrapper });
    play(result);
    await waitFor(() => expect(qc.getQueryData<CourseProgress>(progressKey('c1'))!.items).toEqual([{ itemId: 'i1', completed: true, position: 50 }]));
  });

  it('con la caché vacía no la crea', async () => {
    const { result } = renderHook(() => useProgressBeacon('c1', 'i1', true), { wrapper });
    play(result);
    await act(async () => { await Promise.resolve(); await Promise.resolve(); });
    expect(sendBeat).toHaveBeenCalledTimes(1);
    expect(qc.getQueryData(progressKey('c1'))).toBeUndefined();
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
