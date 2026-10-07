import { renderToStaticMarkup } from 'react-dom/server';
import { ThemeStyle } from './ThemeStyle';
import type { ResolvedTheme } from '@/lib/tenant/types';
import { themeTokensSchema } from '@/lib/theme/schema';
import fixture from '@/lib/theme/fixtures/aulas.json';

const theme = (customCss: string): ResolvedTheme => ({
  themeCode: 'aulas',
  tokens: themeTokensSchema.parse(fixture),
  logoUrl: null,
  faviconUrl: null,
  customCss,
  version: 1,
});

describe('ThemeStyle', () => {
  it('cannot be broken out of the <style> tag by customCss', () => {
    const html = renderToStaticMarkup(<ThemeStyle theme={theme('a{}</style><script>1</script>')} nonce="n" />);
    expect(html).not.toContain('</style><script');
    expect(html.match(/<\/style>/g)).toHaveLength(1);
    expect(html).toContain(':root{');
    expect(html).toContain('nonce="n"');
  });
});
