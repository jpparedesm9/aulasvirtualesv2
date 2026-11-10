import { renderWithProviders as render, screen } from '@/test/render';
import { expectNoA11yViolations } from '@/test/a11y';
import { SITE_STYLES } from '@/lib/site/styles';
import type { SiteBlock } from '@/lib/site/types';
import { Hero } from './hero';
import { RichText } from './rich-text';
import { SiteImageBlock } from './image';
import { Features } from './features';
import { Announcement } from './announcement';
import { Cta } from './cta';
import { Spacer } from './spacer';
import { Footer } from './footer';

const ID = '11111111-1111-4111-8111-111111111111';
const URL_OK = 'https://cdn.ejemplo.org/a.png';
const ctx = (locale = 'es', assets: Record<string, string> = { [ID]: URL_OK }) => ({ locale, defaultLocale: 'es', assets });
type Of<T extends SiteBlock['type']> = Extract<SiteBlock, { type: T }>;

const hero = (props: Partial<Of<'hero'>['props']> = {}): Of<'hero'> => ({
  id: 'h', type: 'hero',
  props: { title: { es: 'Bienvenidos', en: 'Welcome' }, subtitle: { es: 'Aprende', en: 'Learn' }, ...props },
});

describe('Hero', () => {
  it('renders es and en', () => {
    const { unmount } = render(<Hero block={hero()} ctx={ctx('es')} headingLevel={1} />);
    expect(screen.getByRole('heading', { level: 1, name: 'Bienvenidos' })).toBeInTheDocument();
    unmount();
    render(<Hero block={hero()} ctx={ctx('en')} headingLevel={1} />);
    expect(screen.getByRole('heading', { name: 'Welcome' })).toBeInTheDocument();
    expect(screen.getByText('Learn')).toBeInTheDocument();
  });
  it('falls back to default locale and honors headingLevel', () => {
    render(<Hero block={hero({ title: { es: 'Solo es' } })} ctx={ctx('en')} headingLevel={2} />);
    expect(screen.getByRole('heading', { level: 2, name: 'Solo es' })).toBeInTheDocument();
  });
  it('renders safe buttons as links and unsafe ones as plain text', () => {
    render(<Hero block={hero({ primaryButton: { label: { es: 'Ingresar' }, href: '/login' }, secondaryButton: { label: { es: 'Peligro' }, href: 'javascript:alert(1)' } })} ctx={ctx()} headingLevel={1} />);
    expect(screen.getByRole('link', { name: 'Ingresar' })).toHaveAttribute('href', '/login');
    expect(screen.getByText('Peligro')).toBeInTheDocument();
    expect(screen.queryByRole('link', { name: 'Peligro' })).toBeNull();
  });
  it('renders background image with alt, omits it when the asset URL is missing', () => {
    const bg = { assetId: ID, alt: { es: 'Aula', en: 'Classroom' } };
    const { unmount, container } = render(<Hero block={hero({ backgroundImage: bg })} ctx={ctx('en')} headingLevel={1} />);
    expect(screen.getByAltText('Classroom')).toHaveAttribute('src', URL_OK);
    unmount();
    const r = render(<Hero block={hero({ backgroundImage: bg })} ctx={ctx('es', {})} headingLevel={1} />);
    expect(r.container.querySelector('img')).toBeNull();
    expect(container).toBeTruthy();
  });
  it('decorative background image has empty alt and aria-hidden', () => {
    const { container } = render(<Hero block={hero({ backgroundImage: { assetId: ID, decorative: true } })} ctx={ctx()} headingLevel={1} />);
    const img = container.querySelector('img')!;
    expect(img).toHaveAttribute('alt', '');
    expect(img).toHaveAttribute('aria-hidden', 'true');
  });
});

describe('Hero image priority and contrast', () => {
  const bg = { assetId: ID, alt: { es: 'Aula' } };
  it('is lazy by default and eager with high fetch priority when priority', () => {
    const { container, unmount } = render(<Hero block={hero({ backgroundImage: bg })} ctx={ctx()} headingLevel={1} />);
    expect(container.querySelector('img')).toHaveAttribute('loading', 'lazy');
    unmount();
    const r = render(<Hero block={hero({ backgroundImage: bg })} ctx={ctx()} headingLevel={1} priority />);
    const img = r.container.querySelector('img')!;
    expect(img).toHaveAttribute('loading', 'eager');
    expect(img).toHaveAttribute('fetchpriority', 'high');
  });
  it('images never leak the referrer', () => {
    const { container } = render(<Hero block={hero({ backgroundImage: bg })} ctx={ctx()} headingLevel={1} />);
    expect(container.querySelector('img')).toHaveAttribute('referrerpolicy', 'no-referrer');
  });
  it('institutional style: image behind a dark veil and white text', () => {
    const { container } = render(<Hero block={hero({ backgroundImage: bg })} ctx={{ ...ctx(), style: 'aurora' }} headingLevel={1} />);
    expect(container.querySelector('.from-black\\/80')).not.toBeNull();
    expect(screen.getByText('Aprende').className).toContain('text-white');
  });
  it('without an image the theme artwork fills the frame (hidden from assistive tech)', () => {
    for (const style of SITE_STYLES) {
      const { container, unmount } = render(<Hero block={hero()} ctx={{ ...ctx(), style }} headingLevel={1} />);
      const art = container.querySelector(`svg[data-site-art="${style}"]`);
      expect(art, style).not.toBeNull();
      expect(art).toHaveAttribute('aria-hidden', 'true');
      expect(container.querySelector(`[data-hero="${style}"]`)).not.toBeNull();
      // El institucional pone el texto sobre el arte, con velo: siempre en blanco.
      expect(screen.getByText('Aprende').className).toContain(style === 'aurora' ? 'text-white' : 'text-fg-muted');
      unmount();
    }
  });
});

