// @vitest-environment node
import request from './request';

const req = vi.hoisted(() => ({ headers: new Headers() }));
const getMe = vi.hoisted(() => vi.fn());

vi.mock('next/headers', () => ({
  cookies: async () => ({ get: () => undefined }),
  headers: async () => req.headers,
}));
vi.mock('next-intl/server', () => ({ getRequestConfig: (fn: unknown) => fn }));
vi.mock('@/lib/tenant/server', () => ({ getTenant: async () => null }));
vi.mock('@/lib/auth/server', () => ({ getMe }));

const load = () => (request as unknown as () => Promise<{ timeZone?: string; locale: string }>)();

describe('i18n request config', () => {
  beforeEach(() => {
    req.headers = new Headers();
    getMe.mockReset();
  });

  it('fija la zona horaria en UTC para que servidor y cliente formateen igual', async () => {
    const config = await load();
    expect(config.timeZone).toBe('UTC');
    expect(typeof config.locale).toBe('string');
    expect(getMe).not.toHaveBeenCalled();
  });

  describe('con petición de institución', () => {
    beforeEach(() => {
      req.headers = new Headers({ 'x-tenant-kind': 'tenant', 'x-tenant-host': 'demo.localhost' });
    });

    it('usa la zona del perfil del usuario', async () => {
      getMe.mockResolvedValue({ timezone: 'America/Guayaquil' });
      expect((await load()).timeZone).toBe('America/Guayaquil');
    });
    it('sin sesión cae en UTC', async () => {
      getMe.mockResolvedValue(null);
      expect((await load()).timeZone).toBe('UTC');
    });
    it('si /me falla cae en UTC sin lanzar', async () => {
      getMe.mockRejectedValue(new Error('me failed: 503'));
      expect((await load()).timeZone).toBe('UTC');
    });
    it('una zona que Intl no entiende cae en UTC', async () => {
      getMe.mockResolvedValue({ timezone: 'Marte/Olympus' });
      expect((await load()).timeZone).toBe('UTC');
    });
  });
});
