import type { CourseDto, ParticipantDto } from '@/lib/api/types';
import type { GroupAccess, GroupDto, GroupMemberDto, MemberResult } from '@/lib/groups/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { expectStackedLabels } from '@/test/stacked-table';
import { renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { GroupsView } from './groups-view';

const course = (over: Partial<CourseDto> = {}): CourseDto => ({ id: 'c1', categoryId: null, shortName: 'MAT', fullName: 'Matemática', idNumber: null, summary: '', visible: true, startAt: null, endAt: null, groupMode: 'NONE', ...over });
const user = (id: string, displayName: string) => ({ id, displayName, username: id, email: `${id}@x.test` });
const groups: GroupDto[] = [
  { id: 'g1', name: 'Paralelo A', idNumber: 'A-01', description: '', students: 2, teachers: 1 },
  { id: 'g2', name: 'Paralelo B', idNumber: null, description: '', students: 0, teachers: 0 },
];
const members: GroupMemberDto[] = [
  { user: user('t1', 'Ana Docente'), teaching: true, source: 'MANUAL' },
  { user: user('s1', 'Beto Estudiante'), teaching: false, source: 'ENROL' },
  { user: user('s2', 'Carla Estudiante'), teaching: false, source: 'MANUAL' },
];
const participant = (u: ReturnType<typeof user>, roleCode: string): ParticipantDto => ({
  enrollmentId: `e-${u.id}`, user: u, roleCode, status: 'ACTIVE', effective: true, startsAt: null, endsAt: null, methodId: 'm1', methodType: 'MANUAL', methodName: null, createdAt: '2026-01-01T00:00:00Z', groups: [],
});
const roles = [{ code: 'teacher', name: 'Profesor', archetype: 'EDITING_TEACHER' }, { code: 'student', name: 'Estudiante', archetype: 'STUDENT' }];

interface Setup { access?: GroupAccess; list?: GroupDto[]; post?: () => Response; added?: MemberResult[]; withoutGroup?: ParticipantDto[]; found?: ParticipantDto[] }
const calls: string[] = [];
let currentCourse = course();
function mockApi({ access = { canManage: true, restricted: false }, list = groups, post, added = [], withoutGroup = [], found = [] }: Setup = {}) {
  calls.length = 0;
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const url = String(input);
    const method = String(init?.method ?? 'GET');
    calls.push(`${method} ${url}`);
    if (/\/courses\/c1$/.test(url)) return Response.json(currentCourse);
    if (url.endsWith('/groups/access')) return Response.json(access);
    if (url.endsWith('/groups/mode')) return Response.json(JSON.parse(String(init?.body)));
    if (url.endsWith('/groups/g1/members') && method === 'GET') return Response.json(members);
    if (url.endsWith('/groups/g1/members') && method === 'POST') return Response.json(added);
    if (url.endsWith('/groups') && method === 'POST') return post ? post() : Response.json(groups[0]);
    if (url.endsWith('/groups') && method === 'GET') return Response.json(list);
    if (url.includes('/groups/g1') && method === 'DELETE') return new Response(null, { status: 204 });
    if (url.includes('/participants?') && url.includes('group=none')) return Response.json({ content: withoutGroup, totalElements: withoutGroup.length, page: 0, size: 200 });
    if (url.includes('/participants?')) return Response.json({ content: found, totalElements: found.length, page: 0, size: 50 });
    if (url.includes('/course-roles')) return Response.json(roles);
    return Response.json([]);
  });
}

const show = (over: Partial<CourseDto> = {}) => { currentCourse = course(over); return render(<GroupsView courseId="c1" course={currentCourse} />); };

