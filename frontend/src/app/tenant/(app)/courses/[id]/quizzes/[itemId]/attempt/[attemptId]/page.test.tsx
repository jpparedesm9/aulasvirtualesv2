import { renderWithProviders as render, screen } from '@/test/render';
import QuizAttemptPage from './page';

vi.mock('server-only', () => ({}));
const m = vi.hoisted(() => ({ serverApiOrNull: vi.fn(), requireSession: vi.fn() }));
vi.mock('next/navigation', () => ({ notFound: () => { throw new Error('NEXT_NOT_FOUND'); } }));
vi.mock('@/lib/auth/server', () => ({
  requireSession: (...a: unknown[]) => m.requireSession(...a),
  serverApiOrNull: (...a: unknown[]) => m.serverApiOrNull(...a),
}));
vi.mock('./lazy', () => ({
  LazyAttemptView: ({ courseId, itemId, attemptId }: { courseId: string; itemId: string; attemptId: string }) => <p>intento:{courseId}:{itemId}:{attemptId}</p>,
}));

const params = { params: Promise.resolve({ id: 'c1', itemId: 'z1', attemptId: 'at1' }) };

beforeEach(() => { m.serverApiOrNull.mockReset(); m.requireSession.mockReset(); m.requireSession.mockImplementation(async (_path: string, load: (access: string) => Promise<unknown>) => ({ access: 'tok', me: { capabilities: [] }, data: await load('tok') })); });

describe('quiz attempt page', () => {
  it('requiere sesión con retorno aquí, monta el intento y la ruta vuelve al aula', async () => {
    m.serverApiOrNull.mockResolvedValue({ id: 'c1', shortName: 'MAT', fullName: 'Matemática' });
    render(await QuizAttemptPage(params));
    expect(m.requireSession).toHaveBeenCalledWith('/courses/c1/quizzes/z1/attempt/at1', expect.any(Function));
    expect(screen.getByText('intento:c1:z1:at1')).toBeInTheDocument();
    const crumbs = screen.getByRole('navigation', { name: 'Ruta de navegación' });
    expect(crumbs).toHaveTextContent('Intento');
    expect(screen.getByRole('link', { name: 'Aula' })).toHaveAttribute('href', '/courses/c1/learn?item=z1');
  });

  it('es un 404 si el curso no se puede leer', async () => {
    m.serverApiOrNull.mockResolvedValue(null);
    await expect(QuizAttemptPage(params)).rejects.toThrow('NEXT_NOT_FOUND');
  });
});
