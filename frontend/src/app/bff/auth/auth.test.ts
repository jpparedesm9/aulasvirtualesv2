// @vitest-environment node
import { __resetEnvForTests } from '@/lib/env';
import { server, jwtExp, seen } from '@/test/msw';
import { POST as login } from './login/route';
import { GET as refreshGet, POST as refreshPost } from './refresh/route';
import { GET as logoutGet, POST as logout } from './logout/route';
import { GET as session } from './session/route';

beforeAll(() => { process.env.API_BASE_URL = 'http://api.test'; process.env.BFF_PROXY_TOKEN = 't0k'; process.env.COOKIE_SECURE = 'false'; server.listen({ onUnhandledFrame: 'error' }); });
afterAll(() => server.close());

const base = { host: 'inst.aulasvirtuales.cloud', 'x-tenant-host': 'inst.aulasvirtuales.cloud', 'sec-fetch-site': 'same-origin', 'content-type': 'application/json' };
const cookiesOf = (res: Response) => res.headers.getSetCookie();

describe('login', () => {
  it('sets av_at, av_kind and av_rt with the right attributes', async () => {
    const res = await login(new Request('https://inst.aulasvirtuales.cloud/bff/auth/login', { method: 'POST', headers: base, body: JSON.stringify({ login: 'a@b.c', password: 'ok' }) }));
    expect(res.status).toBe(200);
    expect(await res.json()).toEqual({ kind: 'USER' });
    const set = cookiesOf(res);
    expect(set.find((c) => c.startsWith('av_at='))).toMatch(/HttpOnly/);
    expect(set.find((c) => c.startsWith('av_at='))).toMatch(/SameSite=Lax/);
    expect(set.find((c) => c.startsWith('av_rt='))).toMatch(/Path=\/bff\/auth; .*SameSite=Strict; HttpOnly/);
    expect(set.find((c) => c.startsWith('av_kind=USER'))).toBeTruthy();
    expect(set.join(' ')).not.toMatch(/Domain=/);
  });
  it('emits cookies with exact attribute strings', async () => {
    const res = await login(new Request('https://inst.aulasvirtuales.cloud/bff/auth/login', { method: 'POST', headers: base, body: JSON.stringify({ login: 'a@b.c', password: 'ok' }) }));
    const set = cookiesOf(res);
    expect(set).toHaveLength(3);
    expect(set[0]).toMatch(/^av_at=[^;]+; Path=\/; Max-Age=900; SameSite=Lax; HttpOnly$/);
    expect(set[1]).toBe('av_kind=USER; Path=/; Max-Age=2592000; SameSite=Lax; HttpOnly');
    expect(set[2]).toBe('av_rt=rt-1; Path=/bff/auth; Max-Age=2592000; SameSite=Strict; HttpOnly');
  });
  it('adds Secure to every cookie when COOKIE_SECURE=true', async () => {
    process.env.COOKIE_SECURE = 'true';
    __resetEnvForTests();
    try {
      const res = await login(new Request('https://inst.aulasvirtuales.cloud/bff/auth/login', { method: 'POST', headers: base, body: JSON.stringify({ login: 'a@b.c', password: 'ok' }) }));
      const set = cookiesOf(res);
      expect(set).toHaveLength(3);
      expect(set.every((c) => c.endsWith('; HttpOnly; Secure'))).toBe(true);
    } finally {
      process.env.COOKIE_SECURE = 'false';
      __resetEnvForTests();
    }
  });
  it('never forwards the browser cookie/authorization/origin headers or query to the backend', async () => {
    await login(new Request('https://inst.aulasvirtuales.cloud/bff/auth/login?x=1', { method: 'POST', headers: { ...base, cookie: 'av_at=leak; av_rt=leak', authorization: 'Bearer leak', origin: 'https://inst.aulasvirtuales.cloud' }, body: JSON.stringify({ login: 'a@b.c', password: 'ok' }) }));
    expect(seen.login?.headers.get('cookie')).toBeNull();
    expect(seen.login?.headers.get('authorization')).toBeNull();
    expect(seen.login?.headers.get('origin')).toBeNull();
    expect(seen.login?.headers.get('x-proxy-token')).toBe('t0k');
    expect(seen.login?.headers.get('x-forwarded-host')).toBe('inst.aulasvirtuales.cloud');
    expect(new URL(seen.login!.url).search).toBe('');
  });
  it('platform host gets no refresh cookie and kind PLATFORM', async () => {
    const res = await login(new Request('https://aulasvirtuales.cloud/bff/auth/login', { method: 'POST', headers: { ...base, host: 'aulasvirtuales.cloud', 'x-tenant-host': 'aulasvirtuales.cloud', 'x-tenant-kind': 'platform' }, body: JSON.stringify({ login: 'root', password: 'ok' }) }));
    expect(await res.json()).toEqual({ kind: 'PLATFORM' });
    expect(cookiesOf(res).some((c) => c.startsWith('av_rt='))).toBe(false);
  });
  it('passes backend problems through without cookies', async () => {
    const res = await login(new Request('https://inst.aulasvirtuales.cloud/bff/auth/login', { method: 'POST', headers: base, body: JSON.stringify({ login: 'a@b.c', password: 'bad' }) }));
    expect(res.status).toBe(401);
    expect(res.headers.get('content-type')).toContain('problem+json');
    expect(cookiesOf(res)).toHaveLength(0);
  });
});

