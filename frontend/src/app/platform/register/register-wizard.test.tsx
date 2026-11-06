import { useRouter } from 'next/navigation';
import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { RegisterWizard } from './register-wizard';

const ok = (body: unknown) => Response.json(body);
const problem = (status: number, body: unknown) => new Response(JSON.stringify(body), { status, headers: { 'content-type': 'application/problem+json' } });
const available = { slug: 'demo', available: true, hostname: 'demo.aulasvirtuales.cloud' };

async function fillToStep3(slug = 'demo') {
  await userEvent.type(screen.getByLabelText(/Nombre de la institución/), 'Demo');
  await userEvent.click(screen.getByRole('button', { name: 'Continuar' }));
  await userEvent.type(screen.getByLabelText(/Subdominio/), slug);
  await waitFor(() => expect(screen.getByText(`Disponible: ${slug}.aulasvirtuales.cloud`)).toBeInTheDocument(), { timeout: 2000 });
  await userEvent.click(screen.getByRole('button', { name: 'Continuar' }));
}

async function fillAdmin(password = 'Contrasena1234') {
  await userEvent.type(screen.getByLabelText(/Tu nombre/), 'Ana');
  await userEvent.type(screen.getByLabelText(/Tu correo/), 'ana@demo.test');
  await userEvent.type(screen.getByLabelText(/^Contraseña/), password);
  await userEvent.click(screen.getByRole('button', { name: 'Crear institución' }));
}

