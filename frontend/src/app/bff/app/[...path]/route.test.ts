// @vitest-environment node
import { http, HttpResponse } from 'msw';
import { server } from '@/test/msw';
import { GET, POST } from './route';

beforeAll(() => { process.env.API_BASE_URL = 'http://api.test'; process.env.BFF_PROXY_TOKEN = 't0k'; process.env.COOKIE_SECURE = 'false'; server.listen({ onUnhandledFrame: 'error' }); });
afterEach(() => server.resetHandlers());
afterAll(() => server.close());

const ctx = (path: string[]) => ({ params: Promise.resolve({ path }) });
const req = (url: string, init: RequestInit & { headers?: Record<string, string> } = {}) =>
  new Request(url, { ...init, headers: { host: 'inst.aulasvirtuales.cloud', 'x-tenant-host': 'inst.aulasvirtuales.cloud', 'x-forwarded-for': '203.0.113.9', ...(init.headers ?? {}) } });

describe('BFF mobile app proxy', () => {
  let seen: Headers | undefined;
  beforeEach(() => { seen = undefined; });
  const capture = () => server.use(http.get('http://api.test/api/auth/me', ({ request }) => {
    seen = request.headers;
    return HttpResponse.json({ id: 'u1' }, { headers: { 'set-cookie': 'x=1' } });
  }));
  const url = 'https://inst.aulasvirtuales.cloud/bff/app/auth/me';

  it('forwards the bearer and the institution host, never cookies', async () => {
    capture();
    const res = await GET(req(url, { headers: { authorization: 'Bearer jwt', cookie: 'av_at=cookie' } }), ctx(['auth', 'me']));
    expect(seen?.get('authorization')).toBe('Bearer jwt');
    expect(seen?.get('cookie')).toBeNull();
    expect(seen?.get('x-forwarded-host')).toBe('inst.aulasvirtuales.cloud');
    expect(seen?.get('x-proxy-token')).toBe('t0k');
    expect(res.headers.get('set-cookie')).toBeNull();
    expect(res.headers.get('cache-control')).toBe('no-store');
  });
  it('does not turn a session cookie into a bearer', async () => {
    capture();
    await GET(req(url, { headers: { cookie: 'av_at=cookie' } }), ctx(['auth', 'me']));
    expect(seen).toBeDefined();
    expect(seen?.get('authorization')).toBeNull();
  });
  it('accepts a POST with no Origin or Sec-Fetch-Site', async () => {
    server.use(http.post('http://api.test/api/auth/login', () => HttpResponse.json({ ok: true })));
    const res = await POST(req('https://inst.aulasvirtuales.cloud/bff/app/auth/login', { method: 'POST', body: '{}' }), ctx(['auth', 'login']));
    expect(res.status).toBe(200);
  });
  it('keeps the Cache-Control set by the backend', async () => {
    server.use(http.get('http://api.test/api/public/tenant', () => HttpResponse.json({}, { headers: { 'cache-control': 'public, max-age=60' } })));
    const res = await GET(req('https://inst.aulasvirtuales.cloud/bff/app/public/tenant'), ctx(['public', 'tenant']));
    expect(res.headers.get('cache-control')).toBe('public, max-age=60');
  });
  it('returns 502 problem+json when the backend is unreachable', async () => {
    const res = await GET(req('https://inst.aulasvirtuales.cloud/bff/app/tenant/down'), ctx(['tenant', 'down']));
    expect(res.status).toBe(502);
    expect((await res.json()).code).toBe('UPSTREAM_UNAVAILABLE');
  });
  it.each([[['platform', 'tenants']], [['webhooks', 'x']], [['tenant', '..', 'platform']]])('404 for %j', async (path) => {
    expect((await GET(req(url), ctx(path))).status).toBe(404);
  });
  it('404 on a platform host', async () => {
    expect((await GET(req(url, { headers: { 'x-tenant-kind': 'platform' } }), ctx(['auth', 'me']))).status).toBe(404);
  });
});
