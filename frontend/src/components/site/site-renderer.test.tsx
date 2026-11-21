import { renderWithProviders as render, screen } from '@/test/render';
import { expectNoA11yViolations } from '@/test/a11y';
import { siteContentSchema } from '@/lib/site/schema';
import type { SiteBlock, SiteContent } from '@/lib/site/types';
import { SiteRenderer } from './site-renderer';
import heroFull from '@/lib/site/fixtures/valid/hero-full.json';
import richText from '@/lib/site/fixtures/valid/rich-text-lists-and-emphasis.json';
import imageHidden from '@/lib/site/fixtures/valid/image-decorative-hidden.json';
import allSimple from '@/lib/site/fixtures/valid/all-simple-blocks.json';

const ID = '11111111-1111-4111-8111-111111111111';
const assets = { [ID]: 'https://cdn.ejemplo.org/a.png' };
const parse = (j: unknown) => siteContentSchema.parse(j);
const C1 = 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaa1';
const C2 = 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaa2';
const NOPE = 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaa9';
const courses = [{ id: C1, fullName: 'Álgebra', summary: 'Ecuaciones' }, { id: C2, fullName: 'Historia', summary: null }];
const props = { locale: 'es', defaultLocale: 'es', assets, courses: [], signedIn: false, registrationOpen: true };

function page(): SiteContent {
  const blocks: SiteBlock[] = [
    ...parse(heroFull).blocks,
    ...parse(richText).blocks,
    ...parse(imageHidden).blocks.map((b) => ({ ...b, hidden: false })),
    ...parse(allSimple).blocks.filter((b) => ['features', 'announcement', 'cta', 'footer', 'spacer'].includes(b.type)),
  ];
  return { schemaVersion: 1, blocks };
}

