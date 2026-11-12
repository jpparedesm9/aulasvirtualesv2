import type { SsoSettings } from '@/lib/api/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { SsoForm } from './sso-form';

const refresh = vi.fn();
vi.mock('next/navigation', () => ({ useRouter: () => ({ refresh, push: vi.fn(), replace: vi.fn() }) }));

const initial: SsoSettings = {
  google: { clientId: '123-abc.apps.googleusercontent.com', secretSet: true },
  microsoft: { clientId: '6731de76-14a6-49ae-97bc-6eba6914391e', secretSet: true, secretExpiresAt: '2027-05-01', expiresSoon: false },
  redirectUris: { google: 'https://aulasvirtuales.cloud/sso/callback/google', microsoft: 'https://aulasvirtuales.cloud/sso/callback/microsoft' },
};

describe('SsoForm', () => {
  beforeEach(() => { vi.restoreAllMocks(); refresh.mockClear(); });

  it('never renders a saved secret: password fields stay empty and without autofill', async () => {
    const { container } = render(<SsoForm initial={initial} />);
    for (const input of screen.getAllByLabelText(/^Secreto del cliente/)) {
      expect(input).toHaveAttribute('type', 'password');
      expect(input).toHaveAttribute('autocomplete', 'new-password');
      expect(input).toHaveValue('');
    }
    expect(screen.getAllByText(/Guardado\./)).toHaveLength(2);
    expect(screen.queryByRole('alert')).not.toBeInTheDocument();
    await expectNoA11yViolations(container);
  });

  it('shows the redirect URIs built by the backend, not the console origin', () => {
    render(<SsoForm initial={initial} />);
    expect(screen.getAllByRole('group', { name: 'URI de redirección autorizado' })).toHaveLength(2);
    expect(screen.getByText('https://aulasvirtuales.cloud/sso/callback/google')).toBeInTheDocument();
    expect(screen.getByText('https://aulasvirtuales.cloud/sso/callback/microsoft')).toBeInTheDocument();
  });

  it('warns when the Microsoft secret expires soon, and when it already expired', () => {
    const { rerender } = render(<SsoForm initial={{ ...initial, microsoft: { ...initial.microsoft, secretExpiresAt: '2999-01-01', expiresSoon: true } }} />);
    expect(screen.getByText(/El secreto de Microsoft vence el 2999-01-01/)).toBeInTheDocument();
    rerender(<SsoForm initial={{ ...initial, microsoft: { ...initial.microsoft, secretExpiresAt: '2020-01-01', expiresSoon: true } }} />);
    expect(screen.getByText(/venció el 2020-01-01/)).toBeInTheDocument();
  });

  it('sends the exact body: plain fields always, secrets only when typed', async () => {
    const bodies: unknown[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (_u, init) => { bodies.push(JSON.parse(String(init?.body))); return Response.json(initial); });
    render(<SsoForm initial={initial} />);
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(bodies).toHaveLength(1));
    expect(bodies[0]).toEqual({
      google: { clientId: '123-abc.apps.googleusercontent.com' },
      microsoft: { clientId: '6731de76-14a6-49ae-97bc-6eba6914391e', secretExpiresAt: '2027-05-01' },
    });
    await userEvent.type(screen.getAllByLabelText(/^Secreto del cliente/)[0]!, 'GOCSPX-nuevo-secreto');
    await userEvent.click(screen.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(bodies).toHaveLength(2));
    expect(bodies[1]).toEqual({
      google: { clientId: '123-abc.apps.googleusercontent.com', clientSecret: 'GOCSPX-nuevo-secreto' },
      microsoft: { clientId: '6731de76-14a6-49ae-97bc-6eba6914391e', secretExpiresAt: '2027-05-01' },
    });
    await waitFor(() => expect(refresh).toHaveBeenCalled());
    for (const input of screen.getAllByLabelText(/^Secreto del cliente/)) expect(input).toHaveValue('');
  });

  it('tests one provider with the saved credentials and shows the result', async () => {
    const calls: { url: string; body: unknown }[] = [];
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (u, init) => {
      calls.push({ url: String(u), body: JSON.parse(String(init?.body)) });
      return Response.json({ ok: false, detail: 'El proveedor no responde' });
    });
    render(<SsoForm initial={initial} />);
    await userEvent.click(screen.getByRole('button', { name: 'Probar Microsoft' }));
    expect(await screen.findByText('Microsoft: El proveedor no responde')).toBeInTheDocument();
    expect(calls).toEqual([{ url: '/bff/platform/settings/sso/test', body: { provider: 'microsoft' } }]);
    expect(refresh).not.toHaveBeenCalled();
  });
});
