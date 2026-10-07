import { ForgotForm } from './forgot-form';
import { renderWithProviders as render, screen, userEvent } from '@/test/render';

const problem = (status: number, code: string) => new Response(JSON.stringify({ status, code, detail: 'x' }), { status, headers: { 'content-type': 'application/problem+json' } });

describe('ForgotForm', () => {
  beforeEach(() => { vi.restoreAllMocks(); });

  it('shows the neutral confirmation after a 202', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(new Response(null, { status: 202 }));
    render(<ForgotForm />);
    await userEvent.type(screen.getByLabelText(/Correo/), 'ana@x.test');
    await userEvent.click(screen.getByRole('button', { name: 'Enviar enlace' }));
    expect(await screen.findByRole('status')).toHaveTextContent('Si el correo existe, recibirás un enlace en unos minutos.');
    const [url, init] = spy.mock.calls[0]!;
    expect(url).toBe('/bff/auth/password-reset/request');
    expect(init?.body).toBe('{"email":"ana@x.test"}');
  });

  it('shows the rate-limit message', async () => {
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(problem(429, 'RATE_LIMITED'));
    render(<ForgotForm />);
    await userEvent.type(screen.getByLabelText(/Correo/), 'ana@x.test');
    await userEvent.click(screen.getByRole('button', { name: 'Enviar enlace' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('Demasiados intentos. Espera un minuto.');
  });

  it('validates the email locally', async () => {
    const spy = vi.spyOn(globalThis, 'fetch');
    render(<ForgotForm />);
    await userEvent.type(screen.getByLabelText(/Correo/), 'no-es-correo');
    await userEvent.click(screen.getByRole('button', { name: 'Enviar enlace' }));
    expect(await screen.findByText('Introduce un correo válido')).toBeInTheDocument();
    expect(spy).not.toHaveBeenCalled();
  });
});
