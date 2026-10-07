import { ResetForm } from './reset-form';
import { renderWithProviders as render, screen, userEvent } from '@/test/render';

const problem = (status: number, code: string, detail = 'detalle') => new Response(JSON.stringify({ status, code, detail }), { status, headers: { 'content-type': 'application/problem+json' } });

async function submit(newPassword: string, confirm = newPassword) {
  await userEvent.type(screen.getByLabelText(/^Nueva contraseña/), newPassword);
  await userEvent.type(screen.getByLabelText(/^Repite la contraseña/), confirm);
  await userEvent.click(screen.getByRole('button', { name: 'Cambiar contraseña' }));
}

describe('ResetForm', () => {
  beforeEach(() => { vi.restoreAllMocks(); });

  it('confirms with the token and the new password, then offers the login link', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(new Response(null, { status: 204 }));
    render(<ResetForm token="tok-1" />);
    await submit('Clave-muy-larga-1!');
    expect(await screen.findByText('Contraseña actualizada. Ya puedes entrar.')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Volver a entrar' })).toHaveAttribute('href', '/login');
    expect(spy.mock.calls[0]![0]).toBe('/bff/auth/password-reset/confirm');
    expect(spy.mock.calls[0]![1]?.body).toBe('{"token":"tok-1","newPassword":"Clave-muy-larga-1!"}');
  });

  it('flags a mismatch without calling the server', async () => {
    const spy = vi.spyOn(globalThis, 'fetch');
    render(<ResetForm token="t" />);
    await submit('Clave-muy-larga-1!', 'otra-distinta-22');
    expect(await screen.findByText('Las contraseñas no coinciden')).toBeInTheDocument();
    expect(spy).not.toHaveBeenCalled();
  });

  it('shows the password hint as an error when too short', async () => {
    render(<ResetForm token="t" />);
    await submit('corta');
    expect((await screen.findAllByText('Al menos 10 caracteres, con mayúscula, número y símbolo.')).length).toBeGreaterThan(1);
  });

  it('TOKEN_INVALID shows the invalid-link alert', async () => {
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(problem(401, 'TOKEN_INVALID'));
    render(<ResetForm token="t" />);
    await submit('Clave-muy-larga-1!');
    expect(await screen.findByRole('alert')).toHaveTextContent('El enlace no es válido o ha caducado.');
  });

  it('PASSWORD_POLICY lands on the newPassword field', async () => {
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(problem(422, 'PASSWORD_POLICY', 'Falta un símbolo'));
    render(<ResetForm token="t" />);
    await submit('Clave-muy-larga-1');
    expect(await screen.findByText('Falta un símbolo')).toBeInTheDocument();
    expect(screen.getByLabelText(/^Nueva contraseña/)).toHaveAttribute('aria-invalid', 'true');
  });
});
