// @vitest-environment node
import { GET } from './route';

const CODE = 'ABCD-1234-EF56';
const ctx = (code: string) => ({ params: Promise.resolve({ code }) });
const req = (headers: Record<string, string> = {}) =>
  new Request(`https://inst.aulasvirtuales.cloud/api/public/certificates/${CODE}/pdf`, {
    headers: { host: 'inst.aulasvirtuales.cloud', 'x-tenant-host': 'inst.aulasvirtuales.cloud', 'x-forwarded-for': '203.0.113.9', ...headers },
  });

let fetchSpy: ReturnType<typeof vi.spyOn>;
beforeEach(() => {
  process.env.API_BASE_URL = 'http://api.test';
  process.env.BFF_PROXY_TOKEN = 't0k';
  fetchSpy = vi.spyOn(globalThis, 'fetch');
});
afterEach(() => { vi.restoreAllMocks(); });
const sent = (): Request => fetchSpy.mock.calls[0][0] as Request;

describe('PDF público de un certificado', () => {
  it('reenvía al backend con el código codificado, el host original y el token de proxy', async () => {
    fetchSpy.mockResolvedValue(new Response('%PDF', { status: 200 }));
    await GET(req(), ctx(' abcd1234ef56 '));
    const up = sent();
    expect(up.url).toBe('http://api.test/api/public/certificates/ABCD-1234-EF56/pdf');
    expect(up.method).toBe('GET');
    expect(up.headers.get('x-forwarded-host')).toBe('inst.aulasvirtuales.cloud');
    expect(up.headers.get('x-proxy-token')).toBe('t0k');
    expect(up.headers.get('x-forwarded-for')).toBe('203.0.113.9');
  });
  it.each(['..', '%2E%2E', '.', 'a b%', 'ABCD-1234', ''])('un código imposible (%s) es 404 local, sin llamar al backend', async (bad) => {
    const res = await GET(req(), ctx(bad));
    expect(res.status).toBe(404);
    expect(fetchSpy).not.toHaveBeenCalled();
  });
  it('copia retry-after de un 429', async () => {
    fetchSpy.mockResolvedValue(new Response('{}', { status: 429, headers: { 'retry-after': '30', 'content-type': 'application/problem+json' } }));
    const res = await GET(req(), ctx(CODE));
    expect(res.status).toBe(429);
    expect(res.headers.get('retry-after')).toBe('30');
  });
  it('no reenvía cookie ni authorization', async () => {
    fetchSpy.mockResolvedValue(new Response('x', { status: 200 }));
    await GET(req({ cookie: 'av_at=jwt', authorization: 'Bearer jwt' }), ctx(CODE));
    expect(sent().headers.get('cookie')).toBeNull();
    expect(sent().headers.get('authorization')).toBeNull();
  });
  it('copia estado, tipo, disposición y no-store; nada más', async () => {
    fetchSpy.mockResolvedValue(new Response('%PDF-1.7', { status: 200, headers: {
      'content-type': 'application/pdf', 'content-disposition': 'inline; filename="certificado-X.pdf"', 'cache-control': 'no-store', 'set-cookie': 'sid=1', 'x-internal': 'y' } }));
    const res = await GET(req(), ctx(CODE));
    expect(res.status).toBe(200);
    expect(res.headers.get('content-type')).toBe('application/pdf');
    expect(res.headers.get('content-disposition')).toBe('inline; filename="certificado-X.pdf"');
    expect(res.headers.get('cache-control')).toBe('no-store');
    expect(res.headers.get('set-cookie')).toBeNull();
    expect(res.headers.get('x-internal')).toBeNull();
    expect(await res.text()).toBe('%PDF-1.7');
  });
  it('copia un 404 del backend', async () => {
    fetchSpy.mockResolvedValue(new Response('{"status":404}', { status: 404, headers: { 'content-type': 'application/problem+json', 'cache-control': 'no-store' } }));
    const res = await GET(req(), ctx(CODE));
    expect(res.status).toBe(404);
    expect(res.headers.get('content-type')).toContain('problem+json');
  });
  it('responde 502 si el backend no responde, sin registrar la URL', async () => {
    fetchSpy.mockRejectedValue(new TypeError('fetch failed'));
    const log = vi.spyOn(console, 'error').mockImplementation(() => {});
    expect((await GET(req(), ctx(CODE))).status).toBe(502);
    expect(log).not.toHaveBeenCalled();
  });
});
