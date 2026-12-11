// @vitest-environment node
import { http, HttpResponse } from 'msw';
import { __resetEnvForTests } from '@/lib/env';
import { API, server } from '@/test/msw';
import { GET as start } from './start/[provider]/route';
import { GET as finish } from './finish/route';
import { GET as callback } from '../../platform/sso/callback/[provider]/route';

beforeAll(() => { process.env.API_BASE_URL = API; process.env.BFF_PROXY_TOKEN = 't0k'; process.env.COOKIE_SECURE = 'false'; __resetEnvForTests(); server.listen({ onUnhandledFrame: 'error' }); });
afterEach(() => server.resetHandlers());
afterAll(() => server.close());

const INST = 'inst.aulasvirtuales.cloud';
const instHeaders = { host: INST, 'x-tenant-host': INST };
const ctx = (provider: string) => ({ params: Promise.resolve({ provider }) });
const location = (res: Response) => res.headers.get('location');
const problem422 = (reason: string) => HttpResponse.json({ type: 'about:blank', title: 'VALIDATION', status: 422, code: 'VALIDATION', errors: [{ field: 'provider', reason }] }, { status: 422, headers: { 'content-type': 'application/problem+json' } });

describe('GET /bff/sso/start/{provider}', () => {
  let seenBody: unknown; let seenHeaders: Headers | undefined;
  beforeEach(() => {
    seenBody = undefined; seenHeaders = undefined;
    server.use(http.post(`${API}/api/auth/sso/start`, async ({ request }) => {
      seenBody = await request.json(); seenHeaders = request.headers;
      return HttpResponse.json({ authorizationUrl: 'https://accounts.google.com/o/oauth2/v2/auth?state=s1', binding: 'bnd-123' });
    }));
  });

  it('sets av_sso with exact attributes and redirects to the provider', async () => {
    const res = await start(new Request(`https://${INST}/bff/sso/start/google?next=%2Fcourses%2F1`, { headers: { ...instHeaders, cookie: 'av_at=leak', authorization: 'Bearer leak' } }), ctx('google'));
    expect(res.status).toBe(302);
    expect(location(res)).toBe('https://accounts.google.com/o/oauth2/v2/auth?state=s1');
    expect(res.headers.get('cache-control')).toBe('no-store');
    expect(res.headers.getSetCookie()).toEqual(['av_sso=bnd-123%7C%2Fcourses%2F1; Path=/bff/sso; Max-Age=600; SameSite=Lax; HttpOnly']);
    expect(seenBody).toEqual({ provider: 'google', next: '/courses/1' });
    expect(seenHeaders?.get('x-forwarded-host')).toBe(INST);
    expect(seenHeaders?.get('x-proxy-token')).toBe('t0k');
    expect(seenHeaders?.get('cookie')).toBeNull();
    expect(seenHeaders?.get('authorization')).toBeNull();
  });

  it('adds Secure when COOKIE_SECURE=true', async () => {
    process.env.COOKIE_SECURE = 'true'; __resetEnvForTests();
    try {
      const res = await start(new Request(`https://${INST}/bff/sso/start/microsoft`, { headers: instHeaders }), ctx('microsoft'));
      expect(res.headers.getSetCookie()[0]).toBe('av_sso=bnd-123%7C%2F; Path=/bff/sso; Max-Age=600; SameSite=Lax; HttpOnly; Secure');
    } finally { process.env.COOKIE_SECURE = 'false'; __resetEnvForTests(); }
  });

  it.each(['//evil.com', 'https://evil.com', '/\\evil.com', '/.//evil.com'])('sends a sanitised next for %s', async (evil) => {
    const res = await start(new Request(`https://${INST}/bff/sso/start/google?next=${encodeURIComponent(evil)}`, { headers: instHeaders }), ctx('google'));
    expect(seenBody).toEqual({ provider: 'google', next: '/' });
    expect(res.headers.getSetCookie()[0]).toContain('av_sso=bnd-123%7C%2F;');
  });

  it('redirects not_enabled to /login keeping next, without cookies', async () => {
    server.use(http.post(`${API}/api/auth/sso/start`, () => problem422('not_enabled')));
    const res = await start(new Request(`https://${INST}/bff/sso/start/google?next=%2Fprofile`, { headers: instHeaders }), ctx('google'));
    expect(res.status).toBe(302);
    expect(location(res)).toBe('/login?sso_error=not_enabled&next=%2Fprofile');
    expect(res.headers.getSetCookie()).toEqual([]);
  });

  it('maps a failed reason, an unknown reason, a 5xx and a network error to failed', async () => {
    server.use(http.post(`${API}/api/auth/sso/start`, () => problem422('failed')));
    expect(location(await start(new Request(`https://${INST}/bff/sso/start/google`, { headers: instHeaders }), ctx('google')))).toBe('/login?sso_error=failed');
    server.use(http.post(`${API}/api/auth/sso/start`, () => problem422('<script>')));
    expect(location(await start(new Request(`https://${INST}/bff/sso/start/google`, { headers: instHeaders }), ctx('google')))).toBe('/login?sso_error=failed');
    server.use(http.post(`${API}/api/auth/sso/start`, () => new HttpResponse(null, { status: 503 })));
    expect(location(await start(new Request(`https://${INST}/bff/sso/start/google`, { headers: instHeaders }), ctx('google')))).toBe('/login?sso_error=failed');
    server.use(http.post(`${API}/api/auth/sso/start`, () => HttpResponse.error()));
    expect(location(await start(new Request(`https://${INST}/bff/sso/start/google`, { headers: instHeaders }), ctx('google')))).toBe('/login?sso_error=failed');
  });

  it('treats an unknown provider as not_enabled without calling the backend', async () => {
    const res = await start(new Request(`https://${INST}/bff/sso/start/github`, { headers: instHeaders }), ctx('github'));
    expect(location(res)).toBe('/login?sso_error=not_enabled');
    expect(seenBody).toBeUndefined();
  });
});

