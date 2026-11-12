// @vitest-environment node
import { getMe, hasCapability, loadWithPrimary, requireCapability, requireSession, serverApi, serverApiOrNull } from './server';
import type { MeResponse } from '@/lib/tenant/types';

vi.mock('server-only', () => ({}));

const store = vi.hoisted(() => ({ cookies: new Map<string, string>(), pathname: null as string | null }));
const backend = vi.hoisted(() => ({ fetchBackend: vi.fn() }));
const maint = vi.hoisted(() => ({ getMaintenance: vi.fn(), active: false }));
const ctx = vi.hoisted(() => ({ kind: 'tenant' as 'tenant' | 'platform' }));

vi.mock('next/headers', () => ({
  cookies: async () => ({ get: (n: string) => (store.cookies.has(n) ? { value: store.cookies.get(n) } : undefined) }),
  headers: async () => ({ get: (n: string) => (n === 'x-pathname' ? store.pathname : null) }),
}));
vi.mock('next/navigation', () => ({
  redirect: (url: string) => { throw new Error(`NEXT_REDIRECT:${url}`); },
  notFound: () => { throw new Error('NEXT_NOT_FOUND'); },
}));
vi.mock('@/lib/tenant/request', () => ({ tenantRequest: async () => ({ host: 'inst.localhost', kind: ctx.kind, nonce: 'n' }) }));
vi.mock('@/lib/site/maintenance', () => ({ getMaintenance: (...a: unknown[]) => maint.getMaintenance(...a) }));
vi.mock('@/lib/tenant/server', () => backend);

const b64url = (s: string) => btoa(s).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
const jwt = (exp: number) => `${b64url('{"alg":"RS256"}')}.${b64url(JSON.stringify({ exp }))}.sig`;
const future = () => Math.floor(Date.now() / 1000) + 600;
const me = (capabilities: string[]): MeResponse => ({ id: 'u1', kind: 'USER', email: 'a@b.c', displayName: 'Ana Pérez', locale: 'es', timezone: 'UTC', roles: [], capabilities, entitlement: null, nationalId: null });

beforeEach(() => {
  store.cookies.clear(); store.pathname = null; backend.fetchBackend.mockReset(); ctx.kind = 'tenant';
  maint.active = false;
  maint.getMaintenance.mockReset();
  maint.getMaintenance.mockImplementation(async () => ({ active: maint.active, title: 'T', message: 'M', endsAt: null }));
});

describe('hasCapability', () => {
  it('matches exact capabilities and the platform wildcard', () => {
    expect(hasCapability(me(['users:view']), 'users:view')).toBe(true);
    expect(hasCapability(me(['users:view']), 'users:manage')).toBe(false);
    expect(hasCapability(me(['platform:*']), 'anything')).toBe(true);
  });
});

