import en from '../../../../../messages/en.json';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen } from '@/test/render';
import { ReturnView } from './return-view';

/** La respuesta de `/return` lleva la fuente de la fila (`source`); por defecto la de PayPal, que es la que describen las pruebas de siempre. */
const reply = (status: string, accountReady: boolean, source = 'PAYPAL') => Response.json({ status, accountReady, source });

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

  it('a cancelled PayPal subscription says an eventual charge is refunded automatically, promises no deadline and still offers to try again', async () => {
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(reply('CANCELLED', false, 'PAYPAL'));
    render(<ReturnView subscriptionId="s1" pollMs={1} pollMaxMs={3} />);
    const alert = await screen.findByRole('alert');
    expect(alert).toHaveTextContent(
      'La suscripción no se completó en PayPal. Si PayPal llegó a cobrarte algo, el importe se te reembolsará automáticamente; revisa el estado en tu cuenta de PayPal antes de intentarlo de nuevo.',
    );
    expect(alert.textContent).not.toMatch(/\d|hora|día|minuto|plazo|inmediat/i);
    expect(screen.getByRole('link', { name: 'Intentarlo de nuevo' })).toHaveAttribute('href', '/unirse');
  });

  it('the English wording says the same thing (a charge is refunded automatically, no deadline)', () => {
    expect(en.membership.return.failed).toBe(
      'The subscription was not completed in PayPal. If PayPal did charge you anything, the amount will be refunded automatically; check the status in your PayPal account before trying again.',
    );
    expect(en.membership.return.failed).not.toMatch(/\d|hour|day|minute|deadline|immediate/i);
  });

  describe('fila PagoPlux (la activa el aviso del pagador de forma asíncrona)', () => {
    it('pagoPluxRowPollsUntilActive: keeps asking while PENDING, then offers to sign in, and never names PayPal', async () => {
      const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValueOnce(reply('PENDING', false, 'PAGOPLUX')).mockResolvedValueOnce(reply('PENDING', false, 'PAGOPLUX')).mockResolvedValue(reply('ACTIVE', true, 'PAGOPLUX'));
      const { container } = render(<ReturnView subscriptionId="s1" pollMs={1} pollMaxMs={50} />);
      expect(screen.getByRole('status')).toHaveTextContent('Comprobando el pago…');
      expect(container).not.toHaveTextContent('PayPal');
      expect(await screen.findByRole('link', { name: 'Iniciar sesión' })).toHaveAttribute('href', '/login');
      expect(spy.mock.calls.length).toBeGreaterThanOrEqual(3);
      expect(spy.mock.calls.every(([url]) => url === '/bff/public/membership/return')).toBe(true);
      expect(container).not.toHaveTextContent('PayPal');
      await expectNoA11yViolations(container);
    });

    it('stops after the wait with a neutral message and lets the person check again', async () => {
      vi.spyOn(globalThis, 'fetch').mockImplementation(async () => reply('PENDING', false, 'PAGOPLUX'));
      const { container } = render(<ReturnView subscriptionId="s1" pollMs={1} pollMaxMs={3} />);
      expect(await screen.findByText('Aún no recibimos la confirmación del pago. Suele tardar unos segundos.')).toBeInTheDocument();
      expect(screen.getByRole('button', { name: 'Reintentar' })).toBeInTheDocument();
      expect(container).not.toHaveTextContent('PayPal');
    });

    it('a closed row invites to try again without naming PayPal', async () => {
      vi.spyOn(globalThis, 'fetch').mockResolvedValue(reply('EXPIRED', false, 'PAGOPLUX'));
      render(<ReturnView subscriptionId="s1" pollMs={1} pollMaxMs={3} />);
      expect(await screen.findByRole('alert')).toHaveTextContent('El pago no se completó.');
      expect(screen.getByRole('alert')).not.toHaveTextContent('PayPal');
      expect(screen.getByRole('link', { name: 'Intentarlo de nuevo' })).toHaveAttribute('href', '/unirse');
    });

    it('returnViewUsesTheServerSource: PayPal copy only for a PAYPAL row, neutral copy for PAGOPLUX, FREE, MANUAL or no source', async () => {
      const cases: [string | undefined, string][] = [
        ['PAYPAL', 'PayPal aún no confirma el pago. Suele tardar unos segundos.'],
        ['PAGOPLUX', 'Aún no recibimos la confirmación del pago. Suele tardar unos segundos.'],
        ['FREE', 'Aún no recibimos la confirmación del pago. Suele tardar unos segundos.'],
        ['MANUAL', 'Aún no recibimos la confirmación del pago. Suele tardar unos segundos.'],
        [undefined, 'Aún no recibimos la confirmación del pago. Suele tardar unos segundos.'],
      ];
      for (const [source, text] of cases) {
        vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json({ status: 'PENDING', accountReady: false, ...(source ? { source } : {}) }));
        const { unmount } = render(<ReturnView subscriptionId="s1" pollMs={1} pollMaxMs={3} />);
        expect(await screen.findByText(text)).toBeInTheDocument();
        unmount();
        vi.restoreAllMocks();
      }
    });

    it('returnViewUsesTheServerSource: the failure copy follows the source too', async () => {
      vi.spyOn(globalThis, 'fetch').mockResolvedValue(reply('CANCELLED', false, 'PAYPAL'));
      const { unmount } = render(<ReturnView subscriptionId="s1" pollMs={1} pollMaxMs={3} />);
      expect(await screen.findByRole('alert')).toHaveTextContent('La suscripción no se completó en PayPal.');
      unmount();
      vi.restoreAllMocks();
      vi.spyOn(globalThis, 'fetch').mockResolvedValue(reply('CANCELLED', false, 'PAGOPLUX'));
      render(<ReturnView subscriptionId="s1" pollMs={1} pollMaxMs={3} />);
      expect(await screen.findByRole('alert')).toHaveTextContent('El pago no se completó.');
    });

    it('before the first answer the wording is neutral; a retry after a PayPal answer says PayPal', async () => {
      let release!: () => void;
      const gate = new Promise<void>((r) => { release = r; });
      vi.spyOn(globalThis, 'fetch').mockImplementation(async () => { await gate; return reply('PENDING', false, 'PAYPAL'); });
      const { container } = render(<ReturnView subscriptionId="s1" pollMs={1} pollMaxMs={3} />);
      expect(screen.getByRole('status')).toHaveTextContent('Comprobando el pago…');
      expect(container).not.toHaveTextContent('PayPal');
      release();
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
