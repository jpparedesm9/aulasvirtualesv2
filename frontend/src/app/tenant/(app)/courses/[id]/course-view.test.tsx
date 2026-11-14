import type { CourseAccess, CourseDto, SelfOption } from '@/lib/api/types';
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
vi.mock('./calendar/lazy', () => ({ LazyCalendarTab: ({ courseId, canEdit, timezone }: { courseId: string; canEdit: boolean; timezone: string }) => <p>calendario:{courseId}:{String(canEdit)}:{timezone}</p> }));

const course: CourseDto = { id: 'c1', categoryId: null, shortName: 'MAT', fullName: 'Matemática', idNumber: null, summary: 'Álgebra y funciones.', visible: true, startAt: null, endAt: null, groupMode: 'NONE', periodId: null, readOnly: false };
const caps = (over: Partial<CourseAccess>): CourseAccess => ({ canUpdate: false, canDelete: false, canViewEnrolments: false, canManageEnrolments: false, canConfigureEnrolments: false, canManageGroups: false, canIssueCertificates: false, canGrade: false, canViewAllGrades: false, readOnly: false, canViewAsEditor: over.canUpdate ?? false, ...over });
const show = (c: CourseAccess, myRoles: string[], sp: SpaceInfo | null = space()) => render(<CourseView course={course} caps={c} categories={[]} selfOptions={[]} myRoles={myRoles} space={sp} timezone="America/Guayaquil" />);
const tab = (name: string) => screen.getByRole('tab', { name });
// Material sin secciones, progreso sin seguimiento, calendario vacío, y listas vacías para lo demás (métodos, automatrícula, participantes).
const api = async (input: RequestInfo | URL) => {
  const url = String(input);
  if (/\/courses\/c1$/.test(url)) return Response.json(course);
  if (url.includes('/material')) return Response.json({ courseId: 'c1', canEdit: false, sections: [] });
  if (url.endsWith('/progress')) return Response.json({ tracked: false, course: { done: 0, total: 0, percent: 0 }, sections: [], items: [] });
  if (url.includes('/calendar/upcoming') || url.includes('tenant/calendar?')) return Response.json({ events: [], deadlines: [], meetingsEnabled: false });
  return Response.json([]);
};

