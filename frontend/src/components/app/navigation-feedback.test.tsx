import { beginNavigation } from '@/lib/nav/pending';
import { act, renderWithProviders as render, screen } from '@/test/render';
import { CloudLoader } from './cloud-loader';
import { NavigationFeedback } from './navigation-feedback';

const cloud = (label: string) => <CloudLoader label={label} />;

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

  it('with the cloud indicator (landing and access screens) shows the centred cloud from 400 ms instead of the bar', () => {
    render(<NavigationFeedback skeleton={false} indicator={cloud}><h1>Entrar</h1></NavigationFeedback>);
    const end = start();
    wait(399);
    expect(screen.queryByTestId('nav-cloud')).toBeNull();               // una navegación rápida nunca la enseña
    wait(1);
    expect(screen.getByTestId('nav-cloud')).toBeInTheDocument();
    expect(screen.getByRole('status')).toHaveTextContent('Cargando…');
    expect(screen.queryByTestId('nav-progress')).toBeNull();
    expect(screen.getByRole('heading', { name: 'Entrar' })).toBeInTheDocument();   // la página sigue montada debajo
    wait(5000);
    expect(screen.queryByTestId('nav-skeleton')).toBeNull();
    act(() => end());
    expect(screen.queryByTestId('nav-cloud')).toBeNull();
  });

  it('keeps the animation off for people who ask for reduced motion', () => {
    render(<NavigationFeedback skeleton={false} indicator={cloud}><h1>Entrar</h1></NavigationFeedback>);
    const end = start();
    wait(400);
    expect(screen.getByTestId('nav-cloud').querySelector('svg')).toHaveClass('animate-cloud-float', 'motion-reduce:animate-none');
    act(() => end());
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
