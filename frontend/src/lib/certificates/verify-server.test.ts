import { fetchVerification } from './verify-server';

vi.mock('server-only', () => ({}));
const mocks = vi.hoisted(() => ({ fetchBackend: vi.fn() }));
vi.mock('@/lib/tenant/server', () => ({ fetchBackend: mocks.fetchBackend }));

const body = { status: 'VALID', code: 'ABCD-1234-EF56' };
beforeEach(() => mocks.fetchBackend.mockReset());

describe('fetchVerification', () => {
  it('pide el código codificado en el host, sin caché', async () => {
    mocks.fetchBackend.mockResolvedValue(new Response(JSON.stringify(body), { status: 200 }));
    expect(await fetchVerification('inst.test', 'a b/c')).toEqual(body);
    expect(mocks.fetchBackend).toHaveBeenCalledWith('/api/public/certificates/a%20b%2Fc', { host: 'inst.test', cache: 'no-store' });
  });
  it('404 es null', async () => {
    mocks.fetchBackend.mockResolvedValue(new Response('{}', { status: 404 }));
    expect(await fetchVerification('inst.test', 'X')).toBeNull();
  });
  it('otro fallo lanza (no se confunde con «no existe»)', async () => {
    mocks.fetchBackend.mockResolvedValue(new Response('{}', { status: 500 }));
    await expect(fetchVerification('inst.test', 'X')).rejects.toThrow('500');
  });
});
