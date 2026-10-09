// @vitest-environment node
import MaintenancePage from './page';

vi.mock('server-only', () => ({}));

const mocks = vi.hoisted(() => ({
  requireCapability: vi.fn(), serverApi: vi.fn(), getTenant: vi.fn(), tenantRequest: vi.fn(), caps: [] as string[],
}));
vi.mock('@/lib/auth/server', () => ({ requireCapability: mocks.requireCapability, serverApi: mocks.serverApi, hasCapability: (me: { capabilities: string[] }, c: string) => me.capabilities.includes(c) }));
vi.mock('@/lib/tenant/server', () => ({ getTenant: mocks.getTenant }));
vi.mock('@/lib/tenant/request', () => ({ tenantRequest: mocks.tenantRequest }));
vi.mock('next-intl/server', () => ({ getTranslations: async () => (key: string) => key }));
vi.mock('./maintenance-form', () => ({ MaintenanceForm: () => null }));

const view = { enabled: false, title: {}, message: {}, startsAt: null, endsAt: null, showEndsAt: false, platformHold: false, platformHoldMessage: null, active: false };
const tenant = { name: 'Instituto Demo', defaultLocale: 'es', supportedLocales: ['es', 'en'] };

beforeEach(() => {
  mocks.tenantRequest.mockReset().mockResolvedValue({ host: 'inst.localhost' });
  mocks.serverApi.mockReset().mockResolvedValue(view);
  mocks.getTenant.mockReset().mockResolvedValue(tenant);
  mocks.requireCapability.mockReset().mockImplementation(async (_p: string, _c: string, load: (a: string) => Promise<unknown>) => ({ me: { capabilities: mocks.caps }, access: 'tok', data: await load('tok') }));
});

describe('tenant /admin/maintenance', () => {
  it('requires tenant:maintenance:manage and loads the state and the tenant in parallel', async () => {
    let release: (v: unknown) => void = () => undefined;
    mocks.serverApi.mockReturnValue(new Promise((r) => { release = r; }));
    const pending = MaintenancePage();
    await vi.waitFor(() => expect(mocks.getTenant).toHaveBeenCalledWith('inst.localhost'));   // el tenant se pide sin esperar al estado
    expect(mocks.serverApi).toHaveBeenCalledWith('/api/tenant/site/maintenance', 'tok');
    release(view);
    await pending;
    expect(mocks.requireCapability).toHaveBeenCalledWith('/admin/maintenance', 'tenant:maintenance:manage', expect.any(Function));
  });

  it('passes the state, default locale and locales to the form', async () => {
    const el = await MaintenancePage();
    const children = (el as { props: { children: { props: Record<string, unknown> }[] } }).props.children;
    expect(children[children.length - 1]!.props).toMatchObject({ initial: view, defaultLocale: 'es', locales: ['es', 'en'] });
  });

  it.each([[['tenant:maintenance:manage'], false], [['tenant:maintenance:manage', 'tenant:maintenance:bypass'], true]])('passes canBypass from the capabilities (%j -> %s)', async (caps, expected) => {
    mocks.caps.splice(0, mocks.caps.length, ...caps);
    const el = await MaintenancePage();
    const children = (el as { props: { children: { props: Record<string, unknown> }[] } }).props.children;
    expect(children[children.length - 1]!.props).toMatchObject({ canBypass: expected });
  });

  it('fails visibly when the tenant cannot be resolved', async () => {
    mocks.getTenant.mockResolvedValue(null);
    await expect(MaintenancePage()).rejects.toThrow();
  });
});