describe('SiteRenderer', () => {
  it('full page of simple blocks has no axe violations and exactly one h1', async () => {
    const { container } = render(<SiteRenderer content={page()} {...props} />);
    expect(screen.getAllByRole('heading', { level: 1 })).toHaveLength(1);
    await expectNoA11yViolations(container);
  });
  it('only the first title-bearing block is an h1', () => {
    const cta = parse(allSimple).blocks.find((b) => b.type === 'cta')!;
    const content: SiteContent = { schemaVersion: 1, blocks: [{ ...cta, id: 'c1' }, ...parse(heroFull).blocks, { ...cta, id: 'c2' }] };
    render(<SiteRenderer content={content} {...props} />);
    expect(screen.getAllByRole('heading', { level: 1 })).toHaveLength(1);
    expect(screen.getAllByRole('heading', { level: 2 }).length).toBeGreaterThanOrEqual(2);
  });
  it('a hidden first hero does not take the h1', () => {
    const [hero] = parse(heroFull).blocks;
    const content: SiteContent = { schemaVersion: 1, blocks: [{ ...hero!, id: 'h0', hidden: true }, { ...hero!, id: 'h1' }] };
    render(<SiteRenderer content={content} {...props} />);
    expect(screen.getAllByRole('heading', { level: 1 })).toHaveLength(1);
    expect(screen.getAllByRole('heading')).toHaveLength(1);
  });
  it('hero page: exactly one h1 and no sr-only duplicate even with pageTitle', () => {
    const { container } = render(<SiteRenderer content={parse(heroFull)} {...props} pageTitle="Mi aula" />);
    expect(screen.getAllByRole('heading', { level: 1 })).toHaveLength(1);
    expect(container.querySelector('.sr-only')).toBeNull();
  });
  const textOnly = (): SiteContent => ({ schemaVersion: 1, blocks: [...parse(richText).blocks, ...parse(allSimple).blocks.filter((b) => b.type === 'features')] });
  it('without hero/cta, pageTitle renders a single sr-only h1 first', () => {
    const { container } = render(<SiteRenderer content={textOnly()} {...props} pageTitle="Mi aula" />);
    const h1s = screen.getAllByRole('heading', { level: 1 });
    expect(h1s).toHaveLength(1);
    expect(h1s[0]).toHaveClass('sr-only');
    expect(container.querySelector('h1')).toBe(container.querySelector('[class*="@container"]')!.firstElementChild);
  });
  it('without hero/cta and without pageTitle there is deliberately no h1', () => {
    render(<SiteRenderer content={textOnly()} {...props} />);
    expect(screen.queryAllByRole('heading', { level: 1 })).toHaveLength(0);
  });
  it('first block hidden: h1 goes to the next visible hero and the first hero is eager', () => {
    const [hero] = parse(heroFull).blocks;
    const withBg = (id: string, hidden: boolean): SiteBlock => ({ ...hero!, id, hidden });
    const { container } = render(<SiteRenderer content={{ schemaVersion: 1, blocks: [withBg('a', true), withBg('b', false), withBg('c', false)] }} {...props} pageTitle="X" />);
    expect(screen.getAllByRole('heading', { level: 1 })).toHaveLength(1);
    const imgs = container.querySelectorAll('img');
    expect(imgs[0]).toHaveAttribute('loading', 'eager');
    expect(imgs[1]).toHaveAttribute('loading', 'lazy');
  });
  it('en full page has no axe violations', async () => {
    const { container } = render(<SiteRenderer content={page()} {...props} locale="en" />);
    await expectNoA11yViolations(container);
  });
  it('omits hidden blocks', () => {
    render(<SiteRenderer content={parse(imageHidden)} {...props} />);
    expect(screen.queryByText('Pie')).toBeNull();
  });
  it('renders en content and falls back to the default locale', () => {
    render(<SiteRenderer content={parse(heroFull)} {...props} locale="en" />);
    expect(screen.getByRole('heading', { level: 1, name: 'Welcome' })).toBeInTheDocument();
    expect(screen.getByText('Aprende')).toBeInTheDocument();
  });
  it('is a container-query root', () => {
    const { container } = render(<SiteRenderer content={parse(heroFull)} {...props} />);
    expect(container.firstElementChild!.className).toContain('@container');
  });
  it('renders the data/state blocks from the environment', () => {
    const content = parse({ schemaVersion: 1, blocks: [
      { id: 'lc', type: 'loginCard', props: {} },
      { id: 'v', type: 'video', props: { youtubeId: 'dQw4w9WgXcQ', title: { es: 'V' } } },
      { id: 'fc', type: 'featuredCourses', props: { courseIds: [C2, NOPE, C1] } },
    ] });
    const { container } = render(<SiteRenderer content={content} {...props} courses={courses} />);
    expect(container.querySelector('iframe')).toHaveAttribute('src', 'https://www.youtube-nocookie.com/embed/dQw4w9WgXcQ');
    expect(screen.getAllByRole('link').map((l) => l.getAttribute('href'))).toEqual(['/unirse', '/login', `/courses/${C2}`, `/courses/${C1}`]);
  });
  describe('membership block', () => {
    const content = () => parse({ schemaVersion: 1, blocks: [{ id: 'mb', type: 'membership', props: {} }] });
    const offer = { enabled: true, priceCents: 1500, title: 'Comunidad Pro', benefits: 'Cursos', courses: [], pagoPluxEnabled: false, paypalConfigured: true, pagoPluxTaxIncluded: false };
    it('is painted with the open offer and links to /unirse', () => {
      const { container } = render(<SiteRenderer content={content()} {...props} membership={offer} />);
      expect(container.querySelector('[data-block="membership"]')).not.toBeNull();
      expect(screen.getByRole('heading', { name: 'Comunidad Pro' })).toBeInTheDocument();
      expect(screen.getByRole('link', { name: 'Unirme' })).toHaveAttribute('href', '/unirse');
    });
    it('shows the example preview in the editor (membership undefined)', () => {
      render(<SiteRenderer content={content()} {...props} />);
      expect(screen.getByText('Precio de tu membresía')).toBeInTheDocument();
    });
    it('is not painted when sales are closed, unknown or the visitor is signed in', () => {
      for (const extra of [{ membership: null }, { membership: { ...offer, enabled: false } }, { membership: offer, signedIn: true }]) {
        const { container, unmount } = render(<SiteRenderer content={content()} {...props} {...extra} />);
        expect(container.querySelector('[data-block]')).toBeNull();
        unmount();
      }
    });
  });
  it('signed-in visitors do not see the login card', () => {
    const content = parse({ schemaVersion: 1, blocks: [{ id: 'lc', type: 'loginCard', props: {} }] });
    const { container } = render(<SiteRenderer content={content} {...props} signedIn />);
    expect(container.querySelector('[data-block]')).toBeNull();
  });
  it('blocks that render nothing leave no empty wrapper (no layout gaps)', () => {
    const content = parse({ schemaVersion: 1, blocks: [
      { id: 'fc', type: 'featuredCourses', props: { courseIds: [NOPE] } },
      { id: 'lc', type: 'loginCard', props: {} },
    ] });
    const { container } = render(<SiteRenderer content={content} {...props} courses={courses} signedIn />);
    expect(container.querySelector('[data-block]')).toBeNull();
  });
  it.each(['es', 'en'])('page with all 12 block types (%s): axe clean and exactly one h1', async (locale) => {
    const everything: SiteBlock[] = [
      ...page().blocks,
      { id: 'fc', type: 'featuredCourses', props: { courseIds: [C1, C2] } },
      { id: 'fq', type: 'faq', props: { items: [{ question: { es: '¿Q?', en: 'Q?' }, answer: { es: 'R', en: 'A' } }] } },
      { id: 'vd', type: 'video', props: { youtubeId: 'dQw4w9WgXcQ', title: { es: 'Vídeo', en: 'Video' } } },
      { id: 'lc', type: 'loginCard', props: {} },
    ];
    expect(new Set(everything.map((b) => b.type)).size).toBe(12);
    const { container } = render(<main><SiteRenderer content={{ schemaVersion: 1, blocks: everything }} {...props} locale={locale} courses={courses} /></main>);
    expect(screen.getAllByRole('heading', { level: 1 })).toHaveLength(1);
    await expectNoA11yViolations(container, { iframes: false });
  });
});

