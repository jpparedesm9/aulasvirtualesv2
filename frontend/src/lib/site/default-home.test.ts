import es from '../../../messages/es.json';
import en from '../../../messages/en.json';
import { createSiteContentSchema } from './schema';
import { defaultHome } from './default-home';

const tr = (m: typeof es) => (key: 'subtitle' | 'signIn') => m.site.default[key];

describe('defaultHome', () => {
  it.each([['es', es], ['en', en]] as const)('is a valid SiteContent (%s)', (locale, messages) => {
    const content = defaultHome('Instituto Lumen', tr(messages), locale);
    const parsed = createSiteContentSchema({ defaultLocale: locale, locales: ['es', 'en'] }).safeParse(content);
    expect(parsed.success).toBe(true);
  });

  it('is a single hero titled with the tenant name and a sign-in button to /login', () => {
    const content = defaultHome('Instituto Lumen', tr(es), 'es');
    expect(content.blocks).toHaveLength(1);
    const hero = content.blocks[0]!;
    expect(hero.type).toBe('hero');
    if (hero.type !== 'hero') return;
    expect(hero.props.title.es).toBe('Instituto Lumen');
    expect(hero.props.primaryButton).toEqual({ label: { es: es.site.default.signIn }, href: '/login' });
  });

  it('es and en define the same site.default keys', () => {
    expect(Object.keys(en.site.default).sort()).toEqual(Object.keys(es.site.default).sort());
  });
});
