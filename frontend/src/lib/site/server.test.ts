// @vitest-environment node
import { __resetEnvForTests } from '@/lib/env';
import { createSiteContentSchema } from './schema';
import { getSiteHome } from './server';

vi.mock('server-only', () => ({}));
vi.mock('./schema', async (importOriginal) => {
  const actual = await importOriginal<typeof import('./schema')>();
  return { ...actual, createSiteContentSchema: vi.fn(actual.createSiteContentSchema) };
});

const hero = { schemaVersion: 1, blocks: [{ id: 'h1', type: 'hero', props: { title: { es: 'Hola' }, subtitle: { es: 'Mundo' } } }] };
const body = (content: unknown) => ({ content, version: 3, showToSignedIn: true, assets: {}, courses: [] });
const tenant = { defaultLocale: 'es', supportedLocales: ['es', 'en'] };
const mockBackend = (res: Response) => vi.spyOn(globalThis, 'fetch').mockResolvedValue(res);

beforeEach(() => { process.env.API_BASE_URL = 'http://api.test'; __resetEnvForTests(); });
afterEach(() => { vi.restoreAllMocks(); vi.mocked(createSiteContentSchema).mockClear(); });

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

  it('analiza el documento una sola vez cuando falla por algo que no depende del idioma', async () => {
    vi.spyOn(console, 'error').mockImplementation(() => undefined);
    const bad = { schemaVersion: 1, blocks: [{ id: 'x', type: 'hero', props: { title: { es: 'a' }, subtitle: { es: 'b' }, primaryButton: { label: { es: 'x' }, href: 'javascript:alert(1)' } } }] };
    mockBackend(Response.json(body(bad)));
    expect((await getSiteHome('inst.localhost', tenant)).content).toBeNull();
    expect(createSiteContentSchema).toHaveBeenCalledTimes(1);
  });

  it('sigue probando idiomas por defecto cuando el fallo es de idioma', async () => {
    mockBackend(Response.json(body({ schemaVersion: 1, blocks: [{ id: 'h1', type: 'hero', props: { title: { en: 'Hi' }, subtitle: { en: 'World' } } }] })));
    expect((await getSiteHome('inst.localhost', tenant)).content).not.toBeNull();
    expect(vi.mocked(createSiteContentSchema).mock.calls.length).toBeGreaterThan(1);
  });

  it('un documento con anidación extrema se trata como «sin portada» sin lanzar', async () => {
    const err = vi.spyOn(console, 'error').mockImplementation(() => undefined);
    let deep: Record<string, unknown> = { leaf: 1 };
    for (let i = 0; i < 50_000; i++) deep = { n: deep };
    vi.spyOn(globalThis, 'fetch').mockResolvedValue({ ok: true, status: 200, json: async () => body({ schemaVersion: 1, blocks: [], extra: deep }) } as Response);
    const home = await getSiteHome('inst.localhost', tenant);
    expect(home.content).toBeNull();
    expect(err).toHaveBeenCalled();
  });
});
