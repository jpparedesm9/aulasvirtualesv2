// @vitest-environment node
import { __resetEnvForTests } from '@/lib/env';
import { getSiteHome } from './server';

vi.mock('server-only', () => ({}));

const hero = { schemaVersion: 1, blocks: [{ id: 'h1', type: 'hero', props: { title: { es: 'Hola' }, subtitle: { es: 'Mundo' } } }] };
const body = (content: unknown) => ({ content, version: 3, showToSignedIn: true, assets: {}, courses: [] });
const tenant = { defaultLocale: 'es', supportedLocales: ['es', 'en'] };
const mockBackend = (res: Response) => vi.spyOn(globalThis, 'fetch').mockResolvedValue(res);

beforeEach(() => { process.env.API_BASE_URL = 'http://api.test'; __resetEnvForTests(); });
afterEach(() => { vi.restoreAllMocks(); });

describe('getSiteHome', () => {
  it('requests the public endpoint with host header, 60 s revalidate and a per-host tag', async () => {
    const spy = mockBackend(Response.json(body(hero)));
    const home = await getSiteHome('inst.localhost', tenant);
    expect(home.content).toEqual(hero);
    expect(home.version).toBe(3);
    const [url, init] = spy.mock.calls[0]! as [string, RequestInit & { next?: unknown }];
    expect(url).toBe('http://api.test/api/public/site/home');
    expect(new Headers(init.headers).get('X-Forwarded-Host')).toBe('inst.localhost');
    expect(init.next).toEqual({ revalidate: 60, tags: ['site:inst.localhost'] });
  });

  it('keeps content null when nothing is published', async () => {
    mockBackend(Response.json(body(null)));
    expect((await getSiteHome('inst.localhost', tenant)).content).toBeNull();
  });

  it('treats a document that fails the schema as null (and logs) instead of throwing', async () => {
    const err = vi.spyOn(console, 'error').mockImplementation(() => undefined);
    mockBackend(Response.json(body({ schemaVersion: 1, blocks: [{ id: 'x', type: 'hero', props: { title: { es: 'a' }, subtitle: { es: 'b' }, primaryButton: { label: { es: 'x' }, href: 'javascript:alert(1)' } } }] })));
    const home = await getSiteHome('inst.localhost', tenant);
    expect(home.content).toBeNull();
    expect(home.showToSignedIn).toBe(true);
    expect(err).toHaveBeenCalled();
  });

  it('throws when the backend fails', async () => {
    mockBackend(new Response(null, { status: 503 }));
    await expect(getSiteHome('inst.localhost', tenant)).rejects.toThrow('site home lookup failed: 503');
  });

  it('keeps content published with en/es texts after the tenant dropped en', async () => {
    const c = { schemaVersion: 1, blocks: [{ id: 'h1', type: 'hero', props: { title: { es: 'Hola', en: 'Hi' }, subtitle: { es: 'Mundo', en: 'World' } } }] };
    mockBackend(Response.json(body(c)));
    expect((await getSiteHome('inst.localhost', { defaultLocale: 'es', supportedLocales: ['es'] })).content).toEqual(c);
  });

  it('keeps content published with only en texts while the tenant default is now es', async () => {
    const c = { schemaVersion: 1, blocks: [{ id: 'h1', type: 'hero', props: { title: { en: 'Hi' }, subtitle: { en: 'World' } } }] };
    mockBackend(Response.json(body(c)));
    expect((await getSiteHome('inst.localhost', tenant)).content).toEqual(c);
  });

  it('keeps content in a locale the tenant no longer supports and the app does not know', async () => {
    const c = { schemaVersion: 1, blocks: [{ id: 'h1', type: 'hero', props: { title: { pt: 'Oi' }, subtitle: { pt: 'Mundo' } } }] };
    mockBackend(Response.json(body(c)));
    expect((await getSiteHome('inst.localhost', tenant)).content).toEqual(c);
  });
});
