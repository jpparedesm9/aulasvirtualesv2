import { createTranslator } from 'next-intl';
import es from '../../../../messages/es.json';
import { renderWithProviders as render, screen } from '@/test/render';
import VerifyPage, { generateMetadata } from './page';

vi.mock('server-only', () => ({}));
vi.mock('next/navigation', async (orig) => ({ ...(await orig<typeof import('next/navigation')>()), notFound: () => { throw new Error('NEXT_NOT_FOUND'); }, useRouter: () => ({ push: vi.fn(), replace: vi.fn(), refresh: vi.fn(), prefetch: vi.fn() }) }));
const mocks = vi.hoisted(() => ({ getTenant: vi.fn(), getTheme: vi.fn() }));
vi.mock('@/lib/tenant/server', () => ({ getTenant: mocks.getTenant, getTheme: mocks.getTheme }));
vi.mock('@/lib/tenant/request', () => ({ tenantRequest: async () => ({ host: 'inst.localhost', kind: 'tenant', nonce: 'n' }) }));
vi.mock('next-intl/server', () => ({ getTranslations: async (namespace: string) => createTranslator({ locale: 'es', messages: es, namespace } as never) }));

beforeEach(() => {
  mocks.getTenant.mockResolvedValue({ name: 'Instituto Demo' });
  mocks.getTheme.mockResolvedValue({ logoUrl: null });
});

describe('/verificar', () => {
  it('pinta el formulario en AuthLayout', async () => {
    render(await VerifyPage());
    expect(screen.getByRole('heading', { level: 1, name: 'Verificar un certificado' })).toBeInTheDocument();
    expect(screen.getByLabelText(/Código de verificación/)).toBeInTheDocument();
  });
  it('no se indexa', async () => {
    expect(await generateMetadata()).toMatchObject({ title: 'Verificación de certificado', robots: { index: false, follow: false } });
  });
  it('con la marca de la institución', async () => {
    mocks.getTheme.mockResolvedValue({ logoUrl: 'https://cdn.test/logo.png' });
    render(await VerifyPage());
    expect(screen.getByText('Instituto Demo')).toBeInTheDocument();
  });
  it('institución suspendida (sin tenant ni tema): el formulario sigue, con la marca neutra de la plataforma (spec §10)', async () => {
    mocks.getTenant.mockResolvedValue(null);
    mocks.getTheme.mockRejectedValue(new Error('theme lookup failed: 404'));
    render(await VerifyPage());
    expect(screen.getByText('Aulas Virtuales')).toBeInTheDocument();
    expect(screen.getByLabelText(/Código de verificación/)).toBeInTheDocument();
  });
});
