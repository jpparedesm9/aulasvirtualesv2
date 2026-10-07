// @vitest-environment node
import aulas from '@/lib/theme/fixtures/aulas.json';
import { themeTokensSchema } from '@/lib/theme/schema';
import { tenantRequest } from '@/lib/tenant/request';
import { getTenant, getTheme } from '@/lib/tenant/server';
import { GET } from './route';

vi.mock('@/lib/tenant/request', () => ({ tenantRequest: vi.fn() }));
vi.mock('@/lib/tenant/server', () => ({ getTenant: vi.fn(), getTheme: vi.fn() }));

const theme = (customCss = '') => ({ themeCode: 'aulas', tokens: themeTokensSchema.parse(aulas), logoUrl: null, faviconUrl: null, customCss, version: 7 });
const req = (headers: Record<string, string> = {}) => new Request('https://inst.aulasvirtuales.cloud/theme.css?v=7', { headers });

describe('GET /theme.css', () => {
  beforeEach(() => {
    vi.mocked(tenantRequest).mockResolvedValue({ host: 'inst.aulasvirtuales.cloud', kind: 'tenant', nonce: '' });
    vi.mocked(getTenant).mockResolvedValue({ name: 'Inst' } as never);
    vi.mocked(getTheme).mockResolvedValue(theme());
  });

  it('serves the tenant theme as cacheable text/css with an ETag from the version', async () => {
    const res = await GET(req());
    expect(res.status).toBe(200);
    expect(res.headers.get('content-type')).toBe('text/css; charset=utf-8');
    expect(res.headers.get('cache-control')).toBe('public, max-age=60, must-revalidate');
    expect(res.headers.get('etag')).toBe('"aulas-7"');
    expect(await res.text()).toContain('--accent:#5d54e8');
  });
  it('appends the custom CSS and cannot be broken out of with </style', async () => {
    vi.mocked(getTheme).mockResolvedValue(theme('a{}</style><script>1</script>'));
    const css = await (await GET(req())).text();
    expect(css).not.toContain('</');
    expect(css).toContain('<\\/style>');
  });
  it('answers 304 when the ETag matches', async () => {
    const res = await GET(req({ 'if-none-match': '"aulas-7"' }));
    expect(res.status).toBe(304);
    expect(res.headers.get('etag')).toBe('"aulas-7"');
  });
  it('platform host, unknown tenant and backend failure give an empty :root{} (defaults apply)', async () => {
    vi.mocked(tenantRequest).mockResolvedValueOnce({ host: 'aulasvirtuales.cloud', kind: 'platform', nonce: '' });
    expect(await (await GET(req())).text()).toBe(':root{}');
    vi.mocked(getTenant).mockResolvedValueOnce(null);
    expect(await (await GET(req())).text()).toBe(':root{}');
    vi.spyOn(console, 'error').mockImplementation(() => undefined);
    vi.mocked(getTheme).mockRejectedValueOnce(new Error('down'));
    const failed = await GET(req());
    expect(await failed.text()).toBe(':root{}');
    expect(failed.headers.get('cache-control')).toBe('no-store');
  });
});
