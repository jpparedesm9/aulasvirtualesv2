// @vitest-environment node
import SitePage from './page';

vi.mock('server-only', () => ({}));

const mocks = vi.hoisted(() => ({
  requireCapability: vi.fn(), serverApi: vi.fn(), getTenant: vi.fn(), tenantRequest: vi.fn(),
}));
vi.mock('@/lib/auth/server', () => ({ requireCapability: mocks.requireCapability, serverApi: mocks.serverApi }));
vi.mock('@/lib/tenant/server', () => ({ getTenant: mocks.getTenant }));
vi.mock('@/lib/tenant/request', () => ({ tenantRequest: mocks.tenantRequest }));
vi.mock('next-intl/server', () => ({ getTranslations: async () => (key: string) => key }));
vi.mock('./lazy', () => ({ LazySiteEditor: () => null }));

const home = { draft: { schemaVersion: 1, blocks: [] }, draftVersion: 3, publishedVersion: 2, publishedAt: null, dirty: true, showToSignedIn: false, assets: { 'a-1': 'https://cdn.test/a.png' } };
const tenant = { name: 'Instituto Demo', defaultLocale: 'es', supportedLocales: ['es', 'en'] };

beforeEach(() => {
  mocks.tenantRequest.mockReset().mockResolvedValue({ host: 'inst.localhost' });
  mocks.serverApi.mockReset().mockResolvedValue(home);
  mocks.getTenant.mockReset().mockResolvedValue(tenant);
  mocks.requireCapability.mockReset().mockImplementation(async (_p: string, _c: string, load: (a: string) => Promise<unknown>) => ({ me: {}, access: 'tok', data: await load('tok') }));
});

describe('tenant /admin/site', () => {
  it('requires tenant:site:manage and loads the draft and the tenant in parallel', async () => {
    let releaseDraft: (v: unknown) => void = () => undefined;
    mocks.serverApi.mockReturnValue(new Promise((r) => { releaseDraft = r; }));
    const pending = SitePage();
    await vi.waitFor(() => expect(mocks.getTenant).toHaveBeenCalledWith('inst.localhost')); // el tenant se pide sin esperar al borrador
    expect(mocks.serverApi).toHaveBeenCalledWith('/api/tenant/site/home', 'tok');
    releaseDraft(home);
    const el = await pending;
    expect(mocks.requireCapability).toHaveBeenCalledWith('/admin/site', 'tenant:site:manage', expect.any(Function));
    const editor = JSON.stringify(el, (_k, v) => (typeof v === 'function' ? undefined : v));
    expect(editor).toContain('Instituto Demo');
  });

  it('passes the initial draft, default locale, locales and name to the editor', async () => {
    const el = await SitePage();
    const children = (el as { props: { children: { props: Record<string, unknown> }[] } }).props.children;
    const editor = children[children.length - 1]!;
    expect(editor.props).toMatchObject({ initial: home, defaultLocale: 'es', locales: ['es', 'en'], tenantName: 'Instituto Demo' });
  });

  it('fails visibly when the tenant cannot be resolved', async () => {
    mocks.getTenant.mockResolvedValue(null);
    await expect(SitePage()).rejects.toThrow();
  });
});
