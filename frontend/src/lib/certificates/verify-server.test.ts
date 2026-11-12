import { __resetEnvForTests } from '@/lib/env';
import { fetchVerification, RATE_LIMITED } from './verify-server';

vi.mock('server-only', () => ({}));
const mocks = vi.hoisted(() => ({ fetchBackend: vi.fn(), headers: {} as Record<string, string> }));
vi.mock('@/lib/tenant/server', () => ({ fetchBackend: mocks.fetchBackend }));
vi.mock('next/headers', () => ({ headers: async () => new Headers(mocks.headers) }));

const body = { status: 'VALID', code: 'ABCD-1234-EF56' };
const sentHeaders = () => new Headers((mocks.fetchBackend.mock.calls[0]?.[1] as RequestInit | undefined)?.headers);
beforeEach(() => {
  mocks.fetchBackend.mockReset();
  mocks.headers = {};
  delete process.env.CLIENT_IP_HEADER;
  __resetEnvForTests();
});
afterAll(() => { delete process.env.CLIENT_IP_HEADER; __resetEnvForTests(); });

describe('fetchVerification', () => {
  it('pide el código codificado en el host, sin caché', async () => {
    mocks.fetchBackend.mockResolvedValue(new Response(JSON.stringify(body), { status: 200 }));
    expect(await fetchVerification('inst.test', 'a b/c')).toEqual(body);
    expect(mocks.fetchBackend).toHaveBeenCalledWith('/api/public/certificates/a%20b%2Fc', expect.objectContaining({ host: 'inst.test', cache: 'no-store' }));
  });
  it('reenvía la IP del visitante (la última de X-Forwarded-For, la que añade Caddy): el límite de 30/min es por visitante', async () => {
    mocks.headers = { 'x-forwarded-for': '198.51.100.7, 203.0.113.9' };
    mocks.fetchBackend.mockResolvedValue(new Response(JSON.stringify(body), { status: 200 }));
    await fetchVerification('inst.test', 'X');
    expect(sentHeaders().get('x-forwarded-for')).toBe('203.0.113.9');
  });
  it('con CLIENT_IP_HEADER=cf-connecting-ip toma esa cabecera', async () => {
    process.env.CLIENT_IP_HEADER = 'cf-connecting-ip';
    __resetEnvForTests();
    mocks.headers = { 'cf-connecting-ip': '203.0.113.20', 'x-forwarded-for': '10.0.0.1' };
    mocks.fetchBackend.mockResolvedValue(new Response(JSON.stringify(body), { status: 200 }));
    await fetchVerification('inst.test', 'X');
    expect(sentHeaders().get('x-forwarded-for')).toBe('203.0.113.20');
  });
  it('sin IP del visitante no inventa ninguna', async () => {
    mocks.fetchBackend.mockResolvedValue(new Response(JSON.stringify(body), { status: 200 }));
    await fetchVerification('inst.test', 'X');
    expect(sentHeaders().has('x-forwarded-for')).toBe(false);
  });
  it('404 es null', async () => {
    mocks.fetchBackend.mockResolvedValue(new Response('{}', { status: 404 }));
    expect(await fetchVerification('inst.test', 'X')).toBeNull();
  });
  it('429 es «demasiadas consultas», no un error', async () => {
    mocks.fetchBackend.mockResolvedValue(new Response('{}', { status: 429, headers: { 'retry-after': '60' } }));
    expect(await fetchVerification('inst.test', 'X')).toBe(RATE_LIMITED);
  });
  it('otro fallo lanza (no se confunde con «no existe»)', async () => {
    mocks.fetchBackend.mockResolvedValue(new Response('{}', { status: 500 }));
    await expect(fetchVerification('inst.test', 'X')).rejects.toThrow('500');
  });
});
