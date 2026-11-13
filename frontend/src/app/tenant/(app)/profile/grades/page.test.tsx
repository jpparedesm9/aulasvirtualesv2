import { createTranslator } from 'next-intl';
import es from '../../../../../../messages/es.json';
import { renderWithProviders as render, screen } from '@/test/render';
import MyGradesPage from './page';

vi.mock('server-only', () => ({}));
const mocks = vi.hoisted(() => ({ requireSession: vi.fn() }));
vi.mock('@/lib/auth/server', () => ({ requireSession: mocks.requireSession }));
vi.mock('next-intl/server', () => ({ getTranslations: async (namespace: string) => createTranslator({ locale: 'es', messages: es, namespace } as never) }));
vi.mock('./my-courses-grades', () => ({ MyCoursesGrades: () => <p>lista de cursos</p> }));

describe('/profile/grades', () => {
  it('exige sesión en su ruta y pinta «Mis notas» con la lista de cursos', async () => {
    mocks.requireSession.mockResolvedValue({ me: {} });
    render(await MyGradesPage());
    expect(mocks.requireSession).toHaveBeenCalledWith('/profile/grades');
    expect(screen.getByRole('heading', { level: 1, name: 'Mis notas' })).toBeInTheDocument();
    expect(screen.getByText('lista de cursos')).toBeInTheDocument();
  });
});