describe('CourseView tabs', () => {
  beforeEach(() => vi.spyOn(globalThis, 'fetch').mockImplementation(api));
  afterEach(() => { vi.restoreAllMocks(); q.search = ''; window.history.replaceState(null, '', '/'); });

  it('opens on Unidades for enrolled users, with Unidades first', async () => {
    show(caps({}), ['student']);
    expect(tab('Unidades')).toHaveAttribute('aria-selected', 'true');
    expect(screen.getAllByRole('tab').map((t) => t.textContent)).toEqual(['Unidades', 'Comunidad', 'Calendario', 'Acerca de']);
    expect(await screen.findByRole('heading', { level: 2, name: 'Mis unidades de estudio' })).toBeInTheDocument();
  });

  it('opens on Unidades for editors without enrolment', () => {
    show(caps({ canUpdate: true, canViewEnrolments: true }), []);
    expect(tab('Unidades')).toHaveAttribute('aria-selected', 'true');
    expect(screen.getAllByRole('tab').map((t) => t.textContent)).toEqual(['Unidades', 'Comunidad', 'Calendario', 'Participantes', 'Acerca de']);
  });

  it('opens on Comunidad without content but with a space', () => {
    show(caps({}), [], space());
    expect(screen.getAllByRole('tab').map((t) => t.textContent)).toEqual(['Comunidad', 'Acerca de']);
    expect(tab('Comunidad')).toHaveAttribute('aria-selected', 'true');
  });

  it('?tab=content still selects Unidades', () => {
    q.search = 'tab=content';
    show(caps({}), ['student']);
    expect(tab('Unidades')).toHaveAttribute('aria-selected', 'true');
  });

  it('?tab=community still mounts the wall with the space read on the server', () => {
    q.search = 'tab=community';
    show(caps({}), ['student']);
    expect(tab('Comunidad')).toHaveAttribute('aria-selected', 'true');
    expect(screen.getByText('muro:c1:w1')).toBeInTheDocument();
  });

  it('shows the Calendario tab to course members, between Comunidad and Participantes, and opens it from ?tab=calendar', () => {
    q.search = 'tab=calendar';
    show(caps({ canUpdate: true, canViewEnrolments: true }), [], space());
    expect(screen.getAllByRole('tab').map((t) => t.textContent)).toEqual(['Unidades', 'Comunidad', 'Calendario', 'Participantes', 'Acerca de']);
    expect(tab('Calendario')).toHaveAttribute('aria-selected', 'true');
    // La zona del usuario llega del servidor: el calendario la recibe desde el primer render.
    expect(screen.getByText('calendario:c1:true:America/Guayaquil')).toBeInTheDocument();
  });

  it('writes ?tab=calendar when chosen and mounts the calendar with the zone of the user', async () => {
    show(caps({}), ['student']);
    await userEvent.click(tab('Calendario'));
    expect(new URL(window.location.href).searchParams.get('tab')).toBe('calendar');
    expect(screen.getByText('calendario:c1:false:America/Guayaquil')).toBeInTheDocument();
  });

  it('outsiders have no Calendario tab', () => {
    q.search = 'tab=calendar';
    show(caps({}), [], null);
    expect(screen.queryByRole('tab', { name: 'Calendario' })).toBeNull();
    expect(tab('Acerca de')).toHaveAttribute('aria-selected', 'true');
  });

  it('has no Comunidad tab without a space and then opens on Unidades', () => {
    show(caps({}), ['student'], null);
    expect(screen.queryByRole('tab', { name: 'Comunidad' })).toBeNull();
    expect(tab('Unidades')).toHaveAttribute('aria-selected', 'true');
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
    await userEvent.click(tab('Unidades'));
    expect(new URL(window.location.href).searchParams.has('tab')).toBe(false);
    await userEvent.click(tab('Comunidad'));
    expect(new URL(window.location.href).searchParams.get('tab')).toBe('community');
    expect(window.history.length).toBe(before);
  });

  it('ignores a tab the user cannot see', () => {
    q.search = 'tab=settings';
    show(caps({}), ['student']);
    expect(screen.queryByRole('tab', { name: 'Ajustes' })).toBeNull();
    expect(tab('Unidades')).toHaveAttribute('aria-selected', 'true');
  });

  it('keeps the open topic (?tema=) when changing tab', async () => {
    window.history.replaceState(null, '', '/courses/c1?tema=t9');
    show(caps({}), ['student']);
    await userEvent.click(tab('Comunidad'));
    const url = new URL(window.location.href);
    expect(url.searchParams.get('tema')).toBe('t9');
    expect(url.searchParams.get('tab')).toBe('community');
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
    expect(within(menu).getAllByRole('menuitem').map((m) => m.textContent)).toEqual(['Métodos de matrícula', 'Paralelos', 'Calificaciones', 'Banco de preguntas', 'Certificados', 'Ajustes']);
    await userEvent.click(within(menu).getByRole('menuitem', { name: 'Ajustes' }));
    expect(await screen.findByRole('heading', { level: 2, name: 'Ajustes' })).toBeInTheDocument();
    expect(screen.getAllByRole('tab').every((t) => t.getAttribute('aria-selected') === 'false')).toBe(true);
    expect(new URL(window.location.href).searchParams.get('tab')).toBe('settings');
  });

  it('only shows the panels the capabilities allow (enrolment methods without course:update)', async () => {
    show(caps({ canViewEnrolments: true }), []);
    await userEvent.click(screen.getByRole('button', { name: 'Gestionar' }));
    expect((await screen.findAllByRole('menuitem')).map((m) => m.textContent)).toEqual(['Métodos de matrícula', 'Paralelos']);
  });

  it('el menú «Gestionar» enlaza a la pantalla de paralelos', async () => {
    show(caps({ canViewEnrolments: true }), []);
    await userEvent.click(screen.getByRole('button', { name: 'Gestionar' }));
    expect(await screen.findByRole('menuitem', { name: 'Paralelos' })).toHaveAttribute('href', '/courses/c1/groups');
  });

  it('«Gestionar» muestra Certificados con canIssueCertificates', async () => {
    show(caps({ canIssueCertificates: true }), []);
    await userEvent.click(screen.getByRole('button', { name: 'Gestionar' }));
    expect(await screen.findByRole('menuitem', { name: 'Certificados' })).toHaveAttribute('href', '/courses/c1/certificates');
  });

  it('«Gestionar» muestra Certificados a quien edita el curso y lo oculta si no puede nada', async () => {
    const { unmount } = show(caps({ canUpdate: true }), []);
    await userEvent.click(screen.getByRole('button', { name: 'Gestionar' }));
    expect(await screen.findByRole('menuitem', { name: 'Certificados' })).toBeInTheDocument();
    unmount();
    show(caps({ canViewEnrolments: true }), []);
    await userEvent.click(screen.getByRole('button', { name: 'Gestionar' }));
    await screen.findByRole('menuitem', { name: 'Paralelos' });
    expect(screen.queryByRole('menuitem', { name: 'Certificados' })).toBeNull();
  });

  it('«Calificaciones» va en «Gestionar» y en la cabecera para quien califica, ve todas las notas o edita el curso', async () => {
    for (const over of [{ canGrade: true }, { canViewAllGrades: true }, { canUpdate: true }]) {
      const { unmount } = show(caps(over), []);
      expect(screen.getByRole('link', { name: 'Calificaciones' })).toHaveAttribute('href', '/courses/c1/grades');
      await userEvent.click(screen.getByRole('button', { name: 'Gestionar' }));
      expect(await screen.findByRole('menuitem', { name: 'Calificaciones' })).toHaveAttribute('href', '/courses/c1/grades');
      unmount();
    }
  });

  it('«Banco de preguntas» va en «Gestionar» para quien edita el curso (también con el periodo cerrado), no para quien solo califica', async () => {
    for (const over of [{ canUpdate: true, canViewAsEditor: true }, { canViewAsEditor: true, readOnly: true }]) {
      const { unmount } = show(caps(over), []);
      await userEvent.click(screen.getByRole('button', { name: 'Gestionar' }));
      expect(await screen.findByRole('menuitem', { name: 'Banco de preguntas' })).toHaveAttribute('href', '/courses/c1/questions');
      unmount();
    }
    show(caps({ canGrade: true }), []);
    await userEvent.click(screen.getByRole('button', { name: 'Gestionar' }));
    await screen.findByRole('menuitem', { name: 'Calificaciones' });
    expect(screen.queryByRole('menuitem', { name: 'Banco de preguntas' })).toBeNull();
  });

  it('el estudiante no ve el enlace a «Calificaciones» sino a «Mis notas», en la misma ruta', () => {
    render(<CourseView course={course} caps={caps({})} categories={[]} selfOptions={[]} myRoles={['student']} isStudent space={space()} timezone="America/Guayaquil" />);
    expect(screen.queryByRole('link', { name: 'Calificaciones' })).toBeNull();
    expect(screen.getByRole('link', { name: 'Mis notas' })).toHaveAttribute('href', '/courses/c1/grades');
  });

  it('quien no es estudiante ni califica no ve ningún enlace a las notas', () => {
    show(caps({}), ['observer']);
    expect(screen.queryByRole('link', { name: 'Mis notas' })).toBeNull();
    expect(screen.queryByRole('link', { name: 'Calificaciones' })).toBeNull();
  });

  it('sin permiso para ver las matrículas no ofrece el enlace a los paralelos', () => {
    show(caps({ canUpdate: true }), []);
    expect(screen.queryByRole('menuitem', { name: 'Paralelos' })).toBeNull();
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
    await userEvent.click(tab('Unidades'));
    expect(screen.queryByRole('heading', { level: 2, name: 'Ajustes' })).toBeNull();
    expect(tab('Unidades')).toHaveAttribute('aria-selected', 'true');
  });

  it('has no axe violations with the rail and the menu', async () => {
    const { container } = show(caps({ canUpdate: true, canViewEnrolments: true }), []);
    await expectNoA11yViolations(container);
  });
});

