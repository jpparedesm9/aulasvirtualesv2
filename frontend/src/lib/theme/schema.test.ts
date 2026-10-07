import aulas from './fixtures/aulas.json';
import { mergeTokens, partialThemeTokensSchema, themeTokensSchema } from './schema';

describe('themeTokensSchema', () => {
  it('accepts the reference theme', () => {
    expect(themeTokensSchema.safeParse(aulas).success).toBe(true);
  });
  it('rejects unknown color key and reports the path', () => {
    const r = themeTokensSchema.safeParse({ ...aulas, color: { ...aulas.color, bg: { ...aulas.color.bg, foo: '#000000' } } });
    expect(r.success).toBe(false);
    expect(r.error?.issues.some((i) => i.path.join('.') === 'color.bg.foo' || i.path.join('.') === 'color.bg')).toBe(true);
  });
  it('rejects non hex colors and fonts outside the list', () => {
    expect(themeTokensSchema.safeParse({ ...aulas, color: { ...aulas.color, accent: { ...aulas.color.accent, default: '#ggg' } } }).success).toBe(false);
    expect(themeTokensSchema.safeParse({ ...aulas, font: { ...aulas.font, sans: 'Comic Sans MS' } }).success).toBe(false);
  });
  it('partial schema accepts a single nested override and rejects auto scheme', () => {
    expect(partialThemeTokensSchema.safeParse({ color: { accent: { default: '#112233' } } }).success).toBe(true);
    expect(partialThemeTokensSchema.safeParse({ colorScheme: 'auto' }).success).toBe(false);
  });
  it('mergeTokens applies nested overrides without touching siblings', () => {
    const merged = mergeTokens(themeTokensSchema.parse(aulas), { color: { accent: { default: '#112233' } } });
    expect(merged.color.accent.default).toBe('#112233');
    expect(merged.color.accent.hover).toBe(aulas.color.accent.hover);
  });
});
