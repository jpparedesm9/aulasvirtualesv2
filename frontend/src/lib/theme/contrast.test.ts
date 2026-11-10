import backendCases from '../../../../backend/src/test/resources/theming/contrast-cases.json';
import cases from './fixtures/contrast-cases.json';
import catalog from './fixtures/catalog.json';
import { checkContrast, contrastRatio, meetsMinimum, mixSrgb, violationKey } from './contrast';
import type { ThemeTokens } from './schema';

const aulas = (catalog as { code: string; tokens: ThemeTokens }[]).find((t) => t.code === 'aulas')!.tokens;
const con = (path: string, value: string): ThemeTokens => {
  const [, group, key] = path.split('.') as [string, keyof ThemeTokens['color'], string];
  return { ...aulas, color: { ...aulas.color, [group]: { ...aulas.color[group], [key]: value } } };
};

it.each(cases)('contrastRatio($a, $b) = $ratio', ({ a, b, ratio }) => {
  expect(contrastRatio(a, b)).toBeCloseTo(ratio, 2);
  expect(contrastRatio(b, a)).toBeCloseTo(ratio, 2);
});
it.each(cases.filter((c) => 'meets45' in c))('el umbral se decide con la razón sin redondear: $a sobre $b ($ratio redondeado) cumple 4,5 = $meets45', ({ a, b, meets45 }) => {
  expect(meetsMinimum(a, b, 4.5)).toBe(meets45);
});
it('mixSrgb mezcla por canal', () => {
  expect(mixSrgb('#000000', '#ffffff', 55)).toBe('#737373');
  expect(mixSrgb('#ff0000', '#0000ff', 100)).toBe('#ff0000');
});
it('señala el texto atenuado ilegible con su fondo', () => {
  const v = checkContrast(con('color.fg.muted', '#bbbbbb'));
  expect(v.map(violationKey)).toContain('color.fg.muted|color.bg.surface');
  expect(v.find((x) => x.path === 'color.fg.muted')!.min).toBe(4.5);
});
it('fg.subtle solo exige 3:1', () => {
  expect(checkContrast(con('color.fg.subtle', '#8c8c84')).filter((x) => x.path === 'color.fg.subtle' && x.against === 'color.bg.surface')).toEqual([]);
});
it('mide el texto de estado como mezcla al 55 % con fg.primary', () => {
  const v = checkContrast(con('color.status.warning', '#ffff00'));
  expect(v.some((x) => x.path === 'color.status.warning')).toBe(true);
});
it('salta un color que no es #RRGGBB', () => {
  expect(() => checkContrast(con('color.fg.muted', 'rojo'))).not.toThrow();
  expect(checkContrast(con('color.fg.muted', 'rojo')).some((x) => x.path === 'color.fg.muted')).toBe(false);
});
it.each((catalog as { code: string; tokens: ThemeTokens }[]).map((t) => [t.code, t.tokens] as const))(
  'el tema %s del catálogo no tiene violaciones',
  (_code, tokens) => {
    expect(checkContrast(tokens)).toEqual([]);
  },
);

it('los casos de contraste del backend son los mismos', () => {
  expect(backendCases).toEqual(cases);
});
