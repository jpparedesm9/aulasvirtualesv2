// @vitest-environment node
import SitePage from './page';

vi.mock('server-only', () => ({}));

const mocks = vi.hoisted(() => ({
  requireCapability: vi.fn(), serverApi: vi.fn(), getTenant: vi.fn(), getTheme: vi.fn(), tenantRequest: vi.fn(),
}));
vi.mock('@/lib/auth/server', () => ({ requireCapability: mocks.requireCapability, serverApi: mocks.serverApi }));
vi.mock('@/lib/tenant/server', () => ({ getTenant: mocks.getTenant, getTheme: mocks.getTheme }));
vi.mock('@/lib/tenant/request', () => ({ tenantRequest: mocks.tenantRequest }));
vi.mock('next-intl/server', () => ({ getTranslations: async () => (key: string) => key }));
vi.mock('./lazy', () => ({ LazySiteEditor: () => null }));

const home = { draft: { schemaVersion: 1, blocks: [] }, draftVersion: 3, publishedVersion: 2, publishedAt: null, dirty: true, showToSignedIn: false, assets: { 'a-1': 'https://cdn.test/a.png' } };
const tenant = { name: 'Instituto Demo', defaultLocale: 'es', supportedLocales: ['es', 'en'] };

beforeEach(() => {
  mocks.tenantRequest.mockReset().mockResolvedValue({ host: 'inst.localhost' });
  mocks.serverApi.mockReset().mockResolvedValue(home);
  mocks.getTenant.mockReset().mockResolvedValue(tenant);
  mocks.getTheme.mockReset().mockResolvedValue({ themeCode: 'aurora', tokens: {} });
  mocks.requireCapability.mockReset().mockImplementation(async (_p: string, _c: string, load: (a: string) => Promise<unknown>) => ({ me: {}, access: 'tok', data: await load('tok') }));
});

describe('tenant /admin/site', () => {
  it('requires tenant:site:manage and loads the draft and the tenant in parallel', async () => {
    let releaseDraft: (v: unknown) => void = () => undefined;
    mocks.serverApi.mockReturnValue(new Promise((r) => { releaseDraft = r; }));
    const pending = SitePage();
    await vi.waitFor(() => expect(mocks.getTenant).toHaveBeenCalledWith('inst.localhost')); // el tenant y el tema se piden sin esperar al borrador
    expect(mocks.getTheme).toHaveBeenCalledWith('inst.localhost');
    expect(mocks.serverApi).toHaveBeenCalledWith('/api/tenant/site/home', 'tok');
    releaseDraft(home);
    const el = await pending;
    expect(mocks.requireCapability).toHaveBeenCalledWith('/admin/site', 'tenant:site:manage', expect.any(Function));
    const editor = JSON.stringify(el, (_k, v) => (typeof v === 'function' ? undefined : v));
    expect(editor).toContain('Instituto Demo');
  });

  const editorProps = (el: unknown) => {
    const children = (el as { props: { children: { props: Record<string, unknown> }[] } }).props.children;
    return children[children.length - 1]!.props;
  };

  it('passes the initial draft, default locale, locales, name and theme to the editor', async () => {
    expect(editorProps(await SitePage())).toMatchObject({ initial: home, defaultLocale: 'es', locales: ['es', 'en'], tenantName: 'Instituto Demo', themeCode: 'aurora' });
  });

  it('opens the editor without a theme code when the theme cannot be loaded', async () => {
    mocks.getTheme.mockRejectedValue(new Error('theme lookup failed: 500'));
    const props = editorProps(await SitePage());
    expect(props.themeCode).toBeUndefined();
    expect(props.tenantName).toBe('Instituto Demo');
  });

  it('gives a brand-new institution the complete sample home of its theme as the starting content', async () => {
    mocks.serverApi.mockResolvedValue({ ...home, publishedVersion: 0 });
    const props = editorProps(await SitePage());
    const blocks = (props.startContent as { blocks: { type: string }[] }).blocks;
    expect(blocks[0]!.type).toBe('hero');
    expect(blocks.map((b) => b.type)).toEqual(expect.arrayContaining(['stats', 'programs', 'testimonials', 'footer']));
  });

  it('gives no starting content once something was published', async () => {
    expect(editorProps(await SitePage()).startContent).toBeUndefined();
  });

  it('fails visibly when the tenant cannot be resolved', async () => {
    mocks.getTenant.mockResolvedValue(null);
    await expect(SitePage()).rejects.toThrow();
  });
});
