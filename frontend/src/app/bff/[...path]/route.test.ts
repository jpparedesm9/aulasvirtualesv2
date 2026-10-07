// @vitest-environment node
import { server } from '@/test/msw';
import { GET, POST } from './route';

beforeAll(() => { process.env.API_BASE_URL = 'http://api.test'; process.env.BFF_PROXY_TOKEN = 't0k'; process.env.COOKIE_SECURE = 'false'; server.listen({ onUnhandledFrame: 'error' }); });
afterAll(() => server.close());

const ctx = (path: string[]) => ({ params: Promise.resolve({ path }) });
const req = (url: string, init: RequestInit & { headers?: Record<string, string> } = {}) =>
  new Request(url, { ...init, headers: { host: 'inst.aulasvirtuales.cloud', 'x-tenant-host': 'inst.aulasvirtuales.cloud', 'x-forwarded-for': '203.0.113.9', ...(init.headers ?? {}) } });

describe('BFF proxy', () => {
  it('forwards public routes with proxy headers', async () => {
    const res = await GET(req('https://inst.aulasvirtuales.cloud/bff/public/tenant'), ctx(['public', 'tenant']));
    expect(res.status).toBe(200);
    expect(await res.json()).toMatchObject({ host: 'inst.aulasvirtuales.cloud', ip: '203.0.113.9', token: 't0k' });
  });
  it('adds the Bearer from the av_at cookie and passes ETag back', async () => {
    const res = await GET(req('https://inst.aulasvirtuales.cloud/bff/tenant/users', { headers: { cookie: 'av_at=jwt' } }), ctx(['tenant', 'users']));
    expect(res.status).toBe(200);
    expect(res.headers.get('etag')).toBe('"u1"');
  });
  it('returns the backend 401 untouched (no refresh in the proxy)', async () => {
    const res = await GET(req('https://inst.aulasvirtuales.cloud/bff/tenant/users'), ctx(['tenant', 'users']));
    expect(res.status).toBe(401);
    expect(res.headers.get('content-type')).toContain('problem+json');
  });
  it('streams a mutation body and returns a backend 401 on it untouched (no undici auth-retry failure)', async () => {
    const res = await POST(req('https://inst.aulasvirtuales.cloud/bff/tenant/users', { method: 'POST', body: '{"a":1}', headers: { 'sec-fetch-site': 'same-origin', 'content-type': 'application/json' } }), ctx(['tenant', 'users']));
    expect(res.status).toBe(401);
    expect(res.headers.get('content-type')).toContain('problem+json');
  });
  it('forwards a mutation with the Bearer and returns 201', async () => {
    const res = await POST(req('https://inst.aulasvirtuales.cloud/bff/tenant/users', { method: 'POST', body: '{"a":1}', headers: { 'sec-fetch-site': 'same-origin', 'content-type': 'application/json', cookie: 'av_at=jwt' } }), ctx(['tenant', 'users']));
    expect(res.status).toBe(201);
  });
  it('re-encodes path segments so %3F/%23 cannot inject a query or fragment', async () => {
    const res = await GET(req('https://inst.aulasvirtuales.cloud/bff/tenant/users/a%3Fb', { headers: { cookie: 'av_at=jwt' } }), ctx(['tenant', 'users', 'a?b']));
    expect(await res.json()).toEqual({ id: 'a?b', url: '/api/tenant/users/a%3Fb' });
    const res2 = await GET(req('https://inst.aulasvirtuales.cloud/bff/tenant/users/a%23b'), ctx(['tenant', 'users', 'a#b']));
    expect(await res2.json()).toEqual({ id: 'a#b', url: '/api/tenant/users/a%23b' });
  });
  it('strips upstream Set-Cookie and non-whitelisted headers', async () => {
    const res = await GET(req('https://inst.aulasvirtuales.cloud/bff/tenant/cookies'), ctx(['tenant', 'cookies']));
    expect(res.headers.get('set-cookie')).toBeNull();
    expect(res.headers.get('x-internal')).toBeNull();
    expect(res.headers.get('etag')).toBe('"c1"');
  });
  it('returns 304 with a null body and no Set-Cookie', async () => {
    const res = await GET(req('https://inst.aulasvirtuales.cloud/bff/tenant/not-modified'), ctx(['tenant', 'not-modified']));
    expect(res.status).toBe(304);
    expect(res.body).toBeNull();
    expect(res.headers.get('set-cookie')).toBeNull();
  });
  it('returns 502 problem+json when the backend is unreachable', async () => {
    const res = await GET(req('https://inst.aulasvirtuales.cloud/bff/tenant/down'), ctx(['tenant', 'down']));
    expect(res.status).toBe(502);
    expect(res.headers.get('content-type')).toContain('problem+json');
    expect((await res.json()).code).toBe('UPSTREAM_UNAVAILABLE');
  });
  it('404s outside the allow-list', async () => {
    const res = await GET(req('https://inst.aulasvirtuales.cloud/bff/internal/tls/allow'), ctx(['internal', 'tls', 'allow']));
    expect(res.status).toBe(404);
  });
  it('rejects cross-site mutations', async () => {
    const res = await POST(req('https://inst.aulasvirtuales.cloud/bff/tenant/users', { method: 'POST', body: '{}', headers: { 'sec-fetch-site': 'cross-site' } }), ctx(['tenant', 'users']));
    expect(res.status).toBe(403);
  });
});
