import type { SignInProvider } from '@/lib/sign-in/types';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';
import { SignInForm } from './sign-in-form';

const google = (over: Partial<SignInProvider> = {}): SignInProvider => ({ provider: 'google', available: true, enabled: false, signup: 'ANYONE', domains: [], ...over });
const microsoft = (over: Partial<SignInProvider> = {}): SignInProvider => ({ provider: 'microsoft', available: true, enabled: false, signup: 'ANYONE', domains: [], ...over });
const problem = (errors: unknown[]) => new Response(JSON.stringify({ status: 422, code: 'VALIDATION', detail: 'x', errors }), { status: 422, headers: { 'content-type': 'application/problem+json' } });
const card = (name: string) => within(screen.getByRole('region', { name }));

function record(respond: (provider: string, body: Record<string, unknown>) => Response = (p, b) => Response.json({ provider: p, available: true, ...b })) {
  const calls: { url: string; method?: string; body: Record<string, unknown> }[] = [];
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const body = JSON.parse(String(init?.body));
    calls.push({ url: String(input), method: init?.method, body });
    return respond(String(input).split('/').pop()!, body);
  });
  return calls;
}

describe('SignInForm', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('shows username and password as always active, without a switch', () => {
    render(<SignInForm initial={[google(), microsoft()]} />);
    const local = card('Usuario y contraseña');
    expect(local.getByText('Siempre activo')).toBeInTheDocument();
    expect(local.queryByRole('switch')).toBeNull();
  });

  it('disables the switch of a provider the platform does not offer, with the reason', () => {
    render(<SignInForm initial={[google({ available: false }), microsoft()]} />);
    const g = card('Google');
    expect(g.getByRole('switch', { name: 'Permitir entrar con Google' })).toBeDisabled();
    expect(g.getByText('La plataforma aún no ofrece este método')).toBeInTheDocument();
    expect(g.queryByRole('radiogroup')).toBeNull();
    expect(card('Microsoft').getByRole('switch', { name: 'Permitir entrar con Microsoft' })).toBeEnabled();
  });

  it('enables a provider with the default «anyone» and sends the exact body', async () => {
    const calls = record();
    render(<SignInForm initial={[google(), microsoft()]} />);
    const g = card('Google');
    await userEvent.click(g.getByRole('switch', { name: 'Permitir entrar con Google' }));
    expect(g.getByRole('radio', { name: /Cualquiera con cuenta de Google/ })).toBeChecked();
    expect(g.getByText('Si tu institución tiene correo propio en Google Workspace o Microsoft 365, cierra a tus dominios.')).toBeInTheDocument();
    await userEvent.click(g.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(calls).toHaveLength(1));
    expect(calls[0]).toEqual({ url: '/bff/tenant/sign-in/google', method: 'PUT', body: { enabled: true, signup: 'ANYONE', domains: [] } });
    expect(await screen.findByText('Guardado')).toBeInTheDocument();
  });

  it('sends the declared domains for «only these domains»', async () => {
    const calls = record();
    render(<SignInForm initial={[google(), microsoft({ enabled: true })]} />);
    const m = card('Microsoft');
    await userEvent.click(m.getByRole('radio', { name: 'Solo correos de estos dominios' }));
    expect(m.getByText('Declara también el dominio principal de tu organización')).toBeInTheDocument();
    await userEvent.type(m.getByLabelText('Dominio 1'), 'colegio.edu');
    await userEvent.click(m.getByRole('button', { name: 'Agregar dominio' }));
    await userEvent.type(m.getByLabelText('Dominio 2'), 'alumnos.colegio.edu');
    await userEvent.click(m.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(calls).toHaveLength(1));
    expect(calls[0]).toEqual({ url: '/bff/tenant/sign-in/microsoft', method: 'PUT', body: { enabled: true, signup: 'DOMAINS', domains: ['colegio.edu', 'alumnos.colegio.edu'] } });
  });

  it('does not send «domains» without any domain and says why', async () => {
    const calls = record();
    render(<SignInForm initial={[google({ enabled: true }), microsoft()]} />);
    const g = card('Google');
    await userEvent.click(g.getByRole('radio', { name: 'Solo correos de estos dominios' }));
    await userEvent.click(g.getByRole('button', { name: 'Guardar' }));
    expect(await g.findByText('Agrega al menos un dominio')).toBeInTheDocument();
    expect(calls).toHaveLength(0);
  });

  it('sends «nobody new» with no domains', async () => {
    const calls = record();
    render(<SignInForm initial={[google({ enabled: true, signup: 'DOMAINS', domains: ['colegio.edu'] }), microsoft()]} />);
    const g = card('Google');
    await userEvent.click(g.getByRole('radio', { name: 'Nadie nuevo: solo cuentas existentes' }));
    await userEvent.click(g.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(calls).toHaveLength(1));
    expect(calls[0]!.body).toEqual({ enabled: true, signup: 'NONE', domains: [] });
  });

  it('turning a provider off keeps the stored configuration', async () => {
    const calls = record();
    render(<SignInForm initial={[google({ enabled: true, signup: 'DOMAINS', domains: ['colegio.edu'] }), microsoft()]} />);
    const g = card('Google');
    await userEvent.click(g.getByRole('switch', { name: 'Permitir entrar con Google' }));
    await userEvent.click(g.getByRole('button', { name: 'Guardar' }));
    await waitFor(() => expect(calls).toHaveLength(1));
    expect(calls[0]!.body).toEqual({ enabled: false, signup: 'DOMAINS', domains: ['colegio.edu'] });
  });

  it('shows each domain error next to its own domain', async () => {
    record(() => problem([{ field: 'domains', domain: 'gmail.com', reason: 'public_mail' }, { field: 'domains', domain: '*.edu', reason: 'wildcard' }, { field: 'domains', domain: 'x', reason: 'invalid' }]));
    render(<SignInForm initial={[google({ enabled: true, signup: 'DOMAINS', domains: ['colegio.edu', 'Gmail.com', '*.edu', 'x'] }), microsoft()]} />);
    const g = card('Google');
    await userEvent.click(g.getByRole('button', { name: 'Guardar' }));
    const row = (n: number) => g.getByLabelText(`Dominio ${n}`);
    await waitFor(() => expect(row(2)).toBeInvalid());
    expect(row(1)).toBeValid();
    expect(row(2)).toHaveAccessibleDescription(/correo público/);
    expect(row(3)).toHaveAccessibleDescription(/comodines/);
    expect(row(4)).toHaveAccessibleDescription(/es un dominio válido/);
  });

  it('shows list-level and provider errors', async () => {
    record(() => problem([{ field: 'domains', reason: 'too_many' }]));
    const { unmount } = render(<SignInForm initial={[google({ enabled: true, signup: 'DOMAINS', domains: ['a.edu'] }), microsoft()]} />);
    await userEvent.click(card('Google').getByRole('button', { name: 'Guardar' }));
    expect(await screen.findByText('Máximo 20 dominios')).toBeInTheDocument();
    unmount();

    vi.restoreAllMocks();
    record(() => problem([{ field: 'provider', reason: 'not_available' }]));
    render(<SignInForm initial={[google(), microsoft({ enabled: true })]} />);
    await userEvent.click(card('Microsoft').getByRole('button', { name: 'Guardar' }));
    expect(await card('Microsoft').findByRole('alert')).toHaveTextContent('La plataforma aún no ofrece este método');
  });

  it('has no accessibility violations', async () => {
    const { container } = render(<SignInForm initial={[google({ enabled: true, signup: 'DOMAINS', domains: ['colegio.edu'] }), microsoft({ available: false })]} />);
    await expectNoA11yViolations(container);
  });
});
