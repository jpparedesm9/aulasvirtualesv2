// @vitest-environment node
import DesignPage from './page';

vi.mock('server-only', () => ({}));

const guard = vi.hoisted(() => ({ requireCapability: vi.fn(), tenantRequest: vi.fn() }));
vi.mock('@/lib/auth/server', () => ({ requireCapability: guard.requireCapability }));
vi.mock('@/lib/tenant/request', () => ({ tenantRequest: guard.tenantRequest }));
vi.mock('@/design/lazy-gallery', () => ({ LazyGallery: () => null }));

beforeEach(() => {
  guard.requireCapability.mockReset().mockResolvedValue({ me: {}, access: 'a' });
  guard.tenantRequest.mockReset().mockResolvedValue({ host: 'inst.localhost', kind: 'tenant', nonce: 'n1' });
});

describe('tenant /design', () => {
  it('requires tenant:theme:manage and renders the gallery for an admin', async () => {
    const el = await DesignPage({ searchParams: Promise.resolve({}) });
    expect(guard.requireCapability).toHaveBeenCalledWith('/design', 'tenant:theme:manage');
    expect(el.props).toMatchObject({ preview: false, nonce: 'n1' });
  });

  it('keeps ?preview=1 working for the editor iframe (same capability, next keeps the query)', async () => {
    const el = await DesignPage({ searchParams: Promise.resolve({ preview: '1' }) });
    expect(guard.requireCapability).toHaveBeenCalledWith('/design?preview=1', 'tenant:theme:manage');
    expect(el.props).toMatchObject({ preview: true });
  });

  it('does not render (nor read the tenant) when the guard redirects a user without the capability', async () => {
    guard.requireCapability.mockRejectedValue(new Error('NEXT_REDIRECT:/forbidden'));
    await expect(DesignPage({ searchParams: Promise.resolve({}) })).rejects.toThrow('NEXT_REDIRECT:/forbidden');
    expect(guard.tenantRequest).not.toHaveBeenCalled();
  });
});