describe('requireSession', () => {
  it('redirects to the refresh endpoint without a session', async () => {
    await expect(requireSession('/profile?x=1')).rejects.toThrow('NEXT_REDIRECT:/bff/auth/refresh?next=%2Fprofile%3Fx%3D1%26r%3D1');
    expect(backend.fetchBackend).not.toHaveBeenCalled();
  });
  it('redirects when the access is expired', async () => {
    store.cookies.set('av_at', jwt(1)); store.cookies.set('av_kind', 'USER');
    await expect(requireSession('/')).rejects.toThrow('NEXT_REDIRECT:/bff/auth/refresh?next=%2F%3Fr%3D1');
  });
  it('redirects when /me answers 401', async () => {
    store.cookies.set('av_at', jwt(future())); store.cookies.set('av_kind', 'USER');
    backend.fetchBackend.mockResolvedValue(new Response(null, { status: 401 }));
    await expect(requireSession('/')).rejects.toThrow('NEXT_REDIRECT:/bff/auth/refresh?next=%2F%3Fr%3D1');
  });
  it('with r=1 in the requested URL and /me still 401, logs out instead of refreshing again', async () => {
    store.cookies.set('av_at', jwt(future())); store.cookies.set('av_kind', 'USER');
    store.pathname = '/profile?x=1&r=1';
    backend.fetchBackend.mockResolvedValue(new Response(null, { status: 401 }));
    await expect(requireSession('/profile')).rejects.toThrow('NEXT_REDIRECT:/bff/auth/logout?next=%2Fprofile');
  });
  it('two passes: first /me 401 refreshes with r=1 in next; back with r=1 and /me still 401 -> logout (no loop)', async () => {
    store.cookies.set('av_at', jwt(future())); store.cookies.set('av_kind', 'USER');
    backend.fetchBackend.mockResolvedValue(new Response(null, { status: 401 }));
    store.pathname = '/admin/users';
    const first = String(await requireSession('/admin/users').then(() => '', (e: Error) => e.message));
    expect(first).toContain('/bff/auth/refresh?next=');
    expect(decodeURIComponent(first.split('next=')[1]!)).toBe('/admin/users?r=1');
    store.pathname = decodeURIComponent(first.split('next=')[1]!);   // el BFF vuelve a esa URL tras el refresh
    await expect(requireSession('/admin/users')).rejects.toThrow('NEXT_REDIRECT:/bff/auth/logout?next=%2Fadmin%2Fusers');
  });
  it('with r=1 but no session cookie it still goes to refresh (nothing to log out)', async () => {
    store.pathname = '/?r=1';
    await expect(requireSession('/')).rejects.toThrow('NEXT_REDIRECT:/bff/auth/refresh?next=%2F%3Fr%3D1');
  });
  it('without r=1 a 401 from /me refreshes once', async () => {
    store.cookies.set('av_at', jwt(future())); store.cookies.set('av_kind', 'USER');
    store.pathname = '/profile';
    backend.fetchBackend.mockResolvedValue(new Response(null, { status: 401 }));
    await expect(requireSession('/profile')).rejects.toThrow('NEXT_REDIRECT:/bff/auth/refresh?next=%2Fprofile%3Fr%3D1');
  });
  it('returns me and the access token, sending bearer + host to the backend', async () => {
    const access = jwt(future());
    store.cookies.set('av_at', access); store.cookies.set('av_kind', 'USER');
    backend.fetchBackend.mockResolvedValue(Response.json(me(['users:view'])));
    const s = await requireSession('/');
    expect(s.access).toBe(access);
    expect(s.me.displayName).toBe('Ana Pérez');
    expect(backend.fetchBackend).toHaveBeenCalledWith('/api/auth/me', expect.objectContaining({ host: 'inst.localhost', accessToken: access }));
  });
  it('throws (error boundary) when /me fails with 5xx', async () => {
    store.cookies.set('av_at', jwt(future())); store.cookies.set('av_kind', 'USER');
    backend.fetchBackend.mockResolvedValue(new Response(null, { status: 503 }));
    await expect(getMe()).rejects.toThrow('me failed: 503');
  });
});

describe('requireCapability', () => {
  beforeEach(() => { store.cookies.set('av_at', jwt(future())); store.cookies.set('av_kind', 'USER'); });
  it('redirects to /forbidden without the capability', async () => {
    backend.fetchBackend.mockResolvedValue(Response.json(me(['users:view'])));
    await expect(requireCapability('/admin/domains', 'tenant:domains:manage')).rejects.toThrow('NEXT_REDIRECT:/forbidden');
  });
  it('passes with the capability', async () => {
    backend.fetchBackend.mockResolvedValue(Response.json(me(['tenant:domains:manage'])));
    await expect(requireCapability('/admin/domains', 'tenant:domains:manage')).resolves.toMatchObject({ me: { id: 'u1' } });
  });
});