describe('container-query only layout', () => {
  const sources = import.meta.glob('./**/*.{ts,tsx}', { query: '?raw', import: 'default', eager: true }) as Record<string, string>;
  it('block sources use no viewport breakpoints', () => {
    // La cabecera de la portada pública es marco de página (nunca va en la vista previa del editor): usa el viewport a propósito.
    const files = Object.entries(sources).filter(([f]) => !/\.test\.tsx?$/.test(f) && f !== './public-home.tsx');
    expect(files.length).toBeGreaterThanOrEqual(9);
    for (const [file, src] of files) {
      expect(src.match(/(?<![@\w-])(sm|md|lg|xl|2xl):/g), file).toBeNull();
      expect(src.match(/\b(max|min)-(sm|md|lg|xl|2xl):/g), file).toBeNull();
    }
  });
  it('demoteHeadings: no block takes the h1 and no sr-only h1 is added', () => {
    render(<SiteRenderer content={parse(heroFull)} {...props} pageTitle="Inst" demoteHeadings />);
    expect(screen.queryAllByRole('heading', { level: 1 })).toHaveLength(0);
    expect(screen.getAllByRole('heading', { level: 2 }).length).toBeGreaterThan(0);
  });

  describe('editor hooks (wrapBlock, showHidden)', () => {
    it('wrapBlock wraps every rendered block and receives the block and its node', () => {
      const seen: string[] = [];
      render(<SiteRenderer content={parse(heroFull)} {...props} wrapBlock={(block, node) => { seen.push(block.type); return <section data-testid="wrap">{node}</section>; }} />);
      expect(seen).toEqual(['hero']);
      expect(screen.getByTestId('wrap')).toContainElement(screen.getByRole('heading', { level: 1 }));
    });
    it('wrapBlock also gets blocks that render nothing (so the editor can still select them), with a null node', () => {
      const content: SiteContent = { schemaVersion: 1, blocks: [{ id: 'fc', type: 'featuredCourses', props: { courseIds: [NOPE] } }] };
      const nodes: unknown[] = [];
      render(<SiteRenderer content={content} {...props} wrapBlock={(_b, node) => { nodes.push(node); return <i data-testid="empty" />; }} />);
      expect(nodes).toEqual([null]);
      expect(screen.getByTestId('empty')).toBeInTheDocument();
    });
    it('without wrapBlock, blocks that render nothing leave no wrapper (production unchanged)', () => {
      const content: SiteContent = { schemaVersion: 1, blocks: [{ id: 'fc', type: 'featuredCourses', props: { courseIds: [NOPE] } }] };
      const { container } = render(<SiteRenderer content={content} {...props} />);
      expect(container.querySelector('[data-block]')).toBeNull();
    });
    it('showHidden renders hidden blocks (default does not) and a hidden hero never takes the h1', () => {
      const hero = parse(heroFull).blocks[0]!;
      const content: SiteContent = { schemaVersion: 1, blocks: [{ ...hero, id: 'h0', hidden: true }, { ...hero, id: 'h1' }] };
      const { container, rerender } = render(<SiteRenderer content={content} {...props} />);
      expect(container.querySelectorAll('[data-block]')).toHaveLength(1);
      rerender(<SiteRenderer content={content} {...props} showHidden />);
      expect(container.querySelectorAll('[data-block]')).toHaveLength(2);
      expect(screen.getAllByRole('heading', { level: 1 })).toHaveLength(1);
    });
  });
});
