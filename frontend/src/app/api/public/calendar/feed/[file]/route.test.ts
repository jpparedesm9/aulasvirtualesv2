// @vitest-environment node
import { GET } from './route';

const TOKEN = 'A'.repeat(43);
const FILE = `${TOKEN}.ics`;
const ctx = (file: string) => ({ params: Promise.resolve({ file }) });
const req = (headers: Record<string, string> = {}) =>
  new Request(`https://inst.aulasvirtuales.cloud/api/public/calendar/feed/${FILE}`, {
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

describe('feed del calendario en el host de la institución', () => {
  it('reenvía al backend con el file codificado, el host original y el token de proxy', async () => {
    fetchSpy.mockResolvedValue(new Response('BEGIN:VCALENDAR', { status: 200 }));
    await GET(req(), ctx('a b%.ics'));
    const up = sent();
    expect(up.url).toBe('http://api.test/api/public/calendar/feed/a%20b%25.ics');
    expect(up.method).toBe('GET');
    expect(up.headers.get('x-forwarded-host')).toBe('inst.aulasvirtuales.cloud');
    expect(up.headers.get('x-proxy-token')).toBe('t0k');
    expect(up.headers.get('x-forwarded-for')).toBe('203.0.113.9');
  });

  it('no reenvía cookie ni authorization aunque la petición los traiga', async () => {
    fetchSpy.mockResolvedValue(new Response('x', { status: 200 }));
    await GET(req({ cookie: 'av_at=jwt; av_rt=r', authorization: 'Bearer jwt' }), ctx(FILE));
    const up = sent();
    expect(up.headers.get('cookie')).toBeNull();
    expect(up.headers.get('authorization')).toBeNull();
  });

  it('copia 200, text/calendar y private, max-age=900', async () => {
    fetchSpy.mockResolvedValue(new Response('BEGIN:VCALENDAR\r\nEND:VCALENDAR\r\n', {
      status: 200, headers: { 'content-type': 'text/calendar;charset=utf-8', 'cache-control': 'private, max-age=900' },
    }));
    const res = await GET(req(), ctx(FILE));
    expect(res.status).toBe(200);
    expect(res.headers.get('content-type')).toBe('text/calendar;charset=utf-8');
    expect(res.headers.get('cache-control')).toBe('private, max-age=900');
    expect(await res.text()).toBe('BEGIN:VCALENDAR\r\nEND:VCALENDAR\r\n');
  });

  it('copia un 404 del backend', async () => {
    fetchSpy.mockResolvedValue(new Response('{"status":404}', {
      status: 404, headers: { 'content-type': 'application/problem+json', 'cache-control': 'no-store' },
    }));
    const res = await GET(req(), ctx(FILE));
    expect(res.status).toBe(404);
    expect(res.headers.get('content-type')).toContain('problem+json');
    expect(res.headers.get('cache-control')).toBe('no-store');
  });

  it('no copia set-cookie ni otras cabeceras del backend', async () => {
    fetchSpy.mockResolvedValue(new Response('x', {
      status: 200, headers: { 'content-type': 'text/calendar', 'cache-control': 'private, max-age=900', 'set-cookie': 'sid=1; Path=/', etag: '"e"', 'x-internal': 'y' },
    }));
    const res = await GET(req(), ctx(FILE));
    expect(res.headers.get('set-cookie')).toBeNull();
    expect(res.headers.get('etag')).toBeNull();
    expect(res.headers.get('x-internal')).toBeNull();
  });

  it('responde 502 si el backend no responde, sin registrar la URL', async () => {
    fetchSpy.mockRejectedValue(new TypeError(`fetch failed http://api.test/api/public/calendar/feed/${FILE}`));
    const log = vi.spyOn(console, 'error').mockImplementation(() => {});
    const res = await GET(req(), ctx(FILE));
    expect(res.status).toBe(502);
    expect(log).not.toHaveBeenCalled();
  });
});
