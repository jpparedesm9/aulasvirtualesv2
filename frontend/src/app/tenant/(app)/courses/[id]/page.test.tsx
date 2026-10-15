// @vitest-environment node
import CoursePage from './page';

vi.mock('server-only', () => ({}));

const mocks = vi.hoisted(() => ({ requireSession: vi.fn(), getTimeZone: vi.fn() }));
vi.mock('next/navigation', () => ({
  notFound: () => { throw new Error('NEXT_NOT_FOUND'); },
  redirect: (u: string) => { throw new Error(`NEXT_REDIRECT:${u}`); },
}));
// La zona sale de la configuración de next-intl (src/i18n/request.ts), que ya la valida con isValidZone; aquí se simula su resultado.
vi.mock('next-intl/server', () => ({ getTimeZone: mocks.getTimeZone }));
vi.mock('@/lib/auth/server', () => ({
  requireSession: mocks.requireSession,
  hasCapability: (me: { capabilities: string[] }, c: string) => me.capabilities.includes(c),
  serverApiOrNull: async (path: string) => (path.endsWith('/forum/space') ? null : { id: 'c1', fullName: 'Curso 1' }),
  serverApi: async (path: string) => {
    if (path.endsWith('/access')) return { canUpdate: false };
    if (path === '/api/tenant/me/courses') return [{ course: { id: 'c1' }, roles: ['student'] }];
    return [];
  },
}));
vi.mock('./course-view', () => ({ CourseView: () => null }));

const page = () => CoursePage({ params: Promise.resolve({ id: 'c1' }), searchParams: Promise.resolve({}) });
const props = async () => ((await page()) as { props: Record<string, unknown> }).props;
const session = (timezone: string | null, capabilities: string[] = []) =>
  mocks.requireSession.mockResolvedValue({ me: { id: 'u1', timezone, capabilities }, access: 'tok' });

describe('/courses/[id]', () => {
  beforeEach(() => mocks.getTimeZone.mockReset());

  it('passes the zone resolved by next-intl, not the raw profile value', async () => {
    session('America/Guayaquil');
    mocks.getTimeZone.mockResolvedValue('America/Guayaquil');
    expect(await props()).toMatchObject({ timezone: 'America/Guayaquil' });
    expect(mocks.requireSession).toHaveBeenCalledWith('/courses/c1');
  });

  it('lets the calendar point to the profile only with users:manage (where the zone is edited)', async () => {
    mocks.getTimeZone.mockResolvedValue('UTC');
    session('UTC', ['users:manage']);
    expect(await props()).toMatchObject({ canEditProfile: true });
    session('UTC', []);
    expect(await props()).toMatchObject({ canEditProfile: false });
  });

  it.each([[''], ['Foo/Bar'], [null]])('renders with UTC when the profile zone is %j', async (zone) => {
    session(zone);
    mocks.getTimeZone.mockResolvedValue('UTC');
    expect(await props()).toMatchObject({ timezone: 'UTC' });
  });
});