describe('refresh', () => {
  it('rotates cookies on POST', async () => {
    const res = await refreshPost(new Request('https://inst.aulasvirtuales.cloud/bff/auth/refresh', { method: 'POST', headers: { ...base, cookie: 'av_rt=rt-1' } }));
    expect(res.status).toBe(204);
    expect(cookiesOf(res).find((c) => c.startsWith('av_rt='))).toContain('av_rt=rt-2');
  });
  it('clears cookies (including av_kind) and 401s when the backend rejects', async () => {
    const res = await refreshPost(new Request('https://inst.aulasvirtuales.cloud/bff/auth/refresh', { method: 'POST', headers: { ...base, cookie: 'av_rt=stale' } }));
    expect(res.status).toBe(401);
    expect(cookiesOf(res).every((c) => /Max-Age=0/.test(c))).toBe(true);
    expect(cookiesOf(res).find((c) => c.startsWith('av_kind='))).toMatch(/Max-Age=0/);
  });
  it('GET with next redirects back after refreshing', async () => {
    const res = await refreshGet(new Request('https://inst.aulasvirtuales.cloud/bff/auth/refresh?next=%2Fadmin%2Fusers', { headers: { ...base, cookie: 'av_rt=rt-1' } }));
    expect(res.status).toBe(302);
    expect(res.headers.get('location')).toBe('/admin/users?r=1');
    expect(new URL(seen.refresh!.url).search).toBe('');
    expect(seen.refresh?.headers.get('cookie')).toBeNull();
  });
  it('GET never redirects off-host', async () => {
    const bad = ['https://evil.example', '//evil.example', '/\\evil.example', '/\t/evil.com', '/\n/evil.com', '/\r/evil.com', '/ /evil.com', '/.//evil.com', '/a/..//evil.com', '/%2e//evil.com', '/..//evil.com', 'javascript:alert(1)'];
    for (const next of bad) {
      const res = await refreshGet(new Request(`https://inst.aulasvirtuales.cloud/bff/auth/refresh?next=${encodeURIComponent(next)}`, { headers: { ...base, cookie: 'av_rt=rt-1' } }));
      expect(res.headers.get('location')).toBe('/?r=1');
    }
  });
  it('GET preserves a safe path with query', async () => {
    const res = await refreshGet(new Request('https://inst.aulasvirtuales.cloud/bff/auth/refresh?next=%2Fadmin%2Fusers%3Fpage%3D2', { headers: { ...base, cookie: 'av_rt=rt-1' } }));
    expect(res.headers.get('location')).toBe('/admin/users?page=2&r=1');
  });
  it('GET without refresh cookie goes to login', async () => {
    const res = await refreshGet(new Request('https://inst.aulasvirtuales.cloud/bff/auth/refresh?next=%2Fprofile', { headers: base }));
    expect(res.headers.get('location')).toBe('/login?next=%2Fprofile');
  });
  it('GET failure clears cookies including av_kind so the proxy cannot loop', async () => {
    const res = await refreshGet(new Request('https://inst.aulasvirtuales.cloud/bff/auth/refresh?next=%2Fprofile', { headers: { ...base, cookie: 'av_rt=stale; av_kind=USER' } }));
    expect(res.status).toBe(302);
    expect(res.headers.get('location')).toBe('/login?next=%2Fprofile');
    const set = cookiesOf(res);
    expect(set).toHaveLength(3);
    expect(set.every((c) => /Max-Age=0/.test(c))).toBe(true);
    expect(set.find((c) => c.startsWith('av_kind='))).toMatch(/Max-Age=0/);
  });
});

