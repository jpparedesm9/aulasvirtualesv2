import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen } from '@/test/render';
import { ReturnView } from './return-view';

const reply = (status: string, accountReady: boolean) => Response.json({ status, accountReady });

describe('ReturnView', () => {
  afterEach(() => vi.restoreAllMocks());

  it('polls while PayPal has not confirmed and then offers to sign in', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValueOnce(reply('PENDING', false)).mockResolvedValue(reply('ACTIVE', true));
    const { container } = render(<ReturnView subscriptionId="s1" pollMs={1} pollMaxMs={50} />);
    expect(await screen.findByRole('link', { name: 'Iniciar sesión' })).toHaveAttribute('href', '/login');
    expect(spy.mock.calls[0]![0]).toBe('/bff/public/membership/return');
    expect(spy.mock.calls.length).toBeGreaterThanOrEqual(2);
    await expectNoA11yViolations(container);
  });

  it('stops after the wait and lets the person check again', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => reply('PENDING', false));
    render(<ReturnView subscriptionId="s1" pollMs={1} pollMaxMs={3} />);
    expect(await screen.findByText('PayPal aún no confirma el pago. Suele tardar unos segundos.')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Reintentar' })).toBeInTheDocument();
  });

  it('a cancelled subscription invites to try again', async () => {
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(reply('CANCELLED', false));
    render(<ReturnView subscriptionId="s1" pollMs={1} pollMaxMs={3} />);
    expect(await screen.findByRole('alert')).toHaveTextContent('La suscripción no se completó en PayPal.');
    expect(screen.getByRole('link', { name: 'Intentarlo de nuevo' })).toHaveAttribute('href', '/unirse');
  });

  describe('fila PagoPlux (la activa el aviso del pagador de forma asíncrona)', () => {
    it('pagoPluxRowPollsUntilActive: keeps asking while PENDING, then offers to sign in, and never names PayPal', async () => {
      const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValueOnce(reply('PENDING', false)).mockResolvedValueOnce(reply('PENDING', false)).mockResolvedValue(reply('ACTIVE', true));
      const { container } = render(<ReturnView subscriptionId="s1" provider="PAGOPLUX" pollMs={1} pollMaxMs={50} />);
      expect(screen.getByRole('status')).toHaveTextContent('Comprobando el pago…');
      expect(container).not.toHaveTextContent('PayPal');
      expect(await screen.findByRole('link', { name: 'Iniciar sesión' })).toHaveAttribute('href', '/login');
      expect(spy.mock.calls.length).toBeGreaterThanOrEqual(3);
      expect(spy.mock.calls.every(([url]) => url === '/bff/public/membership/return')).toBe(true);
      expect(container).not.toHaveTextContent('PayPal');
      await expectNoA11yViolations(container);
    });

    it('stops after the wait with a neutral message and lets the person check again', async () => {
      vi.spyOn(globalThis, 'fetch').mockImplementation(async () => reply('PENDING', false));
      const { container } = render(<ReturnView subscriptionId="s1" provider="PAGOPLUX" pollMs={1} pollMaxMs={3} />);
      expect(await screen.findByText('Aún no recibimos la confirmación del pago. Suele tardar unos segundos.')).toBeInTheDocument();
      expect(screen.getByRole('button', { name: 'Reintentar' })).toBeInTheDocument();
      expect(container).not.toHaveTextContent('PayPal');
    });

    it('a closed row invites to try again without naming PayPal', async () => {
      vi.spyOn(globalThis, 'fetch').mockResolvedValue(reply('EXPIRED', false));
      render(<ReturnView subscriptionId="s1" provider="PAGOPLUX" pollMs={1} pollMaxMs={3} />);
      expect(await screen.findByRole('alert')).toHaveTextContent('El pago no se completó.');
      expect(screen.getByRole('alert')).not.toHaveTextContent('PayPal');
      expect(screen.getByRole('link', { name: 'Intentarlo de nuevo' })).toHaveAttribute('href', '/unirse');
    });

    it('the PayPal copy stays when the provider is PayPal or unknown', async () => {
      vi.spyOn(globalThis, 'fetch').mockImplementation(async () => reply('PENDING', false));
      render(<ReturnView subscriptionId="s1" provider="PAYPAL" pollMs={1} pollMaxMs={3} />);
      expect(await screen.findByText('PayPal aún no confirma el pago. Suele tardar unos segundos.')).toBeInTheDocument();
    });
  });

  it('without an id there is nothing to check', async () => {
    const spy = vi.spyOn(globalThis, 'fetch');
    render(<ReturnView subscriptionId={null} />);
    expect(await screen.findByRole('alert')).toHaveTextContent('No pudimos comprobar el pago.');
    expect(spy).not.toHaveBeenCalled();
  });
});
