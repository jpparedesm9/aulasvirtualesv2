import type { CourseRole, PageResponse, ParticipantDto } from '@/lib/api/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { expectStackedLabels } from '@/test/stacked-table';
import { renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import type { GroupAccess, GroupDto } from '@/lib/groups/types';
import { ParticipantsPanel } from './participants-panel';

vi.mock('next/navigation', () => ({ useRouter: () => ({ refresh: vi.fn(), push: vi.fn(), replace: vi.fn() }) }));

const roles: CourseRole[] = [{ code: 'teacher', name: 'Profesor', archetype: 'EDITING_TEACHER' }, { code: 'student', name: 'Estudiante', archetype: 'STUDENT' }];
const p = (over: Partial<ParticipantDto>): ParticipantDto => ({
  enrollmentId: 'e1', user: { id: 'u1', displayName: 'Ana Pérez', username: 'ana', email: 'ana@demo.edu' }, roleCode: 'student', status: 'ACTIVE', effective: true,
  startsAt: null, endsAt: null, methodId: 'm1', methodType: 'MANUAL', methodName: null, createdAt: '2026-01-01T00:00:00Z', groups: [], ...over,
});
let totalOverride: number | undefined;
const page = (content: ParticipantDto[], pageNo = 0): PageResponse<ParticipantDto> => ({ content, totalElements: totalOverride ?? content.length, page: pageNo, size: 50 });

const groupList: GroupDto[] = [
  { id: 'g1', name: 'Paralelo A', idNumber: null, description: '', students: 1, teachers: 0 },
  { id: 'g2', name: 'Paralelo B', idNumber: null, description: '', students: 0, teachers: 0 },
];

function mockApi(participants: ParticipantDto[], calls: { url: string; method?: string; body?: string }[] = [], progress: { userId: string; done: number; total: number; percent: number }[] = [],
  groups: GroupDto[] = [], access: GroupAccess = { canManage: true, restricted: false }, patchConflict = false) {
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const url = String(input);
    calls.push({ url, method: init?.method, body: init?.body ? String(init.body) : undefined });
    if (patchConflict && init?.method === 'PATCH') return Response.json({ status: 409, code: 'GROUP_MEMBERSHIP_PROTECTED', title: 'x' }, { status: 409, headers: { 'content-type': 'application/problem+json' } });
    if (url.endsWith('/groups/access')) return Response.json(access);
    if (url.endsWith('/groups')) return Response.json(groups);
    if (url.includes('/enrollable-users')) return Response.json([{ user: { id: 'u9', displayName: 'Zoe Nueva', username: 'zoe', email: 'z@demo.edu' }, enrolled: false }]);
    if (url.includes('/course-roles')) return Response.json(roles);
    if (url.includes('/progress/participants')) return Response.json(progress);
    if (url.includes('/participants')) return Response.json(page(participants, Number(new URL(url, 'http://x').searchParams.get('page') ?? 0)));
    return new Response(null, { status: 204 });
  });
}