describe('RichText', () => {
  const block = (markdown: Record<string, string>): Of<'richText'> => ({ id: 'r', type: 'richText', props: { markdown } });
  it('renders es, en and falls back', () => {
    const b = block({ es: 'Hola **mundo**', en: 'Hello' });
    const { unmount } = render(<RichText block={b} ctx={ctx('es')} />);
    expect(screen.getByText('mundo').tagName).toBe('STRONG');
    unmount();
    const r = render(<RichText block={b} ctx={ctx('en')} />);
    expect(screen.getByText('Hello')).toBeInTheDocument();
    r.unmount();
    render(<RichText block={block({ es: 'Solo es' })} ctx={ctx('en')} />);
    expect(screen.getByText('Solo es')).toBeInTheDocument();
  });
  it('does not emit an href for unsafe links', () => {
    render(<RichText block={block({ es: '[malo](javascript:x)' })} ctx={ctx()} />);
    expect(screen.getByText('malo')).toBeInTheDocument();
    expect(screen.queryByRole('link')).toBeNull();
  });
});

describe('SiteImageBlock', () => {
  const block = (image: Of<'image'>['props']['image'], extra: Partial<Of<'image'>['props']> = {}): Of<'image'> => ({ id: 'i', type: 'image', props: { image, ...extra } });
  it('renders localized alt and caption', () => {
    const b = block({ assetId: ID, alt: { es: 'Foto', en: 'Photo' } }, { caption: { es: 'Pie', en: 'Caption' } });
    render(<SiteImageBlock block={b} ctx={ctx('en')} />);
    expect(screen.getByAltText('Photo')).toHaveAttribute('src', URL_OK);
    expect(screen.getByText('Caption')).toBeInTheDocument();
  });
  it('falls back to default locale for alt', () => {
    render(<SiteImageBlock block={block({ assetId: ID, alt: { es: 'Foto' } })} ctx={ctx('en')} />);
    expect(screen.getByAltText('Foto')).toBeInTheDocument();
  });
  it('decorative image: alt empty and aria-hidden', () => {
    const { container } = render(<SiteImageBlock block={block({ assetId: ID, decorative: true })} ctx={ctx()} />);
    const img = container.querySelector('img')!;
    expect(img).toHaveAttribute('alt', '');
    expect(img).toHaveAttribute('aria-hidden', 'true');
  });
  it('omits the block when the asset URL is missing', () => {
    const { container } = render(<SiteImageBlock block={block({ assetId: ID, alt: { es: 'Foto' } }, { caption: { es: 'Pie' } })} ctx={ctx('es', {})} />);
    expect(container.querySelector('img')).toBeNull();
    expect(screen.queryByText('Pie')).toBeNull();
  });
  it('omits an unsafe asset URL', () => {
    const { container } = render(<SiteImageBlock block={block({ assetId: ID, alt: { es: 'Foto' } })} ctx={ctx('es', { [ID]: 'javascript:x' })} />);
    expect(container.querySelector('img')).toBeNull();
  });
});

describe('Features', () => {
  const b: Of<'features'> = { id: 'f', type: 'features', props: { columns: [
    { icon: 'book-open', title: { es: 'Cursos', en: 'Courses' }, text: { es: 'Texto', en: 'Text' } },
    { icon: 'users', title: { es: 'Gente' }, text: { es: 'Más' } },
  ] } };
  it('renders es, en, fallback and icons as svg', () => {
    const { container, unmount } = render(<Features block={b} ctx={ctx('es')} />);
    expect(screen.getByText('Cursos')).toBeInTheDocument();
    expect(container.querySelectorAll('svg[aria-hidden="true"]')).toHaveLength(2);
    unmount();
    render(<Features block={b} ctx={ctx('en')} />);
    expect(screen.getByText('Courses')).toBeInTheDocument();
    expect(screen.getByText('Gente')).toBeInTheDocument();
  });
});

