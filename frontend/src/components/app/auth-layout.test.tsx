import { beginNavigation } from '@/lib/nav/pending';
import { act, renderWithProviders as render, screen } from '@/test/render';
import { AuthLayout } from './auth-layout';

describe('AuthLayout', () => {
  beforeEach(() => vi.useFakeTimers());
  afterEach(() => vi.useRealTimers());

  it('shows the navigation bar (never the page skeleton) when leaving a sign-in screen takes long', () => {
    render(<AuthLayout brand={{ name: 'Instituto' }} title="Entrar"><p>formulario</p></AuthLayout>);
    expect(screen.queryByTestId('nav-progress')).toBeNull();
    let end = () => {};
    act(() => { end = beginNavigation(); });
    act(() => { vi.advanceTimersByTime(1500); });
    expect(screen.getByTestId('nav-progress')).toBeInTheDocument();
    expect(screen.queryByTestId('nav-skeleton')).toBeNull();
    expect(screen.getByText('formulario')).toBeInTheDocument();
    act(() => end());
    expect(screen.queryByTestId('nav-progress')).toBeNull();
  });

  it('the brand links to the institution home page', () => {
    render(<AuthLayout brand={{ name: 'Instituto' }} title="Entrar"><p>formulario</p></AuthLayout>);
    expect(screen.getByRole('link', { name: 'Instituto' })).toHaveAttribute('href', '/');
    expect(screen.getByRole('link', { name: 'Instituto' })).toHaveAttribute('title', 'Ir a la página principal');
  });
});
