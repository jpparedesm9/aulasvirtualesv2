import { renderWithProviders as render, screen } from '@/test/render';
import { ConfirmView } from './confirm-view';

describe('ConfirmView', () => {
  afterEach(() => vi.restoreAllMocks());

  it('confirms once and offers to sign in', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json({ status: 'ACTIVE', accountReady: true }));
    render(<ConfirmView token="tok" />);
    expect(await screen.findByRole('status')).toHaveTextContent('Cuenta activada');
    expect(screen.getByRole('link', { name: 'Iniciar sesión' })).toHaveAttribute('href', '/login');
    expect(spy).toHaveBeenCalledTimes(1);
    expect(JSON.parse(String(spy.mock.calls[0]![1]?.body))).toEqual({ token: 'tok' });
  });

  it('an invalid link says so', async () => {
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(new Response(JSON.stringify({ status: 401, code: 'TOKEN_INVALID', detail: 'x' }),
      { status: 401, headers: { 'content-type': 'application/problem+json' } }));
    render(<ConfirmView token="bad" />);
    expect(await screen.findByRole('alert')).toHaveTextContent('El enlace no es válido o ya caducó.');
  });

  it('without a token it is invalid at once', async () => {
    const spy = vi.spyOn(globalThis, 'fetch');
    render(<ConfirmView token={null} />);
    expect(await screen.findByRole('alert')).toHaveTextContent('El enlace no es válido o ya caducó.');
    expect(spy).not.toHaveBeenCalled();
  });
});
