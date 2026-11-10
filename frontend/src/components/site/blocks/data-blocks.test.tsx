import { NextIntlClientProvider } from 'next-intl';
import type { ReactElement } from 'react';
import { renderWithProviders, render as rtlRender, screen, userEvent } from '@/test/render';
import { expectNoA11yViolations } from '@/test/a11y';
import type { SiteBlock, SiteCourse } from '@/lib/site/types';
import en from '../../../../messages/en.json';
import { FeaturedCourses, resolveFeatured } from './featured-courses';
import { Faq } from './faq';
import { Video } from './video';
import { LoginCard } from './login-card';

const ctx = (locale = 'es') => ({ locale, defaultLocale: 'es', assets: {} });
type Of<T extends SiteBlock['type']> = Extract<SiteBlock, { type: T }>;
const renderEn = (ui: ReactElement) => rtlRender(<NextIntlClientProvider locale="en" messages={en} timeZone="UTC">{ui}</NextIntlClientProvider>);

const courses: SiteCourse[] = [
  { id: 'c1', fullName: 'Álgebra', summary: 'Ecuaciones' },
  { id: 'c2', fullName: 'Historia', summary: null },
  { id: 'c3', fullName: 'Química', summary: 'Átomos' },
];

describe('FeaturedCourses', () => {
  it('renders es heading, cards linking to /courses/<id> in courseIds order', () => {
    renderWithProviders(<FeaturedCourses courses={resolveFeatured(['c3', 'c1'], courses)} />);
    expect(screen.getByRole('heading', { level: 2, name: 'Cursos destacados' })).toBeInTheDocument();
    const links = screen.getAllByRole('link');
    expect(links.map((l) => l.getAttribute('href'))).toEqual(['/courses/c3', '/courses/c1']);
    expect(links[0]).toHaveTextContent('Química');
    expect(links[0]).toHaveTextContent('Átomos');
    expect(links[0]).toHaveTextContent('Curso');
  });
  it('renders en strings', () => {
    renderEn(<FeaturedCourses courses={resolveFeatured(['c1'], courses)} />);
    expect(screen.getByRole('heading', { name: 'Featured courses' })).toBeInTheDocument();
    expect(screen.getByRole('link')).toHaveTextContent('Course');
  });
  it('silently omits ids without data, with no crash and no gaps', () => {
    renderWithProviders(<FeaturedCourses courses={resolveFeatured(['zz', 'c2', 'yy'], courses)} />);
    expect(screen.getAllByRole('link')).toHaveLength(1);
    expect(screen.getByRole('link')).toHaveAttribute('href', '/courses/c2');
  });
  it('renders nothing when no course remains', () => {
    const { container } = renderWithProviders(<FeaturedCourses courses={resolveFeatured(['zz'], courses)} />);
    expect(container).toBeEmptyDOMElement();
    const r = renderWithProviders(<FeaturedCourses courses={[]} />);
    expect(r.container).toBeEmptyDOMElement();
  });
  it('has no axe violations', async () => {
    const { container } = renderWithProviders(<main><FeaturedCourses courses={resolveFeatured(['c1', 'c2', 'c3'], courses)} /></main>);
    await expectNoA11yViolations(container);
  });
});

const faq = (): Of<'faq'> => ({
  id: 'q', type: 'faq',
  props: { items: [
    { question: { es: '¿Cómo ingreso?', en: 'How do I sign in?' }, answer: { es: 'Con **tu usuario**.', en: 'With **your user**.' } },
    { question: { es: 'Solo es' }, answer: { es: 'Respuesta es' } },
  ] },
});