describe('GroupsView', () => {
  afterEach(() => vi.restoreAllMocks());

  it('lista los paralelos con sus contadores y sin fallos de accesibilidad', async () => {
    mockApi();
    const { container } = show();
    expect(await screen.findByText('Paralelo A')).toBeInTheDocument();
    const row = screen.getByText('Paralelo A').closest('tr') as HTMLElement;
    expect(within(row).getByText('A-01')).toBeInTheDocument();
    expect(within(row).getByText('2')).toBeInTheDocument();
    expect(within(row).getByText('1')).toBeInTheDocument();
    expectStackedLabels(container);
    await expectNoA11yViolations(container);
  });

  it('con una tabla vacía invita a crear el primer paralelo (solo con permiso)', async () => {
    mockApi({ list: [] });
    show();
    expect(await screen.findByText('Este curso aún no tiene paralelos')).toBeInTheDocument();
    expect(screen.getAllByRole('button', { name: 'Crear paralelo' }).length).toBeGreaterThan(0);
  });

  it('sin permiso de gestión no muestra crear, editar ni borrar, y el modo es solo texto', async () => {
    mockApi({ access: { canManage: false, restricted: false } });
    const { container } = show({ groupMode: 'VISIBLE' });
    expect(await screen.findByText('Paralelo A')).toBeInTheDocument();
    await waitFor(() => expect(calls.some((c) => c.endsWith('/groups/access'))).toBe(true));
    expect(screen.queryByRole('button', { name: /Crear paralelo/ })).toBeNull();
    expect(screen.queryByRole('button', { name: /Editar/ })).toBeNull();
    expect(screen.queryByRole('button', { name: /Eliminar/ })).toBeNull();
    expect(screen.queryByRole('radiogroup')).toBeNull();
    expect(screen.getByText(/Visibles: cada docente/)).toBeInTheDocument();
    await expectNoA11yViolations(container);
  });

  it('un docente restringido ve el aviso de que solo ve sus paralelos y no pide los docentes sin paralelo', async () => {
    mockApi({ access: { canManage: false, restricted: true } });
    show({ groupMode: 'SEPARATE' });
    expect(await screen.findByText(/solo tus paralelos/i)).toBeInTheDocument();
    await screen.findByText('Paralelo A');
    expect(calls.some((c) => c.includes('group=none'))).toBe(false);
  });

  it('el selector de modo guarda el modo elegido', async () => {
    mockApi();
    show();
    await userEvent.click(await screen.findByRole('radio', { name: /Separados/ }));
    await waitFor(() => expect(calls).toContain('PUT /bff/tenant/courses/c1/groups/mode'));
  });

  it('crear un paralelo con nombre repetido muestra el error junto al campo', async () => {
    mockApi({ post: () => Response.json({ status: 409, code: 'GROUP_NAME_TAKEN', title: 'Conflict' }, { status: 409, headers: { 'content-type': 'application/problem+json' } }) });
    const { container } = show();
    await userEvent.click(await screen.findByRole('button', { name: 'Crear paralelo' }));
    const dialog = await screen.findByRole('dialog');
    await userEvent.type(within(dialog).getByLabelText(/Nombre/), 'Paralelo A');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Crear' }));
    const field = within(dialog).getByLabelText(/Nombre/);
    await waitFor(() => expect(field).toHaveAccessibleDescription('Ya existe un paralelo con ese nombre en este curso.'));
    expect(field).toBeInvalid();
    await expectNoA11yViolations(container.ownerDocument.body);
  });

  it('al elegir un paralelo muestra docentes y estudiantes; la pertenencia por matrícula no ofrece «Quitar» y dice de dónde viene', async () => {
    mockApi();
    const { container } = show();
    await userEvent.click(await screen.findByRole('button', { name: 'Paralelo A' }));
    const teachers = await screen.findByRole('list', { name: 'Docentes' });
    const students = screen.getByRole('list', { name: 'Estudiantes' });
    expect(within(teachers).getByText('Ana Docente')).toBeInTheDocument();
    const beto = within(students).getByText('Beto Estudiante').closest('li') as HTMLElement;
    expect(within(beto).getByText('por matrícula')).toBeInTheDocument();
    expect(within(beto).queryByRole('button', { name: /Quitar/ })).toBeNull();
    const carla = within(students).getByText('Carla Estudiante').closest('li') as HTMLElement;
    expect(within(carla).getByRole('button', { name: /Quitar/ })).toBeInTheDocument();
    await expectNoA11yViolations(container);
  });

  it('quitar a un miembro manual llama a la API', async () => {
    mockApi();
    show();
    await userEvent.click(await screen.findByRole('button', { name: 'Paralelo A' }));
    await userEvent.click(await screen.findByRole('button', { name: /Quitar.*Carla Estudiante/ }));
    await waitFor(() => expect(calls).toContain('DELETE /bff/tenant/courses/c1/groups/g1/members/s2'));
  });

  it('añadir varias personas muestra el resultado de cada una', async () => {
    const found = [participant(user('s3', 'Diego Nuevo'), 'student'), participant(user('s4', 'Eva Protegida'), 'student')];
    mockApi({ found, added: [{ userId: 's3', outcome: 'MOVED' }, { userId: 's4', outcome: 'PROTECTED' }] });
    const { container } = show();
    await userEvent.click(await screen.findByRole('button', { name: 'Paralelo A' }));
    await userEvent.click(await screen.findByRole('button', { name: 'Añadir personas' }));
    const dialog = await screen.findByRole('dialog');
    await userEvent.click(await within(dialog).findByRole('checkbox', { name: /Diego Nuevo/ }));
    await userEvent.click(within(dialog).getByRole('checkbox', { name: /Eva Protegida/ }));
    await userEvent.click(within(dialog).getByRole('button', { name: 'Añadir' }));
    const results = await within(dialog).findByRole('list', { name: 'Resultado' });
    expect(within(within(results).getByText('Diego Nuevo').closest('li') as HTMLElement).getByText('Movido desde otro paralelo')).toBeInTheDocument();
    expect(within(within(results).getByText('Eva Protegida').closest('li') as HTMLElement).getByText('Su paralelo lo fija un método de matrícula')).toBeInTheDocument();
    expect(calls).toContain('POST /bff/tenant/courses/c1/groups/g1/members');
    await expectNoA11yViolations(container.ownerDocument.body);
  });

  it('borrar pide confirmación con el número de miembros y el aviso de los eventos', async () => {
    mockApi();
    show();
    await userEvent.click(await screen.findByRole('button', { name: 'Eliminar: Paralelo A' }));
    const dialog = await screen.findByRole('alertdialog');
    expect(within(dialog).getByText(/3 miembros/)).toBeInTheDocument();
    expect(within(dialog).getByText(/eventos dirigidos a este paralelo pasarán a ser visibles para todo el curso/i)).toBeInTheDocument();
    await userEvent.click(within(dialog).getByRole('button', { name: 'Eliminar' }));
    await waitFor(() => expect(calls).toContain('DELETE /bff/tenant/courses/c1/groups/g1'));
  });

  it('en modo separado avisa de los docentes sin paralelo, con sus nombres', async () => {
    mockApi({ withoutGroup: [participant(user('t9', 'Hugo Suelto'), 'teacher'), participant(user('s9', 'Iris Estudiante'), 'student')] });
    const { container } = show({ groupMode: 'SEPARATE' });
    const warning = await screen.findByText('Docentes sin paralelo asignado ven todos los paralelos');
    const box = warning.closest('[data-tone]') as HTMLElement;
    expect(within(box).getByText(/Hugo Suelto/)).toBeInTheDocument();
    expect(within(box).queryByText(/Iris Estudiante/)).toBeNull();
    await expectNoA11yViolations(container);
  });

  it('fuera del modo separado no pide los docentes sin paralelo', async () => {
    mockApi();
    show({ groupMode: 'VISIBLE' });
    await screen.findByText('Paralelo A');
    expect(calls.some((c) => c.includes('group=none'))).toBe(false);
  });
});
