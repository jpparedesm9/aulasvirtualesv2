// @vitest-environment node
import ProfilePage from './page';

vi.mock('server-only', () => ({}));

const mocks = vi.hoisted(() => ({ requireSession: vi.fn(), serverApi: vi.fn() }));
vi.mock('next/navigation', () => ({ notFound: () => { throw new Error('NEXT_NOT_FOUND'); } }));
vi.mock('next-intl/server', () => ({ getTranslations: async () => (key: string) => key, getLocale: async () => 'es' }));
vi.mock('@/lib/auth/server', () => ({
  requireSession: mocks.requireSession,
  serverApi: mocks.serverApi,
  hasCapability: (me: { capabilities: string[] }, c: string) => me.capabilities.includes(c),
}));
vi.mock('@/lib/tenant/request', () => ({ tenantRequest: async () => ({ host: 'inst.localhost' }) }));
vi.mock('@/lib/tenant/server', () => ({ getTenant: async () => ({ supportedLocales: ['es', 'en'] }) }));
vi.mock('./lazy-forms', () => ({ ProfileForm: () => null, PreferencesForm: () => null, ChangePasswordForm: () => null, BadgesSection: () => null, LinkedAccounts: () => null }));
import { LinkedAccounts } from './lazy-forms';

/** ¿Hay un elemento de este componente en el árbol? */
function has(node: unknown, type: unknown): boolean {
  if (Array.isArray(node)) return node.some((n) => has(n, type));
  if (!node || typeof node !== 'object') return false;
  const el = node as { type?: unknown; props?: { children?: unknown } };
  return el.type === type || has(el.props?.children, type);
}

type Node = { props?: Record<string, unknown> } | Node[] | null | undefined | string;
/** Recorre el árbol devuelto por el componente de servidor y junta las props de los elementos que cumplen `pick`. */
function collect(node: Node, pick: (p: Record<string, unknown>) => boolean, out: Record<string, unknown>[] = []): Record<string, unknown>[] {
  if (Array.isArray(node)) { node.forEach((n) => collect(n, pick, out)); return out; }
  if (!node || typeof node !== 'object' || !node.props) return out;
  if (pick(node.props)) out.push(node.props);
  collect(node.props.children as Node, pick, out);
  return out;
}
const zoneShown = async () => {
  const items = collect((await ProfilePage()) as Node, (p) => Array.isArray(p.items))[0]!.items as { label: string; value: string }[];
  return items.find((i) => i.label === 'timezone')!.value;
};
const session = (capabilities: string[]) => mocks.requireSession.mockResolvedValue({
  me: { id: 'u1', displayName: 'Ana', email: 'ana@x.test', locale: 'es', timezone: 'America/Guayaquil', capabilities }, access: 'tok',
});

describe('tenant /profile', () => {
  beforeEach(() => mocks.serverApi.mockReset());

  it('ofrece «Cuentas vinculadas» a todos, con o sin users:manage', async () => {
    session([]);
    expect(has(await ProfilePage(), LinkedAccounts)).toBe(true);
    session(['users:manage']);
    expect(has(await ProfilePage(), LinkedAccounts)).toBe(true);
  });

  it('ofrece el interruptor de ahorro de datos a todos', async () => {
    session([]);
    expect(collect((await ProfilePage()) as Node, (p) => p.title === 'dataSaver.label')).toHaveLength(1);
  });

  it('shows the zone of /me to a user without users:manage (no admin-only call)', async () => {
    session([]);
    expect(await zoneShown()).toBe('America/Guayaquil');
    expect(mocks.serverApi).not.toHaveBeenCalled();
  });

  it('lets a user without users:manage edit their own language and zone (not their name)', async () => {
    session([]);
    const el = (await ProfilePage()) as Node;
    expect(collect(el, (p) => 'locales' in p && !('userId' in p))[0]).toMatchObject({ locale: 'es', timezone: 'America/Guayaquil' });
    expect(collect(el, (p) => p.userId === 'u1')).toHaveLength(0);
  });

  it('a zone that was never set (UTC) shows as UTC but leaves the form field empty', async () => {
    mocks.requireSession.mockResolvedValue({ me: { id: 'u1', displayName: 'Ana', email: 'ana@x.test', locale: 'es', timezone: 'UTC', capabilities: [] }, access: 'tok' });
    expect(await zoneShown()).toBe('UTC');
    expect(collect((await ProfilePage()) as Node, (p) => 'locales' in p && !('userId' in p))[0]).toMatchObject({ timezone: '' });
  });

  it('muestra la cédula propia, de solo lectura, si /me la trae (spec frente C §9)', async () => {
    mocks.requireSession.mockResolvedValue({ me: { id: 'u1', displayName: 'Ana', email: 'ana@x.test', locale: 'es', timezone: 'UTC', capabilities: [], nationalId: '0102030405' }, access: 'tok' });
    const items = collect((await ProfilePage()) as Node, (p) => Array.isArray(p.items))[0]!.items as { label: string; value: string }[];
    expect(items).toContainEqual({ label: 'nationalId', value: '0102030405' });
  });

  it('sin cédula no pinta la línea', async () => {
    session([]);
    const items = collect((await ProfilePage()) as Node, (p) => Array.isArray(p.items))[0]!.items as { label: string }[];
    expect(items.map((i) => i.label)).not.toContain('nationalId');
  });

  it('shows the same zone, and preloads it in the form, for an administrator', async () => {
    session(['users:manage']);
    const el = (await ProfilePage()) as Node;
    expect(collect(el, (p) => Array.isArray(p.items))[0]!.items).toContainEqual({ label: 'timezone', value: 'America/Guayaquil' });
    expect(collect(el, (p) => p.userId === 'u1')[0]).toMatchObject({ timezone: 'America/Guayaquil' });
    expect(collect(el, (p) => 'locales' in p && !('userId' in p))).toHaveLength(0);
  });
});
