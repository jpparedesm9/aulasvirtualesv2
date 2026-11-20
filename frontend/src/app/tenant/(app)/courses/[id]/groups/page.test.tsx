import type { CourseAccess, CourseDto } from '@/lib/api/types';
import { renderWithProviders as render, screen } from '@/test/render';
import GroupsPage from './page';

vi.mock('server-only', () => ({}));
const m = vi.hoisted(() => ({ serverApiOrNull: vi.fn(), requireSession: vi.fn() }));
vi.mock('next/navigation', () => ({ redirect: (u: string) => { throw new Error(`NEXT_REDIRECT:${u}`); }, notFound: () => { throw new Error('NEXT_NOT_FOUND'); } }));
vi.mock('@/lib/auth/server', () => ({
  requireSession: (...a: unknown[]) => m.requireSession(...a),
  serverApiOrNull: (...a: unknown[]) => m.serverApiOrNull(...a),
}));
vi.mock('./lazy', () => ({ LazyGroupsView: ({ courseId, course }: { courseId: string; course: CourseDto }) => <p>paralelos:{courseId}:{course.groupMode}</p> }));

const course = { id: 'c1', shortName: 'MAT', fullName: 'Matemática', groupMode: 'SEPARATE' } as CourseDto;
const params = { params: Promise.resolve({ id: 'c1' }) };
const respond = (access: Partial<CourseAccess> | null, c: unknown = course) => m.serverApiOrNull.mockImplementation(async (path: string) => (path.endsWith('/access') ? access : c));

beforeEach(() => { m.serverApiOrNull.mockReset(); m.requireSession.mockReset(); m.requireSession.mockImplementation(async (_path: string, load: (access: string) => Promise<unknown>) => ({ access: 'tok', data: await load('tok') })); });

describe('groups page', () => {
  it('requiere sesión (con retorno aquí) y pasa el curso a la vista', async () => {
    respond({ canViewEnrolments: true });
    render(await GroupsPage(params));
    expect(m.requireSession).toHaveBeenCalledWith('/courses/c1/groups', expect.any(Function));
    expect(m.serverApiOrNull).toHaveBeenCalledWith('/api/tenant/courses/c1/access', 'tok');
    expect(screen.getByText('paralelos:c1:SEPARATE')).toBeInTheDocument();
    expect(screen.getByRole('navigation', { name: 'Ruta de navegación' })).toBeInTheDocument();
  });

  it('quien no ve las matrículas recibe 404', async () => {
    respond({ canViewEnrolments: false });
    await expect(GroupsPage(params)).rejects.toThrow('NEXT_NOT_FOUND');
  });

  it('es un 404 si el curso o el acceso no se pueden leer', async () => {
    respond({ canViewEnrolments: true }, null);
    await expect(GroupsPage(params)).rejects.toThrow('NEXT_NOT_FOUND');
    respond(null);
    await expect(GroupsPage(params)).rejects.toThrow('NEXT_NOT_FOUND');
  });
});
