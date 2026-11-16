import * as navigation from 'next/navigation';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen } from '@/test/render';
import { SaveStatus } from './save-status';

describe('SaveStatus', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('con la sesión caída ofrece volver a entrar al mismo intento, sin pasar por «Cerrar sesión»', async () => {
    vi.spyOn(navigation, 'usePathname').mockReturnValue('/courses/c1/quizzes/z1/attempt/at1');
    const { container } = render(<SaveStatus state="auth" />);
    expect(screen.getAllByText(/Tu sesión expiró/).length).toBeGreaterThan(0);
    const link = screen.getByRole('link', { name: 'Volver a entrar' });
    expect(link).toHaveAttribute('href', '/login?next=%2Fcourses%2Fc1%2Fquizzes%2Fz1%2Fattempt%2Fat1');
    await expectNoA11yViolations(container);
  });

  it('sin problema de sesión no hay enlace', () => {
    render(<SaveStatus state="unsaved" />);
    expect(screen.queryByRole('link', { name: 'Volver a entrar' })).toBeNull();
  });
});
