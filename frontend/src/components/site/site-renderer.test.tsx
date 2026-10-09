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
  it('does not crash on Task 10 block types', () => {
    const content = parse({ schemaVersion: 1, blocks: [
      { id: 'lc', type: 'loginCard', props: {} },
      { id: 'v', type: 'video', props: { youtubeId: 'dQw4w9WgXcQ', title: { es: 'V' } } },
    ] });
    expect(() => render(<SiteRenderer content={content} {...props} />)).not.toThrow();
  });
});

describe('container-query only layout', () => {
  const sources = import.meta.glob('./**/*.tsx', { query: '?raw', import: 'default', eager: true }) as Record<string, string>;
  it('block sources use no viewport breakpoints', () => {
    const files = Object.entries(sources).filter(([f]) => !f.endsWith('.test.tsx'));
    expect(files.length).toBeGreaterThanOrEqual(9);
    for (const [file, src] of files) {
      const hits = src.match(/(?<![@\w-])(sm|md|lg|xl|2xl):/g);
      expect(hits, file).toBeNull();
    }
  });
});
