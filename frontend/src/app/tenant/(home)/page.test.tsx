import { isValidElement, type ReactElement, type ReactNode } from 'react';
import { renderWithProviders as render, screen } from '@/test/render';
import type { SiteHomeResponse } from '@/lib/site/types';
import HomePage from './page';

vi.mock('server-only', () => ({}));

const m = vi.hoisted(() => ({
  session: null as null | { access: string; kind: 'USER' | 'PLATFORM' },
  home: null as unknown,
  getSiteHome: vi.fn(),
  dataSaver: false,
  maintenance: { active: false, title: '', message: '', endsAt: null as string | null },
  maintenanceCalls: [] as unknown[][],
}));
vi.mock('next/navigation', () => ({ redirect: (url: string) => { throw new Error(`NEXT_REDIRECT:${url}`); } }));
vi.mock('@/lib/site/maintenance', () => ({ getMaintenance: (...a: unknown[]) => { m.maintenanceCalls.push(a); return Promise.resolve(m.maintenance); } }));

vi.mock('@/lib/auth/server', () => ({ getSession: async () => m.session }));
vi.mock('@/lib/tenant/request', () => ({ tenantRequest: async () => ({ host: 'inst.localhost', kind: 'tenant', nonce: 'n' }) }));
vi.mock('@/lib/tenant/server', () => ({
  getTenant: async () => ({ id: 't', slug: 'inst', name: 'Instituto Lumen', status: 'ACTIVE', defaultLocale: 'es', supportedLocales: ['es', 'en'], primaryHostname: 'inst.localhost', storage: { publicBaseUrl: '', uploadOrigin: '' } }),
  getTheme: async () => ({ logoUrl: null }),
}));
vi.mock('@/lib/data-saver/server', () => ({ getDataSaver: async () => ({ pref: 'auto', active: m.dataSaver, headerSaves: m.dataSaver }) }));
vi.mock('@/lib/site/server', () => ({ getSiteHome: (...a: unknown[]) => m.getSiteHome(...a) }));
vi.mock('next-intl/server', async () => {
  const es = (await import('../../../../messages/es.json')).default as Record<string, unknown>;
  const get = (ns: string) => ns.split('.').reduce<unknown>((o, k) => (o as Record<string, unknown>)[k], es) as Record<string, string>;
  return {
    getLocale: async () => 'es',
    getTranslations: async (ns: string) => (key: string) => get(ns)[key] ?? `${ns}.${key}`,
  };
});
vi.mock('./dashboard', () => ({ Dashboard: () => <div data-testid="dashboard"><h1>Hola, Ana</h1></div> }));

const response = (over: Partial<SiteHomeResponse> = {}): SiteHomeResponse => ({ content: null, version: 1, showToSignedIn: false, assets: {}, courses: [], ...over });
const published = { schemaVersion: 1, blocks: [{ id: 'r1', type: 'richText', props: { markdown: { es: 'Bienvenidos a la portada publicada' } } }] };

/** Expande los componentes de servidor asíncronos (RTL no los ejecuta); los síncronos se dejan para el render real. */
async function resolve(node: ReactNode): Promise<ReactNode> {
  if (Array.isArray(node)) return Promise.all(node.map(resolve));
  if (!isValidElement(node)) return node;
  const el = node as ReactElement<{ children?: ReactNode }>;
  if (typeof el.type === 'function' && el.type.constructor.name === 'AsyncFunction') {
    return resolve(await (el.type as (p: unknown) => Promise<ReactNode>)(el.props));
  }
  if (el.props.children === undefined) return el;
  return { ...el, props: { ...el.props, children: await resolve(el.props.children) } } as ReactElement;
}

async function renderPage() {
  return render((await resolve(await HomePage())) as ReactElement);
}

beforeEach(() => { m.maintenanceCalls = []; m.maintenance = { active: false, title: '', message: '', endsAt: null }; m.session = null; m.dataSaver = false; m.getSiteHome.mockReset(); m.getSiteHome.mockResolvedValue(response()); });

describe('/ for a visitor', () => {
  it('shows the default hero with the tenant name and a link to /login', async () => {
    await renderPage();
    expect(screen.getByRole('heading', { level: 1, name: 'Instituto Lumen' })).toBeInTheDocument();
    const links = screen.getAllByRole('link', { name: 'Ingresar' });
    expect(links.length).toBeGreaterThan(0);
    for (const l of links) expect(l).toHaveAttribute('href', '/login');
    expect(screen.queryByTestId('dashboard')).toBeNull();
  });

  it('has header and main landmarks and a skip link', async () => {
    await renderPage();
    expect(screen.getByRole('banner')).toBeInTheDocument();
    expect(screen.getByRole('main')).toHaveAttribute('id', 'main');
    expect(screen.getByRole('link', { name: 'Saltar al contenido' })).toHaveAttribute('href', '#main');
  });

  it('still renders the default hero and the Ingresar link when the site lookup fails', async () => {
    const err = vi.spyOn(console, 'error').mockImplementation(() => undefined);
    m.getSiteHome.mockRejectedValue(new Error('site home lookup failed: 503'));
    await renderPage();
    expect(screen.getByRole('heading', { level: 1, name: 'Instituto Lumen' })).toBeInTheDocument();
    expect(screen.getAllByRole('link', { name: 'Ingresar' }).length).toBeGreaterThan(0);
    expect(err).toHaveBeenCalled();
    err.mockRestore();
  });

  it('renders the published content', async () => {
    m.getSiteHome.mockResolvedValue(response({ content: published as SiteHomeResponse['content'] }));
    await renderPage();
    expect(screen.getByText('Bienvenidos a la portada publicada')).toBeInTheDocument();
    expect(screen.getByRole('heading', { level: 1, name: 'Instituto Lumen' })).toBeInTheDocument(); // h1 de respaldo (sr-only)
  });
});

