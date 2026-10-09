import { beginNavigation } from '@/lib/nav/pending';
import { act, renderWithProviders as render, screen } from '@/test/render';
import { NavigationFeedback } from './navigation-feedback';

describe('NavigationFeedback', () => {
  beforeEach(() => vi.useFakeTimers());
  afterEach(() => vi.useRealTimers());

  const start = () => { let end = () => {}; act(() => { end = beginNavigation(); }); return end; };
  const wait = (ms: number) => act(() => { vi.advanceTimersByTime(ms); });

  it('renders the page as is when nothing is pending', () => {
    render(<NavigationFeedback><h1>Usuarios</h1></NavigationFeedback>);
    expect(screen.getByRole('heading', { name: 'Usuarios' })).toBeInTheDocument();
    expect(screen.queryByTestId('nav-progress')).toBeNull();
    expect(screen.queryByTestId('nav-skeleton')).toBeNull();
  });

  it('shows nothing for a navigation that finishes before the bar delay', () => {
    render(<NavigationFeedback><h1>Usuarios</h1></NavigationFeedback>);
    const end = start();
    wait(399);
    expect(screen.queryByTestId('nav-progress')).toBeNull();
    act(() => end());
    wait(2000);
    expect(screen.queryByTestId('nav-progress')).toBeNull();
    expect(screen.queryByTestId('nav-skeleton')).toBeNull();
  });

  it('shows the progress bar from 400 ms and the skeleton over the old page from 1 s, then clears both', () => {
    render(<NavigationFeedback><h1>Usuarios</h1></NavigationFeedback>);
    const end = start();
    wait(400);
    expect(screen.getByTestId('nav-progress')).toBeInTheDocument();
    expect(screen.getByText('Cargando…')).toBeInTheDocument();          // anuncio para lectores de pantalla
    expect(screen.queryByTestId('nav-skeleton')).toBeNull();
    wait(599);
    expect(screen.queryByTestId('nav-skeleton')).toBeNull();
    wait(1);
    expect(screen.getByTestId('nav-skeleton')).toBeInTheDocument();
    expect(screen.getByRole('heading', { name: 'Usuarios' })).toBeInTheDocument();   // la página anterior no se desmonta
    expect(screen.getByTestId('nav-content')).toHaveAttribute('aria-busy', 'true');
    act(() => end());
    expect(screen.queryByTestId('nav-progress')).toBeNull();
    expect(screen.queryByTestId('nav-skeleton')).toBeNull();
    expect(screen.getByTestId('nav-content')).not.toHaveAttribute('aria-busy');
  });

  it('can skip the skeleton (auth screens) and still show the bar', () => {
    render(<NavigationFeedback skeleton={false}><h1>Entrar</h1></NavigationFeedback>);
    const end = start();
    wait(1500);
    expect(screen.getByTestId('nav-progress')).toBeInTheDocument();
    expect(screen.queryByTestId('nav-skeleton')).toBeNull();
    expect(screen.getByTestId('nav-content')).not.toHaveAttribute('aria-busy');
    act(() => end());
    expect(screen.queryByTestId('nav-progress')).toBeNull();
  });
});
