// @vitest-environment node
import CalendarPage from './page';

vi.mock('server-only', () => ({}));

const mocks = vi.hoisted(() => ({ requireSession: vi.fn(), getTimeZone: vi.fn() }));
vi.mock('@/lib/auth/server', () => ({ requireSession: mocks.requireSession, hasCapability: (me: { capabilities: string[] }, c: string) => me.capabilities.includes(c) }));
// La zona sale de la configuración de next-intl (src/i18n/request.ts), que ya la valida con isValidZone; aquí se simula su resultado.
vi.mock('next-intl/server', () => ({ getTranslations: async () => (key: string) => key, getTimeZone: mocks.getTimeZone }));
vi.mock('./lazy', () => ({ LazyCalendarView: () => null }));

type El = { props: { children: { props: Record<string, unknown> }[] } };
const children = (el: unknown) => (el as El).props.children;

describe('tenant /calendar', () => {
  it('requires a session and passes canManage, canEditProfile and the user zone to the view', async () => {
    mocks.requireSession.mockResolvedValue({ me: { timezone: 'America/Guayaquil', capabilities: ['event:manage', 'users:manage'] }, access: 'tok' });
    mocks.getTimeZone.mockResolvedValue('America/Guayaquil');
    const [header, view] = children(await CalendarPage());
    expect(mocks.requireSession).toHaveBeenCalledWith('/calendar');
    expect(header!.props).toMatchObject({ title: 'title', description: 'pageDescription' });
    expect(view!.props).toEqual({ canManage: true, canEditProfile: true, timezone: 'America/Guayaquil' });
  });

  it('a user without event:manage nor users:manage gets a read-only view without the profile hint', async () => {
    mocks.requireSession.mockResolvedValue({ me: { timezone: 'UTC', capabilities: ['course:browse'] }, access: 'tok' });
    mocks.getTimeZone.mockResolvedValue('UTC');
    const [, view] = children(await CalendarPage());
    expect(view!.props).toEqual({ canManage: false, canEditProfile: false, timezone: 'UTC' });
  });

  it.each([[''], ['Foo/Bar']])('renders with UTC when the profile zone is %j', async (zone) => {
    mocks.requireSession.mockResolvedValue({ me: { timezone: zone, capabilities: [] }, access: 'tok' });
    mocks.getTimeZone.mockResolvedValue('UTC');
    const [, view] = children(await CalendarPage());
    expect(view!.props).toMatchObject({ timezone: 'UTC' });
  });
});
