import { apiFetch, api } from './client';
import { __resetRefreshForTests } from '@/lib/auth/client';
import { __resetMaintenanceRedirectForTests } from './client';

const problem = (status: number, code: string, extra: Record<string, unknown> = {}) =>
  new Response(JSON.stringify({ status, code, ...extra }), { status, headers: { 'content-type': 'application/problem+json' } });

describe('apiFetch', () => {
  beforeEach(() => { __resetRefreshForTests(); vi.restoreAllMocks(); vi.unstubAllGlobals(); });

  it('two concurrent 401s trigger exactly one refresh and both retries succeed', async () => {
    const seen = new Map<string, number>();
    const calls: string[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
      const url = String(input);
      calls.push(url);
      if (url.endsWith('/bff/auth/refresh')) return new Response(null, { status: 204 });
      const n = (seen.get(url) ?? 0) + 1; seen.set(url, n);
      if (n === 1) return problem(401, 'TOKEN_INVALID');
      return Response.json({ ok: url });
    });
    const [a, b] = await Promise.all([apiFetch<{ ok: string }>('tenant/users'), apiFetch<{ ok: string }>('tenant/domains')]);
    expect(a.ok).toContain('tenant/users');
    expect(b.ok).toContain('tenant/domains');
    expect(calls.filter((c) => c.endsWith('/bff/auth/refresh'))).toHaveLength(1);
  });

  it('throws ApiError with field errors on 422 and does not refresh', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(problem(422, 'VALIDATION', { errors: [{ field: 'email', message: 'inválido' }] }));
    await expect(apiFetch('tenant/users', { method: 'POST', body: {} })).rejects.toMatchObject({ code: 'VALIDATION', fieldErrors: { email: 'inválido' } });
    expect(spy).toHaveBeenCalledTimes(1);
  });

  it('redirects to login when refresh fails', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => String(input).endsWith('/bff/auth/refresh')
      ? new Response(null, { status: 401 })
      : problem(401, 'TOKEN_INVALID'));
    const assign = vi.fn();
    vi.stubGlobal('location', { pathname: '/admin/users', search: '', assign });
    await expect(apiFetch('tenant/users')).rejects.toMatchObject({ code: 'TOKEN_INVALID' });
    expect(assign).toHaveBeenCalledWith('/login?next=%2Fadmin%2Fusers');
  });

  it('redirectOn401:false surfaces the error without sending the user to login', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => String(input).endsWith('/bff/auth/refresh')
      ? new Response(null, { status: 401 })
      : problem(401, 'TOKEN_INVALID'));
    const assign = vi.fn();
    vi.stubGlobal('location', { pathname: '/tenant/courses/c1', search: '', assign });
    await expect(apiFetch('tenant/courses/c1/items/i1/progress', { method: 'PUT', body: {}, redirectOn401: false })).rejects.toMatchObject({ code: 'TOKEN_INVALID' });
    expect(assign).not.toHaveBeenCalled();
  });

  it('retry:false never refreshes (login endpoint) and surfaces the problem', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(problem(401, 'TOKEN_INVALID'));
    await expect(apiFetch('auth/login', { method: 'POST', body: {}, retry: false })).rejects.toMatchObject({ code: 'TOKEN_INVALID' });
    expect(spy).toHaveBeenCalledTimes(1);
  });

  it('does not refresh on an INVALID_CREDENTIALS 401', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(problem(401, 'INVALID_CREDENTIALS', { detail: 'No' }));
    await expect(apiFetch('auth/password/change', { method: 'POST', body: {} })).rejects.toMatchObject({ code: 'INVALID_CREDENTIALS' });
    expect(spy).toHaveBeenCalledTimes(1);
  });

  it('retries only once: a second 401 after a successful refresh surfaces', async () => {
    const calls: string[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
      const url = String(input); calls.push(url);
      return url.endsWith('/bff/auth/refresh') ? new Response(null, { status: 204 }) : problem(401, 'TOKEN_INVALID');
    });
    await expect(apiFetch('tenant/users')).rejects.toMatchObject({ code: 'TOKEN_INVALID' });
    expect(calls.filter((c) => c.endsWith('/bff/auth/refresh'))).toHaveLength(1);
    expect(calls).toHaveLength(3);
  });

  it('prefixes /bff/, sends JSON and returns undefined on 204', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(new Response(null, { status: 204 }));
    await expect(api.post('/auth/password/change', { a: 1 })).resolves.toBeUndefined();
    const [url, init] = spy.mock.calls[0]!;
    expect(url).toBe('/bff/auth/password/change');
    expect(init?.method).toBe('POST');
    expect(init?.body).toBe('{"a":1}');
    expect(new Headers(init?.headers).get('content-type')).toBe('application/json');
    expect(init?.credentials).toBe('same-origin');
  });

  it('returns undefined for an empty 202 body', async () => {
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(new Response(null, { status: 202 }));
    await expect(apiFetch('auth/password-reset/request', { method: 'POST', body: { email: 'a@b.c' } })).resolves.toBeUndefined();
  });

  it('sends FormData untouched without a content-type', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json({}));
    const fd = new FormData(); fd.set('f', 'x');
    await apiFetch('tenant/logo', { method: 'POST', body: fd });
    const [, init] = spy.mock.calls[0]!;
    expect(init?.body).toBe(fd);
    expect(new Headers(init?.headers).has('content-type')).toBe(false);
  });

  describe('503 MAINTENANCE', () => {
    beforeEach(() => { __resetMaintenanceRedirectForTests(); });

    it('does one hard navigation to /maintenance, even with parallel failing requests, and still throws the ApiError', async () => {
      vi.spyOn(globalThis, 'fetch').mockImplementation(async () => problem(503, 'MAINTENANCE', { title: 'Mantenimiento' }));
      const assign = vi.fn();
      vi.stubGlobal('location', { pathname: '/courses', search: '', assign });
      const results = await Promise.allSettled([apiFetch('tenant/courses'), apiFetch('tenant/users')]);
      for (const r of results) expect(r).toMatchObject({ status: 'rejected', reason: { code: 'MAINTENANCE', status: 503 } });
      expect(assign).toHaveBeenCalledTimes(1);
      expect(assign).toHaveBeenCalledWith('/maintenance');
    });

    it('does not navigate when already on /maintenance', async () => {
      vi.spyOn(globalThis, 'fetch').mockResolvedValue(problem(503, 'MAINTENANCE'));
      const assign = vi.fn();
      vi.stubGlobal('location', { pathname: '/maintenance', search: '', assign });
      await expect(apiFetch('tenant/courses')).rejects.toMatchObject({ code: 'MAINTENANCE' });
      expect(assign).not.toHaveBeenCalled();
    });

    it('re-arms after a few seconds so a cancelled navigation does not disable later redirects', async () => {
      vi.useFakeTimers();
      try {
        vi.spyOn(globalThis, 'fetch').mockImplementation(async () => problem(503, 'MAINTENANCE'));
        const assign = vi.fn();
        vi.stubGlobal('location', { pathname: '/courses', search: '', assign });
        await expect(apiFetch('tenant/courses')).rejects.toMatchObject({ code: 'MAINTENANCE' });
        await expect(apiFetch('tenant/courses')).rejects.toMatchObject({ code: 'MAINTENANCE' });
        expect(assign).toHaveBeenCalledTimes(1);
        vi.advanceTimersByTime(5_100);
        await expect(apiFetch('tenant/courses')).rejects.toMatchObject({ code: 'MAINTENANCE' });
        expect(assign).toHaveBeenCalledTimes(2);
      } finally { vi.useRealTimers(); }
    });

    it('ignores other 503s', async () => {
      vi.spyOn(globalThis, 'fetch').mockResolvedValue(problem(503, 'UNAVAILABLE'));
      const assign = vi.fn();
      vi.stubGlobal('location', { pathname: '/courses', search: '', assign });
      await expect(apiFetch('tenant/courses')).rejects.toMatchObject({ code: 'UNAVAILABLE' });
      expect(assign).not.toHaveBeenCalled();
    });
  });
});
