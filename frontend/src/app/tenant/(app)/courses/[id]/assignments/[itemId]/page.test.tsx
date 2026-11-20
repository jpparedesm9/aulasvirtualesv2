import { renderWithProviders as render, screen } from '@/test/render';
import type { AssignmentDto } from '@/lib/assignment/types';
import AssignmentSubmissionsPage from './page';

vi.mock('server-only', () => ({}));
const m = vi.hoisted(() => ({ serverApiOrNull: vi.fn(), requireSession: vi.fn() }));
vi.mock('next/navigation', () => ({ redirect: (u: string) => { throw new Error(`NEXT_REDIRECT:${u}`); }, notFound: () => { throw new Error('NEXT_NOT_FOUND'); } }));
vi.mock('@/lib/auth/server', () => ({
  requireSession: (...a: unknown[]) => m.requireSession(...a),
  serverApiOrNull: (...a: unknown[]) => m.serverApiOrNull(...a),
}));
vi.mock('./lazy', () => ({ LazySubmissionsPanel: ({ assignment: a, courseTitle }: { assignment: AssignmentDto; courseTitle: string }) => <p>entregas:{a.itemId}:{courseTitle}</p> }));

const assignment = { itemId: 'i1', title: 'Ensayo', canEdit: true, canGrade: true } as AssignmentDto;
const course = { id: 'c1', fullName: 'Redacción' };
const params = { params: Promise.resolve({ id: 'c1', itemId: 'i1' }) };
const respond = (a: unknown, c: unknown) => m.serverApiOrNull.mockImplementation(async (path: string) => (path.includes('/assignments/') ? a : c));

beforeEach(() => { m.serverApiOrNull.mockReset(); m.requireSession.mockReset(); m.requireSession.mockImplementation(async (_path: string, load: (access: string) => Promise<unknown>) => ({ access: 'tok', data: await load('tok') })); });

describe('assignment submissions page', () => {
  it('requiere sesión (con retorno aquí) y pasa la tarea a la vista', async () => {
    respond(assignment, course);
    render(await AssignmentSubmissionsPage(params));
    expect(m.requireSession).toHaveBeenCalledWith('/courses/c1/assignments/i1', expect.any(Function));
    expect(m.serverApiOrNull).toHaveBeenCalledWith('/api/tenant/courses/c1/assignments/i1', 'tok');
    expect(screen.getByText('entregas:i1:Redacción')).toBeInTheDocument();
  });

  it('es un 404 si la tarea o el curso no existen o no son visibles', async () => {
    respond(null, course);
    await expect(AssignmentSubmissionsPage(params)).rejects.toThrow('NEXT_NOT_FOUND');
    respond(assignment, null);
    await expect(AssignmentSubmissionsPage(params)).rejects.toThrow('NEXT_NOT_FOUND');
  });

  it('un estudiante o quien no califica va a la pantalla de acceso denegado (403)', async () => {
    respond({ ...assignment, canGrade: false }, course);
    await expect(AssignmentSubmissionsPage(params)).rejects.toThrow('NEXT_REDIRECT:/forbidden');
  });
});
