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
});