describe('refresh when the backend is unavailable', () => {
  it.each([['5xx', 'av_rt=rt-503; av_kind=USER'], ['network error', 'av_rt=rt-net; av_kind=USER']])('POST on %s -> 503 problem and cookies untouched', async (_n, c) => {
    const res = await refreshPost(new Request('https://inst.aulasvirtuales.cloud/bff/auth/refresh', { method: 'POST', headers: { ...base, cookie: c } }));
    expect(res.status).toBe(503);
    expect(res.headers.get('content-type')).toContain('problem+json');
    expect((await res.json()).code).toBe('UPSTREAM_UNAVAILABLE');
    expect(cookiesOf(res)).toHaveLength(0);
  });
  it.each([['5xx', 'av_rt=rt-503; av_kind=USER'], ['network error', 'av_rt=rt-net; av_kind=USER']])('GET on %s -> 503 (no redirect loop) and cookies untouched', async (_n, c) => {
    const res = await refreshGet(new Request('https://inst.aulasvirtuales.cloud/bff/auth/refresh?next=%2Fadmin', { headers: { ...base, cookie: c } }));
    expect(res.status).toBe(503);
    expect(res.headers.get('location')).toBeNull();
    expect(cookiesOf(res)).toHaveLength(0);
  });
});

describe('logout & session', () => {
  it('GET logout clears the three cookies and 302s to /login?next= (off-host next ignored)', async () => {
    const res = logoutGet(new Request('https://inst.aulasvirtuales.cloud/bff/auth/logout?next=%2Fprofile%3Fx%3D1', { headers: { ...base, cookie: 'av_rt=rt-1; av_at=x; av_kind=USER' } }));
    expect(res.status).toBe(302);
    expect(res.headers.get('location')).toBe('/login?next=%2Fprofile%3Fx%3D1');
    expect(cookiesOf(res).filter((c) => /Max-Age=0/.test(c))).toHaveLength(3);
    const evil = logoutGet(new Request('https://inst.aulasvirtuales.cloud/bff/auth/logout?next=%2F%2Fevil.example', { headers: base }));
    expect(evil.headers.get('location')).toBe('/login?next=%2F');
  });
  it('logout clears cookies', async () => {
    const res = await logout(new Request('https://inst.aulasvirtuales.cloud/bff/auth/logout', { method: 'POST', headers: { ...base, cookie: 'av_rt=rt-1; av_at=x' } }));
    expect(res.status).toBe(204);
    expect(cookiesOf(res).filter((c) => /Max-Age=0/.test(c))).toHaveLength(3);
  });
  it('session reports exp without leaking tokens', async () => {
    const exp = Math.floor(Date.now() / 1000) + 500;
    const res = await session(new Request('https://inst.aulasvirtuales.cloud/bff/auth/session', { headers: { ...base, cookie: `av_at=${jwtExp(exp)}; av_kind=USER` } }));
    expect(await res.json()).toEqual({ authenticated: true, kind: 'USER', exp });
    expect(res.headers.get('cache-control')).toBe('no-store');
  });
  it('session is unauthenticated when av_kind is missing or invalid', async () => {
    const exp = Math.floor(Date.now() / 1000) + 500;
    for (const kind of ['', '; av_kind=ADMIN']) {
      const res = await session(new Request('https://inst.aulasvirtuales.cloud/bff/auth/session', { headers: { ...base, cookie: `av_at=${jwtExp(exp)}${kind}` } }));
      expect(await res.json()).toEqual({ authenticated: false, kind: null, exp: null });
    }
  });
  it('session unauthenticated', async () => {
    const res = await session(new Request('https://inst.aulasvirtuales.cloud/bff/auth/session', { headers: base }));
    expect(await res.json()).toEqual({ authenticated: false, kind: null, exp: null });
  });
});
