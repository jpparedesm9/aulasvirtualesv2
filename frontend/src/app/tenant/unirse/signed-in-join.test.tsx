import { useRouter } from 'next/navigation';
import { renderWithProviders as render, screen, userEvent } from '@/test/render';
import { SignedInJoin } from './signed-in-join';

describe('SignedInJoin', () => {
  afterEach(() => vi.restoreAllMocks());

  it('goes to PayPal for a paid membership', async () => {
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json({ subscriptionId: 's1', approvalUrl: 'https://paypal.test/approve/2', confirmationSent: false }));
    const navigate = vi.fn();
    render(<SignedInJoin name="Ana" free={false} navigate={navigate} />);
    expect(screen.getByText('Estás conectado como Ana.')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Continuar a PayPal' }));
    await vi.waitFor(() => expect(navigate).toHaveBeenCalledWith('https://paypal.test/approve/2'));
  });

  it('a free membership is active at once and opens my membership', async () => {
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json({ subscriptionId: 's1', approvalUrl: null, confirmationSent: false }));
    render(<SignedInJoin name="Ana" free />);
    await userEvent.click(screen.getByRole('button', { name: 'Crear mi cuenta' }));
    await vi.waitFor(() => expect(useRouter().push).toHaveBeenCalledWith('/profile/membership'));
  });

  it('paypalDefaultUnchangedWhenPagoPluxDisabled: one PayPal action and an empty body', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json({ subscriptionId: 's1', approvalUrl: 'https://paypal.test/approve/3', confirmationSent: false, payUrl: null }));
    const navigate = vi.fn();
    const checkout = vi.fn();
    render(<SignedInJoin name="Ana" free={false} pagoPluxEnabled={false} navigate={navigate} checkout={checkout} />);
    expect(screen.queryByRole('button', { name: /PagoPlux/ })).toBeNull();
    await userEvent.click(screen.getByRole('button', { name: 'Continuar a PayPal' }));
    await vi.waitFor(() => expect(navigate).toHaveBeenCalledWith('https://paypal.test/approve/3'));
    expect((spy.mock.calls[0]![1] as RequestInit).body).toBe(JSON.stringify({}));
    expect(checkout).not.toHaveBeenCalled();
  });

  describe('con PagoPlux activo', () => {
    const PAY_URL = '/pagar?purpose=MEMBERSHIP&ref=s1&return=%2Funirse%2Fretorno%3Fsub%3D0a1b2c3d-0000-4000-8000-000000000001';
    const reply = (over: Record<string, unknown>) => Response.json({ subscriptionId: 's1', approvalUrl: null, confirmationSent: false, payUrl: null, ...over });
    const problem = (status: number, code: string) => new Response(JSON.stringify({ status, code, detail: code }), { status, headers: { 'content-type': 'application/problem+json' } });

    it('offers both actions, PagoPlux first and primary', () => {
      render(<SignedInJoin name="Ana" free={false} pagoPluxEnabled />);
      expect(screen.getAllByRole('button').map((b) => b.textContent)).toEqual(['Pagar con PagoPlux', 'Pagar con PayPal']);
      expect(screen.getByRole('button', { name: 'Pagar con PagoPlux' })).toHaveAttribute('data-variant', 'primary');
    });

    it('choosingPagoPluxSendsProviderAndFollowsPayUrl', async () => {
      const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(reply({ payUrl: PAY_URL }));
      const navigate = vi.fn();
      const checkout = vi.fn();
      render(<SignedInJoin name="Ana" free={false} pagoPluxEnabled navigate={navigate} checkout={checkout} />);
      await userEvent.click(screen.getByRole('button', { name: 'Pagar con PagoPlux' }));
      await vi.waitFor(() => expect(checkout).toHaveBeenCalledWith(PAY_URL));
      expect(spy.mock.calls[0]![0]).toBe('/bff/tenant/membership/join');
      expect((spy.mock.calls[0]![1] as RequestInit).body).toBe(JSON.stringify({ provider: 'PAGOPLUX' }));
      expect(navigate).not.toHaveBeenCalled();
    });

    it('choosing PayPal sends PAYPAL explicitly and follows the approval URL', async () => {
      const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(reply({ approvalUrl: 'https://paypal.test/approve/4' }));
      const navigate = vi.fn();
      const checkout = vi.fn();
      render(<SignedInJoin name="Ana" free={false} pagoPluxEnabled navigate={navigate} checkout={checkout} />);
      await userEvent.click(screen.getByRole('button', { name: 'Pagar con PayPal' }));
      await vi.waitFor(() => expect(navigate).toHaveBeenCalledWith('https://paypal.test/approve/4'));
      expect((spy.mock.calls[0]![1] as RequestInit).body).toBe(JSON.stringify({ provider: 'PAYPAL' }));
      expect(checkout).not.toHaveBeenCalled();
    });

    it('a resumed sign-up that answers only with payUrl is followed even when PayPal was chosen', async () => {
      vi.spyOn(globalThis, 'fetch').mockResolvedValue(reply({ payUrl: PAY_URL }));
      const navigate = vi.fn();
      const checkout = vi.fn();
      render(<SignedInJoin name="Ana" free={false} pagoPluxEnabled navigate={navigate} checkout={checkout} />);
      await userEvent.click(screen.getByRole('button', { name: 'Pagar con PayPal' }));
      await vi.waitFor(() => expect(checkout).toHaveBeenCalledWith(PAY_URL));
      expect(navigate).not.toHaveBeenCalled();
    });

    it('a free membership keeps the single free action, sends no provider and opens my membership', async () => {
      const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(reply({}));
      render(<SignedInJoin name="Ana" free pagoPluxEnabled />);
      expect(screen.queryByRole('button', { name: /Pagar con/ })).toBeNull();
      await userEvent.click(screen.getByRole('button', { name: 'Crear mi cuenta' }));
      await vi.waitFor(() => expect(useRouter().push).toHaveBeenCalledWith('/profile/membership'));
      expect((spy.mock.calls[0]![1] as RequestInit).body).toBe(JSON.stringify({}));
    });

    it('youngSignUpConflictShowsFriendlyMessage: the 15-minute conflict after choosing PagoPlux explains what to do and links to my membership', async () => {
      vi.spyOn(globalThis, 'fetch').mockResolvedValue(problem(409, 'BILLING_STATE'));
      render(<SignedInJoin name="Ana" free={false} pagoPluxEnabled navigate={vi.fn()} checkout={vi.fn()} />);
      await userEvent.click(screen.getByRole('button', { name: 'Pagar con PagoPlux' }));
      const alert = await screen.findByRole('alert');
      expect(alert).toHaveTextContent('Ya tienes un alta en curso');
      expect(alert).toHaveTextContent('termina el pago de PayPal o espera unos minutos');
      expect(screen.getByRole('link', { name: 'Ver mi membresía' })).toHaveAttribute('href', '/profile/membership');
    });

    it('the usual «ya tienes una membresía» message stays for the PayPal choice', async () => {
      vi.spyOn(globalThis, 'fetch').mockResolvedValue(problem(409, 'BILLING_STATE'));
      render(<SignedInJoin name="Ana" free={false} pagoPluxEnabled navigate={vi.fn()} checkout={vi.fn()} />);
      await userEvent.click(screen.getByRole('button', { name: 'Pagar con PayPal' }));
      expect(await screen.findByRole('alert')).toHaveTextContent('Ya tienes una membresía en esta institución.');
    });
  });
});

