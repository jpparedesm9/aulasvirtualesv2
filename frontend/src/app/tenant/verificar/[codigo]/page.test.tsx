import { createTranslator } from 'next-intl';
import es from '../../../../../messages/es.json';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen } from '@/test/render';
import VerificationPage, { generateMetadata } from './page';
import NotFoundCertificate from './not-found';

vi.mock('server-only', () => ({}));
vi.mock('next/navigation', async (orig) => ({ ...(await orig<typeof import('next/navigation')>()), notFound: () => { throw new Error('NEXT_NOT_FOUND'); }, useRouter: () => ({ push: vi.fn(), replace: vi.fn(), refresh: vi.fn(), prefetch: vi.fn() }) }));
const mocks = vi.hoisted(() => ({ fetchVerification: vi.fn(), getTenant: vi.fn(), getTheme: vi.fn() }));
vi.mock('@/lib/tenant/server', () => ({ getTenant: mocks.getTenant, getTheme: mocks.getTheme }));
vi.mock('@/lib/certificates/verify-server', () => ({ fetchVerification: mocks.fetchVerification }));
vi.mock('@/lib/tenant/request', () => ({ tenantRequest: async () => ({ host: 'inst.localhost', kind: 'tenant', nonce: 'n' }) }));
vi.mock('next-intl/server', () => ({
  getTranslations: async (namespace: string) => createTranslator({ locale: 'es', messages: es, namespace } as never),
  getLocale: async () => 'es',
}));

const verification = (over: Record<string, unknown> = {}) => ({
  status: 'VALID', type: 'APPROVAL', participantName: 'Ana Pérez', nationalIdMasked: '•••••• 5678', courseName: 'Álgebra', hours: 40,
  start: '2026-01-05', end: '2026-03-06', issuedAt: '2026-03-09T12:00:00Z', revokedAt: null, code: 'ABCD-1234-EF56',
  institution: { name: 'Instituto Demo', logoUrl: null }, ...over,
});
const page = (codigo = 'ABCD-1234-EF56') => VerificationPage({ params: Promise.resolve({ codigo }) });
beforeEach(() => {
  mocks.fetchVerification.mockReset();
  mocks.getTenant.mockResolvedValue({ name: 'Instituto Demo' });
  mocks.getTheme.mockResolvedValue({ logoUrl: null });
});

describe('/verificar/[codigo]', () => {
  it('válido: marca, datos, cédula enmascarada y «Ver PDF»', async () => {
    mocks.fetchVerification.mockResolvedValue(verification());
    const { container } = render(await page());
    expect(mocks.fetchVerification).toHaveBeenCalledWith('inst.localhost', 'ABCD-1234-EF56');
    expect(screen.getByRole('heading', { level: 1 })).toHaveTextContent('Certificado válido');
    for (const text of ['Ana Pérez', '•••••• 5678', 'Álgebra', 'Aprobación', '40 horas', 'Del 5 de enero de 2026 al 6 de marzo de 2026', 'ABCD-1234-EF56']) {
      expect(screen.getByText(text)).toBeInTheDocument();
    }
    expect(screen.getByRole('link', { name: 'Ver PDF' })).toHaveAttribute('href', '/api/public/certificates/ABCD-1234-EF56/pdf');
    await expectNoA11yViolations(container);
  });

  it('sin cédula, horas ni fechas no pinta esas filas', async () => {
    mocks.fetchVerification.mockResolvedValue(verification({ nationalIdMasked: null, hours: null, start: null, end: null }));
    render(await page());
    for (const label of ['Documento de identidad', 'Duración', 'Periodo']) expect(screen.queryByText(label)).not.toBeInTheDocument();
  });

  it('revocado: dice cuándo y no ofrece el PDF', async () => {
    mocks.fetchVerification.mockResolvedValue(verification({ status: 'REVOKED', revokedAt: '2026-04-01T10:00:00Z' }));
    const { container } = render(await page());
    expect(screen.getByRole('heading', { level: 1 })).toHaveTextContent('Revocado el 1 de abril de 2026');
    expect(screen.queryByRole('link', { name: 'Ver PDF' })).not.toBeInTheDocument();
    await expectNoA11yViolations(container);
  });

  it('inexistente: notFound()', async () => {
    mocks.fetchVerification.mockResolvedValue(null);
    await expect(page()).rejects.toThrow('NEXT_NOT_FOUND');
  });

  it('metadatos: noindex, nofollow', async () => {
    expect(await generateMetadata()).toMatchObject({ title: 'Verificación de certificado', robots: { index: false, follow: false } });
  });

  it('la pantalla 404 dice «No encontramos ese certificado» y deja verificar otro', async () => {
    const { container } = render(await NotFoundCertificate());
    expect(screen.getByRole('heading', { level: 1 })).toHaveTextContent('No encontramos ese certificado');
    expect(screen.getByRole('link', { name: 'Verificar otro código' })).toHaveAttribute('href', '/verificar');
    await expectNoA11yViolations(container);
  });
});
