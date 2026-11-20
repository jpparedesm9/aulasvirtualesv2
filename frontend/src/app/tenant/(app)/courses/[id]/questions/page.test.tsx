import type { CourseAccess, CourseDto } from '@/lib/api/types';
import { renderWithProviders as render, screen } from '@/test/render';
import QuestionBankPage from './page';

vi.mock('server-only', () => ({}));
const m = vi.hoisted(() => ({ serverApiOrNull: vi.fn(), requireSession: vi.fn() }));
vi.mock('next/navigation', () => ({ redirect: (u: string) => { throw new Error(`NEXT_REDIRECT:${u}`); }, notFound: () => { throw new Error('NEXT_NOT_FOUND'); } }));
vi.mock('@/lib/auth/server', () => ({
  requireSession: (...a: unknown[]) => m.requireSession(...a),
  serverApiOrNull: (...a: unknown[]) => m.serverApiOrNull(...a),
}));
vi.mock('./lazy', () => ({
  LazyBankView: ({ courseId, canManage, readOnly }: { courseId: string; canManage: boolean; readOnly: boolean }) => <p>banco:{courseId}:{String(canManage)}:{String(readOnly)}</p>,
}));

const course = (over: Partial<CourseDto> = {}): CourseDto => ({ id: 'c1', categoryId: null, shortName: 'MAT', fullName: 'Matemática', idNumber: null, summary: '', visible: true, startAt: null, endAt: null, groupMode: 'NONE', periodId: null, readOnly: false, ...over });
const params = { params: Promise.resolve({ id: 'c1' }) };
const respond = (access: Partial<CourseAccess> | null, c: unknown = course()) =>
  m.serverApiOrNull.mockImplementation(async (path: string) => (path.endsWith('/access') ? access : c));

beforeEach(() => { m.serverApiOrNull.mockReset(); m.requireSession.mockReset(); m.requireSession.mockImplementation(async (_path: string, load: (access: string) => Promise<unknown>) => ({ access: 'tok', me: { capabilities: [] }, data: await load('tok') })); });

describe('question bank page', () => {
  it('requiere sesión con retorno aquí y abre el banco a quien edita el curso', async () => {
    respond({ canUpdate: true, canViewAsEditor: true });
    render(await QuestionBankPage(params));
    expect(m.requireSession).toHaveBeenCalledWith('/courses/c1/questions', expect.any(Function));
    expect(screen.getByText('banco:c1:true:false')).toBeInTheDocument();
    expect(screen.getByRole('navigation', { name: 'Ruta de navegación' })).toHaveTextContent('Banco de preguntas');
  });

  it('con el periodo cerrado se ve de solo lectura', async () => {
    respond({ canUpdate: false, canViewAsEditor: true, readOnly: true }, course({ readOnly: true }));
    render(await QuestionBankPage(params));
    expect(screen.getByText('banco:c1:false:true')).toBeInTheDocument();
  });

  it('quien no edita el curso ve el acceso denegado', async () => {
    respond({ canUpdate: false, canViewAsEditor: false, canGrade: true });
    await expect(QuestionBankPage(params)).rejects.toThrow('NEXT_REDIRECT:/forbidden');
  });

  it('es un 404 si el curso o el acceso no se pueden leer', async () => {
    respond({ canUpdate: true, canViewAsEditor: true }, null);
    await expect(QuestionBankPage(params)).rejects.toThrow('NEXT_NOT_FOUND');
    respond(null);
    await expect(QuestionBankPage(params)).rejects.toThrow('NEXT_NOT_FOUND');
  });
});
