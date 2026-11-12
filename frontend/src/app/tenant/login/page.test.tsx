import { createTranslator } from 'next-intl';
import es from '../../../../messages/es.json';
import { renderWithProviders as render, screen } from '@/test/render';
import LoginPage from './page';

vi.mock('server-only', () => ({}));
vi.mock('next/navigation', async (orig) => ({ ...(await orig<typeof import('next/navigation')>()), redirect: vi.fn(), useRouter: () => ({ push: vi.fn(), replace: vi.fn(), refresh: vi.fn(), prefetch: vi.fn() }) }));

const mocks = vi.hoisted(() => ({ fetchBackend: vi.fn(), getTenant: vi.fn(), getTheme: vi.fn(), getSession: vi.fn() }));
vi.mock('@/lib/tenant/server', () => ({ fetchBackend: mocks.fetchBackend, getTenant: mocks.getTenant, getTheme: mocks.getTheme }));
vi.mock('@/lib/tenant/request', () => ({ tenantRequest: async () => ({ host: 'inst.localhost', kind: 'tenant', nonce: 'n' }) }));
vi.mock('@/lib/auth/server', () => ({ getSession: mocks.getSession }));
vi.mock('next-intl/server', () => ({ getTranslations: async (namespace: string) => createTranslator({ locale: 'es', messages: es, namespace } as never) }));
vi.mock('@/components/auth/login-form', () => ({ LoginForm: () => null }));

type Page = { props: { footer: React.ReactNode; children: React.ReactNode } };
const footerOf = async () => (await LoginPage({ searchParams: Promise.resolve({}) }) as unknown as Page).props.footer;
const bodyOf = async (searchParams: { next?: string; sso_error?: string } = {}) => (await LoginPage({ searchParams: Promise.resolve(searchParams) }) as unknown as Page).props.children;
const answer = (status: number, body?: unknown) => new Response(JSON.stringify(body ?? {}), { status });

beforeEach(() => {
  mocks.fetchBackend.mockReset();
  mocks.fetchBackend.mockImplementation(async (path: string) => (path === '/api/public/auth-methods' ? answer(200, { methods: ['local'] }) : answer(404)));
  mocks.getSession.mockResolvedValue(null);
  mocks.getTenant.mockResolvedValue({ name: 'Instituto Demo' });
  mocks.getTheme.mockResolvedValue({ logoUrl: null });
});

describe('tenant /login (pie)', () => {
  it('el pie enlaza a /accesibilidad solo si hay contacto', async () => {
    mocks.fetchBackend.mockResolvedValueOnce(answer(200, { contactEmail: 'a@b.test' }));
    const { unmount } = render(<>{await footerOf()}</>);
    expect(screen.getByRole('link', { name: 'Accesibilidad' })).toHaveAttribute('href', '/accesibilidad');
    expect(screen.getByRole('link', { name: '¿Olvidaste tu contraseña?' })).toHaveAttribute('href', '/forgot-password');
    unmount();

    mocks.fetchBackend.mockResolvedValueOnce(answer(200, { contactEmail: null }));
    render(<>{await footerOf()}</>);
    expect(screen.queryByRole('link', { name: 'Accesibilidad' })).not.toBeInTheDocument();
    expect(screen.getByRole('link', { name: '¿Olvidaste tu contraseña?' })).toBeInTheDocument();
  });

  it('el pie enlaza con URLs absolutas a privacidad y términos del dominio principal', async () => {
    mocks.fetchBackend.mockResolvedValueOnce(answer(200, { contactEmail: null }));
    render(<>{await footerOf()}</>);
    expect(screen.getByRole('link', { name: 'Privacidad' })).toHaveAttribute('href', expect.stringMatching(/^https?:\/\/[^/]+\/privacidad$/));
    expect(screen.getByRole('link', { name: 'Términos' })).toHaveAttribute('href', expect.stringMatching(/^https?:\/\/[^/]+\/terminos$/));
  });

  it('al vaciar el contacto el enlace desaparece en la siguiente carga', async () => {
    mocks.fetchBackend
      .mockResolvedValueOnce(answer(200, { contactEmail: 'a@b.test' }))
      .mockResolvedValueOnce(answer(200, { contactEmail: null }));
    const first = render(<>{await footerOf()}</>);
    expect(screen.getByRole('link', { name: 'Accesibilidad' })).toBeInTheDocument();
    first.unmount();
    render(<>{await footerOf()}</>);
    expect(screen.queryByRole('link', { name: 'Accesibilidad' })).not.toBeInTheDocument();
    expect(mocks.fetchBackend).toHaveBeenCalledWith('/api/public/accessibility', expect.objectContaining({ cache: 'no-store' }));
  });

  it.each([
    ['un 404', () => mocks.fetchBackend.mockResolvedValue(answer(404))],
    ['un 500', () => mocks.fetchBackend.mockResolvedValue(answer(500))],
    ['una petición que falla', () => mocks.fetchBackend.mockRejectedValue(new Error('network'))],
  ])('con %s no hay enlace ni error', async (_n, arrange) => {
    arrange();
    render(<>{await footerOf()}</>);
    expect(screen.queryByRole('link', { name: 'Accesibilidad' })).not.toBeInTheDocument();
    expect(screen.getByRole('link', { name: '¿Olvidaste tu contraseña?' })).toBeInTheDocument();
    expect(screen.queryByRole('alert')).not.toBeInTheDocument();
  });
});