describe('ParticipantsPanel', () => {
  beforeEach(() => { vi.restoreAllMocks(); totalOverride = undefined; });

  it('lists participants with role, method and status', async () => {
    mockApi([p({}), p({ enrollmentId: 'e2', user: { id: 'u2', displayName: 'Luis Gómez', username: 'luis', email: 'l@demo.edu' }, roleCode: 'teacher', status: 'SUSPENDED', effective: false, methodType: 'COHORT' })]);
    const { container } = render(<ParticipantsPanel courseId="c1" canManage />);
    expect(await screen.findByText('Ana Pérez')).toBeInTheDocument();
    expect(await screen.findByText('Profesor')).toBeInTheDocument();
    expect(screen.getByText('Suspendida', { selector: 'span' })).toBeInTheDocument();
    expect(screen.getByText('Cohorte')).toBeInTheDocument();
    await expectNoA11yViolations(container);
  });

  it('shows the progress percentage per enrolled student and a dash for the rest', async () => {
    const calls: { url: string; method?: string }[] = [];
    mockApi([p({}), p({ enrollmentId: 'e2', user: { id: 'u2', displayName: 'Luis Gómez', username: 'luis', email: 'l@demo.edu' }, roleCode: 'teacher' })], calls,
      [{ userId: 'u1', done: 1, total: 2, percent: 50 }]);
    render(<ParticipantsPanel courseId="c1" canManage />);
    expect(await screen.findByRole('columnheader', { name: 'Progreso' })).toBeInTheDocument();
    expect(await screen.findByText('50 %')).toBeInTheDocument();
    expect(calls.some((c) => c.url.includes('/progress/participants?userIds=u1,u2'))).toBe(true);
    const row = screen.getByText('Luis Gómez').closest('tr') as HTMLElement;
    expect(row.textContent).toContain('—');
  });

  it('cohort enrolments cannot be removed by hand', async () => {
    mockApi([p({ methodType: 'COHORT' })]);
    render(<ParticipantsPanel courseId="c1" canManage />);
    await screen.findByText('Ana Pérez');
    expect(screen.queryByRole('button', { name: /Desmatricular/ })).toBeNull();
    expect(screen.getByRole('button', { name: /Editar matrícula/ })).toBeInTheDocument();
  });

  it('membership enrolments offer no edit or unenrol control and say who manages them', async () => {
    mockApi([p({ methodType: 'MEMBERSHIP' })]);
    render(<ParticipantsPanel courseId="c1" canManage />);
    await screen.findByText('Ana Pérez');
    expect(screen.queryByRole('button', { name: /Desmatricular/ })).toBeNull();
    expect(screen.queryByRole('button', { name: /Editar matrícula/ })).toBeNull();
    expect(screen.getByText('La matrícula la gestiona la membresía de la institución.')).toBeInTheDocument();
  });

  it('cohort enrolments keep the cohort hint in the edit dialog', async () => {
    mockApi([p({ methodType: 'COHORT' })]);
    render(<ParticipantsPanel courseId="c1" canManage />);
    await userEvent.click(await screen.findByRole('button', { name: /Editar matrícula: Ana Pérez/ }));
    expect(await screen.findByText('Gestionada por la cohorte: cambia la cohorte para modificarla.')).toBeInTheDocument();
    expect(screen.queryByText('La matrícula la gestiona la membresía de la institución.')).toBeNull();
  });

  it('hides every management action without enrol:manage', async () => {
    mockApi([p({})]);
    render(<ParticipantsPanel courseId="c1" canManage={false} />);
    await screen.findByText('Ana Pérez');
    expect(screen.queryByRole('button', { name: 'Matricular usuarios' })).toBeNull();
    expect(screen.queryByRole('button', { name: /Editar matrícula/ })).toBeNull();
  });

  it('unenrols after confirming', async () => {
    const calls: { url: string; method?: string }[] = [];
    mockApi([p({})], calls);
    render(<ParticipantsPanel courseId="c1" canManage />);
    await userEvent.click(await screen.findByRole('button', { name: /Desmatricular: Ana Pérez/ }));
    await userEvent.click(await screen.findByRole('button', { name: 'Desmatricular' }));
    await waitFor(() => expect(calls.some((c) => c.method === 'DELETE' && c.url === '/bff/tenant/courses/c1/enrollments/e1')).toBe(true));
  });

  it('shows the empty state', async () => {
    mockApi([]);
    render(<ParticipantsPanel courseId="c1" canManage />);
    expect(await screen.findByText('Aún no hay participantes')).toBeInTheDocument();
  });

  it('cada celda de datos lleva la etiqueta de su columna', async () => {
    mockApi([p({})]);
    render(<ParticipantsPanel courseId="c1" canManage />);
    await screen.findByText('Ana Pérez');
    expectStackedLabels();
  });

  describe('paralelos', () => {
    const pick = async (label: string, option: string, scope: () => HTMLElement = () => document.body) => {
      await userEvent.click(within(scope()).getByRole('combobox', { name: label }));
      await userEvent.click(await screen.findByRole('option', { name: option }));
    };
    const dialog = () => screen.getByRole('dialog');

    it('sin paralelos no hay columna ni filtro de paralelo', async () => {
      mockApi([p({})]);
      render(<ParticipantsPanel courseId="c1" canManage />);
      await screen.findByText('Ana Pérez');
      expect(screen.queryByRole('columnheader', { name: 'Paralelo' })).toBeNull();
      expect(screen.queryByRole('combobox', { name: 'Paralelo' })).toBeNull();
      expect(screen.getAllByRole('combobox').map((c) => c.getAttribute('aria-label'))).toEqual(['Rol', 'Estado']);
    });

    it('con paralelos muestra el de cada persona y «Sin paralelo» accesible cuando no tiene', async () => {
      mockApi([p({ groups: [{ id: 'g1', name: 'Paralelo A' }] }), p({ enrollmentId: 'e2', user: { id: 'u2', displayName: 'Luis Gómez', username: 'luis', email: 'l@demo.edu' } })], [], [], groupList);
      const { container } = render(<ParticipantsPanel courseId="c1" canManage />);
      expect(await screen.findByRole('columnheader', { name: 'Paralelo' })).toBeInTheDocument();
      const ana = (await screen.findByText('Ana Pérez')).closest('tr') as HTMLElement;
      expect(ana).toHaveTextContent('Paralelo A');
      const luis = screen.getByText('Luis Gómez').closest('tr') as HTMLElement;
      expect(luis.querySelector('[data-label="Paralelo"]')).toHaveTextContent('—');
      expect(luis.querySelector('[data-label="Paralelo"] .sr-only')).toHaveTextContent('Sin paralelo');
      expectStackedLabels(container);
      await expectNoA11yViolations(container);
    });

    it('filtra por un paralelo o por «Sin paralelo» y vuelve a la primera página', async () => {
      const calls: { url: string; method?: string }[] = [];
      totalOverride = 120;
      mockApi([p({})], calls, [], groupList);
      render(<ParticipantsPanel courseId="c1" canManage />);
      await screen.findByText('Ana Pérez');
      await pick('Paralelo', 'Paralelo B');
      await waitFor(() => expect(calls.some((c) => c.url.includes('/participants?') && c.url.includes('page=0') && c.url.includes('group=g2'))).toBe(true));
      await pick('Paralelo', 'Todos los paralelos');
      await userEvent.click(await screen.findByRole('button', { name: 'Siguiente' }));
      await waitFor(() => expect(calls.some((c) => c.url.includes('/participants?') && c.url.includes('page=1'))).toBe(true));
      calls.length = 0;
      await pick('Paralelo', 'Paralelo A');
      await waitFor(() => expect(calls.some((c) => c.url.includes('/participants?') && c.url.includes('group=g1'))).toBe(true));
      expect(calls.filter((c) => c.url.includes('/participants?')).every((c) => c.url.includes('page=0'))).toBe(true);
      await pick('Paralelo', 'Sin paralelo');
      await waitFor(() => expect(calls.some((c) => c.url.includes('/participants?') && c.url.includes('group=none'))).toBe(true));
      await pick('Paralelo', 'Todos los paralelos');
      await waitFor(() => expect(calls.filter((c) => c.url.includes('/participants?')).at(-1)?.url).not.toContain('group='));
    });

    it('matricular envía el paralelo elegido', async () => {
      const calls: { url: string; method?: string; body?: string }[] = [];
      mockApi([p({})], calls, [], groupList);
      render(<ParticipantsPanel courseId="c1" canManage />);
      await userEvent.click(await screen.findByRole('button', { name: 'Matricular usuarios' }));
      await userEvent.type(await within(await screen.findByRole('dialog')).findByRole('textbox', { name: 'Buscar por nombre, usuario o correo' }), 'zoe');
      await userEvent.click(await screen.findByRole('checkbox', { name: /Zoe Nueva/ }));
      await pick('Paralelo', 'Paralelo A', dialog);
      await userEvent.click(within(dialog()).getByRole('button', { name: 'Matricular usuarios' }));
      await waitFor(() => expect(calls.some((c) => c.method === 'POST' && c.url.endsWith('/enrollments'))).toBe(true));
      const body = JSON.parse(calls.find((c) => c.method === 'POST' && c.url.endsWith('/enrollments'))!.body!);
      expect(body.groupId).toBe('g1');
    });

    it('el diálogo de matricular con paralelos no tiene fallos de accesibilidad', async () => {
      mockApi([p({})], [], [], groupList);
      render(<ParticipantsPanel courseId="c1" canManage />);
      await userEvent.click(await screen.findByRole('button', { name: 'Matricular usuarios' }));
      expect(await within(await screen.findByRole('dialog')).findByRole('combobox', { name: 'Paralelo' })).toBeInTheDocument();
      await expectNoA11yViolations(document.body);
    });

    const enrolZoe = async (calls: { url: string; method?: string; body?: string }[]) => {
      await userEvent.click(await screen.findByRole('button', { name: 'Matricular usuarios' }));
      await userEvent.type(await within(await screen.findByRole('dialog')).findByRole('textbox', { name: 'Buscar por nombre, usuario o correo' }), 'zoe');
      await userEvent.click(await screen.findByRole('checkbox', { name: /Zoe Nueva/ }));
      await userEvent.click(within(dialog()).getByRole('button', { name: 'Matricular usuarios' }));
      await waitFor(() => expect(calls.some((c) => c.method === 'POST' && c.url.endsWith('/enrollments'))).toBe(true));
      return JSON.parse(calls.find((c) => c.method === 'POST' && c.url.endsWith('/enrollments'))!.body!) as Record<string, unknown>;
    };

    it('sin paralelos, matricular no ofrece selector ni envía groupId', async () => {
      const calls: { url: string; method?: string; body?: string }[] = [];
      mockApi([p({})], calls);
      render(<ParticipantsPanel courseId="c1" canManage />);
      await userEvent.click(await screen.findByRole('button', { name: 'Matricular usuarios' }));
      expect(within(await screen.findByRole('dialog')).queryByRole('combobox', { name: 'Paralelo' })).toBeNull();
      await userEvent.keyboard('{Escape}');
      const body = await enrolZoe(calls);
      expect('groupId' in body).toBe(false);
      expect('clearGroup' in body).toBe(false);
    });

    it('con paralelos, matricular sin elegir paralelo no envía la clave groupId', async () => {
      const calls: { url: string; method?: string; body?: string }[] = [];
      mockApi([p({})], calls, [], groupList);
      render(<ParticipantsPanel courseId="c1" canManage />);
      const body = await enrolZoe(calls);
      expect('groupId' in body).toBe(false);
    });

    it('sin paralelos, editar una matrícula no ofrece selector ni envía groupId ni clearGroup', async () => {
      const calls: { url: string; method?: string; body?: string }[] = [];
      mockApi([p({})], calls);
      render(<ParticipantsPanel courseId="c1" canManage />);
      await userEvent.click(await screen.findByRole('button', { name: /Editar matrícula: Ana Pérez/ }));
      expect(within(await screen.findByRole('dialog')).queryByRole('combobox', { name: 'Paralelo' })).toBeNull();
      await userEvent.click(within(dialog()).getByRole('button', { name: 'Guardar' }));
      await waitFor(() => expect(calls.some((c) => c.method === 'PATCH')).toBe(true));
      const body = JSON.parse(calls.find((c) => c.method === 'PATCH')!.body!);
      expect('groupId' in body).toBe(false);
      expect('clearGroup' in body).toBe(false);
    });

    it('quien está en varios paralelos no tiene selector y se le enlaza a la pantalla de paralelos', async () => {
      mockApi([p({ groups: [{ id: 'g1', name: 'Paralelo A' }, { id: 'g2', name: 'Paralelo B' }] })], [], [], groupList);
      render(<ParticipantsPanel courseId="c1" canManage />);
      await userEvent.click(await screen.findByRole('button', { name: /Editar matrícula: Ana Pérez/ }));
      const dlg = await screen.findByRole('dialog');
      expect(await within(dlg).findByText(/Esta persona está en varios paralelos/)).toBeInTheDocument();
      expect(within(dlg).getByRole('link', { name: 'Paralelos' })).toHaveAttribute('href', '/courses/c1/groups');
      expect(within(dlg).queryByRole('combobox', { name: 'Paralelo' })).toBeNull();
      await expectNoA11yViolations(document.body);
    });

    it('el diálogo de editar con paralelos no tiene fallos de accesibilidad', async () => {
      mockApi([p({ groups: [{ id: 'g1', name: 'Paralelo A' }] })], [], [], groupList);
      render(<ParticipantsPanel courseId="c1" canManage />);
      await userEvent.click(await screen.findByRole('button', { name: /Editar matrícula: Ana Pérez/ }));
      expect(await within(await screen.findByRole('dialog')).findByRole('combobox', { name: 'Paralelo' })).toBeInTheDocument();
      await expectNoA11yViolations(document.body);
    });

    it('sin permiso de gestionar paralelos, matricular y editar no ofrecen el selector ni envían paralelo', async () => {
      const calls: { url: string; method?: string; body?: string }[] = [];
      mockApi([p({ groups: [{ id: 'g1', name: 'Paralelo A' }] })], calls, [], groupList, { canManage: false, restricted: false });
      render(<ParticipantsPanel courseId="c1" canManage />);
      await userEvent.click(await screen.findByRole('button', { name: /Editar matrícula: Ana Pérez/ }));
      await screen.findByRole('dialog');
      expect(within(dialog()).queryByRole('combobox', { name: 'Paralelo' })).toBeNull();
      expect(within(dialog()).getByRole('combobox', { name: 'Rol' })).toBeInTheDocument();
      await userEvent.click(within(dialog()).getByRole('button', { name: 'Guardar' }));
      await waitFor(() => expect(calls.some((c) => c.method === 'PATCH')).toBe(true));
      const body = JSON.parse(calls.find((c) => c.method === 'PATCH')!.body!);
      expect(body).not.toHaveProperty('groupId');
      expect(body).not.toHaveProperty('clearGroup');
    });

    it('una docente restringida a sus paralelos no ve matricular, importar, editar ni dar de baja, y se le dice por qué', async () => {
      mockApi([p({ groups: [{ id: 'g1', name: 'Paralelo A' }] })], [], [], groupList, { canManage: false, restricted: true });
      const { container } = render(<ParticipantsPanel courseId="c1" canManage />);
      expect(await screen.findByText(/Ves solo tus paralelos/)).toBeInTheDocument();
      expect(screen.getByText('Ana Pérez')).toBeInTheDocument();
      expect(screen.queryByRole('button', { name: 'Matricular usuarios' })).toBeNull();
      expect(screen.queryByRole('button', { name: /Importar/ })).toBeNull();
      expect(screen.queryByRole('button', { name: /Editar matrícula/ })).toBeNull();
      expect(screen.queryByRole('button', { name: /Desmatricular/ })).toBeNull();
      expect(screen.queryByRole('columnheader', { name: 'Acciones' })).toBeNull();
      await expectNoA11yViolations(container);
    });

    it('con paralelos, las acciones esperan a saber si quien mira está restringido', async () => {
      mockApi([p({})], [], [], groupList, { canManage: true, restricted: false });
      render(<ParticipantsPanel courseId="c1" canManage />);
      expect(await screen.findByRole('button', { name: /Editar matrícula: Ana Pérez/ })).toBeInTheDocument();
      expect(screen.getByRole('button', { name: 'Matricular usuarios' })).toBeInTheDocument();
      expect(screen.queryByText(/Ves solo tus paralelos/)).toBeNull();
    });

    it('sin paralelos no se pregunta por el acceso a paralelos', async () => {
      const calls: { url: string; method?: string }[] = [];
      mockApi([p({})], calls);
      render(<ParticipantsPanel courseId="c1" canManage />);
      expect(await screen.findByRole('button', { name: /Desmatricular: Ana Pérez/ })).toBeInTheDocument();
      expect(screen.getByRole('button', { name: 'Matricular usuarios' })).toBeInTheDocument();
      expect(calls.some((c) => c.url.endsWith('/groups/access'))).toBe(false);
    });

    it('editar una matrícula mueve o quita el paralelo y no lo toca si no cambia', async () => {
      const calls: { url: string; method?: string; body?: string }[] = [];
      mockApi([p({ groups: [{ id: 'g1', name: 'Paralelo A' }] })], calls, [], groupList);
      render(<ParticipantsPanel courseId="c1" canManage />);
      const save = async () => {
        await userEvent.click(within(dialog()).getByRole('button', { name: 'Guardar' }));
        await waitFor(() => expect(calls.filter((c) => c.method === 'PATCH').length).toBeGreaterThan(0));
        const body = JSON.parse(calls.filter((c) => c.method === 'PATCH').at(-1)!.body!);
        calls.length = 0;
        return body;
      };
      await userEvent.click(await screen.findByRole('button', { name: /Editar matrícula: Ana Pérez/ }));
      expect(within(await screen.findByRole('dialog')).getByRole('combobox', { name: 'Paralelo' })).toHaveTextContent('Paralelo A');
      const unchanged = await save();
      expect(unchanged).not.toHaveProperty('groupId');
      expect(unchanged).not.toHaveProperty('clearGroup');

      await userEvent.click(await screen.findByRole('button', { name: /Editar matrícula: Ana Pérez/ }));
      await screen.findByRole('dialog');
      await pick('Paralelo', 'Paralelo B', dialog);
      expect((await save()).groupId).toBe('g2');

      await userEvent.click(await screen.findByRole('button', { name: /Editar matrícula: Ana Pérez/ }));
      await screen.findByRole('dialog');
      await pick('Paralelo', 'Sin paralelo', dialog);
      expect((await save()).clearGroup).toBe(true);
    });

    it('el paralelo puesto por un método no se puede cambiar y lo explica con el 409', async () => {
      mockApi([p({ groups: [{ id: 'g1', name: 'Paralelo A' }] })], [], [], groupList, { canManage: true, restricted: false }, true);
      render(<ParticipantsPanel courseId="c1" canManage />);
      await userEvent.click(await screen.findByRole('button', { name: /Editar matrícula: Ana Pérez/ }));
      await screen.findByRole('dialog');
      await pick('Paralelo', 'Paralelo B', dialog);
      await userEvent.click(within(dialog()).getByRole('button', { name: 'Guardar' }));
      expect(await screen.findByText(/Este paralelo lo fija un método de matrícula/)).toBeInTheDocument();
    });
  });
});