describe('GET /bff/sso/finish', () => {
  let exchanged: { body?: unknown; headers?: Headers; calls: number };
  const tokens = { accessToken: 'at-1', refreshToken: 'rt-1', tokenType: 'Bearer', expiresIn: 900 };
  beforeEach(() => {
    exchanged = { calls: 0 };
    server.use(http.post(`${API}/api/auth/sso/exchange`, async ({ request }) => {
      exchanged.calls += 1; exchanged.body = await request.json(); exchanged.headers = request.headers;
      return (exchanged.body as { binding: string }).binding === 'bnd-123' ? HttpResponse.json(tokens) : new HttpResponse(null, { status: 401 });
    }));
  });
  const finishReq = (cookie?: string) => new Request(`https://${INST}/bff/sso/finish?pase=pase-1`, { headers: { ...instHeaders, ...(cookie ? { cookie } : {}) } });
  const CLEAR_SSO = 'av_sso=; Path=/bff/sso; Max-Age=0; SameSite=Lax; HttpOnly';

  it('exchanges the pass, sets the session cookies, clears av_sso and goes to the stored next', async () => {
    const res = await finish(finishReq('av_sso=bnd-123%7C%2Fcourses%2F1; av_at=leak'));
    expect(res.status).toBe(302);
    expect(location(res)).toBe('/courses/1');
    expect(res.headers.get('referrer-policy')).toBe('no-referrer');
    expect(res.headers.get('cache-control')).toBe('no-store');
    const set = res.headers.getSetCookie();
    expect(set).toHaveLength(4);
    expect(set[0]).toMatch(/^av_at=at-1; Path=\/; Max-Age=900; SameSite=Lax; HttpOnly$/);
    expect(set[1]).toBe('av_kind=USER; Path=/; Max-Age=2592000; SameSite=Lax; HttpOnly');
    expect(set[2]).toBe('av_rt=rt-1; Path=/bff/auth; Max-Age=2592000; SameSite=Strict; HttpOnly');
    expect(set[3]).toBe(CLEAR_SSO);
    expect(exchanged.body).toEqual({ pase: 'pase-1', binding: 'bnd-123' });
    expect(exchanged.headers?.get('x-forwarded-host')).toBe(INST);
    expect(exchanged.headers?.get('cookie')).toBeNull();
  });

  it.each(['//evil.com', 'https://evil.com', '/\\evil.com'])('never redirects to a malicious stored next (%s)', async (evil) => {
    const res = await finish(finishReq(`av_sso=${encodeURIComponent(`bnd-123|${evil}`)}`));
    expect(location(res)).toBe('/');
  });

  it('without av_sso still burns the pass with an empty binding and redirects to failed', async () => {
    const res = await finish(finishReq());
    expect(exchanged.calls).toBe(1);
    expect(exchanged.body).toEqual({ pase: 'pase-1', binding: '' });
    expect(res.status).toBe(302);
    expect(location(res)).toBe('/login?sso_error=failed');
    expect(res.headers.get('referrer-policy')).toBe('no-referrer');
    expect(res.headers.getSetCookie()).toEqual([CLEAR_SSO]);
  });

  it('on a rejected exchange redirects to failed (keeping next), clears av_sso and sets no session', async () => {
    const res = await finish(finishReq('av_sso=other%7C%2Fprofile'));
    expect(location(res)).toBe('/login?sso_error=failed&next=%2Fprofile');
    expect(res.headers.getSetCookie()).toEqual([CLEAR_SSO]);
  });

  it('on a network error redirects to failed', async () => {
    server.use(http.post(`${API}/api/auth/sso/exchange`, () => HttpResponse.error()));
    const res = await finish(finishReq('av_sso=bnd-123%7C%2F'));
    expect(location(res)).toBe('/login?sso_error=failed');
    expect(res.headers.getSetCookie()).toEqual([CLEAR_SSO]);
  });

  it('without pase does not call the backend', async () => {
    const res = await finish(new Request(`https://${INST}/bff/sso/finish`, { headers: { ...instHeaders, cookie: 'av_sso=bnd-123%7C%2F' } }));
    expect(exchanged.calls).toBe(0);
    expect(location(res)).toBe('/login?sso_error=failed');
  });
});

