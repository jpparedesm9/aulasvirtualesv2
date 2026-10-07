import { act, renderHook } from '@testing-library/react';
import { __resetRefreshForTests, refreshOnce, scheduleProactiveRefresh, useSessionKeepAlive } from './client';
import { apiFetch } from '@/lib/api/client';

const exp = (secondsFromNow: number) => Math.floor(Date.now() / 1000) + secondsFromNow;
const session = (e: number | null) => Response.json({ authenticated: e !== null, kind: 'USER', exp: e });

describe('scheduleProactiveRefresh', () => {
  beforeEach(() => { __resetRefreshForTests(); vi.restoreAllMocks(); vi.useFakeTimers(); });
  afterEach(() => { vi.useRealTimers(); });

  it('refreshes once when 60 s remain and calls onDone', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(new Response(null, { status: 204 }));
    const done = vi.fn();
    scheduleProactiveRefresh(exp(300), done);
    await vi.advanceTimersByTimeAsync(239_000);
    expect(spy).not.toHaveBeenCalled();
    await vi.advanceTimersByTimeAsync(2_000);
    expect(spy).toHaveBeenCalledTimes(1);
    expect(done).toHaveBeenCalledTimes(1);
  });

  it('the canceller prevents the refresh', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(new Response(null, { status: 204 }));
    const cancel = scheduleProactiveRefresh(exp(300));
    cancel();
    await vi.advanceTimersByTimeAsync(400_000);
    expect(spy).not.toHaveBeenCalled();
  });

  it('does nothing without exp', async () => {
    const spy = vi.spyOn(globalThis, 'fetch');
    scheduleProactiveRefresh(null)();
    await vi.advanceTimersByTimeAsync(400_000);
    expect(spy).not.toHaveBeenCalled();
  });

  it('refreshOnce is single-flight and reports failure', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(new Response(null, { status: 401 }));
    const [a, b] = await Promise.all([refreshOnce(), refreshOnce()]);
    expect([a, b]).toEqual([false, false]);
    expect(spy).toHaveBeenCalledTimes(1);
  });
});

describe('useSessionKeepAlive', () => {
  beforeEach(() => { __resetRefreshForTests(); vi.restoreAllMocks(); vi.useFakeTimers(); });
  afterEach(() => { vi.useRealTimers(); });

  it('reads the session on mount, refreshes at exp-60s once, and reschedules from the new session', async () => {
    let sessions = 0;
    const calls: string[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
      const url = String(input); calls.push(url);
      if (url.endsWith('/bff/auth/session')) { sessions += 1; return session(exp(sessions === 1 ? 300 : 900)); }
      return new Response(null, { status: 204 });
    });
    renderHook(() => useSessionKeepAlive());
    await vi.advanceTimersByTimeAsync(0);
    expect(calls).toEqual(['/bff/auth/session']);
    await vi.advanceTimersByTimeAsync(241_000);
    expect(calls.filter((c) => c.endsWith('/bff/auth/refresh'))).toHaveLength(1);
    expect(calls.filter((c) => c.endsWith('/bff/auth/session'))).toHaveLength(2);
    // Sin refresco adicional hasta el siguiente exp-60s.
    await vi.advanceTimersByTimeAsync(300_000);
    expect(calls.filter((c) => c.endsWith('/bff/auth/refresh'))).toHaveLength(1);
  });

  it('shares the single flight with apiFetch', async () => {
    const calls: string[] = [];
    let first = true;
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
      const url = String(input); calls.push(url);
      if (url.endsWith('/bff/auth/session')) return session(exp(61));
      if (url.endsWith('/bff/auth/refresh')) { await new Promise((r) => setTimeout(r, 50)); return new Response(null, { status: 204 }); }
      if (first) { first = false; return new Response(JSON.stringify({ status: 401, code: 'TOKEN_INVALID' }), { status: 401, headers: { 'content-type': 'application/problem+json' } }); }
      return Response.json({ ok: true });
    });
    renderHook(() => useSessionKeepAlive());
    await vi.advanceTimersByTimeAsync(0);
    // El temporizador proactivo dispara a 1 s; apiFetch recibe un 401 mientras el refresco está en vuelo.
    await vi.advanceTimersByTimeAsync(1_000);
    const p = apiFetch<{ ok: boolean }>('tenant/users');
    await vi.advanceTimersByTimeAsync(100);
    await expect(p).resolves.toEqual({ ok: true });
    expect(calls.filter((c) => c.endsWith('/bff/auth/refresh'))).toHaveLength(1);
  });

  it('cancels the timer on unmount', async () => {
    const calls: string[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => { calls.push(String(input)); return session(exp(120)); });
    const { unmount } = renderHook(() => useSessionKeepAlive());
    await vi.advanceTimersByTimeAsync(0);
    unmount();
    await vi.advanceTimersByTimeAsync(200_000);
    expect(calls.filter((c) => c.endsWith('/bff/auth/refresh'))).toHaveLength(0);
  });

  it('does not schedule when the session is not authenticated or the read fails', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockRejectedValue(new Error('offline'));
    renderHook(() => useSessionKeepAlive());
    await act(async () => { await vi.advanceTimersByTimeAsync(400_000); });
    expect(spy).toHaveBeenCalledTimes(1);
  });
});
