import { createSiteContentSchema } from './schema';
import { defaultHome } from './default-home';
import { SITE_STYLES } from './styles';

describe('defaultHome', () => {
  it.each(SITE_STYLES.flatMap((style) => [['es', style], ['en', style]] as const))('is a valid SiteContent (%s, %s)', (defaultLocale, style) => {
    const content = defaultHome('Instituto Lumen', { defaultLocale, locales: ['es', 'en'], style });
    const parsed = createSiteContentSchema({ defaultLocale, locales: ['es', 'en'] }).safeParse(content);
    expect(parsed.success, JSON.stringify(parsed.error?.issues)).toBe(true);
  });

  it('opens with a hero titled with the tenant name and a sign-in button to /login, and ends with the footer', () => {
    const content = defaultHome('Instituto Lumen', { defaultLocale: 'es', locales: ['es'], style: 'aulas' });
    const hero = content.blocks[0]!;
    expect(hero.type).toBe('hero');
    if (hero.type !== 'hero') return;
    expect(hero.props.title.es).toBe('Instituto Lumen');
    expect(hero.props.primaryButton?.href).toBe('/login');
    expect(content.blocks.at(-1)!.type).toBe('footer');
  });

  it('fills every rich section so a new institution never sees an empty page', () => {
    const types = defaultHome('X', { defaultLocale: 'es', locales: ['es'], style: 'aulas' }).blocks.map((b) => b.type);
    expect(types).toEqual(expect.arrayContaining(['stats', 'programs', 'split', 'testimonials', 'faq', 'cta']));
  });

  it('tells the story in a different order per theme', () => {
    const orders = new Set(SITE_STYLES.map((style) => defaultHome('X', { defaultLocale: 'es', locales: ['es'], style }).blocks.map((b) => b.type).join()));
    expect(orders.size).toBe(SITE_STYLES.length);
  });

  it('is stable between renders (fixed ids)', () => {
    const a = defaultHome('X', { defaultLocale: 'es', locales: ['es'], style: 'campus' });
    const b = defaultHome('X', { defaultLocale: 'es', locales: ['es'], style: 'campus' });
    expect(a).toEqual(b);
  });

  it('adds the default locale when it is not in the list', () => {
    const content = defaultHome('X', { defaultLocale: 'fr', locales: ['es'], style: 'aulas' });
    expect(createSiteContentSchema({ defaultLocale: 'fr', locales: ['es', 'fr'] }).safeParse(content).success).toBe(true);
  });
});
