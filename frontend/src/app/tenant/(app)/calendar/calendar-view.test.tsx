import type { CalendarPage } from '@/lib/calendar/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { deadline, event } from '../courses/[id]/calendar/fixtures';
import { CalendarView } from './calendar-view';

vi.mock('next/navigation', () => ({ useRouter: () => ({ push: vi.fn(), replace: vi.fn(), refresh: vi.fn() }), usePathname: () => '/calendar', useSearchParams: () => new URLSearchParams(window.location.search) }));

let page: CalendarPage;
let urls: string[];

beforeEach(() => {
  vi.restoreAllMocks();
  window.history.replaceState(null, '', '/calendar');
  urls = [];
  page = {
    events: [event({ courseName: 'Eventos 1' }), event({ id: 'e3', title: 'Feriado', courseId: null, courseName: null, startsAt: '2026-11-04T15:00:00Z', endsAt: '2026-11-04T16:00:00Z' })],
    deadlines: [deadline()],
    meetingsEnabled: false,
  };
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
    const url = String(input); urls.push(url);
    if (url.includes('/tenant/calendar?')) return Response.json(page);
    return Response.json({ title: 'not found' }, { status: 404 });
  });
});

describe('CalendarView', () => {
  it('lists events of all my courses and of the institution with the course name on each card', async () => {
    render(<CalendarView canManage={false} timezone="America/Guayaquil" />);
    expect(await screen.findByText('Eventos 1')).toBeInTheDocument();
    expect(screen.getByText('Institución')).toBeInTheDocument();
    expect(screen.getByText('Práctica 3')).toBeInTheDocument();
    const range = urls.find((u) => u.includes('/tenant/calendar?'));
    expect(range).toBeDefined();
    expect(new URL(range as string, 'http://x').searchParams.has('courseId')).toBe(false);
  });

  it('offers Nuevo evento only with canManage', async () => {
    const { unmount } = render(<CalendarView canManage={false} timezone="UTC" />);
    await screen.findByText('Feriado');
    expect(screen.queryByRole('button', { name: 'Nuevo evento' })).toBeNull();
    unmount();
    render(<CalendarView canManage timezone="UTC" />);
    expect(await screen.findByRole('button', { name: 'Nuevo evento' })).toBeInTheDocument();
  });

  it('offers Suscribirse and loads the dialog only on click', async () => {
    render(<CalendarView canManage={false} timezone="UTC" />);
    await screen.findByText('Feriado');
    expect(urls.some((u) => u.includes('/calendar/feed'))).toBe(false);
    await userEvent.click(screen.getByRole('button', { name: 'Suscribirse' }));
    expect(await screen.findByRole('dialog', { name: 'Suscribirse al calendario' })).toBeInTheDocument();
    await waitFor(() => expect(urls.some((u) => u.includes('/calendar/feed'))).toBe(true));
  });

  it('has no axe violations', async () => {
    const { container } = render(<CalendarView canManage timezone="America/Guayaquil" />);
    await screen.findByText('Feriado');
    await expectNoA11yViolations(container);
  });
});
