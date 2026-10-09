// @vitest-environment node
import { __resetEnvForTests } from '@/lib/env';
import { getMaintenance } from './maintenance';

vi.mock('server-only', () => ({}));

const INACTIVE = { active: false, title: '', message: '', endsAt: null };
const ACTIVE = { active: true, title: 'Mantenimiento', message: 'Volvemos pronto', endsAt: '2026-10-10T12:00:00Z' };

beforeEach(() => { process.env.API_BASE_URL = 'http://api.test'; __resetEnvForTests(); });
afterEach(() => { vi.restoreAllMocks(); });

describe('getMaintenance', () => {
  it('requests the public endpoint with host, language, 60 s revalidate and the per-host tag', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json(ACTIVE));
    await expect(getMaintenance('inst.localhost', 'en')).resolves.toEqual(ACTIVE);
    const [url, init] = spy.mock.calls[0]! as [string, RequestInit & { next?: unknown }];
    expect(url).toBe('http://api.test/api/public/site/maintenance');
    const h = new Headers(init.headers);
    expect(h.get('X-Forwarded-Host')).toBe('inst.localhost');
    expect(h.get('Accept-Language')).toBe('en');
    expect(init.next).toEqual({ revalidate: 60, tags: ['site:inst.localhost'] });
  });

  it('returns the inactive state as is', async () => {
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json(INACTIVE));
    await expect(getMaintenance('inst.localhost')).resolves.toEqual(INACTIVE);
  });

  it('fails open and logs once on a network failure', async () => {
    const err = vi.spyOn(console, 'error').mockImplementation(() => undefined);
    vi.spyOn(globalThis, 'fetch').mockRejectedValue(new Error('ECONNREFUSED'));
    await expect(getMaintenance('inst.localhost')).resolves.toEqual(INACTIVE);
    expect(err).toHaveBeenCalledTimes(1);
  });

  it('fails open on a non-OK answer', async () => {
    const err = vi.spyOn(console, 'error').mockImplementation(() => undefined);
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(new Response(null, { status: 500 }));
    await expect(getMaintenance('inst.localhost')).resolves.toEqual(INACTIVE);
    expect(err).toHaveBeenCalledTimes(1);
  });

  it('fails open on bad JSON or a body that does not match the contract', async () => {
    const err = vi.spyOn(console, 'error').mockImplementation(() => undefined);
    const fetchSpy = vi.spyOn(globalThis, 'fetch').mockResolvedValueOnce(new Response('<html>', { status: 200 }));
    await expect(getMaintenance('inst.localhost')).resolves.toEqual(INACTIVE);
    fetchSpy.mockResolvedValueOnce(Response.json({ active: 'yes' }));
    await expect(getMaintenance('inst.localhost')).resolves.toEqual(INACTIVE);
    expect(err).toHaveBeenCalledTimes(2);
  });
});
