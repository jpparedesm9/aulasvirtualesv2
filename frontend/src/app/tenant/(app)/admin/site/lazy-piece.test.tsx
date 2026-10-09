import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { lazyPiece } from './lazy-piece';

describe('lazyPiece', () => {
  it('shows an accessible loading status, then the component', async () => {
    let release: (c: (p: { name: string }) => React.ReactNode) => void = () => {};
    const Piece = lazyPiece<{ name: string }>(() => new Promise((r) => { release = r; }));
    render(<Piece name="Ana" />);
    expect(screen.getByRole('status')).toHaveTextContent('Cargando…');
    release(({ name }) => <p>Hola {name}</p>);
    expect(await screen.findByText('Hola Ana')).toBeInTheDocument();
    expect(screen.queryByRole('status')).toBeNull();
  });

  it('shows an error with Reintentar when the chunk fails, and loads it on retry', async () => {
    let attempts = 0;
    const Piece = lazyPiece<object>(async () => {
      attempts++;
      if (attempts === 1) throw new Error('ChunkLoadError');
      const Loaded = () => <p>Cargado</p>;
      return Loaded;
    });
    vi.spyOn(console, 'error').mockImplementation(() => {});
    render(<Piece />);
    expect(await screen.findByRole('alert')).toHaveTextContent('No se pudo cargar esta parte del editor.');
    await userEvent.click(screen.getByRole('button', { name: 'Reintentar' }));
    await waitFor(() => expect(screen.getByText('Cargado')).toBeInTheDocument());
    expect(attempts).toBe(2);
  });
});
