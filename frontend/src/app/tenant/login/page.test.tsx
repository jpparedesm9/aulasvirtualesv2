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

type Page = { props: { footer: React.ReactNode } };
const footerOf = async () => (await LoginPage({ searchParams: Promise.resolve({}) }) as unknown as Page).props.footer;
const answer = (status: number, body?: unknown) => new Response(JSON.stringify(body ?? {}), { status });

beforeEach(() => {
  mocks.fetchBackend.mockReset();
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
