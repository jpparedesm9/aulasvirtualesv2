// @vitest-environment node
import request from './request';

vi.mock('next/headers', () => ({
  cookies: async () => ({ get: () => undefined }),
  headers: async () => new Headers(),
}));
vi.mock('next-intl/server', () => ({ getRequestConfig: (fn: unknown) => fn }));
vi.mock('@/lib/tenant/server', () => ({ getTenant: async () => null }));

describe('i18n request config', () => {
  it('fija la zona horaria en UTC para que servidor y cliente formateen igual', async () => {
    const config = await (request as unknown as () => Promise<{ timeZone?: string; locale: string }>)();
    expect(config.timeZone).toBe('UTC');
    expect(typeof config.locale).toBe('string');
  });
});