describe('/ con ahorro de datos', () => {
  const withImage = { schemaVersion: 1, blocks: [{ id: 'i1', type: 'image', props: { image: { assetId: '11111111-1111-4111-8111-111111111111', alt: { es: 'Foto del campus' } } } }] };
  const home = () => response({ content: withImage as SiteHomeResponse['content'], assets: { '11111111-1111-4111-8111-111111111111': 'https://cdn.ejemplo.org/a.png' } });
  it('la portada no pinta la imagen y deja su texto alternativo', async () => {
    m.dataSaver = true;
    m.getSiteHome.mockResolvedValue(home());
    await renderPage();
    expect(screen.getByRole('main').querySelector('img')).toBeNull(); // el logo de la cabecera queda fuera
    expect(screen.getByText('Foto del campus')).toBeInTheDocument();
  });
  it('sin ahorro de datos la imagen se pinta', async () => {
    m.getSiteHome.mockResolvedValue(home());
    await renderPage();
    expect(screen.getByRole('main').querySelector('img')).toHaveAttribute('src', 'https://cdn.ejemplo.org/a.png');
  });
});

describe('/ during maintenance', () => {
  beforeEach(() => { m.maintenance = { active: true, title: 'T', message: 'M', endsAt: null }; });
  it('sends a visitor to /maintenance', async () => {
    await expect(HomePage()).rejects.toThrow('NEXT_REDIRECT:/maintenance');
  });
  it('asks with the host only, like every other caller', async () => {
    await expect(HomePage()).rejects.toThrow('NEXT_REDIRECT');
    expect(m.maintenanceCalls).toEqual([['inst.localhost']]);
  });
  it('sends a platform session on a tenant host to /maintenance too (it is a visitor here)', async () => {
    m.session = { access: 'tok', kind: 'PLATFORM' };
    await expect(HomePage()).rejects.toThrow('NEXT_REDIRECT:/maintenance');
  });
  it('leaves the signed-in dashboard to the frame (requireSession decides by capability)', async () => {
    m.session = { access: 'tok', kind: 'USER' };
    await expect(HomePage()).resolves.toBeTruthy();
  });
});

describe('/ for a platform session on a tenant host', () => {
  it('is treated as a visitor (public home)', async () => {
    m.session = { access: 'tok', kind: 'PLATFORM' };
    await renderPage();
    expect(screen.getByRole('banner')).toBeInTheDocument();
    expect(screen.queryByTestId('dashboard')).toBeNull();
  });
});

describe('/ for a signed-in user', () => {
  beforeEach(() => { m.session = { access: 'tok', kind: 'USER' }; });

  it('shows only the dashboard when showToSignedIn is false', async () => {
    m.getSiteHome.mockResolvedValue(response({ content: published as SiteHomeResponse['content'], showToSignedIn: false }));
    await renderPage();
    expect(screen.getByTestId('dashboard')).toBeInTheDocument();
    expect(screen.queryByText('Bienvenidos a la portada publicada')).toBeNull();
  });

  it('shows the home above the dashboard when showToSignedIn is true', async () => {
    m.getSiteHome.mockResolvedValue(response({ content: published as SiteHomeResponse['content'], showToSignedIn: true }));
    await renderPage();
    const text = screen.getByText('Bienvenidos a la portada publicada');
    const dash = screen.getByTestId('dashboard');
    expect(text.compareDocumentPosition(dash) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
    // dentro del marco ya hay <main>/h1 del panel: la portada no aporta banner propio
    expect(screen.queryByRole('banner')).toBeNull();
  });

  it('keeps exactly one h1 (the dashboard) when a published hero is shown above it', async () => {
    const hero = { schemaVersion: 1, blocks: [{ id: 'h1', type: 'hero', props: { title: { es: 'Portada' }, subtitle: { es: 'Sub' } } }] };
    m.getSiteHome.mockResolvedValue(response({ content: hero as SiteHomeResponse['content'], showToSignedIn: true }));
    await renderPage();
    expect(screen.getAllByRole('heading', { level: 1 })).toHaveLength(1);
    expect(screen.getByRole('heading', { level: 2, name: 'Portada' })).toBeInTheDocument();
  });

  it('does not add the default home above the dashboard when nothing is published', async () => {
    m.getSiteHome.mockResolvedValue(response({ content: null, showToSignedIn: true }));
    await renderPage();
    expect(screen.queryByRole('heading', { level: 1, name: 'Instituto Lumen' })).toBeNull();
    expect(screen.getByTestId('dashboard')).toBeInTheDocument();
  });

  it('still shows the dashboard if the site lookup fails', async () => {
    m.getSiteHome.mockRejectedValue(new Error('boom'));
    await renderPage();
    expect(screen.getByTestId('dashboard')).toBeInTheDocument();
  });
});