describe('maintenance gate', () => {
  beforeEach(() => { store.cookies.set('av_at', jwt(future())); store.cookies.set('av_kind', 'USER'); });

  it('redirects a student to /maintenance (never to /login) while the tenant is in maintenance', async () => {
    maint.active = true;
    backend.fetchBackend.mockResolvedValue(Response.json(me(['course:browse'])));
    await expect(requireSession('/courses')).rejects.toThrow('NEXT_REDIRECT:/maintenance');
  });
  it('also gates requireCapability (before the forbidden check)', async () => {
    maint.active = true;
    backend.fetchBackend.mockResolvedValue(Response.json(me([])));
    await expect(requireCapability('/admin/users', 'users:view')).rejects.toThrow('NEXT_REDIRECT:/maintenance');
  });
  it('lets an administrator with the bypass capability through', async () => {
    maint.active = true;
    backend.fetchBackend.mockResolvedValue(Response.json(me(['tenant:maintenance:bypass'])));
    await expect(requireSession('/')).resolves.toMatchObject({ me: { id: 'u1' } });
  });
  it('does not change anything when the tenant is not in maintenance', async () => {
    backend.fetchBackend.mockResolvedValue(Response.json(me([])));
    await expect(requireSession('/')).resolves.toMatchObject({ me: { id: 'u1' } });
  });
  it('an expired student still refreshes first (no maintenance redirect without a valid /me)', async () => {
    maint.active = true;
    store.cookies.set('av_at', jwt(1));
    await expect(requireSession('/')).rejects.toThrow('NEXT_REDIRECT:/bff/auth/refresh');
  });
  it('never blocks platform sessions', async () => {
    maint.active = true;
    backend.fetchBackend.mockResolvedValue(Response.json({ ...me(['platform:*']), kind: 'PLATFORM' }));
    store.cookies.set('av_kind', 'PLATFORM');
    await expect(requireSession('/console')).resolves.toMatchObject({ me: { kind: 'PLATFORM' } });
  });
  it('leaves the platform console untouched: the platform host never asks about maintenance', async () => {
    ctx.kind = 'platform';
    maint.active = true;
    store.cookies.set('av_kind', 'PLATFORM');
    backend.fetchBackend.mockResolvedValue(Response.json({ ...me([]), kind: 'PLATFORM' }));
    await expect(requireSession('/console')).resolves.toMatchObject({ me: { kind: 'PLATFORM' } });
    expect(maint.getMaintenance).not.toHaveBeenCalled();
  });
  it('asks about maintenance for the request host', async () => {
    backend.fetchBackend.mockResolvedValue(Response.json(me([])));
    await requireSession('/');
    expect(maint.getMaintenance).toHaveBeenCalledWith('inst.localhost');
  });
  it('without a session it does not ask about maintenance', async () => {
    store.cookies.clear();
    await expect(requireSession('/')).rejects.toThrow('NEXT_REDIRECT:/bff/auth/refresh');
    expect(maint.getMaintenance).not.toHaveBeenCalled();
  });
});

describe('serverApi', () => {
  it('returns json and throws on !ok', async () => {
    backend.fetchBackend.mockResolvedValueOnce(Response.json([{ id: 'd1' }]));
    await expect(serverApi('/api/tenant/domains', 'tok')).resolves.toEqual([{ id: 'd1' }]);
    backend.fetchBackend.mockResolvedValueOnce(new Response(null, { status: 403 }));
    await expect(serverApi('/api/tenant/domains', 'tok')).rejects.toThrow('/api/tenant/domains → 403');
  });

  const maintenance503 = () => new Response(JSON.stringify({ status: 503, code: 'MAINTENANCE', title: 'T', detail: 'M' }),
    { status: 503, headers: { 'content-type': 'application/problem+json', 'retry-after': '300' } });

  it('a 503 MAINTENANCE redirects to /maintenance instead of falling into the error boundary', async () => {
    backend.fetchBackend.mockResolvedValueOnce(maintenance503());
    await expect(serverApi('/api/tenant/me/courses', 'tok')).rejects.toThrow('NEXT_REDIRECT:/maintenance');
    backend.fetchBackend.mockResolvedValueOnce(maintenance503());
    await expect(serverApiOrNull('/api/tenant/courses/x', 'tok')).rejects.toThrow('NEXT_REDIRECT:/maintenance');
  });

  it('any other 503 still throws (error boundary)', async () => {
    backend.fetchBackend.mockResolvedValueOnce(new Response('{"code":"UNAVAILABLE"}', { status: 503, headers: { 'content-type': 'application/problem+json' } }));
    await expect(serverApi('/api/tenant/domains', 'tok')).rejects.toThrow('/api/tenant/domains → 503');
    backend.fetchBackend.mockResolvedValueOnce(new Response('<html>', { status: 503 }));
    await expect(serverApi('/api/tenant/domains', 'tok')).rejects.toThrow('/api/tenant/domains → 503');
  });
});

