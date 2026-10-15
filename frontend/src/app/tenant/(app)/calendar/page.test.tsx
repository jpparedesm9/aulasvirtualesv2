// @vitest-environment node
import CalendarPage from './page';

vi.mock('server-only', () => ({}));

const mocks = vi.hoisted(() => ({ requireSession: vi.fn() }));
vi.mock('@/lib/auth/server', () => ({ requireSession: mocks.requireSession, hasCapability: (me: { capabilities: string[] }, c: string) => me.capabilities.includes(c) }));
vi.mock('next-intl/server', () => ({ getTranslations: async () => (key: string) => key }));
vi.mock('./lazy', () => ({ LazyCalendarView: ({ canManage, timezone }: { canManage: boolean; timezone: string }) => <p>vista:{String(canManage)}:{timezone}</p> }));

type El = { props: { children: { props: Record<string, unknown> }[] } };
const children = (el: unknown) => (el as El).props.children;

describe('tenant /calendar', () => {
  it('requires a session and passes canManage and the user zone to the view', async () => {
    mocks.requireSession.mockResolvedValue({ me: { timezone: 'America/Guayaquil', capabilities: ['event:manage'] }, access: 'tok' });
    const [header, view] = children(await CalendarPage());
    expect(mocks.requireSession).toHaveBeenCalledWith('/calendar');
    expect(header!.props).toMatchObject({ title: 'title', description: 'pageDescription' });
    expect(view!.props).toEqual({ canManage: true, timezone: 'America/Guayaquil' });
  });

  it('a user without event:manage gets a read-only view', async () => {
    mocks.requireSession.mockResolvedValue({ me: { timezone: 'UTC', capabilities: ['course:browse'] }, access: 'tok' });
    const [, view] = children(await CalendarPage());
    expect(view!.props).toEqual({ canManage: false, timezone: 'UTC' });
  });
});