describe('RegisterWizard', () => {
  beforeEach(() => { vi.restoreAllMocks(); sessionStorage.clear(); });

  it('checks slug availability with debounce and shows the hostname', async () => {
    const spy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(ok(available));
    render(<RegisterWizard baseDomain="aulasvirtuales.cloud" />);
    await fillToStep3();
    expect(spy).toHaveBeenCalledWith(expect.stringContaining('/bff/public/slugs/demo/availability'), expect.anything());
    expect(spy).toHaveBeenCalledTimes(1);
  });

  it('does not show validation errors when entering a step', async () => {
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(ok(available));
    render(<RegisterWizard baseDomain="aulasvirtuales.cloud" />);
    await fillToStep3();
    await screen.findByLabelText(/Tu nombre/);
    await new Promise((r) => setTimeout(r, 50));
    expect(screen.queryAllByRole('alert')).toHaveLength(0);
  });

  it('maps backend field errors on submit and jumps to the right step', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => String(input).includes('/availability')
      ? ok(available)
      : problem(422, { status: 422, code: 'PASSWORD_POLICY', detail: 'La contraseña no cumple la política: al menos un símbolo', errors: [{ field: 'adminPassword', message: 'al menos un símbolo' }] }));
    render(<RegisterWizard baseDomain="aulasvirtuales.cloud" />);
    await fillToStep3();
    await fillAdmin();
    expect(await screen.findByText('al menos un símbolo')).toBeInTheDocument();
    expect(screen.getByLabelText(/^Contraseña/)).toHaveAttribute('aria-invalid', 'true');
  });

  it('SLUG_TAKEN on submit returns to the access step and marks the slug', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => String(input).includes('/availability')
      ? ok(available)
      : problem(409, { status: 409, code: 'SLUG_TAKEN', detail: 'Subdominio en uso' }));
    render(<RegisterWizard baseDomain="aulasvirtuales.cloud" />);
    await fillToStep3();
    await fillAdmin();
    expect(await screen.findByText('Ese subdominio ya está en uso')).toBeInTheDocument();
    expect(screen.getByLabelText(/Subdominio/)).toHaveAttribute('aria-invalid', 'true');
    expect(screen.getByLabelText(/Subdominio/)).toHaveValue('demo');
    expect(screen.getByRole('listitem', { current: 'step' })).toHaveTextContent('Acceso');
  });

  it('RATE_LIMITED shows an alert and stays on the last step', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => String(input).includes('/availability')
      ? ok(available)
      : problem(429, { status: 429, code: 'RATE_LIMITED', detail: 'rate' }));
    render(<RegisterWizard baseDomain="aulasvirtuales.cloud" />);
    await fillToStep3();
    await fillAdmin();
    expect(await screen.findByRole('alert')).toHaveTextContent('Demasiados intentos');
    expect(screen.getByRole('button', { name: 'Crear institución' })).toBeInTheDocument();
  });

  it('a taken slug blocks Continue', async () => {
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(ok({ slug: 'demo', available: false, hostname: 'demo.aulasvirtuales.cloud' }));
    render(<RegisterWizard baseDomain="aulasvirtuales.cloud" />);
    await userEvent.type(screen.getByLabelText(/Nombre de la institución/), 'Demo');
    await userEvent.click(screen.getByRole('button', { name: 'Continuar' }));
    await userEvent.type(screen.getByLabelText(/Subdominio/), 'demo');
    expect(await screen.findByText('Ese subdominio ya está en uso', undefined, { timeout: 2000 })).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Continuar' }));
    expect(screen.queryByLabelText(/Tu nombre/)).toBeNull();
  });

  it('validates the custom domain before leaving the access step', async () => {
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(ok(available));
    render(<RegisterWizard baseDomain="aulasvirtuales.cloud" />);
    await userEvent.type(screen.getByLabelText(/Nombre de la institución/), 'Demo');
    await userEvent.click(screen.getByRole('button', { name: 'Continuar' }));
    await userEvent.type(screen.getByLabelText(/Subdominio/), 'demo');
    await userEvent.click(screen.getByRole('switch', { name: 'Usar mi propio dominio' }));
    await userEvent.type(screen.getByLabelText(/^Dominio propio/), 'no es un dominio');
    await userEvent.click(screen.getByRole('button', { name: 'Continuar' }));
    expect(await screen.findByText('Introduce un dominio válido, por ejemplo aulas.miinstituto.edu')).toBeInTheDocument();
    expect(screen.queryByLabelText(/Tu nombre/)).toBeNull();
  });

  it('creates the institution, hands the result to /register/done and sends a null domain by default', async () => {
    const result = { tenantId: 't1', slug: 'demo', loginUrl: 'https://demo.aulasvirtuales.cloud/login', customDomain: null };
    const spy = vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => String(input).includes('/availability') ? ok(available) : ok(result));
    render(<RegisterWizard baseDomain="aulasvirtuales.cloud" />);
    await fillToStep3();
    await fillAdmin('Contrasena1234!');
    await waitFor(() => expect(useRouter().push).toHaveBeenCalledWith('/register/done'));
    expect(JSON.parse(sessionStorage.getItem('av_registration')!)).toEqual(result);
    const post = spy.mock.calls.find(([u]) => String(u).endsWith('/bff/public/registrations'))!;
    expect(JSON.parse(String(post[1]?.body))).toEqual({ institutionName: 'Demo', slug: 'demo', customDomain: null, adminEmail: 'ana@demo.test', adminPassword: 'Contrasena1234!', adminDisplayName: 'Ana', locale: 'es' });
  });

  it('prefills the invitation code from the landing, sends it upper-cased and flags the attempt for the done page', async () => {
    const result = { tenantId: 't1', slug: 'demo', loginUrl: 'https://demo.aulasvirtuales.cloud/login', customDomain: null, coupon: { planCode: 'BASIC', planName: 'Básico', until: '2026-12-06T10:00:00Z' } };
    const spy = vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => String(input).includes('/availability') ? ok(available) : ok(result));
    render(<RegisterWizard baseDomain="aulasvirtuales.cloud" initial={{ couponCode: 'abcd1234efgh' }} />);
    await fillToStep3();
    expect(screen.getByLabelText(/Código de invitación/)).toHaveValue('abcd1234efgh');
    await fillAdmin('Contrasena1234!');
    await waitFor(() => expect(useRouter().push).toHaveBeenCalledWith('/register/done'));
    expect(JSON.parse(sessionStorage.getItem('av_registration')!)).toEqual({ ...result, couponTried: true });
    const post = spy.mock.calls.find(([u]) => String(u).endsWith('/bff/public/registrations'))!;
    expect(JSON.parse(String(post[1]?.body))).toMatchObject({ couponCode: 'ABCD1234EFGH' });
  });
});
