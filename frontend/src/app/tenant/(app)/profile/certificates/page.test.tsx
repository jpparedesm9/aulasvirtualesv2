import { createTranslator } from 'next-intl';
import es from '../../../../../../messages/es.json';
import { renderWithProviders as render, screen } from '@/test/render';
import MyCertificatesPage from './page';

vi.mock('server-only', () => ({}));
const mocks = vi.hoisted(() => ({ getTenant: vi.fn(), requireSession: vi.fn() }));
vi.mock('@/lib/tenant/server', () => ({ getTenant: mocks.getTenant }));
vi.mock('@/lib/tenant/request', () => ({ tenantRequest: async () => ({ host: 'inst.localhost', kind: 'tenant', nonce: 'n' }) }));
vi.mock('@/lib/auth/server', () => ({ requireSession: mocks.requireSession }));
vi.mock('next-intl/server', () => ({ getTranslations: async (namespace: string) => createTranslator({ locale: 'es', messages: es, namespace } as never) }));
vi.mock('./my-certificates-view', () => ({ MyCertificatesView: ({ institution }: { institution: string }) => <p>vista {institution}</p> }));

describe('/profile/certificates', () => {
  it('exige sesión en su ruta y pinta el título con la institución', async () => {
    mocks.requireSession.mockResolvedValue({ me: {} });
    mocks.getTenant.mockResolvedValue({ name: 'Instituto Demo' });
    render(await MyCertificatesPage());
    expect(mocks.requireSession).toHaveBeenCalledWith('/profile/certificates');
    expect(screen.getByRole('heading', { level: 1, name: 'Mis certificados' })).toBeInTheDocument();
    expect(screen.getByText('vista Instituto Demo')).toBeInTheDocument();
  });
});
