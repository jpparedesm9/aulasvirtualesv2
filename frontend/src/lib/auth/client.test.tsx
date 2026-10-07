import { act, renderHook } from '@testing-library/react';
import { __resetRefreshForTests, refreshOnce, scheduleProactiveRefresh, useSessionKeepAlive } from './client';
import { apiFetch } from '@/lib/api/client';

const exp = (secondsFromNow: number) => Math.floor(Date.now() / 1000) + secondsFromNow;
const session = (e: number | null) => Response.json({ authenticated: e !== null, kind: 'USER', exp: e });

describe('scheduleProactiveRefresh', () => {
  beforeEach(() => { __resetRefreshForTests(); vi.restoreAllMocks(); vi.spyOn(Math, 'random').mockReturnValue(0.5); vi.useFakeTimers(); });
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

describe('proactive refresh jitter', () => {
  beforeEach(() => { __resetRefreshForTests(); vi.restoreAllMocks(); vi.useFakeTimers(); });
  afterEach(() => { vi.useRealTimers(); });

  it.each([[0, 234_000, 236_000], [1, 244_000, 246_000]])('Math.random()=%s fires within ±5 s of exp-60s', async (rnd, before, after) => {
    vi.spyOn(Math, 'random').mockReturnValue(rnd);
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(new Response(null, { status: 204 }));
    scheduleProactiveRefresh(exp(300));
    await vi.advanceTimersByTimeAsync(before);
    expect(spy).not.toHaveBeenCalled();
    await vi.advanceTimersByTimeAsync(after - before);
    expect(spy).toHaveBeenCalledTimes(1);
  });
});

describe('refreshOnce across tabs (Web Locks)', () => {
  let chain: Promise<unknown>;
  const installLocks = () => {
    chain = Promise.resolve();
    // Serializa los callbacks como el LockManager real: el siguiente no empieza hasta que acaba el anterior.
    Object.defineProperty(navigator, 'locks', {
      configurable: true,
      value: { request: vi.fn((_name: string, cb: () => Promise<unknown>) => { const p = chain.then(() => cb()); chain = p.catch(() => undefined); return p; }) },
    });
  };
  beforeEach(() => { __resetRefreshForTests(); vi.restoreAllMocks(); installLocks(); });
  afterEach(() => { Reflect.deleteProperty(navigator, 'locks'); });

  /** Backend simulado con cookie compartida: el POST renueva el exp; el GET de sesión lo refleja. */
  function sharedSession(initialExp: number) {
    let current = initialExp;
    const calls: string[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
      const url = String(input); calls.push(`${init?.method ?? 'GET'} ${url}`);
      if (url.endsWith('/bff/auth/session')) return Response.json({ authenticated: true, kind: 'USER', exp: current });
      current = exp(900);
      return new Response(null, { status: 204 });
    });
    return calls;
  }
  const posts = (calls: string[]) => calls.filter((c) => c === 'POST /bff/auth/refresh');

  it('two tabs (separate in-tab single-flights) refresh once: the second finds a fresh exp and skips the POST', async () => {
    const calls = sharedSession(exp(30));
    const tabA = refreshOnce();
    __resetRefreshForTests(); // otra pestaña = otra instancia del módulo
    const tabB = refreshOnce();
    await expect(Promise.all([tabA, tabB])).resolves.toEqual([true, true]);
    expect(posts(calls)).toHaveLength(1);
    expect(calls.filter((c) => c.endsWith('/bff/auth/session'))).toHaveLength(2);
  });

  it('skips the POST when another tab already refreshed (exp > now + 120 s)', async () => {
    const calls = sharedSession(exp(900));
    await expect(refreshOnce()).resolves.toBe(true);
    expect(posts(calls)).toHaveLength(0);
    expect(navigator.locks.request).toHaveBeenCalledWith('av-refresh', expect.any(Function));
  });

  it('posts when the session read says the access is about to expire', async () => {
    const calls = sharedSession(exp(60));
    await expect(refreshOnce()).resolves.toBe(true);
    expect(posts(calls)).toHaveLength(1);
  });

  it('posts when the session read fails', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
      if (String(input).endsWith('/bff/auth/session')) throw new Error('offline');
      return new Response(null, { status: 204 });
    });
    await expect(refreshOnce()).resolves.toBe(true);
    expect(spy.mock.calls.filter(([u]) => String(u).endsWith('/bff/auth/refresh'))).toHaveLength(1);
  });

  it('keeps the in-tab single-flight inside the lock path', async () => {
    const calls = sharedSession(exp(30));
    await Promise.all([refreshOnce(), refreshOnce(), refreshOnce()]);
    expect(posts(calls)).toHaveLength(1);
    expect(navigator.locks.request).toHaveBeenCalledTimes(1);
  });

  it('without navigator.locks falls back to a plain POST (no session read)', async () => {
    Reflect.deleteProperty(navigator, 'locks');
    const calls = sharedSession(exp(900));
    await expect(refreshOnce()).resolves.toBe(true);
    expect(calls).toEqual(['POST /bff/auth/refresh']);
  });
});

describe('useSessionKeepAlive', () => {
  beforeEach(() => { __resetRefreshForTests(); vi.restoreAllMocks(); vi.spyOn(Math, 'random').mockReturnValue(0.5); vi.useFakeTimers(); });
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
