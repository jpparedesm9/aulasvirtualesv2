import { renderWithProviders as render, screen, within } from '@/test/render';
import { expectNoA11yViolations } from '@/test/a11y';
import { SITE_STYLES } from '@/lib/site/styles';
import type { SiteBlock } from '@/lib/site/types';
import { Programs } from './programs';
import { Split } from './split';
import { Stats } from './stats';
import { Testimonials } from './testimonials';

const ID = '11111111-1111-4111-8111-111111111111';
const URL_OK = 'https://cdn.ejemplo.org/a.png';
const ctx = (locale = 'es', assets: Record<string, string> = { [ID]: URL_OK }) => ({ locale, defaultLocale: 'es', assets });
type Of<T extends SiteBlock['type']> = Extract<SiteBlock, { type: T }>;

const stats: Of<'stats'> = { id: 's', type: 'stats', props: { title: { es: 'En cifras' }, items: [{ value: { es: '15' }, label: { es: 'años', en: 'years' } }, { value: { es: '+2.500' }, label: { es: 'estudiantes' } }] } };
const programs: Of<'programs'> = { id: 'p', type: 'programs', props: { title: { es: 'Programas' }, text: { es: 'Elige' }, items: [
  { title: { es: 'Datos' }, text: { es: 'Análisis' }, tag: { es: 'Virtual' }, link: { label: { es: 'Ver' }, href: '/login' } },
  { title: { es: 'Diseño' }, text: { es: 'Gráfico' }, image: { assetId: ID, alt: { es: 'Taller' } } },
] } };
const split: Of<'split'> = { id: 'x', type: 'split', props: { title: { es: 'Quiénes somos' }, markdown: { es: 'Texto con **fuerza**' }, button: { label: { es: 'Ingresar' }, href: '/login' } } };
const testimonials: Of<'testimonials'> = { id: 't', type: 'testimonials', props: { title: { es: 'Opiniones' }, items: [{ quote: { es: 'Me encantó' }, name: { es: 'Laura Martínez' }, role: { es: 'Egresada' } }, { quote: { es: 'Muy claro' }, name: { es: 'Andrés' } }] } };

describe('Stats', () => {
  it('renders each value with its label, localized with fallback', () => {
    render(<Stats block={stats} ctx={ctx('en')} />);
    expect(screen.getByRole('heading', { level: 2, name: 'En cifras' })).toBeInTheDocument();
    const items = screen.getAllByRole('listitem');
    expect(items).toHaveLength(2);
    expect(within(items[0]!).getByText('15')).toBeInTheDocument();
    expect(within(items[0]!).getByText('years')).toBeInTheDocument();
  });
  it('omits the heading without a title', () => {
    render(<Stats block={{ ...stats, props: { items: stats.props.items } }} ctx={ctx()} />);
    expect(screen.queryByRole('heading')).toBeNull();
  });
});

describe('Programs', () => {
  it('renders cards with tag, h3 title, text and link; artwork where there is no image', () => {
    const { container } = render(<Programs block={programs} ctx={ctx()} />);
    expect(screen.getByRole('heading', { level: 2, name: 'Programas' })).toBeInTheDocument();
    expect(screen.getAllByRole('heading', { level: 3 }).map((h) => h.textContent)).toEqual(['Datos', 'Diseño']);
    expect(screen.getByText('Virtual')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Ver' })).toHaveAttribute('href', '/login');
    expect(screen.getByAltText('Taller')).toHaveAttribute('src', URL_OK);
    expect(container.querySelectorAll('svg[data-site-art]')).toHaveLength(1);
  });
  it('falls back to artwork when the image URL is missing or unsafe', () => {
    const { container } = render(<Programs block={programs} ctx={ctx('es', { [ID]: 'javascript:x' })} />);
    expect(container.querySelector('img')).toBeNull();
    expect(container.querySelectorAll('svg[data-site-art]')).toHaveLength(2);
  });
});

describe('Split', () => {
  it('renders the title, markdown and button, and artwork without an image', () => {
    const { container } = render(<Split block={split} ctx={ctx()} />);
    expect(screen.getByRole('heading', { level: 2, name: 'Quiénes somos' })).toBeInTheDocument();
    expect(screen.getByText('fuerza').tagName).toBe('STRONG');
    expect(screen.getByRole('link', { name: 'Ingresar' })).toHaveAttribute('href', '/login');
    expect(container.querySelector('svg[data-site-art="aulas"]')).not.toBeNull();
  });
  it('puts the image first on wide screens when imageSide is start', () => {
    const { container } = render(<Split block={{ ...split, props: { ...split.props, imageSide: 'start' } }} ctx={ctx()} />);
    expect(container.querySelector('.\\@3xl\\:order-first')).not.toBeNull();
  });
});

describe('Testimonials', () => {
  it('renders quotes as figures with name, role and initials', () => {
    render(<Testimonials block={testimonials} ctx={ctx()} />);
    const figures = screen.getAllByRole('figure');
    expect(figures).toHaveLength(2);
    expect(within(figures[0]!).getByText('Me encantó').closest('blockquote')).not.toBeNull();
    expect(within(figures[0]!).getByText('Laura Martínez')).toBeInTheDocument();
    expect(within(figures[0]!).getByText('Egresada')).toBeInTheDocument();
    expect(within(figures[0]!).getByText('LM')).toHaveAttribute('aria-hidden', 'true');
  });
});

describe('rich blocks in every theme style', () => {
  it.each(SITE_STYLES)('%s has no a11y violations', async (style) => {
    const c = { ...ctx(), style };
    const { container } = render(<div><Stats block={stats} ctx={c} /><Programs block={programs} ctx={c} /><Split block={split} ctx={c} /><Testimonials block={testimonials} ctx={c} /></div>);
    await expectNoA11yViolations(container);
  });
});
