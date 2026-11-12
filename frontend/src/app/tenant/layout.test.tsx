import TenantLayout from './layout';

vi.mock('server-only', () => ({}));
vi.mock('next/navigation', async (orig) => ({ ...(await orig<typeof import('next/navigation')>()), notFound: () => { throw new Error('NEXT_NOT_FOUND'); } }));
const mocks = vi.hoisted(() => ({ getTenant: vi.fn(), pathname: '/' as string | null }));
vi.mock('@/lib/tenant/server', () => ({ getTenant: mocks.getTenant }));
vi.mock('@/lib/tenant/request', () => ({ tenantRequest: async () => ({ host: 'inst.localhost', kind: 'tenant', nonce: 'n' }) }));
vi.mock('next/headers', () => ({ headers: async () => new Headers(mocks.pathname == null ? {} : { 'x-pathname': mocks.pathname }) }));

const layout = () => TenantLayout({ children: <p>contenido</p> });

beforeEach(() => {
  mocks.getTenant.mockReset();
  mocks.pathname = '/';
});

describe('TenantLayout', () => {
  it('con institución activa pinta la página', async () => {
    mocks.getTenant.mockResolvedValue({ name: 'Instituto Demo' });
    expect(await layout()).toBeTruthy();
  });

  it('sin institución resoluble (desconocida o suspendida): 404', async () => {
    mocks.getTenant.mockResolvedValue(null);
    for (const p of ['/', '/login', '/verificarX', '/verificar-x', null]) {
      mocks.pathname = p;
      await expect(layout(), String(p)).rejects.toThrow('NEXT_NOT_FOUND');
    }
  });

  it.each(['/verificar', '/verificar/ABCD-1234-EF56', '/verificar/ABCD-1234-EF56?x=1'])(
    'la verificación pública (%s) no depende de la institución: funciona con ella suspendida (spec §10)', async (p) => {
      mocks.pathname = p;
      mocks.getTenant.mockResolvedValue(null);
      expect(await layout()).toBeTruthy();
      expect(mocks.getTenant).not.toHaveBeenCalled();
    });
});
