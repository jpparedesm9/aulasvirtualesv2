import { createTranslator } from 'next-intl';
import es from '../../../../messages/es.json';
import en from '../../../../messages/en.json';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen } from '@/test/render';
import { LegalDocument } from '@/components/legal/legal-document';
import Page, { generateMetadata } from './page';

const mocks = vi.hoisted(() => ({ messages: null as unknown, locale: 'es' }));
vi.mock('next-intl/server', () => ({
  getTranslations: async (namespace: string) => createTranslator({ locale: mocks.locale, messages: (mocks.messages ?? {}) as never, namespace } as never),
}));
vi.mock('next/navigation', () => ({ useRouter: () => ({ push: vi.fn(), replace: vi.fn(), refresh: vi.fn() }), usePathname: () => '/terminos', useSearchParams: () => new URLSearchParams() }));

async function show(locale: 'es' | 'en') {
  mocks.locale = locale;
  mocks.messages = locale === 'es' ? es : en;
  const element = Page() as React.ReactElement<{ kind: 'privacy' | 'terms' }>;
  return render(await LegalDocument({ kind: element.props.kind }));
}

describe('/terminos', () => {
  it('muestra el borrador, la fecha y las secciones de las condiciones de uso', async () => {
    const { container } = await show('es');
    expect(screen.getByRole('heading', { level: 1, name: 'Términos de uso' })).toBeInTheDocument();
    expect(screen.getByText('Borrador — pendiente de revisión')).toBeInTheDocument();
    expect(screen.getByText('Última actualización: 16 de noviembre de 2026')).toBeInTheDocument();
    expect(screen.getAllByRole('heading', { level: 2 }).map((h) => h.textContent)).toEqual(expect.arrayContaining(['El servicio', 'Cuentas y acceso', 'Uso aceptable', 'Responsabilidad']));
    expect(screen.getByText(/Contacto de la plataforma: \[correo de contacto\]/)).toBeInTheDocument();
    expect(screen.getByText(/no se cobra la renovación; si PayPal llegara a cobrarla después de pedir la baja, se reembolsa/)).toBeInTheDocument();
    expect(screen.getByText(/descuenta una comisión por venta según su plan/)).toBeInTheDocument();
    await expectNoA11yViolations(container);
  });

  it('tiene su equivalente en inglés con el borrador y la fecha', async () => {
    const { container } = await show('en');
    expect(screen.getByRole('heading', { level: 1, name: 'Terms of use' })).toBeInTheDocument();
    expect(screen.getByText('Draft — pending review')).toBeInTheDocument();
    expect(screen.getByText('Last updated: November 16, 2026')).toBeInTheDocument();
    expect(screen.getByText(/Platform contact: \[contact email\]/)).toBeInTheDocument();
    await expectNoA11yViolations(container);
  });

  it('enlaza al otro documento, es indexable y lleva título', async () => {
    await show('es');
    expect(screen.getAllByRole('link', { name: 'Privacidad' }).every((a) => a.getAttribute('href') === '/privacidad')).toBe(true);
    const meta = await generateMetadata();
    expect(meta.title).toBe('Términos de uso');
    expect(meta.robots).toEqual({ index: true, follow: true });
  });
});
