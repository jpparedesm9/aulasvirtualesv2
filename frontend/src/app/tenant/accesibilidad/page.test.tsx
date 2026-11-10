import { createTranslator } from 'next-intl';
import es from '../../../../messages/es.json';
import { STATEMENT } from '@/lib/accessibility/statement';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, within } from '@/test/render';
import AccessibilityStatementPage from './page';

vi.mock('server-only', () => ({}));
vi.mock('next/navigation', async (orig) => ({ ...(await orig<typeof import('next/navigation')>()), useRouter: () => ({ push: vi.fn(), replace: vi.fn(), refresh: vi.fn(), prefetch: vi.fn() }), usePathname: () => '/accesibilidad' }));

const mocks = vi.hoisted(() => ({ fetchBackend: vi.fn(), getTenant: vi.fn(), getTheme: vi.fn(), statement: { standard: 'WCAG 2.1 AA', evaluatedOn: '2026-11-10', screenReaders: [] as string[], reflowExcluded: [] as string[] } }));
vi.mock('@/lib/accessibility/statement', () => ({ STATEMENT: mocks.statement }));
vi.mock('@/lib/tenant/server', () => ({ fetchBackend: mocks.fetchBackend, getTenant: mocks.getTenant, getTheme: mocks.getTheme }));
vi.mock('@/lib/tenant/request', () => ({ tenantRequest: async () => ({ host: 'inst.localhost', kind: 'tenant', nonce: 'n' }) }));
vi.mock('next-intl/server', () => ({
  getTranslations: async (namespace: string) => createTranslator({ locale: 'es', messages: es, namespace } as never),
  getLocale: async () => 'es',
}));

const respond = (status: number, body?: unknown) => mocks.fetchBackend.mockResolvedValue(new Response(JSON.stringify(body ?? {}), { status }));

beforeEach(() => {
  Object.assign(mocks.statement, { screenReaders: [], reflowExcluded: [] });
  mocks.fetchBackend.mockReset();
  mocks.getTenant.mockResolvedValue({ name: 'Instituto Demo' });
  mocks.getTheme.mockResolvedValue({ logoUrl: null });
});

describe('tenant /accesibilidad', () => {
  it('pinta norma, evaluación, excepciones y el correo como mailto', async () => {
    respond(200, { contactEmail: 'a@b.test' });
    const { container } = render(await AccessibilityStatementPage());
    expect(screen.getByRole('heading', { level: 1 })).toHaveTextContent('Accesibilidad');
    expect(screen.getAllByRole('heading', { level: 2 }).map((h) => h.textContent)).toEqual([
      'Norma y estado', 'Cómo se evaluó', 'Excepciones conocidas', 'Contacto', 'Quién mantiene la plataforma',
    ]);
    expect(screen.getByText(new RegExp(STATEMENT.standard))).toBeInTheDocument();
    expect(screen.getByText(/parcialmente conforme/)).toBeInTheDocument();
    expect(screen.getByText(/10 de noviembre de 2026/)).toBeInTheDocument();
    const exceptions = within(screen.getByRole('region', { name: 'Excepciones conocidas' }));
    expect(exceptions.getAllByRole('listitem')).toHaveLength(4);
    expect(screen.getByRole('link', { name: 'a@b.test' })).toHaveAttribute('href', 'mailto:a@b.test');
    await expectNoA11yViolations(container);
  });

  it('sin lectores de pantalla usados no afirma que se hayan usado: dice que esa revisión está pendiente', async () => {
    respond(200, { contactEmail: 'a@b.test' });
    render(await AccessibilityStatementPage());
    expect(screen.getByText(/recorrido automatizado de teclado/)).toHaveTextContent(/lector de pantalla está pendiente/);
    expect(screen.queryByText(/revisión del teclado/)).not.toBeInTheDocument();
    expect(screen.queryByText(/VoiceOver/)).not.toBeInTheDocument();
    expect(screen.queryByText(/Con revisión manual usando/)).not.toBeInTheDocument();
  });

  it('con lectores de pantalla usados los nombra', async () => {
    mocks.statement.screenReaders = ['VoiceOver', 'NVDA'];
    respond(200, { contactEmail: 'a@b.test' });
    render(await AccessibilityStatementPage());
    expect(screen.getByText(/Con revisión manual usando VoiceOver y NVDA/)).toBeInTheDocument();
    expect(screen.queryByText(/pendiente/)).not.toBeInTheDocument();
  });

  it('pide el contacto sin caché', async () => {
    respond(200, { contactEmail: 'a@b.test' });
    await AccessibilityStatementPage();
    expect(mocks.fetchBackend).toHaveBeenCalledWith('/api/public/accessibility', expect.objectContaining({ host: 'inst.localhost', cache: 'no-store' }));
  });

  it.each([
    ['sin contacto', () => respond(200, { contactEmail: null })],
    ['un 404 de un backend anterior', () => respond(404)],
    ['un error del servidor', () => respond(500)],
    ['un fallo de red', () => mocks.fetchBackend.mockRejectedValue(new Error('network'))],
  ])('responde 404 con %s', async (_name, arrange) => {
    arrange();
    await expect(AccessibilityStatementPage()).rejects.toThrow(/NEXT_NOT_FOUND|NEXT_HTTP_ERROR_FALLBACK;404/);
  });
});