describe('GET /sso/callback/{provider} (main domain)', () => {
  let seenBody: unknown; let seenHeaders: Headers | undefined; let seenUrl = '';
  const main = (path: string, headers: Record<string, string> = {}) => new Request(`https://aulasvirtuales.cloud${path}`, { headers: { host: 'aulasvirtuales.cloud', 'x-tenant-host': 'aulasvirtuales.cloud', 'x-tenant-kind': 'platform', ...headers } });
  beforeEach(() => {
    seenBody = undefined; seenHeaders = undefined; seenUrl = '';
    server.use(http.post(`${API}/api/public/sso/callback`, async ({ request }) => {
      seenBody = await request.json(); seenHeaders = request.headers; seenUrl = request.url;
      return HttpResponse.json({ redirect: `https://${INST}/bff/sso/finish?pase=p1` });
    }));
  });

  it('forwards code/state, redirects to the returned address, sets no cookies and forwards no browser credentials', async () => {
    const res = await callback(main('/sso/callback/google?code=c1&state=s1&x=1', { cookie: 'av_at=leak; av_sso=leak', authorization: 'Bearer leak', 'x-forwarded-for': '203.0.113.9' }), ctx('google'));
    expect(res.status).toBe(302);
    expect(location(res)).toBe(`https://${INST}/bff/sso/finish?pase=p1`);
    expect(res.headers.get('referrer-policy')).toBe('no-referrer');
    expect(res.headers.getSetCookie()).toEqual([]);
    expect(seenBody).toEqual({ provider: 'google', code: 'c1', state: 's1', error: null });
    expect(new URL(seenUrl).search).toBe('');
    expect(seenHeaders?.get('cookie')).toBeNull();
    expect(seenHeaders?.get('authorization')).toBeNull();
  });

  it('forwards the proxy token and the real client IP so the backend limit is per visitor', async () => {
    await callback(main('/sso/callback/microsoft?code=c1&state=s1', { 'x-forwarded-for': '198.51.100.1, 203.0.113.9' }), ctx('microsoft'));
    expect(seenHeaders?.get('x-proxy-token')).toBe('t0k');
    expect(seenHeaders?.get('x-forwarded-for')).toBe('203.0.113.9');
    expect(seenHeaders?.get('x-forwarded-host')).toBe('aulasvirtuales.cloud');
  });

  it('forwards a provider error', async () => {
    await callback(main('/sso/callback/google?error=access_denied&state=s1'), ctx('google'));
    expect(seenBody).toEqual({ provider: 'google', code: null, state: 's1', error: 'access_denied' });
  });

  it('goes to /?sso_error=failed when the backend returns a null redirect, fails or is unreachable', async () => {
    server.use(http.post(`${API}/api/public/sso/callback`, () => HttpResponse.json({ redirect: null })));
    expect(location(await callback(main('/sso/callback/google?state=s1'), ctx('google')))).toBe('/?sso_error=failed');
    server.use(http.post(`${API}/api/public/sso/callback`, () => new HttpResponse(null, { status: 429 })));
    expect(location(await callback(main('/sso/callback/google?state=s1'), ctx('google')))).toBe('/?sso_error=failed');
    server.use(http.post(`${API}/api/public/sso/callback`, () => HttpResponse.error()));
    expect(location(await callback(main('/sso/callback/google?state=s1'), ctx('google')))).toBe('/?sso_error=failed');
  });

  it('rejects an unknown provider without calling the backend', async () => {
    const res = await callback(main('/sso/callback/github?code=c&state=s'), ctx('github'));
    expect(location(res)).toBe('/?sso_error=failed');
    expect(seenBody).toBeUndefined();
  });

  const answer = (redirect: string) => server.use(http.post(`${API}/api/public/sso/callback`, () => HttpResponse.json({ redirect })));
  const go = () => callback(main('/sso/callback/google?code=c&state=s'), ctx('google'));

  it.each(['aulasvirtuales://sso?pase=p1', 'aulasvirtuales://sso?error=cancelled', `https://${INST}/login?sso_error=failed`])('follows %s', async (to) => {
    answer(to);
    expect(location(await go())).toBe(to);
  });

  it.each(['https://evil.test/phish', 'evil://sso?pase=p1', 'aulasvirtuales://other?pase=p1', `http://${INST}/bff/sso/finish?pase=p1`, 'javascript:alert(1)', '//evil.test/login'])('refuses %s', async (to) => {
    process.env.COOKIE_SECURE = 'true';
    __resetEnvForTests();
    try {
      answer(to);
      expect(location(await go())).toBe('/?sso_error=failed');
    } finally {
      process.env.COOKIE_SECURE = 'false';
      __resetEnvForTests();
    }
  });
});
