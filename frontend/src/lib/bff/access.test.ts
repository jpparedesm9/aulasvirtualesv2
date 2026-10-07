// @vitest-environment node
import { __resetEnvForTests } from '@/lib/env';
import { fetchBackend } from '@/lib/tenant/server';
import { accessHeaders } from './access';
import { buildUpstreamRequest } from './upstream';

vi.mock('server-only', () => ({}));

describe('accessHeaders', () => {
  it('returns the Cloudflare Access service token headers only when both parts are set', () => {
    expect(accessHeaders({ CF_ACCESS_CLIENT_ID: 'id.access', CF_ACCESS_CLIENT_SECRET: 's3cret' }))
      .toEqual({ 'CF-Access-Client-Id': 'id.access', 'CF-Access-Client-Secret': 's3cret' });
    expect(accessHeaders({ CF_ACCESS_CLIENT_ID: 'id.access', CF_ACCESS_CLIENT_SECRET: '' })).toEqual({});
    expect(accessHeaders({ CF_ACCESS_CLIENT_ID: '', CF_ACCESS_CLIENT_SECRET: '' })).toEqual({});
  });
});

describe('buildUpstreamRequest with extra headers', () => {
  it('adds the extra headers to the upstream request', () => {
    const incoming = new Request('https://admin.example/bff/platform/tenants', { method: 'GET' });
    const req = buildUpstreamRequest(incoming, 'platform/tenants', {
      apiBaseUrl: 'https://admin-api.example', host: 'admin.example', proxyToken: 't', ipHeader: 'x-forwarded-for',
      extraHeaders: { 'CF-Access-Client-Id': 'id' },
    });
    expect(req.headers.get('CF-Access-Client-Id')).toBe('id');
    expect(req.headers.get('X-Proxy-Token')).toBe('t');
    expect(req.url).toBe('https://admin-api.example/api/platform/tenants');
  });
});

describe('fetchBackend', () => {
  afterEach(() => {
    vi.restoreAllMocks();
    delete process.env.CF_ACCESS_CLIENT_ID;
    delete process.env.CF_ACCESS_CLIENT_SECRET;
    __resetEnvForTests();
  });

  it('sends the Access service token when configured', async () => {
    process.env.API_BASE_URL = 'http://api.test';
    process.env.CF_ACCESS_CLIENT_ID = 'id.access';
    process.env.CF_ACCESS_CLIENT_SECRET = 'sec';
    __resetEnvForTests();
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(new Response('{}'));

    await fetchBackend('/api/auth/me', { host: 'admin.test' });

    const headers = new Headers((spy.mock.calls[0]![1] as RequestInit).headers);
    expect(headers.get('CF-Access-Client-Id')).toBe('id.access');
    expect(headers.get('CF-Access-Client-Secret')).toBe('sec');
  });

  it('sends no Access headers when the service token is not configured', async () => {
    process.env.API_BASE_URL = 'http://api.test';
    __resetEnvForTests();
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(new Response('{}'));

    await fetchBackend('/api/auth/me', { host: 'inst.test' });

    expect(new Headers((spy.mock.calls[0]![1] as RequestInit).headers).has('CF-Access-Client-Id')).toBe(false);
  });
});
