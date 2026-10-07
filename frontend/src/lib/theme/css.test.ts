import aulas from './fixtures/aulas.json';
import { themeTokensSchema } from './schema';
import { buildThemeCss, themeAttributes, themeToCss } from './css';

const tokens = themeTokensSchema.parse(aulas);

describe('themeToCss', () => {
  const css = themeToCss(tokens);
  it('emits every semantic variable with the design-system name', () => {
    for (const v of ['--bg-app:#fbfbfa', '--fg-on-brand:#ffffff', '--fg-link-hover:#3d36ad', '--fill-subtle-hover:#ebebe8',
      '--accent:#5d54e8', '--accent-soft-hover:#e1dffd', '--status-xp-soft:#fff8e1', '--radius-2xl:24px', '--font-base-size:15px',
      '--sidebar-width:248px', '--shadow-focus:0 0 0 4px rgba(93,84,232,0.18)']) {
      expect(css).toContain(v);
    }
    expect(css).not.toContain('--accent-default');
  });
  it('maps fonts to full stacks', () => {
    expect(css).toContain("--font-sans:var(--font-geist),'Geist',ui-sans-serif,system-ui,sans-serif");
    expect(css).toContain("--font-serif:var(--font-fraunces),'Fraunces',Georgia,serif");
  });
  it('is a single :root rule without newlines (one <style> tag, nonce-friendly)', () => {
    expect(css.startsWith(':root{')).toBe(true);
    expect(css.endsWith('}')).toBe(true);
    expect(css).not.toContain('\n');
  });
  it('buildThemeCss appends the custom CSS and escapes </', () => {
    expect(buildThemeCss({ tokens, customCss: '' })).toBe(css);
    const full = buildThemeCss({ tokens, customCss: 'a{}</style><script>1</script>' });
    expect(full.startsWith(`${css}\n`)).toBe(true);
    expect(full).not.toContain('</');
    expect(full).toContain('<\\/style>');
  });
  it('exposes html data attributes', () => {
    expect(themeAttributes(tokens)).toEqual({ 'data-theme': 'light', 'data-density': 'comfortable', 'data-nav': 'sidebar' });
  });
  it('matches the snapshot', () => {
    expect(css).toMatchSnapshot();
  });
});
