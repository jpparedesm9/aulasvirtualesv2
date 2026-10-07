import aulas from './fixtures/aulas.json';
import catalog from './fixtures/catalog.json';
import { mergeTokens, partialThemeTokensSchema, themeTokensSchema } from './schema';

// Los 5 temas del catálogo (V7__theme_tokens_v2.sql). Regenerar con:  node scripts/extract-theme-catalog.mjs  (desde frontend/).
// Un typo en el catálogo haría fallar el parse estricto de todos los tenants que lo usen.
describe('V7 theme catalog', () => {
  it('has the five themes', () => {
    expect(catalog.map((t) => t.code)).toEqual(['aulas', 'aurora', 'campus', 'slate', 'sunset']);
  });
  it.each(catalog.map((t) => [t.code, t.tokens] as const))('%s passes themeTokensSchema', (_code, tokens) => {
    const r = themeTokensSchema.safeParse(tokens);
    expect(r.error?.issues ?? []).toEqual([]);
    expect(r.success).toBe(true);
  });
  it('the aulas entry equals the reference fixture', () => {
    expect(catalog[0]!.tokens).toEqual(aulas);
  });
});

describe('themeTokensSchema', () => {
  it('accepts the reference theme', () => {
    expect(themeTokensSchema.safeParse(aulas).success).toBe(true);
  });
  it('rejects unknown color key and reports the path', () => {
    const r = themeTokensSchema.safeParse({ ...aulas, color: { ...aulas.color, bg: { ...aulas.color.bg, foo: '#000000' } } });
    expect(r.success).toBe(false);
    const paths = r.error?.issues.map((i) => i.path.join('.')) ?? [];
    expect(paths.some((p) => p === 'color.bg' || p === 'color.bg.foo')).toBe(true);
    expect(r.error?.issues.some((i) => i.code === 'unrecognized_keys' && i.path.join('.') === 'color.bg')).toBe(true);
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
  it('partial schema rejects unknown keys at any level', () => {
    expect(partialThemeTokensSchema.safeParse({ foo: 1 }).success).toBe(false);
    expect(partialThemeTokensSchema.safeParse({ color: { bg: { foo: '#000000' } } }).success).toBe(false);
  });
  it('mergeTokens merges into font, radius and layout', () => {
    const merged = mergeTokens(themeTokensSchema.parse(aulas), {
      font: { sans: 'Inter' },
      radius: { md: 12 },
      layout: { density: 'compact' },
    });
    expect(merged.font.sans).toBe('Inter');
    expect(merged.font.serif).toBe(aulas.font.serif);
    expect(merged.radius.md).toBe(12);
    expect(merged.radius.sm).toBe(aulas.radius.sm);
    expect(merged.layout.density).toBe('compact');
    expect(merged.layout.navStyle).toBe(aulas.layout.navStyle);
  });
  it('mergeTokens does not mutate base', () => {
    const base = themeTokensSchema.parse(aulas);
    const before = structuredClone(base);
    mergeTokens(base, { color: { accent: { default: '#112233' } }, radius: { sm: 1 } });
    expect(base).toEqual(before);
  });
  it('mergeTokens throws on an invalid merged result', () => {
    const base = themeTokensSchema.parse(aulas);
    expect(() => mergeTokens(base, { color: { accent: { default: '#ggg' } } })).toThrow();
    expect(() => mergeTokens(base, { radius: { sm: 99 } })).toThrow();
    expect(() => mergeTokens(base, { font: { sans: null } } as never)).toThrow();
  });
  it('mergeTokens rejects __proto__ and does not pollute Object.prototype', () => {
    const base = themeTokensSchema.parse(aulas);
    expect(() => mergeTokens(base, JSON.parse('{"__proto__":{"x":1}}') as never)).toThrow();
    expect(() => mergeTokens(base, JSON.parse('{"color":{"__proto__":{"x":1}}}') as never)).toThrow();
    expect(({} as Record<string, unknown>).x).toBeUndefined();
  });
});
