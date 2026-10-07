// @vitest-environment node
import { __resetEnvForTests } from '@/lib/env';
import { POST } from './route';

beforeAll(() => { process.env.API_BASE_URL = 'http://api.test'; process.env.BFF_PROXY_TOKEN = 't0k'; process.env.COOKIE_SECURE = 'false'; __resetEnvForTests(); });

const req = (body: unknown, site = 'same-origin') =>
  new Request('https://inst.aulasvirtuales.cloud/bff/locale', { method: 'POST', headers: { 'sec-fetch-site': site, 'content-type': 'application/json' }, body: typeof body === 'string' ? body : JSON.stringify(body) });

describe('POST /bff/locale', () => {
  it('sets av_locale for a year and returns 204', async () => {
    const res = await POST(req({ locale: 'en' }));
    expect(res.status).toBe(204);
    expect(res.headers.getSetCookie()).toEqual(['av_locale=en; Path=/; Max-Age=31536000; SameSite=Lax']);
  });
  it('rejects unsupported locales and malformed bodies with 400', async () => {
    expect((await POST(req({ locale: 'fr' }))).status).toBe(400);
    expect((await POST(req('no-json'))).status).toBe(400);
  });
  it('rejects cross-site requests', async () => {
    expect((await POST(req({ locale: 'en' }, 'cross-site'))).status).toBe(403);
  });
});
