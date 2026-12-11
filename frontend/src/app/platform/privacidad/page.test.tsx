import { createTranslator } from 'next-intl';
import es from '../../../../messages/es.json';
import en from '../../../../messages/en.json';
import { expectNoA11yViolations } from '@/test/a11y';
import { renderWithProviders as render, screen, within } from '@/test/render';
import { LegalDocument } from '@/components/legal/legal-document';
import Page, { generateMetadata } from './page';

const mocks = vi.hoisted(() => ({ messages: null as unknown, locale: 'es' }));
vi.mock('next-intl/server', () => ({
  getTranslations: async (namespace: string) => createTranslator({ locale: mocks.locale, messages: (mocks.messages ?? {}) as never, namespace } as never),
}));
vi.mock('next/navigation', () => ({ useRouter: () => ({ push: vi.fn(), replace: vi.fn(), refresh: vi.fn() }), usePathname: () => '/privacidad', useSearchParams: () => new URLSearchParams() }));

async function show(locale: 'es' | 'en') {
  mocks.locale = locale;
  mocks.messages = locale === 'es' ? es : en;
  const element = Page() as React.ReactElement<{ kind: 'privacy' | 'terms' }>;
  return render(await LegalDocument({ kind: element.props.kind }));
}

describe('/privacidad', () => {
  it('muestra el borrador, la fecha y las secciones reales del tratamiento de datos', async () => {
    const { container } = await show('es');
    expect(screen.getByRole('heading', { level: 1, name: 'Política de privacidad' })).toBeInTheDocument();
    expect(screen.getByText('Borrador — pendiente de revisión')).toBeInTheDocument();
    expect(screen.getByText('Última actualización: 16 de noviembre de 2026')).toBeInTheDocument();
    expect(screen.getAllByRole('heading', { level: 2 }).map((h) => h.textContent)).toEqual(expect.arrayContaining(['Qué datos tratamos', 'Ingreso con Google o Microsoft', 'Con quién se comparten', 'Respaldos y conservación']));
    const sso = within(screen.getByRole('region', { name: 'Ingreso con Google o Microsoft' }));
    expect(sso.getByText(/openid/)).toBeInTheDocument();
    expect(sso.getByText(/no la guardamos ni la usamos/)).toBeInTheDocument();
    for (const provider of ['Hetzner: ', 'Cloudflare: ', 'Google y Microsoft', 'Servicio de vídeo', 'Brevo', 'RealtimeKit', 'PayPal: ']) expect(screen.getByText(new RegExp(provider))).toBeInTheDocument();
    expect(screen.getByText(/av_ds/)).toHaveTextContent(/av_sso/);
    expect(screen.getByText(/Reuniones en vivo/)).toBeInTheDocument();
    expect(screen.getByText(/Membresías y cobros/)).toBeInTheDocument();
    expect(screen.getByText(/Los datos se guardan en servidores en Alemania/)).toBeInTheDocument();
    expect(screen.getByText(/cada copia se borra a los 60 días/)).toBeInTheDocument();
    expect(screen.getByText(/tu cédula parcialmente oculta/)).toBeInTheDocument();
    expect(screen.getByText(/Contacto de la plataforma: \[correo de contacto\]/)).toBeInTheDocument();
    await expectNoA11yViolations(container);
  });

  it('tiene su equivalente en inglés con el borrador y la fecha', async () => {
    const { container } = await show('en');
    expect(screen.getByRole('heading', { level: 1, name: 'Privacy policy' })).toBeInTheDocument();
    expect(screen.getByText('Draft — pending review')).toBeInTheDocument();
    expect(screen.getByText('Last updated: November 16, 2026')).toBeInTheDocument();
    expect(screen.getByText(/Platform contact: \[contact email\]/)).toBeInTheDocument();
    await expectNoA11yViolations(container);
  });

  it('enlaza al otro documento, es indexable y lleva título', async () => {
    await show('es');
    expect(screen.getAllByRole('link', { name: 'Términos' }).every((a) => a.getAttribute('href') === '/terminos')).toBe(true);
    const meta = await generateMetadata();
    expect(meta.title).toBe('Política de privacidad');
    expect(meta.robots).toEqual({ index: true, follow: true });
  });
});