describe('Faq', () => {
  it('renders es questions collapsed, with markdown answers when opened', async () => {
    renderWithProviders(<Faq block={faq()} ctx={ctx()} />);
    const q = screen.getByRole('button', { name: '¿Cómo ingreso?' });
    expect(q).toHaveAttribute('aria-expanded', 'false');
    await userEvent.click(q);
    expect(q).toHaveAttribute('aria-expanded', 'true');
    expect(screen.getByText('tu usuario').tagName).toBe('STRONG');
  });
  it('renders en and falls back to the default locale', () => {
    renderEn(<Faq block={faq()} ctx={ctx('en')} />);
    expect(screen.getByRole('heading', { level: 2, name: 'Frequently asked questions' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'How do I sign in?' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Solo es' })).toBeInTheDocument();
  });
  it('opens and closes with click, Enter and Space', async () => {
    renderWithProviders(<Faq block={faq()} ctx={ctx()} />);
    const q = screen.getByRole('button', { name: '¿Cómo ingreso?' });
    await userEvent.click(q);
    expect(q).toHaveAttribute('aria-expanded', 'true');
    await userEvent.click(q);
    expect(q).toHaveAttribute('aria-expanded', 'false');
    q.focus();
    await userEvent.keyboard('{Enter}');
    expect(q).toHaveAttribute('aria-expanded', 'true');
    await userEvent.keyboard(' ');
    expect(q).toHaveAttribute('aria-expanded', 'false');
    await userEvent.keyboard(' ');
    expect(q).toHaveAttribute('aria-expanded', 'true');
  });
  it('does not truncate long questions', () => {
    const long = 'P'.repeat(300);
    renderWithProviders(<Faq block={{ id: 'q', type: 'faq', props: { items: [{ question: { es: long }, answer: { es: 'R' } }] } }} ctx={ctx()} />);
    expect(screen.getByText(long).className).not.toContain('truncate');
  });
  it('has no axe violations', async () => {
    const { container } = renderWithProviders(<main><Faq block={faq()} ctx={ctx()} /></main>);
    await expectNoA11yViolations(container);
  });
});

const video = (youtubeId: string): Of<'video'> => ({ id: 'v', type: 'video', props: { youtubeId, title: { es: 'Presentación', en: 'Intro' } } });

describe('Video', () => {
  it('embeds a valid id through youtube-nocookie with the localized title', () => {
    const { container } = renderWithProviders(<Video block={video('dQw4w9WgXcQ')} ctx={ctx()} />);
    const f = container.querySelector('iframe')!;
    expect(f).toHaveAttribute('src', 'https://www.youtube-nocookie.com/embed/dQw4w9WgXcQ');
    expect(f).toHaveAttribute('title', 'Presentación');
  });
  it('uses the en title', () => {
    const { container } = renderWithProviders(<Video block={video('dQw4w9WgXcQ')} ctx={ctx('en')} />);
    expect(container.querySelector('iframe')).toHaveAttribute('title', 'Intro');
  });
  it('falls back to the default locale title', () => {
    const b: Of<'video'> = { id: 'v', type: 'video', props: { youtubeId: 'dQw4w9WgXcQ', title: { es: 'Solo es' } } };
    const { container } = renderWithProviders(<Video block={b} ctx={ctx('en')} />);
    expect(container.querySelector('iframe')).toHaveAttribute('title', 'Solo es');
  });
  it.each(['short', 'dQw4w9WgXcQx', 'dQw4w9WgXc"', '../evil?a=1', 'dQw4w9Wg Xc', ''])('renders nothing for invalid id %j', (id) => {
    const { container } = renderWithProviders(<Video block={video(id)} ctx={ctx()} />);
    expect(container).toBeEmptyDOMElement();
  });
  it('con el ahorro de datos no monta el iframe hasta pulsar «Cargar vídeo»', async () => {
    const { container } = renderWithProviders(<Video block={video('dQw4w9WgXcQ')} ctx={{ ...ctx(), dataSaver: true }} />);
    expect(container.querySelector('iframe')).toBeNull();
    expect(screen.getByText('Presentación')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Cargar vídeo' }));
    expect(container.querySelector('iframe')).toHaveAttribute('src', 'https://www.youtube-nocookie.com/embed/dQw4w9WgXcQ');
  });
  it('sin el ahorro de datos el iframe se monta directamente', () => {
    const { container } = renderWithProviders(<Video block={video('dQw4w9WgXcQ')} ctx={{ ...ctx(), dataSaver: false }} />);
    expect(container.querySelector('iframe')).not.toBeNull();
    expect(screen.queryByRole('button', { name: 'Cargar vídeo' })).toBeNull();
  });
  it('has no axe violations', async () => {
    const { container } = renderWithProviders(<main><Video block={video('dQw4w9WgXcQ')} ctx={ctx()} /></main>);
    await expectNoA11yViolations(container, { iframes: false });
  });
});

const login = (title?: Record<string, string>): Of<'loginCard'> => ({ id: 'l', type: 'loginCard', props: title ? { title } : {} });

describe('LoginCard', () => {
  it('renders es sign-in link to /login with default title', () => {
    renderWithProviders(<LoginCard block={login()} ctx={ctx()} signedIn={false} registrationOpen />);
    expect(screen.getByRole('heading', { level: 2 })).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Ingresar' })).toHaveAttribute('href', '/login');
  });
  it('renders en and uses a custom localized title', () => {
    renderEn(<LoginCard block={login({ es: 'Entra', en: 'Come in' })} ctx={ctx('en')} signedIn={false} registrationOpen={false} />);
    expect(screen.getByRole('heading', { level: 2, name: 'Come in' })).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Sign in' })).toHaveAttribute('href', '/login');
  });
  it('falls back to the default locale title', () => {
    renderEn(<LoginCard block={login({ es: 'Solo es' })} ctx={ctx('en')} signedIn={false} registrationOpen />);
    expect(screen.getByRole('heading', { name: 'Solo es' })).toBeInTheDocument();
  });
  it('renders nothing when signed in', () => {
    const { container } = renderWithProviders(<LoginCard block={login()} ctx={ctx()} signedIn registrationOpen />);
    expect(container).toBeEmptyDOMElement();
  });
  it('offers «Crear cuenta» only while registration is open', () => {
    const { unmount } = renderWithProviders(<LoginCard block={login()} ctx={ctx()} signedIn={false} registrationOpen />);
    expect(screen.getByRole('link', { name: 'Crear cuenta' })).toHaveAttribute('href', '/unirse');
    expect(screen.getAllByRole('link')).toHaveLength(2);
    unmount();
    renderWithProviders(<LoginCard block={login()} ctx={ctx()} signedIn={false} registrationOpen={false} />);
    expect(screen.getAllByRole('link')).toHaveLength(1);
  });
  it('has no axe violations', async () => {
    const { container } = renderWithProviders(<main><LoginCard block={login()} ctx={ctx()} signedIn={false} registrationOpen /></main>);
    await expectNoA11yViolations(container);
  });
});