describe('CourseView en un curso de solo lectura (periodo cerrado)', () => {
  const NOTICE = 'Periodo cerrado: este curso es de solo lectura';
  const closed: CourseDto = { ...course, periodId: 'p1', readOnly: true };
  // Lo que el servidor manda a un docente editor en un curso cerrado: todo lo de escribir rebajado; ver matrículas, intacto.
  const readOnlyCaps = caps({ canViewEnrolments: true, readOnly: true });
  // Lo mismo con el periodo abierto, para contrastar.
  const openCaps = caps({ canUpdate: true, canDelete: true, canViewEnrolments: true, canManageEnrolments: true, canConfigureEnrolments: true, canManageGroups: true });
  const selfOptions: SelfOption[] = [{ methodId: 'm1', name: '', requiresKey: false, open: true, full: false, enrolled: false, availableFrom: null, availableTo: null }];
  const showCourse = (c: CourseDto, a: CourseAccess, roles = ['editingteacher']) =>
    render(<CourseView course={c} caps={a} categories={[]} selfOptions={selfOptions} myRoles={roles} space={space()} timezone="America/Guayaquil" />);
  // Como `api`, con la ficha que toque y lo que el panel de participantes necesita para ofrecer sus acciones (sin paralelos, sin restricción).
  const serve = (c: CourseDto) => vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
    const url = String(input);
    if (/\/courses\/c1$/.test(url)) return Response.json(c);
    if (url.endsWith('/groups/access')) return Response.json({ canManage: true, restricted: false });
    if (url.includes('/participants')) return Response.json({ content: [], totalElements: 0, page: 0, size: 50 });
    return api(input);
  });
  afterEach(() => { vi.restoreAllMocks(); q.search = ''; window.history.replaceState(null, '', '/'); });

  it('pinta el aviso bajo la cabecera del curso', async () => {
    serve(closed);
    const { container } = showCourse(closed, readOnlyCaps);
    expect(screen.getByText(NOTICE)).toBeInTheDocument();
    await expectNoA11yViolations(container);
  });

  it('no pinta el aviso en un curso que se puede escribir', () => {
    serve(course);
    showCourse(course, openCaps);
    expect(screen.queryByText(NOTICE)).toBeNull();
  });

  it('«Gestionar» pierde «Métodos de matrícula» y «Ajustes» y conserva el enlace a los paralelos', async () => {
    serve(closed);
    showCourse(closed, readOnlyCaps);
    await userEvent.click(screen.getByRole('button', { name: 'Gestionar' }));
    expect((await screen.findAllByRole('menuitem')).map((m) => m.textContent)).toEqual(['Paralelos']);
  });

  it('no abre «Métodos de matrícula» desde la dirección', async () => {
    serve(closed);
    q.search = 'tab=methods';
    showCourse(closed, readOnlyCaps);
    expect(tab('Unidades')).toHaveAttribute('aria-selected', 'true');
    expect(screen.queryByRole('heading', { level: 2, name: 'Métodos de matrícula' })).toBeNull();
  });

  it('Unidades no ofrece «Editar contenido»', async () => {
    serve(closed);
    showCourse(closed, readOnlyCaps);
    expect(await screen.findByRole('heading', { level: 2, name: 'Mis unidades de estudio' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Editar contenido' })).toBeNull();
  });

  it('Participantes no ofrece «Matricular usuarios» (y sí con el periodo abierto)', async () => {
    serve(course);
    q.search = 'tab=participants';
    const { unmount } = showCourse(course, openCaps);
    expect(await screen.findByRole('button', { name: 'Matricular usuarios' })).toBeInTheDocument();
    unmount();
    serve(closed);
    showCourse(closed, readOnlyCaps);
    expect(await screen.findByText('Aún no hay participantes')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Matricular usuarios' })).toBeNull();
  });

  it('quien edita el curso sin estar matriculado lo sigue leyendo: «Unidades» (vista de editor, sin «Editar contenido») y «Calendario»', async () => {
    serve(closed);
    showCourse(closed, caps({ canViewEnrolments: true, readOnly: true, canViewAsEditor: true }), []);
    expect(screen.getAllByRole('tab').map((t) => t.textContent)).toEqual(['Unidades', 'Comunidad', 'Calendario', 'Participantes', 'Acerca de']);
    expect(tab('Unidades')).toHaveAttribute('aria-selected', 'true');
    expect(await screen.findByRole('heading', { level: 2, name: 'Mis unidades de estudio' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Editar contenido' })).toBeNull();
    // La rejilla pide la vista de editor (con borradores), no la de estudiante.
    const urls = vi.mocked(globalThis.fetch).mock.calls.map(([u]) => String(u));
    expect(urls.some((u) => /\/courses\/c1\/material$/.test(u))).toBe(true);
    await userEvent.click(tab('Calendario'));
    expect(screen.getByText('calendario:c1:false:America/Guayaquil')).toBeInTheDocument();
  });

  it('el calendario se monta sin edición («Nuevo evento» depende de ella)', () => {
    serve(closed);
    q.search = 'tab=calendar';
    showCourse(closed, readOnlyCaps);
    expect(screen.getByText('calendario:c1:false:America/Guayaquil')).toBeInTheDocument();
  });

  it('«Acerca de» no ofrece la auto-matrícula (y sí con el periodo abierto)', async () => {
    serve(course);
    q.search = 'tab=overview';
    const { unmount } = showCourse(course, caps({}), []);
    expect(screen.getByRole('button', { name: 'Matricularme' })).toBeInTheDocument();
    unmount();
    serve(closed);
    showCourse(closed, caps({ readOnly: true }), []);
    expect(screen.queryByRole('button', { name: 'Matricularme' })).toBeNull();
    expect(screen.queryByRole('heading', { name: 'Matricularme en este curso' })).toBeNull();
  });
});
