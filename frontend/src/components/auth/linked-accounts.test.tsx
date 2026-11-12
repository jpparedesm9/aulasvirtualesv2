import type { ExternalIdentity } from '@/lib/sign-in/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { LinkedAccounts } from './linked-accounts';

const links: ExternalIdentity[] = [
  { provider: 'google', emailAtLink: 'ana@colegio.edu', linkedAt: '2026-10-12T10:00:00Z', lastUsedAt: '2026-11-10T08:00:00Z' },
  { provider: 'microsoft', emailAtLink: 'ana@outlook.example', linkedAt: '2026-10-20T10:00:00Z', lastUsedAt: null },
];

function serve(initial: ExternalIdentity[] = links) {
  let list = initial;
  const calls: { url: string; method: string }[] = [];
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const method = init?.method ?? 'GET';
    calls.push({ url: String(input), method });
    if (method === 'DELETE') { list = list.filter((l) => !String(input).endsWith(`/${l.provider}`)); return new Response(null, { status: 204 }); }
    return Response.json(list);
  });
  return calls;
}

describe('LinkedAccounts', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('lists the person’s links with email and dates', async () => {
    const calls = serve();
    render(<LinkedAccounts />);
    const google = (await screen.findByText('ana@colegio.edu')).closest('li')!;
    expect(calls[0]).toEqual({ url: '/bff/auth/me/identities', method: 'GET' });
    expect(within(google).getByText('Google')).toBeInTheDocument();
    expect(google.querySelector('time[datetime="2026-10-12T10:00:00Z"]')).not.toBeNull();
    expect(google.querySelector('time[datetime="2026-11-10T08:00:00Z"]')).not.toBeNull();
    const ms = screen.getByText('ana@outlook.example').closest('li')!;
    expect(ms).toHaveTextContent('Aún sin ingresos con esta cuenta');
    expect(screen.getByRole('heading', { name: 'Cuentas vinculadas' })).toBeInTheDocument();
  });

  it('asks for confirmation before removing, and says it can be linked again', async () => {
    const calls = serve();
    render(<LinkedAccounts />);
    await userEvent.click(await screen.findByRole('button', { name: 'Quitar vínculo con Google' }));
    const dialog = await screen.findByRole('alertdialog');
    expect(dialog).toHaveTextContent('Al quitarlo, podrás volver a vincularlo entrando otra vez con Google, o crear una contraseña con «¿Olvidaste tu contraseña?».');
    expect(calls.filter((c) => c.method === 'DELETE')).toHaveLength(0);
    await userEvent.click(within(dialog).getByRole('button', { name: 'Cancelar' }));
    await waitFor(() => expect(screen.queryByRole('alertdialog')).toBeNull());
    expect(calls.filter((c) => c.method === 'DELETE')).toHaveLength(0);

    await userEvent.click(screen.getByRole('button', { name: 'Quitar vínculo con Google' }));
    await userEvent.click(within(await screen.findByRole('alertdialog')).getByRole('button', { name: 'Quitar vínculo' }));
    await waitFor(() => expect(calls).toContainEqual({ url: '/bff/auth/me/identities/google', method: 'DELETE' }));
    await waitFor(() => expect(screen.queryByText('ana@colegio.edu')).toBeNull());
    expect(screen.getByText('ana@outlook.example')).toBeInTheDocument();
  });

  it('shows an empty state', async () => {
    serve([]);
    render(<LinkedAccounts />);
    expect(await screen.findByText('No tienes cuentas vinculadas.')).toBeInTheDocument();
  });

  it('shows a retryable error when the list cannot be read', async () => {
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(new Response(JSON.stringify({ status: 500, code: 'INTERNAL' }), { status: 500, headers: { 'content-type': 'application/problem+json' } }));
    render(<LinkedAccounts />);
    expect(await screen.findByRole('alert')).toHaveTextContent('No pudimos cargar las cuentas vinculadas');
    expect(screen.getByRole('button', { name: 'Reintentar' })).toBeInTheDocument();
  });

  it('in the admin view uses the person’s endpoints and the third-person text', async () => {
    const calls = serve();
    render(<LinkedAccounts userId="u1" />);
    await userEvent.click(await screen.findByRole('button', { name: 'Quitar vínculo con Microsoft' }));
    const dialog = await screen.findByRole('alertdialog');
    expect(dialog).toHaveTextContent('La persona podrá volver a vincularlo entrando otra vez con Microsoft, o crear una contraseña con «¿Olvidaste tu contraseña?».');
    await userEvent.click(within(dialog).getByRole('button', { name: 'Quitar vínculo' }));
    await waitFor(() => expect(calls).toContainEqual({ url: '/bff/tenant/users/u1/identities/microsoft', method: 'DELETE' }));
    expect(calls[0]).toEqual({ url: '/bff/tenant/users/u1/identities', method: 'GET' });
  });

  it('has no accessibility violations', async () => {
    serve();
    const { container } = render(<LinkedAccounts />);
    await screen.findByText('ana@colegio.edu');
    await expectNoA11yViolations(container);
  });
});
