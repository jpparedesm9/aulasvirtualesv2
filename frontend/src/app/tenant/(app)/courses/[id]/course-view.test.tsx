import type { CourseAccess, CourseDto } from '@/lib/api/types';
import type { SpaceInfo } from '@/lib/community/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, within } from '@/test/render';
import { space } from './community/fixtures';
import { CourseView } from './course-view';

const q = vi.hoisted(() => ({ search: '' }));
vi.mock('next/navigation', () => ({ useRouter: () => ({ refresh: vi.fn(), push: vi.fn(), replace: vi.fn() }), useSearchParams: () => new URLSearchParams(q.search) }));
// El muro va en su propio chunk: aquí basta con saber que la pestaña lo monta con el espacio leído en el servidor.
vi.mock('./community/lazy', () => ({ LazyWall: ({ courseId, initialSpace }: { courseId: string; initialSpace?: SpaceInfo }) => <p>muro:{courseId}:{initialSpace?.spaceId ?? 'sin-espacio'}</p> }));
// El calendario también va en su propio chunk: basta con saber que la pestaña lo monta con el curso, quién edita y la zona del usuario.
vi.mock('./calendar/lazy', () => ({ LazyCalendarTab: ({ courseId, canEdit, canEditProfile, timezone }: { courseId: string; canEdit: boolean; canEditProfile: boolean; timezone: string }) => <p>calendario:{courseId}:{String(canEdit)}:{String(canEditProfile)}:{timezone}</p> }));

const course: CourseDto = { id: 'c1', categoryId: null, shortName: 'MAT', fullName: 'Matemática', idNumber: null, summary: 'Álgebra y funciones.', visible: true, startAt: null, endAt: null };
const caps = (over: Partial<CourseAccess>): CourseAccess => ({ canUpdate: false, canDelete: false, canViewEnrolments: false, canManageEnrolments: false, canConfigureEnrolments: false, ...over });
const show = (c: CourseAccess, myRoles: string[], sp: SpaceInfo | null = space(), canEditProfile = false) => render(<CourseView course={course} caps={c} categories={[]} selfOptions={[]} myRoles={myRoles} space={sp} timezone="America/Guayaquil" canEditProfile={canEditProfile} />);
const tab = (name: string) => screen.getByRole('tab', { name });
// Material sin secciones, progreso sin seguimiento, y listas vacías para lo demás (métodos, automatrícula, participantes).
const api = async (input: RequestInfo | URL) => {
  const url = String(input);
  if (/\/courses\/c1$/.test(url)) return Response.json(course);
  if (url.includes('/material')) return Response.json({ courseId: 'c1', canEdit: false, sections: [] });
  if (url.endsWith('/progress')) return Response.json({ tracked: false, course: { done: 0, total: 0, percent: 0 }, sections: [], items: [] });
  if (url.includes('/calendar/upcoming')) return Response.json({ events: [], deadlines: [] });
  return Response.json([]);
};

