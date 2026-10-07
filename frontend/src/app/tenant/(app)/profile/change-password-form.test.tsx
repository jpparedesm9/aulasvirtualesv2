import { ChangePasswordForm } from './change-password-form';
import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';

const problem = (status: number, code: string, detail: string) => new Response(JSON.stringify({ status, code, detail }), { status, headers: { 'content-type': 'application/problem+json' } });

async function submit(current: string, next: string) {
  await userEvent.type(screen.getByLabelText(/^Contraseña actual/), current);
  await userEvent.type(screen.getByLabelText(/^Nueva contraseña/), next);
  await userEvent.type(screen.getByLabelText(/^Repite la contraseña/), next);
  await userEvent.click(screen.getByRole('button', { name: 'Cambiar contraseña' }));
}

describe('ChangePasswordForm', () => {
  beforeEach(() => { vi.restoreAllMocks(); });

  it('posts, toasts and clears the form', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(new Response(null, { status: 204 }));
    render(<ChangePasswordForm />);
    await submit('vieja-clave-1', 'Clave-nueva-larga-2!');
    expect(await screen.findByText('Contraseña cambiada')).toBeInTheDocument();
    expect(spy.mock.calls[0]![0]).toBe('/bff/auth/password/change');
    expect(spy.mock.calls[0]![1]?.body).toBe('{"currentPassword":"vieja-clave-1","newPassword":"Clave-nueva-larga-2!"}');
    await waitFor(() => expect(screen.getByLabelText(/^Contraseña actual/)).toHaveValue(''));
  });

  it('INVALID_CREDENTIALS marks the current password field (no refresh attempt)', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(problem(401, 'INVALID_CREDENTIALS', 'La contraseña actual no es correcta.'));
    render(<ChangePasswordForm />);
    await submit('mala', 'Clave-nueva-larga-2!');
    expect(await screen.findByText('La contraseña actual no es correcta.')).toBeInTheDocument();
    expect(screen.getByLabelText(/^Contraseña actual/)).toHaveAttribute('aria-invalid', 'true');
    expect(spy).toHaveBeenCalledTimes(1);
  });

  it('PASSWORD_POLICY marks the new password field', async () => {
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(problem(422, 'PASSWORD_POLICY', 'Es demasiado común.'));
    render(<ChangePasswordForm />);
    await submit('vieja-clave-1', 'Clave-nueva-larga-2!');
    expect(await screen.findByText('Es demasiado común.')).toBeInTheDocument();
    expect(screen.getByLabelText(/^Nueva contraseña/)).toHaveAttribute('aria-invalid', 'true');
  });
});
