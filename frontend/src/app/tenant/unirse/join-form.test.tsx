import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent } from '@/test/render';
import { JoinForm } from './join-form';

const problem = (status: number, code: string) => new Response(JSON.stringify({ status, code, detail: code }), { status, headers: { 'content-type': 'application/problem+json' } });

async function fill() {
  await userEvent.type(screen.getByLabelText(/Nombre completo/), 'Ana Pérez');
  await userEvent.type(screen.getByLabelText(/Correo electrónico/), 'ana@x.test');
  await userEvent.type(screen.getByLabelText(/^Contraseña/), 'ClaveSocia123');
}

describe('JoinForm', () => {
  afterEach(() => vi.restoreAllMocks());

  it('a paid membership sends the visitor to the PayPal approval page', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json({ subscriptionId: 's1', approvalUrl: 'https://paypal.test/approve/1', confirmationSent: false }));
    const navigate = vi.fn();
    render(<JoinForm free={false} navigate={navigate} />);
    await fill();
    await userEvent.click(screen.getByRole('button', { name: 'Continuar a PayPal' }));
    await vi.waitFor(() => expect(navigate).toHaveBeenCalledWith('https://paypal.test/approve/1'));
    const [url, init] = spy.mock.calls[0]!;
    expect(url).toBe('/bff/public/membership/join');
    expect(JSON.parse(String(init?.body))).toEqual({ displayName: 'Ana Pérez', email: 'ana@x.test', password: 'ClaveSocia123', locale: 'es' });
  });

  it('a free membership asks to check the email', async () => {
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json({ subscriptionId: 's1', approvalUrl: null, confirmationSent: true }));
    render(<JoinForm free />);
    await fill();
    await userEvent.click(screen.getByRole('button', { name: 'Crear mi cuenta' }));
    expect(await screen.findByRole('status')).toHaveTextContent('Revisa tu correo');
  });

  it('an existing account offers to sign in', async () => {
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(problem(409, 'MEMBERSHIP_EXISTS'));
    render(<JoinForm free={false} navigate={vi.fn()} />);
    await fill();
    await userEvent.click(screen.getByRole('button', { name: 'Continuar a PayPal' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('Ya tienes una cuenta en esta institución.');
    expect(screen.getByRole('link', { name: 'Iniciar sesión' })).toHaveAttribute('href', '/login');
  });

  it('validates locally without calling the backend', async () => {
    const spy = vi.spyOn(globalThis, 'fetch');
    render(<JoinForm free />);
    await userEvent.type(screen.getByLabelText(/Correo electrónico/), 'no-es-correo');
    await userEvent.click(screen.getByRole('button', { name: 'Crear mi cuenta' }));
    expect(await screen.findByText('Introduce un correo válido')).toBeInTheDocument();
    expect(spy).not.toHaveBeenCalled();
  });

  it('has no axe violations', async () => {
    const { container } = render(<main><JoinForm free={false} /></main>);
    await expectNoA11yViolations(container);
  });

  it('paypalDefaultUnchangedWhenPagoPluxDisabled: one PayPal action and no provider in the body', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json({ subscriptionId: 's1', approvalUrl: 'https://paypal.test/approve/1', confirmationSent: false, payUrl: null }));
    const navigate = vi.fn();
    const checkout = vi.fn();
    render(<JoinForm free={false} pagoPluxEnabled={false} navigate={navigate} checkout={checkout} />);
    expect(screen.queryByRole('button', { name: /PagoPlux/ })).toBeNull();
    await fill();
    await userEvent.click(screen.getByRole('button', { name: 'Continuar a PayPal' }));
    await vi.waitFor(() => expect(navigate).toHaveBeenCalledWith('https://paypal.test/approve/1'));
    expect(Object.keys(JSON.parse(String(spy.mock.calls[0]![1]?.body)))).not.toContain('provider');
    expect(checkout).not.toHaveBeenCalled();
  });

  describe('con PagoPlux activo', () => {
    const PAY_URL = '/pagar?purpose=MEMBERSHIP&ref=s1&return=%2Funirse%2Fretorno%3Fsub%3D0a1b2c3d-0000-4000-8000-000000000001';
    const reply = (over: Record<string, unknown>) => Response.json({ subscriptionId: 's1', approvalUrl: null, confirmationSent: false, payUrl: null, ...over });
    const bodyOf = (spy: { mock: { calls: unknown[][] } }) => JSON.parse(String((spy.mock.calls[0]![1] as RequestInit).body)) as Record<string, unknown>;

    it('offers both actions, PagoPlux first and primary', async () => {
      const { container } = render(<main><JoinForm free={false} pagoPluxEnabled /></main>);
      const buttons = screen.getAllByRole('button', { name: /^Pagar con/ }).map((b) => b.textContent);
      expect(buttons).toEqual(['Pagar con PagoPlux', 'Pagar con PayPal']);
      expect(screen.getByRole('button', { name: 'Pagar con PagoPlux' })).toHaveAttribute('data-variant', 'primary');
      expect(screen.getByRole('button', { name: 'Pagar con PayPal' })).toHaveAttribute('data-variant', 'secondary');
      expect(screen.queryByRole('button', { name: 'Continuar a PayPal' })).toBeNull();
      await expectNoA11yViolations(container);
    });

    it('choosingPagoPluxSendsProviderAndFollowsPayUrl', async () => {
      const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(reply({ payUrl: PAY_URL }));
      const navigate = vi.fn();
      const checkout = vi.fn();
      render(<JoinForm free={false} pagoPluxEnabled navigate={navigate} checkout={checkout} />);
      await fill();
      await userEvent.click(screen.getByRole('button', { name: 'Pagar con PagoPlux' }));
      await vi.waitFor(() => expect(checkout).toHaveBeenCalledWith(PAY_URL));
      expect(bodyOf(spy)).toEqual({ displayName: 'Ana Pérez', email: 'ana@x.test', password: 'ClaveSocia123', locale: 'es', provider: 'PAGOPLUX' });
      expect(navigate).not.toHaveBeenCalled();
    });

    it('choosing PayPal sends PAYPAL explicitly and follows the approval URL', async () => {
      const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(reply({ approvalUrl: 'https://paypal.test/approve/1' }));
      const navigate = vi.fn();
      const checkout = vi.fn();
      render(<JoinForm free={false} pagoPluxEnabled navigate={navigate} checkout={checkout} />);
      await fill();
      await userEvent.click(screen.getByRole('button', { name: 'Pagar con PayPal' }));
      await vi.waitFor(() => expect(navigate).toHaveBeenCalledWith('https://paypal.test/approve/1'));
      expect(bodyOf(spy).provider).toBe('PAYPAL');
      expect(checkout).not.toHaveBeenCalled();
    });

    it('a resumed sign-up that answers only with payUrl is followed even when PayPal was chosen', async () => {
      vi.spyOn(globalThis, 'fetch').mockResolvedValue(reply({ payUrl: PAY_URL }));
      const navigate = vi.fn();
      const checkout = vi.fn();
      render(<JoinForm free={false} pagoPluxEnabled navigate={navigate} checkout={checkout} />);
      await fill();
      await userEvent.click(screen.getByRole('button', { name: 'Pagar con PayPal' }));
      await vi.waitFor(() => expect(checkout).toHaveBeenCalledWith(PAY_URL));
      expect(navigate).not.toHaveBeenCalled();
    });

    it('an answer with neither URL keeps the usual error and navigates nowhere', async () => {
      vi.spyOn(globalThis, 'fetch').mockResolvedValue(reply({}));
      const navigate = vi.fn();
      const checkout = vi.fn();
      render(<JoinForm free={false} pagoPluxEnabled navigate={navigate} checkout={checkout} />);
      await fill();
      await userEvent.click(screen.getByRole('button', { name: 'Pagar con PagoPlux' }));
      expect(await screen.findByRole('alert')).toBeInTheDocument();
      expect(navigate).not.toHaveBeenCalled();
      expect(checkout).not.toHaveBeenCalled();
    });

    it('a free membership keeps the single free action and sends no provider', async () => {
      const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(reply({ confirmationSent: true }));
      render(<JoinForm free pagoPluxEnabled />);
      expect(screen.queryByRole('button', { name: /Pagar con/ })).toBeNull();
      await fill();
      await userEvent.click(screen.getByRole('button', { name: 'Crear mi cuenta' }));
      expect(await screen.findByRole('status')).toHaveTextContent('Revisa tu correo');
      expect(Object.keys(bodyOf(spy))).not.toContain('provider');
    });

    it('youngSignUpConflictShowsFriendlyMessage: the 15-minute conflict after choosing PagoPlux explains what to do, with the sign-in link', async () => {
      vi.spyOn(globalThis, 'fetch').mockResolvedValue(problem(409, 'MEMBERSHIP_EXISTS'));
      render(<JoinForm free={false} pagoPluxEnabled navigate={vi.fn()} checkout={vi.fn()} />);
      await fill();
      await userEvent.click(screen.getByRole('button', { name: 'Pagar con PagoPlux' }));
      const alert = await screen.findByRole('alert');
      expect(alert).toHaveTextContent('Ya tienes un alta en curso');
      expect(alert).toHaveTextContent('termina el pago de PayPal o espera unos minutos');
      expect(screen.getByRole('link', { name: 'Iniciar sesión' })).toHaveAttribute('href', '/login');
    });

    it('the usual «ya tienes una cuenta» message stays for the PayPal choice', async () => {
      vi.spyOn(globalThis, 'fetch').mockResolvedValue(problem(409, 'MEMBERSHIP_EXISTS'));
      render(<JoinForm free={false} pagoPluxEnabled navigate={vi.fn()} checkout={vi.fn()} />);
      await fill();
      await userEvent.click(screen.getByRole('button', { name: 'Pagar con PayPal' }));
      expect(await screen.findByRole('alert')).toHaveTextContent('Ya tienes una cuenta en esta institución.');
    });

    it('PayPal chosen where PayPal is not configured points to PagoPlux', async () => {
      vi.spyOn(globalThis, 'fetch').mockResolvedValue(problem(503, 'PAYPAL_NOT_CONFIGURED'));
      render(<JoinForm free={false} pagoPluxEnabled navigate={vi.fn()} checkout={vi.fn()} />);
      await fill();
      await userEvent.click(screen.getByRole('button', { name: 'Pagar con PayPal' }));
      expect(await screen.findByRole('alert')).toHaveTextContent('PayPal no está disponible en esta institución. Paga con PagoPlux.');
    });
  });
});

