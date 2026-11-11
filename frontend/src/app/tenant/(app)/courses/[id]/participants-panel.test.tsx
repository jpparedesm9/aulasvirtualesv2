import type { CourseRole, PageResponse, ParticipantDto } from '@/lib/api/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { expectStackedLabels } from '@/test/stacked-table';
import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { ParticipantsPanel } from './participants-panel';

vi.mock('next/navigation', () => ({ useRouter: () => ({ refresh: vi.fn(), push: vi.fn(), replace: vi.fn() }) }));

const roles: CourseRole[] = [{ code: 'teacher', name: 'Profesor', archetype: 'EDITING_TEACHER' }, { code: 'student', name: 'Estudiante', archetype: 'STUDENT' }];
const p = (over: Partial<ParticipantDto>): ParticipantDto => ({
  enrollmentId: 'e1', user: { id: 'u1', displayName: 'Ana Pérez', username: 'ana', email: 'ana@demo.edu' }, roleCode: 'student', status: 'ACTIVE', effective: true,
  startsAt: null, endsAt: null, methodId: 'm1', methodType: 'MANUAL', methodName: null, createdAt: '2026-01-01T00:00:00Z', groups: [], ...over,
});
const page = (content: ParticipantDto[]): PageResponse<ParticipantDto> => ({ content, totalElements: content.length, page: 0, size: 50 });

function mockApi(participants: ParticipantDto[], calls: { url: string; method?: string }[] = [], progress: { userId: string; done: number; total: number; percent: number }[] = []) {
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const url = String(input);
    calls.push({ url, method: init?.method });
    if (url.includes('/course-roles')) return Response.json(roles);
    if (url.includes('/progress/participants')) return Response.json(progress);
    if (url.includes('/participants')) return Response.json(page(participants));
    return new Response(null, { status: 204 });
  });
}

describe('ParticipantsPanel', () => {
  beforeEach(() => vi.restoreAllMocks());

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
});
