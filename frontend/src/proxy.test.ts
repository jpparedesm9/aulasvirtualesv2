// @vitest-environment node
import { NextRequest } from 'next/server';
import { proxy } from './proxy';

const b64url = (s: string) => btoa(s).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
const jwt = (exp: number) => `${b64url('{"alg":"RS256"}')}.${b64url(JSON.stringify({ exp }))}.sig`;
const rewrittenTo = (res: Response) => res.headers.get('x-middleware-rewrite') ?? '';
const redirectedTo = (res: Response) => res.headers.get('location') ?? '';
const requestHeader = (res: Response, name: string) => res.headers.get(`x-middleware-request-${name}`) ?? '';

beforeAll(() => { process.env.APP_BASE_DOMAIN = 'aulasvirtuales.cloud'; });

describe('proxy', () => {
  it('rewrites platform host to the /platform segment and sets tenant headers + CSP', async () => {
    const res = await proxy(new NextRequest('https://aulasvirtuales.cloud/register', { headers: { host: 'AulasVirtuales.cloud:443' } }));
    expect(rewrittenTo(res)).toContain('/platform/register');
    expect(requestHeader(res, 'x-tenant-host')).toBe('aulasvirtuales.cloud');
    expect(requestHeader(res, 'x-tenant-kind')).toBe('platform');
    expect(res.headers.get('content-security-policy')).toContain("script-src 'self' 'nonce-");
  });

  it('rewrites tenant host to the /tenant segment', async () => {
    const res = await proxy(new NextRequest('https://inst.aulasvirtuales.cloud/login', { headers: { host: 'inst.aulasvirtuales.cloud' } }));
    expect(rewrittenTo(res)).toContain('/tenant/login');
  });

  it('redirects protected tenant routes without session to /login?next=', async () => {
    const res = await proxy(new NextRequest('https://inst.aulasvirtuales.cloud/admin/users', { headers: { host: 'inst.aulasvirtuales.cloud' } }));
    expect(redirectedTo(res)).toBe('https://inst.aulasvirtuales.cloud/login?next=%2Fadmin%2Fusers');
  });

  it('redirects expired access with refresh cookie to /bff/auth/refresh?next=', async () => {
    const req = new NextRequest('https://inst.aulasvirtuales.cloud/profile', {
      headers: { host: 'inst.aulasvirtuales.cloud', cookie: `av_at=${jwt(1)}; av_rt=r; av_kind=USER` },
    });
    expect(redirectedTo(await proxy(req))).toBe('https://inst.aulasvirtuales.cloud/bff/auth/refresh?next=%2Fprofile');
  });

  it('lets a valid session through', async () => {
    const future = Math.floor(Date.now() / 1000) + 600;
    const req = new NextRequest('https://inst.aulasvirtuales.cloud/profile', {
      headers: { host: 'inst.aulasvirtuales.cloud', cookie: `av_at=${jwt(future)}; av_kind=USER` },
    });
    expect(rewrittenTo(await proxy(req))).toContain('/tenant/profile');
  });

  it('requires PLATFORM kind for console', async () => {
    const future = Math.floor(Date.now() / 1000) + 600;
    const res = await proxy(new NextRequest('https://aulasvirtuales.cloud/console/tenants', {
      headers: { host: 'aulasvirtuales.cloud', cookie: `av_at=${jwt(future)}; av_kind=USER` },
    }));
    expect(redirectedTo(res)).toBe('https://aulasvirtuales.cloud/login?next=%2Fconsole%2Ftenants');
  });

  it('adds STORAGE_ORIGINS to img-src and connect-src, and nothing when unset', async () => {
    const req = () => new NextRequest('https://aulasvirtuales.cloud/register', { headers: { host: 'aulasvirtuales.cloud' } });
    try {
      process.env.STORAGE_ORIGINS = 'https://s3.example';
      const csp = (await proxy(req())).headers.get('content-security-policy') ?? '';
      expect(csp).toContain("img-src 'self' data: https://s3.example");
      expect(csp).toContain("connect-src 'self' https://s3.example");
      delete process.env.STORAGE_ORIGINS;
      const bare = (await proxy(req())).headers.get('content-security-policy') ?? '';
      expect(bare).toContain("img-src 'self' data:;");
    } finally {
      delete process.env.STORAGE_ORIGINS;
    }
  });

  it('does not expose internal segments: direct /tenant/x is re-prefixed and so unroutable', async () => {
    const res = await proxy(new NextRequest('https://aulasvirtuales.cloud/tenant/login', { headers: { host: 'aulasvirtuales.cloud' } }));
    expect(rewrittenTo(res)).toContain('/platform/tenant/login');
  });

  it('does not rewrite bff routes but still passes tenant headers', async () => {
    const res = await proxy(new NextRequest('https://inst.aulasvirtuales.cloud/bff/public/tenant', { headers: { host: 'inst.aulasvirtuales.cloud' } }));
    expect(rewrittenTo(res)).toBe('');
    expect(requestHeader(res, 'x-tenant-host')).toBe('inst.aulasvirtuales.cloud');
  });
});