describe('Announcement', () => {
  const block = (link?: Of<'announcement'>['props']['link']): Of<'announcement'> => ({ id: 'a', type: 'announcement', props: { tone: 'warning', text: { es: 'Aviso', en: 'Notice' }, link } });
  it('renders es and en with safe link', () => {
    const b = block({ label: { es: 'Ver', en: 'See' }, href: '/news' });
    const { unmount } = render(<Announcement block={b} ctx={ctx('es')} />);
    expect(screen.getByText('Aviso')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Ver' })).toHaveAttribute('href', '/news');
    unmount();
    render(<Announcement block={b} ctx={ctx('en')} />);
    expect(screen.getByText('Notice')).toBeInTheDocument();
  });
  it('unsafe link renders as text without href', () => {
    render(<Announcement block={block({ label: { es: 'Ver' }, href: '//evil.example' })} ctx={ctx()} />);
    expect(screen.getByText('Ver')).toBeInTheDocument();
    expect(screen.queryByRole('link')).toBeNull();
  });
});

describe('Cta', () => {
  const block = (href: string): Of<'cta'> => ({ id: 'c', type: 'cta', props: { title: { es: 'Únete', en: 'Join' }, text: { es: 'Hoy', en: 'Today' }, button: { label: { es: 'Ir', en: 'Go' }, href } } });
  it('renders es, en, fallback level', () => {
    const { unmount } = render(<Cta block={block('https://ejemplo.org')} ctx={ctx('es')} headingLevel={2} />);
    expect(screen.getByRole('heading', { level: 2, name: 'Únete' })).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Ir' })).toHaveAttribute('href', 'https://ejemplo.org');
    unmount();
    render(<Cta block={block('/x')} ctx={ctx('en')} headingLevel={1} />);
    expect(screen.getByRole('heading', { level: 1, name: 'Join' })).toBeInTheDocument();
  });
  it('falls back to default locale', () => {
    const b = block('/x'); b.props.title = { es: 'Solo es' };
    render(<Cta block={b} ctx={ctx('en')} headingLevel={2} />);
    expect(screen.getByText('Solo es')).toBeInTheDocument();
  });
  it('unsafe href renders no link', () => {
    render(<Cta block={block('javascript:x')} ctx={ctx()} headingLevel={2} />);
    expect(screen.getByText('Ir')).toBeInTheDocument();
    expect(screen.queryByRole('link')).toBeNull();
  });
});

describe('Spacer', () => {
  it('is hidden from assistive tech for each size', () => {
    for (const size of ['S', 'M', 'L'] as const) {
      const { container, unmount } = render(<Spacer block={{ id: 's', type: 'spacer', props: { size } }} />);
      expect(container.firstElementChild).toHaveAttribute('aria-hidden', 'true');
      unmount();
    }
  });
});

describe('Footer', () => {
  const block = (href: string): Of<'footer'> => ({ id: 'ft', type: 'footer', props: { text: { es: 'Pie', en: 'Foot' }, links: [{ label: { es: 'Términos', en: 'Terms' }, href }], contact: { es: 'Contacto es', en: 'Contact en' } } });
  it('renders es, en and fallback', () => {
    const { unmount } = render(<Footer block={block('/terms')} ctx={ctx('es')} />);
    expect(screen.getByText('Pie')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Términos' })).toHaveAttribute('href', '/terms');
    unmount();
    render(<Footer block={block('/terms')} ctx={ctx('en')} />);
    expect(screen.getByText('Foot')).toBeInTheDocument();
    expect(screen.getByText('Contact en')).toBeInTheDocument();
  });
  it('unsafe link renders as text without href', () => {
    render(<Footer block={block('data:text/html,x')} ctx={ctx()} />);
    expect(screen.getByText('Términos')).toBeInTheDocument();
    expect(screen.queryByRole('link')).toBeNull();
  });
  it('has no axe violations', async () => {
    const { container } = render(<Footer block={block('/terms')} ctx={ctx()} />);
    await expectNoA11yViolations(container);
  });
});

describe('SiteImg con ahorro de datos', () => {
  const block = (image: Of<'image'>['props']['image']): Of<'image'> => ({ id: 'i', type: 'image', props: { image } });
  const saver = { ...ctx(), dataSaver: true };
  it('SiteImg con dataSaver no pinta una imagen decorativa', () => {
    const { container } = render(<SiteImageBlock block={block({ assetId: ID, decorative: true })} ctx={saver} />);
    expect(container.querySelector('img')).toBeNull();
  });
  it('con dataSaver una imagen con significado deja su texto alternativo', () => {
    const { container } = render(<SiteImageBlock block={block({ assetId: ID, alt: { es: 'Foto del campus' } })} ctx={saver} />);
    expect(container.querySelector('img')).toBeNull();
    expect(screen.getByText('Foto del campus')).toBeInTheDocument();
  });
  it('sin dataSaver nada cambia', () => {
    const { container } = render(<SiteImageBlock block={block({ assetId: ID, alt: { es: 'Foto' } })} ctx={ctx()} />);
    expect(container.querySelector('img')).toHaveAttribute('alt', 'Foto');
  });
});
