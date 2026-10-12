// @vitest-environment node
import { buildUpstreamRequest, clientIp, isAllowedPath, passthroughResponse } from './upstream';

describe('isAllowedPath', () => {
  it('allows the four prefixes and nothing else', () => {
    expect(isAllowedPath('public/tenant')).toBe(true);
    expect(isAllowedPath('auth/me')).toBe(true);
    expect(isAllowedPath('tenant/users')).toBe(true);
    expect(isAllowedPath('platform/tenants')).toBe(true);
    expect(isAllowedPath('internal/tls/allow')).toBe(false);
    expect(isAllowedPath('../actuator')).toBe(false);
    expect(isAllowedPath('publicx')).toBe(false);
  });
});

describe('clientIp', () => {
  it('takes the last X-Forwarded-For entry (Caddy appends the real client last)', () => {
    expect(clientIp(new Request('https://x/', { headers: { 'x-forwarded-for': 'spoof, 203.0.113.9' } }), 'x-forwarded-for')).toBe('203.0.113.9');
  });
  it('reads cf-connecting-ip verbatim', () => {
    expect(clientIp(new Request('https://x/', { headers: { 'cf-connecting-ip': '198.51.100.2' } }), 'cf-connecting-ip')).toBe('198.51.100.2');
  });
  it('returns empty when absent', () => {
    expect(clientIp(new Request('https://x/'), 'x-forwarded-for')).toBe('');
  });
});

describe('buildUpstreamRequest', () => {
  it('forwards method, body, query and sets proxy headers; never forwards cookies', async () => {
    const incoming = new Request('https://inst.aulasvirtuales.cloud/bff/tenant/users?page=1', {
      method: 'POST', body: '{"a":1}',
      headers: { 'content-type': 'application/json', 'accept-language': 'en', 'x-forwarded-for': '203.0.113.9', 'if-none-match': '"abc"', cookie: 'av_at=secret' },
    });
    const up = buildUpstreamRequest(incoming, 'tenant/users', { apiBaseUrl: 'http://app:8080', host: 'inst.aulasvirtuales.cloud', proxyToken: 't0k', ipHeader: 'x-forwarded-for', accessToken: 'jwt' });
    expect(up.url).toBe('http://app:8080/api/tenant/users?page=1');
    expect(up.method).toBe('POST');
    expect(await up.text()).toBe('{"a":1}');
    expect(up.headers.get('x-forwarded-host')).toBe('inst.aulasvirtuales.cloud');
    expect(up.headers.get('x-forwarded-for')).toBe('203.0.113.9');
    expect(up.headers.get('x-proxy-token')).toBe('t0k');
    expect(up.headers.get('authorization')).toBe('Bearer jwt');
    expect(up.headers.get('accept-language')).toBe('en');
    expect(up.headers.get('if-none-match')).toBe('"abc"');
    expect(up.headers.get('cookie')).toBeNull();
  });
});

describe('passthroughResponse', () => {
  it.each([204, 205, 304])('%i has a null body', (status) => {
    expect(passthroughResponse(new Response(null, { status })).body).toBeNull();
  });
  it('copies only whitelisted headers and never Set-Cookie', async () => {
    const up = new Response('{"a":1}', { status: 201, headers: { 'content-type': 'application/json', etag: '"x"', 'set-cookie': 'evil=1', 'x-internal': 's', server: 'tomcat' } });
    const res = passthroughResponse(up);
    expect(res.status).toBe(201);
    expect(await res.json()).toEqual({ a: 1 });
    expect(res.headers.get('etag')).toBe('"x"');
    expect(res.headers.get('set-cookie')).toBeNull();
    expect(res.headers.get('x-internal')).toBeNull();
    expect(res.headers.get('server')).toBeNull();
  });
  it('forwards Content-Disposition so a download keeps the backend filename (CSV export)', () => {
    const res = passthroughResponse(new Response('a,b', { headers: { 'content-type': 'text/csv;charset=UTF-8', 'content-disposition': 'attachment; filename="participacion-debate.csv"' } }));
    expect(res.headers.get('content-disposition')).toBe('attachment; filename="participacion-debate.csv"');
  });
});
