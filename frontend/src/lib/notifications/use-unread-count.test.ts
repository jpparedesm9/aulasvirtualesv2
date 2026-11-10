import { act, renderHook } from '@testing-library/react';
import { createElement, type ReactNode } from 'react';
import { DataSaverProvider } from '@/components/app/data-saver';
import { POLL_MS } from './constants';
import { notifyChanged } from './notify-changed';
import { useUnreadCount } from './use-unread-count';

vi.mock('next/navigation', () => ({ useRouter: () => ({ refresh: () => undefined }) }));

const URL = '/bff/tenant/notifications/unread-count';
let count: number;
let fail: boolean;
let asked: () => number;

const setVisibility = (state: 'visible' | 'hidden') => {
  Object.defineProperty(document, 'visibilityState', { configurable: true, get: () => state });
  document.dispatchEvent(new Event('visibilitychange'));
};

beforeEach(() => {
  vi.useFakeTimers();
  count = 3; fail = false;
  const spy = vi.spyOn(globalThis, 'fetch').mockImplementation(async () => (fail ? Promise.reject(new TypeError('network')) : Response.json({ count })));
  asked = () => spy.mock.calls.filter(([u]) => String(u) === URL).length;
  setVisibility('visible');
});
afterEach(() => { vi.useRealTimers(); vi.restoreAllMocks(); });

const flush = () => act(async () => { await vi.advanceTimersByTimeAsync(0); });

describe('useUnreadCount', () => {
  it('asks again when notifyChanged() is called and stops listening on unmount', async () => {
    const { result, unmount } = renderHook(() => useUnreadCount());
    await flush();
    count = 1;
    act(() => notifyChanged());
    await flush();
    expect(asked()).toBe(2);
    expect(result.current.count).toBe(1);
    unmount();
    act(() => notifyChanged());
    await flush();
    expect(asked()).toBe(2);
  });

  it('asks on mount and exposes the count', async () => {
    const { result } = renderHook(() => useUnreadCount());
    expect(result.current.count).toBe(0);
    await flush();
    expect(asked()).toBe(1);
    expect(result.current.count).toBe(3);
  });

  it('asks again every POLL_MS', async () => {
    const { result } = renderHook(() => useUnreadCount());
    await flush();
    count = 5;
    await act(async () => { await vi.advanceTimersByTimeAsync(POLL_MS); });
    expect(asked()).toBe(2);
    expect(result.current.count).toBe(5);
  });

  it('does not ask while the tab is hidden, and asks once when it is visible again', async () => {
    renderHook(() => useUnreadCount());
    await flush();
    act(() => setVisibility('hidden'));
    await act(async () => { await vi.advanceTimersByTimeAsync(POLL_MS * 3); });
    expect(asked()).toBe(1);
    act(() => setVisibility('visible'));
    await flush();
    expect(asked()).toBe(2);
  });

  it('asks once on window focus', async () => {
    renderHook(() => useUnreadCount());
    await flush();
    act(() => { window.dispatchEvent(new Event('focus')); });
    await flush();
    expect(asked()).toBe(2);
  });

  it('keeps the count when the request fails', async () => {
    const { result } = renderHook(() => useUnreadCount());
    await flush();
    fail = true;
    await act(async () => { await vi.advanceTimersByTimeAsync(POLL_MS); });
    expect(asked()).toBe(2);
    expect(result.current.count).toBe(3);
  });

  it('refresh() asks on demand', async () => {
    const { result } = renderHook(() => useUnreadCount());
    await flush();
    count = 0;
    act(() => result.current.refresh());
    await flush();
    expect(result.current.count).toBe(0);
  });

  it('ignores a slow older response that arrives after a newer one', async () => {
    let release!: (r: Response) => void;
    const slow = new Promise<Response>((res) => { release = res; });
    vi.spyOn(globalThis, 'fetch').mockImplementationOnce(() => slow).mockImplementation(async () => Response.json({ count: 0 }));
    const { result } = renderHook(() => useUnreadCount());
    act(() => result.current.refresh());
    await flush();
    expect(result.current.count).toBe(0);
    await act(async () => { release(Response.json({ count: 7 })); await vi.advanceTimersByTimeAsync(0); });
    expect(result.current.count).toBe(0);
  });

  it('cleans timers and listeners on unmount', async () => {
    const { unmount } = renderHook(() => useUnreadCount());
    await flush();
    unmount();
    window.dispatchEvent(new Event('focus'));
    await act(async () => { await vi.advanceTimersByTimeAsync(POLL_MS * 2); });
    expect(asked()).toBe(1);
  });
});

describe('useUnreadCount con ahorro de datos', () => {
  // eslint-disable-next-line react/no-children-prop -- este archivo es .ts (sin JSX) y el tipo del proveedor exige `children` como prop
  const wrapper = ({ children }: { children: ReactNode }) => createElement(DataSaverProvider, { initial: { pref: 'on', active: true }, children });

  it('no vuelve a pedir a los 60 s y sí a los 300 s', async () => {
    renderHook(() => useUnreadCount(), { wrapper });
    await flush();
    expect(asked()).toBe(1);
    await act(async () => { await vi.advanceTimersByTimeAsync(POLL_MS * 4); });
    expect(asked()).toBe(1);
    await act(async () => { await vi.advanceTimersByTimeAsync(POLL_MS); });
    expect(asked()).toBe(2);
  });
});
