import type { MeResponse } from '@/lib/tenant/types';
import { renderWithProviders as render, screen } from '@/test/render';
import { expectNoA11yViolations } from '@/test/a11y';
import MaintenancePage, { generateMetadata } from './page';

vi.mock('server-only', () => ({}));

const m = vi.hoisted(() => ({
  session: null as null | { access: string; kind: 'USER' | 'PLATFORM' },
  me: null as unknown,
  maintenance: { active: true, title: 'Estamos actualizando', message: 'Volvemos **pronto**.', endsAt: null as string | null },
  getMaintenance: vi.fn(),
}));

vi.mock('next/navigation', () => ({ redirect: (url: string) => { throw new Error(`NEXT_REDIRECT:${url}`); }, notFound: () => { throw new Error('NEXT_NOT_FOUND'); } }));
vi.mock('next/headers', () => ({ headers: async () => ({ get: (n: string) => (n === 'accept-language' ? 'es-CO,es;q=0.9' : null) }) }));
vi.mock('@/lib/auth/server', () => ({
  getSession: async () => m.session,
  getMe: async () => m.me,
  hasCapability: (me: MeResponse, c: string) => me.capabilities.includes(c) || me.capabilities.includes('platform:*'),
}));
vi.mock('@/lib/site/maintenance', () => ({ getMaintenance: (...a: unknown[]) => m.getMaintenance(...a) }));
vi.mock('@/lib/tenant/request', () => ({ tenantRequest: async () => ({ host: 'inst.localhost', kind: 'tenant', nonce: 'n' }) }));
vi.mock('@/lib/tenant/server', () => ({
  getTenant: async () => ({ id: 't', slug: 'inst', name: 'Instituto Lumen', status: 'ACTIVE', defaultLocale: 'es', supportedLocales: ['es', 'en'], primaryHostname: 'inst.localhost', storage: { publicBaseUrl: '', uploadOrigin: '' } }),
  getTheme: async () => ({ logoUrl: null }),
}));
vi.mock('next-intl/server', async () => {
  const es = (await import('../../../../messages/es.json')).default as Record<string, unknown>;
  const get = (ns: string) => ns.split('.').reduce<unknown>((o, k) => (o as Record<string, unknown>)[k], es) as Record<string, string>;
  return { getLocale: async () => 'es', getTranslations: async (ns: string) => (key: string) => get(ns)[key] ?? `${ns}.${key}` };
});

const me = (capabilities: string[]): MeResponse => ({ id: 'u1', kind: 'USER', email: 'a@b.c', displayName: 'Ana', locale: 'es', timezone: 'UTC', roles: [], capabilities, entitlement: null, nationalId: null });
const run = async () => render(await MaintenancePage());

beforeEach(() => {
  m.session = null; m.me = null;
  m.maintenance = { active: true, title: 'Estamos actualizando', message: 'Volvemos **pronto**.', endsAt: null };
  m.getMaintenance.mockReset();
  m.getMaintenance.mockImplementation(async () => m.maintenance);
});

describe('/maintenance', () => {
  it('redirects to / when the tenant is not in maintenance', async () => {
    m.maintenance = { active: false, title: '', message: '', endsAt: null };
    await expect(MaintenancePage()).rejects.toThrow('NEXT_REDIRECT:/');
  });

  it('redirects a user with the bypass capability to /', async () => {
    m.session = { access: 'tok', kind: 'USER' }; m.me = me(['tenant:maintenance:bypass']);
    await expect(MaintenancePage()).rejects.toThrow('NEXT_REDIRECT:/');
  });

  it('decides from the same getMaintenance(host) call as the guards (identical arguments, no raw Accept-Language)', async () => {
    await run();
    expect(m.getMaintenance).toHaveBeenCalledTimes(1);
    expect(m.getMaintenance).toHaveBeenCalledWith('inst.localhost');
  });

  it('shows the screen with the message and a sign-out button to a signed-in student', async () => {
    m.session = { access: 'tok', kind: 'USER' }; m.me = me(['course:browse']);
    await run();
    expect(screen.getByRole('heading', { level: 1, name: 'Estamos actualizando' })).toBeInTheDocument();
    expect(screen.getByRole('status')).toHaveTextContent('Volvemos pronto.');
    expect(screen.getByRole('button', { name: 'Cerrar sesión' })).toBeInTheDocument();
  });

  it('shows the screen with a small Ingresar link to a visitor and no sign-out button', async () => {
    await run();
    expect(screen.getByRole('link', { name: 'Ingresar' })).toHaveAttribute('href', '/login');
    expect(screen.queryByRole('button', { name: 'Cerrar sesión' })).toBeNull();
    expect(screen.getByRole('banner')).toHaveTextContent('Instituto Lumen');
    expect(screen.getByRole('main')).toHaveAttribute('id', 'main');
  });

  it('treats a platform session on a tenant host as a visitor (no redirect loop with /)', async () => {
    m.session = { access: 'tok', kind: 'PLATFORM' };
    await run();
    expect(screen.getByRole('heading', { level: 1 })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Cerrar sesión' })).toBeNull();
  });

  it('still shows the screen if /me fails (maintenance must not turn into an error page)', async () => {
    m.session = { access: 'tok', kind: 'USER' };
    m.me = null;
    const err = vi.spyOn(console, 'error').mockImplementation(() => undefined);
    await run();
    expect(screen.getByRole('heading', { level: 1 })).toBeInTheDocument();
    err.mockRestore();
  });

  it('shows the estimate only when the backend sent endsAt', async () => {
    m.maintenance = { ...m.maintenance, endsAt: '2026-10-10T15:30:00Z' };
    await run();
    expect(screen.getByText(/Volvemos aproximadamente el/)).toBeInTheDocument();
  });

  it('has no axe violations', async () => {
    const { container } = await run();
    await expectNoA11yViolations(container);
  });

  it('is noindex', async () => {
    expect(await generateMetadata()).toMatchObject({ robots: { index: false, follow: false } });
  });
});