describe('loading page data in parallel with /me', () => {
  const access = () => jwt(future());
  beforeEach(() => { store.cookies.set('av_at', access()); store.cookies.set('av_kind', 'USER'); });

  /** /me que no responde hasta que el test lo decide: permite comprobar qué ya ha empezado mientras tanto. */
  function slowMe(caps: string[]) {
    let answer: () => void = () => undefined;
    backend.fetchBackend.mockImplementation(() => new Promise<Response>((resolve) => { answer = () => resolve(Response.json(me(caps))); }));
    return () => answer();
  }

  it('requireSession starts the page load with the cookie token before /me answers and returns both', async () => {
    const answer = slowMe(['users:view']);
    const load = vi.fn(async (token: string) => ({ token }));
    const pending = requireSession('/admin/users', load);
    await vi.waitFor(() => expect(backend.fetchBackend).toHaveBeenCalledWith('/api/auth/me', expect.anything()));
    expect(load).toHaveBeenCalledTimes(1);                       // los datos ya están en vuelo aunque /me no ha respondido
    answer();
    const s = await pending;
    expect(s.data).toEqual({ token: store.cookies.get('av_at') });
    expect(s.me.id).toBe('u1');
  });

  it('asks /me while the page load is still running (does not wait for the data first)', async () => {
    let release = () => undefined as void;
    const load = vi.fn(() => new Promise<string>((resolve) => { release = () => resolve('datos'); }));
    backend.fetchBackend.mockResolvedValue(Response.json(me([])));
    const pending = requireSession('/x', load);
    await vi.waitFor(() => expect(backend.fetchBackend).toHaveBeenCalledWith('/api/auth/me', expect.anything()), { timeout: 500 });
    release();
    await expect(pending).resolves.toMatchObject({ data: 'datos' });
  });

  it('asks /me, the maintenance state and the page load all together before any of them answers', async () => {
    const answer = slowMe(['users:view']);
    let releaseMaint: () => void = () => undefined;
    maint.getMaintenance.mockImplementation(() => new Promise((resolve) => { releaseMaint = () => resolve({ active: false, title: '', message: '', endsAt: null }); }));
    const load = vi.fn(async () => 'datos');
    const pending = requireSession('/admin/users', load);
    await vi.waitFor(() => {
      expect(backend.fetchBackend).toHaveBeenCalledWith('/api/auth/me', expect.anything());
      expect(maint.getMaintenance).toHaveBeenCalledWith('inst.localhost');
      expect(load).toHaveBeenCalledTimes(1);
    });
    answer(); releaseMaint();
    await expect(pending).resolves.toMatchObject({ data: 'datos' });
  });

  it('requireCapability keeps the permission check: no capability redirects and the early load never leaks as an unhandled rejection', async () => {
    backend.fetchBackend.mockResolvedValue(Response.json(me(['users:view'])));
    const load = vi.fn(async () => { throw new Error('403 del backend'); });
    const unhandled = vi.fn();
    process.on('unhandledRejection', unhandled);
    await expect(requireCapability('/admin/domains', 'tenant:domains:manage', load)).rejects.toThrow('NEXT_REDIRECT:/forbidden');
    await new Promise((r) => setTimeout(r, 20));
    process.off('unhandledRejection', unhandled);
    expect(load).toHaveBeenCalled();
    expect(unhandled).not.toHaveBeenCalled();
  });

  it('without a session it redirects and never calls the backend load', async () => {
    store.cookies.clear();
    const load = vi.fn(async () => 1);
    await expect(requireSession('/admin/users', load)).rejects.toThrow('NEXT_REDIRECT:/bff/auth/refresh');
    expect(load).not.toHaveBeenCalled();
  });

  it('an authorised user still sees the load error (error boundary), as before', async () => {
    backend.fetchBackend.mockResolvedValue(Response.json(me(['users:view'])));
    await expect(requireCapability('/admin/users', 'users:view', async () => { throw new Error('boom'); })).rejects.toThrow('boom');
  });
});

describe('loadWithPrimary', () => {
  it('devuelve el principal y el resto en orden cuando todo responde', async () => {
    await expect(loadWithPrimary(Promise.resolve({ id: 'c1' }), [Promise.resolve([1, 2]), Promise.resolve('x')])).resolves.toEqual([{ id: 'c1' }, [1, 2], 'x']);
  });
  it('responde 404 si el principal es null e ignora los fallos en cascada del resto', async () => {
    const rest = Promise.reject(new Error('/access → 404'));
    await expect(loadWithPrimary(Promise.resolve(null), [rest])).rejects.toThrow('NEXT_NOT_FOUND');
  });
  it('relanza el fallo del principal tal cual', async () => {
    await expect(loadWithPrimary(Promise.reject(new Error('boom')), [Promise.resolve(1)])).rejects.toThrow('boom');
  });
  it('con principal presente, un fallo del resto se relanza (error.tsx, como antes)', async () => {
    await expect(loadWithPrimary(Promise.resolve({ id: 'c1' }), [Promise.resolve(1), Promise.reject(new Error('/categories → 500'))])).rejects.toThrow('/categories → 500');
  });
});
