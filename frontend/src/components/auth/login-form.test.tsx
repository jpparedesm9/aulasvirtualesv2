import { useRouter } from 'next/navigation';
import { LoginForm } from './login-form';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';

const problem = (status: number, code: string, detail: string) =>
  new Response(JSON.stringify({ status, code, detail }), { status, headers: { 'content-type': 'application/problem+json' } });

async function fill(login: string, password: string) {
  if (login) await userEvent.type(screen.getByLabelText(/Correo o usuario/), login);
  if (password) await userEvent.type(screen.getByLabelText(/^Contraseña/), password);
  await userEvent.click(screen.getByRole('button', { name: 'Entrar' }));
}

describe('LoginForm', () => {
  beforeEach(() => { vi.restoreAllMocks(); });

  it('posts credentials to the BFF without retry and navigates to next', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json({ kind: 'USER' }));
    render(<LoginForm next="/profile" />);
    await fill('ana', 'secreto');
    await waitFor(() => expect(useRouter().replace).toHaveBeenCalledWith('/profile'));
    expect(useRouter().refresh).toHaveBeenCalled();
    const [url, init] = spy.mock.calls[0]!;
    expect(url).toBe('/bff/auth/login');
    expect(init?.body).toBe(JSON.stringify({ login: 'ana', password: 'secreto' }));
  });

  it.each(['//evil.example', '/\\evil.example', 'https://evil.example'])('never navigates to an unsafe next (%s)', async (next) => {
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json({ kind: 'USER' }));
    render(<LoginForm next={next} />);
    await fill('ana', 'secreto');
    await waitFor(() => expect(useRouter().replace).toHaveBeenCalledWith('/'));
  });

  it('shows the backend detail on invalid credentials and does not navigate or refresh', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(problem(401, 'INVALID_CREDENTIALS', 'Usuario o contraseña incorrectos.'));
    render(<LoginForm next="/" />);
    await fill('ana', 'mala');
    expect(await screen.findByRole('alert')).toHaveTextContent('Usuario o contraseña incorrectos.');
    expect(useRouter().replace).not.toHaveBeenCalled();
    expect(spy).toHaveBeenCalledTimes(1);
  });

  it('shows a localized network error when the request throws', async () => {
    vi.spyOn(globalThis, 'fetch').mockRejectedValue(new TypeError('Failed to fetch'));
    render(<LoginForm next="/" />);
    await fill('ana', 'x');
    expect(await screen.findByRole('alert')).toHaveTextContent('No hay conexión con el servidor.');
  });

  it('requires both fields without calling the server', async () => {
    const spy = vi.spyOn(globalThis, 'fetch');
    const { container } = render(<LoginForm next="/" />);
    await userEvent.click(screen.getByRole('button', { name: 'Entrar' }));
    expect(await screen.findAllByText('Este campo es obligatorio')).toHaveLength(2);
    expect(spy).not.toHaveBeenCalled();
    await expectNoA11yViolations(container);
  });
});