describe('SignedInJoin · medios que ofrece la plataforma (paypalConfigured + pagoPluxEnabled)', () => {
  const PAY_URL = '/pagar?purpose=MEMBERSHIP&ref=s1&return=%2Funirse%2Fretorno%3Fsub%3D0a1b2c3d-0000-4000-8000-000000000001';
  const reply = (over: Record<string, unknown>) => Response.json({ subscriptionId: 's1', approvalUrl: null, confirmationSent: false, payUrl: null, ...over });
  const problem = (status: number, code: string) => new Response(JSON.stringify({ status, code, detail: code }), { status, headers: { 'content-type': 'application/problem+json' } });
  afterEach(() => vi.restoreAllMocks());

  it('paypalOnlyPlatformUnchanged: one PayPal action, today’s note and an empty body', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(reply({ approvalUrl: 'https://paypal.test/approve/5' }));
    const navigate = vi.fn();
    render(<SignedInJoin name="Ana" free={false} pagoPluxEnabled={false} paypalConfigured navigate={navigate} checkout={vi.fn()} />);
    expect(screen.queryByRole('button', { name: /PagoPlux/ })).toBeNull();
    await userEvent.click(screen.getByRole('button', { name: 'Continuar a PayPal' }));
    await vi.waitFor(() => expect(navigate).toHaveBeenCalledWith('https://paypal.test/approve/5'));
    expect((spy.mock.calls[0]![1] as RequestInit).body).toBe(JSON.stringify({}));
  });

  it('bothProvidersShowTwoActions', () => {
    render(<SignedInJoin name="Ana" free={false} pagoPluxEnabled paypalConfigured />);
    expect(screen.getAllByRole('button', { name: /^Pagar con/ }).map((b) => b.textContent)).toEqual(['Pagar con PagoPlux', 'Pagar con PayPal']);
    expect(screen.getByRole('button', { name: 'Pagar con PagoPlux' })).toHaveAttribute('data-variant', 'primary');
  });

  it('pagoPluxOnlyPlatformSendsProviderExplicitly: a single action that posts provider PAGOPLUX and follows payUrl', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(reply({ payUrl: PAY_URL }));
    const navigate = vi.fn();
    const checkout = vi.fn();
    render(<SignedInJoin name="Ana" free={false} pagoPluxEnabled paypalConfigured={false} navigate={navigate} checkout={checkout} />);
    expect(screen.getAllByRole('button', { name: /^Pagar con|PayPal/ }).map((b) => b.textContent)).toEqual(['Pagar con PagoPlux']);
    expect(screen.queryByText(/PayPal/)).toBeNull();
    await userEvent.click(screen.getByRole('button', { name: 'Pagar con PagoPlux' }));
    await vi.waitFor(() => expect(checkout).toHaveBeenCalledWith(PAY_URL));
    expect((spy.mock.calls[0]![1] as RequestInit).body).toBe(JSON.stringify({ provider: 'PAGOPLUX' }));
    expect(navigate).not.toHaveBeenCalled();
  });

  it('neither provider keeps today’s single PayPal action', () => {
    render(<SignedInJoin name="Ana" free={false} pagoPluxEnabled={false} paypalConfigured={false} />);
    expect(screen.getByRole('button', { name: 'Continuar a PayPal' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /PagoPlux/ })).toBeNull();
  });

  it('a free membership on a PagoPlux-only platform keeps the free action and sends no provider', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(reply({}));
    render(<SignedInJoin name="Ana" free pagoPluxEnabled paypalConfigured={false} />);
    expect(screen.queryByRole('button', { name: /Pagar con/ })).toBeNull();
    await userEvent.click(screen.getByRole('button', { name: 'Crear mi cuenta' }));
    await vi.waitFor(() => expect(useRouter().push).toHaveBeenCalledWith('/profile/membership'));
    expect((spy.mock.calls[0]![1] as RequestInit).body).toBe(JSON.stringify({}));
  });

  it('PAYPAL_NOT_CONFIGURED after choosing PayPal shows the same «PayPal no está disponible» message as the public form', async () => {
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(problem(503, 'PAYPAL_NOT_CONFIGURED'));
    render(<SignedInJoin name="Ana" free={false} pagoPluxEnabled paypalConfigured navigate={vi.fn()} checkout={vi.fn()} />);
    await userEvent.click(screen.getByRole('button', { name: 'Pagar con PayPal' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('PayPal no está disponible en esta institución. Paga con PagoPlux.');
  });

  it('PAYPAL_NOT_CONFIGURED without PagoPlux keeps today’s generic message', async () => {
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(problem(503, 'PAYPAL_NOT_CONFIGURED'));
    render(<SignedInJoin name="Ana" free={false} navigate={vi.fn()} checkout={vi.fn()} />);
    await userEvent.click(screen.getByRole('button', { name: 'Continuar a PayPal' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('Algo ha fallado. Inténtalo de nuevo.');
  });
});
