// @vitest-environment node
import { server, jwtExp } from '@/test/msw';
import { POST as login } from './login/route';
import { GET as refreshGet, POST as refreshPost } from './refresh/route';
import { POST as logout } from './logout/route';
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
    expect(res.headers.get('location')).toBe('https://inst.aulasvirtuales.cloud/admin/users');
  });
  it('GET never redirects off-host', async () => {
    for (const next of ['https://evil.example', '//evil.example', '/\\evil.example', 'javascript:alert(1)']) {
      const res = await refreshGet(new Request(`https://inst.aulasvirtuales.cloud/bff/auth/refresh?next=${encodeURIComponent(next)}`, { headers: { ...base, cookie: 'av_rt=rt-1' } }));
      expect(res.headers.get('location')).toBe('https://inst.aulasvirtuales.cloud/');
    }
  });
  it('GET builds the redirect from Host/X-Forwarded-Proto, not from the internal req.url origin', async () => {
    const res = await refreshGet(new Request('http://localhost:3000/bff/auth/refresh?next=%2Fadmin', { headers: { ...base, host: 'demo.localhost:3000', 'x-forwarded-proto': 'https', cookie: 'av_rt=rt-1' } }));
    expect(res.headers.get('location')).toBe('https://demo.localhost:3000/admin');
    const fail = await refreshGet(new Request('http://localhost:3000/bff/auth/refresh?next=%2Fadmin', { headers: { ...base, host: 'demo.localhost:3000', cookie: 'av_rt=stale' } }));
    expect(fail.headers.get('location')).toBe('http://demo.localhost:3000/login?next=%2Fadmin');
  });
  it('GET without refresh cookie goes to login', async () => {
    const res = await refreshGet(new Request('https://inst.aulasvirtuales.cloud/bff/auth/refresh?next=%2Fprofile', { headers: base }));
    expect(res.headers.get('location')).toBe('https://inst.aulasvirtuales.cloud/login?next=%2Fprofile');
  });
  it('GET failure clears cookies including av_kind so the proxy cannot loop', async () => {
    const res = await refreshGet(new Request('https://inst.aulasvirtuales.cloud/bff/auth/refresh?next=%2Fprofile', { headers: { ...base, cookie: 'av_rt=stale; av_kind=USER' } }));
    expect(res.status).toBe(302);
    expect(res.headers.get('location')).toBe('https://inst.aulasvirtuales.cloud/login?next=%2Fprofile');
    const set = cookiesOf(res);
    expect(set).toHaveLength(3);
    expect(set.every((c) => /Max-Age=0/.test(c))).toBe(true);
    expect(set.find((c) => c.startsWith('av_kind='))).toMatch(/Max-Age=0/);
  });
});

describe('logout & session', () => {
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
  it('session unauthenticated', async () => {
    const res = await session(new Request('https://inst.aulasvirtuales.cloud/bff/auth/session', { headers: base }));
    expect(await res.json()).toEqual({ authenticated: false, kind: null, exp: null });
  });
});
