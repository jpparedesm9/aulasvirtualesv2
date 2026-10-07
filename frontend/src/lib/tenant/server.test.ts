// @vitest-environment node
import aulas from '@/lib/theme/fixtures/aulas.json';
import { __resetEnvForTests } from '@/lib/env';
import { getTheme } from './server';

vi.mock('server-only', () => ({}));

const body = (tokens: unknown) => ({ themeCode: 'aurora', tokens, logoUrl: null, faviconUrl: null, customCss: '', version: 7 });
const mockBackend = (res: Response) => vi.spyOn(globalThis, 'fetch').mockResolvedValue(res);

beforeEach(() => { process.env.API_BASE_URL = 'http://api.test'; __resetEnvForTests(); });
afterEach(() => { vi.restoreAllMocks(); });

describe('getTheme', () => {
  it('returns the parsed tokens of a valid theme', async () => {
    mockBackend(Response.json(body(aulas)));
    const theme = await getTheme('inst.localhost');
    expect(theme.tokens).toEqual(aulas);
    expect(theme.version).toBe(7);
  });

  it('falls back to the aulas tokens (and logs) when the tokens fail the v2 schema, e.g. a pre-V7 tenant with v1 overrides', async () => {
    const err = vi.spyOn(console, 'error').mockImplementation(() => undefined);
    mockBackend(Response.json(body({ ...aulas, colors: { primary: '#123456' }, typography: { font: 'Inter' } })));
    const theme = await getTheme('legacy.localhost');
    expect(theme.tokens).toEqual(aulas);
    expect(theme.themeCode).toBe('aurora');
    expect(theme.version).toBe(7);
    expect(err).toHaveBeenCalledWith('[theme] invalid tokens for host', 'legacy.localhost', expect.any(Array));
    expect((err.mock.calls[0]![2] as unknown[]).length).toBeGreaterThan(0);
  });

  it('still throws when the backend fails (the root layout handles it)', async () => {
    mockBackend(new Response(null, { status: 503 }));
    await expect(getTheme('inst.localhost')).rejects.toThrow('theme lookup failed: 503');
  });
});
