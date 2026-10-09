// @vitest-environment node
import { __resetEnvForTests } from '@/lib/env';
import { getMaintenance } from './maintenance';

vi.mock('server-only', () => ({}));
const intl = vi.hoisted(() => ({ locale: 'es' }));
vi.mock('next-intl/server', () => ({ getLocale: async () => intl.locale }));

const INACTIVE = { active: false, title: '', message: '', endsAt: null };
const ACTIVE = { active: true, title: 'Mantenimiento', message: 'Volvemos pronto', endsAt: '2026-10-10T12:00:00Z' };

beforeEach(() => { intl.locale = 'es'; process.env.API_BASE_URL = 'http://api.test'; __resetEnvForTests(); });
afterEach(() => { vi.restoreAllMocks(); });

describe('getMaintenance', () => {
  it('requests the public endpoint with host, the next-intl locale, 60 s revalidate and the per-host tag', async () => {
    intl.locale = 'en';
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json(ACTIVE));
    await expect(getMaintenance('inst.localhost')).resolves.toEqual(ACTIVE);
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

  it('takes only the host: every caller shares one cache entry per locale', () => {
    expect(getMaintenance.length).toBeLessThanOrEqual(1);
  });

  it('asks for the Spanish text of a Spanish user even if the browser prefers English (the locale is the app one, not the raw header)', async () => {
    intl.locale = 'es';
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json(ACTIVE));
    await getMaintenance('inst.localhost');
    expect(new Headers((spy.mock.calls[0]![1] as RequestInit).headers).get('Accept-Language')).toBe('es');
  });

  it('all callers of one flow (screen page, session guard, home, frame) send the identical request, so they read the same cache entry and cannot disagree (no / <-> /maintenance loop)', async () => {
    // Modelo de la caché de datos de Next: misma URL + cabeceras + etiquetas => misma entrada, que sobrevive 60 s aunque el backend cambie.
    let backendActive = true;
    const store = new Map<string, Response>();
    const spy = vi.spyOn(globalThis, 'fetch').mockImplementation(async (url, init) => {
      const i = init as RequestInit & { next?: { tags?: string[] } };
      const key = `${String(url)}|${new Headers(i.headers).get('Accept-Language')}|${(i.next?.tags ?? []).join(',')}`;
      if (!store.has(key)) store.set(key, Response.json(backendActive ? ACTIVE : INACTIVE));
      return store.get(key)!.clone();
    });
    const callers = ['maintenance page', 'authenticate', 'home page', 'tenant frame'];
    const first = await Promise.all(callers.map(() => getMaintenance('inst.localhost')));
    backendActive = false;                                  // el backend cambia (fin programado, retención de plataforma…) entre dos lecturas
    const second = await Promise.all(callers.map(() => getMaintenance('inst.localhost')));
    expect(new Set([...first, ...second].map((r) => r.active))).toEqual(new Set([true]));
    const keys = new Set(spy.mock.calls.map(([u, i]) => `${String(u)}|${new Headers((i as RequestInit).headers).get('Accept-Language')}|${JSON.stringify((i as { next?: unknown }).next)}`));
    expect(keys.size).toBe(1);
  });

  describe('recomputes active with the current clock from the raw window (the cached answer may be up to 60 s old)', () => {
    const START = '2026-10-10T10:00:00Z';
    const END = '2026-10-10T12:00:00Z';
    const scheduled = { active: false, title: 'Parada', message: 'Volvemos', endsAt: null, window: { hold: false, enabled: true, startsAt: START, endsAt: END } };
    // Caché de datos de Next modelada: la primera respuesta se sirve tal cual en cada llamada.
    const cachedOnce = (body: unknown) => {
      let first: Response | null = null;
      return vi.spyOn(globalThis, 'fetch').mockImplementation(async () => { first ??= Response.json(body); return first.clone(); });
    };
    beforeEach(() => { vi.useFakeTimers({ toFake: ['Date'] }); });
    afterEach(() => { vi.useRealTimers(); });

    it('flips to active exactly at startsAt without waiting for the cache', async () => {
      const spy = cachedOnce(scheduled);
      vi.setSystemTime(new Date(Date.parse(START) - 1));
      expect((await getMaintenance('inst.localhost')).active).toBe(false);
      vi.setSystemTime(new Date(START));
      const now = await getMaintenance('inst.localhost');
      expect(now.active).toBe(true);
      expect(now).toMatchObject({ title: 'Parada', message: 'Volvemos', endsAt: null });
      expect(spy).toHaveBeenCalledTimes(2);                    // la misma entrada cacheada; ninguna petición distinta
    });

    it('flips to inactive exactly at endsAt and drops the estimated end', async () => {
      cachedOnce({ ...scheduled, active: true, endsAt: END });
      vi.setSystemTime(new Date(Date.parse(END) - 1));
      expect(await getMaintenance('inst.localhost')).toMatchObject({ active: true, endsAt: END });
      vi.setSystemTime(new Date(END));
      expect(await getMaintenance('inst.localhost')).toMatchObject({ active: false, endsAt: null });
    });

    it('a platform hold is active whatever the clock', async () => {
      cachedOnce({ ...scheduled, active: true, window: { hold: true, enabled: false, startsAt: null, endsAt: null } });
      vi.setSystemTime(new Date('2030-01-01T00:00:00Z'));
      expect((await getMaintenance('inst.localhost')).active).toBe(true);
    });

    it('switched off stays inactive', async () => {
      cachedOnce({ ...scheduled, window: { hold: false, enabled: false, startsAt: null, endsAt: null } });
      vi.setSystemTime(new Date(START));
      expect((await getMaintenance('inst.localhost')).active).toBe(false);
    });

    it('without the window (older backend) trusts the cached active flag', async () => {
      cachedOnce(ACTIVE);
      vi.setSystemTime(new Date('2030-01-01T00:00:00Z'));
      expect((await getMaintenance('inst.localhost')).active).toBe(true);
    });
  });
});
