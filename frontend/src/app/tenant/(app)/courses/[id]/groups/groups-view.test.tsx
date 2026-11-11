import type { CourseDto, ParticipantDto } from '@/lib/api/types';
import type { GroupAccess, GroupDto, GroupMemberDto, MemberResult } from '@/lib/groups/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { expectStackedLabels } from '@/test/stacked-table';
import { act, fireEvent, renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { GroupsView } from './groups-view';

const course = (over: Partial<CourseDto> = {}): CourseDto => ({ id: 'c1', categoryId: null, shortName: 'MAT', fullName: 'Matemática', idNumber: null, summary: '', visible: true, startAt: null, endAt: null, groupMode: 'NONE', periodId: null, readOnly: false, ...over });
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
const roles = [{ code: 'teacher', name: 'Profesor', archetype: 'EDITING_TEACHER' }, { code: 'assistant', name: 'Ayudante', archetype: 'TEACHER' }, { code: 'student', name: 'Estudiante', archetype: 'STUDENT' }];

interface Setup {
  access?: GroupAccess; list?: GroupDto[]; post?: () => Response; added?: MemberResult[]; withoutGroup?: ParticipantDto[]; found?: ParticipantDto[];
  /** `totalElements` que declara la respuesta del rol `teacher` (más que lo que trae: la página se quedó corta). */
  unassignedTotal?: number;
  /** `pending`: la respuesta no llega; `fail`: 500. */
  accessMode?: 'pending' | 'fail'; listFails?: boolean; membersFail?: boolean; slowMode?: boolean; slowAdd?: boolean;
}
const calls: string[] = [];
let currentCourse = course();
function mockApi({ access = { canManage: true, restricted: false }, list = groups, post, added = [], withoutGroup = [], found = [], unassignedTotal, accessMode, listFails, membersFail, slowMode, slowAdd }: Setup = {}) {
  calls.length = 0;
  let state = [...list];
  const fail = () => Response.json({ status: 500, code: 'INTERNAL', title: 'Error' }, { status: 500, headers: { 'content-type': 'application/problem+json' } });
  const later = async (ms: number) => { await new Promise((r) => setTimeout(r, ms)); };
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const url = String(input);
    const method = String(init?.method ?? 'GET');
    calls.push(`${method} ${url}`);
    if (/\/courses\/c1$/.test(url)) return Response.json(currentCourse);
    if (url.endsWith('/groups/access')) {
      if (accessMode === 'pending') return new Promise<Response>(() => {});
      return accessMode === 'fail' ? fail() : Response.json(access);
    }
    if (url.endsWith('/groups/mode')) {
      if (slowMode) await later(150);
      const body = JSON.parse(String(init?.body));
      currentCourse = { ...currentCourse, groupMode: body.mode };
      return Response.json(body);
    }
    if (url.endsWith('/groups/g1/members') && method === 'GET') return membersFail ? fail() : Response.json(members);
    if (url.endsWith('/groups/g1/members') && method === 'POST') { if (slowAdd) await later(150); return Response.json(added); }
    if (url.endsWith('/groups') && method === 'POST') {
      if (post) return post();
      const created = { id: 'g3', name: 'Paralelo C', idNumber: null, description: '', students: 0, teachers: 0 };
      state = [...state, created];
      return Response.json(created);
    }
    if (url.endsWith('/groups') && method === 'GET') return listFails ? fail() : Response.json(state);
    if (url.includes('/groups/g1') && method === 'DELETE') { state = state.filter((g) => g.id !== 'g1'); return new Response(null, { status: 204 }); }
    if (url.includes('/participants?') && url.includes('group=none')) {
      const role = new URL(url, 'http://x').searchParams.get('role');
      // Sin filtro de rol el servidor entrega solo los 200 primeros por nombre.
      const rows = role ? withoutGroup.filter((p) => p.roleCode === role) : withoutGroup.slice(0, 200);
      return Response.json({ content: rows, totalElements: role === 'teacher' && unassignedTotal !== undefined ? unassignedTotal : rows.length, page: 0, size: 200 });
    }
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

  it('en un curso de solo lectura pinta el aviso y quita crear, editar, borrar, el selector de modo y añadir o quitar miembros, aunque el servidor diga que gestiona', async () => {
    // `GroupAccess.canManage` no baja con el periodo cerrado: lo decide `CourseDto.readOnly`.
    mockApi({ access: { canManage: true, restricted: false } });
    const { container } = show({ groupMode: 'VISIBLE', periodId: 'p1', readOnly: true });
    expect(await screen.findByText('Paralelo A')).toBeInTheDocument();
    await waitFor(() => expect(calls.some((c) => c.endsWith('/groups/access'))).toBe(true));
    expect(screen.getByText('Periodo cerrado: este curso es de solo lectura')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Crear paralelo/ })).toBeNull();
    expect(screen.queryByRole('button', { name: /Editar/ })).toBeNull();
    expect(screen.queryByRole('button', { name: /Eliminar/ })).toBeNull();
    expect(screen.queryByRole('radiogroup')).toBeNull();
    await userEvent.click(screen.getByRole('button', { name: 'Paralelo A' }));
    const students = await screen.findByRole('list', { name: 'Estudiantes' });
    expect(within(students).queryByRole('button', { name: /Quitar/ })).toBeNull();
    expect(screen.queryByRole('button', { name: 'Añadir personas' })).toBeNull();
    await expectNoA11yViolations(container);
  });

  it('sin periodo cerrado no pinta el aviso', async () => {
    mockApi();
    show();
    expect(await screen.findByText('Paralelo A')).toBeInTheDocument();
    expect(screen.queryByText('Periodo cerrado: este curso es de solo lectura')).toBeNull();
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

  it('el aviso nombra a un docente que el servidor no entrega entre los primeros 200 sin paralelo (pide por rol docente)', async () => {
    const students = Array.from({ length: 300 }, (_, i) => participant(user(`s-${i}`, `Alumno ${String(i).padStart(3, '0')}`), 'student'));
    mockApi({ withoutGroup: [...students, participant(user('t-z', 'Zuñiga Docente'), 'teacher')] });
    show({ groupMode: 'SEPARATE' });
    const warning = await screen.findByText('Docentes sin paralelo asignado ven todos los paralelos');
    expect(within(warning.closest('[data-tone]') as HTMLElement).getByText(/Zuñiga Docente/)).toBeInTheDocument();
    const asked = calls.filter((c) => c.includes('group=none'));
    expect(asked.some((c) => c.includes('role=teacher') && c.includes('size=200'))).toBe(true);
    expect(asked.some((c) => c.includes('role=assistant'))).toBe(true);
    expect(asked.every((c) => c.includes('role='))).toBe(true);
  });

  it('si la respuesta no trae a todos los docentes lo dice: «y N más»', async () => {
    mockApi({ withoutGroup: [participant(user('t1', 'Hugo Suelto'), 'teacher'), participant(user('t2', 'Paco Suelto'), 'teacher')], unassignedTotal: 5 });
    show({ groupMode: 'SEPARATE' });
    const warning = await screen.findByText('Docentes sin paralelo asignado ven todos los paralelos');
    expect(within(warning.closest('[data-tone]') as HTMLElement).getByText(/Hugo Suelto, Paco Suelto y 3 más/)).toBeInTheDocument();
  });

  it('si falla la lista de paralelos muestra el error con «Reintentar», no una tabla vacía', async () => {
    mockApi({ listFails: true });
    const { container } = show();
    expect(await screen.findByRole('alert')).toHaveTextContent('No se pudieron cargar los paralelos');
    expect(screen.queryByText('Este curso aún no tiene paralelos')).toBeNull();
    expect(screen.getByRole('button', { name: 'Reintentar' })).toBeInTheDocument();
    await expectNoA11yViolations(container);
  });

  it('si fallan los miembros no dice «Sin docentes» ni «Sin estudiantes»', async () => {
    mockApi({ membersFail: true });
    show();
    await userEvent.click(await screen.findByRole('button', { name: 'Paralelo A' }));
    expect(await screen.findByText('No se pudieron cargar los miembros')).toBeInTheDocument();
    expect(screen.queryByText(/Sin docentes en este paralelo/)).toBeNull();
    expect(screen.queryByText(/Sin estudiantes en este paralelo/)).toBeNull();
  });

  it('tras borrar un paralelo el foco pasa al encabezado de la lista y no se vuelven a pedir sus miembros', async () => {
    mockApi();
    show();
    await userEvent.click(await screen.findByRole('button', { name: 'Paralelo A' }));
    await screen.findByText('Ana Docente');
    await userEvent.click(screen.getByRole('button', { name: 'Eliminar: Paralelo A' }));
    await userEvent.click(within(await screen.findByRole('alertdialog')).getByRole('button', { name: 'Eliminar' }));
    await waitFor(() => expect(screen.queryByRole('button', { name: 'Paralelo A' })).toBeNull());
    await waitFor(() => expect(screen.getByRole('heading', { name: 'Paralelos del curso' })).toHaveFocus());
    const after = calls.slice(calls.indexOf('DELETE /bff/tenant/courses/c1/groups/g1') + 1);
    expect(after.some((c) => c.includes('/groups/g1/members'))).toBe(false);
    expect(screen.queryByText('Ana Docente')).toBeNull();
  });

  it('Enter en el buscador mientras se envía no lanza un segundo POST', async () => {
    mockApi({ found: [participant(user('s3', 'Diego Nuevo'), 'student')], added: [{ userId: 's3', outcome: 'ADDED' }], slowAdd: true });
    show();
    await userEvent.click(await screen.findByRole('button', { name: 'Paralelo A' }));
    await userEvent.click(await screen.findByRole('button', { name: 'Añadir personas' }));
    const dialog = await screen.findByRole('dialog');
    await userEvent.click(await within(dialog).findByRole('checkbox', { name: /Diego Nuevo/ }));
    // Dos envíos del formulario mientras el primero está en curso (el botón ya está deshabilitado, pero el formulario puede recibir otro submit).
    const form = within(dialog).getByRole('textbox', { name: 'Buscar personas' }).closest('form') as HTMLFormElement;
    await act(async () => { fireEvent.submit(form); });
    await act(async () => { fireEvent.submit(form); });
    await within(dialog).findByRole('list', { name: 'Resultado' });
    expect(calls.filter((c) => c === 'POST /bff/tenant/courses/c1/groups/g1/members')).toHaveLength(1);
  });

  it('tras añadir vuelve a pedir los candidatos (el «Paralelo actual» no queda viejo)', async () => {
    mockApi({ found: [participant(user('s3', 'Diego Nuevo'), 'student')], added: [{ userId: 's3', outcome: 'ADDED' }] });
    show();
    await userEvent.click(await screen.findByRole('button', { name: 'Paralelo A' }));
    await userEvent.click(await screen.findByRole('button', { name: 'Añadir personas' }));
    const dialog = await screen.findByRole('dialog');
    await userEvent.click(await within(dialog).findByRole('checkbox', { name: /Diego Nuevo/ }));
    const candidates = () => calls.filter((c) => c.includes('/participants?size=50')).length;
    const before = candidates();
    await userEvent.click(within(dialog).getByRole('button', { name: 'Añadir' }));
    await within(dialog).findByRole('list', { name: 'Resultado' });
    await waitFor(() => expect(candidates()).toBeGreaterThan(before));
  });

  it('mientras se guarda el modo la opción enfocada sigue habilitada y se anuncia «Guardando…» y luego «Modo guardado»', async () => {
    mockApi({ slowMode: true });
    show();
    const separate = await screen.findByRole('radio', { name: /Separados/ });
    await userEvent.click(separate);
    expect(screen.getByRole('status')).toHaveTextContent('Guardando…');
    expect(screen.getByRole('radio', { name: /Separados/ })).toBeEnabled();
    await waitFor(() => expect(screen.getByRole('status')).toHaveTextContent('Modo guardado'));
    expect(screen.getByRole('radio', { name: /Separados/ })).toBeChecked();
  });

  it('mientras carga el acceso no muestra controles de escritura', async () => {
    mockApi({ accessMode: 'pending' });
    show();
    await screen.findByText('Paralelo A');
    expect(screen.queryByRole('button', { name: /Crear paralelo/ })).toBeNull();
    expect(screen.queryByRole('radiogroup')).toBeNull();
    expect(screen.queryByRole('button', { name: /Eliminar/ })).toBeNull();
  });

  it('si falla el acceso tampoco muestra controles de escritura', async () => {
    mockApi({ accessMode: 'fail' });
    show();
    await screen.findByText('Paralelo A');
    await waitFor(() => expect(calls.some((c) => c.endsWith('/groups/access'))).toBe(true));
    expect(screen.queryByRole('button', { name: /Crear paralelo/ })).toBeNull();
    expect(screen.queryByRole('radiogroup')).toBeNull();
  });

  it('la lista se actualiza tras crear un paralelo, sin recargar', async () => {
    mockApi();
    show();
    await userEvent.click(await screen.findByRole('button', { name: 'Crear paralelo' }));
    const dialog = await screen.findByRole('dialog');
    await userEvent.type(within(dialog).getByLabelText(/Nombre/), 'Paralelo C');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Crear' }));
    expect(await screen.findByRole('button', { name: 'Paralelo C' })).toBeInTheDocument();
  });
});