describe('CourseView tabs', () => {
  beforeEach(() => vi.spyOn(globalThis, 'fetch').mockImplementation(api));
  afterEach(() => { vi.restoreAllMocks(); q.search = ''; window.history.replaceState(null, '', '/'); });

  it('opens on Comunidad for enrolled users and mounts the wall with the space read on the server', () => {
    show(caps({}), ['student']);
    expect(tab('Comunidad')).toHaveAttribute('aria-selected', 'true');
    expect(screen.getByText('muro:c1:w1')).toBeInTheDocument();
    expect(screen.getAllByRole('tab').map((t) => t.textContent)).toEqual(['Comunidad', 'Aula', 'Calendario', 'Acerca de']);
  });

  it('opens on Comunidad for editors without enrolment', () => {
    show(caps({ canUpdate: true, canViewEnrolments: true }), []);
    expect(tab('Comunidad')).toHaveAttribute('aria-selected', 'true');
    expect(screen.getAllByRole('tab').map((t) => t.textContent)).toEqual(['Comunidad', 'Aula', 'Calendario', 'Participantes', 'Acerca de']);
  });

  it('shows the Calendario tab to course members, between Aula and Participantes, and opens it from ?tab=calendar', () => {
    q.search = 'tab=calendar';
    show(caps({ canUpdate: true, canViewEnrolments: true }), [], space(), true);
    expect(screen.getAllByRole('tab').map((t) => t.textContent)).toEqual(['Comunidad', 'Aula', 'Calendario', 'Participantes', 'Acerca de']);
    expect(tab('Calendario')).toHaveAttribute('aria-selected', 'true');
    // La zona del usuario llega del servidor: el calendario la recibe desde el primer render (y si puede cambiarla en el perfil).
    expect(screen.getByText('calendario:c1:true:true:America/Guayaquil')).toBeInTheDocument();
  });

  it('writes ?tab=calendar when chosen and mounts the calendar with the zone of the user', async () => {
    show(caps({}), ['student']);
    await userEvent.click(tab('Calendario'));
    expect(new URL(window.location.href).searchParams.get('tab')).toBe('calendar');
    expect(screen.getByText('calendario:c1:false:false:America/Guayaquil')).toBeInTheDocument();
  });

  it('outsiders have no Calendario tab', () => {
    q.search = 'tab=calendar';
    show(caps({}), [], null);
    expect(screen.queryByRole('tab', { name: 'Calendario' })).toBeNull();
    expect(tab('Acerca de')).toHaveAttribute('aria-selected', 'true');
  });

  it('has no Comunidad tab without a space and then opens on Aula', () => {
    show(caps({}), ['student'], null);
    expect(screen.queryByRole('tab', { name: 'Comunidad' })).toBeNull();
    expect(tab('Aula')).toHaveAttribute('aria-selected', 'true');
  });

  it('an outsider only sees Acerca de (with no community nor classroom)', () => {
    show(caps({}), [], null);
    expect(screen.getAllByRole('tab').map((t) => t.textContent)).toEqual(['Acerca de']);
    expect(tab('Acerca de')).toHaveAttribute('aria-selected', 'true');
    expect(screen.queryByRole('button', { name: 'Gestionar' })).toBeNull();
  });

  it('opens the tab named in the address and writes the chosen one back (without a new history entry)', async () => {
    q.search = 'tab=overview';
    const before = window.history.length;
    show(caps({}), ['student']);
    expect(tab('Acerca de')).toHaveAttribute('aria-selected', 'true');
    await userEvent.click(tab('Comunidad'));
    expect(new URL(window.location.href).searchParams.has('tab')).toBe(false);
    await userEvent.click(tab('Aula'));
    expect(new URL(window.location.href).searchParams.get('tab')).toBe('content');
    expect(window.history.length).toBe(before);
  });

  it('ignores a tab the user cannot see', () => {
    q.search = 'tab=settings';
    show(caps({}), ['student']);
    expect(screen.queryByRole('tab', { name: 'Ajustes' })).toBeNull();
    expect(tab('Comunidad')).toHaveAttribute('aria-selected', 'true');
  });

  it('keeps the open topic (?tema=) when changing tab', async () => {
    window.history.replaceState(null, '', '/courses/c1?tema=t9');
    show(caps({}), ['student']);
    await userEvent.click(tab('Aula'));
    const url = new URL(window.location.href);
    expect(url.searchParams.get('tema')).toBe('t9');
    expect(url.searchParams.get('tab')).toBe('content');
  });
});

describe('CourseView Gestionar menu', () => {
  beforeEach(() => vi.spyOn(globalThis, 'fetch').mockImplementation(api));
  afterEach(() => { vi.restoreAllMocks(); q.search = ''; window.history.replaceState(null, '', '/'); });

  it('students have no Gestionar menu', () => {
    show(caps({}), ['student']);
    expect(screen.queryByRole('button', { name: 'Gestionar' })).toBeNull();
  });

  it('offers enrolment methods and settings to the editor and opens the chosen panel, noting it in the address', async () => {
    show(caps({ canUpdate: true, canViewEnrolments: true, canConfigureEnrolments: true }), []);
    await userEvent.click(screen.getByRole('button', { name: 'Gestionar' }));
    const menu = await screen.findByRole('menu');
    expect(within(menu).getAllByRole('menuitem').map((m) => m.textContent)).toEqual(['Métodos de matrícula', 'Ajustes']);
    await userEvent.click(within(menu).getByRole('menuitem', { name: 'Ajustes' }));
    expect(await screen.findByRole('heading', { level: 2, name: 'Ajustes' })).toBeInTheDocument();
    expect(screen.getAllByRole('tab').every((t) => t.getAttribute('aria-selected') === 'false')).toBe(true);
    expect(new URL(window.location.href).searchParams.get('tab')).toBe('settings');
  });

  it('only shows the panels the capabilities allow (enrolment methods without course:update)', async () => {
    show(caps({ canViewEnrolments: true }), []);
    await userEvent.click(screen.getByRole('button', { name: 'Gestionar' }));
    expect((await screen.findAllByRole('menuitem')).map((m) => m.textContent)).toEqual(['Métodos de matrícula']);
  });

  it('opens a management panel named in the address', async () => {
    q.search = 'tab=methods';
    show(caps({ canViewEnrolments: true }), []);
    expect(await screen.findByRole('heading', { level: 2, name: 'Métodos de matrícula' })).toBeInTheDocument();
    expect(tab('Comunidad')).toHaveAttribute('aria-selected', 'false');
  });

  it('going back to a tab closes the management panel', async () => {
    q.search = 'tab=settings';
    show(caps({ canUpdate: true }), []);
    await userEvent.click(tab('Aula'));
    expect(screen.queryByRole('heading', { level: 2, name: 'Ajustes' })).toBeNull();
    expect(tab('Aula')).toHaveAttribute('aria-selected', 'true');
  });

  it('has no axe violations with the rail and the menu', async () => {
    const { container } = show(caps({ canUpdate: true, canViewEnrolments: true }), []);
    await expectNoA11yViolations(container);
  });
});