describe('tenant /login (SSO)', () => {
  const withMethods = (methods: unknown) => mocks.fetchBackend.mockImplementation(async (path: string) => (path === '/api/public/auth-methods' ? answer(200, { methods }) : answer(404)));

  it('sin proveedores la pantalla queda como siempre: sin enlaces ni separador ni aviso', async () => {
    render(<>{await bodyOf()}</>);
    expect(screen.queryByRole('link')).not.toBeInTheDocument();
    expect(screen.queryByText('o')).not.toBeInTheDocument();
    expect(screen.queryByRole('alert')).not.toBeInTheDocument();
  });

  it('con google y microsoft pinta los dos enlaces con el next recibido', async () => {
    withMethods(['local', 'google', 'microsoft']);
    render(<>{await bodyOf({ next: '/perfil' })}</>);
    expect(screen.getByRole('link', { name: 'Entrar con Google' })).toHaveAttribute('href', '/bff/sso/start/google?next=%2Fperfil');
    expect(screen.getByRole('link', { name: 'Entrar con Microsoft' })).toHaveAttribute('href', '/bff/sso/start/microsoft?next=%2Fperfil');
    expect(mocks.fetchBackend).toHaveBeenCalledWith('/api/public/auth-methods', expect.objectContaining({ host: 'inst.localhost', cache: 'no-store' }));
  });

  it('solo muestra el proveedor activado', async () => {
    withMethods(['local', 'microsoft']);
    render(<>{await bodyOf()}</>);
    expect(screen.queryByRole('link', { name: 'Entrar con Google' })).not.toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Entrar con Microsoft' })).toBeInTheDocument();
  });

  it('muestra el aviso del sso_error con el nombre de la institución', async () => {
    render(<>{await bodyOf({ sso_error: 'no_seats' })}</>);
    expect(screen.getByRole('alert')).toHaveTextContent('Instituto Demo no tiene cupos libres para cuentas nuevas.');
  });

  it.each([
    ['un 500', () => mocks.fetchBackend.mockResolvedValue(answer(500))],
    ['una red caída', () => mocks.fetchBackend.mockRejectedValue(new Error('network'))],
    ['un cuerpo inesperado', () => withMethods('google')],
  ])('con %s no hay botones y el acceso con contraseña sigue', async (_n, arrange) => {
    arrange();
    render(<>{await bodyOf()}</>);
    expect(screen.queryByRole('link')).not.toBeInTheDocument();
    expect(screen.queryByRole('alert')).not.toBeInTheDocument();
  });
});