describe('JoinForm · medios que ofrece la plataforma (paypalConfigured + pagoPluxEnabled)', () => {
  const PAY_URL = '/pagar?purpose=MEMBERSHIP&ref=s1&return=%2Funirse%2Fretorno%3Fsub%3D0a1b2c3d-0000-4000-8000-000000000001';
  const reply = (over: Record<string, unknown>) => Response.json({ subscriptionId: 's1', approvalUrl: null, confirmationSent: false, payUrl: null, ...over });
  const bodyOf = (spy: { mock: { calls: unknown[][] } }) => JSON.parse(String((spy.mock.calls[0]![1] as RequestInit).body)) as Record<string, unknown>;
  afterEach(() => vi.restoreAllMocks());

  it('paypalOnlyPlatformUnchanged: one PayPal action, today’s note and no provider in the body', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(reply({ approvalUrl: 'https://paypal.test/approve/1' }));
    const navigate = vi.fn();
    const checkout = vi.fn();
    render(<JoinForm free={false} pagoPluxEnabled={false} paypalConfigured navigate={navigate} checkout={checkout} />);
    expect(screen.queryByRole('button', { name: /PagoPlux/ })).toBeNull();
    expect(screen.getByText('Aprobarás el pago mensual en PayPal y volverás aquí. Puedes cancelar cuando quieras.')).toBeInTheDocument();
    await fill();
    await userEvent.click(screen.getByRole('button', { name: 'Continuar a PayPal' }));
    await vi.waitFor(() => expect(navigate).toHaveBeenCalledWith('https://paypal.test/approve/1'));
    expect(Object.keys(bodyOf(spy))).not.toContain('provider');
    expect(checkout).not.toHaveBeenCalled();
  });

  it('bothProvidersShowTwoActions: PagoPlux primary and PayPal secondary, each sends its own provider', async () => {
    const { container } = render(<main><JoinForm free={false} pagoPluxEnabled paypalConfigured /></main>);
    expect(screen.getAllByRole('button', { name: /^Pagar con/ }).map((b) => b.textContent)).toEqual(['Pagar con PagoPlux', 'Pagar con PayPal']);
    expect(screen.getByRole('button', { name: 'Pagar con PagoPlux' })).toHaveAttribute('data-variant', 'primary');
    expect(screen.getByRole('button', { name: 'Pagar con PayPal' })).toHaveAttribute('data-variant', 'secondary');
    await expectNoA11yViolations(container);
  });

  it('pagoPluxOnlyShowsOneButtonThatSendsProvider: a PagoPlux-only platform has a single action and no PayPal one', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(reply({ payUrl: PAY_URL }));
    const navigate = vi.fn();
    const checkout = vi.fn();
    const { container } = render(<main><JoinForm free={false} pagoPluxEnabled paypalConfigured={false} navigate={navigate} checkout={checkout} /></main>);
    expect(screen.getAllByRole('button', { name: /^Pagar con|PayPal/ }).map((b) => b.textContent)).toEqual(['Pagar con PagoPlux']);
    expect(screen.queryByText(/PayPal/)).toBeNull();
    await expectNoA11yViolations(container);
    await fill();
    await userEvent.click(screen.getByRole('button', { name: 'Pagar con PagoPlux' }));
    await vi.waitFor(() => expect(checkout).toHaveBeenCalledWith(PAY_URL));
    expect(bodyOf(spy)).toEqual({ displayName: 'Ana Pérez', email: 'ana@x.test', password: 'ClaveSocia123', locale: 'es', provider: 'PAGOPLUX' });
    expect(navigate).not.toHaveBeenCalled();
  });

  it('pagoPluxOnlyPlatformSendsProviderExplicitly: also when the form is submitted with Enter', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(reply({ payUrl: PAY_URL }));
    const checkout = vi.fn();
    render(<JoinForm free={false} pagoPluxEnabled paypalConfigured={false} navigate={vi.fn()} checkout={checkout} />);
    await userEvent.type(screen.getByLabelText(/Nombre completo/), 'Ana Pérez');
    await userEvent.type(screen.getByLabelText(/Correo electrónico/), 'ana@x.test');
    await userEvent.type(screen.getByLabelText(/^Contraseña/), 'ClaveSocia123{Enter}');
    await vi.waitFor(() => expect(checkout).toHaveBeenCalledWith(PAY_URL));
    expect(bodyOf(spy).provider).toBe('PAGOPLUX');
  });

  it('a PagoPlux-only platform explains how it works without naming PayPal', () => {
    render(<JoinForm free={false} pagoPluxEnabled paypalConfigured={false} />);
    expect(screen.getByText(/Pagas un mes con PagoPlux/)).toBeInTheDocument();
    expect(screen.queryByText('Aprobarás el pago mensual en PayPal y volverás aquí. Puedes cancelar cuando quieras.')).toBeNull();
  });

  it('neitherProviderKeepsTheExistingHandling: the PayPal button stays and the server error keeps its message', async () => {
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(problem(503, 'PAYPAL_NOT_CONFIGURED'));
    render(<JoinForm free={false} pagoPluxEnabled={false} paypalConfigured={false} navigate={vi.fn()} checkout={vi.fn()} />);
    expect(screen.queryByRole('button', { name: /PagoPlux/ })).toBeNull();
    await fill();
    await userEvent.click(screen.getByRole('button', { name: 'Continuar a PayPal' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('PayPal no respondió. Inténtalo de nuevo en unos minutos.');
  });

  it('a free membership on a PagoPlux-only platform keeps the free action and sends no provider', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(reply({ confirmationSent: true }));
    render(<JoinForm free pagoPluxEnabled paypalConfigured={false} />);
    expect(screen.queryByRole('button', { name: /Pagar con/ })).toBeNull();
    await fill();
    await userEvent.click(screen.getByRole('button', { name: 'Crear mi cuenta' }));
    expect(await screen.findByRole('status')).toHaveTextContent('Revisa tu correo');
    expect(Object.keys(bodyOf(spy))).not.toContain('provider');
  });

  it('the young sign-up conflict also shows its message on a PagoPlux-only platform', async () => {
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(problem(409, 'MEMBERSHIP_EXISTS'));
    render(<JoinForm free={false} pagoPluxEnabled paypalConfigured={false} navigate={vi.fn()} checkout={vi.fn()} />);
    await fill();
    await userEvent.click(screen.getByRole('button', { name: 'Pagar con PagoPlux' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('Ya tienes un alta en curso');
  });
});
