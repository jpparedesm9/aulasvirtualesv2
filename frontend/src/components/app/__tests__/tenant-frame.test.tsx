import { isValidElement, type ReactElement } from 'react';
import type { MeResponse } from '@/lib/tenant/types';
import { MaintenanceBanner } from '@/components/site/maintenance-banner';
import { TenantFrame } from '../tenant-frame';

vi.mock('server-only', () => ({}));

const m = vi.hoisted(() => ({
  me: null as unknown,
  calls: [] as unknown[][],
  maintenance: { active: false, title: '', message: '', endsAt: null as string | null },
}));

vi.mock('next/headers', () => ({ headers: async () => ({ get: () => null }), cookies: async () => ({ get: () => undefined }) }));
vi.mock('next/navigation', () => ({ notFound: () => { throw new Error('NEXT_NOT_FOUND'); } }));
vi.mock('@/lib/auth/server', () => ({
  requireSession: async () => ({ me: m.me, access: 'tok' }),
  hasCapability: (me: MeResponse, c: string) => me.capabilities.includes(c) || me.capabilities.includes('platform:*'),
}));
vi.mock('@/lib/site/maintenance', () => ({ getMaintenance: (...a: unknown[]) => { m.calls.push(a); return Promise.resolve(m.maintenance); } }));
vi.mock('@/lib/tenant/request', () => ({ tenantRequest: async () => ({ host: 'inst.localhost', kind: 'tenant', nonce: 'n' }) }));
vi.mock('@/lib/tenant/server', () => ({
  getTenant: async () => ({ id: 't', slug: 'inst', name: 'Instituto Lumen', status: 'ACTIVE', defaultLocale: 'es', supportedLocales: ['es', 'en'], primaryHostname: 'inst.localhost', storage: { publicBaseUrl: '', uploadOrigin: '' } }),
  getTheme: async () => ({ logoUrl: null, tokens: { layout: { navStyle: 'sidebar' } } }),
}));

const me = (capabilities: string[]): MeResponse => ({ id: 'u1', kind: 'USER', email: 'a@b.c', displayName: 'Ana', locale: 'es', timezone: 'UTC', roles: [], capabilities, entitlement: null, nationalId: null });
const frame = async () => (await TenantFrame({ path: '/', children: <p>Contenido</p> })) as ReactElement<{ banner?: ReactElement; children: unknown }>;

beforeEach(() => { m.calls = []; m.me = me([]); m.maintenance = { active: false, title: '', message: '', endsAt: null }; });

describe('TenantFrame banner', () => {
  it('passes the maintenance banner to the shell for an administrator while the tenant is in maintenance', async () => {
    m.me = me(['tenant:maintenance:bypass']); m.maintenance = { ...m.maintenance, active: true };
    const el = await frame();
    expect(isValidElement(el.props.banner)).toBe(true);
    expect(el.props.banner!.type).toBe(MaintenanceBanner);
    expect(el.props.banner!.props).toMatchObject({ href: '/admin/maintenance' });
    expect(el.props.children).toBeTruthy();                                   // el shell sigue recibiendo la página
  });
  it('asks with the host only, like every other caller', async () => {
    await frame();
    expect(m.calls).toEqual([['inst.localhost']]);
  });
  it('shows no banner when the tenant is not in maintenance', async () => {
    m.me = me(['tenant:maintenance:bypass']);
    expect((await frame()).props.banner).toBeUndefined();
  });
  it('shows no banner to a user without the bypass capability', async () => {
    m.maintenance = { ...m.maintenance, active: true };
    expect((await frame()).props.banner).toBeUndefined();
  });
});
